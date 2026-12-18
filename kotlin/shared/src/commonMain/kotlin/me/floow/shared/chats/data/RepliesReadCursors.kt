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
    private fun key(channel: String, field: String) = "replies:${auth.getSelfUserIdOrNull()}:$channel:$field"
    override suspend fun getLocalLastReadSeq(channel: String) = store.get(key(channel, "read"))
    override suspend fun getOpenAnchorSeq(channel: String) = store.get(key(channel, "anchor"))
    override suspend fun getPendingReadUpTo(channel: String) = store.get(key(channel, "pending"))
    override suspend fun setLocalLastReadSeq(channel: String, readSeq: Long) {
        store.set(key(channel, "read"), maxOf(readSeq, getLocalLastReadSeq(channel)))
    }
    override suspend fun setOpenAnchorSeq(channel: String, anchorSeq: Long) {
        store.set(key(channel, "anchor"), anchorSeq)
    }
    override suspend fun enqueueReadUpTo(channel: String, readUpToSeq: Long) {
        val pending = key(channel, "pending")
        val target = maxOf(store.get(pending), readUpToSeq)
        store.set(pending, target)
        val result = repository.markNotificationsReadUpTo(target, channel)
        if (result is GetDataResponse.Success && store.get(pending) <= result.data) store.remove(pending)
    }
    override suspend fun markPendingReadUpToApplied(channel: String, appliedReadSeq: Long) {
        if (getPendingReadUpTo(channel) <= appliedReadSeq) store.remove(key(channel, "pending"))
    }
}
