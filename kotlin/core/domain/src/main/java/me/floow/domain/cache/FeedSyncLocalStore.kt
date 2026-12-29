package me.floow.domain.cache

enum class FeedSyncCommandType {
	SWIPE,
	UNDO,
	SHOWN
}

data class FeedSyncCommand(
	val id: Long,
	val userId: String,
	val type: FeedSyncCommandType,
	val postId: String,
	val isLiked: Boolean?,
	val attempts: Int,
	val nextAttemptAt: Long,
	val clientActionId: String? = null,
	val createdAt: Long = 0L,
)

interface FeedSyncLocalStore {
	/** SHOWN commands use clientActionId as the server-issued impression ID. */
	suspend fun enqueueShown(userId: String, postId: String, impressionId: String, shownAtMillis: Long)

	/** A null isLiked denotes UNDO. The post-action stack and queue row must commit together. */
	suspend fun commitGesture(
		ownerId: String,
		postId: String,
		isLiked: Boolean?,
		clientActionId: String,
		snapshot: FeedStackSnapshot,
	)

	/** Seal the durable projection when retiring a swipe/undo, including after process restart. */
	suspend fun completeGesture(ownerId: String, command: FeedSyncCommand, rejected: Boolean)

	suspend fun pendingSwipePostIds(userId: String, limit: Int): List<String>
	suspend fun peekNext(userId: String, nowMs: Long): FeedSyncCommand?
	suspend fun nextAttemptAt(userId: String): Long?
	suspend fun remove(id: Long)
	suspend fun incrementAttempts(id: Long, nextAttemptAt: Long)
	suspend fun pendingCount(userId: String): Int
	suspend fun clearUser(userId: String)
}
