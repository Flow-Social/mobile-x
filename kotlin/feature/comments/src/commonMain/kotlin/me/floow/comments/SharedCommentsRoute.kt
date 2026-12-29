package me.floow.comments

import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import me.floow.comments.uilogic.CommentsRouteComponent
import me.floow.domain.models.PostImageVariant
import me.floow.uikit.chat.common.ChatScreenBody
import me.floow.uikit.chat.common.MessageContextMenuOverlay
import me.floow.uikit.chat.components.ChatAlbumBubble
import me.floow.uikit.chat.input.rememberChatInputController
import me.floow.uikit.chat.input.rememberChatInputLayoutState
import me.floow.uikit.chat.model.ChatContextMenuAction
import me.floow.uikit.chat.model.ChatLayoutMode
import me.floow.uikit.chat.model.ChatMessage
import me.floow.uikit.chat.model.ChatScreenConfig
import me.floow.uikit.chat.model.ChatScreenUiState
import me.floow.uikit.chat.model.ChatTopBarMode
import me.floow.uikit.chat.model.DEFAULT_CHAT_MESSAGE_MAX_LENGTH
import me.floow.uikit.chat.model.PostPreviewMessage
import me.floow.uikit.chat.model.resolveReplyTargetId
import me.floow.uikit.chat.states.HasDataState
import me.floow.uikit.components.loading.FlowLoadingIndicator
import me.floow.uikit.components.media.transfer.PostMediaSourceSnapshot
import me.floow.uikit.components.media.transfer.PostMediaTransferStore
import me.floow.uikit.components.media.viewer2.FullscreenImageViewerAction
import me.floow.uikit.components.media.viewer2.FullscreenImageViewerModel
import me.floow.uikit.components.media.viewer2.HostedFullscreenImageViewer
import me.floow.uikit.components.media.viewer2.FullscreenImageViewer
import me.floow.uikit.components.media.viewer2.SharedImageOrigin
import me.floow.uikit.components.media.viewer2.SourceImageScaleMode
import me.floow.uikit.components.media.viewer2.ViewerPhase
import me.floow.uikit.components.media.viewer2.reduce
import me.floow.uikit.components.media.viewer2.rememberFullscreenImageViewerState
import me.floow.uikit.components.media.viewer2.viewerSourceRevealProgress

