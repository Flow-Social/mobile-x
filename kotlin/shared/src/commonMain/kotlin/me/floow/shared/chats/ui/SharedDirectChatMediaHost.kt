package me.floow.shared.chats.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.floow.shared.chats.media.ChatMediaDraftStore
import me.floow.shared.chats.media.ChatMediaPermissionType
import me.floow.shared.chats.media.PlatformCameraPreview
import me.floow.shared.chats.media.PlatformVoiceRecorderBridge
import me.floow.shared.chats.media.rememberChatMediaPermissionRequester
import me.floow.shared.chats.media.rememberPlatformVideoRecorder
import me.floow.shared.chats.media.rememberPlatformVoiceRecorder
import me.floow.shared.chats.uilogic.direct.DirectChatScreenState
import me.floow.shared.chats.uilogic.direct.DirectChatStateHolder
import me.floow.shared.chats.uilogic.direct.RecordedClip
import me.floow.shared.chats.uilogic.direct.RecordedVoiceClip
import me.floow.shared.chats.uilogic.direct.VideoRecorderBridge
import me.floow.shared.chats.uilogic.direct.VideoRecordingStateHolder
import me.floow.shared.media.pipeline.MediaPreparationResult
import me.floow.shared.media.pipeline.MediaUploadPolicy
import me.floow.shared.media.pipeline.createLocalMediaPreparer
import me.floow.shared.media.voice.VoicePlayer
import me.floow.uikit.chat.components.ChatMediaSendAnchor
import me.floow.uikit.chat.components.ChatMediaSendSource
import me.floow.uikit.chat.components.ChatSendTransitions
import me.floow.uikit.chat.components.ChatVideoSendSource
import me.floow.uikit.chat.components.VideoRecordingOverlay
import me.floow.uikit.chat.components.videocircle.VideoCircleFlight
import me.floow.uikit.chat.components.videocircle.storeCachedThumbnail
import me.floow.uikit.chat.model.ChatDraftImage
import me.floow.uikit.chat.model.ChatRecordButtonMode
import me.floow.uikit.chat.model.VideoRecordingMode
import me.floow.uikit.chat.model.VideoRecordingState
import me.floow.uikit.chat.model.VoiceDraftUiState
import me.floow.uikit.chat.model.VoiceRecordingInputState

