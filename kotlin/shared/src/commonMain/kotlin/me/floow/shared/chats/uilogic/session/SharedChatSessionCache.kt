package me.floow.shared.chats.uilogic.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import me.floow.shared.chats.model.ChatListItemModel
import me.floow.shared.chats.model.ChatMessageItemModel
import me.floow.shared.chats.model.ChatThreadSnapshot
import me.floow.shared.chats.uilogic.direct.DirectChatInitialRequest

class SharedChatSessionCache {
    private val _chats = MutableStateFlow<List<ChatListItemModel>?>(null)
    val chats: StateFlow<List<ChatListItemModel>?> = _chats.asStateFlow()

    private data class Entry(val peerUserId: String?, val snapshot: ChatThreadSnapshot?)

    private data class Index(
        val entries: Map<Long, Entry> = emptyMap(),
        val order: List<Long> = emptyList(),
        val savedMessagesEnsureStarted: Boolean = false,
        val savedMessagesEnsured: Boolean = false,
    ) {
        val conversationByPeer = entries.mapNotNull { (id, entry) -> entry.peerUserId?.let { it to id } }.toMap()
        val savedMessagesConversationId = order.lastOrNull { entries[it]?.snapshot?.header?.isSavedMessages == true }

        fun upsert(id: Long, entry: Entry): Index {
            // Replacing a peer association removes the old association without discarding its ID-addressable snapshot.
            val next = entries.toMutableMap()
            entry.peerUserId?.let(conversationByPeer::get)?.takeIf { it != id }?.let { previous ->
                next[previous]?.let { next[previous] = it.copy(peerUserId = null) }
            }
            next[id] = entry
            val refreshed = (order - id) + id
            if (next.size > MAX_THREADS) next.remove(refreshed.first())
            return copy(entries = next, order = refreshed.takeLast(MAX_THREADS))
        }
    }

    // Both indexes and their derived saved-message pointer are published in one atomic state.
    private val index = MutableStateFlow(Index())
    val savedMessagesEnsureStarted: Boolean get() = index.value.savedMessagesEnsureStarted
    val savedMessagesEnsured: Boolean get() = index.value.savedMessagesEnsured
    val savedMessagesConversationId: Long? get() = index.value.savedMessagesConversationId

    fun clear() {
        index.value = Index()
        _chats.value = null
    }

    fun forgetThread(id: Long) {
        index.update { it.copy(entries = it.entries - id, order = it.order - id) }
        _chats.update { rows -> rows?.filterNot { it.conversationId == id } }
    }

    fun updateChats(items: List<ChatListItemModel>) { _chats.value = items }

    fun markSavedMessagesEnsureStarted(): Boolean {
        while (true) {
            val current = index.value
            if (current.savedMessagesEnsureStarted) return false
            if (index.compareAndSet(current, current.copy(savedMessagesEnsureStarted = true))) return true
        }
    }

    fun markSavedMessagesEnsureFinished(success: Boolean) {
        index.update {
            if (success) it.copy(savedMessagesEnsured = true) else it.copy(savedMessagesEnsureStarted = false)
        }
    }

    fun cacheThreadSnapshot(snapshot: ChatThreadSnapshot) {
        val id = snapshot.conversationId ?: return
        index.update { it.upsert(id, Entry(snapshot.header.peerUserId.takeIf(String::isNotBlank), snapshot)) }
    }

    fun cachedThreadSnapshot(request: DirectChatInitialRequest): ChatThreadSnapshot? {
        val current = index.value
        val id = request.conversationId ?: if (request.isSavedMessages) current.savedMessagesConversationId
            else current.conversationByPeer[request.peerUserId]
        return id?.let(current.entries::get)?.snapshot
    }

    fun rememberPeer(conversationId: Long, peerUserId: String) {
        if (peerUserId.isBlank()) return
        index.update { it.upsert(conversationId, Entry(peerUserId, it.entries[conversationId]?.snapshot)) }
    }

    fun peerUserId(conversationId: Long): String? = index.value.entries[conversationId]?.peerUserId

    fun threadSnapshot(conversationId: Long): ChatThreadSnapshot? = index.value.entries[conversationId]?.snapshot

    /** Transformations are pure; atomic update may retry if a competing mutation won. */
    fun updateThreadMessages(
        conversationId: Long,
        transform: (List<ChatMessageItemModel>) -> List<ChatMessageItemModel>,
        updateMetadata: (ChatThreadSnapshot) -> ChatThreadSnapshot = { it },
    ) {
        index.update { current ->
            val entry = current.entries[conversationId] ?: return@update current
            val cached = entry.snapshot ?: return@update current
            val updated = updateMetadata(cached.copy(messages = transform(cached.messages)))
            current.copy(entries = current.entries + (conversationId to entry.copy(snapshot = updated)))
        }
    }

    private companion object {
        const val MAX_THREADS = 12
    }
}
