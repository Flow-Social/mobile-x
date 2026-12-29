package me.floow.data.repos

import me.floow.domain.models.DirectChatMessage
import me.floow.domain.models.DirectChatOutboxCommand

/**
 * A legacy omitted client id is accepted only from HTTP 2xx for this specific
 * singleton send or its auth-scoped exact-key lookup. Do not infer identity from
 * a 409 body, a timeline page or WebSocket delivery.
 */
internal fun DirectChatMessage.matchesTextOutgoingAcknowledgement(
    command: DirectChatOutboxCommand,
    selfUserId: String?,
    requestBound: Boolean,
): Boolean {
    if (id <= 0L || conversationId != command.conversationId || media != null ||
        (!contentType.isNullOrBlank() && contentType != "text") ||
        (selfUserId != null && sender.id != selfUserId)
    ) return false
    val echoedId = clientMessageId?.trim()?.takeIf(String::isNotEmpty)
    if (echoedId != null) return echoedId == command.clientMessageId
    return requestBound && !selfUserId.isNullOrBlank() && sender.id == selfUserId &&
        text == command.text.trim() &&
        replyToMessageId?.takeIf { it > 0L } == command.replyToMessageId?.takeIf { it > 0L }
}
