package me.floow.shared.chats.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.floow.domain.media.MediaDownloadState
import me.floow.shared.chats.uilogic.direct.DirectChatStateHolder
import me.floow.shared.media.voice.VoicePlaybackState
import me.floow.shared.media.voice.VoicePlayer
import me.floow.shared.media.ui.NativeVideoCirclePlayer
import me.floow.uikit.chat.components.ChatAlbumBubble
import me.floow.uikit.chat.components.VoiceMessageBubble
import me.floow.uikit.chat.components.resolveViewerImageSource
import me.floow.uikit.chat.components.videocircle.VideoCircleFlight
import me.floow.uikit.chat.model.ChatImageItem
import me.floow.uikit.chat.model.ImageMessage
import me.floow.uikit.chat.model.MediaTransferActionIcon
import me.floow.uikit.chat.model.MediaTransferPhase
import me.floow.uikit.chat.model.MediaTransferUiState
import me.floow.uikit.chat.model.VideoCircleOutMessage
import me.floow.uikit.chat.model.VideoCirclePlaybackUiState
import me.floow.uikit.chat.model.VideoCircleUploadStatus
import me.floow.uikit.chat.model.VoiceMessage
import me.floow.uikit.chat.components.media.MediaTransferOverlay

@Composable
internal fun DirectChatVoiceBubble(
	message: VoiceMessage,
	voicePlayback: State<VoicePlaybackState>,
	playbackSession: ChatPlaybackSession,
	draftPlayer: VoicePlayer,
	voicePlayer: VoicePlayer,
	playbackConversationId: Long?,
	peerUserId: String,
	playbackTarget: (Long, String) -> ChatPlaybackTarget?,
	stateHolder: DirectChatStateHolder,
) {
	val playback by remember(voicePlayback, message.id, message.uiKey, playbackConversationId, peerUserId) {
		derivedStateOf(structuralEqualityPolicy()) {
			val active = voicePlayback.value
			if (playbackSession.target?.belongsTo(playbackConversationId, peerUserId) == true &&
				(active.activeMessageId == message.id || active.activeUiKey == message.uiKey)
			) active
			else VoicePlaybackState(speed = active.speed)
		}
	}
	val clientMessageId = message.clientMessageId
	val uploadProgress by stateHolder.mediaOutboxTasks.collectEntry(clientMessageId) { it.progress }
	VoiceMessageBubble(
		message = message,
		isPlaying = playback.isPlaying,
		currentPositionMs = playback.currentPositionMs,
		speed = playback.speed,
		onPlayPauseClick = {
			val src = message.playableSource.orEmpty()
			if (src.isBlank()) return@VoiceMessageBubble
			val target = playbackTarget(message.id, message.uiKey) ?: return@VoiceMessageBubble
			draftPlayer.stop()
			playbackSession.playVoice(target, src, message.durationMs)
		},
		onSeek = { fraction ->
			val pos = (fraction * message.durationMs).toLong()
			if (playback.activeUiKey == message.uiKey) voicePlayer.seekTo(pos)
		},
		onToggleSpeed = { voicePlayer.toggleSpeed() },
		isBuffering = playback.isBuffering,
		uploadProgress = uploadProgress,
		onCancelUpload = clientMessageId?.let { id -> { stateHolder.cancelLocalMedia(id) } },
		onRetryClick = { clientMessageId?.let { stateHolder.retryMediaMessage(it) } },
	)
}

