package me.floow.shared.media.outbox

import kotlinx.coroutines.CancellationException
import me.floow.domain.utils.currentTimeMillis
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import me.floow.domain.api.ChatsApi
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.auth.AccountWork
import me.floow.shared.media.pipeline.MediaPreparationResult
import me.floow.shared.media.pipeline.MediaUploadPolicy
import me.floow.shared.media.pipeline.createLocalMediaPreparer
import me.floow.shared.media.pipeline.deletePreparedTempFile
import me.floow.shared.profile.image.chatOutboxDirectory
import me.floow.shared.profile.image.createPendingPostFileStorage
import me.floow.domain.api.UploadsApi
import me.floow.domain.api.models.ChatsSendMessageResponse
import me.floow.domain.api.models.CreateUploadPresignData
import me.floow.domain.api.models.CreateUploadPresignResponse
import me.floow.domain.cache.DirectChatsLocalStore
import me.floow.domain.models.DirectChatMessage
import me.floow.domain.models.DirectChatUploadStage
import me.floow.domain.models.MessageDeliveryStatus
import kotlinx.coroutines.Job

enum class MediaOutboxStatus {
    Queued,
    Uploading,
    Confirming,
    Sent,
    Failed,
    Cancelled
}

data class MediaOutboxTask(
    val clientMessageId: String,
    val conversationId: Long,
    val filePath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val waveform: List<Int> = emptyList(),
    val caption: String? = null,
    val replyToMessageId: Long? = null,
    val groupId: String? = null,
    val position: Int = 0,
    val thumbnailUrl: String? = null,
    val mediaKind: String? = null,
    val status: MediaOutboxStatus = MediaOutboxStatus.Queued,
    val progress: Float = 0f,
    val remoteMediaUrl: String? = null,
    val mediaObjectKey: String? = null,
    val attemptCount: Int = 0,
    val error: String? = null,
)

interface MediaOutboxStore {
    suspend fun recordPreparedOutgoingImage(
        clientMessageId: String, path: String, sizeBytes: Long, width: Int, height: Int, thumbnailUrl: String?,
    ): Boolean = false

    suspend fun recordUploadedMedia(clientMessageId: String, mediaUrl: String, objectKey: String, sizeBytes: Long): Boolean = true
    suspend fun updateOutboxMediaStage(
        clientMessageId: String,
        uploadStage: DirectChatUploadStage,
        mediaUrl: String? = null,
        mediaThumbnailUrl: String? = null,
        error: String? = null,
    )

    suspend fun updateMessageDeliveryStatusByClientMessageId(
        conversationId: Long,
        clientMessageId: String,
        deliveryStatus: MessageDeliveryStatus,
    )

    suspend fun recordOutgoingMediaFailure(clientMessageId: String, error: String, nextAttemptAt: Long, terminal: Boolean) {}

    suspend fun resetOutgoingMediaRetry(clientMessageId: String) {}

    suspend fun cancelOutgoing(
        conversationId: Long,
        clientMessageId: String,
    ): List<String>

    suspend fun removeTerminalFiles(clientMessageIds: Collection<String>) {}
    suspend fun getTerminalMediaCommandsWithFiles(limit: Int): List<String> = emptyList()
    suspend fun canSubmit(ids: Set<String>): Boolean = true

    suspend fun markOutgoingSent(
        clientMessageId: String,
        serverMessage: me.floow.domain.models.DirectChatMessage,
        now: Long = me.floow.domain.utils.currentTimeMillis(),
    ): me.floow.domain.models.DirectChatMessage? = null

    suspend fun markOutgoingAlbumSent(
        conversationId: Long,
        groupId: String,
        messages: List<DirectChatMessage>,
    ): Boolean = false

    suspend fun getActiveMediaCommands(): List<me.floow.domain.models.DirectChatOutboxCommand> = emptyList()
    fun observeActiveMediaCommands(): kotlinx.coroutines.flow.Flow<List<me.floow.domain.models.DirectChatOutboxCommand>> = kotlinx.coroutines.flow.emptyFlow()
}

