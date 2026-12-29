package me.floow.shared.chats.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.painter.Painter
import me.floow.shared.chats.media.attachment.ChatAttachmentPickerModal
import me.floow.shared.chats.model.ChatMessageContent
import me.floow.shared.chats.model.ChatMessageItemModel
import me.floow.shared.chats.uilogic.direct.DirectChatStateHolder
import me.floow.uikit.chat.model.ChatImageItem
import me.floow.uikit.components.media.viewer2.FullscreenImageViewer
import me.floow.uikit.components.media.viewer2.FullscreenImageViewerAction
import me.floow.uikit.components.media.viewer2.FullscreenImageViewerModel
import me.floow.uikit.components.media.viewer2.FullscreenImageViewerState
import me.floow.uikit.components.media.viewer2.HostedFullscreenImageViewer
import me.floow.uikit.components.media.viewer2.SharedImageOrigin
import me.floow.uikit.components.media.viewer2.SourceImageScaleMode
import me.floow.uikit.components.media.viewer2.ViewerPhase
import me.floow.uikit.components.media.viewer2.reduce
import me.floow.uikit.components.media.viewer2.rememberFullscreenImageViewerState
import me.floow.uikit.components.media.viewer2.viewerSourceRevealProgress

@Stable
internal class DirectChatImageViewerHost(
	val viewerState: FullscreenImageViewerState,
	private val title: String,
	private val bubbleCornerRadiusPx: Float,
) {
	var viewerImages by mutableStateOf<List<String>>(emptyList())
	var viewerOriginKeys by mutableStateOf<List<String>>(emptyList())
	val liveOrigins: SnapshotStateMap<String, SharedImageOrigin> = mutableStateMapOf()
	var imageIds: List<Long> = emptyList()
	var activeViewerMessageKey by mutableStateOf<String?>(null)
	var hiddenImageIndex by mutableStateOf<Int?>(null)
	var activeOpeningPainter by mutableStateOf<Painter?>(null)

	val isOpen: Boolean
		get() = viewerState.phase != ViewerPhase.Closed

	fun modelOrNull(): FullscreenImageViewerModel? {
		val images = viewerImages
		if (images.isEmpty()) return null
		return FullscreenImageViewerModel(
			images = images,
			title = title,
			subtitleProvider = { page -> "${page + 1} из ${images.size}" },
			openingPainter = activeOpeningPainter,
			originForPage = { page -> viewerOriginKeys.getOrNull(page)?.let(liveOrigins::get) },
			aspectRatioForPage = { page -> viewerOriginKeys.getOrNull(page)?.let(liveOrigins::get)?.aspectRatio },
		)
	}

	val hostedViewer: HostedFullscreenImageViewer = HostedFullscreenImageViewer(
		modelProvider = ::modelOrNull,
		state = viewerState,
		onAction = { action ->
			when (action) {
				is FullscreenImageViewerAction.RequestClose -> {
					val images = viewerImages
					val safePage = action.page?.coerceIn(0, (images.size - 1).coerceAtLeast(0))
					val origin = action.origin ?: safePage?.let { viewerOriginKeys.getOrNull(it)?.let(liveOrigins::get) }
					hiddenImageIndex = safePage ?: hiddenImageIndex
					viewerState.reduce(
						if (safePage != null) action.copy(page = safePage, origin = origin) else action,
						images.size,
					)
				}
				FullscreenImageViewerAction.CloseAnimationFinished -> {
					viewerState.reduce(action, viewerImages.size)
					hiddenImageIndex = null
					viewerImages = emptyList()
					imageIds = emptyList()
					viewerOriginKeys = emptyList()
					activeViewerMessageKey = null
					activeOpeningPainter = null
					liveOrigins.clear()
				}
				is FullscreenImageViewerAction.PageChanged -> {
					val safePage = action.page.coerceIn(0, (viewerImages.size - 1).coerceAtLeast(0))
					hiddenImageIndex = safePage
					viewerState.reduce(action.copy(page = safePage), viewerImages.size)
				}
				else -> viewerState.reduce(action, viewerImages.size)
			}
		},
	)

	fun hiddenIndexFor(messageUiKey: String): Int? =
		if (activeViewerMessageKey == messageUiKey) hiddenImageIndex else null

	fun revealProgressFor(messageUiKey: String): Float {
		return if (activeViewerMessageKey == messageUiKey && hiddenImageIndex != null) {
			viewerSourceRevealProgress(viewerState.phase, viewerState.transitionProgress)
		} else {
			1f
		}
	}

	fun open(
		messageUiKey: String,
		urls: List<String>,
		imageIds: List<Long>,
		originKeys: List<String>,
		page: Int,
		item: ChatImageItem?,
		bounds: Rect?,
		painter: Painter?,
	) {
		activeViewerMessageKey = messageUiKey
		viewerImages = urls
		this.imageIds = imageIds
		viewerOriginKeys = originKeys
		activeOpeningPainter = painter
		val imageAspect = resolveChatImageAspect(item, painter, bounds)
		bounds?.let { rect ->
			liveOrigins[originKeys[page]] = SharedImageOrigin(
				sourceKey = originKeys[page],
				rectInWindow = rect,
				aspectRatio = imageAspect,
				cornerRadiusPx = bubbleCornerRadiusPx,
				sourceScaleMode = SourceImageScaleMode.Crop,
			)
		}
		hiddenImageIndex = page
		viewerState.reduce(
			FullscreenImageViewerAction.Open(
				page = page,
				origin = liveOrigins[originKeys[page]],
			),
			urls.size,
		)
	}

	fun updateBounds(
		originKey: String,
		item: ChatImageItem?,
		bounds: Rect,
		painter: Painter?,
	) {
		val imageAspect = resolveChatImageAspect(item, painter, bounds)
		liveOrigins[originKey] = SharedImageOrigin(
			sourceKey = originKey,
			rectInWindow = bounds,
			aspectRatio = imageAspect,
			cornerRadiusPx = bubbleCornerRadiusPx,
			sourceScaleMode = SourceImageScaleMode.Crop,
		)
	}

	fun requestClose() {
		hostedViewer.onAction(FullscreenImageViewerAction.RequestClose())
	}
}

