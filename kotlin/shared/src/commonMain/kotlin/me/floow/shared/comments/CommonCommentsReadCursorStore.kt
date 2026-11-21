package me.floow.shared.comments

import me.floow.domain.data.repos.CommentsReadCursorStore

internal interface CommentsReadCursorStorage {
    fun get(key: String): Long
    fun set(key: String, value: Long)
    fun remove(key: String)
}

internal expect fun createCommentsReadCursorStorage(): CommentsReadCursorStorage

class CommonCommentsReadCursorStore : CommentsReadCursorStore {
    private val storage = createCommentsReadCursorStorage()

    override suspend fun getLocalLastReadSeq(postId: String): Long {
        return storage.get("local:${normalize(postId)}")
    }

    override suspend fun setLocalLastReadSeq(postId: String, readSeq: Long) {
        val key = normalize(postId)
        storage.set("local:$key", maxOf(storage.get("local:$key"), readSeq))
    }

    override suspend fun enqueueReadUpTo(postId: String, readUpToSeq: Long) {
        if (readUpToSeq <= 0L) return
        val key = normalize(postId)
        storage.set("pending:$key", maxOf(storage.get("pending:$key"), readUpToSeq))
        storage.set("local:$key", maxOf(storage.get("local:$key"), readUpToSeq))
    }

    override suspend fun getPendingReadUpTo(postId: String): Long {
        return storage.get("pending:${normalize(postId)}")
    }

    override suspend fun markPendingReadUpToApplied(postId: String, appliedReadSeq: Long) {
        val key = normalize(postId)
        if (storage.get("pending:$key") <= appliedReadSeq) {
            storage.remove("pending:$key")
        }
    }

    private fun normalize(postId: String): String = postId.trim().ifEmpty { "unknown" }
}
