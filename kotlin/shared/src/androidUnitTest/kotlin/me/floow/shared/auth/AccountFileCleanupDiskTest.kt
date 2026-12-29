package me.floow.shared.auth

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import me.floow.database.dbo.PendingPostStagingCleanupEntity
import me.floow.shared.profile.image.AndroidPendingPostFileStorage
import me.floow.shared.profile.image.PendingPostFileStorage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountFileCleanupDiskTest {
    @Test
    fun afterInterruptedRoomWipeRestartReusesTheOriginalDiskPlanAndKeepsOnlyCopies() = runBlocking {
        for (boundary in CutAfter.entries) {
            val root = Files.createTempDirectory("flow-logout-test-").toFile()
            try {
                val stage = File(root, "pending_posts")
                val files = AndroidPendingPostFileStorage(stage)
                val journal = File(root, "account-cleanup.json")
                val chatRows = File(root, "mock-room-terminal-chat-ids").apply {
                    writeText("chat_sent\nchat_rv_61_peer_sent\nchat_rv_62_peer_sent")
                }
                val postRows = listOf(marker("post_done", "a"), marker("foreign_post_done", "b"),
                    marker("unknown_owner", ""), marker("post_queued", "a"), marker("chat_rv_62_peer_sent", "a"))
                val cache = File(root, "managed-cache").apply { writeText("can be refetched") }
                val originals = File(root, "photo-gallery.jpg").apply { writeText("original user content") }
                val kept = listOf("chat_rv_61_peer_recording", "chat_rv_61_peer_active", "chat_rv_62_peer_sent",
                    "unknown_staging", "foreign_active", "foreign_post_done", "unknown_owner")
                val allStage = chatRows.readLines() + postRows.map { it.commandId } + kept + "chat_unsent"
                for (id in allStage.distinct()) files.saveFile(id, "only-copy.bin", byteArrayOf(1, 2, 3))

                val interruptedFiles = object : PendingPostFileStorage by files {
                    override suspend fun retainCommandFiles(commandId: String, ownerKey: String) {
                        files.retainCommandFiles(commandId, ownerKey)
                        if (boundary == CutAfter.ONE_MOVE) throw IOException("fixture process cutoff")
                    }
                    override suspend fun deleteCommandFiles(commandId: String) {
                        files.deleteCommandFiles(commandId)
                        if (boundary == CutAfter.ONE_DELETE) throw IOException("fixture process cutoff")
                    }
                }
                val interrupted = AccountFileCleanup(AndroidAccountFileCleanupJournal(journal), interruptedFiles)
                interrupted.prepare {
                    planAccountFileCleanup("a", listOf("post_queued", "chat_unsent", "chat_rv_61_peer_active"),
                        postRows, chatRows.readLines())
                }
                if (boundary != CutAfter.MANIFEST) {
                    assertTrue(runCatching {
                        interrupted.finish(
                            clearAccountRows = {
                                chatRows.writeText("")
                                if (boundary == CutAfter.ROOM_WIPE) throw IOException("fixture process cutoff")
                            },
                            clearCaches = {
                                cache.delete()
                                throw IOException("fixture process cutoff")
                            },
                        )
                    }.isFailure)
                    assertTrue(chatRows.readText().isEmpty())
                }
                assertNotNull(AndroidAccountFileCleanupJournal(journal).read())

                // New objects and disk reads model restart; notably, a Room scan
                // would now return no evidence for the deleted terminal rows.
                val freshJournal = AndroidAccountFileCleanupJournal(journal)
                val restored = AccountFileCleanup(freshJournal, AndroidPendingPostFileStorage(stage))
                restored.prepare { error("Restart must not replace the original staged file plan") }
                restored.finish(clearAccountRows = { plan ->
                    assertEquals("a", plan.departingPostOwner())
                    assertEquals(listOf(LogoutTerminalPost("post_done", "61")), plan.terminalPosts)
                    chatRows.writeText("")
                }, clearCaches = { cache.delete() })
                assertTrue(chatRows.readText().isEmpty())
                assertFalse(cache.exists())
                assertNull(freshJournal.read())
                listOf("chat_sent", "post_done", "chat_rv_61_peer_sent").forEach { assertFalse(File(stage, it).exists()) }
                kept.forEach { assertArrayEquals(byteArrayOf(1, 2, 3), File(stage, "$it/only-copy.bin").readBytes()) }
                for (id in listOf("post_queued", "chat_unsent")) {
                    assertFalse(File(stage, id).exists())
                    assertFalse(File(stage, ".retained/62/$id").exists())
                    assertArrayEquals(byteArrayOf(1, 2, 3), File(stage, ".retained/61/$id/only-copy.bin").readBytes())
                }
                assertEquals("original user content", originals.readText())
            } finally {
                root.deleteRecursively()
            }
        }
        Unit
    }

    @Test
    fun failedManifestWriteNeverReachesDestructiveStepsAndUnownedNativeCopiesStayProtected() = runBlocking {
        val root = Files.createTempDirectory("flow-logout-journal-error-").toFile()
        try {
            val files = AndroidPendingPostFileStorage(root)
            val path = files.saveFile("chat_rv_61_peer_only", "circle.mp4", byteArrayOf(9))
            val unsafe = planAccountFileCleanup(
                owner = null, activeDirectories = listOf("chat_rv_61_peer_only"),
                terminalPostMarkers = listOf(marker("11111_111111", ""), marker("22222_222222", "b")),
                terminalChatDirectories = listOf("chat_sent", "chat_rv_61_peer_only", "../outside"),
            )
            assertTrue(unsafe.deleteDirectories.isEmpty() && unsafe.retainDirectories.isEmpty())

            val bad = AccountFileCleanup(
                AndroidAccountFileCleanupJournal(File(root, "nonexistent/failure.json")), files,
            )
            assertTrue(runCatching { bad.prepare { unsafe } }.isFailure)
            var touchedRows = false
            assertTrue(runCatching {
                bad.finish(clearAccountRows = { touchedRows = true }, clearCaches = {})
            }.exceptionOrNull() is IllegalStateException)
            assertFalse(touchedRows)
            assertArrayEquals(byteArrayOf(9), File(path).readBytes())
        } finally {
            root.deleteRecursively()
        }
        Unit
    }

    @Test
    fun terminalDeletionDoesNotFollowStagingSymlinksOrTouchTheInputPath() = runBlocking {
        val root = Files.createTempDirectory("flow-logout-safe-root-").toFile()
        try {
            val stage = File(root, "pending_posts").apply { mkdir() }
            val external = File(root, "library").apply { mkdir() }
            val original = File(external, "original.jpg").apply { writeText("only copy") }
            Files.createSymbolicLink(File(stage, "terminal").toPath(), external.toPath())
            val files = AndroidPendingPostFileStorage(stage)
            files.deleteCommandFiles("terminal")
            assertEquals("only copy", original.readText())
            assertFalse(Files.isSymbolicLink(File(stage, "terminal").toPath()))
            assertTrue(runCatching { files.deleteCommandFiles("../library") }.isFailure)
            assertEquals("only copy", original.readText())
        } finally {
            root.deleteRecursively()
        }
        Unit
    }

    @Test
    fun legacyUntypedJournalNeverDeletesForeignOrUnprovableStagingOnUpgrade() = runBlocking {
        for (databaseAlreadyWiped in listOf(false, true)) {
            val root = Files.createTempDirectory("flow-logout-v1-").toFile()
            try {
                val stage = File(root, "pending_posts")
                val files = AndroidPendingPostFileStorage(stage)
                val journal = AndroidAccountFileCleanupJournal(File(root, "account-cleanup.json"))
                val a = "11111_111111"
                val b = "22222_222222"
                (listOf(a, b, "chat_rv_62_peer_only")).forEach { files.saveFile(it, "original", byteArrayOf(8)) }
                journal.write("""{"deleteDirectories":["$a","$b","chat_rv_62_peer_only"],"retainDirectories":[],"ownerKey":"61"}""")
                val logout = AccountFileCleanup(journal, files)
                logout.prepare {
                    planAccountFileCleanup(
                        owner = if (databaseAlreadyWiped) null else "a", activeDirectories = emptyList(),
                        terminalPostMarkers = if (databaseAlreadyWiped) emptyList() else listOf(marker(a, "a"), marker(b, "b")),
                        terminalChatDirectories = emptyList(),
                    )
                }
                assertTrue(journal.read()!!.contains("\"version\":2"))
                logout.finish(clearAccountRows = {}, clearCaches = {})
                assertEquals(databaseAlreadyWiped, File(stage, a).exists())
                assertArrayEquals(byteArrayOf(8), File(stage, "$b/original").readBytes())
                assertArrayEquals(byteArrayOf(8), File(stage, "chat_rv_62_peer_only/original").readBytes())
                assertNull(journal.read())
            } finally {
                root.deleteRecursively()
            }
        }
        Unit
    }

    @Test
    fun incompatibleTypedJournalOwnerCannotReachTheWipeOrFilesystem() = runBlocking {
        val root = Files.createTempDirectory("flow-logout-mismatched-owner-").toFile()
        try {
            val files = AndroidPendingPostFileStorage(File(root, "pending_posts"))
            val id = "11111_111111"
            val original = files.saveFile(id, "original", byteArrayOf(5))
            val journal = AndroidAccountFileCleanupJournal(File(root, "account-cleanup.json"))
            journal.write("""{"terminalPosts":[{"commandId":"$id","ownerKey":"62"}],"terminalChatDirectories":[],"retainDirectories":[],"ownerKey":"61","version":2}""")
            val logout = AccountFileCleanup(journal, files)
            assertTrue(runCatching { logout.prepare { error("do not overwrite typed record") } }.exceptionOrNull() is IllegalArgumentException)
            var wiped = false
            assertTrue(runCatching { logout.finish(clearAccountRows = { wiped = true }, clearCaches = {}) }.isFailure)
            assertFalse(wiped)
            assertArrayEquals(byteArrayOf(5), File(original).readBytes())
        } finally {
            root.deleteRecursively()
        }
        Unit
    }

    private fun marker(id: String, owner: String) = PendingPostStagingCleanupEntity(id, owner, 0)

    private enum class CutAfter { MANIFEST, ROOM_WIPE, ONE_MOVE, ONE_DELETE, CACHE }
}
