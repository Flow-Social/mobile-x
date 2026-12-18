package me.floow.shared.media.outbox

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.async
import me.floow.domain.auth.AuthenticationManager
import kotlinx.coroutines.withTimeoutOrNull
import me.floow.domain.utils.currentTimeMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import me.floow.domain.api.models.CreatePostData
import me.floow.domain.cache.PendingPostMutation
import me.floow.domain.cache.PendingPostMutationState
import me.floow.domain.cache.PendingPostMutationType
import me.floow.domain.cache.PendingPostsLocalStore
import me.floow.domain.cache.PostsLocalStore
import me.floow.domain.data.GetDataResponse
import me.floow.domain.data.UpdateDataResponse
import me.floow.domain.data.repos.PendingPostImageEntry
import me.floow.domain.data.repos.PendingPostImageEntryKind
import me.floow.domain.data.repos.PendingPostImagePayload
import me.floow.domain.data.repos.PendingPostMediaStore
import me.floow.domain.data.repos.PendingPostStagedMedia
import me.floow.domain.data.repos.PostsRepository
import me.floow.domain.data.repos.UploadsRepository
import kotlinx.coroutines.Job
import kotlinx.serialization.json.Json

class PostOutbox(
    private val pendingPostsLocalStore: PendingPostsLocalStore,
    private val postsRepository: PostsRepository,
    private val uploadsRepository: UploadsRepository,
    private val postsLocalStore: PostsLocalStore,
    private val pendingPostMediaStore: PendingPostMediaStore,
    private val authenticationManager: AuthenticationManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val postMutex = Mutex()
    private val postWakeups = Channel<Unit>(Channel.CONFLATED)
    private var activePost: Pair<String, Job>? = null

    var scheduleBackground: (() -> Unit)? = null

    init {
        startPostQueue()
    }

    suspend fun awaitPending(): Boolean {
        if (!authenticationManager.isSignedIn()) return true
        val owner = authenticationManager.getSelfUserIdOrNull() ?: return false
        postWakeups.trySend(Unit)
        return withTimeoutOrNull(90_000L) {
            pendingPostsLocalStore.observeAllPendingForSelf().first { queue ->
                queue.none { command ->
                    command.type != PendingPostMutationType.DELETE &&
                        (command.state != PendingPostMutationState.FAILED || command.retryCount < 6) &&
                        decodeImagePayload(command.imagePayloadJson).ownerId == owner
                }
            }
            true
        } ?: false
    }

    suspend fun stopActive() {
        val job = postMutex.withLock { activePost?.second }
        job?.cancel()
        job?.join()
    }

    suspend fun cancelPost(commandId: String) {
        val job = postMutex.withLock {
            pendingPostsLocalStore.delete(commandId)
            activePost?.takeIf { it.first == commandId }?.second
        }
        job?.cancel()
        job?.join()
        pendingPostMediaStore.deleteStaged(commandId)
        postWakeups.trySend(Unit)
    }

    fun syncPosts() {
        runCatching { scheduleBackground?.invoke() }
        postWakeups.trySend(Unit)
    }

    // A single consumer owns the persisted queue. Changing accounts cancels its current job.
    private fun startPostQueue() {
        val auth = authenticationManager
        val store = pendingPostsLocalStore
        scope.launch {
            auth.authenticationStateFlow.collectLatest {
                if (!auth.isSignedIn()) return@collectLatest
                while (currentCoroutineContext().isActive && auth.isSignedIn()) {
                    try {
                        val ownerId = auth.getSelfUserIdOrNull()
                        if (ownerId.isNullOrBlank()) {
                            postWakeups.receive()
                            continue
                        }
                        processNextPost(store, ownerId)
                    } catch (cancelled: CancellationException) {
                        currentCoroutineContext().ensureActive()
                    } catch (_: Exception) {
                        // Avoid spinning while local storage is unavailable.
                        delay(10_000L)
                    }
                }
            }
        }
    }

    private suspend fun processNextPost(store: PendingPostsLocalStore, ownerId: String) {
        // UPLOADING and SYNCING are eligible here: the previous job has already exited.
        val queue = store.observeAllPendingForSelf().first()
        val next = queue.asSequence()
            .filter { it.type != PendingPostMutationType.DELETE }
            .filter { decodeImagePayload(it.imagePayloadJson).ownerId == ownerId }
            .distinctBy { it.localPostId }
            .filter { it.state != PendingPostMutationState.FAILED || it.retryCount < 6 }
            .minByOrNull { it.nextRetryAt }
        if (next == null) {
            postWakeups.receive()
            return
        }
        val waitMs = next.nextRetryAt - currentTimeMillis()
        if (waitMs > 0) {
            withTimeoutOrNull(waitMs) { postWakeups.receive() }
            return
        }

        supervisorScope {
            val job = postMutex.withLock {
                val command = store.getByCommandId(next.commandId) ?: return@withLock null
                if (command != next) return@withLock null
                async(start = CoroutineStart.LAZY) {
                    try {
                        when (command.type) {
                            PendingPostMutationType.CREATE -> processPostCreate(command, store)
                            PendingPostMutationType.UPDATE -> processPostUpdate(command, store)
                            PendingPostMutationType.DELETE -> Unit
                        }
                    } catch (_: Exception) {
                        currentCoroutineContext().ensureActive()
                        failPost(command, store, "Не удалось синхронизировать публикацию")
                    }
                }.also { activePost = command.commandId to it }
            } ?: return@supervisorScope
            try {
                job.await()
            } finally {
                withContext(NonCancellable) { postMutex.withLock { activePost = null } }
            }
        }
    }

    private suspend fun processPostCreate(command: PendingPostMutation, store: PendingPostsLocalStore) {
        val category = command.category ?: return failPost(command, store, "Missing category")
        submitPost(command, store) { urls ->
            postsRepository.createPost(
                CreatePostData(
                    imageUrls = urls,
                    description = command.description,
                    category = category,
                    idempotencyKey = command.clientMutationId,
                )
            )
        }
    }

    private suspend fun processPostUpdate(command: PendingPostMutation, store: PendingPostsLocalStore) {
        val postId = command.remotePostId ?: return failPost(command, store, "Missing remote post id")
        submitPost(command, store) { urls ->
            postsRepository.updatePost(
                postId = postId,
                description = command.description,
                imageUrls = urls,
                category = command.category,
            )
        }
    }

    private suspend fun submitPost(
        command: PendingPostMutation,
        store: PendingPostsLocalStore,
        send: suspend (List<String>) -> UpdateDataResponse,
    ) {
        val media = pendingPostMediaStore
        val payload = ensureRemotePayload(command, store, uploadsRepository, media)
            ?: return failPost(command, store, "Не удалось загрузить медиа")
        currentCoroutineContext().ensureActive()
        if (payload.ownerId != authenticationManager.getSelfUserIdOrNull()) {
            return failPost(command, store, "Сменился аккаунт")
        }
        val urls = payload.entries.mapNotNull { it.remoteUrl?.takeIf(String::isNotBlank) }
        if (urls.isEmpty() || urls.size != payload.entries.size) {
            return failPost(command, store, "Неполный список изображений")
        }
        store.markState(command.commandId, PendingPostMutationState.SYNCING, currentTimeMillis())
        val response = send(urls)
        currentCoroutineContext().ensureActive()
        when (response) {
            is UpdateDataResponse.Success -> {
                response.post?.let { post ->
                    postsLocalStore.upsertPost(userId = "me", post = post, updatedAt = currentTimeMillis())
                }
                store.delete(command.commandId)
                media.deleteStaged(command.commandId)
            }
            is UpdateDataResponse.Failure -> failPost(command, store, response.message ?: "Не удалось сохранить публикацию")
        }
    }

    private suspend fun ensureRemotePayload(
        command: PendingPostMutation,
        pendingStore: PendingPostsLocalStore,
        uploadsRepository: UploadsRepository,
        mediaStore: PendingPostMediaStore,
    ): PendingPostImagePayload? {
        val currentPayload = decodeImagePayload(command.imagePayloadJson)
        if (currentPayload.entries.none { it.kind == PendingPostImageEntryKind.STAGED }) {
            return currentPayload
        }
        val stagedMedia = decodeStagedMedia(command.stagedMediaJson)
        val stagedById = stagedMedia.associateBy(PendingPostStagedMedia::id)
        val uploadData = currentPayload.entries.mapNotNull { entry ->
            if (entry.kind != PendingPostImageEntryKind.STAGED) return@mapNotNull null
            val media = stagedById[entry.stagedMediaId] ?: return null
            mediaStore.readUploadData(media)
        }
        if (uploadData.size != currentPayload.entries.count { it.kind == PendingPostImageEntryKind.STAGED }) {
            return null
        }
        val now = me.floow.domain.utils.currentTimeMillis()
        pendingStore.markState(command.commandId, PendingPostMutationState.UPLOADING, now)
        val uploadedUrls = when (
            val result = uploadsRepository.uploadImages(
                data = uploadData,
                kind = "post",
                onProgress = null,
            )
        ) {
            is GetDataResponse.Success -> result.data
            is GetDataResponse.Error -> return null
        }
        if (uploadedUrls.size != uploadData.size) return null
        val uploadedIterator = uploadedUrls.iterator()
        val nextPayload = currentPayload.copy(
            entries = currentPayload.entries.map { entry ->
                if (entry.kind == PendingPostImageEntryKind.REMOTE) {
                    entry
                } else {
                    PendingPostImageEntry(
                        kind = PendingPostImageEntryKind.REMOTE,
                        remoteUrl = uploadedIterator.next(),
                    )
                }
            }
        )
        pendingStore.updateUploadedPayload(
            commandId = command.commandId,
            imagePayloadJson = postJson.encodeToString(PendingPostImagePayload.serializer(), nextPayload),
            updatedAt = me.floow.domain.utils.currentTimeMillis(),
        )
        return nextPayload
    }

    private suspend fun failPost(
        command: PendingPostMutation,
        pendingStore: PendingPostsLocalStore,
        error: String,
    ) {
        val now = me.floow.domain.utils.currentTimeMillis()
        val nextRetryAt = now + (10_000L shl command.retryCount.coerceIn(0, 5))
        pendingStore.markFailed(
            commandId = command.commandId,
            error = error,
            retryCount = command.retryCount + 1,
            nextRetryAt = nextRetryAt,
            updatedAt = now,
        )
    }

}

