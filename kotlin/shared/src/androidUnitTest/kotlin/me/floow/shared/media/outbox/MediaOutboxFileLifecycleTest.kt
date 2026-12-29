package me.floow.shared.media.outbox

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import me.floow.shared.profile.image.AndroidPendingPostFileStorage
import me.floow.shared.profile.image.PendingPostFileStorage
import me.floow.shared.profile.image.chatOutboxDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaOutboxFileLifecycleTest {
    @Test
    fun terminalCleanupUsesRealFilesAndRetriesWithoutTouchingLiveOrUnadoptedDraft() = runBlocking {
        val root = Files.createTempDirectory("flow-outbox-files-test").toFile()
        try {
            val files = AndroidPendingPostFileStorage(root)
            val ids = listOf("sent", "cancelled-a", "cancelled-b", "retryable", "rv_a_chat_draft")
            val local = ids.associateWith { id -> files.saveFile(chatOutboxDirectory(id), "circle.mp4", byteArrayOf(1, 2)) }
            val marked = mutableListOf<String>()
            val failing = object : PendingPostFileStorage by files {
                override suspend fun deleteCommandFiles(commandId: String) {
                    if (commandId == chatOutboxDirectory("cancelled-b")) throw IOException("synthetic filesystem error")
                    files.deleteCommandFiles(commandId)
                }
            }

            removeCommittedMediaFiles(failing, ids.take(3)) { marked += it }
            assertEquals(listOf("sent", "cancelled-a"), marked)
            for (id in ids.take(2)) assertFalse(File(local.getValue(id)).exists())
            for (id in ids.drop(2)) assertTrue(File(local.getValue(id)).exists())
            removeCommittedMediaFiles(files, listOf("cancelled-b")) { marked += it }
            assertEquals(ids.take(3), marked)
            assertFalse(File(local.getValue("cancelled-b")).exists())
            assertTrue(File(local.getValue("rv_a_chat_draft")).exists())
        } finally {
            root.deleteRecursively()
        }
        Unit
    }
}
