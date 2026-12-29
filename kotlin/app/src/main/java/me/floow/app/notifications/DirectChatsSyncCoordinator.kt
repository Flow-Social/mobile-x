package me.floow.app.notifications

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.coroutineScope
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.auth.models.AuthState
import me.floow.domain.auth.models.AuthenticationResult
import kotlinx.coroutines.launch
import me.floow.app.push.ChatNotificationPayload
import me.floow.app.push.NotificationPipeline
import me.floow.app.push.ChatNotificationSource
import me.floow.domain.data.repos.ChatsRepository
import me.floow.domain.models.DirectChatRealtimeEvent
import me.floow.domain.utils.Logger

class DirectChatsSyncCoordinator(
	private val chatsRepository: ChatsRepository,
	private val notificationPipeline: NotificationPipeline,
	private val refreshOrchestrator: DirectChatsRefreshOrchestrator,
	private val logger: Logger,
	private val authenticationManager: AuthenticationManager
) {
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
	private var realtimeJob: Job? = null
	private var isStarted: Boolean = false

	private fun signedToken(state: AuthState = authenticationManager.authenticationStateFlow.value): String? =
		((state as? AuthState.HasResult)?.authenticationResult as? AuthenticationResult.Success)
			?.takeUnless { it.isRegistration }?.token

	fun start() {
		if (isStarted) return
		isStarted = true
		realtimeJob = scope.launch {
			combine(authenticationManager.authenticationStateFlow, chatsRepository.accountSessionGeneration ?: flowOf(0L)) { auth, generation ->
				signedToken(auth) to generation
			}.distinctUntilChanged()
				.collectLatest { (token, generation) ->
					if (token == null) return@collectLatest
					fun isCurrentSession(): Boolean = signedToken() == token &&
						(chatsRepository.accountSessionGeneration?.value ?: 0L) == generation
					coroutineScope {
						launch {
							chatsRepository.withAccountWork {
								if (isCurrentSession()) chatsRepository.getConversations(limit = 50, cursor = null)
							}
						}
						chatsRepository.subscribeAllConversations(afterSeq = 0L, replayLimit = 200).collect { event ->
							chatsRepository.withAccountWork {
								if (!isCurrentSession()) return@withAccountWork
								when (event) {
									is DirectChatRealtimeEvent.MessageCreated -> {
										if (event.isReplay) return@withAccountWork
										refreshOrchestrator.onIncomingMessage(event.conversationId, "ws")
										if (!isCurrentSession()) return@withAccountWork
										val currentUserId = authenticationManager.getSelfUserIdOrNull()
										if (currentUserId.isNullOrBlank() || event.message.sender.id == currentUserId || event.isMuted) {
											return@withAccountWork
										}
										buildPayloadFromEvent(event)?.let { notificationPipeline.process(it, ChatNotificationSource.WS) }
									}
									is DirectChatRealtimeEvent.ResyncRequired -> {
										logger.d("DirectChatsSyncCoordinator", "realtime_resync_required conversation_id=${event.conversationId}")
										refreshOrchestrator.onResyncRequired(
											conversationId = event.conversationId.takeIf { it > 0L },
											source = "ws_resync",
										)
									}
									else -> Unit
								}
							}
						}
					}
				}
		}
	}

	fun stop() {
		isStarted = false
		realtimeJob?.cancel()
		realtimeJob = null
		scope.coroutineContext.cancelChildren()
	}

	private fun buildPayloadFromEvent(event: DirectChatRealtimeEvent.MessageCreated): ChatNotificationPayload? {
		val message = event.message
		val conversationId = event.conversationId.takeIf { it > 0L } ?: return null
		val messageId = message.id.takeIf { it > 0L } ?: return null
		val text = message.text.trim().ifBlank { "Новое сообщение" }
		val timestampMs = normalizeTimestamp(message.createdAt).takeIf { it > 0L } ?: System.currentTimeMillis()
		val notificationId = "chat:$conversationId:$messageId"
		return ChatNotificationPayload(
			type = "chat_message",
			notificationId = notificationId,
			conversationId = conversationId,
			messageId = messageId,
			senderId = message.sender.id,
			senderName = message.sender.name?.takeIf(String::isNotEmpty) ?: message.sender.username,
			senderAvatarUrl = message.sender.avatarUrl,
			messageText = text,
			messageTimestampMs = timestampMs,
			isGroup = false,
			conversationTitle = null,
			isFallback = false,
			source = ChatNotificationSource.WS,
			recipientUserId = authenticationManager.getSelfUserIdOrNull()
		)
	}

	private fun normalizeTimestamp(raw: Long): Long {
		return if (raw in 1L..9_999_999_999L) raw * 1000L else raw
	}
}