@Composable
fun SharedCommentsRoute(
	initialData: CommentsRouteInitialData,
	onBackClick: () -> Unit,
	onAuthorClick: (String) -> Unit = {},
	onCopyText: (String) -> Unit = {},
	onForward: ((List<Long>) -> Unit)? = null,
	onCommentCountDelta: (postId: String, delta: Int) -> Unit = { _, _ -> },
	component: CommentsRouteComponent,
	mediaTransferStore: PostMediaTransferStore,
	commentsTitle: String,
	commentsPhotoSubtitle: String,
	onPresentFullscreenViewer: ((HostedFullscreenImageViewer?) -> Unit)? = null,
	modifier: Modifier = Modifier,
	isVisible: Boolean = true,
) {
	val state by component.state.collectAsState()
	val isInitialTargetResolved by component.isInitialTargetResolved.collectAsState()
	val editingTitle = "Edit"
	val inReplyTo = "In reply to"
	val config = remember {
		ChatScreenConfig(
			layoutMode = ChatLayoutMode.OldestAtTop,
			scrollToBottomOnInitialLoad = false,
			showTypingIndicator = false,
			showPinActions = false,
			showEmojiButton = false,
			showMessageStatusIndicators = false,
			scrollToBottomOnInputFocus = false,
			liftMessageListWithIme = true,
			showAuthorHeaderForInMessages = true,
			maxInputLength = DEFAULT_CHAT_MESSAGE_MAX_LENGTH,
			animateJumpToHighlightedMessage = false,
			topBarMode = ChatTopBarMode.TitleOnly,
			topBarTitle = commentsTitle,
			showTopBarDropdown = false
		)
	}
	val inputController = rememberChatInputController(
		text = state.messageFieldValue,
		maxLength = DEFAULT_CHAT_MESSAGE_MAX_LENGTH,
		fallbackPanelHeightPx = 0,
		onTextChanged = component::updateMessageInputField
	)
	val actualImeHeightPx = rememberChatInputLayoutState(controller = inputController)
	val hasDataState = state as? ChatScreenUiState.HasData
	val replyField = state.messageFieldReply
	val sendButtonActive by remember(state, inputController) {
		derivedStateOf { inputController.textFieldValue.text.isNotBlank() }
	}
	val rowBoundsByMessageKey = remember(hasDataState?.timelineSessionToken) { mutableStateMapOf<String, Rect>() }
	val bubbleBoundsByMessageKey = remember(hasDataState?.timelineSessionToken) { mutableStateMapOf<String, Rect>() }
	val messagesById = remember(hasDataState?.messages) {
		hasDataState?.messages
			?.flatMap { it.messages }
			?.associateBy(ChatMessage::id)
			.orEmpty()
	}
	var contextMenuMessageId by remember(hasDataState?.timelineSessionToken) { mutableStateOf<Long?>(null) }
	var pendingDelete by remember(initialData.postId) { mutableStateOf(emptyList<Long>()) }
    var selected by remember(initialData.postId) { mutableStateOf(emptySet<Long>()) }
    fun toggle(id: Long) {
        if (id <= 0 || messagesById[id] is PostPreviewMessage) return
        selected = if (id in selected) selected - id else selected + id
    }
    LaunchedEffect(messagesById) { selected = selected.intersect(messagesById.keys) }
    val selection = remember(selected, messagesById) {
        val items = selected.mapNotNull(messagesById::get).sortedBy { it.id }
        val text = items.map { it.messageText }.filter { it.isNotBlank() }.joinToString("\n")
        me.floow.uikit.chat.model.ChatSelectionState(
            selected, items.size, text.isNotBlank(), items.isNotEmpty() && items.all {
                ChatContextMenuAction.Delete in component.resolveContextMenuActions(it)
            }, text
        )
    }
    fun menuActions(message: ChatMessage) = component.resolveContextMenuActions(message)
        .filterNot { it == ChatContextMenuAction.Forward && onForward == null }

	var contextMenuAnchorRect by remember(hasDataState?.timelineSessionToken) { mutableStateOf<Rect?>(null) }
	var contextMenuHighlightRect by remember(hasDataState?.timelineSessionToken) { mutableStateOf<Rect?>(null) }

	val viewerState = rememberFullscreenImageViewerState()
	val liveOrigins = remember(initialData.postId) { mutableStateMapOf<Int, SharedImageOrigin>() }
	val sourceAspects = remember(initialData.postId) { mutableStateMapOf<Int, Float>() }
	var hiddenPostImageIndex by remember(initialData.postId) { mutableStateOf<Int?>(null) }
	val density = LocalDensity.current
	val postImageCornerRadiusPx = with(density) { 12.dp.toPx() }
	val handoffSnapshot: PostMediaSourceSnapshot? = remember(initialData.mediaTransferToken, initialData.postId) {
		initialData.mediaTransferToken
			?.let(mediaTransferStore::consume)
			?.takeIf { it.postId == initialData.postId }
			?: mediaTransferStore.peek(initialData.postId)?.takeIf { it.postId == initialData.postId }
	}
	val images = remember(initialData.postImageUrls, initialData.postImageVariants, handoffSnapshot) {
		val handoffUrls = handoffSnapshot
			?.urls
			?.map(String::trim)
			?.filter(String::isNotEmpty)
			.orEmpty()
		if (handoffUrls.isNotEmpty()) {
			handoffUrls
		} else {
			initialData.postImageVariants.mapNotNull { variant ->
				variant.fullUrl?.takeIf(String::isNotBlank)
					?: variant.thumbUrl?.takeIf(String::isNotBlank)
			}
		}
	}
	var openingPainter by remember(initialData.postId) { mutableStateOf<Painter?>(null) }
	val viewerModelProvider = {
		if (images.isEmpty()) {
			null
		} else {
			FullscreenImageViewerModel(
				images = images,
				title = initialData.postAuthorName,
				subtitleProvider = { commentsPhotoSubtitle },
				openingPainter = if (viewerState.phase == ViewerPhase.Opening) openingPainter else null,
				originForPage = { page ->
					val safePage = page.coerceIn(0, images.lastIndex)
					liveOrigins[safePage]
						?: handoffSnapshot
							?.boundsByIndex
							?.get(safePage)
							?.toCommentsSharedOrigin(
								postId = initialData.postId,
								index = safePage,
								aspectRatio = resolveImageAspect(
									sourcePainter = null,
									sourceAspect = sourceAspects[safePage],
									fallbackVariant = initialData.postImageVariants.getOrNull(safePage)
								),
								cornerRadiusPx = postImageCornerRadiusPx,
							)
				},
				aspectRatioForPage = { page ->
					val safePage = page.coerceIn(0, images.lastIndex)
					resolveImageAspect(
						sourcePainter = null,
						sourceAspect = sourceAspects[safePage],
						fallbackVariant = initialData.postImageVariants.getOrNull(safePage)
					)
				},
			)
		}
	}
	val hostedViewer = remember(viewerState, onPresentFullscreenViewer) {
		HostedFullscreenImageViewer(
			modelProvider = viewerModelProvider,
			state = viewerState,
			onAction = { action ->
				when (action) {
					is FullscreenImageViewerAction.RequestClose -> {
						val safePage = action.page?.coerceIn(0, (images.size - 1).coerceAtLeast(0))
						val origin = action.origin ?: safePage?.let { viewerModelProvider()?.originForPage?.invoke(it) }
						hiddenPostImageIndex = safePage ?: hiddenPostImageIndex
						viewerState.reduce(
							if (safePage != null) action.copy(page = safePage, origin = origin) else action,
							images.size,
						)
					}

					FullscreenImageViewerAction.CloseAnimationFinished -> {
						viewerState.reduce(action, images.size)
						openingPainter = null
						hiddenPostImageIndex = null
						onPresentFullscreenViewer?.invoke(null)
					}

					is FullscreenImageViewerAction.PageChanged -> {
						val safePage = action.page.coerceIn(0, (images.size - 1).coerceAtLeast(0))
						hiddenPostImageIndex = safePage
						viewerState.reduce(action.copy(page = safePage), images.size)
					}

					else -> viewerState.reduce(action, images.size)
				}
			}
		)
	}

	val latestCommentCountDelta by rememberUpdatedState(onCommentCountDelta)
	DisposableEffect(component) {
		component.setOnCommentCountDelta { postId, delta -> latestCommentCountDelta(postId, delta) }
		onDispose {
			component.setOnCommentCountDelta(null)
			component.dispose()
		}
	}

	LaunchedEffect(component, isVisible) { component.setScreenVisible(isVisible) }

	DisposableEffect(onPresentFullscreenViewer) {
		onDispose { onPresentFullscreenViewer?.invoke(null) }
	}

	LaunchedEffect(
		component,
		initialData.postId,
		initialData.postAuthorId,
		initialData.initialTargetCommentId,
		initialData.fallbackTargetCommentId,
		commentsTitle
	) {
		component.setInitialData(
			postId = initialData.postId,
			postAuthorId = initialData.postAuthorId,
			postAuthorName = initialData.postAuthorName,
			postAuthorAvatarUrl = initialData.postAuthorAvatarUrl,
			postAuthorAvatarThumb = initialData.postAuthorAvatarThumb,
			postAuthorUsername = initialData.postAuthorUsername,
			postImageUrls = initialData.postImageUrls,
			postImageVariants = initialData.postImageVariants,
			postDescription = initialData.postDescription,
			postCreatedAt = initialData.postCreatedAt,
			postLikesCount = initialData.postLikesCount,
			defaultTitle = commentsTitle
		)
		component.startInitialLoad(
			primaryTargetCommentId = initialData.initialTargetCommentId,
			fallbackTargetCommentId = initialData.fallbackTargetCommentId
		)
	}

	LaunchedEffect(
		component,
		isVisible,
		isInitialTargetResolved,
		(state as? ChatScreenUiState.HasData)?.messages,
		(state as? ChatScreenUiState.HasData)?.canLoadNewer,
		(state as? ChatScreenUiState.HasData)?.isLoadingMore,
		state is ChatScreenUiState.Error
	) {
		if (isVisible) component.onInitialTargetSearchStateChanged()
	}

	val hasInitialTarget = remember(
		initialData.initialTargetCommentId,
		initialData.fallbackTargetCommentId
	) {
		initialData.initialTargetCommentId != null || initialData.fallbackTargetCommentId != null
	}

	ChatScreenBody(
		title = commentsTitle,
		showHeaderAvatar = false,
		subtitle = null,
		avatarUrl = null,
		isSavedMessages = false,
		onBackClick = onBackClick,
        isSelectionMode = selection.isSelectionMode,
        selectedCount = selection.selectedCount,
        canCopySelection = selection.canCopy,
        canDeleteSelection = selection.canDelete,
        onSelectionCloseClick = { selected = emptySet() },
        onCopySelectionClick = { onCopyText(selection.copyText)
            selected = emptySet() },
        onForwardSelectionClick = onForward?.let { forward ->
            { forward(selected.sorted()) }
        },
        onDeleteSelectionClick = { pendingDelete = selected.toList() },
        selectedCountLabel = "Выбрано ${selection.selectedCount}",
        closeContentDescription = "Закрыть выбор",
        copyContentDescription = "Скопировать",
        deleteContentDescription = "Удалить",
		showInputBar = true,
		inputController = inputController,
		actualImeHeightPx = actualImeHeightPx,
		onSendClick = {
			val messageToEditId = (state as? ChatScreenUiState.HasData)?.messageToEditId
			if (messageToEditId != null) {
				component.editComment(messageToEditId, state.messageFieldValue)
			} else {
				component.sendComment()
			}
		},
		sendButtonActive = sendButtonActive,
		isEditMode = hasDataState?.messageToEditId != null,
		showEmojiButton = false,
		composerReplyTitle = when {
			hasDataState?.messageToEditId != null -> editingTitle
			replyField != null -> "$inReplyTo ${replyField.replyAuthorName}"
			else -> null
		},
		composerReplySubtitle = when {
			hasDataState?.messageToEditId != null -> state.messageFieldValue
			else -> replyField?.replyMessageText
		},
		onComposerReplyClose = if (hasDataState?.messageToEditId != null) component::cancelEditing else component::closeCurrentReply,
		onComposerReplyClick = if (hasDataState?.messageToEditId != null) null else {
			{ replyField?.replyId?.let(component::jumpToComment) }
		},
		dividerColor = config.dividerColor,
		content = { contentModifier, _, _ ->
			when (state) {
				is ChatScreenUiState.Loading -> Box(
					modifier = contentModifier,
					contentAlignment = Alignment.Center
				) {
					FlowLoadingIndicator()
				}

				is ChatScreenUiState.Error -> Box(
					modifier = contentModifier,
					contentAlignment = Alignment.Center
				) {
						Column(horizontalAlignment = Alignment.CenterHorizontally) {
							Text("Failed to load comments", color = MaterialTheme.colorScheme.onSurfaceVariant)
							Spacer(Modifier.height(12.dp))
							Button(onClick = component::loadInitial) { Text("Retry") }
						}
				}

				is ChatScreenUiState.NoMessages -> Box(
					modifier = contentModifier,
					contentAlignment = Alignment.Center
				) {
					Text(
						text = "No comments yet",
						color = MaterialTheme.colorScheme.onSurfaceVariant
					)
				}

				is ChatScreenUiState.HasData -> {
					val currentHasDataState = hasDataState ?: return@ChatScreenBody
						Box {
						HasDataState(
						state = currentHasDataState.copy(selectionState = selection),
						onChatBubbleClick = { if (selection.isSelectionMode) toggle(it.id) },
						onChatBubbleLongClick = {},
						onToggleSelection = ::toggle,
						onMessageActionClick = null,
						onAvatarClick = { message ->
							when (message) {
								is PostPreviewMessage -> {
									if (!initialData.postIsSelf && initialData.postAuthorId.isNotBlank()) {
										onAuthorClick(initialData.postAuthorId)
									}
								}
								else -> {
									component.getForeignAuthorIdByMessageId(message.id)?.let(onAuthorClick)
								}
							}
						},
						onReply = component::addCurrentReply,
						onReplyClick = { component.jumpToComment(resolveReplyTargetId(it)) },
						onRetrySendClick = component::retrySend,
						onPostImageClick = { _, index, sourceBounds, sourcePainter ->
							if (images.isEmpty()) return@HasDataState
							if (viewerState.visible) return@HasDataState
							val safeIndex = index.coerceIn(0, images.lastIndex)
							val originBounds = sourceBounds ?: handoffSnapshot?.boundsByIndex?.get(safeIndex)
							sourceAspects[safeIndex] = resolveImageAspect(
								sourcePainter = sourcePainter,
								sourceAspect = sourceAspects[safeIndex],
								fallbackVariant = initialData.postImageVariants.getOrNull(safeIndex)
							)
							if (originBounds != null) {
								liveOrigins[safeIndex] = originBounds.toCommentsSharedOrigin(
									postId = initialData.postId,
									index = safeIndex,
									aspectRatio = sourceAspects[safeIndex] ?: 1f,
									cornerRadiusPx = postImageCornerRadiusPx,
								)
							}
							hiddenPostImageIndex = safeIndex
							openingPainter = sourcePainter ?: handoffSnapshot
								?.paintersByIndex
								?.get(safeIndex)
								?.painter
							onPresentFullscreenViewer?.invoke(hostedViewer)
							hostedViewer.onAction(
								FullscreenImageViewerAction.Open(
									page = safeIndex,
									origin = liveOrigins[safeIndex]
								)
							)
						},
						onPostImageBoundsChanged = { _, index, bounds, painter ->
							if (images.isEmpty()) return@HasDataState
							val safeIndex = index.coerceIn(0, images.lastIndex)
							if (painter != null) {
								sourceAspects[safeIndex] = resolveImageAspect(
									sourcePainter = painter,
									sourceAspect = sourceAspects[safeIndex],
									fallbackVariant = initialData.postImageVariants.getOrNull(safeIndex)
								)
							}
							liveOrigins[safeIndex] = bounds.toCommentsSharedOrigin(
								postId = initialData.postId,
								index = safeIndex,
								aspectRatio = sourceAspects[safeIndex] ?: resolveImageAspect(
									sourcePainter = painter,
									sourceAspect = null,
									fallbackVariant = initialData.postImageVariants.getOrNull(safeIndex)
								),
								cornerRadiusPx = postImageCornerRadiusPx,
							)
						},
						hiddenPostImageIndex = hiddenPostImageIndex,
						hiddenPostImageRevealProgress = viewerSourceRevealProgress(
							phase = viewerState.phase,
							transitionProgress = viewerState.transitionProgress,
						),
						onRequestScrollToBottom = component::requestScrollToBottom,
						onUserStartedScroll = {},
						onViewportSnapshotChanged = component::onViewportSnapshotChanged,
						onAnchorRestoreSettled = { _, _ -> },
						onAnchorRestoreTimedOut = {},
						suspendInitialPlacement = hasInitialTarget && !isInitialTargetResolved,
						resolveContextMenuActions = ::menuActions,
						onContextMenuOpenRequest = { message, anchorRect, highlightRect, _ ->
							contextMenuMessageId = message.id
							contextMenuAnchorRect = anchorRect
							contextMenuHighlightRect = highlightRect
						},
						onContextMenuDismissRequest = {
							contextMenuMessageId = null
							contextMenuAnchorRect = null
							contextMenuHighlightRect = null
						},
						rowBoundsByMessageKey = rowBoundsByMessageKey,
						bubbleBoundsByMessageKey = bubbleBoundsByMessageKey,
						onLoadMore = component::loadPrevious,
						onLoadNewer = component::loadMore,
						config = config,
						imageContent = { albumMessage, isSelectionMode, selectedImageIds, onToggleImageSelection, onClick, onLongClick, onRetry, onCancel ->
							ChatAlbumBubble(
								message = albumMessage,
								isSelectionMode = isSelectionMode,
								selectedImageIds = selectedImageIds,
								onToggleImageSelection = onToggleImageSelection,
								onClick = onClick,
								onLongClick = onLongClick,
								onImageClick = { _, _, _ -> },
								onCancelUpload = onCancel,
								onRetryUpload = onRetry,
							)
						},
							modifier = contentModifier.background(MaterialTheme.colorScheme.surfaceContainer)
						)
							currentHasDataState.mutationError?.let { error ->
								Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.align(Alignment.BottomCenter))
							}
							when {
								currentHasDataState.isLoadingInitialContent ->
									FlowLoadingIndicator(modifier = Modifier.align(Alignment.Center))
								currentHasDataState.initialContentLoadFailed ->
									TextButton(
										onClick = { component.loadInitial(initialData.initialTargetCommentId) },
										modifier = Modifier.align(Alignment.Center),
									) { Text("Повторить загрузку комментариев") }
							}
						}
				}
			}
		},
		contextMenuOverlay = { viewport ->
			val menuTargetMessage = contextMenuMessageId?.let(messagesById::get)
			if (menuTargetMessage != null) {
				MessageContextMenuOverlay(
					actions = menuActions(menuTargetMessage),
					anchorRect = contextMenuAnchorRect,
					highlightRect = contextMenuHighlightRect,
					messageViewport = viewport,
					onActionClick = { action ->
						when (action) {
							ChatContextMenuAction.Reply -> component.addCurrentReply(menuTargetMessage)
							ChatContextMenuAction.CopyText -> {
								if (menuTargetMessage.messageText.isNotBlank()) {
									onCopyText(menuTargetMessage.messageText)
								}
							}
							ChatContextMenuAction.Edit -> component.startEditingComment(menuTargetMessage.id, menuTargetMessage.messageText)
							ChatContextMenuAction.Delete -> pendingDelete = listOf(menuTargetMessage.id)
                            ChatContextMenuAction.Forward -> onForward?.invoke(listOf(menuTargetMessage.id))
							ChatContextMenuAction.Retry -> component.retrySend(menuTargetMessage)
							ChatContextMenuAction.Pin,
							ChatContextMenuAction.Unpin -> Unit
                            ChatContextMenuAction.Select -> toggle(menuTargetMessage.id)
						}
						contextMenuMessageId = null
						contextMenuAnchorRect = null
						contextMenuHighlightRect = null
					},
					onDismissRequest = {
						contextMenuMessageId = null
						contextMenuAnchorRect = null
						contextMenuHighlightRect = null
					},
					modifier = Modifier.fillMaxSize()
				)
			}
		},
		modifier = modifier.fillMaxSize()
	)

	if (pendingDelete.isNotEmpty()) {
		AlertDialog(
			onDismissRequest = { pendingDelete = emptyList() },
			title = { Text(if (pendingDelete.size == 1) "Удалить комментарий?" else "Удалить выбранные комментарии?") },
			confirmButton = {
				TextButton(onClick = {
					pendingDelete.forEach(component::deleteComment)
                    pendingDelete = emptyList()
                    selected = emptySet()
				}) { Text("Удалить") }
			},
			dismissButton = {
				TextButton(onClick = { pendingDelete = emptyList() }) { Text("Отмена") }
			},
		)
	}

	if (onPresentFullscreenViewer == null) {
		viewerModelProvider()?.let { viewerModel ->
			FullscreenImageViewer(
				model = viewerModel,
				state = viewerState,
				onAction = hostedViewer.onAction
			)
		}
	}
}

