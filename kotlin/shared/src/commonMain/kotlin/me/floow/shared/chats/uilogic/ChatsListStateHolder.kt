package me.floow.shared.chats.uilogic

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.receiveAsFlow
import me.floow.domain.paging.TimelinePagingPolicy

class ChatsListStateHolder(
	private val repository: ChatsListRepository,
	scope: CoroutineScope? = null,
) {
	private val screenScope = CoroutineScope(
		(scope?.coroutineContext ?: Dispatchers.Default) + SupervisorJob(scope?.coroutineContext?.get(Job))
	)

	fun dispose() {
		screenScope.cancel()
		repository.setVisiblePresencePeerIds(emptyList())
	}
	private val initialChats = repository.observeChats().value
	private val initialPaging = repository.observePagingState().value
	private var hasLocalData = initialChats != null
	private var didNetworkRefresh = false
	private var isLoading = false
	private var isLoadingMore = false

	private val _state = MutableStateFlow<ChatsScreenState>(
		when {
			initialChats == null -> ChatsScreenState.Loading
			initialChats.isEmpty() -> ChatsScreenState.NoChats
			else -> ChatsScreenState.HasData(
				chats = initialChats,
				isLoadingMore = initialPaging.isLoadingMore,
				hasMore = initialPaging.hasMore,
				loadMoreError = initialPaging.loadMoreError,
			)
		}
	)
	val state: StateFlow<ChatsScreenState> = _state.asStateFlow()

	init {
		screenScope.launch {
			combine(
				repository.observeChats(),
				repository.observePagingState(),
			) { chats, pagingState -> chats to pagingState }.collectLatest { (chats, pagingState) ->
				chats ?: return@collectLatest
				hasLocalData = true
				_state.value = if (chats.isEmpty()) {
					ChatsScreenState.NoChats
				} else {
					ChatsScreenState.HasData(
						chats = chats,
						isLoadingMore = pagingState.isLoadingMore,
						hasMore = pagingState.hasMore,
						loadMoreError = pagingState.loadMoreError,
					)
				}
			}
		}
		loadIfNeeded()
	}

	fun loadIfNeeded() {
		if (didNetworkRefresh || isLoading) return
		load()
	}

	fun load(force: Boolean = false) {
		if (isLoading && !force) return
		isLoading = true
		if (!hasLocalData && _state.value !is ChatsScreenState.HasData && _state.value !is ChatsScreenState.NoChats) {
			_state.value = ChatsScreenState.Loading
		}
		screenScope.launch {
			try {
			repository.refreshChats()
				.onSuccess { chats ->
					didNetworkRefresh = true
					_state.value = if (chats.isEmpty()) {
						ChatsScreenState.NoChats
					} else {
						val pagingState = repository.observePagingState().value
						ChatsScreenState.HasData(
							chats = chats,
							isLoadingMore = pagingState.isLoadingMore,
							hasMore = pagingState.hasMore,
							loadMoreError = pagingState.loadMoreError,
						)
					}
				}
				.onFailure {
					if (!hasLocalData && _state.value !is ChatsScreenState.HasData && _state.value !is ChatsScreenState.NoChats) {
						_state.value = ChatsScreenState.Error
					}
				}
			} catch (cancelled: kotlinx.coroutines.CancellationException) {
				throw cancelled
			} catch (_: Exception) {
				if (!hasLocalData && _state.value !is ChatsScreenState.HasData && _state.value !is ChatsScreenState.NoChats) {
					_state.value = ChatsScreenState.Error
				}
			} finally {
				isLoading = false
			}
		}
	}

	fun refresh() {
		load(force = true)
	}

	fun setVisiblePresencePeerIds(userIds: List<String>) {
		repository.setVisiblePresencePeerIds(userIds)
	}

	fun loadMore() {
		val current = _state.value as? ChatsScreenState.HasData ?: return
		if (!TimelinePagingPolicy.canRequest(isLoadingMore || current.isLoadingMore, current.hasMore)) return
		isLoadingMore = true
		screenScope.launch {
			try {
			repository.loadMoreChats()
				.onFailure {
					val state = _state.value as? ChatsScreenState.HasData ?: return@onFailure
					_state.value = state.copy(
						isLoadingMore = false,
						loadMoreError = true,
					)
				}
			} catch (cancelled: kotlinx.coroutines.CancellationException) {
				throw cancelled
			} catch (_: Exception) {
				val state = _state.value as? ChatsScreenState.HasData
				if (state != null) _state.value = state.copy(isLoadingMore = false, loadMoreError = true)
			} finally {
				isLoadingMore = false
			}
		}
	}

	fun toggleConversationPinned(item: me.floow.shared.chats.model.ChatListItemModel) {
		val conversationId = item.conversationId?.takeIf { it > 0L } ?: return
		screenScope.launch {
			repository.setConversationPinned(conversationId, !item.isPinned)
		}
	}

    private val deletionErrors = kotlinx.coroutines.channels.Channel<Int>(kotlinx.coroutines.channels.Channel.BUFFERED)
    val deleteFailures = deletionErrors.receiveAsFlow()

    fun deleteConversations(items: List<me.floow.shared.chats.model.ChatListItemModel>, forEveryone: Boolean) {
        val ids = items.mapNotNull { it.conversationId }.filter { it > 0L }.distinct()
        screenScope.launch {
            val failures = ids.count { repository.deleteConversation(it, forEveryone).isFailure }
            if (failures > 0) deletionErrors.send(failures)
        }
    }
}