@Composable
internal fun DirectChatVideoCircleBubble(
	message: VideoCircleOutMessage,
	isSelectionMode: Boolean,
	maxWidth: Dp,
	playbackSession: ChatPlaybackSession,
	draftPlayer: VoicePlayer,
	playbackConversationId: Long?,
	peerUserId: String,
	activeVideoFlight: VideoCircleFlight?,
	activeContextMenuMessageId: Long?,
	showVideoSurface: Boolean,
	playbackTarget: (Long, String) -> ChatPlaybackTarget?,
	onToggleMessageSelection: (Long) -> Unit,
	stateHolder: DirectChatStateHolder,
) {
	val clientMessageId = message.clientMessageId
	val circleTask by stateHolder.mediaOutboxTasks.collectEntry(clientMessageId) { it }
	val isUploading = message.uploadStatus == VideoCircleUploadStatus.Uploading || message.uploadStatus == VideoCircleUploadStatus.Pending
	val isFailed = message.uploadStatus == VideoCircleUploadStatus.Failed
	val playbackUiState by remember(message.uiKey, isUploading, isFailed, playbackConversationId, peerUserId) {
		derivedStateOf(structuralEqualityPolicy()) {
			val target = playbackSession.target
			when {
				isUploading || isFailed -> VideoCirclePlaybackUiState.Uploading
				!playbackSession.isVideo || target?.uiKey != message.uiKey ||
					!target.belongsTo(playbackConversationId, peerUserId) -> VideoCirclePlaybackUiState.IdlePreview
				playbackSession.videoPaused -> VideoCirclePlaybackUiState.ActivePaused
				else -> VideoCirclePlaybackUiState.ActivePlaying
			}
		}
	}
	val bubbleSize by animateDpAsState(
		targetValue = if (playbackUiState.isExpanded) maxWidth else minOf(228.dp, maxWidth),
		animationSpec = tween(durationMillis = 180),
		label = "video_circle_bubble_size",
	)
	Box(
		modifier = Modifier
			.size(bubbleSize)
			.graphicsLayer {
				val flight = activeVideoFlight
				val matchesFlight = flight != null &&
					(flight.messageUiKey == message.uiKey || (clientMessageId != null && flight.messageUiKey == "cmid_$clientMessageId"))
				alpha = if (matchesFlight && flight?.landed == false) 0f else 1f
			}
			.clip(CircleShape),
		contentAlignment = Alignment.Center,
	) {
		NativeVideoCirclePlayer(
			playback = playbackSession.video,
			messageKey = message.uiKey,
			videoUrl = message.playableSource.orEmpty(),
			thumbnailUrl = message.thumbnailPath ?: message.remoteThumbnailUrl,
			playbackUiState = playbackUiState,
			showMenuPreview = activeContextMenuMessageId == message.id,
			showVideoSurface = showVideoSurface && playbackSession.foreground,
			onClick = {
				if (isSelectionMode) {
					onToggleMessageSelection(message.id)
				} else if (!isUploading && !isFailed && !message.playableSource.isNullOrBlank()) {
					val target = playbackTarget(message.id, message.uiKey)
					if (target != null) {
						draftPlayer.stop()
						playbackSession.playVideo(target, message.playableSource.orEmpty())
					}
				}
			},
			progress = { playbackSession.videoProgress },
			onSeek = playbackSession::seekVideo,
			modifier = Modifier.fillMaxSize(),
		)
		if (isUploading) {
			MediaTransferOverlay(
				state = MediaTransferUiState(
					phase = MediaTransferPhase.Uploading,
					progress = circleTask?.progress,
					actionIcon = MediaTransferActionIcon.Cancel,
					canCancel = true,
					showDim = true,
				),
				shape = CircleShape,
				controlSize = 64.dp,
				onCancel = { clientMessageId?.let { stateHolder.cancelLocalMedia(it) } },
			)
		} else if (isFailed) {
			MediaTransferOverlay(
				state = MediaTransferUiState(
					phase = MediaTransferPhase.Failed,
					actionIcon = MediaTransferActionIcon.Retry,
					canRetry = true,
					showDim = true,
				),
				shape = CircleShape,
				controlSize = 64.dp,
				onRetry = { clientMessageId?.let { stateHolder.retryMediaMessage(it) } },
			)
		}
	}
}

