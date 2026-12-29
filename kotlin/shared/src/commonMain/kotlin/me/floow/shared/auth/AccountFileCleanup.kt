package me.floow.shared.auth

import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import me.floow.database.dbo.PendingPostStagingCleanupEntity
import me.floow.shared.chats.uilogic.direct.videoDraftOwnerPrefix
import me.floow.shared.profile.image.PendingPostFileStorage
import me.floow.shared.profile.image.isStagingDirectoryName
import me.floow.shared.profile.image.isStagingOwnerKey

@Serializable
internal data class LogoutTerminalPost(val commandId: String, val ownerKey: String)

/** Outside Room, so the exact owner-checked terminal targets survive the session wipe. */
@Serializable
internal data class AccountFileCleanupPlan(
    val terminalPosts: List<LogoutTerminalPost>,
    val terminalChatDirectories: List<String>,
    val retainDirectories: List<String>,
    val ownerKey: String?,
    @Required val version: Int = 2,
) {
    val deleteDirectories: List<String> get() = terminalPosts.map { it.commandId } + terminalChatDirectories

    fun departingPostOwner(): String? = ownerKey?.chunked(2)?.map { it.toInt(16).toByte() }
        ?.toByteArray()?.decodeToString(throwOnInvalidSequence = true)

    fun checkSafe(): AccountFileCleanupPlan = apply {
        require(version == 2)
        require(ownerKey == null || isStagingOwnerKey(ownerKey))
        require(ownerKey != null || (deleteDirectories.isEmpty() && retainDirectories.isEmpty()))
        require(terminalPosts.all { isPostStagingDirectory(it.commandId) && it.ownerKey == ownerKey })
        require(terminalChatDirectories.all {
            isStagingDirectoryName(it) && it.startsWith(chatPrefix) && isOwnedNativeOrRegularChat(it, ownerKey)
        })
        val deletes = deleteDirectories.toHashSet()
        require(retainDirectories.all { isStagingDirectoryName(it) && it !in deletes && !it.startsWith(nativeDraftPrefix) })
    }
}

private const val chatPrefix = "chat_"
private const val nativeDraftPrefix = "chat_rv_"

private fun isPostStagingDirectory(directory: String): Boolean =
    isStagingDirectoryName(directory) && !directory.startsWith(chatPrefix)

private fun isOwnedNativeOrRegularChat(directory: String, ownerKey: String?): Boolean =
    !directory.startsWith(nativeDraftPrefix) || ownerKey != null && directory.startsWith("${nativeDraftPrefix}${ownerKey}_")

internal fun planAccountFileCleanup(
    owner: String?,
    activeDirectories: Collection<String>,
    terminalPostMarkers: Collection<PendingPostStagingCleanupEntity>,
    terminalChatDirectories: Collection<String>,
): AccountFileCleanupPlan {
    val ownerKey = owner?.takeIf(String::isNotBlank)?.let {
        videoDraftOwnerPrefix(it).removePrefix("rv_").removeSuffix("_").takeIf(::isStagingOwnerKey)
    } ?: return AccountFileCleanupPlan(emptyList(), emptyList(), emptyList(), ownerKey = null)
    val active = activeDirectories.filter(::isStagingDirectoryName).toHashSet()
    return AccountFileCleanupPlan(
        terminalPosts = terminalPostMarkers.asSequence()
            .filter { it.ownerId == owner && isPostStagingDirectory(it.commandId) && it.commandId !in active }
            .map { LogoutTerminalPost(it.commandId, ownerKey) }
            .distinct().sortedBy { it.commandId }.toList(),
        terminalChatDirectories = terminalChatDirectories.asSequence()
            .filter { isStagingDirectoryName(it) && it.startsWith(chatPrefix) && it !in active }
            .filter { isOwnedNativeOrRegularChat(it, ownerKey) }
            .distinct().sorted().toList(),
        // Native drafts already have an account/destination-scoped recovery path.
        // Leave those (including unregistered/actively finalizing ones) where their
        // own recorder can recover them. Put other known active staging in an
        // inert owner namespace; preserve the bytes without preserving a send job.
        retainDirectories = active.filterNot { it.startsWith(nativeDraftPrefix) }.sorted(),
        ownerKey = ownerKey,
    ).checkSafe()
}

@Serializable
private data class LegacyAccountFileCleanupPlan(
    val deleteDirectories: List<String>,
    val retainDirectories: List<String>,
    val ownerKey: String?,
)

internal interface AccountFileCleanupJournal {
    suspend fun read(): String?
    /** A successful return must mean the complete record survives a process exit. */
    suspend fun write(record: String)
    suspend fun clear()
}

internal expect fun createAccountFileCleanupJournal(): AccountFileCleanupJournal

internal class AccountFileCleanup(
    private val journal: AccountFileCleanupJournal,
    private val files: PendingPostFileStorage,
) {
    private suspend fun readPlan(): AccountFileCleanupPlan? = journal.read()?.let {
        if ("version" !in Json.parseToJsonElement(it).jsonObject) {
            // The old record mixed post and chat targets, and some may belong to a
            // different account. Validate the old format but never replay its paths.
            // Before the wipe the DB can still prove ownership; after it, keep files
            // whose ownership can no longer be proved.
            Json.decodeFromString<LegacyAccountFileCleanupPlan>(it)
            null
        } else Json.decodeFromString<AccountFileCleanupPlan>(it).checkSafe()
    }

    suspend fun prepare(buildPlan: suspend () -> AccountFileCleanupPlan) {
        // After a crash the original typed plan, not the now-empty DB, is authoritative.
        if (readPlan() == null) journal.write(Json.encodeToString(buildPlan().checkSafe()))
    }

    suspend fun finish(clearAccountRows: suspend (AccountFileCleanupPlan) -> Unit, clearCaches: suspend () -> Unit) {
        val plan = checkNotNull(readPlan()) { "Account cleanup plan was not persisted" }
        clearAccountRows(plan)
        plan.retainDirectories.forEach { files.retainCommandFiles(it, checkNotNull(plan.ownerKey)) }
        plan.deleteDirectories.forEach { files.deleteCommandFiles(it) }
        clearCaches()
        // Failed operations leave the journal intact for idempotent retry.
        journal.clear()
    }
}
