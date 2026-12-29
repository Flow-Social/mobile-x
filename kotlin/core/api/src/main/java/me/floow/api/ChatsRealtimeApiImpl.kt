package me.floow.api

import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import me.floow.api.chats.booleanOrNullFlexible
import me.floow.api.chats.buildChatsApiBaseUrl
import me.floow.api.chats.longOrNullFlexible
import me.floow.api.chats.objectOrNull
import me.floow.api.chats.stringOrNull
import me.floow.api.chats.stringOrNullFlexible
import me.floow.api.chats.toChatMessageItemOrNull
import me.floow.api.util.ApiConfig
import me.floow.api.util.HttpClientProvider
import me.floow.api.util.JsonSerializer
import me.floow.api.util.collectTimelineSocket
import me.floow.api.util.extensions.addAuthTokenHeader
import me.floow.domain.api.ChatsRealtimeApi
import me.floow.domain.api.models.ChatsRealtimeEvent
import me.floow.domain.api.models.PushAckRequest
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.auth.models.AuthState
import me.floow.domain.auth.models.AuthenticationResult
import me.floow.domain.lifecycle.AppLifecycleBridge
import me.floow.domain.network.NetworkMonitor
import me.floow.domain.utils.Logger
import me.floow.domain.realtime.RealtimeTransportPolicy
import me.floow.domain.realtime.mergeRealtimeCursor

private const val REALTIME_EVENT_HELLO = "hello"
private const val REALTIME_EVENT_MESSAGE_CREATED = "message_created"
private const val REALTIME_EVENT_MESSAGE_UPDATED = "message_updated"
private const val REALTIME_EVENT_MESSAGE_DELETED = "message_deleted"
private const val REALTIME_EVENT_MESSAGE_PINNED_UPDATED = "message_pinned_updated"
private const val REALTIME_EVENT_READ_UP_TO_UPDATED = "read_up_to_updated"
private const val REALTIME_EVENT_TYPING = "typing"
private const val REALTIME_EVENT_CONVERSATION_DELETED = "conversation_deleted"
private const val REALTIME_EVENT_RESYNC_REQUIRED = "resync_required"

private const val DEFAULT_REALTIME_REPLAY_LIMIT = 200
private const val MAX_REALTIME_REPLAY_LIMIT = 500

