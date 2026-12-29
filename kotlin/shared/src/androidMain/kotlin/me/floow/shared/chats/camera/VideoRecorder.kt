package me.floow.shared.chats.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.ExperimentalAudioApi
import androidx.camera.video.ExperimentalPersistentRecording
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.PermissionChecker
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.floow.shared.profile.image.chatOutboxDirectory
import me.floow.shared.chats.uilogic.direct.newVideoDraftId
import me.floow.shared.chats.camera.VideoCirclePreset
import me.floow.shared.chats.camera.VideoCircleSpec
import me.floow.shared.chats.uilogic.direct.RecordedClip
import me.floow.shared.chats.uilogic.direct.VideoRecorderBridge
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Android CameraX-backed video circle recorder.
 *
 * Session-based: every recording run is encapsulated in a [RecorderSession]
 * so that concurrent commands (switch camera during finalize, fast cancel
 * churn, etc.) cannot corrupt shared mutable state. All public commands
 * serialize on [sessionLock]; long-running IO (MediaMetadataRetriever,
 * file delete) happens on [recorderExecutor] off the main thread.
 */
class VideoRecorder(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    override val spec: VideoCircleSpec = VideoCirclePreset.Standard,
    private val draftScope: String,
) : VideoRecorderBridge {
    private val previewView = PreviewView(context)
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var previewUseCase: Preview? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recorder: Recorder? = null
    private var isFrontCamera = true
    private var currentZoomRatio = 1f
    private val mainHandler = Handler(Looper.getMainLooper())
    private val recorderExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var outputDirectory: File? = null

    /** Guards the active recording session + camera-rebind operations. */
    private val sessionLock = Any()
    private var activeSession: RecorderSession? = null
    private var releasing = false
    private var isCameraReady = false
    private var isStartingCamera = false
    private val pendingCameraReadyCallbacks = mutableListOf<(Boolean) -> Unit>()
    private var lastCameraSwitchAtMs = 0L

    private companion object {
        private const val TAG = "VideoRecorder"
        private const val SWITCH_CAMERA_COOLDOWN_MS = 700L
    }

    val previewViewChild: PreviewView get() = previewView
    val isReady: Boolean get() = isCameraReady && videoCapture != null
    override val currentRecordingFilePath: String?
        get() = synchronized(sessionLock) { activeSession?.filePath }

    override fun capturePreviewBitmap(): androidx.compose.ui.graphics.ImageBitmap? {
        val bmp = if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching { previewView.bitmap }.getOrNull()
        } else {
            val latch = java.util.concurrent.CountDownLatch(1)
            var result: Bitmap? = null
            mainHandler.post {
                result = runCatching { previewView.bitmap }.getOrNull()
                latch.countDown()
            }
            runCatching { latch.await(100, java.util.concurrent.TimeUnit.MILLISECONDS) }
            result
        }
        return bmp?.asImageBitmap()
    }

    fun init(outputDir: File) {
        outputDirectory = outputDir
        if (!outputDir.exists()) outputDir.mkdirs()
    }

    override fun prepareCamera() {
        startCamera()
    }

    fun startCamera(onReady: (Boolean) -> Unit = {}) {
        synchronized(sessionLock) {
            if (isCameraReady && videoCapture != null) {
                mainHandler.post { onReady(true) }
                return
            }
            pendingCameraReadyCallbacks += onReady
            if (isStartingCamera) return
            isStartingCamera = true
        }
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            var callbacks: List<(Boolean) -> Unit>
            var success: Boolean
            try {
                val provider = future.get()
                synchronized(sessionLock) {
                    cameraProvider = provider
                    success = bindUseCases(provider, isFrontCamera)
                    isCameraReady = success
                    isStartingCamera = false
                    callbacks = pendingCameraReadyCallbacks.toList()
                    pendingCameraReadyCallbacks.clear()
                }
                Log.d(TAG, "Camera ready: $success")
            } catch (e: Exception) {
                Log.e(TAG, "startCamera failed", e)
                synchronized(sessionLock) {
                    isCameraReady = false
                    isStartingCamera = false
                    callbacks = pendingCameraReadyCallbacks.toList()
                    pendingCameraReadyCallbacks.clear()
                }
                success = false
            }
            callbacks.forEach { callback -> callback(success) }
        }, ContextCompat.getMainExecutor(context))
    }

    /**
     * Toggles between front and back camera. Safe to call while a recording
     * session is active unless that session is already finalizing.
     */
    override fun switchCamera(): Boolean {
        val provider = cameraProvider ?: return false
        val now = SystemClock.elapsedRealtime()

        synchronized(sessionLock) {
            if (now - lastCameraSwitchAtMs < SWITCH_CAMERA_COOLDOWN_MS) {
                Log.d(TAG, "switchCamera ignored: cooldown active")
                return false
            }
            val session = activeSession
            if (session != null && session.state == RecorderSession.State.Finalizing) {
                Log.d(TAG, "switchCamera blocked: session is finalizing")
                return false
            }
            val recording = session?.recording
            val wasRecording = recording != null
            if (wasRecording) {
                val pauseResult = runCatching { recording.pause() }
                if (pauseResult.isFailure) {
                    Log.e(TAG, "switchCamera pause failed", pauseResult.exceptionOrNull())
                    return false
                }
            }

            val nextCamera = !isFrontCamera
            val switched = bindUseCases(provider, nextCamera)
            if (switched) {
                isFrontCamera = nextCamera
                lastCameraSwitchAtMs = now
                if (wasRecording) {
                    runCatching { recording.resume() }.onFailure {
                        Log.e(TAG, "switchCamera resume failed", it)
                    }
                }
            } else if (wasRecording) {
                runCatching { recording.resume() }.onFailure {
                    Log.e(TAG, "switchCamera rollback resume failed", it)
                }
            }
            return switched
        }
    }

    override fun zoomBy(scaleFactor: Float): Float? {
        if (scaleFactor <= 0f) return null
        return setZoomRatio(currentZoomRatio * scaleFactor)
    }

    override fun setZoomRatio(zoomRatio: Float): Float? {
        val camera = camera ?: return null
        val zoomState = camera.cameraInfo.zoomState.value ?: return null
        val applied = zoomRatio.coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio)
        camera.cameraControl.setZoomRatio(applied)
        currentZoomRatio = applied
        return applied
    }

    /**
     * Starts a new recording session. [onComplete] is dispatched on the main
     * thread once the clip is finalized (or `null` on error / cancel).
     */
    @OptIn(ExperimentalPersistentRecording::class)
    override fun startRecording(
        onAudioLevel: (Float) -> Unit,
        onComplete: (RecordedClip?) -> Unit,
    ) {
        synchronized(sessionLock) {
            if (releasing) {
                mainHandler.post { onComplete(null) }
                return
            }
            if (!isCameraReady) {
                Log.d(TAG, "startRecording: camera not ready, attempting startCamera")
                startCamera { ready ->
                    if (ready) {
                        startRecording(onAudioLevel, onComplete)
                    } else {
                        mainHandler.post { onComplete(null) }
                    }
                }
                return
            }
            if (activeSession != null) {
                Log.e(TAG, "startRecording: another session is active")
                mainHandler.post { onComplete(null) }
                return
            }
            val dir = outputDirectory ?: run {
                Log.e(TAG, "startRecording: output directory is null")
                mainHandler.post { onComplete(null) }
                return
            }
            val capture = videoCapture ?: run {
                Log.e(TAG, "startRecording: videoCapture is null")
                mainHandler.post { onComplete(null) }
                return
            }

            val clientId = newVideoDraftId(draftScope)
            val draftDir = File(dir, chatOutboxDirectory(clientId))
            if (!draftDir.mkdirs()) {
                mainHandler.post { onComplete(null) }
                return
            }
            // This is the durable outbox path before any encoding starts. Adoption needs no copy.
            val file = File(draftDir, "circle.mp4")
            val session = RecorderSession(
                id = UUID.randomUUID().toString(),
                filePath = file.absolutePath,
                onComplete = onComplete,
            )
            activeSession = session
            currentZoomRatio = 1f
            lastCameraSwitchAtMs = 0L
            setZoomRatio(1f)

            val outputOptions = FileOutputOptions.Builder(file)
                .setFileSizeLimit(spec.maxFileSizeBytes)
                .setDurationLimitMillis(spec.maxDurationSeconds * 1000L)
                .build()
            val pendingRecording = capture.output
                .prepareRecording(context, outputOptions)
                .let { pending ->
                    if (PermissionChecker.checkSelfPermission(
                            context,
                            android.Manifest.permission.RECORD_AUDIO
                        ) == PermissionChecker.PERMISSION_GRANTED
                    ) {
                        pending.withAudioEnabled()
                    } else {
                        pending
                    }
                }
                .asPersistentRecording()

            try {
                session.recording = pendingRecording.start(recorderExecutor) { event ->
                    when (event) {
                        is VideoRecordEvent.Start -> onSessionActive(session.id)
                        is VideoRecordEvent.Status -> dispatchAudioLevel(event, onAudioLevel)
                        is VideoRecordEvent.Pause,
                        is VideoRecordEvent.Resume -> Unit
                        is VideoRecordEvent.Finalize -> onSessionFinalize(session.id, event)
                    }
                }
            } catch (error: Exception) {
                activeSession = null
                Log.e(TAG, "Could not start recording", error)
                mainHandler.post { onComplete(null) }
            }
        }
    }

    @OptIn(ExperimentalAudioApi::class)
    private fun dispatchAudioLevel(
        event: VideoRecordEvent,
        onAudioLevel: (Float) -> Unit,
    ) {
        val amplitude = event.recordingStats.audioStats.audioAmplitude
            .toFloat()
            .coerceIn(0f, 1f)
        mainHandler.post { onAudioLevel(amplitude) }
    }

    private fun onSessionActive(sessionId: String) {
        synchronized(sessionLock) {
            val s = activeSession ?: return
            if (s.id == sessionId && s.state == RecorderSession.State.Starting) {
                s.state = RecorderSession.State.Active
            }
        }
    }

    private fun onSessionFinalize(sessionId: String, event: VideoRecordEvent.Finalize) {
        val sessionSnapshot: RecorderSession
        synchronized(sessionLock) {
            val s = activeSession ?: return
            if (s.id != sessionId) return
            sessionSnapshot = s
            s.state = RecorderSession.State.Closed
            activeSession = null
        }

        val isBenignLimit = event.error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED ||
            event.error == VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED
        val clip = if (event.hasError() && !isBenignLimit) {
            Log.e(TAG, "recording fatal error: ${event.error}, cause: ${event.cause}")
            val file = File(sessionSnapshot.filePath)
            // A transient metadata read can fail during low disk. Keep nonempty bytes.
            recoverClip(file).also { if (it == null && file.length() == 0L) deleteTempFile(file.absolutePath) }
        } else {
            val eventDurationMs = (event.recordingStats.recordedDurationNanos / 1_000_000L).coerceAtLeast(500L)
            buildClip(sessionSnapshot.filePath, eventDurationMs)
        }
        mainHandler.post {
            try { sessionSnapshot.onComplete(clip) } finally {
                if (synchronized(sessionLock) { releasing }) releaseResources()
            }
        }
    }

    private inline fun <T> withMetadataRetriever(block: (MediaMetadataRetriever) -> T): T {
        val retriever = MediaMetadataRetriever()
        // The retriever itself only implements AutoCloseable from Android 29.
        return Closeable { retriever.release() }.use { block(retriever) }
    }

    private fun buildClip(path: String, fallbackDurationMs: Long = 500L): RecordedClip? {
        val file = File(path)
        if (!file.exists() || file.length() == 0L) {
            Log.e(TAG, "buildClip: file missing or empty: $path")
            file.delete()
            return null
        }
        var durationMs = 0L
        var width = 0
        var height = 0
        var thumbnailPath: String? = null
        try {
            withMetadataRetriever { mmr ->
                mmr.setDataSource(path)
                durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                width = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull() ?: 0
                height = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull() ?: 0
                val rotation = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                    ?.toIntOrNull() ?: 0
                if (rotation % 180 != 0) {
                    val tmp = width; width = height; height = tmp
                }
                val frameTimeUs = (durationMs * 1000L - 100_000L).coerceAtLeast(0L)
                thumbnailPath = writeThumbnail(path, mmr, frameTimeUs)
            }
        } catch (e: Exception) {
            Log.e(TAG, "buildClip: metadata read failed", e)
        }
        val resolvedDuration = if (durationMs > 0L) durationMs else fallbackDurationMs
        val resolvedWidth = if (width > 0) width else 720
        val resolvedHeight = if (height > 0) height else 720
        return RecordedClip(
            path = path, durationMs = resolvedDuration, width = resolvedWidth, height = resolvedHeight,
            thumbnailPath = thumbnailPath, draftClientMessageId = file.parentFile?.name?.removePrefix("chat_"),
        )
    }

    private fun writeThumbnail(videoPath: String, retriever: MediaMetadataRetriever, frameTimeUs: Long): String? {
        val rawBitmap = retriever.getFrameAtTime(frameTimeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            ?: retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            ?: return null

        val bitmap = if (isFrontCamera) {
            val matrix = Matrix().apply { postScale(-1f, 1f, rawBitmap.width / 2f, rawBitmap.height / 2f) }
            runCatching {
                Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)
            }.getOrDefault(rawBitmap)
        } else {
            rawBitmap
        }

        val thumbnailFile = File(
            File(videoPath).parentFile ?: context.cacheDir,
            "${File(videoPath).nameWithoutExtension}_thumb.jpg",
        )
        return runCatching {
            FileOutputStream(thumbnailFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
            }
            thumbnailFile.absolutePath
        }.getOrNull()
    }

    override fun stopRecording() {
        synchronized(sessionLock) {
            val session = activeSession ?: return
            if (session.state == RecorderSession.State.Finalizing ||
                session.state == RecorderSession.State.Closed
            ) {
                return
            }
            session.state = RecorderSession.State.Finalizing
            val recording = session.recording
            recorderExecutor.execute {
                runCatching { recording?.stop() }.onFailure {
                    Log.e(TAG, "stopRecording failed", it)
                }
            }
        }
    }

    override fun cancelRecording() {
        val sessionSnapshot: RecorderSession?
        synchronized(sessionLock) {
            sessionSnapshot = activeSession
            activeSession = null
            sessionSnapshot?.state = RecorderSession.State.Closed
        }
        sessionSnapshot ?: return
        runCatching { sessionSnapshot.recording?.close() }
        deleteTempFile(sessionSnapshot.filePath)
        mainHandler.post { sessionSnapshot.onComplete(null) }
    }

    override suspend fun recoverDraft(isUnowned: suspend (String) -> Boolean): RecordedClip? = withContext(Dispatchers.IO) {
        val candidates = outputDirectory?.listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("chat_$draftScope") }
            .sortedByDescending(File::lastModified)
        for (dir in candidates) {
            if (isUnowned(dir.name.removePrefix("chat_"))) {
                recoverClip(File(dir, "circle.mp4"))?.let { return@withContext it }
            }
        }
        null
    }

    private fun recoverClip(file: File): RecordedClip? = runCatching {
        if (!file.isFile || file.length() <= 0L) return null
        withMetadataRetriever { metadata ->
            metadata.setDataSource(file.absolutePath)
            val duration = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
            val width = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
            val height = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
            if (duration < 800L || width <= 0 || height <= 0) return null
            RecordedClip(
                file.absolutePath, duration, width, height,
                File(file.parentFile, "circle_thumb.jpg").takeIf(File::isFile)?.absolutePath,
                file.parentFile?.name?.removePrefix("chat_"),
            )
        }
    }.getOrNull()

    override fun deleteTempFile(path: String) {
        val file = File(path)
        val parent = file.parentFile ?: return
        if (parent.parentFile == outputDirectory && parent.name.startsWith("chat_$draftScope") && file.name == "circle.mp4") {
            parent.deleteRecursively()
        }
    }

    fun release() {
        val hasSession = synchronized(sessionLock) {
            if (releasing) return
            releasing = true
            activeSession != null
        }
        // Leaving the screen is not a discard gesture. Allow native finalization to keep
        // a playable draft and do not remove its only copy while closing the camera.
        if (hasSession) stopRecording() else releaseResources()
    }

    private fun releaseResources() {
        synchronized(sessionLock) {
            cameraProvider?.unbind(*listOfNotNull(previewUseCase, videoCapture).toTypedArray())
            cameraProvider = null
            camera = null
            previewUseCase = null
            videoCapture = null
            recorder = null
            isCameraReady = false
            isStartingCamera = false
            pendingCameraReadyCallbacks.clear()
        }
        recorderExecutor.shutdown()
    }

    override fun stopCamera() {
        synchronized(sessionLock) {
            if (activeSession != null) return
            cameraProvider?.unbindAll()
            cameraProvider = null
            camera = null
            previewUseCase = null
            videoCapture = null
            recorder = null
            isCameraReady = false
            isStartingCamera = false
            pendingCameraReadyCallbacks.clear()
        }
    }

    private fun bindUseCases(provider: ProcessCameraProvider, useFront: Boolean): Boolean {
        val previousPreview = previewUseCase
        val previousCapture = videoCapture
        val previousCamera = camera
        val previousIsFront = isFrontCamera
        val previousZoomRatio = currentZoomRatio
        val recorderInstance = recorder ?: Recorder.Builder()
            .setQualitySelector(
                QualitySelector.from(
                    Quality.SD,
                    FallbackStrategy.higherQualityOrLowerThan(Quality.SD)
                )
            )
            .setTargetVideoEncodingBitRate(spec.videoBitrateBps)
            .build()
            .also { recorder = it }
        val preview = Preview.Builder().build().also {
            it.surfaceProvider = previewView.surfaceProvider
        }
        val capture = VideoCapture.withOutput(recorderInstance)
        val selector = if (useFront) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA

        val rotation = previewView.display?.rotation ?: Surface.ROTATION_0
        val viewPort = ViewPort.Builder(Rational(1, 1), rotation)
            .setScaleType(ViewPort.FILL_CENTER)
            .build()
        val useCaseGroup = UseCaseGroup.Builder()
            .setViewPort(viewPort)
            .addUseCase(preview)
            .addUseCase(capture)
            .build()
        try {
            provider.unbindAll()
            camera = provider.bindToLifecycle(lifecycleOwner, selector, useCaseGroup)
            previewUseCase = preview
            videoCapture = capture
            setZoomRatio(previousZoomRatio)
            return true
        } catch (e: Exception) {
            Log.e(TAG, "bindUseCases failed", e)
            camera = previousCamera
            previewUseCase = previousPreview
            videoCapture = previousCapture
            isFrontCamera = previousIsFront
            currentZoomRatio = previousZoomRatio
            if (previousPreview != null && previousCapture != null) {
                try {
                    provider.unbindAll()
                    val restoreSelector = if (previousIsFront) {
                        CameraSelector.DEFAULT_FRONT_CAMERA
                    } else {
                        CameraSelector.DEFAULT_BACK_CAMERA
                    }
                    val restoreGroup = UseCaseGroup.Builder()
                        .setViewPort(viewPort)
                        .addUseCase(previousPreview)
                        .addUseCase(previousCapture)
                        .build()
                    camera = provider.bindToLifecycle(lifecycleOwner, restoreSelector, restoreGroup)
                    previewUseCase = previousPreview
                    videoCapture = previousCapture
                    setZoomRatio(previousZoomRatio)
                    return true
                } catch (restoreException: Exception) {
                    Log.e(TAG, "restore after failed bindUseCases also failed", restoreException)
                }
            }
            camera = null
            videoCapture = null
            return false
        }
    }
}

@Composable
fun VideoRecorderPreview(
    recorder: VideoRecorder,
    modifier: Modifier = Modifier,
) {
    val previewView = remember { recorder.previewViewChild }
    AndroidView(
        factory = { previewView },
        modifier = modifier,
    )
}
