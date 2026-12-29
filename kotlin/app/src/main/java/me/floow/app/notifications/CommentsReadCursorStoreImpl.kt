package me.floow.app.notifications

import android.content.Context
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.data.repos.CommentsReadCursorStore
import me.floow.domain.data.repos.ReadCursorScopes
import me.floow.domain.data.repos.ScopedReadCursorStore

class CommentsReadCursorStoreImpl(
	private val context: Context,
	private val scopedStore: ScopedReadCursorStore,
	private val auth: AuthenticationManager
) : CommentsReadCursorStore {
	override suspend fun getLocalLastReadSeq(postId: String): Long =
		scope(postId)?.let { scopedStore.getLocalLastReadSeq(scope = it) } ?: 0L

	override suspend fun setLocalLastReadSeq(postId: String, readSeq: Long) {
		scopedStore.setLocalLastReadSeq(scope = scope(postId) ?: return, readSeq = readSeq)
	}

	override suspend fun enqueueReadUpTo(postId: String, readUpToSeq: Long) {
		val normalizedPostId = normalizePostId(postId)
		val owner = auth.getSelfUserIdOrNull() ?: return
		if (readUpToSeq <= 0L) return
		val key = ReadCursorScopes.forAccount(owner, ReadCursorScopes.comments(normalizedPostId)) ?: return
		scopedStore.enqueueReadUpTo(scope = key.value, readUpToSeq = readUpToSeq)
		CommentsReadSyncScheduler.enqueueNow(context, owner, normalizedPostId)
	}

	override suspend fun getPendingReadUpTo(postId: String): Long =
		scope(postId)?.let { scopedStore.getPendingReadUpTo(scope = it) } ?: 0L

	override suspend fun markPendingReadUpToApplied(postId: String, appliedReadSeq: Long) {
		scopedStore.markPendingReadUpToApplied(scope = scope(postId) ?: return, appliedReadSeq = appliedReadSeq)
	}

	private fun scope(postId: String): String? = ReadCursorScopes
		.forAccount(auth.getSelfUserIdOrNull(), ReadCursorScopes.comments(postId))?.value

	private fun normalizePostId(postId: String): String {
		return postId.trim().ifEmpty { "unknown" }
	}
}
