package me.floow.shared.auth

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.dataWithBytes
import platform.Foundation.writeToFile
import platform.posix.memcpy

@OptIn(ExperimentalForeignApi::class)
private class IosAccountFileCleanupJournal : AccountFileCleanupJournal {
    private val manager = NSFileManager.defaultManager
    private val path: String
        get() = checkNotNull(manager.URLForDirectory(
            directory = NSApplicationSupportDirectory,
            inDomain = NSUserDomainMask,
            appropriateForURL = null,
            create = true,
            error = null,
        )?.path) + "/account-cleanup.json"

    override suspend fun read(): String? = withContext(Dispatchers.IO) {
        val file = path
        if (!manager.fileExistsAtPath(file)) return@withContext null
        val data = checkNotNull(NSData.create(contentsOfFile = file)) { "Unable to read account cleanup plan" }
        val bytes = ByteArray(data.length.toInt())
        if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
        bytes.decodeToString(throwOnInvalidSequence = true)
    }

    override suspend fun write(record: String): Unit = withContext(Dispatchers.IO) {
        val bytes = record.encodeToByteArray()
        val saved = bytes.usePinned {
            NSData.dataWithBytes(it.addressOf(0), bytes.size.toULong()).writeToFile(path, atomically = true)
        }
        check(saved) { "Unable to persist account cleanup plan" }
    }

    override suspend fun clear(): Unit = withContext(Dispatchers.IO) {
        val file = path
        if (manager.fileExistsAtPath(file)) {
            check(manager.removeItemAtPath(file, error = null)) { "Unable to clear account cleanup plan" }
        }
    }
}

internal actual fun createAccountFileCleanupJournal(): AccountFileCleanupJournal = IosAccountFileCleanupJournal()
