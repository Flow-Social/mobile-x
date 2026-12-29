package me.floow.shared.auth

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import me.floow.database.AppDatabase
import me.floow.database.createRoomDatabase
import me.floow.database.dbo.PendingPostMutationEntity
import me.floow.shared.profile.image.AndroidPendingPostFileStorage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccountLogoutRoomTest {
    @Test
    fun accountLogoutReplaysOwnerCheckedPlanAfterCommittedRoomWipe() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "logout-room-").toFile()
        try {
            val dbFile = File(root, "logout.db")
            fun openRoom() = createRoomDatabase(Room.databaseBuilder<AppDatabase>(context, dbFile.absolutePath))
            val stage = File(root, "pending_posts")
            val journalPath = File(root, "account-cleanup.json")
            val aTerminal = "10001_100001"
            val bTerminal = "10002_100001"
            val bLive = "20001_200001"
            val bytes = byteArrayOf(3, 5, 8)
            val files = AndroidPendingPostFileStorage(stage)
            for (id in listOf(aTerminal, bTerminal, bLive, "chat_rv_62_peer_unregistered")) {
                files.saveFile(id, "only-copy.bin", bytes)
            }
            val database = openRoom()
            try {
                val dao = database.pendingPostMutationDao()
                for ((id, owner) in listOf(aTerminal to "a", bTerminal to "b", bLive to "b")) {
                    dao.upsert(command(id, owner))
                    dao.enqueueTerminalPostCleanup(id, owner, 0)
                    if (id != bLive) dao.delete(id)
                }
                val journal = AndroidAccountFileCleanupJournal(journalPath)
                val cleanup = AccountFileCleanup(journal, files)
                cleanup.prepare { database.buildLogoutFilePlan("a") }
                val cut = runCatching {
                    cleanup.finish(clearAccountRows = { plan ->
                        database.clearJournaledAccountRows(plan)
                        throw IOException("fixture cut immediately after actual Room commit")
                    }, clearCaches = { error("not reached") })
                }.exceptionOrNull()
                assertTrue("actual Room transaction must have committed before the cut: $cut", cut is IOException)
                assertTrue(File(stage, aTerminal).exists())
            } finally {
                database.close()
            }

            val reopened = openRoom()
            try {
                val dao = reopened.pendingPostMutationDao()
                assertNull(dao.getByCommandId(bLive))
                assertTrue(dao.getTerminalPostCleanupForLogout("a").isEmpty())
                assertEquals(listOf(bTerminal), dao.getDuePostCleanup("b", Long.MAX_VALUE, 100).map { it.commandId })
                val journal = AndroidAccountFileCleanupJournal(journalPath)
                val restored = AccountFileCleanup(journal, AndroidPendingPostFileStorage(stage))
                restored.prepare { error("original typed plan must win after reopening the wiped Room DB") }
                restored.finish(clearAccountRows = reopened::clearJournaledAccountRows, clearCaches = {})
                assertFalse(File(stage, aTerminal).exists())
                for (id in listOf(bTerminal, bLive, "chat_rv_62_peer_unregistered")) {
                    assertArrayEquals(bytes, File(stage, "$id/only-copy.bin").readBytes())
                }
                assertNull(journal.read())
            } finally {
                reopened.close()
            }
        } finally {
            root.deleteRecursively()
        }
        Unit
    }

    private fun command(id: String, owner: String) = PendingPostMutationEntity(
        commandId = id,
        type = "CREATE",
        localPostId = "local-$id",
        remotePostId = null,
        clientMutationId = "mutation-$id",
        state = "PENDING",
        description = null,
        category = null,
        imagePayloadJson = """{"ownerId":"$owner"}""",
        stagedMediaJson = "[]",
        previousPostSnapshotJson = null,
        lastError = null,
        retryCount = 0,
        nextRetryAt = 0,
        createdAt = 0,
        updatedAt = 0,
    )
}
