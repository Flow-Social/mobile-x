package me.floow.shared.chats.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import me.floow.domain.cache.DirectChatsLocalStore
import me.floow.shared.chats.media.ChatMediaPermissionType
import me.floow.shared.chats.media.rememberChatMediaPermissionRequester
import me.floow.shared.chats.model.ChatDeliveryState
import me.floow.shared.chats.model.ChatMessageContent
import me.floow.shared.chats.model.ChatMessageItemModel
import me.floow.shared.chats.model.ChatThreadHeaderModel
import me.floow.shared.chats.model.withSavedMessagesSemantics
import me.floow.shared.chats.uilogic.direct.DirectChatInitialRequest
import me.floow.shared.chats.uilogic.direct.DirectChatScreenState
import me.floow.shared.chats.uilogic.direct.DirectChatStateHolder
import me.floow.shared.media.voice.createVoicePlayer
import me.floow.uikit.chat.common.ElevatedMessageData
import me.floow.uikit.chat.components.videocircle.VideoCircleFlightOverlay
import me.floow.uikit.chat.input.ChatInputController
import me.floow.uikit.chat.model.ChatContextMenuAction
import me.floow.uikit.chat.model.ChatDraftImage
import me.floow.uikit.chat.model.ChatRecordButtonMode
import me.floow.uikit.chat.model.ChatSelectionState
import me.floow.uikit.chat.model.ChatViewportSnapshot
import me.floow.uikit.chat.model.ImageMessage
import me.floow.uikit.chat.model.VideoCircleOutMessage
import me.floow.uikit.chat.model.VideoRecordingState
import me.floow.uikit.chat.model.VoiceDraftUiState
import me.floow.uikit.chat.model.VoiceMessage
import me.floow.uikit.chat.model.VoiceRecordingInputState
import org.koin.compose.koinInject

