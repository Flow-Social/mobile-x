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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
import me.floow.shared.media.voice.VoicePlayer
import me.floow.shared.media.ui.NativeVideoCirclePlayer
import me.floow.shared.media.ui.rememberNativeVideoCirclePlayback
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
import me.floow.uikit.chat.model.VideoCirclePlaybackUiState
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

    private var stagingVoiceDraft = false

    fun sendLocalVoice(clip: RecordedVoiceClip, fromDraft: Boolean = false) {
        if (stagingVoiceDraft) return
        currentDraftClip = clip
        internalVoiceDraft = VoiceDraftUiState(
            localAudioPath = clip.filePath,
            durationMs = clip.durationMs,
            waveform = clip.waveform,
            isPlaying = false,
            currentPositionMs = 0L,
        )
        ChatMediaDraftStore.updateVoice(chatDraftKey, internalVoiceDraft, clip)
        stagingVoiceDraft = true
        val key = stateHolder.addLocalVoice(clip) { persisted ->
            stagingVoiceDraft = false
            if (persisted && currentDraftClip == clip) {
                currentDraftClip = null
                internalVoiceDraft = null
                // The durable outbox has a copy; do not cancel the native recording.
                ChatMediaDraftStore.updateVoice(chatDraftKey, null, null)
            }
        }
        startMediaFlight(key, if (fromDraft) ChatMediaSendAnchor.VoiceDraft else ChatMediaSendAnchor.SendControl)
    }

	private var stagingImageDrafts = false

	fun sendLocalImageDrafts() {
		val currentDrafts = localImageDrafts
		if (stagingImageDrafts || currentDrafts.isEmpty() || stateHolder.activeConversationIdOrNull() == null) return

		val originalInput = stateHolder.state.value.inputValue()
		val caption = originalInput.trim().takeIf(String::isNotEmpty)
		val initialDrafts = currentDrafts.mapIndexed { index, draft ->
			DirectChatStateHolder.LocalImageDraft(localPath = draft.uri, caption = if (index == 0) caption else null)
		}
		val groupId = if (initialDrafts.size > 1) {
			"album_${currentChatEpochMillis()}_${kotlin.random.Random.nextLong().toULong()}_n${initialDrafts.size}"
		} else null
		val clientIds = stateHolder.addLocalImages(items = initialDrafts, groupId = groupId, enqueueOutbox = false)
		val firstId = clientIds.firstOrNull() ?: return
		startMediaFlight(if (groupId == null) "cmid_$firstId" else "album_${groupId}_0", ChatMediaSendAnchor.ImageDraft)

		stagingImageDrafts = true
		scope.launch {
			try {
				if (stateHolder.persistLocalImages(clientIds)) {
					localImageDrafts = localImageDrafts.filterNot { it in currentDrafts }
					ChatMediaDraftStore.updateImages(chatDraftKey, localImageDrafts)
					if (stateHolder.state.value.inputValue() == originalInput) stateHolder.updateInput("")
				}
			} finally {
				stagingImageDrafts = false
			}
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
		if (internalRecordingStateHolder.state.value.isActive) {
			internalRecordingStateHolder.sendRecordedVideo()
		} else if (effectiveMode == ChatRecordButtonMode.Voice) {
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
        if (stagingVoiceDraft) return
		draftPlayer.stop()
		currentDraftClip?.let { runCatching { platformVoiceRecorder?.cancelRecording() } }
		currentDraftClip = null
		internalVoiceDraft = null
		ChatMediaDraftStore.updateVoice(chatDraftKey, null, null)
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
		showVideoSurface: Boolean,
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
				onDismissFailed = internalRecordingStateHolder::onDismissFailed,
				onTogglePreviewPlayback = internalRecordingStateHolder::togglePreviewPlayback,
                videoPreview = {
                    recordingState.previewPath?.let { path ->
                        val preview = rememberNativeVideoCirclePlayback(
                            onPlaybackEnded = { internalRecordingStateHolder.stopPreviewPlayback() },
                            onPlaybackPaused = { internalRecordingStateHolder.stopPreviewPlayback() },
                        )
                        val key = "recorded-video-draft"
                        val playing = recordingState.isPreviewPlaying && showVideoSurface
                        LaunchedEffect(preview, path, playing) {
                            if (playing) {
                                if (preview.progress() >= 0.99f) preview.seekToProgress(0f)
                                preview.play(key, -1, path, 1f)
                            } else preview.pause()
                        }
                        NativeVideoCirclePlayer(
                            playback = preview,
                            messageKey = key,
                            videoUrl = path,
                            playbackUiState = if (playing) VideoCirclePlaybackUiState.ActivePlaying else VideoCirclePlaybackUiState.ActivePaused,
                            showVideoSurface = showVideoSurface,
                            showPlaybackControls = false,
                            progress = preview::progress,
                            onSeek = preview::seekToProgress,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                },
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
	videoDraftScope: String?,
	draftIsUnowned: suspend (String) -> Boolean,
	onVideoSaveFailed: () -> Unit,
	stateHolder: DirectChatStateHolder,
	scope: CoroutineScope,
	playbackSession: ChatPlaybackSession,
	draftPlayer: VoicePlayer,
	haptics: HapticFeedback,
	externalImageDrafts: List<ChatDraftImage>,
	externalVoiceDraft: VoiceDraftUiState?,
): DirectChatMediaHost {
	val platformVideoRecorder = rememberPlatformVideoRecorder(draftScope = videoDraftScope)
	val platformVoiceRecorder = rememberPlatformVoiceRecorder()
	val internalRecordingStateHolder = remember(scope, videoDraftScope) {
        VideoRecordingStateHolder(scope).apply { restoringDraft = videoDraftScope != null }
    }
    val currentDraftIsUnowned by androidx.compose.runtime.rememberUpdatedState(draftIsUnowned)
    val currentOnVideoSaveFailed by androidx.compose.runtime.rememberUpdatedState(onVideoSaveFailed)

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

    LaunchedEffect(platformVideoRecorder, internalRecordingStateHolder) {
        try {
            val clip = platformVideoRecorder?.recoverDraft { currentDraftIsUnowned(it) }
            if (clip != null) {
                internalRecordingStateHolder.restorePreview(clip)
                host.internalRecordButtonMode = ChatRecordButtonMode.Video
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The owned recording remains on disk; reopening can retry lookup.
        } finally {
            internalRecordingStateHolder.restoringDraft = false
        }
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
		var pendingPreview: ImageBitmap? = null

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

		internalRecordingStateHolder.onFinalizeStarted = {
			pendingPreview = platformVideoRecorder?.capturePreviewBitmap()
		}
		internalRecordingStateHolder.onVideoReadyForLocalInsertion = { clip, sourceBounds ->
			val preview = pendingPreview
			pendingPreview = null
			val uiKey = stateHolder.persistLocalVideoCircle(clip)
			if (uiKey != null) {
				if (preview != null) storeCachedThumbnail(clip.path, preview)
				startVideoFlight(uiKey, clip, sourceBounds, preview)
				true
			} else {
				currentOnVideoSaveFailed()
				false
			}
		}

		onDispose {
			internalRecordingStateHolder.onFinalizeStarted = null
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
