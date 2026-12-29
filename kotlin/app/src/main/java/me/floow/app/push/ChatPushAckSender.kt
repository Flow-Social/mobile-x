package me.floow.app.push

import android.content.Context

class ChatPushAckSender(private val context: Context) {
    fun enqueue(payload: ChatNotificationPayload): Boolean {
        // WorkManager owns the ACK until HTTP confirms server-side processing.
        // An offer to the WebSocket send channel is not a delivery receipt.
        return PushAckScheduler.enqueue(
            context = context,
            notificationId = payload.notificationId,
            conversationId = payload.conversationId,
            messageId = payload.messageId,
            deviceToken = PushTokenStorage.get(context),
            recipientUserId = payload.recipientUserId,
        )
    }
}
