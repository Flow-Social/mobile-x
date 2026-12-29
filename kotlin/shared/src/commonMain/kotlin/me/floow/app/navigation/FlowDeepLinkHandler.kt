package me.floow.app.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import me.floow.domain.deeplink.DeepLinkUrls
import me.floow.domain.deeplink.FlowLink

internal class PendingFlowLinks {
    class Entry(val link: FlowLink, val recipientUserId: String?)

    private val pending = MutableStateFlow<List<Entry>>(emptyList())
    val entries = pending.asStateFlow()

    fun offer(link: FlowLink, recipientUserId: String? = null) {
        val entry = Entry(link, recipientUserId)
        pending.update { current ->
            val previous = current.lastOrNull()
            if (previous != null && previous.link == link && previous.recipientUserId == recipientUserId) current
            else (current + entry).takeLast(16)
        }
    }

    fun acknowledge(entry: Entry) {
        pending.update { it.filterNot { candidate -> candidate === entry } }
    }

    fun clear() { pending.value = emptyList() }
}

object FlowDeepLinkHandler {
    internal val pending = PendingFlowLinks()

    fun openUri(uriString: String) {
        DeepLinkUrls.parse(uriString)?.let { pending.offer(it) }
    }
}

fun handleOpenUrl(urlString: String) {
    FlowDeepLinkHandler.openUri(urlString)
}

fun handlePushLink(fields: Map<String, String>) {
    DeepLinkUrls.notificationTarget(fields)?.let { link ->
        FlowDeepLinkHandler.pending.offer(link, fields["recipient_user_id"]?.takeIf(String::isNotBlank))
    }
}

internal fun FlowLink.toSubscreen(): FlowSubscreen = when (this) {
    is FlowLink.Chat -> FlowSubscreen.DirectChat(
        conversationId = conversationId,
        peerUserId = peerId.orEmpty(),
        peerDisplayName = peerName.orEmpty(),
        peerAvatarUrl = peerAvatarUrl,
        anchorMessageId = messageId,
    )
    is FlowLink.Profile -> FlowSubscreen.Profile(userId = userId)
    is FlowLink.Post -> FlowSubscreen.PostDetail(postId = postId, presentation = PostPresentation.FullScreen)
    is FlowLink.Comments -> FlowSubscreen.Comments(postId, commentId, fallbackCommentId)
    FlowLink.Replies -> FlowSubscreen.Replies
    FlowLink.Search -> FlowSubscreen.SearchUsers
    FlowLink.Settings -> FlowSubscreen.Settings
}