fun DirectChatsLocalStore.asMediaOutboxStore(): MediaOutboxStore = object : MediaOutboxStore {
    override suspend fun recordPreparedOutgoingImage(
        clientMessageId: String, path: String, sizeBytes: Long, width: Int, height: Int, thumbnailUrl: String?,
    ): Boolean = this@asMediaOutboxStore.recordPreparedOutgoingImage(clientMessageId, path, sizeBytes, width, height, thumbnailUrl)

    override suspend fun recordUploadedMedia(clientMessageId: String, mediaUrl: String, objectKey: String, sizeBytes: Long): Boolean =
        this@asMediaOutboxStore.recordUploadedMedia(clientMessageId, mediaUrl, objectKey, sizeBytes)
    override suspend fun updateOutboxMediaStage(
        clientMessageId: String,
        uploadStage: DirectChatUploadStage,
        mediaUrl: String?,
        mediaThumbnailUrl: String?,
        error: String?,
    ) {
        this@asMediaOutboxStore.updateOutboxMediaStage(
            clientMessageId = clientMessageId,
            uploadStage = uploadStage,
            mediaUrl = mediaUrl,
            mediaThumbnailUrl = mediaThumbnailUrl,
            error = error,
        )
    }

    override suspend fun updateMessageDeliveryStatusByClientMessageId(
        conversationId: Long,
        clientMessageId: String,
        deliveryStatus: MessageDeliveryStatus,
    ) {
        this@asMediaOutboxStore.updateMessageDeliveryStatusByClientMessageId(
            conversationId = conversationId,
            clientMessageId = clientMessageId,
            deliveryStatus = deliveryStatus,
        )
    }

    override suspend fun recordOutgoingMediaFailure(clientMessageId: String, error: String, nextAttemptAt: Long, terminal: Boolean) {
        this@asMediaOutboxStore.recordOutgoingMediaFailure(clientMessageId, error, nextAttemptAt, terminal)
    }

    override suspend fun resetOutgoingMediaRetry(clientMessageId: String) {
        this@asMediaOutboxStore.resetOutgoingMediaRetry(clientMessageId)
    }

    override suspend fun cancelOutgoing(conversationId: Long, clientMessageId: String): List<String> =
        this@asMediaOutboxStore.cancelOutgoingMediaGroup(conversationId, clientMessageId)

    override suspend fun removeTerminalFiles(clientMessageIds: Collection<String>) {
        if (clientMessageIds.isEmpty()) return
        removeCommittedMediaFiles(createPendingPostFileStorage(), clientMessageIds) { id ->
            this@asMediaOutboxStore.markTerminalMediaFilesRemoved(id)
        }
    }

    override suspend fun getTerminalMediaCommandsWithFiles(limit: Int): List<String> =
        this@asMediaOutboxStore.getTerminalMediaCommandsWithFiles(limit)

    override suspend fun canSubmit(ids: Set<String>): Boolean = ids.all { id ->
        this@asMediaOutboxStore.getOutgoingCommand(id)?.let {
            it.state != me.floow.domain.models.DirectChatOutboxState.CANCELLED &&
                it.state != me.floow.domain.models.DirectChatOutboxState.SENT
        } == true
    }

    override suspend fun markOutgoingSent(clientMessageId: String, serverMessage: DirectChatMessage, now: Long) =
        this@asMediaOutboxStore.markOutgoingSent(clientMessageId, serverMessage, now)

    override suspend fun markOutgoingAlbumSent(conversationId: Long, groupId: String, messages: List<DirectChatMessage>) =
        this@asMediaOutboxStore.markOutgoingAlbumSent(conversationId, groupId, messages, currentTimeMillis())

    override suspend fun getActiveMediaCommands(): List<me.floow.domain.models.DirectChatOutboxCommand> {
        return this@asMediaOutboxStore.getActiveMediaCommands()
    }

    override fun observeActiveMediaCommands(): kotlinx.coroutines.flow.Flow<List<me.floow.domain.models.DirectChatOutboxCommand>> {
        return this@asMediaOutboxStore.observeActiveMediaCommands()
    }
}

