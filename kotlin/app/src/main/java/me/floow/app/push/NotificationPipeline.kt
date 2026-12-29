package me.floow.app.push

import android.content.Context
import me.floow.domain.utils.Logger
import me.floow.domain.auth.AuthenticationManager

class NotificationPipeline(
	private val context: Context,
	private val renderer: ChatNotificationRenderer,
	private val ackSender: ChatPushAckSender,
	private val logger: Logger,
	private val auth: AuthenticationManager
) {
	private val deduper = ChatNotificationDeduper(context)

	fun process(payload: ChatNotificationPayload, source: ChatNotificationSource): RenderOutcome {
		if (!canProcess(payload)) return RenderOutcome.Suppressed
		val normalized = normalize(payload, source)
		val validation = validate(normalized)
		if (!validation.isValid) {
			logger.d(
				"NotificationPipeline",
				"payload_missing_fields source=${source.name} reason=${validation.reason}"
			)
			return RenderOutcome.Failed
		}
		return renderWithDurableReceipt(
			alreadyRendered = !deduper.shouldRender(normalized),
			render = { renderer.render(normalized) },
			enqueueReceipt = {
				ackSender.enqueue(normalized).also { queued ->
					if (!queued) logger.d("NotificationPipeline", "ack_enqueue_not_confirmed source=${source.name}")
				}
			},
			markRendered = { deduper.markRendered(normalized) },
		).also { outcome ->
			logger.d("NotificationPipeline", "render_outcome=${outcome.name} source=${source.name}")
		}
	}

	fun canProcess(payload: ChatNotificationPayload): Boolean = auth.isSignedIn() &&
		payload.recipientUserId != null && auth.getSelfUserIdOrNull() == payload.recipientUserId

	private fun normalize(payload: ChatNotificationPayload, source: ChatNotificationSource): ChatNotificationPayload {
		val conversationId = payload.conversationId
		val messageId = payload.messageId
		val messageText = payload.messageText.trim().ifBlank { "Новое сообщение" }
		val timestamp = normalizeTimestamp(payload.messageTimestampMs)
		val notificationId = payload.notificationId.trim().ifBlank {
			if (conversationId > 0L && messageId > 0L) {
				"chat:$conversationId:$messageId"
			} else {
				payload.notificationId
			}
		}
		val isFallback = payload.isFallback || source == ChatNotificationSource.FALLBACK
		return payload.copy(
			type = payload.type.ifBlank { "chat_message" },
			notificationId = notificationId,
			messageText = messageText,
			messageTimestampMs = timestamp,
			isFallback = isFallback,
			source = source
		)
	}

	private fun validate(payload: ChatNotificationPayload): ValidationResult {
		if (payload.type != "chat_message") {
			return ValidationResult(false, "invalid_type")
		}
		if (payload.conversationId <= 0L) {
			return ValidationResult(false, "missing_conversation_id")
		}
		if (payload.messageId <= 0L) {
			return ValidationResult(false, "missing_message_id")
		}
		if (payload.messageTimestampMs <= 0L) {
			return ValidationResult(false, "missing_message_timestamp")
		}
		return ValidationResult(true, "")
	}

	private fun normalizeTimestamp(raw: Long): Long {
		if (raw <= 0L) return System.currentTimeMillis()
		return if (raw in 1L..9_999_999_999L) raw * 1000L else raw
	}

	private data class ValidationResult(
		val isValid: Boolean,
		val reason: String
	)
}
