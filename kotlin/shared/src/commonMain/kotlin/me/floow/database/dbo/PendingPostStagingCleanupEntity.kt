package me.floow.database.dbo

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

// No FK: the pending mutation is retired in the same commit that creates this marker.
@Entity(
    tableName = "pending_post_staging_cleanup",
    indices = [Index(value = ["ownerId", "nextAttemptAt", "commandId"])],
)
data class PendingPostStagingCleanupEntity(
    @PrimaryKey val commandId: String,
    val ownerId: String,
    val nextAttemptAt: Long,
)
