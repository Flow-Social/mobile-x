package me.floow.shared.profile.image

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.floow.database.AndroidDatabaseContext
import me.floow.shared.auth.AndroidTokenContext
import org.koin.mp.KoinPlatformTools
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.Comparator

class AndroidPendingPostFileStorage(
    private val baseDir: File,
) : PendingPostFileStorage {

    override suspend fun saveFile(commandId: String, fileName: String, bytes: ByteArray): String = withContext(Dispatchers.IO) {
        require(isStagingDirectoryName(commandId))
        val commandDir = File(baseDir, commandId)
        if (!commandDir.exists()) {
            commandDir.mkdirs()
        }
        val target = File(commandDir, fileName)
        target.writeBytes(bytes)
        target.absolutePath
    }

    override suspend fun copyFile(commandId: String, fileName: String, sourcePath: String): String = withContext(Dispatchers.IO) {
        require(isStagingDirectoryName(commandId))
        val commandDir = File(baseDir, commandId)
        if (!commandDir.exists()) {
            commandDir.mkdirs()
        }
        val target = File(commandDir, fileName)
        val cleanPath = if (sourcePath.startsWith("file://")) sourcePath.removePrefix("file://") else sourcePath
        val sourceFile = File(cleanPath)
        if (sourceFile.exists() && sourceFile.isFile) {
            sourceFile.copyTo(target, overwrite = true)
        } else if (sourcePath.startsWith("content://")) {
            val context = AndroidDatabaseContext.get()
            val uri = android.net.Uri.parse(sourcePath)
            val copied = runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { output ->
                        input.copyTo(output)
                    }
                    true
                } ?: false
            }.getOrDefault(false)
            if (!copied || !target.exists()) {
                target.delete()
                error("Unable to copy selected file to outbox")
            }
        } else {
            error("Outbox source file is unavailable")
        }
        target.absolutePath
    }

    override suspend fun readFile(absolutePath: String): ByteArray? = withContext(Dispatchers.IO) {
        val file = File(absolutePath)
        if (!file.exists() || !file.isFile) return@withContext null
        file.readBytes()
    }

    override suspend fun fileExists(absolutePath: String): Boolean = withContext(Dispatchers.IO) {
        val file = File(absolutePath)
        file.exists() && file.isFile
    }

    override suspend fun getFileSize(absolutePath: String): Long = withContext(Dispatchers.IO) {
        val file = File(absolutePath)
        if (file.exists() && file.isFile) file.length() else 0L
    }

    override suspend fun deleteCommandFiles(commandId: String): Unit = withContext(Dispatchers.IO) {
        require(isStagingDirectoryName(commandId))
        val root = baseDir.toPath()
        check(!Files.isSymbolicLink(root))
        val directory = root.resolve(commandId)
        if (Files.notExists(directory, NOFOLLOW_LINKS)) return@withContext
        // NIO walk does not follow directory or child symlinks. Delete only the
        // app-private entry, never the link target or a caller-provided source path.
        Files.walk(directory).use { entries ->
            entries.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
        check(Files.notExists(directory, NOFOLLOW_LINKS)) { "Outbox files could not be removed" }
    }

    override suspend fun retainCommandFiles(commandId: String, ownerKey: String): Unit = withContext(Dispatchers.IO) {
        require(isStagingDirectoryName(commandId) && isStagingOwnerKey(ownerKey))
        val root = baseDir.toPath()
        check(!Files.isSymbolicLink(root))
        val source = root.resolve(commandId)
        if (Files.notExists(source, NOFOLLOW_LINKS)) return@withContext
        check(Files.isDirectory(source, NOFOLLOW_LINKS)) { "Expected a staging directory" }
        val archive = root.resolve(".retained")
        check(!Files.isSymbolicLink(archive))
        val owner = archive.resolve(ownerKey)
        check(!Files.isSymbolicLink(owner))
        Files.createDirectories(owner)
        val target = owner.resolve(commandId)
        check(Files.notExists(target, NOFOLLOW_LINKS)) { "Retained staging already exists" }
        Files.move(source, target, ATOMIC_MOVE)
    }
}

actual fun createPendingPostFileStorage(): PendingPostFileStorage {
    val context = runCatching { AndroidDatabaseContext.get() }.getOrNull()
        ?: AndroidTokenContext.get()
        ?: KoinPlatformTools.defaultContext().getOrNull()?.getOrNull<Context>()

    return if (context != null) {
        val baseDir = File(context.filesDir, "pending_posts")
        if (!baseDir.exists()) baseDir.mkdirs()
        AndroidPendingPostFileStorage(baseDir)
    } else {
        InMemoryPendingPostFileStorage()
    }
}
