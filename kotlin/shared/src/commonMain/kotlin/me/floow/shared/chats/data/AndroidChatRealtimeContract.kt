package me.floow.shared.chats.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import me.floow.domain.data.UpdateDataResponse
import me.floow.domain.data.repos.ChatsRepository
import me.floow.domain.models.DirectChatRealtimeEvent
import me.floow.domain.models.MessageDeliveryStatus
import me.floow.shared.chats.model.ChatDeliveryState
import me.floow.shared.chats.model.ChatMessageContent
import me.floow.shared.chats.model.ChatMessageItemModel
import me.floow.shared.chats.model.VideoUploadState
import me.floow.shared.chats.uilogic.direct.ChatRealtimeContract
import me.floow.shared.chats.uilogic.direct.ChatRealtimeEvent
import me.floow.shared.chats.uilogic.direct.RealtimeConnectionState

class AndroidChatRealtimeContract(
	private val chatsRepository: ChatsRepository,
	private val authenticationManager: me.floow.domain.auth.AuthenticationManager,
	private val presenceRepository: me.floow.domain.data.repos.PresenceRepository,
) : ChatRealtimeContract {
	override val connectionState = MutableStateFlow<RealtimeConnectionState>(RealtimeConnectionState.Idle)

	override fun observeConversation(conversationId: Long, afterSeq: Long): Flow<ChatRealtimeEvent> {
		val selfUserId = authenticationManager.getSelfUserIdOrNull()
		val upstream = if (selfUserId.isNullOrBlank()) {
			chatsRepository.subscribeConversation(conversationId, afterSeq)
		} else {
			chatsRepository.subscribeConversationWithCheckpoint(selfUserId, conversationId, afterSeq)
		}
		return upstream.map { event ->
			event.toSharedEvent(selfUserId)
		}
	}

	override suspend fun setTyping(conversationId: Long, isTyping: Boolean, action: String): Result<Unit> = runCatching {
		when (chatsRepository.sendTyping(conversationId, isTyping, action)) {
			is UpdateDataResponse.Success -> Unit
			is UpdateDataResponse.Failure -> error("failed to update typing")
		}
	}
}

private fun DirectChatRealtimeEvent.toSharedEvent(selfUserId: String?): ChatRealtimeEvent = when (this) {
	is DirectChatRealtimeEvent.MessageCreated -> ChatRealtimeEvent.MessageUpserted(
		message = message.toItemModel(selfUserId),
		peerLastReadMessageId = null,
        animateEntry = !isReplay,
	)
	is DirectChatRealtimeEvent.MessageUpdated -> ChatRealtimeEvent.MessageUpserted(
		message = message.toItemModel(selfUserId),
		peerLastReadMessageId = null,
        isNew = false,
	)
	is DirectChatRealtimeEvent.MessagePinnedUpdated -> ChatRealtimeEvent.MessagePinned(
		messageId = message.id,
		isPinned = isPinned,
	)
	is DirectChatRealtimeEvent.MessageDeleted -> ChatRealtimeEvent.MessageDeleted(deletedMessageId)
	is DirectChatRealtimeEvent.ReadUpToUpdated -> {
		val updatedMessageId = actorLastReadMessageId
		if (actorUserId == selfUserId || updatedMessageId == null) {
			ChatRealtimeEvent.OwnReadUpdated
		} else {
			ChatRealtimeEvent.PeerReadUpdated(updatedMessageId)
		}
	}
	is DirectChatRealtimeEvent.Typing -> ChatRealtimeEvent.TypingUpdated(
		actorUserId = actorUserId,
		displayName = "",
		isTyping = isTyping,
		action = action,
		typingTtlMs = typingTtlMs,
	)
	is DirectChatRealtimeEvent.ConversationDeleted -> ChatRealtimeEvent.ConversationDeleted(actorUserId)
	is DirectChatRealtimeEvent.Hello -> ChatRealtimeEvent.Hello(
		lastReadMessageId = lastReadMessageId,
		unreadCount = unreadCount,
		maxMessageId = maxMessageId,
		peerLastReadMessageId = peerLastReadMessageId,
	)
	is DirectChatRealtimeEvent.ResyncRequired -> ChatRealtimeEvent.ResyncRequired
}
