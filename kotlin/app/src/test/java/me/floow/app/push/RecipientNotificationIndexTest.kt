package me.floow.app.push

import org.junit.Assert.*
import org.junit.Test

class RecipientNotificationIndexTest {
    private fun payload(recipient: String?) = ChatNotificationPayload(
        type = "chat_message", notificationId = "chat:1:2", conversationId = 1, messageId = 2,
        senderId = "sender", senderName = null, senderAvatarUrl = null, messageText = "synthetic",
        messageTimestampMs = 100L, isGroup = false, conversationTitle = null, isFallback = false,
        source = ChatNotificationSource.WS, recipientUserId = recipient,
    )

    @Test fun sameConversationAndNotificationAcrossAccountsRemainIndependent() {
        val index = RecipientNotificationIndex()
        val a = payload("a")
        val b = payload("b")
        assertTrue(index.shouldRender(a))
        index.markRendered(a)
        assertFalse(index.shouldRender(a))
        assertTrue(index.shouldRender(b))
        assertNotEquals(index.seenKey(a), index.seenKey(b))
        assertNull(index.seenKey(payload(null)))
        assertFalse(index.shouldRender(payload(null)))
    }
}
