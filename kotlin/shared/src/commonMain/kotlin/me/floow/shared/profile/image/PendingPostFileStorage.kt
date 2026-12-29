package me.floow.shared.profile.image

interface PendingPostFileStorage {
    suspend fun saveFile(commandId: String, fileName: String, bytes: ByteArray): String
    suspend fun copyFile(commandId: String, fileName: String, sourcePath: String): String {
        val bytes = readFile(sourcePath) ?: ByteArray(0)
        return saveFile(commandId, fileName, bytes)
    }
    suspend fun readFile(absolutePath: String): ByteArray?
    suspend fun fileExists(absolutePath: String): Boolean = readFile(absolutePath) != null
    suspend fun getFileSize(absolutePath: String): Long = readFile(absolutePath)?.size?.toLong() ?: 0L
    suspend fun deleteCommandFiles(commandId: String)
    suspend fun retainCommandFiles(commandId: String, ownerKey: String) {
        error("Retaining account staging is not supported by this storage")
    }
}

internal fun isStagingDirectoryName(value: String): Boolean =
    value.isNotEmpty() && value.length <= 255 && value.any { it != '_' && it != '-' } &&
        value.all { it in '0'..'9' || it in 'A'..'Z' || it in 'a'..'z' || it == '-' || it == '_' }

internal fun isStagingOwnerKey(value: String): Boolean =
    value.isNotEmpty() && value.length <= 240 && value.length % 2 == 0 &&
        value.all { it in '0'..'9' || it in 'a'..'f' }

internal fun chatOutboxDirectory(clientMessageId: String): String =
    "chat_" + clientMessageId.map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }.joinToString("")

class InMemoryPendingPostFileStorage : PendingPostFileStorage {
    private val files = mutableMapOf<String, ByteArray>()
    private val commandDirs = mutableMapOf<String, MutableList<String>>()

    override suspend fun saveFile(commandId: String, fileName: String, bytes: ByteArray): String {
        require(isStagingDirectoryName(commandId))
        val path = "memory://$commandId/$fileName"
        files[path] = bytes
        commandDirs.getOrPut(commandId) { mutableListOf() }.add(path)
        return path
    }

    override suspend fun readFile(absolutePath: String): ByteArray? = files[absolutePath]

    override suspend fun fileExists(absolutePath: String): Boolean = files.containsKey(absolutePath)

    override suspend fun getFileSize(absolutePath: String): Long = files[absolutePath]?.size?.toLong() ?: 0L

    override suspend fun retainCommandFiles(commandId: String, ownerKey: String) {
        require(isStagingDirectoryName(commandId) && isStagingOwnerKey(ownerKey))
        val active = commandDirs[commandId] ?: return
        val retained = "memory://.retained/$ownerKey/$commandId/"
        active.forEach { path ->
            files.remove(path)?.let { files[retained + path.substringAfterLast('/')] = it }
        }
        commandDirs.remove(commandId)
    }

    override suspend fun deleteCommandFiles(commandId: String) {
        require(isStagingDirectoryName(commandId))
        commandDirs.remove(commandId)?.forEach { files.remove(it) }
    }
}

expect fun createPendingPostFileStorage(): PendingPostFileStorage
