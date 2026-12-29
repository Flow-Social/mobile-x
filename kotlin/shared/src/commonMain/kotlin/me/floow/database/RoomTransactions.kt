package me.floow.database

import androidx.room.RoomDatabase
import androidx.room.useWriterConnection
import androidx.room.immediateTransaction

suspend fun <R> RoomDatabase.withTransaction(block: suspend () -> R): R {
    return this.useWriterConnection { transactor ->
        transactor.immediateTransaction {
            block()
        }
    }
}

// Use one transaction on both platforms. Android's RoomDatabase.clearAllTables is not a KMP API.
internal suspend fun AppDatabase.clearAccountRows(
    departingPostOwner: String?,
    journaledTerminalPostIds: List<String>,
) {
    useWriterConnection { connection ->
        connection.immediateTransaction {
            // pending_post_staging_cleanup is an ownership ledger, not live session data.
            // Leave unrelated markers available only to their owners. Before removing
            // mutations, prevent an ambiguous overlapping marker from ever sweeping them.
            val posts = pendingPostMutationDao()
            posts.quarantinePostCleanupWithLiveMutation()
            if (departingPostOwner != null) {
                for (id in journaledTerminalPostIds) posts.confirmPostCleanup(id, departingPostOwner)
            }
            for (table in listOf(
                "direct_chat_outbox_commands", "direct_chat_messages", "direct_chat_read_state",
                "direct_chat_progress", "direct_chat_conversations", "pending_comments",
                "replies_inbox_notifications", "replies_inbox_meta", "pending_post_mutations",
                "feed_sync_commands", "feed_stack_snapshots", "posts", "profiles",
            )) {
                connection.usePrepared("DELETE FROM $table") { it.step() }
            }
        }
    }
}
