package me.floow.database.localstore

import me.floow.database.AppDatabase
import me.floow.database.withTransaction
import me.floow.database.dbo.FeedSyncCommandEntity
import me.floow.domain.cache.FeedStackSnapshot
import me.floow.domain.cache.FeedStackSnapshotLocalStore
import me.floow.domain.cache.FeedSyncCommand
import me.floow.domain.cache.FeedSyncCommandType
import me.floow.domain.cache.FeedSyncLocalStore
import me.floow.domain.cache.PostsCacheKeys
import me.floow.domain.utils.currentTimeMillis

class FeedSyncLocalStoreImpl(
	private val database: AppDatabase,
	private val snapshots: FeedStackSnapshotLocalStore,
) : FeedSyncLocalStore {
	private val dao = database.feedSyncCommandsDao()

	override suspend fun enqueueShown(userId: String, postId: String, impressionId: String, shownAtMillis: Long) {
		val now = currentTimeMillis()
		dao.enqueueShown(userId, postId, impressionId, shownAtMillis, now)
	}

	override suspend fun commitGesture(
		ownerId: String,
		postId: String,
		isLiked: Boolean?,
		clientActionId: String,
		snapshot: FeedStackSnapshot,
	) = database.withTransaction {
		val now = currentTimeMillis()
		dao.insert(
			FeedSyncCommandEntity(
				userId = PostsCacheKeys.feedSyncQueueUserId(ownerId),
				commandType = if (isLiked == null) FeedSyncCommandType.UNDO.name else FeedSyncCommandType.SWIPE.name,
				postId = postId,
				isLiked = isLiked,
				createdAt = now,
				clientActionId = clientActionId,
				nextAttemptAt = now,
			)
		)
		snapshots.replaceSnapshot(PostsCacheKeys.feedStackUserId(ownerId), snapshot, now)
	}

	override suspend fun completeGesture(ownerId: String, command: FeedSyncCommand, rejected: Boolean) =
		database.withTransaction {
			require(command.userId == PostsCacheKeys.feedSyncQueueUserId(ownerId))
			val actionId = command.clientActionId
			if (actionId != null && (rejected || command.type == FeedSyncCommandType.UNDO)) {
				val key = PostsCacheKeys.feedStackUserId(ownerId)
				snapshots.getSnapshot(key)?.let { original ->
					val items = if (rejected) original.items.filterNot { it.restoredByActionId == actionId }
					else original.items.map { if (it.restoredByActionId == actionId) it.copy(restoredByActionId = null) else it }
					val updated = original.copy(
						items = items,
						lastUndo = original.lastUndo?.takeUnless { rejected && it.clientActionId == actionId },
					)
					if (updated != original) {
						snapshots.replaceSnapshot(key, updated, snapshots.getLastUpdatedAt(key) ?: currentTimeMillis())
					}
				}
			}
			dao.deleteById(command.id)
		}

	override suspend fun pendingSwipePostIds(userId: String, limit: Int): List<String> = dao.pendingSwipePostIds(userId, limit)

	override suspend fun peekNext(userId: String, nowMs: Long): FeedSyncCommand? {
		return dao.peekNext(userId, nowMs)?.toDomain()
	}

	override suspend fun remove(id: Long) {
		dao.deleteById(id)
	}

	override suspend fun incrementAttempts(id: Long, nextAttemptAt: Long) {
		dao.incrementAttempts(id, nextAttemptAt)
	}

	override suspend fun nextAttemptAt(userId: String): Long? {
		return dao.nextAttemptAt(userId)
	}

	override suspend fun pendingCount(userId: String): Int {
		return dao.pendingCount(userId)
	}

	override suspend fun clearUser(userId: String) {
		dao.deleteByUser(userId)
	}
}

private fun FeedSyncCommandEntity.toDomain(): FeedSyncCommand {
	return FeedSyncCommand(
		id = id,
		userId = userId,
		type = when (commandType) {
			FeedSyncCommandType.UNDO.name -> FeedSyncCommandType.UNDO
			FeedSyncCommandType.SHOWN.name -> FeedSyncCommandType.SHOWN
			else -> FeedSyncCommandType.SWIPE
		},
		postId = postId,
		isLiked = isLiked,
		attempts = attempts,
		nextAttemptAt = nextAttemptAt,
		clientActionId = clientActionId,
		createdAt = createdAt,
	)
}
