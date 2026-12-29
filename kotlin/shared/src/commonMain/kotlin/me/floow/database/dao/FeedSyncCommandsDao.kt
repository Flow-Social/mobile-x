package me.floow.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import me.floow.database.dbo.FeedSyncCommandEntity

@Dao
interface FeedSyncCommandsDao {
	@Insert(onConflict = OnConflictStrategy.ABORT)
	suspend fun insert(entity: FeedSyncCommandEntity)

	// One durable timestamp per impression while the acknowledgment is pending.
	@Query("""
		INSERT INTO feed_sync_commands (userId, commandType, postId, isLiked, createdAt, attempts, nextAttemptAt, clientActionId)
		SELECT :userId, 'SHOWN', :postId, NULL, :shownAt, 0, :now, :impressionId
		WHERE NOT EXISTS (SELECT 1 FROM feed_sync_commands
			WHERE userId = :userId AND commandType = 'SHOWN' AND clientActionId = :impressionId)
	""")
	suspend fun enqueueShown(userId: String, postId: String, impressionId: String, shownAt: Long, now: Long)

	@Query("SELECT postId FROM feed_sync_commands WHERE userId = :userId AND commandType = 'SWIPE' ORDER BY id DESC LIMIT :limit")
	suspend fun pendingSwipePostIds(userId: String, limit: Int): List<String>

	@Query(
		"""
		SELECT c.* FROM feed_sync_commands AS c
		WHERE c.userId = :userId
		  AND c.nextAttemptAt <= :nowMs
		  AND (c.commandType = 'SHOWN' OR NOT EXISTS (
		      SELECT 1 FROM feed_sync_commands AS prior
		      WHERE prior.userId = c.userId AND prior.id < c.id AND prior.commandType != 'SHOWN'
		  ))
		ORDER BY c.id ASC
		LIMIT 1
		"""
	)
	suspend fun peekNext(userId: String, nowMs: Long): FeedSyncCommandEntity?

	@Query("DELETE FROM feed_sync_commands WHERE id = :id")
	suspend fun deleteById(id: Long)

	@Query("UPDATE feed_sync_commands SET attempts = attempts + 1, nextAttemptAt = :nextAttemptAt WHERE id = :id")
	suspend fun incrementAttempts(id: Long, nextAttemptAt: Long)

	@Query("""
		SELECT MIN(c.nextAttemptAt) FROM feed_sync_commands AS c
		WHERE c.userId = :userId AND (c.commandType = 'SHOWN' OR NOT EXISTS (
		    SELECT 1 FROM feed_sync_commands AS prior
		    WHERE prior.userId = c.userId AND prior.id < c.id AND prior.commandType != 'SHOWN'
		))
	""")
	suspend fun nextAttemptAt(userId: String): Long?

	@Query("SELECT COUNT(*) FROM feed_sync_commands WHERE userId = :userId")
	suspend fun pendingCount(userId: String): Int

	@Query("DELETE FROM feed_sync_commands WHERE userId = :userId")
	suspend fun deleteByUser(userId: String)
}