@Composable
internal fun DirectChatImageAlbumBubble(
	albumMessage: ImageMessage,
	isSelectionMode: Boolean,
	selectedImageIds: Set<Long>,
	onToggleImageSelection: (Long) -> Unit,
	onClick: () -> Unit,
	onLongClick: () -> Unit,
	onRetry: (String) -> Unit,
	onCancel: (String) -> Unit,
	imageViewerHost: DirectChatImageViewerHost,
	stateHolder: DirectChatStateHolder,
) {
	val clientIds = remember(albumMessage.images) { albumMessage.images.mapNotNull { it.clientMessageId }.toSet() }
	val remoteUrls = remember(albumMessage.images) { albumMessage.images.mapNotNull { it.remoteUrl }.toSet() }
	val outboxTasks by stateHolder.mediaOutboxTasks.collectEntries(clientIds) { it.progress }
	val mediaDownloadStates by stateHolder.mediaDownloadStates.collectEntries(remoteUrls) { it }
	val allUrls = remember(albumMessage.images, mediaDownloadStates) {
		albumMessage.images.map { img ->
			val downloadedPath = (img.remoteUrl?.let { mediaDownloadStates[it] } as? MediaDownloadState.Completed)?.localPath
			resolveViewerImageSource(
				localPath = img.localPath,
				downloadedPath = downloadedPath,
				remoteUrl = img.remoteUrl,
			)
		}
	}
	val originKeys = remember(albumMessage.uiKey, albumMessage.images.size) {
		albumMessage.images.indices.map { index -> "${albumMessage.uiKey}_img_$index" }
	}

	ChatAlbumBubble(
		message = albumMessage,
		isSelectionMode = isSelectionMode,
		selectedImageIds = selectedImageIds,
		onClick = onClick,
		onLongClick = onLongClick,
		onToggleImageSelection = onToggleImageSelection,
		onCancelUpload = onCancel,
		onRetryUpload = onRetry,
		hiddenImageIndex = imageViewerHost.hiddenIndexFor(albumMessage.uiKey),
		hiddenImageRevealProgress = imageViewerHost.revealProgressFor(albumMessage.uiKey),
		uploadProgressByClientMessageId = outboxTasks,
		downloadStatesByUrl = mediaDownloadStates,
		onDownloadImageClick = { url -> stateHolder.downloadImage(url) },
		onCancelDownloadImage = { url -> stateHolder.cancelImageDownload(url) },
		onImageClick = { index, bounds, painter ->
			val item = albumMessage.images.getOrNull(index)
			when (item?.uploadStatus) {
				VideoCircleUploadStatus.Failed -> item.clientMessageId?.let(onRetry)
				VideoCircleUploadStatus.Uploading -> item.clientMessageId?.let(onCancel)
				else -> Unit
			}
			val isUploadedOrLocal = item?.uploadStatus == VideoCircleUploadStatus.Uploaded ||
				!item?.localPath.isNullOrBlank() ||
				!item?.remoteUrl.isNullOrBlank()
			if (isUploadedOrLocal && allUrls.isNotEmpty() && index in allUrls.indices) {
				imageViewerHost.open(
					messageUiKey = albumMessage.uiKey,
					urls = allUrls,
					imageIds = albumMessage.images.map { it.id },
					originKeys = originKeys,
					page = index,
					item = item,
					bounds = bounds,
					painter = painter,
				)
			}
		},
		onImageBoundsChanged = { index, bounds, painter ->
			if (index in originKeys.indices) {
				imageViewerHost.updateBounds(
					originKey = originKeys[index],
					item = albumMessage.images.getOrNull(index),
					bounds = bounds,
					painter = painter,
				)
			}
		},
	)
}

internal fun resolveChatImageAspect(
	item: ChatImageItem?,
	painter: Painter?,
	bounds: Rect?,
): Float {
	if (item != null && item.width > 0 && item.height > 0) {
		return (item.width.toFloat() / item.height.toFloat()).coerceIn(0.1f, 10f)
	}
	val intrinsic = painter?.intrinsicSize
	if (intrinsic != null && intrinsic.width.isFinite() && intrinsic.height.isFinite() && intrinsic.width > 0f && intrinsic.height > 0f) {
		return (intrinsic.width / intrinsic.height).coerceIn(0.1f, 10f)
	}
	if (bounds != null && bounds.height > 0f && bounds.width > 0f) {
		return (bounds.width / bounds.height).coerceIn(0.1f, 10f)
	}
	return 1.0f
}


@Composable
private fun <T, R> StateFlow<Map<String,T>>.collectEntry(key: String?, transform: (T) -> R): State<R?> {
    val upstream = this
    val slice = remember(upstream, key) { upstream.map { key?.let(it::get)?.let(transform) }.distinctUntilChanged() }
    return slice.collectAsState(key?.let(value::get)?.let(transform))
}

@Composable
private fun <T, R> StateFlow<Map<String,T>>.collectEntries(keys: Set<String>, transform: (T) -> R): State<Map<String,R>> {
    val upstream = this
    val slice = remember(upstream, keys) {
        upstream.map { state -> keys.mapNotNull { key -> state[key]?.let { key to transform(it) } }.toMap() }.distinctUntilChanged()
    }
    return slice.collectAsState(keys.mapNotNull { key -> value[key]?.let { key to transform(it) } }.toMap())
}
