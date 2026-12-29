package me.floow.shared.chats.uilogic.direct

import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.floow.shared.chats.ui.currentChatEpochMillis
import me.floow.uikit.chat.model.VideoRecordingMode
import me.floow.uikit.chat.model.VideoRecordingState

class VideoRecordingStateHolder(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val nowMs: () -> Long = { currentChatEpochMillis() },
) {
    private val _state = MutableStateFlow(VideoRecordingState())
    val state: StateFlow<VideoRecordingState> = _state.asStateFlow()
    val uiState: StateFlow<VideoCircleUiState> = _state
        .map(VideoRecordingState::toVideoCircleUiState)
        .stateIn(scope, SharingStarted.Lazily, VideoCircleUiState.Idle)

    private var timerJob: Job? = null
    private var machineState: MachineState = MachineState.Idle
    private var pendingPreview: Boolean = false
    private var flightSourceBounds: Rect? = null
    private var currentPreviewClip: RecordedClip? = null

    val previewClip: RecordedClip? get() = currentPreviewClip

    var recorder: VideoRecorderBridge? = null
    /** Capture only the visual source before native finalization; no outbox entry yet. */
    var onFinalizeStarted: (() -> Unit)? = null
    /** True only when the finalized file and its outbox command have durable ownership. */
    var onVideoReadyForLocalInsertion: (suspend (RecordedClip, Rect?) -> Boolean)? = null
    var restoringDraft: Boolean = false

    fun restorePreview(clip: RecordedClip) {
        if (machineState == MachineState.Idle) presentPreview(clip)
    }

    fun onRecordButtonPress() {
        if (machineState != MachineState.Idle || _state.value.isActive || restoringDraft || recorder == null) return

        machineState = MachineState.Recording
        pendingPreview = false
        currentPreviewClip = null
        _state.update {
            it.copy(
                mode = VideoRecordingMode.Recording,
                recordingStartedAtMs = nowMs(),
                elapsedMs = 0L,
                recordedDurationMs = 0L,
                error = null,
                isLocked = false,
                dragOffsetX = 0f,
                dragOffsetY = 0f,
                audioLevel = 0f,
                previewPath = null,
                isPreviewPlaying = true,
            )
        }

        startRecordingTimer()
        recorder?.startRecording(
            onAudioLevel = ::onAudioLevel,
            onComplete = ::handleFinalize,
        )
    }

    fun onSwipeLeft() {
        if (machineState != MachineState.Recording &&
            machineState != MachineState.LockedRecording &&
            machineState != MachineState.Preview &&
            machineState !is MachineState.Finalizing
        ) return
        cancelRecording()
    }

    fun cancelRecording() {
        if (machineState == MachineState.Sending) return
        val clip = currentPreviewClip
        if (clip != null) {
            recorder?.deleteTempFile(clip.path)
        } else {
            recorder?.cancelRecording()
        }
        resetToIdle()
    }

    /**
     * Feeds the raw drag delta from the record button gesture. Only meaningful while recording.
     * Horizontal drag is the stage 1/2 cancel gesture; vertical drag is preserved for stage 3 lock.
     */
    fun onRecordDrag(offsetX: Float, offsetY: Float) {
        if (machineState != MachineState.Recording) return
        val clamped = if (offsetX > 0f) 0f else offsetX
        _state.update {
            it.copy(
                dragOffsetX = clamped,
                dragOffsetY = offsetY,
            )
        }
        if (-clamped >= _state.value.cancelThresholdPx) {
            onSwipeLeft()
        }
    }

    fun onSwipeUpLock() {
        if (machineState != MachineState.Recording) return
        machineState = MachineState.LockedRecording
        _state.update {
            it.copy(
                isLocked = true,
                dragOffsetX = 0f,
                dragOffsetY = -it.lockThresholdPx,
            )
        }
    }

    fun onRecordButtonRelease() {
        if (machineState != MachineState.Recording) return
        if (_state.value.elapsedMs < MIN_RECORDING_DURATION_MS) {
            recorder?.cancelRecording()
            resetToIdle()
            return
        }
        finalizeRecording()
    }

    fun stopRecording() {
        if (machineState != MachineState.Recording && machineState != MachineState.LockedRecording) return
        if (_state.value.elapsedMs < MIN_RECORDING_DURATION_MS) {
            recorder?.cancelRecording()
            resetToIdle()
            return
        }
        pendingPreview = false
        finalizeRecording()
    }

    fun pauseRecording() {
        if (machineState != MachineState.Recording && machineState != MachineState.LockedRecording) return
        if (_state.value.elapsedMs < MIN_RECORDING_DURATION_MS) {
            recorder?.cancelRecording()
            resetToIdle()
            return
        }
        pendingPreview = true
        finalizeRecording()
    }

    fun sendRecordedVideo() {
        val clip = currentPreviewClip
        if (machineState == MachineState.Preview && clip != null) {
            adoptDraft(clip)
        } else if (machineState == MachineState.Recording || machineState == MachineState.LockedRecording) {
            pendingPreview = false
            finalizeRecording()
        }
    }

    fun togglePreviewPlayback() {
        if (machineState == MachineState.Preview) {
            _state.update { it.copy(isPreviewPlaying = !it.isPreviewPlaying) }
        }
    }

    fun stopPreviewPlayback() {
        if (machineState == MachineState.Preview) {
            _state.update { it.copy(isPreviewPlaying = false) }
        }
    }

    fun updateFlightSource(bounds: Rect) {
        flightSourceBounds = bounds
    }

    fun onDismissFailed() {
        resetToIdle()
    }

    private fun onAudioLevel(level: Float) {
        if (machineState != MachineState.Recording && machineState != MachineState.LockedRecording) return
        _state.update { state ->
            state.copy(audioLevel = level.coerceIn(0f, 1f))
        }
    }

    private fun finalizeRecording() {
        if (machineState is MachineState.Finalizing) return
        machineState = MachineState.Finalizing
        timerJob?.cancel()

        if (!pendingPreview) onFinalizeStarted?.invoke()
        _state.update {
            it.copy(
                mode = VideoRecordingMode.Sending,
                recordedDurationMs = it.elapsedMs,
                audioLevel = 0f,
            )
        }
        recorder?.stopRecording()
    }

    private fun handleFinalize(clip: RecordedClip?) {
        if (machineState == MachineState.Recording || machineState == MachineState.LockedRecording) {
            timerJob?.cancel()
            machineState = MachineState.Finalizing
        }
        if (machineState != MachineState.Finalizing) return
        if (clip == null) {
            if (_state.value.recordedDurationMs < MIN_RECORDING_DURATION_MS) {
                resetToIdle()
                return
            }
            machineState = MachineState.Failed
            _state.update { it.copy(mode = VideoRecordingMode.Failed, error = "Ошибка записи") }
            return
        }
        if (clip.durationMs > 0L && clip.durationMs < MIN_RECORDING_DURATION_MS) {
            recorder?.deleteTempFile(clip.path)
            resetToIdle()
            return
        }
        val previewOnly = pendingPreview
        pendingPreview = false
        presentPreview(clip)
        if (!previewOnly) adoptDraft(clip)
    }

    private fun presentPreview(clip: RecordedClip, error: String? = null) {
        machineState = MachineState.Preview
        currentPreviewClip = clip
        _state.update {
            it.copy(
                mode = VideoRecordingMode.Preview,
                recordedDurationMs = clip.durationMs,
                previewPath = clip.path,
                isPreviewPlaying = true,
                audioLevel = 0f,
                error = error,
            )
        }
    }

    private fun adoptDraft(clip: RecordedClip) {
        val accept = onVideoReadyForLocalInsertion ?: return
        val sourceBounds = flightSourceBounds
        machineState = MachineState.Sending
        _state.update { it.copy(isPreviewPlaying = false, error = null) }
        scope.launch {
            val persisted = try {
                accept(clip, sourceBounds)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (persisted) resetToIdle() else presentPreview(clip, "Не удалось сохранить видео. Попробуйте ещё раз.")
        }
    }

    private fun resetToIdle() {
        timerJob?.cancel()
        pendingPreview = false
        currentPreviewClip = null
        flightSourceBounds = null
        machineState = MachineState.Idle
        _state.value = VideoRecordingState(maxDurationMs = _state.value.maxDurationMs)
    }

    private fun startRecordingTimer() {
        timerJob?.cancel()
        timerJob = scope.launch {
            val start = nowMs()
            while (true) {
                delay(TIMER_STEP_MS)
                val elapsed = nowMs() - start
                _state.update { it.copy(elapsedMs = elapsed) }
                if (elapsed >= _state.value.maxDurationMs) {
                    finalizeRecording()
                    break
                }
            }
        }
    }

    private sealed interface MachineState {
        data object Idle : MachineState
        data object Recording : MachineState
        data object LockedRecording : MachineState
        data object Finalizing : MachineState
        data object Preview : MachineState
        data object Sending : MachineState
        data object Failed : MachineState
    }

    private companion object {
        private const val MIN_RECORDING_DURATION_MS = 800L
        private const val TIMER_STEP_MS = 40L
    }
}

