package me.floow.shared.chats.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.auth.AccountWork
import me.floow.domain.auth.models.AuthState
import me.floow.domain.auth.models.AuthenticationResult
import me.floow.domain.data.GetDataResponse
import me.floow.domain.data.UpdateDataResponse
import me.floow.domain.data.repos.ChatsRepository
import me.floow.domain.data.repos.NotificationsRealtimeRepository
import me.floow.domain.data.repos.PresenceRepository
import me.floow.domain.models.DirectChatConversation
import me.floow.domain.models.DirectChatRealtimeEvent
import me.floow.domain.models.MessageDeliveryStatus
import me.floow.domain.models.ChatMessageContentType
import me.floow.shared.chats.model.ChatDeliveryStatus
import me.floow.shared.chats.model.ConversationActivityState
import me.floow.shared.chats.model.ChatListItemModel
import me.floow.shared.chats.model.ChatListMediaPreview
import me.floow.shared.chats.model.ChatListItemVisualType
import me.floow.shared.chats.uilogic.ChatsListRepository
import me.floow.shared.chats.uilogic.ChatsPagingState
import me.floow.shared.chats.uilogic.ConversationActivityStore
import me.floow.domain.utils.currentTimeMillis
import me.floow.shared.chats.ui.formatChatClockTime