@Stable
internal class DirectChatMediaHost(
	val chatDraftKey: String,
	private val stateHolder: DirectChatStateHolder,
	private val scope: CoroutineScope,
	private val playbackSession: ChatPlaybackSession,
	val draftPlayer: VoicePlayer,
	private val haptics: HapticFeedback,
	val sendTransitions: ChatSendTransitions,
	val mediaSendAnchors: MutableMap<ChatMediaSendAnchor, Rect>,
	val platformVideoRecorder: VideoRecorderBridge?,
	val platformVoiceRecorder: PlatformVoiceRecorderBridge?,
	val internalRecordingStateHolder: VideoRecordingStateHolder,
	initialDraftImages: List<ChatDraftImage>,
	initialVoiceDraft: VoiceDraftUiState?,
	initialDraftClip: RecordedVoiceClip?,
) {
	var localImageDrafts by mutableStateOf(initialDraftImages)
	var internalVoiceDraft by mutableStateOf(initialVoiceDraft)
	var currentDraftClip by mutableStateOf(initialDraftClip)
	var activeVideoFlight by mutableStateOf<VideoCircleFlight?>(null)
	var internalRecordButtonMode by mutableStateOf(ChatRecordButtonMode.Voice)
	var internalVoiceRecordingState by mutableStateOf(VoiceRecordingInputState())

	fun startMediaFlight(key: String, preferredAnchor: ChatMediaSendAnchor) {
		if (key.isBlank()) return
		val bounds = mediaSendAnchors[preferredAnchor] ?: mediaSendAnchors[ChatMediaSendAnchor.SendControl] ?: return
		sendTransitions.start(key, ChatMediaSendSource(bounds))
	}

	fun sendLocalVoice(clip: RecordedVoiceClip, fromDraft: Boolean = false) {
		val key = stateHolder.addLocalVoice(clip)
		startMediaFlight(key, if (fromDraft) ChatMediaSendAnchor.VoiceDraft else ChatMediaSendAnchor.SendControl)
	}

	fun sendLocalImageDrafts() {
		val currentDrafts = localImageDrafts
		if (currentDrafts.isEmpty()) return

		localImageDrafts = emptyList()
		ChatMediaDraftStore.clear(chatDraftKey)
		val caption = stateHolder.state.value.inputValue().trim().takeIf(String::isNotEmpty)
		if (caption != null) {
			stateHolder.updateInput("")
		}

		// 1. Immediately create optimistic messages with local draft URIs -> 0ms delay!
		val initialDrafts = currentDrafts.mapIndexed { index, draft ->
			DirectChatStateHolder.LocalImageDraft(
				localPath = draft.uri,
				caption = if (index == 0) caption else null,
				width = 0,
				height = 0,
			)
		}
		val groupId = if (initialDrafts.size > 1) {
			"album_${currentChatEpochMillis()}_${(1000..9999).random()}_n${initialDrafts.size}"
		} else null
		val replyId = (stateHolder.state.value as? DirectChatScreenState.HasData)?.replyDraft?.messageId
		val clientMessageIds = stateHolder.addLocalImages(
			items = initialDrafts,
			groupId = groupId,
			replyToMessageId = replyId,
			enqueueOutbox = false,
		)
		clientMessageIds.firstOrNull()?.let { firstId ->
			val key = if (groupId != null && clientMessageIds.size > 1) "album_${groupId}_0" else "cmid_$firstId"
			startMediaFlight(key, ChatMediaSendAnchor.ImageDraft)
		}

		// 2. Prepare media in parallel in background and enqueue to outbox as each finishes
		scope.launch(Dispatchers.Default) {
			val preparer = createLocalMediaPreparer()
			currentDrafts.mapIndexed { index, draft ->
				val clientMessageId = clientMessageIds.getOrNull(index) ?: return@mapIndexed null
				async {
					val prepared = runCatching {
						preparer.prepareMedia(draft.uri, MediaUploadPolicy.CHAT_IMAGE)
					}.getOrNull()
					val preparedFile = (prepared as? MediaPreparationResult.Success)?.media
					if (preparedFile == null) {
						withContext(Dispatchers.Main) { stateHolder.markLocalImageFailed(clientMessageId) }
						return@async
					}
					val finalPath = preparedFile.filePath.removePrefix("file://")
					val finalWidth = preparedFile.width
					val finalHeight = preparedFile.height
					val microThumb = preparedFile.microThumbnail
					withContext(Dispatchers.Main) {
						stateHolder.updateLocalImageSource(
							clientMessageId = clientMessageId,
							localPath = finalPath,
							width = finalWidth,
							height = finalHeight,
							thumbnailUrl = microThumb,
						)
					}

					stateHolder.enqueuePreparedImageOutbox(
						clientMessageId = clientMessageId,
						filePath = finalPath,
						width = finalWidth,
						height = finalHeight,
						caption = if (index == 0) caption else null,
						groupId = groupId,
						position = index,
						replyToMessageId = replyId,
						thumbnailUrl = microThumb,
					)
				}
			}.filterNotNull().awaitAll()
		}
	}

	fun toggleRecordButtonMode() {
		val nextMode = if (internalRecordButtonMode == ChatRecordButtonMode.Video) {
			platformVideoRecorder?.stopCamera()
			ChatRecordButtonMode.Voice
		} else {
			ChatRecordButtonMode.Video
		}
		internalRecordButtonMode = nextMode
		if (nextMode == ChatRecordButtonMode.Video) {
			platformVideoRecorder?.prepareCamera()
		}
	}

	fun onRecordPress(
		effectiveMode: ChatRecordButtonMode,
		checkMediaPermission: (ChatMediaPermissionType) -> Boolean,
	) {
		if (effectiveMode == ChatRecordButtonMode.Voice) {
			if (checkMediaPermission(ChatMediaPermissionType.VOICE)) {
				playbackSession.stop()
				draftPlayer.stop()
				val started = platformVoiceRecorder?.startRecording(
					onAudioLevel = { level ->
						internalVoiceRecordingState = internalVoiceRecordingState.copy(audioLevel = level)
					},
					onMaxDuration = {
						val wasLocked = internalVoiceRecordingState.isLocked
						val clip = platformVoiceRecorder?.stopRecording()
						internalVoiceRecordingState = VoiceRecordingInputState()
						if (clip != null) {
							if (wasLocked) {
								currentDraftClip = clip
								internalVoiceDraft = VoiceDraftUiState(
									localAudioPath = clip.filePath,
									durationMs = clip.durationMs,
									waveform = clip.waveform,
									isPlaying = false,
									currentPositionMs = 0L,
								)
							} else {
								sendLocalVoice(clip)
							}
						}
					},
				) == true
				if (started) {
					haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
					internalVoiceRecordingState = VoiceRecordingInputState(isRecording = true)
				}
			}
		} else if (checkMediaPermission(ChatMediaPermissionType.VIDEO)) {
			playbackSession.stop()
			draftPlayer.stop()
			internalRecordingStateHolder.onRecordButtonPress()
		}
	}

	fun onRecordRelease(effectiveMode: ChatRecordButtonMode) {
		if (effectiveMode == ChatRecordButtonMode.Voice) {
			if (internalVoiceRecordingState.isRecording && !internalVoiceRecordingState.isLocked) {
				val clip = platformVoiceRecorder?.stopRecording()
				internalVoiceRecordingState = VoiceRecordingInputState()
				if (clip != null) {
					haptics.performHapticFeedback(HapticFeedbackType.LongPress)
					sendLocalVoice(clip)
				}
			}
		} else {
			internalRecordingStateHolder.onRecordButtonRelease()
		}
	}

	fun onRecordSwipeUp(effectiveMode: ChatRecordButtonMode) {
		haptics.performHapticFeedback(HapticFeedbackType.LongPress)
		if (effectiveMode == ChatRecordButtonMode.Voice) {
			internalVoiceRecordingState = internalVoiceRecordingState.copy(isLocked = true)
		} else {
			internalRecordingStateHolder.onSwipeUpLock()
		}
	}

	fun onRecordSwipeLeft(effectiveMode: ChatRecordButtonMode) {
		if (effectiveMode == ChatRecordButtonMode.Voice) {
			platformVoiceRecorder?.cancelRecording()
			internalVoiceRecordingState = VoiceRecordingInputState()
		} else {
			internalRecordingStateHolder.onSwipeLeft()
		}
	}

	fun onRecordDrag(effectiveMode: ChatRecordButtonMode, x: Float, y: Float) {
		if (effectiveMode == ChatRecordButtonMode.Voice) {
			val clampedX = if (x > 0f) 0f else x
			val clampedY = if (y > 0f) 0f else y
			internalVoiceRecordingState = internalVoiceRecordingState.copy(
				dragOffsetX = clampedX,
				dragOffsetY = clampedY,
			)
			if (-clampedX >= 220f) {
				platformVoiceRecorder?.cancelRecording()
				internalVoiceRecordingState = VoiceRecordingInputState()
			} else if (-clampedY >= 180f && !internalVoiceRecordingState.isLocked) {
				internalVoiceRecordingState = internalVoiceRecordingState.copy(
					isLocked = true,
					dragOffsetX = 0f,
					dragOffsetY = -180f,
				)
			}
		} else {
			internalRecordingStateHolder.onRecordDrag(x, y)
		}
	}

	fun onRecordStopClick(effectiveMode: ChatRecordButtonMode) {
		if (effectiveMode == ChatRecordButtonMode.Voice) {
			val clip = platformVoiceRecorder?.stopRecording()
			internalVoiceRecordingState = VoiceRecordingInputState()
			if (clip != null) {
				currentDraftClip = clip
				internalVoiceDraft = VoiceDraftUiState(
					localAudioPath = clip.filePath,
					durationMs = clip.durationMs,
					waveform = clip.waveform,
					isPlaying = false,
					currentPositionMs = 0L,
				)
			}
		} else {
			internalRecordingStateHolder.pauseRecording()
		}
	}

	fun onRecordSendClick(effectiveMode: ChatRecordButtonMode) {
		if (effectiveMode == ChatRecordButtonMode.Voice) {
			val clip = platformVoiceRecorder?.stopRecording()
			internalVoiceRecordingState = VoiceRecordingInputState()
			if (clip != null) {
				sendLocalVoice(clip)
			}
		} else {
			internalRecordingStateHolder.sendRecordedVideo()
		}
	}

	fun clearVoiceDraft() {
		draftPlayer.stop()
		currentDraftClip?.let { runCatching { platformVoiceRecorder?.cancelRecording() } }
		currentDraftClip = null
		internalVoiceDraft = null
		ChatMediaDraftStore.clear(chatDraftKey)
	}

	fun toggleVoiceDraftPlayPause(draft: VoiceDraftUiState) {
		val playback = draftPlayer.state.value
		if (playback.isPlaying && playback.activeUiKey == "draft") {
			draftPlayer.pause()
		} else {
			playbackSession.stop()
			draftPlayer.play(
				messageId = -1L,
				urlOrPath = draft.localAudioPath,
				uiKey = "draft",
				durationMs = draft.durationMs,
			)
		}
	}

	fun seekVoiceDraft(draft: VoiceDraftUiState, fraction: Float) {
		draftPlayer.seekTo((fraction * draft.durationMs).toLong())
	}

	@Composable
	fun DefaultVideoRecordingOverlay(
		recordingState: VideoRecordingState,
		bottomInset: Int,
		controlBounds: Rect?,
		onStopClick: () -> Unit,
		overlayModifier: Modifier,
	) {
		if (recordingState.mode != VideoRecordingMode.Idle) {
			VideoRecordingOverlay(
				state = recordingState,
				bottomInsetPx = bottomInset,
				recordingControlBounds = controlBounds,
				modifier = overlayModifier,
				onStopClick = onStopClick,
				onSourceMeasured = { bounds -> internalRecordingStateHolder.updateFlightSource(bounds) },
				onSwitchCameraClick = { platformVideoRecorder?.switchCamera() },
				cameraPreview = {
					PlatformCameraPreview(
						recorder = platformVideoRecorder,
						modifier = Modifier.fillMaxSize(),
					)
				},
			)
		}
	}
}