private fun Rect.toCommentsSharedOrigin(
	postId: String,
	index: Int,
	aspectRatio: Float,
	cornerRadiusPx: Float = 0f,
): SharedImageOrigin {
	return SharedImageOrigin(
		sourceKey = "comments:$postId:image:$index",
		rectInWindow = this,
		aspectRatio = aspectRatio.coerceAtLeast(0.01f),
		contentRectInWindow = this,
		cornerRadiusPx = cornerRadiusPx,
		sourceScaleMode = SourceImageScaleMode.Crop
	)
}

private fun resolveImageAspect(
	sourcePainter: Painter?,
	sourceAspect: Float? = null,
	fallbackVariant: PostImageVariant?
): Float {
	if (sourceAspect != null) return sourceAspect.coerceAtLeast(0.01f)
	val painterAspect = sourcePainter?.intrinsicSize?.let { size ->
		val width = size.width
		val height = size.height
		if (width.isFinite() && height.isFinite() && width > 0f && height > 0f) {
			(width / height).coerceAtLeast(0.01f)
		} else {
			null
		}
	}
	if (painterAspect != null) return painterAspect
	val variantAspect = fallbackVariant?.let { variant ->
		val width = variant.width?.toFloat() ?: return@let null
		val height = variant.height?.toFloat() ?: return@let null
		if (width > 0f && height > 0f) (width / height).coerceAtLeast(0.01f) else null
	}
	return variantAspect ?: 1f
}

