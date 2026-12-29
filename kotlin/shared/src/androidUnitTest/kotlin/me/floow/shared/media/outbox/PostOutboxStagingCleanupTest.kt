package me.floow.shared.media.outbox

import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import me.floow.database.localstore.CommonPendingPostMediaStore
import me.floow.domain.cache.PendingPostMutation
import me.floow.domain.cache.PendingPostMutationState
import me.floow.domain.cache.PendingPostsLocalStore
import me.floow.domain.data.repos.PendingPostMediaStore
import me.floow.domain.models.Post
import me.floow.shared.profile.image.AndroidPendingPostFileStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PostOutboxStagingCleanupTest {
    @Test
    fun fileFailureDefersOnlyThatMarkerAndAlreadyAbsentDirectoryCanBeAcknowledged() = runBlocking {
        val root = Files.createTempDirectory("flow-post-cleanup-test").toFile()
        try {
            val storage = AndroidPendingPostFileStorage(root.resolve("staging"))
            val media = CommonPendingPostMediaStore(storage)
            val source = root.resolve("source.jpg").apply { writeBytes(byteArrayOf(1, 2)) }
            val retryPath = storage.copyFile("1_100001", "retry.jpg", source.absolutePath)
            val sentPath = storage.copyFile("1_100002", "sent.jpg", source.absolutePath)
            val activePath = storage.copyFile("1_100003", "active.jpg", source.absolutePath)
            val otherPath = storage.copyFile("1_100004", "other.jpg", source.absolutePath)
            val store = CleanupStore()
            store.marker("1_100001", "account-a")
            store.marker("1_100002", "account-a")
            store.marker("1_100004", "account-b")
            store.marker("1_100005", "account-a") // Kill after deletion but before marker ACK.
            val fault = object : PendingPostMediaStore by media {
                override suspend fun deleteStaged(commandId: String) {
                    if (commandId == "1_100001") throw IOException("synthetic filesystem error")
                    media.deleteStaged(commandId)
                }
            }

            drainPostStagingCleanup(store, fault, "account-a", now = 100L)

            assertEquals(listOf("1_100002", "1_100005"), store.confirmed)
            assertEquals(10_100L, store.getNextPostCleanupAt("account-a"))
            assertTrue(storage.fileExists(retryPath))
            assertFalse(storage.fileExists(sentPath))

            drainPostStagingCleanup(store, media, "account-a", now = 10_099L)
            assertTrue(storage.fileExists(retryPath))
            drainPostStagingCleanup(store, media, "account-a", now = 10_100L)
            assertEquals(listOf("1_100002", "1_100005", "1_100001"), store.confirmed)
            assertFalse(storage.fileExists(retryPath))
            assertTrue(storage.fileExists(activePath))
            assertTrue(storage.fileExists(otherPath))
            assertEquals(listOf<Byte>(1, 2), source.readBytes().toList())
        } finally {
            root.deleteRecursively()
        }
        Unit
    }

    @Test
    fun cancellationLeavesMarkerAndMalformedIdIsNeverPassedToStorage() = runBlocking {
        val store = CleanupStore()
        store.marker("../source", "account-a")
        store.marker("1_100001", "account-a")
        val media = object : PendingPostMediaStore by CommonPendingPostMediaStore() {
            override suspend fun deleteStaged(commandId: String) {
                assertEquals("1_100001", commandId)
                throw CancellationException("synthetic cancellation")
            }
        }

        try {
            drainPostStagingCleanup(store, media, "account-a", now = 1L)
            error("Expected cancellation to propagate")
        } catch (_: CancellationException) {
            assertEquals(emptyList<String>(), store.confirmed)
            assertEquals(listOf("1_100001"), store.getDuePostCleanupIds("account-a", 1L, 10))
        }
        Unit
    }

    private class CleanupStore : PendingPostsLocalStore {
        private val dueAt = linkedMapOf<Pair<String, String>, Long>()
        val confirmed = mutableListOf<String>()
        fun marker(commandId: String, ownerId: String) { dueAt[ownerId to commandId] = 0L }

        override suspend fun getDuePostCleanupIds(ownerId: String, now: Long, limit: Int): List<String> =
            dueAt.filter { (key, at) -> key.first == ownerId && at <= now }.keys.take(limit).map { it.second }

        override fun observeHasPendingPostCleanup(ownerId: String) = error("unused")

        override suspend fun getNextPostCleanupAt(ownerId: String): Long? =
            dueAt.filterKeys { it.first == ownerId }.values.minOrNull()

        override suspend fun deferPostCleanup(commandId: String, ownerId: String, nextAttemptAt: Long) {
            dueAt[ownerId to commandId] = nextAttemptAt
        }

        override suspend fun confirmPostCleanup(commandId: String, ownerId: String) {
            check(dueAt.remove(ownerId to commandId) != null)
            confirmed += commandId
        }

        override fun observeAllPendingForSelf() = error("Filesystem sweep must not consult the main queue")
        override suspend fun getDueCommands(nowMs: Long, limit: Int) = error("unused")
        override suspend fun getByCommandId(commandId: String) = error("unused")
        override suspend fun getByLocalPostId(localPostId: String) = error("unused")
        override suspend fun getByRemotePostId(remotePostId: String) = error("unused")
        override suspend fun upsert(command: PendingPostMutation): Unit = error("unused")
        override suspend fun markState(commandId: String, state: PendingPostMutationState, updatedAt: Long): Unit = error("unused")
        override suspend fun markFailed(commandId: String, error: String?, retryCount: Int, nextRetryAt: Long, updatedAt: Long): Unit = error("unused")
        override suspend fun updateUploadedPayload(commandId: String, imagePayloadJson: String, updatedAt: Long): Unit = error("unused")
        override suspend fun retire(commandId: String, ownerId: String, now: Long, confirmedPost: Post?): Unit = error("unused")
        override suspend fun retry(commandId: String, nextRetryAt: Long, updatedAt: Long): Boolean = error("unused")
        override suspend fun retryByLocalPostId(localPostId: String, nextRetryAt: Long, updatedAt: Long): Boolean = error("unused")
    }
}