@Composable
internal fun SharedDirectChatRoute(
	stateHolder: DirectChatStateHolder,
	initialRequest: DirectChatInitialRequest,
	onOpenPlaybackMessage: (ChatPlaybackTarget) -> Unit,
	showVideoSurface: Boolean = true,
	onBackClick: () -> Unit,
	onShowMessage: (String) -> Unit,
	onCopyText: (String) -> Unit = {},
	onReplyCreatedFeedback: () -> Unit = {},
	onHeaderClick: (() -> Unit)? = null,
	emojiPanel: @Composable (ChatInputController) -> Unit = { controller ->
		me.floow.shared.chats.emoji.FlowEmojiPanel(
			onEmojiPicked = controller::insertEmoji,
			onDelete = controller::deleteBackward,
			canDelete = controller.textFieldValue.selection.end > 0 || controller.textFieldValue.selection.start > 0,
		)
	},
	videoRecordingOverlay: (@Composable (Int, Rect?, Modifier) -> Unit)? = null,
	recordingState: VideoRecordingState? = null,
	onRecordButtonPress: (() -> Unit)? = null,
	onRecordButtonRelease: (() -> Unit)? = null,
	onRecordSwipeUp: (() -> Unit)? = null,
	onRecordSwipeLeft: (() -> Unit)? = null,
	onRecordDrag: ((Float, Float) -> Unit)? = null,
	onRecordStopClick: (() -> Unit)? = null,
	onRecordSendClick: (() -> Unit)? = null,
	onViewportSnapshotChanged: (ChatViewportSnapshot) -> Unit = {},
	videoCircleInteractionActive: Boolean = false,
	videoCircleContent: (@Composable (VideoCircleOutMessage, Boolean, Dp, () -> Unit) -> Unit)? = null,
	voiceContent: (@Composable (VoiceMessage, Boolean, () -> Unit) -> Unit)? = null,
	imageContent: (@Composable (
		message: ImageMessage,
		isSelectionMode: Boolean,
		selectedImageIds: Set<Long>,
		onToggleImageSelection: (Long) -> Unit,
		onClick: () -> Unit,
		onLongClick: () -> Unit,
		onRetry: (String) -> Unit,
		onCancel: (String) -> Unit,
	) -> Unit)? = null,
	onImageRetry: ((String) -> Unit)? = null,
	onImageCancel: ((String) -> Unit)? = null,
	onAttachClick: (() -> Unit)? = null,
	recordButtonMode: ChatRecordButtonMode? = null,
	onRecordButtonModeToggle: (() -> Unit)? = null,
	voiceDraft: VoiceDraftUiState? = null,
	onVoiceDraftPlayPause: () -> Unit = {},
	onVoiceDraftSeek: (Float) -> Unit = {},
	onVoiceDraftDelete: () -> Unit = {},
	onVoiceDraftSend: () -> Unit = {},
	voiceRecordingState: VoiceRecordingInputState = VoiceRecordingInputState(),
	imageDrafts: List<ChatDraftImage> = emptyList(),
	onImageDraftRemove: (String) -> Unit = {},
	onImageDraftReorder: (List<String>) -> Unit = {},
	onImageDraftSend: () -> Unit = {},
	bubbleBoundsByMessageKey: SnapshotStateMap<String, Rect> = mutableStateMapOf(),
	modifier: Modifier = Modifier,
) {
	val state by stateHolder.state.collectAsState()
	val outboxTasks by stateHolder.mediaOutboxTasks.collectAsState()
	val mediaDownloadStates by stateHolder.mediaDownloadStates.collectAsState()
	val strings = rememberSharedChatStrings()
	val scope = rememberCoroutineScope()
	val snackbarHostState = remember { SnackbarHostState() }
	val playbackSession = LocalChatPlayback.current
	val voicePlayer = playbackSession.voice
	val voicePlayback = voicePlayer.state.collectAsState()
	val draftPlayer = remember { createVoicePlayer() }
	val haptics = LocalHapticFeedback.current
	DisposableEffect(draftPlayer) { onDispose { draftPlayer.release() } }
	val rowBoundsByMessageKey = remember(stateHolder) { mutableStateMapOf<String, Rect>() }
	val effectiveBubbleBoundsByMessageKey = remember(stateHolder) { bubbleBoundsByMessageKey }
	var activeContextMenuMessageId by remember(stateHolder) { mutableStateOf<Long?>(null) }
	var contextMenuFallbackAnchorRect by remember(stateHolder) { mutableStateOf<Rect?>(null) }
	var contextMenuFallbackHighlightRect by remember(stateHolder) { mutableStateOf<Rect?>(null) }
	var contextMenuElevatedData by remember(stateHolder) { mutableStateOf<ElevatedMessageData?>(null) }
	var selectedMessageIds by remember(stateHolder) { mutableStateOf<Set<Long>>(emptySet()) }
	var pendingDeleteMessageId by remember(stateHolder) { mutableStateOf<Long?>(null) }
	var isDeleteSelectionConfirmationVisible by remember(stateHolder) { mutableStateOf(false) }

	val directChatsLocalStore: DirectChatsLocalStore = koinInject()
	val cachedConversation = remember(initialRequest.conversationId, initialRequest.peerUserId) {
		initialRequest.conversationId?.let { directChatsLocalStore.getCachedConversationSync(it) }
			?: directChatsLocalStore.getCachedConversationByPeerIdSync(initialRequest.peerUserId)
	}
	val initialAvatarThumb = cachedConversation?.peer?.avatarThumb

	val chatDraftKey = remember(initialRequest) {
		initialRequest.conversationId?.toString()?.takeIf { it != "0" }
			?: initialRequest.peerUserId.trim().takeIf(String::isNotEmpty)
			?: "draft_chat"
	}
	val mediaHost = rememberDirectChatMediaHost(
		chatDraftKey = chatDraftKey,
		stateHolder = stateHolder,
		scope = scope,
		playbackSession = playbackSession,
		draftPlayer = draftPlayer,
		haptics = haptics,
		externalImageDrafts = imageDrafts,
		externalVoiceDraft = voiceDraft,
	)

	val effectiveImageDrafts = if (imageDrafts.isNotEmpty()) imageDrafts else mediaHost.localImageDrafts
	val effectiveVoiceDraft = voiceDraft ?: mediaHost.internalVoiceDraft

	val effectiveImageDraftRemove: (String) -> Unit = { id ->
		if (imageDrafts.isNotEmpty()) {
			onImageDraftRemove(id)
		} else {
			mediaHost.localImageDrafts = mediaHost.localImageDrafts.filterNot { it.id == id }
		}
	}
	val effectiveImageDraftReorder: (List<String>) -> Unit = { ids ->
		if (imageDrafts.isNotEmpty()) {
			onImageDraftReorder(ids)
		} else {
			val byId = mediaHost.localImageDrafts.associateBy { it.id }
			mediaHost.localImageDrafts = ids.mapNotNull { byId[it] }
		}
	}
	val effectiveImageDraftSend: () -> Unit = {
		if (imageDrafts.isNotEmpty()) onImageDraftSend() else mediaHost.sendLocalImageDrafts()
	}

	val currentMessages = when (val currentState = state) {
		is DirectChatScreenState.HasData -> currentState.messages
		else -> emptyList()
	}
	val messagesById = remember(currentMessages) {
		currentMessages.associateBy(ChatMessageItemModel::id)
	}
	val playbackConversationId = (state as? DirectChatScreenState.HasData)?.conversationId?.takeIf { it > 0L }
		?: initialRequest.conversationId?.takeIf { it > 0L }

	fun playbackTarget(messageId: Long, uiKey: String): ChatPlaybackTarget? =
		messagesById[messageId]?.let { message ->
			ChatPlaybackTarget(
				playbackConversationId, initialRequest.peerUserId, initialRequest.peerDisplayName,
				initialRequest.peerAvatarUrl, initialRequest.isSavedMessages, message, uiKey,
			)
		}

	val contextMenuMessage = activeContextMenuMessageId?.let(messagesById::get)
	fun editTarget(message: ChatMessageItemModel): ChatMessageItemModel? {
		if (!message.isOutgoing || message.isDeleted || message.id <= 0L) return null
		if (message.content is ChatMessageContent.Text) return message
		val image = message.content as? ChatMessageContent.Image ?: return null
		if (message.imageCaption().isNotBlank()) return message
		val albumId = image.groupId?.takeIf(String::isNotBlank) ?: return null
		return currentMessages.firstOrNull {
			it.isOutgoing && !it.isDeleted && it.id > 0L &&
				(it.content as? ChatMessageContent.Image)?.groupId == albumId &&
				it.imageCaption().isNotBlank()
		}
	}
	val editingMessage = (state as? DirectChatScreenState.HasData)?.editingMessageId != null
	val contextMenuMessageKey = remember(contextMenuMessage) { contextMenuMessage?.uiMessageKey() }
	val isContextMenuOutgoing = contextMenuMessage?.isOutgoing
	val liveContextMenuAnchorRect by remember(
		contextMenuMessage,
		contextMenuMessageKey,
		contextMenuFallbackAnchorRect,
		effectiveBubbleBoundsByMessageKey,
		rowBoundsByMessageKey,
	) {
		derivedStateOf {
			val candidateKeys = candidateContextBoundsKeys(
				contextMenuMessage,
				contextMenuMessageKey,
				effectiveBubbleBoundsByMessageKey,
				rowBoundsByMessageKey,
			)
			candidateKeys.firstNotNullOfOrNull(effectiveBubbleBoundsByMessageKey::get)
				?: contextMenuFallbackAnchorRect
				?: candidateKeys.firstNotNullOfOrNull(rowBoundsByMessageKey::get)
		}
	}
	val liveContextMenuHighlightRect by remember(
		contextMenuMessage,
		contextMenuMessageKey,
		contextMenuFallbackHighlightRect,
		effectiveBubbleBoundsByMessageKey,
	) {
		derivedStateOf {
			val candidateKeys = candidateContextBoundsKeys(
				contextMenuMessage,
				contextMenuMessageKey,
				effectiveBubbleBoundsByMessageKey,
				emptyMap(),
			)
			candidateKeys.firstNotNullOfOrNull(effectiveBubbleBoundsByMessageKey::get)
				?: contextMenuFallbackHighlightRect
		}
	}
	val selectionMode = selectedMessageIds.isNotEmpty()
	val selectedMessages = remember(selectedMessageIds, messagesById) {
		selectedMessageIds.mapNotNull(messagesById::get)
	}
	val selectedCopyText = remember(selectedMessages) {
		selectedMessages
			.filterNot(ChatMessageItemModel::isDeleted)
			.map(ChatMessageItemModel::text)
			.filter(String::isNotBlank)
			.joinToString(separator = "\n")
	}
	val selectionState = remember(selectedMessageIds, selectedCopyText, selectedMessages) {
		ChatSelectionState(
			selectedMessageIds = selectedMessageIds,
			selectedCount = selectedMessageIds.size,
			canCopy = selectedCopyText.isNotBlank(),
			canDelete = selectedMessages.isNotEmpty() && selectedMessages.all { it.isOutgoing && !it.isDeleted },
			copyText = selectedCopyText,
		)
	}
	val contextMenuActions = remember(contextMenuMessage, currentMessages) {
		contextMenuMessage?.let { resolveContextMenuActions(it, canEdit = editTarget(it) != null) }.orEmpty()
	}
	fun clearContextMenuState() {
		activeContextMenuMessageId = null
		contextMenuFallbackAnchorRect = null
		contextMenuFallbackHighlightRect = null
		contextMenuElevatedData = null
	}
	fun clearSelectionUiState() {
		selectedMessageIds = emptySet()
		isDeleteSelectionConfirmationVisible = false
	}
	fun toggleMessageSelection(messageId: Long) {
		val clickedMsg = messagesById[messageId]
		val imgGroupId = (clickedMsg?.content as? ChatMessageContent.Image)?.groupId?.takeIf(String::isNotBlank)
		if (imgGroupId != null) {
			val albumIds = currentMessages.filter {
				(it.content as? ChatMessageContent.Image)?.groupId == imgGroupId
			}.map { it.id }.toSet()
			val allSelected = albumIds.isNotEmpty() && albumIds.all { it in selectedMessageIds }
			selectedMessageIds = if (allSelected) selectedMessageIds - albumIds else selectedMessageIds + albumIds
		} else {
			selectedMessageIds = selectedMessageIds.toggle(messageId)
		}
	}

	LaunchedEffect(stateHolder, initialRequest) {
		if (stateHolder.activeRequest != initialRequest) {
			stateHolder.load(initialRequest)
		}
	}
	DisposableEffect(stateHolder) {
		onDispose { stateHolder.dispose() }
	}
	LaunchedEffect(messagesById) {
		selectedMessageIds = selectedMessageIds.filter(messagesById::containsKey).toSet()
		if (activeContextMenuMessageId != null && activeContextMenuMessageId !in messagesById) {
			clearContextMenuState()
		}
		if (pendingDeleteMessageId != null && pendingDeleteMessageId !in messagesById) {
			pendingDeleteMessageId = null
		}
		if (selectedMessageIds.isEmpty()) {
			isDeleteSelectionConfirmationVisible = false
		}
	}
	LaunchedEffect(activeContextMenuMessageId, liveContextMenuAnchorRect, liveContextMenuHighlightRect) {
		if (activeContextMenuMessageId != null && liveContextMenuAnchorRect == null && liveContextMenuHighlightRect == null) {
			clearContextMenuState()
		}
	}
	LaunchedEffect(activeContextMenuMessageId) {
		if (activeContextMenuMessageId == null) return@LaunchedEffect
		withFrameNanos { }
		val hasLiveBounds = contextMenuMessageKey?.let {
			bubbleBoundsByMessageKey.containsKey(it) || rowBoundsByMessageKey.containsKey(it)
		} == true
		if (hasLiveBounds) {
			contextMenuFallbackAnchorRect = null
			contextMenuFallbackHighlightRect = null
		}
	}
	LaunchedEffect(stateHolder) {
		stateHolder.events.collectLatest { event ->
			when (event) {
				is DirectChatStateHolder.Event.ShowMessage -> snackbarHostState.showSnackbar(event.message)
			}
		}
	}

	val bubbleCornerRadiusPx = with(LocalDensity.current) { 16.dp.toPx() }
	val imageViewerHost = rememberDirectChatImageViewerHost(
		title = initialRequest.peerDisplayName,
		bubbleCornerRadiusPx = bubbleCornerRadiusPx,
	)

	var showMenu by remember(stateHolder) { mutableStateOf(false) }
    var showSearch by remember(stateHolder) { mutableStateOf(false) }
    var confirmDelete by remember(stateHolder) { mutableStateOf(false) }
    var deleting by remember(stateHolder) { mutableStateOf(false) }
    var forwarding by remember(stateHolder) { mutableStateOf(emptyList<Long>()) }
    val conversationId = stateHolder.activeConversationIdOrNull() ?: playbackConversationId
    val listRepository = koinInject<me.floow.shared.chats.uilogic.ChatsListRepository>()
    val internalRecordingState by mediaHost.internalRecordingStateHolder.state.collectAsState()
	val effectiveRecordingState = recordingState ?: internalRecordingState
	val effectiveRecordButtonMode = recordButtonMode ?: mediaHost.internalRecordButtonMode
	val effectiveRecordButtonModeToggle = onRecordButtonModeToggle ?: mediaHost::toggleRecordButtonMode
	val effectiveVoiceRecordingState = remember(voiceRecordingState) {
		{
			if (voiceRecordingState.isRecording || voiceRecordingState.isLocked) voiceRecordingState
			else mediaHost.internalVoiceRecordingState
		}
	}

	val checkMediaPermission = rememberChatMediaPermissionRequester(
		onGranted = { type ->
			if (type == ChatMediaPermissionType.VIDEO) {
				mediaHost.platformVideoRecorder?.prepareCamera()
			}
		}
	)

	val effectiveRecordButtonPress = onRecordButtonPress ?: {
		mediaHost.onRecordPress(effectiveRecordButtonMode, checkMediaPermission)
	}
	val effectiveRecordButtonRelease = onRecordButtonRelease ?: {
		mediaHost.onRecordRelease(effectiveRecordButtonMode)
	}
	val effectiveRecordSwipeUp = onRecordSwipeUp ?: {
		mediaHost.onRecordSwipeUp(effectiveRecordButtonMode)
	}
	val effectiveRecordSwipeLeft = onRecordSwipeLeft ?: {
		mediaHost.onRecordSwipeLeft(effectiveRecordButtonMode)
	}
	val effectiveRecordDrag = onRecordDrag ?: { x, y ->
		mediaHost.onRecordDrag(effectiveRecordButtonMode, x, y)
	}
	val effectiveRecordStopClick = onRecordStopClick ?: {
		mediaHost.onRecordStopClick(effectiveRecordButtonMode)
	}
	val effectiveRecordSendClick = onRecordSendClick ?: {
		mediaHost.onRecordSendClick(effectiveRecordButtonMode)
	}
	val effectiveVoiceDraftSend: () -> Unit = {
		if (mediaHost.internalVoiceRecordingState.isLocked) {
			effectiveRecordSendClick()
		} else {
			onVoiceDraftSend()
		}
	}

	val isBackHandlerEnabled = imageViewerHost.isOpen ||
		isDeleteSelectionConfirmationVisible ||
		pendingDeleteMessageId != null ||
		activeContextMenuMessageId != null ||
		selectionMode

	PlatformBackHandler(enabled = isBackHandlerEnabled) {
		when {
			imageViewerHost.isOpen -> imageViewerHost.requestClose()
			activeContextMenuMessageId != null -> clearContextMenuState()
			selectionMode -> clearSelectionUiState()
			else -> onBackClick()
		}
	}

	val effectiveVoiceContent: @Composable (VoiceMessage, Boolean, () -> Unit) -> Unit = voiceContent ?: { message, _, _ ->
		DirectChatVoiceBubble(
			message = message,
			voicePlayback = voicePlayback,
			playbackSession = playbackSession,
			draftPlayer = draftPlayer,
			voicePlayer = voicePlayer,
			playbackConversationId = playbackConversationId,
			peerUserId = initialRequest.peerUserId,
			outboxTasks = outboxTasks,
			playbackTarget = ::playbackTarget,
			stateHolder = stateHolder,
		)
	}

	val effectiveVideoCircleContent: @Composable (VideoCircleOutMessage, Boolean, Dp, () -> Unit) -> Unit =
		videoCircleContent ?: { message, isSelectionMode, maxWidth, _ ->
			DirectChatVideoCircleBubble(
				message = message,
				isSelectionMode = isSelectionMode,
				maxWidth = maxWidth,
				outboxTasks = outboxTasks,
				playbackSession = playbackSession,
				draftPlayer = draftPlayer,
				playbackConversationId = playbackConversationId,
				peerUserId = initialRequest.peerUserId,
				activeVideoFlight = mediaHost.activeVideoFlight,
				activeContextMenuMessageId = activeContextMenuMessageId,
				showVideoSurface = showVideoSurface,
				playbackTarget = ::playbackTarget,
				onToggleMessageSelection = ::toggleMessageSelection,
				stateHolder = stateHolder,
			)
		}

	val effectiveVideoRecordingOverlay: @Composable (Int, Rect?, Modifier) -> Unit =
		videoRecordingOverlay ?: { bottomInset, controlBounds, overlayModifier ->
			mediaHost.DefaultVideoRecordingOverlay(
				recordingState = effectiveRecordingState,
				bottomInset = bottomInset,
				controlBounds = controlBounds,
				onStopClick = effectiveRecordStopClick,
				overlayModifier = overlayModifier,
			)
		}

	val effectiveImageContent: @Composable (
		ImageMessage,
		Boolean,
		Set<Long>,
		(Long) -> Unit,
		() -> Unit,
		() -> Unit,
		(String) -> Unit,
		(String) -> Unit,
	) -> Unit = imageContent ?: { albumMessage, isSelectionMode, selectedImageIds, onToggle, onClick, onLongClick, onRetry, onCancel ->
		DirectChatImageAlbumBubble(
			albumMessage = albumMessage,
			isSelectionMode = isSelectionMode,
			selectedImageIds = selectedImageIds,
			onToggleImageSelection = onToggle,
			onClick = onClick,
			onLongClick = onLongClick,
			onRetry = onRetry,
			onCancel = onCancel,
			outboxTasks = outboxTasks,
			mediaDownloadStates = mediaDownloadStates,
			imageViewerHost = imageViewerHost,
			stateHolder = stateHolder,
		)
	}

	var isAttachmentPickerVisible by remember { mutableStateOf(false) }
	val effectiveOnAttachClick = onAttachClick ?: { isAttachmentPickerVisible = true }
	val effectiveOnImageRetry: (String) -> Unit = onImageRetry ?: { id: String -> stateHolder.retryMediaMessage(id); Unit }
	val effectiveOnImageCancel: (String) -> Unit = onImageCancel ?: { id: String -> stateHolder.cancelLocalImage(id); Unit }

	SharedDirectChatScreen(
		sendTransitions = mediaHost.sendTransitions,
		onMediaSendAnchor = { anchor, bounds ->
			if (bounds.width > 0f && bounds.height > 0f) mediaHost.mediaSendAnchors[anchor] = bounds
		},
		state = state,
		initialHeader = initialRequest.toInitialHeader(initialAvatarThumb),
		selectionState = selectionState,
		activeContextMenuMessageId = activeContextMenuMessageId,
		contextMenuActions = contextMenuActions,
		resolveContextMenuActions = { messageId ->
			messagesById[messageId]?.let { resolveContextMenuActions(it, canEdit = editTarget(it) != null) }.orEmpty()
		},
		onBackClick = onBackClick,
		onHeaderClick = if (initialRequest.isSavedMessages) null else onHeaderClick,
        onMoreClick = if (deleting) null else ({ showMenu = true }),
        onForwardSelectionClick = if (selectedMessages.isNotEmpty() && selectedMessages.all { it.id > 0 && !it.isDeleted }) ({
            forwarding = selectedMessages.map { it.id }.sorted()
        }) else null,
		onInputChange = stateHolder::updateInput,
		onSendClick = {
			if (!editingMessage && effectiveImageDrafts.isNotEmpty()) {
				effectiveImageDraftSend()
				null
			} else stateHolder.sendOrEdit()
		},
		onReplyClick = stateHolder::addReply,
		onClearReplyClick = stateHolder::clearReply,
		onEditClick = stateHolder::startEditing,
		onCancelEditClick = stateHolder::cancelEditing,
		onDeleteClick = { stateHolder.deleteMessage(it) },
		onTogglePinClick = stateHolder::togglePin,
		onLoadMore = stateHolder::loadMore,
		onRetryNewerPage = stateHolder::retryNewerPage,
		onRequestScrollToBottom = stateHolder::requestScrollToBottom,
		onUserStartedScroll = stateHolder::onUserStartedScroll,
		onViewportSnapshotChanged = { snapshot ->
			stateHolder.onViewportSnapshotChanged(snapshot)
			onViewportSnapshotChanged(snapshot)
		},
		onScrollSettled = stateHolder::onScrollSettled,
		onAnchorRestoreSettled = stateHolder::onAnchorRestoreSettled,
		onAnchorRestoreTimedOut = stateHolder::onAnchorRestoreTimedOut,
		onMessageClick = { messageId ->
			if (selectionMode) toggleMessageSelection(messageId)
		},
		onMessageLongClick = { messageId ->
			clearContextMenuState()
			if (selectedMessageIds.isEmpty()) toggleMessageSelection(messageId)
		},
		onReplyPreviewClick = stateHolder::jumpToMessage,
		onContextMenuOpen = { messageId, anchorRect, highlightRect, elevatedData ->
			activeContextMenuMessageId = messageId
			contextMenuFallbackAnchorRect = anchorRect
			contextMenuFallbackHighlightRect = highlightRect
			contextMenuElevatedData = elevatedData
		},
		contextMenuAnchorRect = liveContextMenuAnchorRect,
		contextMenuHighlightRect = liveContextMenuHighlightRect,
		contextMenuElevatedData = contextMenuElevatedData,
		isContextMenuOutgoing = isContextMenuOutgoing,
		onDismissContextMenu = ::clearContextMenuState,
		onContextMenuActionClick = { action ->
			val message = contextMenuMessage ?: return@SharedDirectChatScreen
			clearContextMenuState()
			when (action) {
				ChatContextMenuAction.Forward -> {
                    val group = (message.content as? ChatMessageContent.Image)?.groupId?.takeIf { it.isNotBlank() }
                    forwarding = if (group == null) listOf(message.id) else currentMessages
                        .filter { (it.content as? ChatMessageContent.Image)?.groupId == group && it.id > 0 && !it.isDeleted }
                        .sortedBy { (it.content as ChatMessageContent.Image).position }.map { it.id }
                }
                ChatContextMenuAction.Reply -> {
					onReplyCreatedFeedback()
					stateHolder.addReply(message.id)
				}
				ChatContextMenuAction.Pin -> stateHolder.togglePin(message.id, true)
				ChatContextMenuAction.Unpin -> stateHolder.togglePin(message.id, false)
				ChatContextMenuAction.CopyText -> {
					onCopyText(message.text)
					scope.launch { snackbarHostState.showSnackbar(strings.copied) }
				}
				ChatContextMenuAction.Edit -> editTarget(message)?.let { stateHolder.startEditing(it.id) }
				ChatContextMenuAction.Select -> toggleMessageSelection(message.id)
				ChatContextMenuAction.Delete -> pendingDeleteMessageId = message.id
				ChatContextMenuAction.Retry -> {
					if (message.deliveryState == ChatDeliveryState.FAILED) {
						val clientMessageId = message.clientMessageId
						if (message.content is ChatMessageContent.Image && clientMessageId != null && onImageRetry != null) {
							onImageRetry(clientMessageId)
						} else {
							stateHolder.retryMessage(message.id)
						}
					}
				}
			}
		},
		pendingDeleteMessageId = pendingDeleteMessageId,
		isDeleteSelectionConfirmationVisible = isDeleteSelectionConfirmationVisible,
		onDismissDeleteMessageConfirmation = { pendingDeleteMessageId = null },
		onDismissDeleteSelectionConfirmation = { isDeleteSelectionConfirmationVisible = false },
		onConfirmDeleteMessage = { messageId ->
			pendingDeleteMessageId = null
			stateHolder.deleteMessages(listOf(messageId))
			true
		},
		onUndoDeleteClick = { stateHolder.undoDeleteMessage() },
		onConfirmDeleteSelection = {
			stateHolder.deleteMessages(selectedMessageIds)
			clearSelectionUiState()
		},
		onSelectionCloseClick = ::clearSelectionUiState,
		onCopySelectionClick = {
			if (selectedCopyText.isNotBlank()) {
				onCopyText(selectedCopyText)
				scope.launch { snackbarHostState.showSnackbar(strings.copied) }
			}
		},
		onDeleteSelectionClick = { isDeleteSelectionConfirmationVisible = true },
		onPinnedMessageClick = stateHolder::jumpToMessage,
		snackbarHostState = snackbarHostState,
		playbackBar = {
			SharedChatPlaybackBar { target ->
				if (target.belongsTo(playbackConversationId, initialRequest.peerUserId)) {
					val currentId = currentMessages.firstOrNull { it.uiMessageKey() == target.uiKey }?.id
					stateHolder.jumpToMessage(currentId ?: target.message.id)
				} else {
					onOpenPlaybackMessage(target)
				}
			}
		},
		onReplyCreatedFeedback = onReplyCreatedFeedback,
		emojiPanel = emojiPanel,
		videoRecordingOverlay = effectiveVideoRecordingOverlay,
		recordingState = effectiveRecordingState,
		onRecordButtonPress = effectiveRecordButtonPress,
		onRecordButtonRelease = effectiveRecordButtonRelease,
		onRecordSwipeUp = effectiveRecordSwipeUp,
		onRecordSwipeLeft = effectiveRecordSwipeLeft,
		onRecordDrag = effectiveRecordDrag,
		onRecordStopClick = effectiveRecordStopClick,
		onRecordSendClick = effectiveRecordSendClick,
		videoCircleInteractionActive = videoCircleInteractionActive,
		videoCircleContent = effectiveVideoCircleContent,
		voiceContent = effectiveVoiceContent,
		imageContent = { albumMessage, isSelectionMode, selectedImageIds, _, onClick, onLongClick, _, _ ->
			effectiveImageContent(
				albumMessage,
				isSelectionMode,
				selectedImageIds,
				{ singleId -> selectedMessageIds = selectedMessageIds.toggle(singleId) },
				onClick,
				onLongClick,
				effectiveOnImageRetry,
				effectiveOnImageCancel,
			)
		},
		onImageRetry = effectiveOnImageRetry,
		onImageCancel = effectiveOnImageCancel,
		onAttachClick = effectiveOnAttachClick,
		recordButtonMode = effectiveRecordButtonMode,
		onRecordButtonModeToggle = effectiveRecordButtonModeToggle,
		voiceDraft = effectiveVoiceDraft,
		onVoiceDraftPlayPause = {
			effectiveVoiceDraft?.let(mediaHost::toggleVoiceDraftPlayPause)
		},
		onVoiceDraftSeek = { fraction ->
			effectiveVoiceDraft?.let { mediaHost.seekVoiceDraft(it, fraction) }
		},
		onVoiceDraftDelete = mediaHost::clearVoiceDraft,
		onVoiceDraftSend = {
			draftPlayer.stop()
			val clip = mediaHost.currentDraftClip
			if (clip != null) {
				mediaHost.clearVoiceDraft()
				mediaHost.sendLocalVoice(clip, fromDraft = true)
			} else {
				effectiveVoiceDraftSend()
			}
		},
		voiceRecordingState = effectiveVoiceRecordingState,
		videoCircleFlightOverlay = { overlayModifier ->
			mediaHost.activeVideoFlight?.let { flight ->
				VideoCircleFlightOverlay(
					flight = flight,
					targetBounds = { effectiveBubbleBoundsByMessageKey[flight.messageUiKey] },
					onFinished = { if (mediaHost.activeVideoFlight === flight) mediaHost.activeVideoFlight = null },
					modifier = overlayModifier,
				)
			}
		},
		imageDrafts = if (editingMessage) emptyList() else effectiveImageDrafts,
		onImageDraftRemove = effectiveImageDraftRemove,
		onImageDraftReorder = effectiveImageDraftReorder,
		rowBoundsByMessageKey = rowBoundsByMessageKey,
		bubbleBoundsByMessageKey = effectiveBubbleBoundsByMessageKey,
		modifier = modifier,
	)

	DirectChatOverlays(
		stateHolder = stateHolder,
		strings = strings,
		isAttachmentPickerVisible = isAttachmentPickerVisible,
		initialSelectedImageUris = effectiveImageDrafts.map { it.uri },
		onDismissAttachmentPicker = { isAttachmentPickerVisible = false },
		onImagesSelected = { uris, caption ->
			isAttachmentPickerVisible = false
			if (uris.isNotEmpty()) {
				mediaHost.localImageDrafts = uris.mapIndexed { index, uri ->
					ChatDraftImage(
						id = "draft_${currentChatEpochMillis()}_${index}_${(100..999).random()}",
						uri = uri,
					)
				}
				if (!caption.isNullOrBlank()) {
					stateHolder.updateInput(caption)
				}
			}
		},
		pendingDeleteMessageId = pendingDeleteMessageId,
		messagesById = messagesById,
		onDismissPendingDelete = { pendingDeleteMessageId = null },
		isDeleteSelectionConfirmationVisible = isDeleteSelectionConfirmationVisible,
		selectedMessageIds = selectedMessageIds,
		onDismissDeleteSelection = { isDeleteSelectionConfirmationVisible = false },
		onClearSelectionUi = ::clearSelectionUiState,
        imageViewerHost = imageViewerHost,
        onForwardImage = { forwarding = listOf(it) },
        onDeleteImage = { pendingDeleteMessageId = it },
    )
    val title = state.headerOrNull()?.title ?: initialRequest.peerDisplayName
    if (showMenu) ChatActionMenu(
        id = conversationId ?: 0L, title = title, onClose = { showMenu = false },
        profile = if (!initialRequest.isSavedMessages && onHeaderClick != null) ({
            showMenu = false
            onHeaderClick()
        }) else null,
        search = if (conversationId != null) ({ showMenu = false
            showSearch = true }) else null,
        delete = if (!initialRequest.isSavedMessages && conversationId != null) ({ showMenu = false
            confirmDelete = true }) else null,
    )
    if (showSearch && conversationId != null) ChatSearchSheet(conversationId, { showSearch = false }) {
        showSearch = false
        stateHolder.jumpToMessage(it)
    }
    if (confirmDelete && conversationId != null) DeleteConversationSheet(conversationId, title, { confirmDelete = false }) { both ->
        confirmDelete = false
        deleting = true
        scope.launch {
            val deleted = listRepository.deleteConversation(conversationId, both)
            deleting = false
            if (deleted.isSuccess) onBackClick() else snackbarHostState.showSnackbar("Не удалось удалить диалог")
        }
    }
    if (forwarding.isNotEmpty()) ForwardMessagesSheet(forwarding, false, { forwarding = emptyList() }) {
        forwarding = emptyList()
        clearSelectionUiState()
        scope.launch { snackbarHostState.showSnackbar("Переслано") }
    }
}

