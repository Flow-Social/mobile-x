package me.floow.app.notifications

import android.content.Context
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.data.repos.NotificationsReadCursorStore
import me.floow.domain.data.repos.ReadCursorScopes
import me.floow.domain.data.repos.ScopedReadCursorStore

class NotificationsReadCursorStoreImpl(
	private val context: Context,
	private val scopedStore: ScopedReadCursorStore,
	private val auth: AuthenticationManager
) : NotificationsReadCursorStore {
	override suspend fun getLocalLastReadSeq(channel: String): Long {
		return scopedStore.getLocalLastReadSeq(scope = scope(channel) ?: return 0L)
	}

	override suspend fun setLocalLastReadSeq(channel: String, readSeq: Long) {
		scopedStore.setLocalLastReadSeq(scope = scope(channel) ?: return, readSeq = readSeq)
	}

	override suspend fun getOpenAnchorSeq(channel: String): Long {
		return scopedStore.getOpenAnchorSeq(scope = scope(channel) ?: return 0L)
	}

	override suspend fun setOpenAnchorSeq(channel: String, anchorSeq: Long) {
		scopedStore.setOpenAnchorSeq(scope = scope(channel) ?: return, anchorSeq = anchorSeq)
	}

	override suspend fun enqueueReadUpTo(channel: String, readUpToSeq: Long) {
		val normalizedChannel = normalizeChannel(channel)
		if (readUpToSeq <= 0L) return
		scopedStore.enqueueReadUpTo(scope = scope(normalizedChannel) ?: return, readUpToSeq = readUpToSeq)
		NotificationsReadSyncScheduler.enqueueNow(context, normalizedChannel)
	}

	override suspend fun getPendingReadUpTo(channel: String): Long {
		return scopedStore.getPendingReadUpTo(scope = scope(channel) ?: return 0L)
	}

	override suspend fun markPendingReadUpToApplied(channel: String, appliedReadSeq: Long) {
		scopedStore.markPendingReadUpToApplied(scope = scope(channel) ?: return, appliedReadSeq = appliedReadSeq)
	}

	// Never read the former unscoped values: they have no provable owner.
	private fun scope(channel: String): String? = ReadCursorScopes
		.forAccount(auth.getSelfUserIdOrNull(), ReadCursorScopes.replies(channel))?.value

	private fun normalizeChannel(channel: String): String {
		return channel.trim().lowercase().ifEmpty { "replies" }
	}
}