@Composable
internal fun rememberDirectChatImageViewerHost(
	title: String,
	bubbleCornerRadiusPx: Float,
): DirectChatImageViewerHost {
	val viewerState = rememberFullscreenImageViewerState()
	return remember(viewerState, title, bubbleCornerRadiusPx) {
		DirectChatImageViewerHost(
			viewerState = viewerState,
			title = title,
			bubbleCornerRadiusPx = bubbleCornerRadiusPx,
		)
	}
}

@Composable
internal fun DirectChatOverlays(
	stateHolder: DirectChatStateHolder,
	strings: SharedChatStrings,
	isAttachmentPickerVisible: Boolean,
	initialSelectedImageUris: List<String>,
	onDismissAttachmentPicker: () -> Unit,
	onImagesSelected: (uris: List<String>, caption: String?) -> Unit,
	pendingDeleteMessageId: Long?,
	messagesById: Map<Long, ChatMessageItemModel>,
	onDismissPendingDelete: () -> Unit,
	isDeleteSelectionConfirmationVisible: Boolean,
	selectedMessageIds: Set<Long>,
	onDismissDeleteSelection: () -> Unit,
	onClearSelectionUi: () -> Unit,
	imageViewerHost: DirectChatImageViewerHost,
    onForwardImage: (Long) -> Unit,
    onDeleteImage: (Long) -> Unit,
) {
	if (isAttachmentPickerVisible) {
		ChatAttachmentPickerModal(
			onDismissRequest = onDismissAttachmentPicker,
			initialSelectedUris = initialSelectedImageUris,
			onImagesSelected = onImagesSelected,
		)
	}

	val pendingMsg = pendingDeleteMessageId?.let(messagesById::get)
	val pendingGroupId = (pendingMsg?.content as? ChatMessageContent.Image)?.groupId?.takeIf(String::isNotBlank)

	if (pendingDeleteMessageId != null) {
		if (pendingGroupId != null) {
			AlertDialog(
				onDismissRequest = onDismissPendingDelete,
				title = { Text("Удалить медиа") },
				text = { Text("Удалить только эту фотографию или весь альбом?") },
				confirmButton = {
					Button(
						onClick = {
							onDismissPendingDelete()
							stateHolder.deleteAlbum(pendingGroupId)
						}
					) {
						Text("Весь альбом")
					}
				},
				dismissButton = {
					Row {
						TextButton(
							onClick = {
								val id = pendingDeleteMessageId
								onDismissPendingDelete()
								stateHolder.deleteMessages(listOf(id))
							}
						) {
							Text("Только эту")
						}
						TextButton(onClick = onDismissPendingDelete) {
							Text(strings.deleteMessageCancel)
						}
					}
				}
			)
		} else {
			AlertDialog(
				onDismissRequest = onDismissPendingDelete,
				title = { Text(strings.deleteMessageTitle) },
				text = { Text(strings.deleteMessageText) },
				confirmButton = {
					Button(
						onClick = {
							val id = pendingDeleteMessageId
							onDismissPendingDelete()
							stateHolder.deleteMessages(listOf(id))
						}
					) {
						Text(strings.deleteMessageConfirm)
					}
				},
				dismissButton = {
					TextButton(onClick = onDismissPendingDelete) {
						Text(strings.deleteMessageCancel)
					}
				}
			)
		}
	}

	if (isDeleteSelectionConfirmationVisible) {
		AlertDialog(
			onDismissRequest = onDismissDeleteSelection,
			title = { Text(strings.deleteSelectedMessagesTitle) },
			text = { Text(strings.deleteSelectedMessagesText) },
			confirmButton = {
				Button(
					onClick = {
						val idsToDelete = selectedMessageIds
						onClearSelectionUi()
						stateHolder.deleteMessages(idsToDelete)
					}
				) {
					Text(strings.deleteMessageConfirm)
				}
			},
			dismissButton = {
				TextButton(onClick = onDismissDeleteSelection) {
					Text(strings.deleteMessageCancel)
				}
			}
		)
	}

	val currentViewerModel = imageViewerHost.modelOrNull()
	if (currentViewerModel != null && imageViewerHost.isOpen) {
        var menuId by remember { mutableStateOf<Long?>(null) }
        val save = rememberSaveChatPhoto()
		FullscreenImageViewer(
			model = currentViewerModel,
			state = imageViewerHost.viewerState,
			onAction = { action ->
                if (action == FullscreenImageViewerAction.MenuClick) {
                    menuId = imageViewerHost.imageIds.getOrNull(imageViewerHost.viewerState.page)
                } else imageViewerHost.hostedViewer.onAction(action)
            },
            modifier = Modifier.fillMaxSize(),
        )
        menuId?.let { id ->
            val message = messagesById[id]
            val image = message?.content as? ChatMessageContent.Image
            val url = image?.remoteUrl?.takeIf { it.isNotBlank() } ?: image?.localPath
            ChatActionMenu(id, "Фотография", { menuId = null },
                download = url?.let { source -> { menuId = null
                    save(source) } },
                forward = if (message != null && !message.isDeleted && id > 0) ({
                    menuId = null
                    imageViewerHost.requestClose()
                    onForwardImage(id)
                }) else null,
                delete = if (message?.isOutgoing == true && !message.isDeleted) ({
                    menuId = null
                    imageViewerHost.requestClose()
                    onDeleteImage(id)
                }) else null,
            )
        }
    }
}