class AndroidChatsListRepository(
	private val chatsRepository: ChatsRepository,
	private val notificationsRealtimeRepository: NotificationsRealtimeRepository,
	private val presenceRepository: PresenceRepository,
	private val authenticationManager: AuthenticationManager,
	private val sessionCache: me.floow.shared.chats.uilogic.session.SharedChatSessionCache? = null,
	private val activityStore: ConversationActivityStore = ConversationActivityStore(),
	private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ChatsListRepository {
	private val accountWork = AccountWork(authenticationManager)

	private val chats = MutableStateFlow<List<ChatListItemModel>?>(null)
	private val pagingState = MutableStateFlow(ChatsPagingState())
	private var latestConversations: List<DirectChatConversation> = emptyList()
	private var latestRepliesPreview: ChatListItemModel = emptyRepliesItem()
	private var latestPresence: Map<String, me.floow.domain.models.UserPresence> = emptyMap()
	private var latestLocalReadStates: Map<Long, me.floow.domain.models.DirectChatReadState> = emptyMap()
	private var latestTypingActivities: Map<Long, ConversationActivityState> = emptyMap()
	private var latestLocalActivities: Map<Long, ConversationActivityState> = emptyMap()
	private var activeTypingConversationIds: Set<Long> = emptySet()
	private val typingClearJobs = mutableMapOf<Long, Job>()
	private var nextCursor: String? = null
	private var hasMore = false
	private var visiblePresencePeerIds: List<String> = emptyList()

	private data class RowInputs(
		val conversation: DirectChatConversation,
		val selfUserId: String?,
		val online: Boolean,
		val localRead: me.floow.domain.models.DirectChatReadState?,
		val activity: ConversationActivityState,
	)
	private var lastSortedSource: List<DirectChatConversation>? = null
	private var lastSortedSelf: String? = null
	private var sortedConversations: List<DirectChatConversation> = emptyList()
	private val projectedRows = mutableMapOf<Long, Pair<RowInputs, ChatListItemModel>>()


	init {
		scope.launch {
			accountWork.sessions.collectLatest { session ->
				resetProjection()
				if (session == null) return@collectLatest
				accountWork.run {
					if (session != accountWork.currentSession()) return@run
					coroutineScope {
						launch {
							chatsRepository.observeConversations().collectLatest { conversations ->
								latestConversations = conversations
								syncPresenceTargets(conversations)
								syncTypingSubscriptions(conversations)
								publishChats()
							}
						}
						launch {
							notificationsRealtimeRepository.repliesState.collectLatest { realtimeState ->
								latestRepliesPreview = realtimeState.page.toRepliesItem()
								publishChats()
							}
						}
						launch {
							presenceRepository.presences.collectLatest { presences ->
								latestPresence = presences
								publishChats()
							}
						}
						launch {
							chatsRepository.observeLocalReadStates().collectLatest { readStates ->
								latestLocalReadStates = readStates
								publishChats()
							}
						}
						launch {
							activityStore.localActivities.collectLatest { activities ->
								latestLocalActivities = activities
								publishChats()
							}
						}
						launch {
							chatsRepository.subscribeAllConversations(afterSeq = 0L).collect { event ->
								when (event) {
									is DirectChatRealtimeEvent.Typing -> if (event.conversationId in activeTypingConversationIds) {
										applyTypingEvent(event, this)
									}
									is DirectChatRealtimeEvent.MessageCreated -> if (!event.isReplay && latestConversations.none { it.id == event.conversationId }) {
										chatsRepository.getConversations(limit = 50, cursor = null)
									}
									else -> Unit
								}
							}
						}
					}
				}
			}
		}
	}

	private fun resetProjection() {
		typingClearJobs.values.forEach { it.cancel() }
		typingClearJobs.clear()
		latestConversations = emptyList()
		lastSortedSource = null
		lastSortedSelf = null
		sortedConversations = emptyList()
		projectedRows.clear()
		latestRepliesPreview = emptyRepliesItem()
		latestPresence = emptyMap()
		latestLocalReadStates = emptyMap()
		latestTypingActivities = emptyMap()
		latestLocalActivities = emptyMap()
		activeTypingConversationIds = emptySet()
		visiblePresencePeerIds = emptyList()
		nextCursor = null
		hasMore = false
		pagingState.value = ChatsPagingState()
		presenceRepository.clearTargets(PRESENCE_OWNER)
		presenceRepository.clearTargets(VISIBLE_PRESENCE_OWNER)
		chats.value = null
	}

	override suspend fun stopAccountWork() {
		withContext(scope.coroutineContext.minusKey(Job)) {
			accountWork.stop()
			resetProjection()
		}
	}

	private suspend fun <T> accountResult(block: suspend () -> T): Result<T> =
		withContext(scope.coroutineContext.minusKey(Job)) {
			try {
				Result.success(accountWork.run(block))
			} catch (cancelled: CancellationException) {
				throw cancelled
			} catch (failure: Exception) {
				Result.failure(failure)
			}
		}

	override fun observeChats(): StateFlow<List<ChatListItemModel>?> = chats
	override fun observePagingState(): StateFlow<ChatsPagingState> = pagingState

	override suspend fun refreshChats(): Result<List<ChatListItemModel>> = accountResult {
		ensureSavedMessagesConversation()
		notificationsRealtimeRepository.start()
		notificationsRealtimeRepository.refresh()
		when (val response = chatsRepository.getConversations(limit = 50, cursor = null)) {
			is GetDataResponse.Success -> {
				val savedConv = latestConversations.firstOrNull { it.isSavedMessages }
				val merged = if (savedConv != null && response.data.items.none { it.isSavedMessages }) {
					listOf(savedConv) + response.data.items
				} else {
					response.data.items
				}
				latestConversations = merged
				nextCursor = response.data.nextCursor
				hasMore = response.data.hasMore
				pagingState.value = ChatsPagingState(hasMore = hasMore)
				syncPresenceTargets(merged)
				syncTypingSubscriptions(merged)
				publishChats()
				chats.value.orEmpty()
			}
			is GetDataResponse.Error -> error("failed to refresh chats")
		}
	}

	override suspend fun ensureSavedMessagesConversation(): Result<Unit> = accountResult {
		when (val res = chatsRepository.getOrCreateSavedMessagesConversation()) {
			is GetDataResponse.Success -> {
				val savedConv = res.data
				if (latestConversations.none { it.id == savedConv.id || it.isSavedMessages }) {
					latestConversations = listOf(savedConv) + latestConversations
					publishChats()
				}
			}
			is GetDataResponse.Error -> error("failed to ensure saved messages conversation")
		}
	}

	override suspend fun loadMoreChats(): Result<List<ChatListItemModel>> = accountResult {
		if (pagingState.value.isLoadingMore || !hasMore) return@accountResult chats.value.orEmpty()
		val cursor = nextCursor?.trim()?.takeIf(String::isNotEmpty) ?: return@accountResult chats.value.orEmpty()
		pagingState.value = pagingState.value.copy(
			isLoadingMore = true,
			loadMoreError = false,
		)
		try {
			when (val response = chatsRepository.getConversations(limit = PAGE_SIZE, cursor = cursor)) {
				is GetDataResponse.Success -> {
					val savedConv = latestConversations.firstOrNull { it.isSavedMessages }
					var merged = mergeConversations(latestConversations, response.data.items)
					if (savedConv != null && merged.none { it.isSavedMessages }) {
						merged = listOf(savedConv) + merged
					}
					latestConversations = merged
					nextCursor = response.data.nextCursor
					hasMore = response.data.hasMore
					syncPresenceTargets(latestConversations)
					syncTypingSubscriptions(latestConversations)
					publishChats()
					chats.value.orEmpty()
				}
				is GetDataResponse.Error -> {
					pagingState.value = pagingState.value.copy(
						isLoadingMore = false,
						hasMore = hasMore,
						loadMoreError = true,
					)
					error("failed to load more chats")
				}
			}
		} finally {
			if (pagingState.value.isLoadingMore) {
				pagingState.value = ChatsPagingState(
					isLoadingMore = false,
					hasMore = hasMore,
					loadMoreError = false,
				)
			}
		}
	}

	override suspend fun setConversationPinned(conversationId: Long, isPinned: Boolean): Result<Unit> = accountResult {
		when (chatsRepository.setConversationPinned(conversationId, isPinned)) {
			is GetDataResponse.Success -> {
				latestConversations = latestConversations.map { conversation ->
					if (conversation.id == conversationId) {
						conversation.copy(
							isPinned = isPinned,
							pinnedAt = if (isPinned) currentTimeMillis() else null,
						)
					} else {
						conversation
					}
				}
				publishChats()
			}
			is GetDataResponse.Error -> error("failed to update conversation pin")
		}
	}

	override suspend fun deleteConversation(conversationId: Long, forEveryone: Boolean): Result<Unit> = accountResult {
		when (chatsRepository.deleteConversation(conversationId, forEveryone)) {
			is UpdateDataResponse.Success -> {
				sessionCache?.forgetThread(conversationId)
				latestConversations = latestConversations.filterNot { it.id == conversationId }
				publishChats()
			}
			is UpdateDataResponse.Failure -> error("failed to delete conversation")
		}
	}

	private fun syncPresenceTargets(conversations: List<DirectChatConversation>) {
		val targets = conversations
			.asSequence()
			.filterNot(DirectChatConversation::isSavedMessages)
			.map { it.peer.id.trim() }
			.filter(String::isNotEmpty)
			.distinct()
			.toList()
		presenceRepository.setTargets(owner = PRESENCE_OWNER, userIds = targets, priority = false)
		presenceRepository.setTargets(owner = VISIBLE_PRESENCE_OWNER, userIds = visiblePresencePeerIds, priority = true)
	}

	override fun setVisiblePresencePeerIds(userIds: List<String>) {
		scope.launch {
			val result = (authenticationManager.authenticationStateFlow.value as? AuthState.HasResult)?.authenticationResult as? AuthenticationResult.Success
			if (result == null || result.isRegistration) return@launch
			accountWork.run {
				visiblePresencePeerIds = userIds.map(String::trim).filter(String::isNotEmpty).distinct()
				presenceRepository.setTargets(
					owner = VISIBLE_PRESENCE_OWNER,
					userIds = visiblePresencePeerIds,
					priority = true,
				)
			}
		}
	}

	private fun syncTypingSubscriptions(conversations: List<DirectChatConversation>) {
		val activeConversationIds = conversations
			.asSequence()
			.filterNot(DirectChatConversation::isSavedMessages)
			.map(DirectChatConversation::id)
			.filter { it > 0L }
			.toSet()
		activeTypingConversationIds = activeConversationIds
		(latestTypingActivities.keys - activeConversationIds).forEach { conversationId ->
			typingClearJobs.remove(conversationId)?.cancel()
			latestTypingActivities = latestTypingActivities - conversationId
		}
	}

	private fun applyTypingEvent(event: DirectChatRealtimeEvent.Typing, accountScope: CoroutineScope) {
		val selfUserId = authenticationManager.getSelfUserIdOrNull()
		if (event.actorUserId.isBlank() || event.actorUserId == selfUserId) return
		val conversation = latestConversations.firstOrNull { it.id == event.conversationId } ?: return
		typingClearJobs.remove(event.conversationId)?.cancel()
		if (!event.isTyping) {
			latestTypingActivities = latestTypingActivities - event.conversationId
			publishChats()
			return
		}
		val ttlMs = event.typingTtlMs.takeIf { it > 0L } ?: DEFAULT_TYPING_TTL_MS
		val activity = if (event.action == "recording_video") {
			ConversationActivityState.RecordingVideo(startedAtMillis = currentTimeMillis())
		} else {
			ConversationActivityState.Typing(
				displayName = conversation.resolveTitle(),
				expiresAtMillis = currentTimeMillis() + ttlMs,
			)
		}
		latestTypingActivities = latestTypingActivities + (event.conversationId to activity)
		publishChats()
		typingClearJobs[event.conversationId] = accountScope.launch {
			delay(ttlMs)
			latestTypingActivities = latestTypingActivities - event.conversationId
			publishChats()
		}
	}


	private fun publishChats() {
		val selfUserId = authenticationManager.getSelfUserIdOrNull()
		val structureChanged = lastSortedSource != latestConversations || lastSortedSelf != selfUserId
		if (structureChanged) {
			lastSortedSource = latestConversations
			lastSortedSelf = selfUserId
			val rowIds = hashSetOf(latestRepliesPreview.id)
			sortedConversations = latestConversations.sortedWith(
				compareByDescending<DirectChatConversation> { it.isSavedMessages || (selfUserId != null && it.peer.id == selfUserId) }
					.thenByDescending { it.isPinned }
					.thenByDescending { it.pinnedAt ?: 0L }
					.thenByDescending { it.lastMessage?.createdAt ?: it.updatedAt }
			).filter { rowIds.add(it.listRowId(selfUserId)) }
			projectedRows.keys.retainAll(sortedConversations.mapTo(mutableSetOf()) { it.id })
		}
		val previous = chats.value.orEmpty()
		val rebuild = structureChanged || previous.isEmpty()
		var updated: ArrayList<ChatListItemModel>? = if (rebuild) {
			ArrayList<ChatListItemModel>(sortedConversations.size + 1).apply { add(latestRepliesPreview) }
		} else if (latestRepliesPreview != previous[0]) {
			ArrayList(previous).apply { set(0, latestRepliesPreview) }
		} else {
			null
		}

		// A transient update still checks inputs (draft fallbacks are not a separate
		// observable), but only changed rows allocate inputs and projections.
		sortedConversations.forEachIndexed { index, conversation ->
			val online = latestPresence[conversation.peer.id]?.isOnline == true
			val localRead = latestLocalReadStates[conversation.id]
			val activity = resolveConversationActivity(conversation, selfUserId)
			val cached = projectedRows[conversation.id]
			val input = cached?.first
			val row = if (cached != null && input != null && input.conversation == conversation && input.selfUserId == selfUserId &&
				input.online == online && input.localRead == localRead && input.activity == activity
			) {
				cached.second
			} else {
				conversation.toChatListItem(selfUserId, online, localRead, activity).also {
					projectedRows[conversation.id] = RowInputs(conversation, selfUserId, online, localRead, activity) to it
				}
			}
			if (rebuild) {
				checkNotNull(updated).add(row)
			} else if (row !== previous[index + 1]) {
				val snapshot = updated ?: ArrayList(previous).also { updated = it }
				snapshot[index + 1] = row
			}
		}
		updated?.let { chats.value = it }
	}

	private fun resolveConversationActivity(conversation: DirectChatConversation, selfUserId: String?): ConversationActivityState {
		latestTypingActivities[conversation.id]?.let { return it }
		latestLocalActivities[conversation.id]?.let { return it }
		if (!conversation.isSavedMessages) {
			val draftText = activityStore.getDraftText(conversation.id).ifBlank {
				activityStore.getDraftTextByKey(conversation.id.toString()).ifBlank {
					activityStore.getDraftTextByKey(conversation.peer.id)
				}
			}
			if (draftText.isNotBlank()) {
				return ConversationActivityState.Draft(
					updatedAtMillis = 0L,
					text = draftText.trim(),
				)
			}
		}
		val latestMessage = conversation.lastMessage ?: return ConversationActivityState.None
		val isOutgoing = latestMessage.sender.id.takeIf(String::isNotBlank) == selfUserId && !conversation.isSavedMessages
		return if (isOutgoing && (latestMessage.deliveryStatus == MessageDeliveryStatus.SENDING || latestMessage.id <= 0L)) {
			ConversationActivityState.Sending(startedAtMillis = latestMessage.createdAt)
		} else {
			ConversationActivityState.None
		}
	}

	private companion object {
		const val PRESENCE_OWNER = "android_chats_list"
		const val VISIBLE_PRESENCE_OWNER = "android_chats_list_visible"
		const val DEFAULT_TYPING_TTL_MS = 4_500L
		const val PAGE_SIZE = 50
	}
}

private fun mergeConversations(
	current: List<DirectChatConversation>,
	incoming: List<DirectChatConversation>
): List<DirectChatConversation> {
	if (incoming.isEmpty()) return current
	val result = ArrayList<DirectChatConversation>(current.size + incoming.size)
	val seen = HashSet<Long>(current.size + incoming.size)
	incoming.forEach { conversation ->
		if (seen.add(conversation.id)) {
			result += conversation
		}
	}
	current.forEach { conversation ->
		if (seen.add(conversation.id)) {
			result += conversation
		}
	}
	return result
}

private fun me.floow.domain.models.UserNotificationsPage.toRepliesItem(): ChatListItemModel {
	val latest = items.maxByOrNull { it.createdAt }
	val previewText = latest?.commentText?.takeIf(String::isNotBlank)
		?: latest?.replyToCommentText?.takeIf(String::isNotBlank)
		?: latest?.body?.takeIf(String::isNotBlank)
		?: latest?.title?.takeIf(String::isNotBlank)
		?: "Ответы и комментарии к вашим постам"
	return ChatListItemModel(
		id = "replies",
		peerUserId = null,
		conversationId = null,
		title = "Ответы",
		previewText = previewText,
		timeLabel = formatTimeLabel(latest?.createdAt),
		unreadCount = unreadCount.coerceAtLeast(0),
		isMuted = false,
		isPinned = false,
		isOnline = false,
		avatarUrl = null,
		mediaPreview = null,
		isOutgoingPreview = false,
		deliveryStatus = null,
		visualType = ChatListItemVisualType.RepliesInbox,
	)
}

private fun emptyRepliesItem(): ChatListItemModel {
	return ChatListItemModel(
		id = "replies",
		title = "Ответы",
		previewText = "Ответы и комментарии к вашим постам",
		timeLabel = "",
		unreadCount = 0,
		isMuted = false,
		isPinned = false,
		isOnline = false,
		avatarUrl = null,
		mediaPreview = null,
		isOutgoingPreview = false,
		deliveryStatus = null,
		visualType = ChatListItemVisualType.RepliesInbox,
	)
}

private fun DirectChatConversation.toChatListItem(
	selfUserId: String?,
	isOnline: Boolean,
	localReadState: me.floow.domain.models.DirectChatReadState?,
	activityState: ConversationActivityState,
): ChatListItemModel {
	val latestMessage = lastMessage
	val title = resolveTitle()
	val isActuallySaved = isSavedMessages || (selfUserId != null && peer.id == selfUserId)
	val mediaType = ChatMessageContentType.fromString(
		raw = latestMessage?.contentType,
		mimeType = latestMessage?.media?.mimeType
	)
	val previewText = latestMessage?.text?.takeIf(String::isNotBlank)
		?: when {
			latestMessage?.groupId != null || latestMessage?.media?.groupId != null -> "Альбом"
			mediaType == ChatMessageContentType.VIDEO_NOTE -> "Видеосообщение"
			mediaType == ChatMessageContentType.VIDEO -> "Видео"
			mediaType == ChatMessageContentType.VOICE -> "Голосовое сообщение"
			mediaType == ChatMessageContentType.IMAGE -> "Фотография"
			isActuallySaved -> "Нет сообщений"
			else -> "Диалог создан"
		}
	val mediaPreview: ChatListMediaPreview? = when (mediaType) {
		ChatMessageContentType.TEXT, ChatMessageContentType.VOICE -> null
		ChatMessageContentType.IMAGE, ChatMessageContentType.VIDEO -> {
			val url = latestMessage?.media?.thumbnailUrl?.takeIf(String::isNotBlank)
				?: latestMessage?.media?.url?.takeIf(String::isNotBlank)
			url?.let { ChatListMediaPreview(thumbnailUrl = it, isCircle = false) }
		}
		ChatMessageContentType.VIDEO_NOTE -> {
			val url = latestMessage?.media?.thumbnailUrl?.takeIf(String::isNotBlank)
				?: latestMessage?.media?.url?.takeIf(String::isNotBlank)
			url?.let { ChatListMediaPreview(thumbnailUrl = it, isCircle = true) }
		}
	}
	val isOutgoingPreview = latestMessage?.sender?.id?.takeIf(String::isNotBlank) == selfUserId && !isActuallySaved
	val deliveryStatus = if (!isOutgoingPreview || latestMessage == null) {
		null
	} else if (latestMessage.deliveryStatus == MessageDeliveryStatus.SENDING) {
		ChatDeliveryStatus.Sending
	} else if (latestMessage.deliveryStatus == MessageDeliveryStatus.FAILED) {
		ChatDeliveryStatus.Failed
	} else if (latestMessage.id > 0L && (peerLastReadMessageId ?: 0L) >= latestMessage.id) {
		ChatDeliveryStatus.Read
	} else if (latestMessage.id <= 0L) {
		ChatDeliveryStatus.Sending
	} else {
		ChatDeliveryStatus.Sent
	}
	val resolvedUnreadCount = localReadState?.unreadCount?.coerceAtLeast(0) ?: this.unreadCount.coerceAtLeast(0)
	return ChatListItemModel(
		id = listRowId(selfUserId),
		peerUserId = peer.id,
		conversationId = id,
		title = if (isActuallySaved) "Избранное" else title,
		previewText = previewText,
		timeLabel = formatTimeLabel(latestMessage?.createdAt ?: updatedAt),
		unreadCount = resolvedUnreadCount,
		isMuted = isMuted,
		isPinned = isPinned,
		isOnline = !isActuallySaved && isOnline,
		avatarUrl = if (isActuallySaved) null else peer.avatarUrl,
		avatarThumb = if (isActuallySaved) null else peer.avatarThumb,
		mediaPreview = mediaPreview,
		isOutgoingPreview = isOutgoingPreview,
		deliveryStatus = deliveryStatus,
		visualType = if (isSavedMessages) ChatListItemVisualType.SavedMessages else ChatListItemVisualType.Regular,
		activityState = activityState,
	)
}

private fun DirectChatConversation.listRowId(selfUserId: String?): String =
	if (isSavedMessages || (selfUserId != null && peer.id == selfUserId)) "saved"
	else peer.id.takeIf(String::isNotBlank) ?: "conv_$id"

private fun DirectChatConversation.resolveTitle(): String {
	return if (isSavedMessages) {
		"Избранное"
	} else {
		peer.name?.takeIf(String::isNotBlank)
			?: peer.username?.takeIf(String::isNotBlank)
			?: "User ${peer.id}"
	}
}

private const val SAVED_MESSAGES_CHAT_KIND = "saved_messages"

private val DirectChatConversation.isSavedMessages: Boolean
	get() = kind.trim().lowercase() == SAVED_MESSAGES_CHAT_KIND || kind.trim().lowercase() == "saved"


private fun formatTimeLabel(epochMillis: Long?): String {
	if (epochMillis == null || epochMillis <= 0L) return ""
	return formatChatClockTime(epochMillis)
}
