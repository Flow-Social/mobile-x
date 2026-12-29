package me.floow.shared.chats.data

import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.data.GetDataResponse
import me.floow.domain.data.repos.NotificationsReadCursorStore
import me.floow.domain.data.repos.NotificationsRepository
import me.floow.shared.comments.createCommentsReadCursorStorage

internal class RepliesReadCursors(
    private val auth: AuthenticationManager,
    private val repository: NotificationsRepository,
) : NotificationsReadCursorStore {
    private val store = createCommentsReadCursorStorage()
    private fun key(channel: String, field: String) = auth.getSelfUserIdOrNull()?.let { "replies:$it:$channel:$field" }
    override suspend fun getLocalLastReadSeq(channel: String) = key(channel, "read")?.let { store.get(it) } ?: 0L
    override suspend fun getOpenAnchorSeq(channel: String) = key(channel, "anchor")?.let { store.get(it) } ?: 0L
    override suspend fun getPendingReadUpTo(channel: String) = key(channel, "pending")?.let { store.get(it) } ?: 0L
    override suspend fun setLocalLastReadSeq(channel: String, readSeq: Long) {
        val read = key(channel, "read") ?: return
        store.set(read, maxOf(readSeq, store.get(read)))
    }
    override suspend fun setOpenAnchorSeq(channel: String, anchorSeq: Long) {
        val anchor = key(channel, "anchor") ?: return
        store.set(anchor, anchorSeq)
    }
    override suspend fun enqueueReadUpTo(channel: String, readUpToSeq: Long) {
        val pending = key(channel, "pending") ?: return
        val target = maxOf(store.get(pending), readUpToSeq)
        store.set(pending, target)
        val result = repository.markNotificationsReadUpTo(target, channel)
        if (result is GetDataResponse.Success && store.get(pending) <= result.data) store.remove(pending)
    }
    override suspend fun markPendingReadUpToApplied(channel: String, appliedReadSeq: Long) {
        val pending = key(channel, "pending") ?: return
        if (store.get(pending) <= appliedReadSeq) store.remove(pending)
    }
}
