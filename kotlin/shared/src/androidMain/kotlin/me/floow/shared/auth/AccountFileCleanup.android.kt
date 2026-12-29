package me.floow.shared.auth

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.floow.database.AndroidDatabaseContext

internal class AndroidAccountFileCleanupJournal(private val record: File) : AccountFileCleanupJournal {
    override suspend fun read(): String? = withContext(Dispatchers.IO) {
        if (record.exists()) record.readText() else null
    }

    override suspend fun write(record: String): Unit = withContext(Dispatchers.IO) {
        val next = File(this@AndroidAccountFileCleanupJournal.record.parentFile, "account-cleanup.next")
        FileOutputStream(next).use { output ->
            output.write(record.encodeToByteArray())
            output.fd.sync()
        }
        Files.move(next.toPath(), this@AndroidAccountFileCleanupJournal.record.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }

    override suspend fun clear(): Unit = withContext(Dispatchers.IO) {
        Files.deleteIfExists(record.toPath())
    }
}

internal actual fun createAccountFileCleanupJournal(): AccountFileCleanupJournal =
    AndroidAccountFileCleanupJournal(File(AndroidDatabaseContext.get().noBackupFilesDir, "account-cleanup.json"))
