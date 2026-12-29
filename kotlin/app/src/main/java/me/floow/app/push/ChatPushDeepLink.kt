package me.floow.app.push

import android.net.Uri
import me.floow.domain.deeplink.DeepLinkUrls

object ChatPushDeepLink {
    fun buildUri(
        conversationId: Long,
        messageId: String?,
        interlocutorId: String?,
        interlocutorName: String?,
        interlocutorAvatarUrl: String? = null,
    ): Uri? = DeepLinkUrls.chatNotificationUrl(
        conversationId, messageId, interlocutorId, interlocutorName, interlocutorAvatarUrl,
    )?.let(Uri::parse)

    fun buildRepliesUri(
        notificationSeq: String?,
        postId: String?,
        commentId: String?,
        replyToCommentId: String?,
        threadId: String?,
    ): Uri? = DeepLinkUrls.repliesNotificationUrl(
        notificationSeq, postId, commentId, replyToCommentId, threadId,
    )?.let(Uri::parse)
}