class ChatsRealtimeApiImpl(
	config: ApiConfig,
	private val logger: Logger,
	private val authenticationManager: AuthenticationManager,
	httpClientProvider: HttpClientProvider,
	private val networkMonitor: NetworkMonitor? = null
) : ChatsRealtimeApi {
	private val httpClient = httpClientProvider.getClientWithoutHttpCache()
	private val wsUrl = buildChatsRealtimeWsUrl(config.apiUrl)
	private data class AccountSocket(val token: String, val socket: WebSocketSession)
	private val sessionRef = MutableStateFlow<AccountSocket?>(null)

	private fun signedToken(): String? =
		((authenticationManager.authenticationStateFlow.value as? AuthState.HasResult)?.authenticationResult as? AuthenticationResult.Success)
			?.takeUnless { it.isRegistration }?.token

	override fun subscribeConversation(
		conversationId: Long,
		afterSeq: Long,
		replayLimit: Int
	): Flow<ChatsRealtimeEvent> {
		if (conversationId <= 0L) return flow { }
		return subscribeInternal(
			conversationId = conversationId,
			afterSeq = afterSeq,
			replayLimit = replayLimit,
			logScope = "ChatsRealtimeApiImpl.subscribeConversation"
		)
	}

	override fun subscribeConversationWithCheckpoint(
		accountId: String,
		conversationId: Long,
		afterSeq: Long,
		replayLimit: Int,
		afterEventSeq: Long,
		onCheckpoint: suspend (Long) -> Unit,
		onReset: suspend (Long) -> Boolean,
	): Flow<ChatsRealtimeEvent> {
		if (conversationId <= 0L || accountId.isBlank()) return flow { }
		return subscribeInternal(
			conversationId = conversationId,
			afterSeq = afterSeq,
			replayLimit = replayLimit,
			logScope = "ChatsRealtimeApiImpl.subscribeConversation",
			accountId = accountId,
			afterEventSeq = afterEventSeq,
			onCheckpoint = onCheckpoint,
			onReset = onReset,
		)
	}

	override fun subscribeAllConversations(
		afterSeq: Long,
		replayLimit: Int
	): Flow<ChatsRealtimeEvent> {
		return subscribeInternal(
			conversationId = null,
			afterSeq = afterSeq,
			replayLimit = replayLimit,
			logScope = "ChatsRealtimeApiImpl.subscribeAllConversations"
		)
	}

	private fun subscribeInternal(
		conversationId: Long?,
		afterSeq: Long,
		replayLimit: Int,
		logScope: String,
		accountId: String? = null,
		afterEventSeq: Long = 0L,
		onCheckpoint: (suspend (Long) -> Unit)? = null,
		onReset: (suspend (Long) -> Boolean)? = null,
	): Flow<ChatsRealtimeEvent> = flow {
		val expectedToken = signedToken() ?: return@flow
		fun isCurrentAccount(): Boolean = signedToken() == expectedToken &&
			(accountId == null || authenticationManager.getSelfUserIdOrNull() == accountId)
		val sanitizedReplayLimit = replayLimit.coerceIn(1, MAX_REALTIME_REPLAY_LIMIT)
		var messageCursor = afterSeq.coerceAtLeast(0L)
		var checkpoint = afterEventSeq.coerceAtLeast(0L)
		var appliedEventSeq = checkpoint
		var activeConnection: WebSocketSession? = null
		collectTimelineSocket(
			networkMonitor, logger, logScope,
			connect = connect@{
				if (!isCurrentAccount()) return@connect null
				if (accountId != null) appliedEventSeq = checkpoint
				httpClient.webSocketSession {
					addAuthTokenHeader(expectedToken)
					url {
						protocol = wsUrl.protocol
						host = wsUrl.host
						port = wsUrl.port
						pathSegments = wsUrl.rawSegments
						conversationId?.let {
							parameters.append("conversation_id", it.toString())
							parameters.append("after_event_seq", appliedEventSeq.toString())
							if (accountId != null) parameters.append("durable_checkpoint", "1")
						}
						if (messageCursor > 0L) parameters.append("after_seq", messageCursor.toString())
						if (sanitizedReplayLimit != DEFAULT_REALTIME_REPLAY_LIMIT) {
							parameters.append("replay_limit", sanitizedReplayLimit.toString())
						}
					}
				}
			},
			onOpen = {
				activeConnection = it
				if (isCurrentAccount()) sessionRef.value = AccountSocket(expectedToken, it)
			},
			onClose = {
				activeConnection = null
				sessionRef.compareAndSet(AccountSocket(expectedToken, it), null)
			},
		) consume@{ raw ->
			val root = runCatching { JsonSerializer.parseToJsonElement(raw).jsonObject }
				.getOrNull() ?: return@consume false
			if (!isCurrentAccount()) {
				activeConnection?.close(CloseReason(CloseReason.Codes.NORMAL, "Account changed"))
				return@consume false
			}
			val eventSeq = root.longOrNullFlexible("event_seq") ?: 0L
			if (root.booleanOrNullFlexible("timeline_reset") == true && onReset != null) {
				if (!onReset(eventSeq)) {
					activeConnection?.close(CloseReason(CloseReason.Codes.INTERNAL_ERROR, "Snapshot not ready"))
					return@consume false
				}
				checkpoint = eventSeq
				appliedEventSeq = eventSeq
				parseRealtimeEvent(root)?.let { emit(it) }
				return@consume true
			}
			if (root.stringOrNull("type") == "timeline_checkpoint") {
				if (eventSeq > checkpoint) {
					onCheckpoint?.invoke(eventSeq)
					checkpoint = eventSeq
				}
				appliedEventSeq = maxOf(appliedEventSeq, eventSeq)
				return@consume true
			}
			if (eventSeq > 0L && eventSeq <= appliedEventSeq) return@consume false
			val event = parseRealtimeEvent(root)
			if (event == null) {
				check(eventSeq == 0L) { "Unsupported chat journal event" }
				return@consume false
			}
			emit(event)
			if (eventSeq > 0L) appliedEventSeq = eventSeq
			else if (event is ChatsRealtimeEvent.MessageCreated) {
				messageCursor = maxOf(messageCursor, event.message.id)
			}
			true
		}
	}
	override fun sendPushAck(request: PushAckRequest): Boolean {
		val connection = sessionRef.value ?: return false
		if (signedToken() != connection.token) return false
		val session = connection.socket
		val payload = mapOf(
			"type" to "push_ack",
			"notification_id" to request.notificationId,
			"conversation_id" to request.conversationId.toString(),
			"message_id" to request.messageId.toString(),
			"received_at_ms" to request.receivedAtMs.toString()
		) + request.deviceId?.takeIf { it.isNotBlank() }?.let { mapOf("device_id" to it) }.orEmpty()
		val json = runCatching { JsonSerializer.encodeToString(payload) }.getOrNull() ?: return false
		return runCatching { session.outgoing.trySend(Frame.Text(json)).isSuccess }.getOrDefault(false)
	}
}

