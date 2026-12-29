package me.floow.shared.chats.ui

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.floow.database.dao.DirectChatsDao
import me.floow.database.dbo.DirectChatProgressEntity
import me.floow.domain.models.ChatForwardUnit

// Only source message identifiers, user-approved options and the stable request key
// are retained; thumbnail URLs, preview text and sender names are not stored.
@Serializable
internal data class DurableForwardRequest(
    val units: List<ChatForwardUnit>,
    val comments: Boolean,
    val requestKey: String,
) {
    fun toDraft() = ChatForwardDraft(
        units, null, "Незавершённая пересылка", null, comments, requestKey,
    )
    fun encode(): String = Json.encodeToString(serializer(), this)
    companion object {
        fun from(draft: ChatForwardDraft) = DurableForwardRequest(draft.units, draft.comments, draft.requestKey)
        fun decode(raw: String): DurableForwardRequest? = runCatching { Json.decodeFromString(serializer(), raw) }.getOrNull()
    }
}

internal suspend fun DirectChatsDao.saveForwardRequest(owner: String, target: Long, request: DurableForwardRequest): Boolean {
    if (owner.isBlank() || target <= 0L || request.units.isEmpty() || request.units.sumOf { it.messageIds.size } > 100) return false
    insertProgress(DirectChatProgressEntity(owner, target))
    return savePendingForward(owner, target, request.encode()) == 1
}
