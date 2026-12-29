package me.floow.app.push

import android.content.Context

class ChatNotificationDeduper(
	private val context: Context
) {
	private val lock = Any()
	private val recent = RecipientNotificationIndex()

	fun shouldRender(payload: ChatNotificationPayload): Boolean = synchronized(lock) {
		val key = recent.seenKey(payload) ?: return@synchronized false
		if (payload.isFallback && wasSeen(key)) return@synchronized false
		recent.shouldRender(payload)
	}

	fun markRendered(payload: ChatNotificationPayload) {
		synchronized(lock) {
			val key = recent.seenKey(payload) ?: return
			recent.markRendered(payload)
			storeSeen(key)
		}
	}

	private fun wasSeen(scopedKey: String): Boolean =
		readAndPruneEntries(System.currentTimeMillis()).containsKey(scopedKey)

	private fun storeSeen(notificationId: String) {
		val normalized = notificationId.trim()
		if (normalized.isEmpty()) return
		val now = System.currentTimeMillis()
		val entries = readAndPruneEntries(now)
		entries[normalized] = now
		trimBySize(entries)
		writeEntries(entries)
	}

	private fun readAndPruneEntries(now: Long): MutableMap<String, Long> {
		val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
		val raw = prefs.getString(RECENT_IDS_KEY, "").orEmpty()
		if (raw.isBlank()) return mutableMapOf()
		val entries = mutableMapOf<String, Long>()
		var changed = false
		raw.split('|')
			.map(String::trim)
			.filter(String::isNotEmpty)
			.forEach { token ->
				val parts = token.split('@', limit = 2)
				if (parts.size != 2) {
					changed = true
					return@forEach
				}
				val id = parts[0].trim()
				val ts = parts[1].toLongOrNull() ?: 0L
				if (id.isEmpty() || ts <= 0L) {
					changed = true
					return@forEach
				}
				if (now - ts <= WINDOW_MS) {
					entries[id] = ts
				} else {
					changed = true
				}
			}
		if (changed) {
			writeEntries(entries)
		}
		return entries
	}

	private fun trimBySize(entries: MutableMap<String, Long>) {
		if (entries.size <= MAX_IDS) return
		val sorted = entries.entries.sortedBy { it.value }
		val toDrop = entries.size - MAX_IDS
		sorted.take(toDrop).forEach { entries.remove(it.key) }
	}

	private fun writeEntries(entries: Map<String, Long>) {
		val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
		val packed = entries.entries.joinToString("|") { "${it.key}@${it.value}" }
		prefs.edit().putString(RECENT_IDS_KEY, packed).apply()
	}

	private companion object {
		const val PREFS_NAME = "chat_notification_dedup"
		const val RECENT_IDS_KEY = "recipient_notification_ids_v2"
		const val MAX_IDS = 400
		const val WINDOW_MS = 5 * 60 * 1000L
	}
}

/** Pure in-memory part of the production deduper. Caller serializes access with persistence. */
internal class RecipientNotificationIndex {
    private data class Conversation(val recipient: String, val id: Long)
    private data class MessageMeta(val messageId: Long, val textHash: Int, val timestampMs: Long)
    private val recent = linkedMapOf<Conversation, MessageMeta>()

    fun seenKey(payload: ChatNotificationPayload): String? {
        val recipient = payload.recipientUserId?.takeIf(String::isNotBlank) ?: return null
        // Encode delimiter characters used by the legacy preference container.
        val encoded = java.net.URLEncoder.encode(recipient, "UTF-8")
        val id = java.net.URLEncoder.encode(payload.notificationId, "UTF-8")
        return "$encoded:$id"
    }

    private fun conversation(payload: ChatNotificationPayload): Conversation? =
        payload.recipientUserId?.takeIf(String::isNotBlank)?.let { Conversation(it, payload.conversationId) }

    fun shouldRender(payload: ChatNotificationPayload): Boolean {
        val key = conversation(payload) ?: return false
        val meta = recent[key] ?: return true
        val incomingTimestamp = payload.messageTimestampMs
        if (incomingTimestamp < meta.timestampMs) return false
        if (incomingTimestamp == meta.timestampMs) {
            if (payload.messageId < meta.messageId) return false
            if (payload.messageId == meta.messageId && payload.messageText.hashCode() == meta.textHash) return false
        }
        return true
    }

    fun markRendered(payload: ChatNotificationPayload) {
        val key = conversation(payload) ?: return
        recent.remove(key)
        recent[key] = MessageMeta(payload.messageId, payload.messageText.hashCode(), payload.messageTimestampMs)
        while (recent.size > 400) recent.remove(recent.keys.first())
    }
}