@Composable
internal fun rememberDirectChatMediaHost(
	chatDraftKey: String,
	stateHolder: DirectChatStateHolder,
	scope: CoroutineScope,
	playbackSession: ChatPlaybackSession,
	draftPlayer: VoicePlayer,
	haptics: HapticFeedback,
	externalImageDrafts: List<ChatDraftImage>,
	externalVoiceDraft: VoiceDraftUiState?,
): DirectChatMediaHost {
	val platformVideoRecorder = rememberPlatformVideoRecorder()
	val platformVoiceRecorder = rememberPlatformVoiceRecorder()
	val internalRecordingStateHolder = remember(scope) { VideoRecordingStateHolder(scope) }
	val sendTransitions = remember(stateHolder) { ChatSendTransitions() }
	val mediaSendAnchors = remember(stateHolder) { mutableMapOf<ChatMediaSendAnchor, Rect>() }
	val initialMediaDraft = remember(chatDraftKey) { ChatMediaDraftStore.getDraft(chatDraftKey) }

	val host = remember(chatDraftKey, stateHolder, scope, platformVideoRecorder, platformVoiceRecorder) {
		DirectChatMediaHost(
			chatDraftKey = chatDraftKey,
			stateHolder = stateHolder,
			scope = scope,
			playbackSession = playbackSession,
			draftPlayer = draftPlayer,
			haptics = haptics,
			sendTransitions = sendTransitions,
			mediaSendAnchors = mediaSendAnchors,
			platformVideoRecorder = platformVideoRecorder,
			platformVoiceRecorder = platformVoiceRecorder,
			internalRecordingStateHolder = internalRecordingStateHolder,
			initialDraftImages = initialMediaDraft.images,
			initialVoiceDraft = initialMediaDraft.voiceDraft,
			initialDraftClip = initialMediaDraft.voiceClip,
		)
	}

	val effectiveImages = if (externalImageDrafts.isNotEmpty()) externalImageDrafts else host.localImageDrafts
	val effectiveVoice = externalVoiceDraft ?: host.internalVoiceDraft

	LaunchedEffect(chatDraftKey, effectiveImages) {
		ChatMediaDraftStore.updateImages(chatDraftKey, effectiveImages)
	}
	LaunchedEffect(chatDraftKey, effectiveVoice, host.currentDraftClip) {
		ChatMediaDraftStore.updateVoice(chatDraftKey, effectiveVoice, host.currentDraftClip)
	}

	DisposableEffect(internalRecordingStateHolder, platformVideoRecorder) {
		internalRecordingStateHolder.recorder = platformVideoRecorder
		onDispose { internalRecordingStateHolder.recorder = null }
	}

	DisposableEffect(internalRecordingStateHolder, stateHolder, platformVideoRecorder, host) {
		var pendingFlightClientMessageId: String? = null

		fun startVideoFlight(
			uiKey: String,
			clip: RecordedClip,
			sourceBounds: Rect?,
			preview: ImageBitmap? = null,
		) {
			if (uiKey.isBlank() || sourceBounds == null || sourceBounds.width <= 0f || sourceBounds.height <= 0f) return
			sendTransitions.start(uiKey, ChatVideoSendSource)
			host.activeVideoFlight = VideoCircleFlight(uiKey, sourceBounds, clip.thumbnailPath, preview)
		}

		internalRecordingStateHolder.onInstantFlightTrigger = { placeholderClip, sourceBounds ->
			val preview = platformVideoRecorder?.capturePreviewBitmap()
			if (preview != null) storeCachedThumbnail(placeholderClip.path, preview)
			val uiKey = stateHolder.addLocalVideoCircle(placeholderClip, enqueueOutbox = false)
			pendingFlightClientMessageId = uiKey.takeIf(String::isNotBlank)?.removePrefix("cmid_")
			startVideoFlight(uiKey, placeholderClip, sourceBounds, preview)
		}
		internalRecordingStateHolder.onVideoFinalized = { finalClip ->
			val clientMessageId = pendingFlightClientMessageId
			if (clientMessageId != null) {
				stateHolder.updateLocalVideoCircleClip(clientMessageId, finalClip)
			}
			pendingFlightClientMessageId = null
		}
		internalRecordingStateHolder.onVideoFinalizeFailed = {
			val clientMessageId = pendingFlightClientMessageId
			if (clientMessageId != null) {
				stateHolder.markLocalVideoCircleFailed(clientMessageId)
			}
			pendingFlightClientMessageId = null
		}
		internalRecordingStateHolder.onVideoReadyForLocalInsertion = { clip, sourceBounds ->
			val uiKey = stateHolder.addLocalVideoCircle(clip)
			startVideoFlight(uiKey, clip, sourceBounds)
		}

		onDispose {
			internalRecordingStateHolder.onInstantFlightTrigger = null
			internalRecordingStateHolder.onVideoFinalized = null
			internalRecordingStateHolder.onVideoFinalizeFailed = null
			internalRecordingStateHolder.onVideoReadyForLocalInsertion = null
		}
	}

	val isInternalVoiceRecording by remember(host) {
		derivedStateOf(structuralEqualityPolicy()) { host.internalVoiceRecordingState.isRecording }
	}
	LaunchedEffect(isInternalVoiceRecording) {
		if (isInternalVoiceRecording) {
			val startTime = currentChatEpochMillis()
			while (host.internalVoiceRecordingState.isRecording) {
				delay(80)
				val elapsed = (currentChatEpochMillis() - startTime).coerceAtLeast(0L)
				host.internalVoiceRecordingState = host.internalVoiceRecordingState.copy(durationMs = elapsed)
			}
		}
	}

	return host
}
