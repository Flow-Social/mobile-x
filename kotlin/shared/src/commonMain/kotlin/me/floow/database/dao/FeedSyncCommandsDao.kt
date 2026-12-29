package me.floow.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import me.floow.database.dbo.FeedSyncCommandEntity

@Dao
interface FeedSyncCommandsDao {
	@Insert(onConflict = OnConflictStrategy.REPLACE)
	suspend fun insert(entity: FeedSyncCommandEntity)

	@Query(
		"""
		SELECT c.* FROM feed_sync_commands AS c
		WHERE c.userId = :userId
		  AND c.nextAttemptAt <= :nowMs
		  AND NOT EXISTS (
		      SELECT 1 FROM feed_sync_commands AS prior
		      WHERE prior.userId = c.userId AND prior.postId = c.postId AND prior.id < c.id
		  )
		ORDER BY c.nextAttemptAt ASC, c.id ASC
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
		WHERE c.userId = :userId AND NOT EXISTS (
		    SELECT 1 FROM feed_sync_commands AS prior
		    WHERE prior.userId = c.userId AND prior.postId = c.postId AND prior.id < c.id
		)
	""")
	suspend fun nextAttemptAt(userId: String): Long?

	@Query("SELECT COUNT(*) FROM feed_sync_commands WHERE userId = :userId")
	suspend fun pendingCount(userId: String): Int

	@Query("DELETE FROM feed_sync_commands WHERE userId = :userId")
	suspend fun deleteByUser(userId: String)
}
