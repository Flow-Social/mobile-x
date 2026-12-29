package me.floow.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import me.floow.database.dbo.PendingPostMutationEntity
import me.floow.database.dbo.PendingPostStagingCleanupEntity

// A marker overlapping a live mutation at logout is not evidence that the staging
// belongs to the marker. Never let wiping the live row make that marker eligible.
private const val QUARANTINED_STAGING_CLEANUP = Long.MAX_VALUE

@Dao
interface PendingPostMutationDao {
	@Query(
		"""
		SELECT * FROM pending_post_mutations
		WHERE state != 'DONE' AND state != 'CANCELED'
		ORDER BY createdAt ASC
		"""
	)
	fun observeAllPendingForSelf(): Flow<List<PendingPostMutationEntity>>

	@Query(
		"""
		SELECT * FROM pending_post_mutations
		WHERE state IN ('PENDING', 'FAILED')
		  AND nextRetryAt <= :nowMs
		ORDER BY nextRetryAt ASC, createdAt ASC
		LIMIT :limit
		"""
	)
	suspend fun getDueCommands(nowMs: Long, limit: Int): List<PendingPostMutationEntity>

	@Query("SELECT * FROM pending_post_mutations WHERE commandId = :commandId LIMIT 1")
	suspend fun getByCommandId(commandId: String): PendingPostMutationEntity?

	@Query("SELECT * FROM pending_post_mutations WHERE localPostId = :localPostId LIMIT 1")
	suspend fun getByLocalPostId(localPostId: String): PendingPostMutationEntity?

	@Query("SELECT * FROM pending_post_mutations WHERE remotePostId = :remotePostId LIMIT 1")
	suspend fun getByRemotePostId(remotePostId: String): PendingPostMutationEntity?

	@Insert(onConflict = OnConflictStrategy.REPLACE)
	suspend fun upsert(entity: PendingPostMutationEntity)

	@Query("UPDATE pending_post_mutations SET state = :state, updatedAt = :updatedAt WHERE commandId = :commandId")
	suspend fun markState(commandId: String, state: String, updatedAt: Long)

	@Query(
		"""
		UPDATE pending_post_mutations
		SET state = 'FAILED', lastError = :error, retryCount = :retryCount, nextRetryAt = :nextRetryAt, updatedAt = :updatedAt
		WHERE commandId = :commandId
		"""
	)
	suspend fun markFailed(commandId: String, error: String?, retryCount: Int, nextRetryAt: Long, updatedAt: Long)

	@Query("UPDATE pending_post_mutations SET imagePayloadJson = :imagePayloadJson, updatedAt = :updatedAt WHERE commandId = :commandId")
	suspend fun updateUploadedPayload(commandId: String, imagePayloadJson: String, updatedAt: Long)

	@Query("DELETE FROM pending_post_mutations WHERE commandId = :commandId")
	suspend fun delete(commandId: String)

	@Query("""
		INSERT OR IGNORE INTO pending_post_staging_cleanup (commandId, ownerId, nextAttemptAt)
		SELECT commandId, :ownerId, :now FROM pending_post_mutations WHERE commandId = :commandId
	""")
	suspend fun enqueueTerminalPostCleanup(commandId: String, ownerId: String, now: Long)

	@Query("""
		SELECT * FROM pending_post_staging_cleanup
		WHERE ownerId = :ownerId AND nextAttemptAt < $QUARANTINED_STAGING_CLEANUP AND nextAttemptAt <= :now
		  AND NOT EXISTS (SELECT 1 FROM pending_post_mutations
		                  WHERE commandId = pending_post_staging_cleanup.commandId)
		ORDER BY nextAttemptAt, commandId LIMIT :limit
	""")
	suspend fun getDuePostCleanup(ownerId: String, now: Long, limit: Int): List<PendingPostStagingCleanupEntity>

	@Query("""
		SELECT MIN(nextAttemptAt) FROM pending_post_staging_cleanup
		WHERE ownerId = :ownerId AND nextAttemptAt < $QUARANTINED_STAGING_CLEANUP
		  AND NOT EXISTS (SELECT 1 FROM pending_post_mutations
		                  WHERE commandId = pending_post_staging_cleanup.commandId)
	""")
	suspend fun getNextPostCleanupAt(ownerId: String): Long?

	@Query("UPDATE pending_post_staging_cleanup SET nextAttemptAt = :nextAttemptAt WHERE commandId = :commandId AND ownerId = :ownerId")
	suspend fun deferPostCleanup(commandId: String, ownerId: String, nextAttemptAt: Long)

	@Query("DELETE FROM pending_post_staging_cleanup WHERE commandId = :commandId AND ownerId = :ownerId")
	suspend fun confirmPostCleanup(commandId: String, ownerId: String)

	@Query("""
		SELECT EXISTS (
		    SELECT 1 FROM pending_post_staging_cleanup
		    WHERE ownerId = :ownerId AND nextAttemptAt < $QUARANTINED_STAGING_CLEANUP
		      AND NOT EXISTS (SELECT 1 FROM pending_post_mutations
		                      WHERE commandId = pending_post_staging_cleanup.commandId)
		)
	""")
	fun observeHasPendingPostCleanup(ownerId: String): Flow<Boolean>

	@Query("""
		SELECT * FROM pending_post_staging_cleanup
		WHERE ownerId = :ownerId AND nextAttemptAt < $QUARANTINED_STAGING_CLEANUP
		  AND NOT EXISTS (SELECT 1 FROM pending_post_mutations
		                  WHERE commandId = pending_post_staging_cleanup.commandId)
	""")
	suspend fun getTerminalPostCleanupForLogout(ownerId: String): List<PendingPostStagingCleanupEntity>

	@Query("""
		UPDATE pending_post_staging_cleanup SET nextAttemptAt = $QUARANTINED_STAGING_CLEANUP
		WHERE EXISTS (SELECT 1 FROM pending_post_mutations
		              WHERE commandId = pending_post_staging_cleanup.commandId)
	""")
	suspend fun quarantinePostCleanupWithLiveMutation()

	@Query(
		"""
		UPDATE pending_post_mutations
		SET state = 'PENDING', lastError = NULL, retryCount = 0, nextRetryAt = :nextRetryAt, updatedAt = :updatedAt
		WHERE commandId = :commandId
		  AND state = 'FAILED'
		"""
	)
	suspend fun retry(commandId: String, nextRetryAt: Long, updatedAt: Long): Int

	@Query(
		"""
		UPDATE pending_post_mutations
		SET state = 'PENDING', lastError = NULL, retryCount = 0, nextRetryAt = :nextRetryAt, updatedAt = :updatedAt
		WHERE localPostId = :localPostId
		  AND remotePostId IS NULL
		  AND state = 'FAILED'
		"""
	)
	suspend fun retryByLocalPostId(localPostId: String, nextRetryAt: Long, updatedAt: Long): Int
}