private fun candidateContextBoundsKeys(
	contextMenuMessage: ChatMessageItemModel?,
	contextMenuMessageKey: String?,
	bubbleBoundsByMessageKey: Map<String, Rect>,
	rowBoundsByMessageKey: Map<String, Rect>,
): List<String> {
	val imgGroupId = (contextMenuMessage?.content as? ChatMessageContent.Image)?.groupId?.takeIf(String::isNotBlank)
	return buildList {
		contextMenuMessageKey?.let(::add)
		contextMenuMessage?.clientMessageId?.takeIf(String::isNotBlank)?.let { add("cmid_$it") }
		contextMenuMessage?.id?.let {
			add("msg_$it")
			add(it.toString())
		}
		if (imgGroupId != null) {
			bubbleBoundsByMessageKey.keys.firstOrNull { it.contains(imgGroupId) }?.let(::add)
			rowBoundsByMessageKey.keys.firstOrNull { it.contains(imgGroupId) }?.let(::add)
		}
	}
}

private fun DirectChatInitialRequest.toInitialHeader(avatarThumb: String? = null): ChatThreadHeaderModel {
	return ChatThreadHeaderModel(
		peerUserId = if (isSavedMessages) "" else peerUserId,
		title = if (isSavedMessages) "" else peerDisplayName,
		avatarUrl = peerAvatarUrl,
		avatarThumb = avatarThumb,
		subtitle = null,
		isSavedMessages = isSavedMessages,
	).withSavedMessagesSemantics()
}

private fun Set<Long>.toggle(messageId: Long): Set<Long> =
	if (contains(messageId)) this - messageId else this + messageId

private fun ChatMessageItemModel.uiMessageKey(): String {
	val normalizedClientMessageId = clientMessageId?.trim().orEmpty()
	return if (normalizedClientMessageId.isNotEmpty()) "cmid_$normalizedClientMessageId" else "msg_$id"
}

private fun resolveContextMenuActions(message: ChatMessageItemModel, canEdit: Boolean): List<ChatContextMenuAction> {
    if (message.isDeleted) return emptyList()
    return me.floow.uikit.chat.model.messageActions(
        message.id, message.isOutgoing, message.text.isNotBlank(),
        message.deliveryState == ChatDeliveryState.FAILED, canEdit && message.forwardedFrom == null, pinned = message.isPinned,
    )
}
