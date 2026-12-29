package me.floow.shared.chats.uilogic

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.assertEquals
import kotlin.test.Test
import kotlin.test.assertTrue
import me.floow.shared.chats.model.ChatListItemModel
import me.floow.shared.chats.model.ChatListItemVisualType

@OptIn(ExperimentalCoroutinesApi::class)
class ChatsListStateHolderTest {

    @Test
    fun multipleDeleteUsesDistinctIdsAndPreservesScope() = runTest {
        val calls = mutableListOf<Pair<Long, Boolean>>()
        val holder = ChatsListStateHolder(object : ChatsListRepository {
            override fun observeChats() = MutableStateFlow<List<ChatListItemModel>?>(emptyList())
            override suspend fun refreshChats() = Result.success(emptyList<ChatListItemModel>())
            override suspend fun deleteConversation(conversationId: Long, forEveryone: Boolean): Result<Unit> {
                calls.add(conversationId to forEveryone)
                return Result.success(Unit)
            }
        }, backgroundScope)
        val row = ChatListItemModel(
            id = "1", conversationId = 1, title = "Chat", previewText = "", timeLabel = "",
            unreadCount = 0, isMuted = false, isOnline = false, avatarUrl = null,
            isOutgoingPreview = false, deliveryStatus = null, visualType = ChatListItemVisualType.Regular,
        )
        holder.deleteConversations(listOf(row, row.copy(conversationId = 2), row), false)
        testScheduler.runCurrent()
        assertEquals(listOf(1L to false, 2L to false), calls)
    }

	@Test
	fun `load sets has data on success`() = runTest {
		val cached = MutableStateFlow<List<ChatListItemModel>?>(null)
		val holder = ChatsListStateHolder(
			repository = object : ChatsListRepository {
				override fun observeChats() = cached
				override suspend fun refreshChats(): Result<List<ChatListItemModel>> = Result.success(
					listOf(
						ChatListItemModel(
							id = "1",
							peerUserId = "1",
							conversationId = 1L,
							title = "Chat",
							previewText = "hello",
							timeLabel = "10:00",
							unreadCount = 0,
							isMuted = false,
							isOnline = true,
							avatarUrl = null,
							mediaPreview = null,
							isOutgoingPreview = false,
							deliveryStatus = null,
							visualType = ChatListItemVisualType.Regular,
						)
					)
				).also { cached.value = it.getOrNull() }
				override suspend fun deleteConversation(conversationId: Long, forEveryone: Boolean): Result<Unit> = Result.success(Unit)
			},
			scope = this,
		)

		holder.load()
		advanceUntilIdle()

		assertTrue(holder.state.value is ChatsScreenState.HasData)
		coroutineContext.cancelChildren()
	}

	@Test
	fun `load sets error on failure`() = runTest {
		val holder = ChatsListStateHolder(
			repository = object : ChatsListRepository {
				override fun observeChats() = MutableStateFlow<List<ChatListItemModel>?>(null)
				override suspend fun refreshChats(): Result<List<ChatListItemModel>> =
					Result.failure(IllegalStateException("boom"))
				override suspend fun deleteConversation(conversationId: Long, forEveryone: Boolean): Result<Unit> = Result.success(Unit)
			},
			scope = this,
		)

		holder.load()
		advanceUntilIdle()

		assertTrue(holder.state.value is ChatsScreenState.Error)
		coroutineContext.cancelChildren()
	}

	@Test
	fun `cached snapshot stays visible when refresh fails`() = runTest {
		val cachedItems = listOf(
			ChatListItemModel(
				id = "1",
				peerUserId = "1",
				conversationId = 1L,
				title = "Chat",
				previewText = "hello",
				timeLabel = "10:00",
				unreadCount = 0,
				isMuted = false,
				isOnline = true,
				avatarUrl = null,
				mediaPreview = null,
				isOutgoingPreview = false,
				deliveryStatus = null,
				visualType = ChatListItemVisualType.Regular,
			)
		)
		val holder = ChatsListStateHolder(
			repository = object : ChatsListRepository {
				override fun observeChats() = MutableStateFlow<List<ChatListItemModel>?>(cachedItems)
				override suspend fun refreshChats(): Result<List<ChatListItemModel>> =
					Result.failure(IllegalStateException("boom"))
				override suspend fun deleteConversation(conversationId: Long, forEveryone: Boolean): Result<Unit> = Result.success(Unit)
			},
			scope = this,
		)

		holder.load()
		advanceUntilIdle()

		val state = holder.state.value as? ChatsScreenState.HasData
		assertTrue(state != null)
		assertEquals(cachedItems, state.chats)
		coroutineContext.cancelChildren()
	}

	@Test
	fun `holder state is initialized immediately with HasData when cached items exist`() = runTest {
		val cachedItems = listOf(
			ChatListItemModel(
				id = "1",
				peerUserId = "1",
				conversationId = 1L,
				title = "Instant Chat",
				previewText = "hello",
				timeLabel = "10:00",
				unreadCount = 0,
				isMuted = false,
				isOnline = true,
				avatarUrl = null,
				mediaPreview = null,
				isOutgoingPreview = false,
				deliveryStatus = null,
				visualType = ChatListItemVisualType.Regular,
			)
		)
		val holder = ChatsListStateHolder(
			repository = object : ChatsListRepository {
				override fun observeChats() = MutableStateFlow<List<ChatListItemModel>?>(cachedItems)
				override suspend fun refreshChats(): Result<List<ChatListItemModel>> = Result.success(cachedItems)
			},
			scope = this,
		)

		// Synchronously check before any advanceUntilIdle
		val immediateState = holder.state.value
		assertTrue(immediateState is ChatsScreenState.HasData)
		assertEquals(cachedItems, immediateState.chats)
		coroutineContext.cancelChildren()
	}

	@Test
	fun `opening and disposing chat list 100 times releases its repository collectors`() = runTest {
		val chats = MutableStateFlow<List<ChatListItemModel>?>(emptyList())
		val repository = object : ChatsListRepository {
			override fun observeChats() = chats
			override suspend fun refreshChats(): Result<List<ChatListItemModel>> = Result.success(emptyList())
		}
		repeat(100) {
			val holder = ChatsListStateHolder(repository, scope = this)
			runCurrent()
			assertEquals(1, chats.subscriptionCount.value)
			holder.dispose()
			runCurrent()
			assertEquals(0, chats.subscriptionCount.value)
		}
	}
}
