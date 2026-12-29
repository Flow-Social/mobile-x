package me.floow.domain.deeplink

sealed interface FlowLink {
    data class Chat(
        val conversationId: Long,
        val messageId: Long? = null,
        val peerId: String? = null,
        val peerName: String? = null,
        val peerAvatarUrl: String? = null,
    ) : FlowLink
    data class Profile(val userId: String) : FlowLink
    data class Post(val postId: String) : FlowLink
    data class Comments(val postId: String, val commentId: String?, val fallbackCommentId: String?) : FlowLink
    data object Replies : FlowLink
    data object Search : FlowLink
    data object Settings : FlowLink
}

object DeepLinkUrls {
    const val BASE_URL = "https://flow.setka.cyou"
    const val GITHUB_BASE_URL = "https://flow-social.github.io"
    const val LEGACY_BASE_URL = "https://floow.me"
    val SUPPORTED_BASE_URLS = listOf(BASE_URL, GITHUB_BASE_URL, LEGACY_BASE_URL)
    private val webBases = SUPPORTED_BASE_URLS + "https://api.floow.me"
    private const val CUSTOM_BASE = "me.floow.app://"
    private val customBases = listOf(CUSTOM_BASE, "floow://")
    private val reserved = setOf("profile", "u", "user", "post", "posts", "p", "chat", "chats", "c",
        "comments", "replies", "search", "settings", "terms", "privacy")

    fun profileUrl(username: String): String = if (username.lowercase() in reserved) {
        "$BASE_URL/profile/${encode(username)}"
    } else "$BASE_URL/${encode(username)}"

    fun profileQrIntentUrl(username: String, packageName: String = "me.floow.app"): String {
        val webUrl = profileUrl(username)
        return "intent://${webUrl.removePrefix("https://")}#Intent;scheme=https;package=$packageName;" +
            "S.browser_fallback_url=${encode(webUrl)};end"
    }

    fun postUrl(postId: String, username: String?): String =
        if (username.isNullOrBlank() || username.lowercase() in reserved) "$BASE_URL/post/${encode(postId)}"
        else "$BASE_URL/${encode(username)}/${encode(postId)}"

    fun chatNotificationUrl(
        conversationId: Long, messageId: String?, peerId: String?, peerName: String?, peerAvatarUrl: String?,
    ): String? {
        if (conversationId <= 0) return null
        return notificationUrl("chat", "conversation_id" to conversationId.toString(), "message_id" to messageId,
            "interlocutor_id" to peerId, "interlocutor_name" to peerName, "interlocutor_avatar_url" to peerAvatarUrl)
    }

    fun repliesNotificationUrl(
        sequence: String?, postId: String?, commentId: String?, fallbackId: String?, threadId: String?,
    ): String? {
        if (sequence.positiveLong() == null && listOf(postId, commentId, threadId).all { it.isNullOrBlank() }) return null
        return notificationUrl("replies", "notification_seq" to sequence, "post_id" to postId, "comment_id" to commentId,
            "reply_to_comment_id" to fallbackId, "thread_id" to threadId)
    }

    fun notificationTarget(fields: Map<String, String>): FlowLink? {
        val explicit = fields["deep_link"] ?: fields["url"] ?: fields["link"]
        val post = fields["post_id"]?.takeIf(String::isNotBlank)
        val conversation = fields["conversation_id"].positiveLong()
        if (conversation != null) {
            val parsed = explicit?.let(::parse) as? FlowLink.Chat
            return FlowLink.Chat(
                conversation, fields["message_id"].positiveLong() ?: parsed?.messageId,
                fields["sender_id"] ?: parsed?.peerId, fields["sender_name"] ?: parsed?.peerName,
                fields["sender_avatar_url"] ?: parsed?.peerAvatarUrl,
            )
        }
        if (fields["type"]?.lowercase() in setOf("reply", "replies", "comment_reply") ||
            !fields["comment_id"].isNullOrBlank() || !fields["thread_id"].isNullOrBlank() ||
            fields["notification_seq"].positiveLong() != null
        ) {
            val comment = fields["comment_id"] ?: fields["thread_id"]
            if (post != null && !comment.isNullOrBlank()) {
                return FlowLink.Comments(post, comment, fields["reply_to_comment_id"] ?: fields["thread_id"])
            }
            return explicit?.let(::parse) ?: FlowLink.Replies
        }
        return explicit?.let(::parse) ?: post?.let { FlowLink.Post(it) }
            ?: fields["user_id"]?.takeIf(String::isNotBlank)?.let { FlowLink.Profile(it) }
    }

    fun isSupportedWebUrl(url: String): Boolean = webBases.any { base ->
        url.equals(base, ignoreCase = true) || url.startsWith("$base/", ignoreCase = true)
    }