private fun parseRealtimeEvent(root: JsonObject): ChatsRealtimeEvent? {
	val type = root.stringOrNull("type") ?: return null
	val eventId = root.stringOrNull("event_id")
	val seq = root.longOrNullFlexible("seq") ?: 0L
	val lastReadMessageId = root.longOrNullFlexible("last_read_message_id") ?: 0L
	val unreadCount = root.longOrNullFlexible("unread_count")
		?.coerceAtLeast(0L)
		?.coerceAtMost(Int.MAX_VALUE.toLong())
		?.toInt()
		?: 0
	val firstUnreadId = root.longOrNullFlexible("first_unread_id")
	val maxMessageId = root.longOrNullFlexible("max_message_id") ?: 0L
	val readStateVersion = root.longOrNullFlexible("read_state_version") ?: 0L
		val peerLastReadMessageId = root.longOrNullFlexible("peer_last_read_message_id")

	return when (type) {
		REALTIME_EVENT_HELLO -> {
			val conversationId = root.longOrNullFlexible("conversation_id") ?: return null
			ChatsRealtimeEvent.Hello(
				conversationId = conversationId,
				eventId = eventId,
				seq = seq,
				lastReadMessageId = lastReadMessageId,
				unreadCount = unreadCount,
				firstUnreadId = firstUnreadId,
				maxMessageId = maxMessageId,
				readStateVersion = readStateVersion,
				peerLastReadMessageId = peerLastReadMessageId
			)
		}

		REALTIME_EVENT_MESSAGE_CREATED -> {
			val conversationId = root.longOrNullFlexible("conversation_id") ?: return null
			val message = root.objectOrNull("message")?.toChatMessageItemOrNull() ?: return null
			val isReplay = root.booleanOrNullFlexible("is_replay") ?: false
			ChatsRealtimeEvent.MessageCreated(
				conversationId = conversationId,
				eventId = eventId,
				message = message,
				seq = seq,
				lastReadMessageId = lastReadMessageId,
				unreadCount = unreadCount,
				firstUnreadId = firstUnreadId,
				maxMessageId = maxMessageId,
				readStateVersion = readStateVersion,
				isMuted = root.booleanOrNullFlexible("is_muted") ?: false,
				isReplay = isReplay
			)
		}

		REALTIME_EVENT_READ_UP_TO_UPDATED -> {
			val conversationId = root.longOrNullFlexible("conversation_id") ?: return null
			ChatsRealtimeEvent.ReadUpToUpdated(
				conversationId = conversationId,
				eventId = eventId,
				actorUserId = root.stringOrNullFlexible("actor_user_id") ?: "",
				actorLastReadMessageId = root.longOrNullFlexible("actor_last_read_message_id"),
				seq = seq,
				lastReadMessageId = lastReadMessageId,
				unreadCount = unreadCount,
				firstUnreadId = firstUnreadId,
				maxMessageId = maxMessageId,
				readStateVersion = readStateVersion
			)
		}

		REALTIME_EVENT_MESSAGE_DELETED -> {
			val conversationId = root.longOrNullFlexible("conversation_id") ?: return null
			val deletedMessageId = root.longOrNullFlexible("deleted_message_id") ?: return null
			ChatsRealtimeEvent.MessageDeleted(
				conversationId = conversationId,
				eventId = eventId,
				deletedMessageId = deletedMessageId,
				actorUserId = root.stringOrNullFlexible("actor_user_id") ?: "",
				seq = seq,
				lastReadMessageId = lastReadMessageId,
				unreadCount = unreadCount,
				firstUnreadId = firstUnreadId,
				maxMessageId = maxMessageId,
				readStateVersion = readStateVersion
			)
		}

		REALTIME_EVENT_MESSAGE_UPDATED -> {
			val conversationId = root.longOrNullFlexible("conversation_id") ?: return null
			val message = root.objectOrNull("message")?.toChatMessageItemOrNull() ?: return null
			ChatsRealtimeEvent.MessageUpdated(
				conversationId = conversationId,
				eventId = eventId,
				message = message,
				seq = seq,
				lastReadMessageId = lastReadMessageId,
				unreadCount = unreadCount,
				firstUnreadId = firstUnreadId,
				maxMessageId = maxMessageId,
				readStateVersion = readStateVersion
			)
		}

		REALTIME_EVENT_MESSAGE_PINNED_UPDATED -> {
			val conversationId = root.longOrNullFlexible("conversation_id") ?: return null
			val message = root.objectOrNull("message")?.toChatMessageItemOrNull() ?: return null
			val pinnedMessageId = root.longOrNullFlexible("pinned_message_id") ?: message.id
			ChatsRealtimeEvent.MessagePinnedUpdated(
				conversationId = conversationId,
				eventId = eventId,
				message = message,
				pinnedMessageId = pinnedMessageId,
				isPinned = root.booleanOrNullFlexible("is_pinned") ?: message.isPinned,
				pinnedAt = root.longOrNullFlexible("pinned_at") ?: message.pinnedAt,
				pinnedByUserId = root.stringOrNullFlexible("pinned_by_user_id") ?: message.pinnedByUserId,
				actorUserId = root.stringOrNullFlexible("actor_user_id") ?: "",
				seq = seq,
				lastReadMessageId = lastReadMessageId,
				unreadCount = unreadCount,
				firstUnreadId = firstUnreadId,
				maxMessageId = maxMessageId,
				readStateVersion = readStateVersion
			)
		}

		REALTIME_EVENT_TYPING -> {
			val conversationId = root.longOrNullFlexible("conversation_id") ?: return null
			ChatsRealtimeEvent.Typing(
				conversationId = conversationId,
				eventId = eventId,
				actorUserId = root.stringOrNullFlexible("actor_user_id") ?: "",
				isTyping = root.booleanOrNullFlexible("typing") ?: true,
				action = root.stringOrNullFlexible("typing_action") ?: "typing",
				typingTtlMs = root.longOrNullFlexible("typing_ttl_ms") ?: 2200L,
				seq = seq,
				lastReadMessageId = lastReadMessageId,
				unreadCount = unreadCount,
				firstUnreadId = firstUnreadId,
				maxMessageId = maxMessageId,
				readStateVersion = readStateVersion
			)
		}

		REALTIME_EVENT_CONVERSATION_DELETED -> {
			val conversationId = root.longOrNullFlexible("conversation_id") ?: return null
			ChatsRealtimeEvent.ConversationDeleted(
				conversationId = conversationId,
				eventId = eventId,
				actorUserId = root.stringOrNullFlexible("actor_user_id") ?: ""
			)
		}

		REALTIME_EVENT_RESYNC_REQUIRED -> {
			ChatsRealtimeEvent.ResyncRequired(
				conversationId = root.longOrNullFlexible("conversation_id") ?: 0L,
				eventId = eventId,
				seq = seq,
				lastReadMessageId = lastReadMessageId,
				unreadCount = unreadCount,
				firstUnreadId = firstUnreadId,
				maxMessageId = maxMessageId,
				readStateVersion = readStateVersion
			)
		}

		else -> null
	}
}

private fun buildChatsRealtimeWsUrl(apiUrl: String): Url {
	val v2Base = buildChatsApiBaseUrl(apiUrl)
	val base = Url(v2Base)
	val basePath = base.encodedPath.trimEnd('/')
	val realtimePath = "$basePath/chats/realtime/ws"
	val wsProtocol = when (base.protocol) {
		URLProtocol.HTTPS, URLProtocol.WSS -> URLProtocol.WSS
		else -> URLProtocol.WS
	}
	val includePort = when (wsProtocol) {
		URLProtocol.WS -> base.port != URLProtocol.WS.defaultPort
		URLProtocol.WSS -> base.port != URLProtocol.WSS.defaultPort
		else -> true
	}
	val portSegment = if (includePort) ":${base.port}" else ""
	return Url("${wsProtocol.name}://${base.host}$portSegment$realtimePath")
}
