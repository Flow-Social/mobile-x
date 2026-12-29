package me.floow.shared.chats.uilogic.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.floow.shared.chats.model.ChatMessageItemModel
import me.floow.shared.chats.model.ChatThreadHeaderModel
import me.floow.shared.chats.model.ChatThreadSnapshot
import me.floow.shared.chats.uilogic.direct.DirectChatInitialRequest

class SharedChatSessionCacheTest {

	@Test
	fun `saved messages ensure starts only once`() {
		val cache = SharedChatSessionCache()

		assertTrue(cache.markSavedMessagesEnsureStarted())
		assertFalse(cache.markSavedMessagesEnsureStarted())

		cache.markSavedMessagesEnsureFinished(success = true)

		assertTrue(cache.savedMessagesEnsured)
	}

	@Test
	fun `both indexes evict together and a peer remap does not resurrect a stale entry`() {
		val cache = SharedChatSessionCache()
		fun request(peer: String) = DirectChatInitialRequest(peerUserId = peer, peerDisplayName = peer)
		fun snapshot(id: Long, peer: String) = ChatThreadSnapshot(
			conversationId = id,
			header = ChatThreadHeaderModel(peerUserId = peer, title = peer),
			messages = emptyList(), canLoadMore = false, nextBeforeMessageId = null,
		)
		cache.cacheThreadSnapshot(snapshot(1, "oldest"))
		(2L..13L).forEach { cache.cacheThreadSnapshot(snapshot(it, "peer-$it")) }
		assertNull(cache.threadSnapshot(1))
		assertNull(cache.cachedThreadSnapshot(request("oldest")))
		assertNull(cache.peerUserId(1))
		cache.rememberPeer(13, "renamed")
		assertNull(cache.cachedThreadSnapshot(request("peer-13")))
		assertEquals(13L, cache.cachedThreadSnapshot(request("renamed"))?.conversationId)
		cache.rememberPeer(14, "renamed")
		assertNull(cache.peerUserId(13))
		cache.forgetThread(14)
		assertNull(cache.cachedThreadSnapshot(request("renamed")))
		(20L..50L).forEach { cache.rememberPeer(it, "memo-$it") }
		assertNull(cache.peerUserId(38))
		assertEquals("memo-39", cache.peerUserId(39))
		cache.clear()
		assertNull(cache.threadSnapshot(13))
		assertNull(cache.peerUserId(50))
		assertNull(cache.chats.value)
	}

	@Test
	fun `thread snapshot is resolved by saved messages request and updated`() {
		val cache = SharedChatSessionCache()
		val snapshot = ChatThreadSnapshot(
			conversationId = 42L,
			header = ChatThreadHeaderModel(
				peerUserId = "self",
				title = "Избранное",
				isSavedMessages = true,
			),
			messages = listOf(
				ChatMessageItemModel(
					id = 1L,
					text = "one",
					createdAtMillis = 1L,
					isOutgoing = true,
				)
			),
			canLoadMore = true,
			nextBeforeMessageId = 10L,
		)

		cache.cacheThreadSnapshot(snapshot)
		cache.updateThreadMessages(
			conversationId = 42L,
			transform = { existing ->
				existing + ChatMessageItemModel(
					id = 2L,
					text = "two",
					createdAtMillis = 2L,
					isOutgoing = false,
				)
			},
			updateMetadata = { it.copy(canLoadMore = false, nextBeforeMessageId = null) }
		)

		val resolved = cache.cachedThreadSnapshot(
			DirectChatInitialRequest(
				peerUserId = "self",
				peerDisplayName = "Избранное",
				isSavedMessages = true,
			)
		)

			assertEquals(listOf(1L, 2L), resolved?.messages?.map(ChatMessageItemModel::id))
			assertFalse(resolved!!.canLoadMore)
			assertEquals(null, resolved.nextBeforeMessageId)
	}
}