    fun parse(url: String): FlowLink? {
        val clean = url.trim()
        if (clean.length !in 1..8192) return null
        val web = when {
            clean.startsWith("intent://", ignoreCase = true) &&
                clean.substringAfter("#Intent;", "").startsWith("scheme=https;") ->
                "https://" + clean.substring(9).substringBefore('#')
            else -> clean
        }
        val custom = customBases.firstOrNull { web.startsWith(it, ignoreCase = true) }
        val base = webBases.firstOrNull { web.startsWith("$it/", ignoreCase = true) }
        val relative = when {
            custom != null -> web.substring(custom.length)
            base != null -> web.substring(base.length + 1)
            else -> return null
        }.substringBefore('#')
        val rawPath = relative.substringBefore('?')
        val segments = rawPath.trim('/').split('/')
            .filter(String::isNotBlank).map { decode(it) ?: return null }
        val head = segments.firstOrNull()?.lowercase() ?: return null
        val second = segments.getOrNull(1)
        val third = segments.getOrNull(2)
        val query = relative.substringAfter('?', "").split('&').mapNotNull { entry ->
            val separator = entry.indexOf('=')
            if (separator <= 0) return@mapNotNull null
            val key = decode(entry.substring(0, separator), plusAsSpace = true) ?: return@mapNotNull null
            val value = decode(entry.substring(separator + 1), plusAsSpace = true)?.takeIf(String::isNotBlank)
                ?: return@mapNotNull null
            key to value
        }.toMap()
        fun comments(postId: String) = FlowLink.Comments(
            postId, query["comment_id"] ?: third ?: query["thread_id"],
            query["reply_to_comment_id"] ?: query["thread_id"],
        )

        return when (head) {
            "chat", "chats", "c" -> (second.positiveLong() ?: query["conversation_id"].positiveLong())?.let {
                FlowLink.Chat(it, query["message_id"].positiveLong() ?: third.positiveLong(),
                    query["interlocutor_id"], query["interlocutor_name"], query["interlocutor_avatar_url"])
            }
            "post", "posts", "p" -> (second ?: query["post_id"])?.let { FlowLink.Post(it) }
            "profile", "u", "user" -> FlowLink.Profile(second ?: query["user_id"] ?: "self")
            "comments" -> (second ?: query["post_id"])?.let(::comments)
            "replies" -> query["post_id"]?.let(::comments) ?: FlowLink.Replies
            "search" -> if (segments.size == 1) FlowLink.Search else null
            "settings" -> if (segments.size == 1) FlowLink.Settings else null
            "terms", "privacy" -> null
            else -> if (base != null) when (segments.size) {
                1 -> if (rawPath.startsWith('/')) FlowLink.Post(segments[0]) else FlowLink.Profile(segments[0])
                2 -> FlowLink.Post(segments[1])
                else -> null
            } else null
        }
    }

    private fun notificationUrl(path: String, vararg fields: Pair<String, String?>): String =
        "$CUSTOM_BASE$path?source=notification" + fields.mapNotNull { (key, value) ->
            value?.trim()?.takeIf(String::isNotEmpty)?.let { "&$key=${encode(it)}" }
        }.joinToString("")

    private fun String?.positiveLong(): Long? = this?.trim()?.toLongOrNull()?.takeIf { it > 0L }

    private fun encode(value: String): String = buildString {
        for (byte in value.encodeToByteArray()) {
            val b = byte.toInt() and 0xff
            if (b in 48..57 || b in 65..90 || b in 97..122 || b.toChar() in "-._~") {
                append(b.toChar())
            } else {
                append('%')
                append("0123456789ABCDEF"[b ushr 4])
                append("0123456789ABCDEF"[b and 0xf])
            }
        }
    }

    private fun decode(value: String, plusAsSpace: Boolean = false): String? {
        val input = value.encodeToByteArray()
        val decoded = ByteArray(input.size)
        var read = 0
        var write = 0
        while (read < input.size) {
            val next = input[read++].toInt().toChar()
            decoded[write++] = when {
                next == '%' -> {
                    val high = input.getOrNull(read++)?.toInt()?.toChar()?.digitToIntOrNull(16) ?: return null
                    val low = input.getOrNull(read++)?.toInt()?.toChar()?.digitToIntOrNull(16) ?: return null
                    ((high shl 4) + low).toByte()
                }
                next == '+' && plusAsSpace -> ' '.code.toByte()
                else -> input[read - 1]
            }
        }
        return runCatching { decoded.decodeToString(endIndex = write, throwOnInvalidSequence = true) }
            .getOrNull()?.takeUnless { text -> text.any { it.isISOControl() } }
    }
}
