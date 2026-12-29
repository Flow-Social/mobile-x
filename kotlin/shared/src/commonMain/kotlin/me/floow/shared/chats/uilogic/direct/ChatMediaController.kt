package me.floow.shared.chats.uilogic.direct

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.floow.api.util.PlatformFileReader
import me.floow.domain.utils.Logger
import me.floow.shared.chats.model.ChatDeliveryState
import me.floow.shared.chats.model.ChatMessageContent
import me.floow.shared.chats.model.ChatMessageItemModel
import me.floow.shared.chats.model.ChatReplyDraft
import me.floow.shared.chats.model.ChatThreadHeaderModel
import me.floow.shared.chats.model.VideoUploadState
import me.floow.shared.chats.ui.currentChatEpochMillis
import me.floow.shared.media.outbox.MediaOutboxEngine
import me.floow.shared.media.outbox.MediaOutboxStatus
import me.floow.shared.media.outbox.MediaOutboxTask

class ChatMediaController(
	private val repository: ChatThreadRepository,
	private val mediaOutboxEngine: MediaOutboxEngine?,
	private val mediaDownloadController: me.floow.domain.media.MediaDownloadController?,
	private val timelineReducer: ChatTimelineReducer,
	private val stateFlow: MutableStateFlow<DirectChatScreenState>,
	private val scope: CoroutineScope,
	private val logger: Logger? = null,
	private val nextScrollRequestToken: () -> Long,
	private val onActivityChanged: () -> Unit,
	private val activeConversationIdOrNull: () -> Long?,
) {
	val mediaOutboxTasks: StateFlow<Map<String, MediaOutboxTask>> =
		mediaOutboxEngine?.tasks ?: MutableStateFlow(emptyMap())

	val mediaDownloadStates: StateFlow<Map<String, me.floow.domain.media.MediaDownloadState>> =
		mediaDownloadController?.states ?: MutableStateFlow(emptyMap())

	var localRecordingStartedAtMillis: Long? = null
		private set
	private var outgoingRecordingJob: Job? = null

	val localVideoCircleMessages = LinkedHashMap<String, ChatMessageItemModel>()
	val localVoiceMessages = LinkedHashMap<String, ChatMessageItemModel>()
	val localImageMessages = LinkedHashMap<String, ChatMessageItemModel>()
	private val pendingImageReplies = mutableMapOf<String, ChatReplyDraft>()

	private var outboxObservation = mediaOutboxEngine?.tasks?.let { tasksFlow ->
		scope.launch {
			tasksFlow.map { tasks ->
				tasks.filterValues { it.status == MediaOutboxStatus.Sent || it.status == MediaOutboxStatus.Failed }
			}.distinctUntilChanged().collect(::onMediaOutboxTasksChanged)
		}
	}

	fun stopObservingOutbox() {
		outboxObservation?.cancel()
		outboxObservation = null
	}

	fun downloadImage(url: String) {
		mediaDownloadController?.enqueue(
			url,
			me.floow.domain.media.DownloadableMediaType.PHOTO,
			me.floow.domain.media.MediaDownloadPriority.VISIBLE,
		)
	}

	fun cancelImageDownload(url: String) {
		mediaDownloadController?.cancel(url)
	}

	fun seedMediaDownloadStates(messages: List<ChatMessageItemModel>) {
		val controller = mediaDownloadController ?: return
		for (msg in messages) {
			val img = msg.content as? ChatMessageContent.Image ?: continue
			val url = img.remoteUrl?.trim()?.takeIf(String::isNotEmpty) ?: continue
			if (img.localPath != null) {
				controller.registerLocalFile(url, img.localPath, me.floow.domain.media.DownloadableMediaType.PHOTO)
			} else {
				val state = controller.getDownloadState(url)
				if (state is me.floow.domain.media.MediaDownloadState.Idle) {
					controller.enqueueAutoDownload(
						url = url,
						mediaType = me.floow.domain.media.DownloadableMediaType.PHOTO,
						sizeBytes = img.sizeBytes ?: 0L,
					)
				}
			}
		}
	}

	fun onMediaOutboxTasksChanged(tasks: Map<String, MediaOutboxTask>) {
		if (tasks.isEmpty()) return
		stateFlow.update { state ->
			val current = state as? DirectChatScreenState.HasData ?: return@update state
			var hasChanges = false
			val updatedMessages = current.messages.map { msg ->
				val cmid = msg.clientMessageId ?: return@map msg
				val task = tasks[cmid] ?: return@map msg
				when (task.status) {
					MediaOutboxStatus.Sent -> {
						if (msg.id > 0L && msg.deliveryState != ChatDeliveryState.SENT && msg.deliveryState != ChatDeliveryState.READ) {
							hasChanges = true
							val updatedContent = when (val c = msg.content) {
								is ChatMessageContent.Image -> c.copy(
									uploadState = VideoUploadState.Uploaded,
									remoteUrl = task.remoteMediaUrl ?: c.remoteUrl,
								)
								is ChatMessageContent.Voice -> c.copy(
									uploadState = VideoUploadState.Uploaded,
									remoteUrl = task.remoteMediaUrl ?: c.remoteUrl,
								)
								is ChatMessageContent.VideoCircle -> c.copy(
									uploadState = VideoUploadState.Uploaded,
									remoteUrl = task.remoteMediaUrl ?: c.remoteUrl,
								)
								else -> c
							}
							msg.copy(
								deliveryState = ChatDeliveryState.SENT,
								content = updatedContent,
							)
						} else msg
					}
					MediaOutboxStatus.Failed -> {
						if (msg.id <= 0L && msg.deliveryState != ChatDeliveryState.FAILED) {
							hasChanges = true
							val updatedContent = when (val c = msg.content) {
								is ChatMessageContent.Image -> c.copy(uploadState = VideoUploadState.Failed)
								is ChatMessageContent.Voice -> c.copy(uploadState = VideoUploadState.Failed)
								is ChatMessageContent.VideoCircle -> c.copy(uploadState = VideoUploadState.Failed)
								else -> c
							}
							msg.copy(
								deliveryState = ChatDeliveryState.FAILED,
								content = updatedContent,
							)
						} else msg
					}
					else -> msg
				}
			}
			if (hasChanges) {
				current.copy(messages = updatedMessages)
			} else {
				state
			}
		}
	}

	fun setLocalRecordingActive(isActive: Boolean) {
		val nextStartedAt = if (isActive) {
			localRecordingStartedAtMillis ?: currentChatEpochMillis()
		} else {
			null
		}
		if (localRecordingStartedAtMillis == nextStartedAt) return
		localRecordingStartedAtMillis = nextStartedAt
		onActivityChanged()
		val conversationId = activeConversationIdOrNull()
		if (conversationId != null && conversationId > 0L) {
			outgoingRecordingJob?.cancel()
			if (isActive) {
				outgoingRecordingJob = scope.launch {
					while (isActive) {
						repository.setTyping(conversationId, true, "recording_video")
						delay(2000L)
					}
				}
			} else {
				outgoingRecordingJob = null
				scope.launch {
					repository.setTyping(conversationId, false, "recording_video")
				}
			}
		}
	}

	fun retryMediaMessage(clientMessageId: String): Boolean {
		val id = clientMessageId.trim().takeIf(String::isNotEmpty) ?: return false
		val current = stateFlow.value as? DirectChatScreenState.HasData ?: return false
		val engine = mediaOutboxEngine ?: return false
		val target = current.messages.firstOrNull { it.clientMessageId == id }
			?: localImageMessages[id] ?: localVoiceMessages[id] ?: localVideoCircleMessages[id] ?: return false
		if (current.conversationId <= 0L) return false
		when (target.content) {
			is ChatMessageContent.Image -> markLocalImageUploading(id)
			is ChatMessageContent.Voice -> markLocalVoiceUploading(id)
			is ChatMessageContent.VideoCircle -> markLocalVideoCircleUploading(id)
			else -> return false
		}
		if (target.content is ChatMessageContent.Image || engine.tasks.value.containsKey(id)) {
			engine.retry(id)
		} else {
			// A recording can fail before it ever reaches Room. Retry through staging, not its temporary file.
			scope.launch {
				if (repository.storeOptimisticOutgoingMessage(current.conversationId, current.header, target).isFailure) {
					if (target.content is ChatMessageContent.Voice) markLocalVoiceFailed(id) else markLocalVideoCircleFailed(id)
				} else if (timelineReducer.isCancelledClientMessageId(id)) {
					repository.deleteLocalMessageByClientMessageId(current.conversationId, id)
				} else engine.retry(id)
			}
		}
		return true
	}

	suspend fun persistLocalVideoCircle(clip: RecordedClip): String? {
		val videoPath = clip.path
		val current = stateFlow.value
        val draft = (current as? DirectChatScreenState.HasData)?.replyDraft
		val header = when (current) {
			is DirectChatScreenState.HasData -> current.header
			is DirectChatScreenState.NoMessages -> current.header
			else -> return null
		}
		val conversationId = when (current) {
			is DirectChatScreenState.HasData -> current.conversationId
			is DirectChatScreenState.NoMessages -> current.conversationId
		}
		val optimisticId = timelineReducer.nextOptimisticMessageId()
		val clientMessageId = clip.draftClientMessageId ?: timelineReducer.nextClientMessageId(optimisticId)
		val currentMessages = when (current) {
			is DirectChatScreenState.HasData -> current.messages
			is DirectChatScreenState.NoMessages -> emptyList()
		}
		val message = ChatMessageItemModel(
			id = optimisticId,
			clientMessageId = clientMessageId,
			senderUserId = header.selfUserId?.trim()?.takeIf(String::isNotEmpty) ?: "self",
			text = "",
			createdAtMillis = timelineReducer.nextOutgoingCreatedAtMillis(currentMessages),
			isOutgoing = true,
			deliveryState = ChatDeliveryState.SENDING,
			replyToMessageId = draft?.messageId,
            replyToMessageText = draft?.preview,
            content = ChatMessageContent.VideoCircle(
				localPath = videoPath,
				durationMs = clip.durationMs.coerceAtLeast(500L),
				thumbnailPath = clip.thumbnailPath,
				width = if (clip.width > 0) clip.width else 480,
				height = if (clip.height > 0) clip.height else 480,
				uploadState = VideoUploadState.Pending,
			),
		)
		val confirmedConversationId = conversationId?.takeIf { it > 0L } ?: return null
		val result = repository.storeOptimisticOutgoingMessage(confirmedConversationId, header, message)
		result.exceptionOrNull()?.let { if (it is kotlinx.coroutines.CancellationException) throw it }
		if (result.isFailure) return null
		if (activeConversationIdOrNull() != confirmedConversationId) return null
		localVideoCircleMessages[clientMessageId] = message
		stateFlow.update { state ->
			if (activeConversationIdOrNull() != confirmedConversationId) return@update state
			when (state) {
				is DirectChatScreenState.HasData -> state.copy(
					messages = timelineReducer.upsertMessage(state.messages, message),
                    replyDraft = if (state.replyDraft == draft) null else state.replyDraft,
					scrollToBottomRequestToken = nextScrollRequestToken(),
				)
				is DirectChatScreenState.NoMessages -> {
					DirectChatScreenState.HasData(
						conversationId = conversationId ?: ChatTimelineReducer.LOCAL_ONLY_CONVERSATION_ID,
						header = header,
						messages = listOf(message),
						scrollToBottomRequestToken = nextScrollRequestToken(),
						peerIsOnline = state.peerIsOnline,
						peerLastSeenAtMillis = state.peerLastSeenAtMillis,
					)
				}
				else -> state
			}
		}
		return "cmid_$clientMessageId"
	}

	fun markLocalVideoCircleUploading(clientMessageId: String) {
		updateLocalVideoCircleMessage(clientMessageId) { message ->
			message.copy(
				deliveryState = ChatDeliveryState.SENDING,
				content = (message.content as? ChatMessageContent.VideoCircle)?.copy(
					uploadState = VideoUploadState.Uploading,
				) ?: message.content,
			)
		}
	}

	fun markLocalVideoCircleFailed(clientMessageId: String) {
		updateLocalVideoCircleMessage(clientMessageId) { message ->
			message.copy(
				deliveryState = ChatDeliveryState.FAILED,
				content = (message.content as? ChatMessageContent.VideoCircle)?.copy(
					uploadState = VideoUploadState.Failed,
				) ?: message.content,
			)
		}
	}


	fun resolveLocalVideoCircleSent(
		clientMessageId: String,
		serverMessage: ChatMessageItemModel,
		remoteUrl: String,
		remoteThumbnailUrl: String?,
		durationMs: Long,
		width: Int,
		height: Int,
	) {
		val normalizedClientMessageId = clientMessageId.trim().takeIf(String::isNotEmpty) ?: return
		if (timelineReducer.isCancelledClientMessageId(normalizedClientMessageId)) {
			localVideoCircleMessages.remove(normalizedClientMessageId)
			return
		}
		val localMessage = localVideoCircleMessages[normalizedClientMessageId]
		val localContent = localMessage?.content as? ChatMessageContent.VideoCircle
		val resolvedContent = ChatMessageContent.VideoCircle(
			localPath = localContent?.localPath,
			remoteUrl = remoteUrl,
			durationMs = durationMs,
			thumbnailPath = localContent?.thumbnailPath,
			remoteThumbnailUrl = remoteThumbnailUrl ?: localContent?.remoteThumbnailUrl,
			width = if (width > 0) width else (localContent?.width ?: 0),
			height = if (height > 0) height else (localContent?.height ?: 0),
			uploadState = VideoUploadState.Uploaded,
		)
		val resolvedMessage = serverMessage.copy(
			clientMessageId = serverMessage.clientMessageId ?: normalizedClientMessageId,
			deliveryState = ChatDeliveryState.SENT,
			isOutgoing = true,
			content = resolvedContent,
		)
		localVideoCircleMessages.remove(normalizedClientMessageId)
		stateFlow.update { state ->
			when (state) {
				is DirectChatScreenState.HasData -> {
					val updatedMessages = timelineReducer.upsertMessage(state.messages, resolvedMessage)
					state.copy(
						messages = timelineReducer.applyPeerReadState(updatedMessages, state.peerLastReadMessageId),
					)
				}
				else -> state
			}
		}
	}

	fun addLocalVoice(clip: RecordedVoiceClip, onPersisted: (Boolean) -> Unit = {}): String {
		val voicePath = clip.filePath
		val current = stateFlow.value
        val draft = (current as? DirectChatScreenState.HasData)?.replyDraft
		val header = when (current) {
			is DirectChatScreenState.HasData -> current.header
			is DirectChatScreenState.NoMessages -> current.header
			else -> { onPersisted(false); return "" }
		}
		val conversationId = when (current) {
			is DirectChatScreenState.HasData -> current.conversationId
			is DirectChatScreenState.NoMessages -> current.conversationId
		}
		if (conversationId == null || conversationId <= 0L) { onPersisted(false); return "" }
		val optimisticId = timelineReducer.nextOptimisticMessageId()
		val clientMessageId = timelineReducer.nextClientMessageId(optimisticId)
		val currentMessages = when (current) {
			is DirectChatScreenState.HasData -> current.messages
			is DirectChatScreenState.NoMessages -> emptyList()
		}
		val message = ChatMessageItemModel(
			id = optimisticId,
			clientMessageId = clientMessageId,
			senderUserId = header.selfUserId?.trim()?.takeIf(String::isNotEmpty) ?: "self",
			text = "",
			createdAtMillis = timelineReducer.nextOutgoingCreatedAtMillis(currentMessages),
			isOutgoing = true,
			deliveryState = ChatDeliveryState.SENDING,
			replyToMessageId = draft?.messageId,
            replyToMessageText = draft?.preview,
            content = ChatMessageContent.Voice(
				localPath = voicePath,
				durationMs = clip.durationMs,
				waveform = clip.waveform,
				uploadState = VideoUploadState.Pending,
			),
		)
		localVoiceMessages[clientMessageId] = message
		conversationId?.takeIf { it > 0L }?.let { activeConversationId ->
			scope.launch(start = CoroutineStart.UNDISPATCHED) {
				if (repository.storeOptimisticOutgoingMessage(activeConversationId, header, message).isFailure) {
					markLocalVoiceFailed(clientMessageId)
					onPersisted(false)
					return@launch
				}
				if (timelineReducer.isCancelledClientMessageId(clientMessageId)) {
					repository.deleteLocalMessageByClientMessageId(activeConversationId, clientMessageId)
					onPersisted(false)
					return@launch
				}
				onPersisted(true)
			}
		}
		stateFlow.update { state ->
			when (state) {
				is DirectChatScreenState.HasData -> state.copy(
					messages = timelineReducer.upsertMessage(state.messages, message),
                    replyDraft = if (state.replyDraft == draft) null else state.replyDraft,
					scrollToBottomRequestToken = nextScrollRequestToken(),
				)
				is DirectChatScreenState.NoMessages -> {
					DirectChatScreenState.HasData(
						conversationId = conversationId ?: ChatTimelineReducer.LOCAL_ONLY_CONVERSATION_ID,
						header = header,
						messages = listOf(message),
						scrollToBottomRequestToken = nextScrollRequestToken(),
						peerIsOnline = state.peerIsOnline,
						peerLastSeenAtMillis = state.peerLastSeenAtMillis,
					)
				}
				else -> state
			}
		}
		return "cmid_$clientMessageId"
	}

	fun addLocalImages(
		items: List<DirectChatStateHolder.LocalImageDraft>,
		groupId: String?,
		fallbackConversationId: Long? = null,
		fallbackHeader: ChatThreadHeaderModel? = null,
		replyToMessageId: Long? = null,
		enqueueOutbox: Boolean = true,
	): List<String> {
		if (items.isEmpty()) return emptyList()
		val current = stateFlow.value
        val draft = (current as? DirectChatScreenState.HasData)?.replyDraft
        val targetId = replyToMessageId ?: draft?.messageId
		val header = when (current) {
			is DirectChatScreenState.HasData -> current.header
			is DirectChatScreenState.NoMessages -> current.header
			else -> fallbackHeader ?: return emptyList()
		}
		val conversationId = when (current) {
			is DirectChatScreenState.HasData -> current.conversationId
			is DirectChatScreenState.NoMessages -> current.conversationId
			else -> fallbackConversationId
		}
		val currentMessages = when (current) {
			is DirectChatScreenState.HasData -> current.messages
			is DirectChatScreenState.NoMessages -> emptyList()
			else -> emptyList()
		}
		val baseCreatedAt = timelineReducer.nextOutgoingCreatedAtMillis(currentMessages)
		val clientMessageIds = ArrayList<String>(items.size)
		val newMessages = ArrayList<ChatMessageItemModel>(items.size)

		items.forEachIndexed { index, item ->
			val optimisticId = timelineReducer.nextOptimisticMessageId()
			val clientMessageId = timelineReducer.nextClientMessageId(optimisticId)
			clientMessageIds += clientMessageId
			val message = ChatMessageItemModel(
				id = optimisticId,
				clientMessageId = clientMessageId,
				senderUserId = header.selfUserId?.trim()?.takeIf(String::isNotEmpty) ?: "self",
				text = item.caption.orEmpty(),
				createdAtMillis = baseCreatedAt + index,
				isOutgoing = true,
				replyToMessageId = targetId,
                replyToMessageText = draft?.takeIf { it.messageId == targetId }?.preview,
				deliveryState = ChatDeliveryState.SENDING,
				content = ChatMessageContent.Image(
					localPath = item.localPath,
					remoteUrl = null,
					width = item.width,
					height = item.height,
					groupId = groupId,
					position = index,
					uploadState = VideoUploadState.Uploading,
					thumbnailUrl = item.thumbnailUrl,
				),
			)
			localImageMessages[clientMessageId] = message
			newMessages += message

		}

		draft?.takeIf { it.messageId == targetId }?.let { pendingImageReplies[clientMessageIds.first()] = it }
		stateFlow.update { state ->
			when (state) {
				is DirectChatScreenState.HasData -> {
					var updatedMessages = state.messages
					for (msg in newMessages) {
						updatedMessages = timelineReducer.upsertMessage(updatedMessages, msg)
					}
					state.copy(
						messages = updatedMessages,
						replyDraft = if (state.replyDraft == draft) null else state.replyDraft,
						scrollToBottomRequestToken = nextScrollRequestToken(),
					)
				}
				is DirectChatScreenState.NoMessages -> {
					DirectChatScreenState.HasData(
						conversationId = conversationId ?: ChatTimelineReducer.LOCAL_ONLY_CONVERSATION_ID,
						header = header,
						messages = newMessages,
						scrollToBottomRequestToken = nextScrollRequestToken(),
						peerIsOnline = state.peerIsOnline,
						peerLastSeenAtMillis = state.peerLastSeenAtMillis,
					)
				}
				else -> {
					DirectChatScreenState.HasData(
						conversationId = conversationId ?: ChatTimelineReducer.LOCAL_ONLY_CONVERSATION_ID,
						header = header,
						messages = newMessages,
						scrollToBottomRequestToken = nextScrollRequestToken(),
					)
				}
			}
		}

		if (enqueueOutbox && conversationId != null && conversationId > 0L) {
			scope.launch { persistLocalImages(clientMessageIds) }
		}
		return clientMessageIds
	}

	fun addLocalImage(
		localPath: String,
		caption: String?,
		groupId: String?,
		position: Int,
		width: Int,
		height: Int,
		fallbackConversationId: Long? = null,
		fallbackHeader: ChatThreadHeaderModel? = null,
		replyToMessageId: Long? = null,
	): String {
		val ids = addLocalImages(
			items = listOf(
				DirectChatStateHolder.LocalImageDraft(
					localPath = localPath,
					caption = caption,
					width = width,
					height = height,
				)
			),
			groupId = groupId,
			fallbackConversationId = fallbackConversationId,
			fallbackHeader = fallbackHeader,
			replyToMessageId = replyToMessageId,
		)
		return ids.firstOrNull()?.let { "cmid_$it" }.orEmpty()
	}

	fun updateLocalImageSource(
		clientMessageId: String,
		localPath: String,
		width: Int,
		height: Int,
		thumbnailUrl: String? = null,
	) {
		val normalizedClientMessageId = clientMessageId.trim().takeIf(String::isNotEmpty) ?: return
		val currentMessage = localImageMessages[normalizedClientMessageId] ?: return
		val updatedMessage = currentMessage.copy(
			content = (currentMessage.content as? ChatMessageContent.Image)?.copy(
				localPath = localPath,
				width = if (width > 0) width else (currentMessage.content as? ChatMessageContent.Image)?.width ?: 0,
				height = if (height > 0) height else (currentMessage.content as? ChatMessageContent.Image)?.height ?: 0,
				thumbnailUrl = thumbnailUrl ?: (currentMessage.content as? ChatMessageContent.Image)?.thumbnailUrl,
			) ?: currentMessage.content,
		)
		localImageMessages[normalizedClientMessageId] = updatedMessage
		stateFlow.update { state ->
			if (state is DirectChatScreenState.HasData) {
				state.copy(messages = timelineReducer.upsertMessage(state.messages, updatedMessage))
			} else state
		}
	}

	suspend fun persistLocalImages(clientIds: List<String>): Boolean {
		val state = stateFlow.value as? DirectChatScreenState.HasData ?: return false
		val conversationId = state.conversationId
		if (conversationId <= 0L || clientIds.isEmpty()) return false
		val images = clientIds.map { localImageMessages[it] ?: return false }
		val draft = pendingImageReplies.remove(clientIds.first())
		val result = repository.storeOutgoingImages(conversationId, state.header, images) {
			clientIds.none(timelineReducer::isCancelledClientMessageId) && activeConversationIdOrNull() == conversationId
		}
		if (result.isSuccess) return true
		result.exceptionOrNull()?.let { if (it is kotlinx.coroutines.CancellationException) throw it }
		clientIds.forEach { localImageMessages.remove(it) }
		stateFlow.update {
			if (it is DirectChatScreenState.HasData && it.conversationId == conversationId) {
				it.copy(messages = it.messages.filterNot { message -> message.clientMessageId in clientIds }, replyDraft = it.replyDraft ?: draft)
			} else it
		}
		return false
	}

	fun resolveLocalImageSent(
		clientMessageId: String,
		serverMessage: ChatMessageItemModel,
		remoteUrl: String,
		width: Int,
		height: Int,
		groupId: String?,
		position: Int,
	) {
		val normalizedClientMessageId = clientMessageId.trim().takeIf(String::isNotEmpty) ?: return
		if (timelineReducer.isCancelledClientMessageId(normalizedClientMessageId)) {
			localImageMessages.remove(normalizedClientMessageId)
			return
		}
		val localMessage = localImageMessages[normalizedClientMessageId]
		val localContent = localMessage?.content as? ChatMessageContent.Image
		val fallbackExisting = (stateFlow.value as? DirectChatScreenState.HasData)?.messages?.find {
			it.clientMessageId?.trim() == normalizedClientMessageId || (serverMessage.id > 0L && it.id == serverMessage.id)
		}
		val existingContent = localContent ?: (fallbackExisting?.content as? ChatMessageContent.Image)
		val serverContent = serverMessage.content as? ChatMessageContent.Image

		val resolvedLocalPath = serverContent?.localPath?.takeIf { it.isNotBlank() }
			?: existingContent?.localPath?.takeIf { it.isNotBlank() }
			?: serverContent?.localPath
			?: existingContent?.localPath

		val resolvedWidth = if (width > 0) width else (serverContent?.width?.takeIf { it > 0 } ?: existingContent?.width ?: 0)
		val resolvedHeight = if (height > 0) height else (serverContent?.height?.takeIf { it > 0 } ?: existingContent?.height ?: 0)
		val resolvedThumbnailUrl = serverContent?.thumbnailUrl?.takeIf { it.isNotBlank() } ?: existingContent?.thumbnailUrl
		val resolvedGroupId = existingContent?.groupId?.takeIf { it.isNotBlank() } ?: groupId ?: serverContent?.groupId

		val resolvedContent = ChatMessageContent.Image(
			localPath = resolvedLocalPath,
			remoteUrl = remoteUrl,
			width = resolvedWidth,
			height = resolvedHeight,
			groupId = resolvedGroupId,
			position = if (position > 0) position else (serverContent?.position?.takeIf { it > 0 } ?: existingContent?.position ?: 0),
			uploadState = VideoUploadState.Uploaded,
			thumbnailUrl = resolvedThumbnailUrl,
			sizeBytes = serverContent?.sizeBytes ?: (existingContent?.sizeBytes ?: 0L),
		)
		val resolvedMessage = serverMessage.copy(
			clientMessageId = serverMessage.clientMessageId ?: normalizedClientMessageId,
			deliveryState = ChatDeliveryState.SENT,
			isOutgoing = true,
			content = resolvedContent,
		)
		localImageMessages.remove(normalizedClientMessageId)
		stateFlow.update { state ->
			when (state) {
				is DirectChatScreenState.HasData -> {
					val updatedMessages = timelineReducer.upsertMessage(state.messages, resolvedMessage)
					state.copy(
						messages = timelineReducer.applyPeerReadState(updatedMessages, state.peerLastReadMessageId),
					)
				}
				else -> state
			}
		}
	}

	fun markLocalImageFailed(clientMessageId: String) {
		val normalizedClientMessageId = clientMessageId.trim().takeIf(String::isNotEmpty) ?: return
		val currentMessage = localImageMessages[normalizedClientMessageId] ?: return
		val updatedMessage = currentMessage.copy(
			deliveryState = ChatDeliveryState.FAILED,
			content = (currentMessage.content as? ChatMessageContent.Image)?.copy(
				uploadState = VideoUploadState.Failed
			) ?: currentMessage.content
		)
		localImageMessages[normalizedClientMessageId] = updatedMessage
		stateFlow.update { state ->
			when (state) {
				is DirectChatScreenState.HasData -> {
					val updatedMessages = timelineReducer.upsertMessage(state.messages, updatedMessage)
					state.copy(messages = timelineReducer.applyPeerReadState(updatedMessages, state.peerLastReadMessageId))
				}
				else -> state
			}
		}
	}

	fun markLocalImageUploading(clientMessageId: String) {
		val normalizedClientMessageId = clientMessageId.trim().takeIf(String::isNotEmpty) ?: return
		val currentMessage = localImageMessages[normalizedClientMessageId] ?: return
		val updatedMessage = currentMessage.copy(
			deliveryState = ChatDeliveryState.SENDING,
			content = (currentMessage.content as? ChatMessageContent.Image)?.copy(
				uploadState = VideoUploadState.Uploading,
			) ?: currentMessage.content,
		)
		localImageMessages[normalizedClientMessageId] = updatedMessage
		stateFlow.update { state ->
			if (state is DirectChatScreenState.HasData) {
				state.copy(messages = timelineReducer.upsertMessage(state.messages, updatedMessage))
			} else state
		}
	}


	fun markLocalVoiceUploading(clientMessageId: String) {
		updateLocalVoiceMessage(clientMessageId) { message ->
			message.copy(
				deliveryState = ChatDeliveryState.SENDING,
				content = (message.content as? ChatMessageContent.Voice)?.copy(
					uploadState = VideoUploadState.Uploading,
				) ?: message.content,
			)
		}
	}

	fun markLocalVoiceFailed(clientMessageId: String) {
		updateLocalVoiceMessage(clientMessageId) { message ->
			message.copy(
				deliveryState = ChatDeliveryState.FAILED,
				content = (message.content as? ChatMessageContent.Voice)?.copy(
					uploadState = VideoUploadState.Failed,
				) ?: message.content,
			)
		}
	}

	suspend fun cancelLocalMedia(clientMessageId: String): Boolean {
		val id = clientMessageId.trim().takeIf(String::isNotEmpty) ?: return false
		val current = stateFlow.value as? DirectChatScreenState.HasData ?: return false
		val item = current.messages.firstOrNull { it.clientMessageId == id } ?: return false
		if (item.id > 0L) return false
		val group = (item.content as? ChatMessageContent.Image)?.groupId
		val ids = if (group == null) setOf(id) else current.messages.mapNotNull { message ->
			message.clientMessageId?.takeIf { (message.content as? ChatMessageContent.Image)?.groupId == group && message.id <= 0L }
		}.toSet()
		val cancelled = try {
			mediaOutboxEngine?.cancel(id, current.conversationId) == true
		} catch (cancelled: kotlinx.coroutines.CancellationException) {
			throw cancelled
		} catch (_: Exception) {
			false
		}
		if (!cancelled) return false
		ids.forEach(::removeLocalMessage)
        repository.forgetCancelledMedia(current.conversationId, current.header.selfUserId, ids)
		stateFlow.update { state ->
			if (state !is DirectChatScreenState.HasData || state.conversationId != current.conversationId) return@update state
			val remaining = state.messages.filterNot { it.id <= 0L && it.clientMessageId in ids }
			if (remaining.isEmpty()) DirectChatScreenState.NoMessages(
				conversationId = state.conversationId,
				header = state.header,
				input = state.input,
				scrollToBottomRequestToken = state.scrollToBottomRequestToken,
				peerIsOnline = state.peerIsOnline,
				peerLastSeenAtMillis = state.peerLastSeenAtMillis,
			) else state.copy(messages = remaining)
		}
		return true
	}

	fun resolveLocalVoiceSent(
		clientMessageId: String,
		serverMessage: ChatMessageItemModel,
		remoteUrl: String,
		durationMs: Long,
		waveform: List<Int>,
	) {
		val normalizedClientMessageId = clientMessageId.trim().takeIf(String::isNotEmpty) ?: return
		if (timelineReducer.isCancelledClientMessageId(normalizedClientMessageId)) {
			localVoiceMessages.remove(normalizedClientMessageId)
			return
		}
		val localMessage = localVoiceMessages[normalizedClientMessageId]
		val localContent = localMessage?.content as? ChatMessageContent.Voice
		val resolvedContent = ChatMessageContent.Voice(
			localPath = localContent?.localPath,
			remoteUrl = remoteUrl,
			durationMs = durationMs,
			waveform = if (waveform.isNotEmpty()) waveform else (localContent?.waveform ?: emptyList()),
			uploadState = VideoUploadState.Uploaded,
		)
		val resolvedMessage = serverMessage.copy(
			clientMessageId = serverMessage.clientMessageId ?: normalizedClientMessageId,
			deliveryState = ChatDeliveryState.SENT,
			isOutgoing = true,
			content = resolvedContent,
		)
		localVoiceMessages.remove(normalizedClientMessageId)
		stateFlow.update { state ->
			when (state) {
				is DirectChatScreenState.HasData -> {
					val updatedMessages = timelineReducer.upsertMessage(state.messages, resolvedMessage)
					state.copy(
						messages = timelineReducer.applyPeerReadState(updatedMessages, state.peerLastReadMessageId),
					)
				}
				else -> state
			}
		}
	}

	fun updateLocalVoiceMessage(
		clientMessageId: String,
		transform: (ChatMessageItemModel) -> ChatMessageItemModel,
	) {
		val normalizedClientMessageId = clientMessageId.trim().takeIf(String::isNotEmpty) ?: return
		val currentMessage = localVoiceMessages[normalizedClientMessageId] ?: return
		val updatedMessage = transform(currentMessage)
		localVoiceMessages[normalizedClientMessageId] = updatedMessage
		stateFlow.update { state ->
			when (state) {
				is DirectChatScreenState.HasData -> {
					val updatedMessages = timelineReducer.upsertMessage(state.messages, updatedMessage)
					state.copy(messages = timelineReducer.applyPeerReadState(updatedMessages, state.peerLastReadMessageId))
				}
				else -> state
			}
		}
	}

	private fun updateLocalVideoCircleMessage(
		clientMessageId: String,
		transform: (ChatMessageItemModel) -> ChatMessageItemModel,
	) {
		val normalizedClientMessageId = clientMessageId.trim().takeIf(String::isNotEmpty) ?: return
		val currentMessage = localVideoCircleMessages[normalizedClientMessageId] ?: return
		val updatedMessage = transform(currentMessage)
		localVideoCircleMessages[normalizedClientMessageId] = updatedMessage
		stateFlow.update { state ->
			when (state) {
				is DirectChatScreenState.HasData -> {
					val updatedMessages = timelineReducer.upsertMessage(state.messages, updatedMessage)
					state.copy(messages = timelineReducer.applyPeerReadState(updatedMessages, state.peerLastReadMessageId))
				}
				else -> state
			}
		}
	}

	fun mergeLocalMediaMessages(messages: List<ChatMessageItemModel>): List<ChatMessageItemModel> {
        if (localVideoCircleMessages.isEmpty() && localVoiceMessages.isEmpty() && localImageMessages.isEmpty()) return messages
        return timelineReducer.mergeMessages(messages + localVideoCircleMessages.values + localVoiceMessages.values + localImageMessages.values)
    }

	fun removeLocalMessage(clientMessageId: String) {
		localVideoCircleMessages.remove(clientMessageId)
		localVoiceMessages.remove(clientMessageId)
		localImageMessages.remove(clientMessageId)
	}

	fun clearLocalMedia() {
		localVideoCircleMessages.clear()
		localVoiceMessages.clear()
		localImageMessages.clear()
		pendingImageReplies.clear()
	}

	fun dispose(clearLocalMedia: Boolean) {
		outgoingRecordingJob?.cancel()
		outgoingRecordingJob = null
		localRecordingStartedAtMillis = null
		if (clearLocalMedia) {
			clearLocalMedia()
		}
	}
}