internal val postJson = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }

internal fun decodeImagePayload(payloadJson: String): PendingPostImagePayload {
    return runCatching {
        postJson.decodeFromString(PendingPostImagePayload.serializer(), payloadJson)
    }.getOrDefault(PendingPostImagePayload())
}

internal fun decodeStagedMedia(payloadJson: String): List<PendingPostStagedMedia> {
    return runCatching {
        postJson.decodeFromString(kotlinx.serialization.builtins.ListSerializer(PendingPostStagedMedia.serializer()), payloadJson)
    }.getOrDefault(emptyList())
}

internal fun PendingPostImagePayload.resolveDisplayUrls(
    stagedMedia: List<PendingPostStagedMedia>,
    mediaStore: PendingPostMediaStore,
): List<String> {
    val stagedById = stagedMedia.associateBy(PendingPostStagedMedia::id)
    return entries.mapNotNull { entry ->
        when (entry.kind) {
            PendingPostImageEntryKind.REMOTE -> entry.remoteUrl
            PendingPostImageEntryKind.STAGED -> stagedById[entry.stagedMediaId]?.let(mediaStore::previewUri)
        }
    }
}

internal fun List<PendingPostMutation>.forPostOwner(
    ownerId: String,
): List<PendingPostMutation> = mapNotNull { command ->
    if (command.state == PendingPostMutationState.DONE || command.state == PendingPostMutationState.CANCELED) {
        return@mapNotNull null
    }
    when (decodeImagePayload(command.imagePayloadJson).ownerId) {
        ownerId -> command
        null -> command.copy(state = PendingPostMutationState.FAILED, lastError = "Подтвердите повторную отправку")
        else -> null
    }
}