internal suspend fun removeCommittedMediaFiles(
    files: me.floow.shared.profile.image.PendingPostFileStorage,
    clientMessageIds: Collection<String>,
    markRemoved: suspend (String) -> Unit,
) {
    for (id in clientMessageIds) {
        try {
            files.deleteCommandFiles(chatOutboxDirectory(id))
            markRemoved(id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep the durable cleanup marker for the next recovery pass.
        }
    }
}

class MediaOutboxEngine(
    private val localStore: MediaOutboxStore,
    private val uploadsApi: UploadsApi,
    private val chatsApi: ChatsApi? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val maxRetries: Int = 3,
    private val retryBackoffBaseMs: Long = 1000L,
    private val authenticationManager: AuthenticationManager? = null,
) {
    constructor(
        directChatsLocalStore: DirectChatsLocalStore,
        uploadsApi: UploadsApi,
        chatsApi: ChatsApi? = null,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
        maxRetries: Int = 3,
        retryBackoffBaseMs: Long = 1000L,
        authenticationManager: AuthenticationManager? = null,
    ) : this(
        localStore = directChatsLocalStore.asMediaOutboxStore(),
        uploadsApi = uploadsApi,
        chatsApi = chatsApi,
        scope = scope,
        dispatcher = dispatcher,
        maxRetries = maxRetries,
        retryBackoffBaseMs = retryBackoffBaseMs,
        authenticationManager = authenticationManager,
    )

    companion object {
        private const val RECENT_TERMINAL_TASKS = 64
        private const val RECENT_CANCELLATIONS = 512
        const val CHUNK_SIZE_BYTES = 256 * 1024 // 256 KB
    }

    private val uploadSemaphore = kotlinx.coroutines.sync.Semaphore(3)
    private val imagePreparation = Semaphore(1)
    private val inFlightTasksMutex = Mutex()
    private val submissionMutex = Mutex()
    private val inFlightTaskIds = mutableSetOf<String>()
    private val runningJobs = MutableStateFlow<Map<String, Job>>(emptyMap())
    private val cancelledTaskIds = MutableStateFlow<Set<String>>(emptySet())
    private val sendingAlbums = MutableStateFlow<Set<String>>(emptySet())
    private val expectedAlbumSizes = MutableStateFlow<Map<String, Int>>(emptyMap())
    fun registerAlbum(groupId: String, size: Int) {
        if (groupId.isNotBlank() && size > 0) expectedAlbumSizes.update { it + (groupId to size) }
    }
    private val _tasks = MutableStateFlow<Map<String, MediaOutboxTask>>(emptyMap())
    val tasks: StateFlow<Map<String, MediaOutboxTask>> = _tasks.asStateFlow()

    private val accountWork = authenticationManager?.let(::AccountWork)

    private fun launchForAccount(block: suspend () -> Unit) {
        val work = accountWork
        val session = work?.currentSession()
        if (work != null && session == null) return
        scope.launch(dispatcher) {
            if (work != null && session != null) work.run(session, block) else block()
        }
    }

    init {
        scope.launch(dispatcher) {
            val work = accountWork
            if (work == null) {
                restoreAndSweep()
                localStore.observeActiveMediaCommands().collect { commands ->
                    restore(commands)
                    sweepTerminalFiles()
                }
            } else {
                work.sessions.collectLatest { session ->
                    if (session != null) work.run(session) {
                        restoreAndSweep()
                        localStore.observeActiveMediaCommands().collect { commands ->
                            work.ensureCurrent()
                            restore(commands)
                            sweepTerminalFiles()
                        }
                    }
                }
            }
        }
    }

    private suspend fun sweepTerminalFiles() {
        val terminal = localStore.getTerminalMediaCommandsWithFiles(limit = 100)
        ensureAccountActive()
        val running = runningJobs.value
        localStore.removeTerminalFiles(terminal.filterNot { it in running })
    }

    private suspend fun restoreAndSweep() {
        sweepTerminalFiles()
        val active = localStore.getActiveMediaCommands()
        ensureAccountActive()
        restore(active)
    }

    suspend fun clearAccount() {
        accountWork?.stop()
        val ids = _tasks.value.keys
        cancelledTaskIds.update { it + ids }
        val jobs = runningJobs.value.values.toList()
        jobs.forEach { it.cancel() }
        jobs.forEach { it.join() }
        _tasks.value = emptyMap()
        expectedAlbumSizes.value = emptyMap()
        sendingAlbums.value = emptySet()
        cancelledTaskIds.update { it.toList().takeLast(RECENT_CANCELLATIONS).toSet() }
    }

    fun resumePendingTasks() {
        launchForAccount { restoreAndSweep() }
    }

    private fun restore(pendingCommands: List<me.floow.domain.models.DirectChatOutboxCommand>) {
        for (cmd in pendingCommands) {
            val path = cmd.localFilePath ?: continue
            val mime = resolveMimeType(path, cmd.mediaMimeType)
            if (_tasks.value.containsKey(cmd.clientMessageId)) continue

            enqueue(
                clientMessageId = cmd.clientMessageId,
                conversationId = cmd.conversationId,
                filePath = path,
                mimeType = mime,
                sizeBytes = cmd.mediaSizeBytes,
                durationMs = cmd.mediaDurationMs,
                width = cmd.mediaWidth,
                height = cmd.mediaHeight,
                waveform = cmd.mediaWaveform?.split(",")?.mapNotNull { it.trim().toIntOrNull() } ?: emptyList(),
                caption = cmd.text,
                groupId = cmd.groupId,
                position = cmd.mediaPosition,
                replyToMessageId = cmd.replyToMessageId,
                thumbnailUrl = cmd.mediaThumbnailUrl,
                remoteMediaUrl = cmd.mediaUrl?.takeIf { !cmd.mediaObjectKey.isNullOrBlank() },
                mediaObjectKey = cmd.mediaObjectKey,
                restoredSent = cmd.uploadStage == DirectChatUploadStage.SENT,
                restoredFailed = cmd.uploadStage == DirectChatUploadStage.FAILED,
                previousAttempts = cmd.attemptCount,
                retryAt = cmd.nextAttemptAt,
            )
        }
    }

    fun enqueue(
        clientMessageId: String,
        conversationId: Long,
        filePath: String,
        mimeType: String,
        sizeBytes: Long = 0L,
        durationMs: Long = 0L,
        width: Int = 0,
        height: Int = 0,
        waveform: List<Int> = emptyList(),
        caption: String? = null,
        groupId: String? = null,
        position: Int = 0,
        replyToMessageId: Long? = null,
        thumbnailUrl: String? = null,
        mediaKind: String? = null,
        remoteMediaUrl: String? = null,
        mediaObjectKey: String? = null,
        restoredSent: Boolean = false,
        restoredFailed: Boolean = false,
        previousAttempts: Int = 0,
        retryAt: Long = 0,
    ) {
        if (authenticationManager?.isSignedIn() == false) return
        if (clientMessageId in cancelledTaskIds.value) return
        if (_tasks.value.containsKey(clientMessageId)) return
        val effectiveMime = resolveMimeType(filePath, mimeType)
        if (!groupId.isNullOrBlank() && expectedAlbumSizes.value[groupId] == null) {
            val encodedSize = groupId.substringAfterLast("_n", "").toIntOrNull()
            if (encodedSize != null && encodedSize in 2..10) registerAlbum(groupId, encodedSize)
        }
        val task = MediaOutboxTask(
            clientMessageId = clientMessageId,
            conversationId = conversationId,
            filePath = filePath,
            mimeType = effectiveMime,
            sizeBytes = sizeBytes,
            durationMs = durationMs,
            width = width,
            height = height,
            waveform = waveform,
            caption = caption,
            groupId = groupId,
            position = position,
            replyToMessageId = replyToMessageId,
            thumbnailUrl = thumbnailUrl,
            mediaKind = mediaKind,
            remoteMediaUrl = remoteMediaUrl,
            mediaObjectKey = mediaObjectKey,
            status = when {
                restoredSent -> MediaOutboxStatus.Sent
                restoredFailed -> MediaOutboxStatus.Failed
                else -> MediaOutboxStatus.Queued
            },
            progress = if (restoredSent) 1f else 0f,
            attemptCount = previousAttempts,
        )
        while (true) {
            if (clientMessageId in cancelledTaskIds.value) return
            val existing = _tasks.value
            if (existing.containsKey(clientMessageId)) return
            if (_tasks.compareAndSet(existing, existing + (clientMessageId to task))) break
        }
        if (clientMessageId in cancelledTaskIds.value) {
            _tasks.update { map -> map[clientMessageId]?.let { map + (clientMessageId to it.copy(status = MediaOutboxStatus.Cancelled)) } ?: map }
            return
        }

        if (!restoredSent && !restoredFailed) launchForAccount {
            delay((retryAt - currentTimeMillis()).coerceAtLeast(0))
            processTask(clientMessageId)
        }
    }

    suspend fun processTask(clientMessageId: String): Boolean =
        accountWork?.run { processTaskInAccount(clientMessageId) } ?: processTaskInAccount(clientMessageId)

    private suspend fun processTaskInAccount(clientMessageId: String): Boolean {
        val canStart = inFlightTasksMutex.withLock {
            val currentTask = _tasks.value[clientMessageId] ?: return false
            if (currentTask.status in setOf(MediaOutboxStatus.Sent, MediaOutboxStatus.Cancelled, MediaOutboxStatus.Confirming)) {
                return false
            }
            if (inFlightTaskIds.contains(clientMessageId)) {
                return false
            }
            inFlightTaskIds.add(clientMessageId)
            true
        }
        if (!canStart) return false

        val job = currentCoroutineContext()[Job]
        if (job != null) runningJobs.update { it + (clientMessageId to job) }

        return try {
            if (_tasks.value[clientMessageId]?.status in setOf(MediaOutboxStatus.Sent, MediaOutboxStatus.Cancelled)) return false
            uploadSemaphore.withPermit {
                executeTaskUpload(clientMessageId)
            }
        } finally {
            runningJobs.update { jobs ->
                if (jobs[clientMessageId] === job) jobs - clientMessageId else jobs
            }
            withContext(NonCancellable) {
                inFlightTasksMutex.withLock {
                    inFlightTaskIds.remove(clientMessageId)
                }
            }
            if (currentCoroutineContext()[Job]?.isActive == true &&
                _tasks.value[clientMessageId]?.status !in setOf(MediaOutboxStatus.Sent, MediaOutboxStatus.Cancelled)
            ) sweepTerminalFiles()
        }
    }

    private suspend fun prepareImage(task: MediaOutboxTask): MediaOutboxTask? {
        return try {
            val prepared = (createLocalMediaPreparer().prepareMedia(task.filePath, MediaUploadPolicy.CHAT_IMAGE)
                as? MediaPreparationResult.Success)?.media ?: return null
            try {
                val files = createPendingPostFileStorage()
                val staged = files.copyFile(chatOutboxDirectory(task.clientMessageId), "ready.jpg", prepared.filePath)
                if (files.getFileSize(staged) != prepared.sizeBytes) return null
                if (!localStore.recordPreparedOutgoingImage(
                        task.clientMessageId, staged, prepared.sizeBytes, prepared.width, prepared.height, prepared.microThumbnail,
                    )
                ) return null
                val result = task.copy(
                    filePath = staged, mimeType = prepared.contentType, sizeBytes = prepared.sizeBytes,
                    width = prepared.width, height = prepared.height, thumbnailUrl = prepared.microThumbnail,
                )
                _tasks.update { tasks ->
                    if (tasks[task.clientMessageId]?.status == MediaOutboxStatus.Cancelled) tasks
                    else tasks + (task.clientMessageId to result)
                }
                deletePreparedTempFile(task.filePath)
                result
            } finally {
                deletePreparedTempFile(prepared.filePath)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun ensureAccountActive() {
        currentCoroutineContext().ensureActive()
        accountWork?.ensureCurrent()
    }

    private suspend fun executeTaskUpload(clientMessageId: String): Boolean {
        val queued = _tasks.value[clientMessageId] ?: return false
        if (authenticationManager?.isSignedIn() == false ||
            queued.status in setOf(MediaOutboxStatus.Sent, MediaOutboxStatus.Cancelled, MediaOutboxStatus.Confirming)
        ) return false
        val currentTask = if (queued.filePath.substringAfterLast('/').startsWith("source_")) {
            val prepared = imagePreparation.withPermit { prepareImage(queued) }
            if (prepared == null) {
                handleFailure(clientMessageId, queued, "Could not prepare the staged photo")
                return false
            }
            prepared
        } else queued

        ensureAccountActive()
        if (_tasks.value[clientMessageId]?.status in setOf(MediaOutboxStatus.Sent, MediaOutboxStatus.Cancelled)) return false
        updateTaskStatus(clientMessageId, MediaOutboxStatus.Uploading, progress = 0.05f)
        localStore.updateOutboxMediaStage(
            clientMessageId = clientMessageId,
            uploadStage = DirectChatUploadStage.UPLOADING,
        )

        val effectiveMime = resolveMimeType(currentTask.filePath, currentTask.mimeType)
        val fileName = currentTask.filePath.substringAfterLast('/').ifBlank { "media_file" }
        val presignKind = currentTask.mediaKind ?: when {
            effectiveMime.startsWith("video") -> "chat_video_circle"
            effectiveMime.startsWith("audio") -> "chat_voice"
            effectiveMime.startsWith("image") -> "chat_image"
            else -> "chat_image"
        }

        val fileReader = me.floow.api.util.PlatformFileReader(currentTask.filePath)
        if (currentTask.sizeBytes <= 0L && !fileReader.exists) {
            handleFailure(clientMessageId, currentTask, "Local media file does not exist or unreadable: ${currentTask.filePath}")
            return false
        }
        val resolvedSizeBytes = fileReader.length.takeIf { fileReader.exists && it > 0L }
            ?: currentTask.sizeBytes.coerceAtLeast(1L)

        val previouslyUploaded = currentTask.remoteMediaUrl != null && currentTask.mediaObjectKey != null
        val presignResult = if (previouslyUploaded) {
            CreateUploadPresignResponse.Success("", currentTask.remoteMediaUrl!!, currentTask.mediaObjectKey!!, 0, 0)
        } else runCatching {
            uploadsApi.createPresign(
                CreateUploadPresignData(
                    fileName = fileName,
                    contentType = effectiveMime,
                    sizeBytes = resolvedSizeBytes,
                    kind = presignKind,
                )
            )
        }.getOrNull()
        ensureAccountActive()
        if (_tasks.value[clientMessageId]?.status in setOf(MediaOutboxStatus.Sent, MediaOutboxStatus.Cancelled)) return false

        val presign = when (presignResult) {
            is CreateUploadPresignResponse.Success -> presignResult
            else -> {
                handleFailure(clientMessageId, currentTask, "Failed to obtain upload presigned URL")
                return false
            }
        }

        updateTaskStatus(clientMessageId, MediaOutboxStatus.Uploading, progress = 0.1f)

        val uploadSuccess = previouslyUploaded || runCatching {
            uploadsApi.uploadFilePath(
                uploadUrl = presign.uploadUrl,
                contentType = effectiveMime,
                filePath = currentTask.filePath,
                onProgress = { progressFraction ->
                    val normalizedProgress = 0.1f + progressFraction * 0.85f
                    updateTaskProgress(clientMessageId, normalizedProgress)
                }
            )
        }.getOrDefault(false)
        ensureAccountActive()
        if (_tasks.value[clientMessageId]?.status in setOf(MediaOutboxStatus.Sent, MediaOutboxStatus.Cancelled)) return false

        if (!uploadSuccess) {
            handleFailure(clientMessageId, currentTask, "Chunked media upload failed")
            return false
        }


        val saved = try {
            localStore.recordUploadedMedia(clientMessageId, presign.fileUrl, presign.objectKey, resolvedSizeBytes)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!saved) {
            handleFailure(clientMessageId, currentTask, "Could not persist uploaded media")
            return false
        }

        _tasks.update { map ->
            val t = map[clientMessageId] ?: return@update map
            map + (clientMessageId to t.copy(
                remoteMediaUrl = presign.fileUrl,
                mediaObjectKey = presign.objectKey,
                sizeBytes = resolvedSizeBytes,
                progress = 0.95f,
            ))
        }

        val api = chatsApi
        if (api == null || currentTask.conversationId <= 0L) {
            handleFailure(clientMessageId, currentTask, "Message acknowledgement transport unavailable")
            return false
        }

        val targetGroupId = currentTask.groupId
        if (targetGroupId.isNullOrBlank()) {
            // Once the server request starts it may commit even if its response is lost.
            if (!claimConfirmation(setOf(clientMessageId))) return false
            val sendResult = runCatching {
                when {
                    currentTask.mimeType.startsWith("video") -> {
                        val safeThumbnailUrl = currentTask.thumbnailUrl?.takeIf { url ->
                            url.startsWith("http://", ignoreCase = true) ||
                                url.startsWith("https://", ignoreCase = true) ||
                                url.startsWith("data:", ignoreCase = true)
                        }
                        api.sendVideoCircleMessage(
                            conversationId = currentTask.conversationId,
                            clientMessageId = clientMessageId,
                            mediaUrl = presign.fileUrl,
                            mediaObjectKey = presign.objectKey,
                            mediaSizeBytes = resolvedSizeBytes.coerceAtLeast(1L),
                            mediaDurationMs = currentTask.durationMs.coerceAtLeast(500L),
                            mediaWidth = if (currentTask.width > 0) currentTask.width else 480,
                            mediaHeight = if (currentTask.height > 0) currentTask.height else 480,
                            thumbnailUrl = safeThumbnailUrl,
                            replyToMessageId = currentTask.replyToMessageId,
                        )
                    }
                    currentTask.mimeType.startsWith("audio") -> {
                        api.sendVoiceMessage(
                            conversationId = currentTask.conversationId,
                            clientMessageId = clientMessageId,
                            mediaUrl = presign.fileUrl,
                            mediaObjectKey = presign.objectKey,
                            mediaSizeBytes = resolvedSizeBytes,
                            mediaDurationMs = currentTask.durationMs,
                            waveform = currentTask.waveform,
                            replyToMessageId = currentTask.replyToMessageId,
                        )
                    }
                    currentTask.mimeType.startsWith("image") -> {
                        api.sendImageMessage(
                            conversationId = currentTask.conversationId,
                            clientMessageId = clientMessageId,
                            mediaUrl = presign.fileUrl,
                            mediaObjectKey = presign.objectKey,
                            mediaSizeBytes = resolvedSizeBytes,
                            mediaWidth = currentTask.width,
                            mediaHeight = currentTask.height,
                            caption = currentTask.caption,
                            groupId = null,
                            position = currentTask.position,
                            replyToMessageId = currentTask.replyToMessageId,
                            thumbnailUrl = currentTask.thumbnailUrl,
                        )
                    }
                    else -> {
                        api.sendMessage(
                            conversationId = currentTask.conversationId,
                            text = currentTask.caption.orEmpty(),
                            clientMessageId = clientMessageId,
                            replyToMessageId = currentTask.replyToMessageId,
                        )
                    }
                }
            }.getOrNull()
            ensureAccountActive()
            if (_tasks.value[clientMessageId]?.status in setOf(MediaOutboxStatus.Sent, MediaOutboxStatus.Cancelled)) return false

            val serverMsg = when (sendResult) {
                is ChatsSendMessageResponse.Success -> sendResult.message.toDirectChatMessage()
                is ChatsSendMessageResponse.Conflict -> sendResult.existingMessage?.toDirectChatMessage()
                else -> null
            }
            if (serverMsg == null || serverMsg.id <= 0L ||
                serverMsg.conversationId != currentTask.conversationId || serverMsg.clientMessageId != clientMessageId
            ) {
                handleFailure(clientMessageId, currentTask, "Invalid media acknowledgement")
                return false
            }
            val persisted = try {
                localStore.markOutgoingSent(clientMessageId, serverMsg)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (persisted == null || persisted.id != serverMsg.id || persisted.conversationId != currentTask.conversationId ||
                persisted.clientMessageId != clientMessageId || persisted.deliveryStatus != MessageDeliveryStatus.SENT
            ) {
                handleFailure(clientMessageId, currentTask, "Media acknowledgement was not persisted")
                return false
            }

            _tasks.update { map ->
                val t = map[clientMessageId] ?: return@update map
                if (t.status != MediaOutboxStatus.Confirming) return@update map
                map + (clientMessageId to t.copy(
                    status = MediaOutboxStatus.Sent,
                    progress = 1.0f,
                    remoteMediaUrl = persisted.media?.url ?: presign.fileUrl,
                    mediaObjectKey = persisted.media?.objectKey ?: presign.objectKey,
                    error = null,
                ))
            }
            localStore.removeTerminalFiles(listOf(clientMessageId))
            pruneFinishedTasks()
            return true
        }

        val albumTasks = _tasks.value.values.filter {
            it.conversationId == currentTask.conversationId && it.groupId == targetGroupId
        }.sortedBy { it.position }
        if (albumTasks.all { it.status == MediaOutboxStatus.Sent }) return true
        val expectedSize = expectedAlbumSizes.value[targetGroupId]
        if (expectedSize == null) {
            handleFailure(clientMessageId, currentTask, "Album size is unavailable; cannot safely send a partial album")
            return false
        }
        if (albumTasks.size != expectedSize || albumTasks.indices.any { albumTasks[it].position != it } ||
            albumTasks.any { it.remoteMediaUrl.isNullOrBlank() || it.mediaObjectKey.isNullOrBlank() ||
                it.status == MediaOutboxStatus.Cancelled || it.status == MediaOutboxStatus.Failed }
        ) return true

        // Only the last upload needs to submit this album. Other albums proceed independently.
        while (true) {
            val sending = sendingAlbums.value
            if (targetGroupId in sending) return true
            if (sendingAlbums.compareAndSet(sending, sending + targetGroupId)) break
        }
        val pendingAlbumIds = albumTasks.filter { it.status != MediaOutboxStatus.Sent }.mapTo(hashSetOf()) { it.clientMessageId }
        try {
            if (targetGroupId !in expectedAlbumSizes.value || !claimConfirmation(pendingAlbumIds)) return false

            val albumItems = albumTasks.map { t ->
                me.floow.domain.api.models.ChatAlbumItemPayload(
                    clientMessageId = t.clientMessageId,
                    mediaUrl = requireNotNull(t.remoteMediaUrl),
                    mediaObjectKey = requireNotNull(t.mediaObjectKey),
                    mediaSizeBytes = t.sizeBytes.coerceAtLeast(1L),
                    mediaWidth = t.width,
                    mediaHeight = t.height,
                    mediaThumbnailUrl = t.thumbnailUrl,
                )
            }

            val caption = albumTasks.firstNotNullOfOrNull { it.caption?.takeIf(String::isNotBlank) }
            val albumResponse = runCatching {
                api.sendAlbumMessage(
                    conversationId = currentTask.conversationId,
                    items = albumItems,
                    caption = caption,
                    replyToMessageId = currentTask.replyToMessageId,
                    idempotencyKey = targetGroupId,
                )
            }.getOrNull()

            ensureAccountActive()
            val serverMessages = when (albumResponse) {
                is me.floow.domain.api.models.ChatsSendAlbumMessageResponse.Success -> albumResponse.messages
                is me.floow.domain.api.models.ChatsSendAlbumMessageResponse.Conflict -> albumResponse.existingMessages
                else -> emptyList()
            }.map { it.toDirectChatMessage() }

            val sent = try {
                localStore.markOutgoingAlbumSent(currentTask.conversationId, targetGroupId, serverMessages)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (!sent) {
                // Retry the group as a whole; release other members still awaiting the same ACK.
                _tasks.update { map -> map.mapValues { (id, task) ->
                    if (id in pendingAlbumIds && task.status == MediaOutboxStatus.Confirming) task.copy(status = MediaOutboxStatus.Uploading) else task
                } }
                handleFailure(clientMessageId, currentTask, "Complete album acknowledgement was not persisted")
                return false
            }

            val albumClientIds = albumTasks.mapTo(hashSetOf()) { it.clientMessageId }
            _tasks.update { map ->
                map.mapValues { (id, task) ->
                    if (id in albumClientIds) task.copy(status = MediaOutboxStatus.Sent, progress = 1f, error = null)
                    else task
                }
            }
            expectedAlbumSizes.update { it - targetGroupId }
            localStore.removeTerminalFiles(albumClientIds)
            pruneFinishedTasks()
            return true
        } finally {
            sendingAlbums.update { it - targetGroupId }
        }
    }

    // Keep a small replay window for UI collectors. Never evict active or retryable work.
    private fun pruneFinishedTasks() {
        _tasks.update { tasks ->
            val finished = tasks.values.filter {
                it.status == MediaOutboxStatus.Sent || it.status == MediaOutboxStatus.Cancelled
            }
            if (finished.size <= RECENT_TERMINAL_TASKS) tasks
            else tasks - finished.dropLast(RECENT_TERMINAL_TASKS).map { it.clientMessageId }.toSet()
        }
    }

    private suspend fun claimConfirmation(ids: Set<String>): Boolean = submissionMutex.withLock {
        if (!localStore.canSubmit(ids)) return@withLock false
        ensureAccountActive()
        while (true) {
            val current = _tasks.value
            if (ids.any { current[it]?.status !in setOf(MediaOutboxStatus.Queued, MediaOutboxStatus.Uploading) }) {
                return@withLock false
            }
            val next = current.mapValues { (id, task) ->
                if (id in ids) task.copy(status = MediaOutboxStatus.Confirming) else task
            }
            if (_tasks.compareAndSet(current, next)) break
        }
        true
    }

    suspend fun cancel(clientMessageId: String, expectedConversationId: Long? = null): Boolean =
        accountWork?.run { cancelInAccount(clientMessageId, expectedConversationId) }
            ?: cancelInAccount(clientMessageId, expectedConversationId)

    private suspend fun cancelInAccount(clientMessageId: String, expectedConversationId: Long?): Boolean {
        val ids = submissionMutex.withLock {
            val task = _tasks.value[clientMessageId]
            val conversationId = expectedConversationId ?: task?.conversationId ?: return false
            if (task != null && task.conversationId != conversationId) return false
            val group = task?.groupId
            val members = if (group == null) listOfNotNull(task) else _tasks.value.values.filter {
                it.conversationId == conversationId && it.groupId == group
            }
            if (members.any { it.status == MediaOutboxStatus.Sent || it.status == MediaOutboxStatus.Confirming }) return false
            // The Room transaction decides success, including WS/server IDs and the entire album.
            val committedIds = localStore.cancelOutgoing(conversationId, clientMessageId)
            if (committedIds.isEmpty()) return false
            cancelledTaskIds.update { old -> (old + committedIds).toList().takeLast(RECENT_CANCELLATIONS).toSet() }
            val set = committedIds.toSet()
            _tasks.update { current ->
                current.mapValues { (id, task) ->
                    if (id in set) task.copy(status = MediaOutboxStatus.Cancelled) else task
                }
            }
            if (group != null) expectedAlbumSizes.update { it - group }
            committedIds
        }
        val jobs = ids.mapNotNull { runningJobs.value[it] }
        jobs.forEach { it.cancel() }
        jobs.forEach { it.join() }
        localStore.removeTerminalFiles(ids)
        pruneFinishedTasks()
        return true
    }

    fun retry(clientMessageId: String) {
        if (clientMessageId in cancelledTaskIds.value || authenticationManager?.isSignedIn() == false) return
        launchForAccount {
            if (!_tasks.value.containsKey(clientMessageId)) {
                val active = localStore.getActiveMediaCommands()
                ensureAccountActive()
                restore(active)
            }
            val task = _tasks.value[clientMessageId] ?: return@launchForAccount
            if (task.status != MediaOutboxStatus.Failed || clientMessageId in cancelledTaskIds.value) return@launchForAccount
            localStore.resetOutgoingMediaRetry(clientMessageId)
            _tasks.update { map ->
                val current = map[clientMessageId] ?: return@update map
                if (current.status != MediaOutboxStatus.Failed) map
                else map + (clientMessageId to current.copy(
                    status = MediaOutboxStatus.Queued, progress = 0f, attemptCount = 0, error = null,
                ))
            }
            processTask(clientMessageId)
        }
    }

    private suspend fun handleFailure(
        clientMessageId: String,
        task: MediaOutboxTask,
        errorMessage: String
    ) {
        if (_tasks.value[clientMessageId]?.status in setOf(MediaOutboxStatus.Sent, MediaOutboxStatus.Cancelled)) return
        val nextAttempt = task.attemptCount + 1
        val hasExceededRetries = nextAttempt >= maxRetries
        val delayMs = retryBackoffBaseMs * (1L shl (nextAttempt - 1).coerceAtMost(5))
        try {
            localStore.recordOutgoingMediaFailure(clientMessageId, errorMessage, currentTimeMillis() + delayMs, hasExceededRetries)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Room is temporarily unavailable; keep the task retryable rather than publishing SENT.
        }

        _tasks.update { map ->
            val t = map[clientMessageId] ?: return@update map
            if (t.status in setOf(MediaOutboxStatus.Sent, MediaOutboxStatus.Cancelled)) return@update map
            map + (clientMessageId to t.copy(
                status = if (hasExceededRetries) MediaOutboxStatus.Failed else MediaOutboxStatus.Queued,
                attemptCount = nextAttempt,
                error = errorMessage,
            ))
        }

        if (!hasExceededRetries) {
            launchForAccount {
                delay(delayMs)
                val current = _tasks.value[clientMessageId]
                if (current != null && current.status == MediaOutboxStatus.Queued) {
                    processTask(clientMessageId)
                }
            }
        }
    }

    private fun updateTaskStatus(clientMessageId: String, status: MediaOutboxStatus, progress: Float) {
        _tasks.update { map ->
            val t = map[clientMessageId] ?: return@update map
            if (t.status == MediaOutboxStatus.Cancelled || t.status == MediaOutboxStatus.Confirming || t.status == MediaOutboxStatus.Sent) return@update map
            map + (clientMessageId to t.copy(status = status, progress = progress))
        }
    }

    private fun updateTaskProgress(clientMessageId: String, progress: Float) {
        _tasks.update { map ->
            val t = map[clientMessageId] ?: return@update map
            if (t.status == MediaOutboxStatus.Cancelled) return@update map
            map + (clientMessageId to t.copy(progress = progress.coerceIn(0f, 1f)))
        }
    }

    private fun resolveMimeType(filePath: String, defaultMime: String? = null): String {
        if (!defaultMime.isNullOrBlank() && !defaultMime.equals("application/octet-stream", ignoreCase = true)) {
            return defaultMime
        }
        val cleanPath = filePath.substringBefore('?').substringBefore('#')
        val ext = cleanPath.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "mp4" -> "video/mp4"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "ogg", "opus" -> "audio/ogg"
            else -> defaultMime?.takeIf(String::isNotBlank) ?: "application/octet-stream"
        }
    }
}

private fun me.floow.domain.api.models.ChatMessageItem.toDirectChatMessage(): me.floow.domain.models.DirectChatMessage {
    return me.floow.domain.models.DirectChatMessage(
        id = id,
        conversationId = conversationId,
        sender = me.floow.domain.models.DirectChatPeer(
            id = sender.id,
            name = sender.name,
            username = sender.username,
            avatarUrl = sender.avatar,
            avatarThumb = sender.avatarThumb,
        ),
        text = text,
        contentType = contentType,
        media = media?.let { m ->
            me.floow.domain.models.DirectChatMessageMedia(
                url = m.url,
                objectKey = m.objectKey,
                mimeType = m.mimeType,
                sizeBytes = m.sizeBytes,
                durationMs = m.durationMs,
                width = m.width,
                height = m.height,
                thumbnailUrl = m.thumbnailUrl,
                waveform = m.waveform,
            )
        },
        clientMessageId = clientMessageId,
        replyToMessageId = replyToMessageId,
        replyToMessageText = replyToMessageText,
		forwardedFrom = forwardedFrom,
		forwardedUserId = forwardedUserId,
        isPinned = isPinned,
        pinnedAt = pinnedAt,
        pinnedByUserId = pinnedByUserId,
        deliveryStatus = me.floow.domain.models.MessageDeliveryStatus.SENT,
        createdAt = createdAt,
        updatedAt = updatedAt,
        groupId = groupId ?: media?.groupId,
        position = if (position > 0) position else (media?.position ?: 0),
    )
}