@Composable
fun SharedCommentsContent(
	state: ChatScreenUiState,
	onBackClick: () -> Unit = {},
	onAuthorClick: (String) -> Unit = {},
	onSendClick: (String) -> Unit = {},
	onReply: (ChatMessage) -> Unit = {},
	onReplyClick: (Long) -> Unit = {},
	onRetry: () -> Unit = {},
	commentsTitle: String = "Комментарии",
	modifier: Modifier = Modifier,
) {
	val hasDataState = state as? ChatScreenUiState.HasData
	val replyField = state.messageFieldReply
	val config = remember {
		ChatScreenConfig(
			layoutMode = ChatLayoutMode.OldestAtTop,
			scrollToBottomOnInitialLoad = false,
			showTypingIndicator = false,
			showPinActions = false,
			showEmojiButton = false,
			showMessageStatusIndicators = false,
			scrollToBottomOnInputFocus = false,
			liftMessageListWithIme = true,
			showAuthorHeaderForInMessages = true,
			maxInputLength = DEFAULT_CHAT_MESSAGE_MAX_LENGTH,
			animateJumpToHighlightedMessage = false,
			topBarMode = ChatTopBarMode.TitleOnly,
			topBarTitle = commentsTitle,
			showTopBarDropdown = false
		)
	}
	val inputController = rememberChatInputController(
		text = state.messageFieldValue,
		maxLength = DEFAULT_CHAT_MESSAGE_MAX_LENGTH,
		fallbackPanelHeightPx = 0,
		onTextChanged = {},
	)
	val actualImeHeightPx = rememberChatInputLayoutState(controller = inputController)
	val sendButtonActive = remember(state.messageFieldValue) {
		state.messageFieldValue.isNotBlank()
	}
	val rowBoundsByMessageKey = remember { mutableStateMapOf<String, Rect>() }
	val bubbleBoundsByMessageKey = remember { mutableStateMapOf<String, Rect>() }

	ChatScreenBody(
		title = commentsTitle,
		showHeaderAvatar = false,
		subtitle = null,
		avatarUrl = null,
		isSavedMessages = false,
		onBackClick = onBackClick,
		isSelectionMode = false,
		selectedCount = 0,
		canCopySelection = false,
		canDeleteSelection = false,
		onSelectionCloseClick = {},
		onCopySelectionClick = {},
		onDeleteSelectionClick = {},
		selectedCountLabel = "",
		closeContentDescription = "",
		copyContentDescription = "",
		deleteContentDescription = "",
		showInputBar = true,
		inputController = inputController,
		actualImeHeightPx = actualImeHeightPx,
		onSendClick = { onSendClick(state.messageFieldValue) },
		sendButtonActive = sendButtonActive,
		isEditMode = hasDataState?.messageToEditId != null,
		showEmojiButton = false,
		composerReplyTitle = replyField?.let { "In reply to ${it.replyAuthorName}" },
		composerReplySubtitle = replyField?.replyMessageText,
		onComposerReplyClose = {},
		onComposerReplyClick = null,
		dividerColor = config.dividerColor,
		content = { contentModifier, _, _ ->
			when (state) {
				is ChatScreenUiState.Loading -> Box(
					modifier = contentModifier,
					contentAlignment = Alignment.Center
				) {
					FlowLoadingIndicator()
				}

				is ChatScreenUiState.Error -> Box(
					modifier = contentModifier,
					contentAlignment = Alignment.Center
				) {
					Column(horizontalAlignment = Alignment.CenterHorizontally) {
						Text("Failed to load comments", color = MaterialTheme.colorScheme.onSurfaceVariant)
						Spacer(Modifier.height(12.dp))
						Button(onClick = onRetry) { Text("Retry") }
					}
				}

				is ChatScreenUiState.NoMessages -> Box(
					modifier = contentModifier,
					contentAlignment = Alignment.Center
				) {
					Text(
						text = "No comments yet",
						color = MaterialTheme.colorScheme.onSurfaceVariant
					)
				}

				is ChatScreenUiState.HasData -> {
					Box {
						HasDataState(
							state = state,
							onChatBubbleClick = {},
							onChatBubbleLongClick = {},
							onToggleSelection = {},
							onMessageActionClick = null,
							onAvatarClick = { message ->
								message.authorName?.let(onAuthorClick)
							},
							onReply = onReply,
							onReplyClick = { onReplyClick(resolveReplyTargetId(it)) },
							onRetrySendClick = null,
							onPostImageClick = { _, _, _, _ -> },
							onPostImageBoundsChanged = null,
							hiddenPostImageIndex = null,
							hiddenPostImageRevealProgress = 1f,
							onRequestScrollToBottom = {},
							onUserStartedScroll = {},
							onViewportSnapshotChanged = {},
							onAnchorRestoreSettled = { _, _ -> },
							onAnchorRestoreTimedOut = {},
							suspendInitialPlacement = false,
							resolveContextMenuActions = { emptyList() },
							onContextMenuOpenRequest = { _, _, _, _ -> },
							onContextMenuDismissRequest = {},
							rowBoundsByMessageKey = rowBoundsByMessageKey,
							bubbleBoundsByMessageKey = bubbleBoundsByMessageKey,
							onLoadMore = {},
							config = config,
							imageContent = { albumMessage, isSelectionMode, selectedImageIds, onToggleImageSelection, onClick, onLongClick, onRetry, onCancel ->
								ChatAlbumBubble(
									message = albumMessage,
									isSelectionMode = isSelectionMode,
									selectedImageIds = selectedImageIds,
									onToggleImageSelection = onToggleImageSelection,
									onClick = onClick,
									onLongClick = onLongClick,
									onImageClick = { _, _, _ -> },
									onCancelUpload = onCancel,
									onRetryUpload = onRetry,
								)
							},
							modifier = contentModifier.background(MaterialTheme.colorScheme.surfaceContainer)
						)
					}
				}
			}
		},
		modifier = modifier.fillMaxSize()
	)
}

@Preview
@Composable
private fun SharedCommentsContentPreview() {
	FlowPreview(darkTheme = false) {
		SharedCommentsContent(
			state = CommentsPreviewFixtures.mockCommentsStateHasData,
		)
	}
}

@Preview
@Composable
private fun SharedCommentsContentDarkPreview() {
	FlowPreview(darkTheme = true) {
		SharedCommentsContent(
			state = CommentsPreviewFixtures.mockCommentsStateHasData,
		)
	}
}

@Preview
@Composable
private fun SharedCommentsContentEmptyPreview() {
	FlowPreview(darkTheme = false) {
		SharedCommentsContent(
			state = CommentsPreviewFixtures.mockCommentsStateNoMessages,
		)
	}
}

@Preview
@Composable
private fun SharedCommentsContentLoadingPreview() {
	FlowPreview(darkTheme = false) {
		SharedCommentsContent(
			state = CommentsPreviewFixtures.mockCommentsStateLoading,
		)
	}
}

@Preview
@Composable
private fun SharedCommentsContentErrorDarkPreview() {
	FlowPreview(darkTheme = true) {
		SharedCommentsContent(
			state = CommentsPreviewFixtures.mockCommentsStateError,
		)
	}
}
