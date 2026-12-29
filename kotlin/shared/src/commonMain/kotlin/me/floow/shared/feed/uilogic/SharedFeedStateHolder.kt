package me.floow.shared.feed.uilogic

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.floow.domain.auth.AccountWork
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.cache.FeedStackSnapshot
import me.floow.domain.cache.FeedStackSnapshotItem
import me.floow.domain.cache.FeedStackSnapshotLocalStore
import me.floow.domain.cache.FeedStackUndo
import me.floow.domain.cache.FeedSyncCommandType
import me.floow.domain.cache.FeedSyncLocalStore
import me.floow.domain.cache.PostsCacheKeys
import me.floow.domain.cache.PostsLocalStore
import me.floow.domain.cache.ProfileLocalStore
import me.floow.domain.data.GetDataError
import me.floow.domain.data.GetDataResponse
import me.floow.domain.data.UpdateDataResponse
import me.floow.domain.data.repos.CategoryCatalogRepository
import me.floow.domain.data.repos.FeedRepository
import me.floow.domain.data.repos.PostsRepository
import me.floow.domain.data.repos.UserProfileRepository
import me.floow.domain.models.FeedPost
import me.floow.domain.models.Post
import me.floow.domain.models.PostAuthor
import me.floow.domain.models.PostContent
import me.floow.domain.models.UserProfile
import me.floow.domain.network.NetworkMonitor
import me.floow.domain.utils.Logger
import me.floow.domain.utils.TelemetryOperation
import me.floow.domain.utils.currentTimeMillis
import me.floow.domain.utils.logLoadTiming
import me.floow.domain.values.ProfileName
import me.floow.domain.values.ProfileUsername
import me.floow.domain.values.util.RawValueObjectCreate
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

private data class FeedHolderVmState(
    val isLoading: Boolean = false,
    val isError: Boolean = false,
    val isNoMorePosts: Boolean = false,
    val isLoadingNext: Boolean = false,
    val isRecordingSwipe: Boolean = false,
    val noMoreForNow: Boolean = false,
    val items: List<SharedFeedItem> = emptyList(),
    val userProfile: UserProfile = UserProfile(),
    val recommendationReason: String? = null,
    val lastSwipeInfo: String? = null,
    val lastUndoSwipe: LastUndoSwipe? = null,
)

private data class LastUndoSwipe(
    val item: SharedFeedItem,
    val isLiked: Boolean,
    val clientActionId: String,
)

class SharedFeedStateHolder(
    private val logger: Logger,
    private val feedRepository: FeedRepository,
    private val categoryCatalogRepository: CategoryCatalogRepository,
    private val postsRepository: PostsRepository,
    private val userProfileRepository: UserProfileRepository,
    private val profileLocalStore: ProfileLocalStore,
    private val postsLocalStore: PostsLocalStore,
    private val feedStackSnapshotLocalStore: FeedStackSnapshotLocalStore,
    private val authenticationManager: AuthenticationManager,
    private val feedSyncLocalStore: FeedSyncLocalStore,
    private val networkMonitor: NetworkMonitor? = null,
    private val accountWork: AccountWork,
    scope: CoroutineScope = CoroutineScope(Dispatchers.Main.immediate),
) : SharedFeedOwner {
    private companion object {
        private const val MAX_SHOWN_SYNC_AGE_MS = 14L * 24 * 60 * 60 * 1000
        private const val TARGET_STACK_SIZE = 4
        private const val SEEN_POST_IDS_LIMIT = 1_200
        private const val EXCLUDED_POST_IDS_LIMIT = 400
        private const val LOAD_MAX_ATTEMPTS_PER_CYCLE = 4
        private const val MAX_CONSECUTIVE_EMPTY_BATCHES = 2
        private const val SYNC_BACKOFF_BASE_MS = 2_000L
        private const val SYNC_BACKOFF_MAX_MS = 5 * 60 * 1000L
        private const val FEED_STACK_CACHE_TTL_MS = 60_000L
        private val NO_PROGRESS_BACKOFF_STEPS_MS = longArrayOf(
            3_000L,
            10_000L,
            30_000L,
            60_000L,
        )
    }

    private val ownerJob = SupervisorJob(scope.coroutineContext[Job])
    private val ownerScope = CoroutineScope(scope.coroutineContext + ownerJob)

    private val vmState = MutableStateFlow(FeedHolderVmState())
    private val mutableUiEffects = MutableSharedFlow<SharedFeedUiEffect>(extraBufferCapacity = 8)
    private val loadMutex = Mutex()
    private val feedStateMutex = Mutex()
    private val excludedPostIds = LinkedHashSet<String>()
    private val seenPostIds = LinkedHashSet<String>()
    private val shownImpressions = LinkedHashSet<String>()
    private val writingImpressions = HashSet<String>()

    private var activeSession: AccountWork.Session? = null
    private var activeUserId: String? = null
    private var activeSyncQueueKey: String? = null
    private var syncJob: Job? = null
    private var syncRetryJob: Job? = null
    private var noMoreFlagResetJob: Job? = null
    private var noMorePollingJob: Job? = null
    private var backgroundStackFillJob: Job? = null
    private var visibilityJob: Job? = null
    private var feedLoadJob: Job? = null
    private var isFeedScreenActive: Boolean = false
    private var noProgressCycles: Int = 0
    private var noMoreCooldownUntilMs: Long = 0L
    private var nextEntryId: Long = 0L
    private var feedStackCacheVersion: Long = 0L
    private var restoredFeedStack = false

    override val uiEffects: SharedFlow<SharedFeedUiEffect> = mutableUiEffects.asSharedFlow()

    override val state: StateFlow<SharedFeedScreenState> = vmState
        .map { current ->
            when {
                current.isLoading && current.items.isEmpty() -> SharedFeedScreenState.Loading
                current.isNoMorePosts && current.items.isEmpty() -> SharedFeedScreenState.NoMorePosts
                current.isError && current.items.isEmpty() -> SharedFeedScreenState.Error
                current.items.isEmpty() -> SharedFeedScreenState.Loading
                else -> SharedFeedScreenState.Success(
                    feedItems = current.items,
                    userProfile = current.userProfile,
                    recommendationReason = current.recommendationReason,
                    lastSwipeInfo = current.lastSwipeInfo,
                    isLoadingNext = current.isLoadingNext,
                    isRecordingSwipe = current.isRecordingSwipe,
                    canUndo = current.lastUndoSwipe != null,
                    noMoreForNow = current.noMoreForNow,
                    lastAnalysisResult = current.userProfile.analysisHistory.lastOrNull(),
                )
            }
        }
        .stateIn(ownerScope, SharingStarted.Eagerly, SharedFeedScreenState.Loading)

    val canUndo: StateFlow<Boolean> = vmState
        .map { it.lastUndoSwipe != null }
        .stateIn(ownerScope, SharingStarted.Eagerly, false)

    init {
        updateAccount(accountWork.currentSession())
        ownerScope.launch {
            accountWork.sessions.collect { updateAccount(it) }
        }
    }

    override fun onFeedScreenVisible() {
        if (isFeedScreenActive) return
        isFeedScreenActive = true
        visibilityJob = networkMonitor?.let { monitor ->
            ownerScope.launch {
                monitor.isOnline.filter { it }.collect {
                    triggerSync()
                    val state = vmState.value
                    if (state.isError || state.items.size < TARGET_STACK_SIZE) loadData()
                }
            }
        }
        val current = vmState.value
        if (current.isNoMorePosts || current.noMoreForNow || inNoMoreCooldown()) {
            resetNoProgressState()
            triggerSync()
        } else {
            syncNoMoreForNowFlag()
        }
        loadData()
    }

    override fun onFeedScreenHidden() {
        isFeedScreenActive = false
        stopNoMorePolling()
        visibilityJob?.cancel()
        visibilityJob = null
        feedLoadJob?.cancel()
        feedLoadJob = null
        backgroundStackFillJob?.cancel()
        backgroundStackFillJob = null
        vmState.update { it.copy(isLoading = false, isLoadingNext = false) }
    }

    fun dispose() {
        onFeedScreenHidden()
        ownerJob.cancel()
    }

    override fun refreshFeed() {
        if (currentAccount() == null) return
        resetNoProgressState()
        stopNoMorePolling()
        triggerSync()
        vmState.update { it.copy(isNoMorePosts = false, isError = false, noMoreForNow = false) }
        loadData()
    }

    private fun startNoMorePolling() {
        if (!isFeedScreenActive || noMorePollingJob?.isActive == true) return
        noMorePollingJob = launchForAccount {
            var delayMs = 30_000L
            while (isFeedScreenActive && vmState.value.isNoMorePosts && vmState.value.items.isEmpty()) {
                delay(delayMs)
                delayMs = (delayMs * 2).coerceAtMost(300_000L)
                if (!isFeedScreenActive || !vmState.value.isNoMorePosts) break
                if (networkMonitor?.isOnline?.value == false) continue
                val syncQueueKey = activeSyncQueueKey
                val hasPending = syncQueueKey != null && accountResult { feedSyncLocalStore.pendingCount(syncQueueKey) } > 0
                if (hasPending) {
                    triggerSync()
                }
                val result = accountResult { feedRepository.getNextPosts(TARGET_STACK_SIZE) }
                if (result is GetDataResponse.Success) {
                    var anyAppended = false
                    for (feedPost in result.data) {
                        if (tryAppendFeedItem(feedPost)) {
                            anyAppended = true
                        }
                    }
                    if (anyAppended) {
                        stopNoMorePolling()
                        fillRemainingStackInBackground(
                            operation = TelemetryOperation.FeedInitialLoad,
                            startedAtMs = currentTimeMillis(),
                        )
                        break
                    }
                }
            }
        }
    }

    private fun stopNoMorePolling() {
        noMorePollingJob?.cancel()
        noMorePollingJob = null
    }

    private fun rememberSeenPost(postId: String) {
        addPostIdWithLimit(seenPostIds, postId, SEEN_POST_IDS_LIMIT)
    }

    private fun rememberExcludedPost(postId: String) {
        addPostIdWithLimit(excludedPostIds, postId, EXCLUDED_POST_IDS_LIMIT)
    }

    private fun addPostIdWithLimit(target: LinkedHashSet<String>, postId: String, limit: Int) {
        target.remove(postId)
        target.add(postId)
        while (target.size > limit) {
            target.remove(target.first())
        }
    }

    private fun currentAccount(): AccountWork.Session? =
        activeSession?.takeIf { activeUserId != null && it == accountWork.currentSession() }

    private fun updateAccount(session: AccountWork.Session?) {
        if (session != accountWork.currentSession() || activeSession == session) return
        val userId = session?.let { authenticationManager.getSelfUserIdOrNull()?.takeIf(String::isNotBlank) }
        if (session != accountWork.currentSession()) return
        activeSession = session
        activeUserId = userId
        activeSyncQueueKey = userId?.let(PostsCacheKeys::feedSyncQueueUserId)
        syncJob?.cancel()
        syncJob = null
        syncRetryJob?.cancel()
        syncRetryJob = null
        feedLoadJob?.cancel()
        feedLoadJob = null
        backgroundStackFillJob?.cancel()
        backgroundStackFillJob = null
        stopNoMorePolling()
        noMoreFlagResetJob?.cancel()
        excludedPostIds.clear()
        seenPostIds.clear()
        shownImpressions.clear()
        writingImpressions.clear()
        restoredFeedStack = false
        noProgressCycles = 0
        noMoreCooldownUntilMs = 0L
        feedStackCacheVersion++
        // Do not recycle entry IDs: a departing drag/dwell callback must not identify a new card.
        vmState.value = FeedHolderVmState()
        triggerSync()
        if (isFeedScreenActive) loadData()
    }

    private fun launchForAccount(
        start: CoroutineStart = CoroutineStart.DEFAULT,
        block: suspend () -> Unit,
    ): Job? {
        val session = currentAccount() ?: return null
        return ownerScope.launch(start = start) { accountWork.run(session, block) }
    }

    private suspend fun <T> accountResult(block: suspend () -> T): T =
        block().also { accountWork.ensureCurrent() }

    private fun setLoadingNext(isLoadingNext: Boolean) {
        vmState.update { current ->
            if (current.isLoadingNext == isLoadingNext) current else current.copy(isLoadingNext = isLoadingNext)
        }
    }

    private fun triggerSync() {
        val syncQueueKey = activeSyncQueueKey ?: return
        if (syncJob?.isActive == true) return
        syncJob = launchForAccount {
            try {
                processSyncQueue(syncQueueKey)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                accountWork.ensureCurrent()
                logger.d("SharedFeedStateHolder", "Feed outbox unavailable: ${error.message}")
                // A failed ACK leaves the same durable command for retry. Do not
                // clear the pending indicator or spin against a failing Room.
                val previous = syncJob
                syncRetryJob?.cancel()
                syncRetryJob = launchForAccount {
                    delay(SYNC_BACKOFF_BASE_MS)
                    previous?.join()
                    accountWork.ensureCurrent()
                    triggerSync()
                }
            }
        }
    }

    private suspend fun processSyncQueue(syncQueueKey: String) {
        refreshSyncIndicator(syncQueueKey)
        while (activeSyncQueueKey == syncQueueKey) {
            val nowMs = currentTimeMillis()
            val command = accountResult { feedSyncLocalStore.peekNext(syncQueueKey, nowMs) } ?: break
            if (activeSyncQueueKey != syncQueueKey) return
            val result = when (command.type) {
                FeedSyncCommandType.SWIPE -> feedRepository.recordSwipe(
                    postId = command.postId,
                    isLiked = command.isLiked == true,
                    clientActionId = command.clientActionId,
                )
                FeedSyncCommandType.UNDO -> feedRepository.undoSwipe(command.postId, command.clientActionId)
                FeedSyncCommandType.SHOWN -> command.clientActionId?.let { feedRepository.markShown(it, command.createdAt.takeIf { at -> at > 0L }) } ?: UpdateDataResponse.Failure(me.floow.domain.data.FailureError.SwipeRejected)
            }

            accountWork.ensureCurrent()
            val rejected = result is UpdateDataResponse.Failure &&
                result.failureError == me.floow.domain.data.FailureError.SwipeRejected
            if (result is UpdateDataResponse.Success || rejected || (command.type == FeedSyncCommandType.SHOWN && command.createdAt > 0L &&
                    nowMs - command.createdAt > MAX_SHOWN_SYNC_AGE_MS)) {
                if (command.type == FeedSyncCommandType.SHOWN) {
                    accountResult { feedSyncLocalStore.remove(command.id) }
                } else {
                    val ownerId = activeUserId ?: return
                    feedStateMutex.withLock {
                        accountWork.ensureCurrent()
                        accountResult { feedSyncLocalStore.completeGesture(ownerId, command, rejected) }
                        val actionId = command.clientActionId
                        if (actionId != null && (rejected || command.type == FeedSyncCommandType.UNDO)) {
                            val current = vmState.value
                            val items = if (rejected) current.items.filterNot { it.restoredByActionId == actionId }
                            else current.items.map { if (it.restoredByActionId == actionId) it.copy(restoredByActionId = null) else it }
                            val undo = current.lastUndoSwipe?.takeUnless { rejected && it.clientActionId == actionId }
                            if (items != current.items || undo != current.lastUndoSwipe) {
                                vmState.value = current.copy(
                                    items = items, lastUndoSwipe = undo,
                                    recommendationReason = items.firstOrNull()?.recommendationReason,
                                )
                                persistCurrentFeedStack()
                            }
                        }
                    }
                    if (rejected) {
                        mutableUiEffects.tryEmit(SharedFeedUiEffect.SwipeRejected)
                        resetNoProgressState()
                        loadData()
                    }
                }
            } else {
                val nextAttempt = command.attempts + 1
                accountResult {
                    feedSyncLocalStore.incrementAttempts(
                        id = command.id,
                        nextAttemptAt = currentTimeMillis() + computeRetryDelayMs(nextAttempt),
                    )
                }
            }
        }
        if (activeSyncQueueKey != syncQueueKey) return
        refreshSyncIndicator(syncQueueKey)
        scheduleSyncRetryIfNeeded(syncQueueKey, syncJob)
    }

    override fun onCardShown(entryId: Long) {
        if (!isFeedScreenActive) return
        val session = currentAccount() ?: return
        val syncQueueKey = activeSyncQueueKey ?: return
        val item = vmState.value.items.firstOrNull()?.takeIf { it.entryId == entryId } ?: return
        val id = item.impressionId ?: return
        if (id in shownImpressions || !writingImpressions.add(id)) return
        val shownAt = currentTimeMillis()
        launchForAccount(start = CoroutineStart.UNDISPATCHED) {
            try {
                // This was already confirmed by the deck. A later hide, swipe or
                // recomposition must neither erase that fact nor timestamp it again.
                var retryDelayMs = SYNC_BACKOFF_BASE_MS
                while (currentTimeMillis() - shownAt < MAX_SHOWN_SYNC_AGE_MS) {
                    try {
                        feedStateMutex.withLock {
                            accountWork.ensureCurrent()
                            accountResult { feedSyncLocalStore.enqueueShown(syncQueueKey, item.post.id, id, shownAt) }
                            addPostIdWithLimit(shownImpressions, id, SEEN_POST_IDS_LIMIT)
                            vmState.update { it.copy(isRecordingSwipe = true) }
                        }
                        triggerSync()
                        return@launchForAccount
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        accountWork.ensureCurrent()
                        if (retryDelayMs == SYNC_BACKOFF_BASE_MS) {
                            logger.d("SharedFeedStateHolder", "Feed exposure was not saved; will retry: ${error.message}")
                        }
                        delay(retryDelayMs)
                        retryDelayMs = (retryDelayMs * 2).coerceAtMost(SYNC_BACKOFF_MAX_MS)
                    }
                }
            } finally {
                if (currentAccount() == session) writingImpressions.remove(id)
            }
        }
    }

    private suspend fun refreshSyncIndicator(syncQueueKey: String) {
        feedStateMutex.withLock {
            accountWork.ensureCurrent()
            val hasPending = accountResult { feedSyncLocalStore.pendingCount(syncQueueKey) } > 0
            vmState.update { current ->
                if (current.isRecordingSwipe == hasPending) current else current.copy(isRecordingSwipe = hasPending)
            }
        }
    }

    private fun scheduleSyncRetryIfNeeded(syncQueueKey: String, previousSync: Job?) {
        syncRetryJob?.cancel()
        syncRetryJob = launchForAccount {
            previousSync?.join()
            accountWork.ensureCurrent()
            val pending = accountResult { feedSyncLocalStore.pendingCount(syncQueueKey) }
            if (pending <= 0) return@launchForAccount
            val nextAttemptAt = accountResult { feedSyncLocalStore.nextAttemptAt(syncQueueKey) } ?: return@launchForAccount
            val delayMs = (nextAttemptAt - currentTimeMillis()).coerceAtLeast(0L)
            if (delayMs > 0) delay(delayMs)
            accountWork.ensureCurrent()
            if (activeSyncQueueKey == syncQueueKey) triggerSync()
        }
    }

    private fun computeRetryDelayMs(attempt: Int): Long {
        val exponent = (attempt - 1).coerceIn(0, 10)
        val multiplier = 1L shl exponent
        return (SYNC_BACKOFF_BASE_MS * multiplier).coerceAtMost(SYNC_BACKOFF_MAX_MS)
    }

    private fun currentFeedStackCacheUserId(): String? {
        return activeUserId?.let(PostsCacheKeys::feedStackUserId)
    }

    private suspend fun restoreCachedFeedStackIfNeeded(): Boolean = feedStateMutex.withLock {
        if (restoredFeedStack || vmState.value.items.isNotEmpty()) return@withLock false
        val cacheUserId = currentFeedStackCacheUserId() ?: return@withLock false
        accountWork.ensureCurrent()
        val snapshot = accountResult { feedStackSnapshotLocalStore.getSnapshot(cacheUserId) }
        val updatedAt = if (snapshot == null) null else accountResult { feedStackSnapshotLocalStore.getLastUpdatedAt(cacheUserId) }
        activeSyncQueueKey?.let { queue ->
            accountResult { feedSyncLocalStore.pendingSwipePostIds(queue, EXCLUDED_POST_IDS_LIMIT) }
                .asReversed().forEach(::rememberExcludedPost)
        }
        restoredFeedStack = true
        if (snapshot == null) return@withLock false
        val restoredItems = snapshot.items.map { it.toSharedFeedItem(nextEntryId++) }
        val undo = snapshot.lastUndo?.let {
            LastUndoSwipe(it.item.toSharedFeedItem(nextEntryId++), it.isLiked, it.clientActionId)
        }
        undo?.let { rememberExcludedPost(it.item.post.id) }
        restoredItems.forEach { rememberSeenPost(it.post.id) }
        resetNoProgressState()
        vmState.update { current ->
            current.copy(
                items = restoredItems,
                lastUndoSwipe = undo,
                recommendationReason = restoredItems.firstOrNull()?.recommendationReason,
                isLoading = false,
                isError = false,
                isNoMorePosts = false,
                isLoadingNext = false,
            )
        }
        return@withLock updatedAt == null || updatedAt <= 0L || currentTimeMillis() - updatedAt > FEED_STACK_CACHE_TTL_MS
    }

    /** Cache-only updates share the same writer order as atomic gestures. */
    private fun persistCurrentFeedStack() {
        val cacheUserId = currentFeedStackCacheUserId() ?: return
        val capturedSnapshot = vmState.value.toFeedStackSnapshot()
        val capturedVersion = ++feedStackCacheVersion
        launchForAccount {
            feedStateMutex.withLock {
                accountWork.ensureCurrent()
                if (capturedVersion != feedStackCacheVersion) return@launchForAccount
                try {
                    accountResult {
                        if (capturedSnapshot.items.isEmpty() && capturedSnapshot.lastUndo == null) {
                            feedStackSnapshotLocalStore.clearUser(cacheUserId)
                        } else {
                            feedStackSnapshotLocalStore.replaceSnapshot(cacheUserId, capturedSnapshot, currentTimeMillis())
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    accountWork.ensureCurrent()
                    logger.d("SharedFeedStateHolder", "Feed cache was not saved: ${error.message}")
                }
            }
        }
    }

    private fun inNoMoreCooldown(nowMs: Long = currentTimeMillis()): Boolean {
        return nowMs < noMoreCooldownUntilMs
    }

    private fun syncNoMoreForNowFlag(nowMs: Long = currentTimeMillis()) {
        val shouldShow = inNoMoreCooldown(nowMs)
        vmState.update { current ->
            if (current.noMoreForNow == shouldShow) current else current.copy(noMoreForNow = shouldShow)
        }
    }

    private fun resetNoProgressState() {
        noProgressCycles = 0
        noMoreCooldownUntilMs = 0L
        noMoreFlagResetJob?.cancel()
        vmState.update { current ->
            if (!current.noMoreForNow) current else current.copy(noMoreForNow = false)
        }
    }

    private fun markNoProgressCycle() {
        val nextCycle = (noProgressCycles + 1).coerceAtMost(NO_PROGRESS_BACKOFF_STEPS_MS.size)
        noProgressCycles = nextCycle
        val delayMs = NO_PROGRESS_BACKOFF_STEPS_MS[nextCycle - 1]
        noMoreCooldownUntilMs = currentTimeMillis() + delayMs
        vmState.update { current ->
            if (current.noMoreForNow) current else current.copy(noMoreForNow = true)
        }
        scheduleNoMoreFlagReset(delayMs)
    }

    private fun scheduleNoMoreFlagReset(delayMs: Long) {
        noMoreFlagResetJob?.cancel()
        noMoreFlagResetJob = launchForAccount {
            if (delayMs > 0) delay(delayMs)
            accountWork.ensureCurrent()
            syncNoMoreForNowFlag()
        }
    }

    override fun loadData() {
        if (!isFeedScreenActive || currentAccount() == null) return
        syncNoMoreForNowFlag()
        if (feedLoadJob?.isActive == true || vmState.value.isLoading) return
        if (inNoMoreCooldown()) return

        feedLoadJob = launchForAccount {
            try {
                val wasStale = restoreCachedFeedStackIfNeeded()
                val currentSize = vmState.value.items.size
                if (currentSize > 0) {
                    if (wasStale || currentSize < TARGET_STACK_SIZE) {
                        softRevalidateStack(refreshStaleTail = wasStale)
                    }
                    return@launchForAccount
                }

                vmState.update {
                    it.copy(
                        isLoading = true,
                        isError = false,
                        isNoMorePosts = false,
                        isLoadingNext = true,
                    )
                }

                val startedAt = currentTimeMillis()
                launchForAccount {
                    try {
                        categoryCatalogRepository.refresh(force = false)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        logger.d("SharedFeedStateHolder.loadData", "Background categories refresh failed: ${error.message}")
                    }
                }
                loadBatch(TARGET_STACK_SIZE)
                if (vmState.value.items.isNotEmpty()) {
                    vmState.update { it.copy(isLoading = false, isLoadingNext = false) }
                    return@launchForAccount
                }

                logger.logLoadTiming(
                    tag = "SharedFeedStateHolder.loadData",
                    operation = TelemetryOperation.FeedInitialLoad,
                    startedAtMs = startedAt,
                    extras = "items=${vmState.value.items.size}",
                )
                vmState.update { it.copy(isLoading = false, isLoadingNext = false) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                accountWork.ensureCurrent()
                logger.d("SharedFeedStateHolder.loadData", "Feed load failed: ${error.message}")
                vmState.update { it.copy(isLoading = false, isLoadingNext = false, isError = it.items.isEmpty()) }
            }
        }
    }

    private suspend fun softRevalidateStack(refreshStaleTail: Boolean = false) {
        if (inNoMoreCooldown()) {
            syncNoMoreForNowFlag()
            return
        }
        val currentSize = vmState.value.items.size
        if (!refreshStaleTail && currentSize >= TARGET_STACK_SIZE) return
        fillRemainingStackInBackground(
            operation = TelemetryOperation.FeedSoftRevalidate,
            startedAtMs = currentTimeMillis(),
            refreshStaleTail = refreshStaleTail,
        )
    }

    private fun fillRemainingStackInBackground(
        operation: TelemetryOperation,
        startedAtMs: Long,
        refreshStaleTail: Boolean = false,
    ) {
        backgroundStackFillJob?.cancel()
        backgroundStackFillJob = launchForAccount {
            if (refreshStaleTail && vmState.value.items.isNotEmpty()) {
                val needed = (TARGET_STACK_SIZE - 1).coerceAtLeast(1)
                when (val result = accountResult { feedRepository.getNextPosts(needed) }) {
                    is GetDataResponse.Success -> {
                        val freshPosts = result.data
                        feedStateMutex.withLock {
                            accountWork.ensureCurrent()
                            val currentItems = vmState.value.items
                            val activeItem = currentItems.firstOrNull()
                            if (activeItem != null && freshPosts.isNotEmpty()) {
                                val newTail = mutableListOf<SharedFeedItem>()
                                for (feedPost in freshPosts) {
                                    val postId = feedPost.post.id
                                    if (postId == activeItem.post.id || postId in excludedPostIds || postId in seenPostIds) {
                                        continue
                                    }
                                    rememberSeenPost(postId)
                                    newTail.add(
                                        SharedFeedItem(
                                            entryId = nextEntryId++,
                                            post = feedPost.post,
                                            recommendationReason = mapReason(feedPost.reason),
                                            impressionId = feedPost.impressionId,
                                        )
                                    )
                                    if (newTail.size >= TARGET_STACK_SIZE - 1) break
                                }
                                if (newTail.isNotEmpty()) {
                                    vmState.update { current ->
                                        val curActive = current.items.firstOrNull()
                                        if (curActive != null) {
                                            current.copy(
                                                items = listOf(curActive) + newTail
                                            )
                                        } else {
                                            current
                                        }
                                    }
                                    persistCurrentFeedStack()
                                }
                            }
                        }
                    }
                    is GetDataResponse.Error -> {
                        // Offline or network error: retain existing cached items in tail
                    }
                }
            }

            val requested = (TARGET_STACK_SIZE - vmState.value.items.size).coerceAtLeast(0)
            if (requested > 0) {
                loadBatch(requested)
            }
            logger.logLoadTiming(
                tag = "SharedFeedStateHolder.loadData",
                operation = operation,
                startedAtMs = startedAtMs,
                extras = "requested=$requested size=${vmState.value.items.size}",
            )
        }
    }

    private suspend fun loadBatch(requested: Int) {
        if (requested <= 0) return
        loadMutex.withLock {
            accountWork.ensureCurrent()
            when {
                !isFeedScreenActive -> {
                    setLoadingNext(false)
                    return
                }
                vmState.value.items.size >= TARGET_STACK_SIZE -> return
                inNoMoreCooldown() -> {
                    syncNoMoreForNowFlag()
                    setLoadingNext(false)
                    return
                }
            }

            setLoadingNext(true)
            var attempts = 0
            var noProgress = 0
            while (attempts < LOAD_MAX_ATTEMPTS_PER_CYCLE && vmState.value.items.size < TARGET_STACK_SIZE) {
                attempts++
                val toFetch = (TARGET_STACK_SIZE - vmState.value.items.size).coerceAtLeast(1)
                when (val result = accountResult { feedRepository.getNextPosts(toFetch) }) {
                    is GetDataResponse.Success -> {
                        var anyAppended = false
                        for (feedPost in result.data) {
                            if (tryAppendFeedItem(feedPost)) {
                                anyAppended = true
                            }
                            if (vmState.value.items.size >= TARGET_STACK_SIZE) break
                        }
                        if (anyAppended && vmState.value.items.size >= TARGET_STACK_SIZE) {
                            setLoadingNext(false)
                            return
                        }
                        noProgress = if (anyAppended) 0 else noProgress + 1
                        if (noProgress >= MAX_CONSECUTIVE_EMPTY_BATCHES) break
                    }
                    is GetDataResponse.Error -> {
                        if (handleInitialLoadError(result.error)) return
                        break
                    }
                }
            }

            if (vmState.value.items.size < TARGET_STACK_SIZE) {
                val syncQueueKey = activeSyncQueueKey
                val hasPendingSwipes = syncQueueKey != null && accountResult { feedSyncLocalStore.pendingCount(syncQueueKey) } > 0
                if (hasPendingSwipes) {
                    triggerSync()
                    markNoProgressCycle()
                    setLoadingNext(false)
                    return
                }

                markNoProgressCycle()
                if (vmState.value.items.isEmpty()) {
                    vmState.update { current -> current.copy(isError = false, isNoMorePosts = true) }
                    startNoMorePolling()
                }
            }
            setLoadingNext(false)
        }
    }

    private suspend fun loadOneMore() {
        loadBatch(1)
    }

    private suspend fun tryAppendFeedItem(feedPost: FeedPost): Boolean = feedStateMutex.withLock {
        accountWork.ensureCurrent()
        val postId = feedPost.post.id
        val alreadyInStack = vmState.value.items.any { it.post.id == postId }
        if (postId in excludedPostIds || postId in seenPostIds || alreadyInStack) return@withLock false

        val reason = mapReason(feedPost.reason)
        val newItem = SharedFeedItem(
            entryId = nextEntryId++,
            post = feedPost.post,
            recommendationReason = reason,
            impressionId = feedPost.impressionId,
        )
        rememberSeenPost(postId)
        resetNoProgressState()
        vmState.update {
            it.copy(
                items = it.items + newItem,
                recommendationReason = reason,
                isLoading = false,
                isError = false,
                isNoMorePosts = false,
                isLoadingNext = false,
            )
        }
        persistCurrentFeedStack()
        true
    }

    private fun handleInitialLoadError(error: GetDataError): Boolean {
        if (vmState.value.items.isNotEmpty()) return false
        val isNoData = error == GetDataError.NoData
        vmState.update {
            it.copy(
                isError = !isNoData,
                isNoMorePosts = isNoData,
                isLoading = false,
                isLoadingNext = false,
            )
        }
        if (isNoData) {
            startNoMorePolling()
        }
        return true
    }

    override fun onSwipeLeft(entryId: Long) = onSwipe(entryId, isLiked = false)
    override fun onSwipeRight(entryId: Long) = onSwipe(entryId, isLiked = true)
    override fun onSwipeUp(entryId: Long) = onSwipe(entryId, isLiked = true)
    override fun onSwipeDown(entryId: Long) = onSwipe(entryId, isLiked = false)

    @OptIn(ExperimentalUuidApi::class)
    private fun onSwipe(entryId: Long, isLiked: Boolean): Job? {
        val ownerId = activeUserId ?: return null
        return launchForAccount(start = CoroutineStart.UNDISPATCHED) {
            val remaining = feedStateMutex.withLock {
                accountWork.ensureCurrent()
                val current = vmState.value
                val item = current.items.firstOrNull()?.takeIf { it.entryId == entryId } ?: return@launchForAccount
                val undo = LastUndoSwipe(item, isLiked, "${currentTimeMillis()}:${Uuid.random()}")
                val remaining = current.items.drop(1)
                val projected = current.copy(items = remaining, lastUndoSwipe = undo)
                if (!commitGesture(ownerId, item.post.id, isLiked, undo.clientActionId, projected)) return@launchForAccount
                rememberExcludedPost(item.post.id)
                rememberSeenPost(item.post.id)
                vmState.update {
                    it.copy(
                        items = remaining,
                        recommendationReason = remaining.firstOrNull()?.recommendationReason,
                        lastUndoSwipe = undo,
                        isRecordingSwipe = true,
                    )
                }
                remaining.size
            }
            triggerSync()
            launchForAccount { loadBatch((TARGET_STACK_SIZE - remaining).coerceAtLeast(1)) }
        }
    }

    override fun undoLastSwipe() {
        val ownerId = activeUserId ?: return
        launchForAccount(start = CoroutineStart.UNDISPATCHED) {
            val isLiked = feedStateMutex.withLock {
                accountWork.ensureCurrent()
                val current = vmState.value
                val undo = current.lastUndoSwipe ?: return@launchForAccount
                val restored = undo.item.copy(entryId = nextEntryId++, restoredByActionId = undo.clientActionId)
                val postId = restored.post.id
                val items = (listOf(restored) + current.items.filterNot { it.post.id == postId }).take(TARGET_STACK_SIZE)
                val projected = current.copy(items = items, lastUndoSwipe = null)
                if (!commitGesture(ownerId, postId, null, undo.clientActionId, projected)) return@launchForAccount
                excludedPostIds.remove(postId)
                rememberSeenPost(postId)
                vmState.update {
                    it.copy(
                        items = items,
                        lastUndoSwipe = null,
                        recommendationReason = restored.recommendationReason,
                        isRecordingSwipe = true,
                        isLoading = false,
                        isError = false,
                        isNoMorePosts = false,
                    )
                }
                undo.isLiked
            }
            mutableUiEffects.tryEmit(SharedFeedUiEffect.PlayUndoAnimation(isLiked = isLiked))
            triggerSync()
        }
    }

    private suspend fun commitGesture(
        ownerId: String,
        postId: String,
        isLiked: Boolean?,
        actionId: String,
        projected: FeedHolderVmState,
    ): Boolean {
        return try {
            accountResult { feedSyncLocalStore.commitGesture(ownerId, postId, isLiked, actionId, projected.toFeedStackSnapshot()) }
            // Invalidate cache-only writes captured before this committed projection.
            feedStackCacheVersion++
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            accountWork.ensureCurrent()
            logger.d("SharedFeedStateHolder", "Feed gesture was not saved: ${error.message}")
            mutableUiEffects.tryEmit(SharedFeedUiEffect.GestureSaveFailed)
            false
        }
    }

    override fun deletePost(postId: String) {
        if (vmState.value.items.none { it.post.id == postId }) return
        launchForAccount {
            val result = accountResult { postsRepository.deletePost(postId) }
            if (result is UpdateDataResponse.Success) {
                feedStateMutex.withLock {
                    accountWork.ensureCurrent()
                    rememberExcludedPost(postId)
                    rememberSeenPost(postId)
                    vmState.update {
                        it.copy(
                            items = it.items.filterNot { item -> item.post.id == postId },
                            lastUndoSwipe = it.lastUndoSwipe?.takeIf { undo -> undo.item.post.id != postId },
                        )
                    }
                    persistCurrentFeedStack()
                }
                loadOneMore()
            } else {
                logger.d("SharedFeedStateHolder.deletePost", "deletePost failed: $result")
            }
        }
    }

    override fun applyPostEdit(postId: String, description: String?, imageUrls: List<String>, category: String?) {
        launchForAccount(start = CoroutineStart.UNDISPATCHED) {
            feedStateMutex.withLock {
                accountWork.ensureCurrent()
                applyPostEditLocally(postId, description.orEmpty(), imageUrls, category)
            }
        }
    }

    override fun applyPostCommentCountDelta(postId: String, delta: Int) {
        if (currentAccount() == null || postId.isBlank() || delta == 0) return
        launchForAccount(start = CoroutineStart.UNDISPATCHED) {
            feedStateMutex.withLock {
                accountWork.ensureCurrent()
                vmState.update { state ->
                    state.copy(
                        items = state.items.map { item ->
                            if (item.post.id == postId) {
                                item.copy(
                                    post = item.post.copy(
                                        commentsCount = (item.post.commentsCount + delta).coerceAtLeast(0)
                                    )
                                )
                            } else {
                                item
                            }
                        },
                        lastUndoSwipe = state.lastUndoSwipe?.let { undo ->
                            if (undo.item.post.id == postId) {
                                undo.copy(
                                    item = undo.item.copy(
                                        post = undo.item.post.copy(
                                            commentsCount = (undo.item.post.commentsCount + delta).coerceAtLeast(0)
                                        )
                                    )
                                )
                            } else {
                                undo
                            }
                        }
                    )
                }
                persistCurrentFeedStack()
            }
        }
    }

    private fun applyPostEditLocally(
        postId: String,
        description: String,
        imageUrls: List<String>,
        category: String? = null,
    ) {
        val normalizedUrls = imageUrls.filter(String::isNotBlank)
        vmState.update { state ->
            state.copy(
                items = state.items.map { item ->
                    if (item.post.id == postId) {
                        item.copy(
                            post = item.post.copy(
                                content = item.post.content.copy(
                                    description = description,
                                    imageUrls = normalizedUrls,
                                    imageVariants = emptyList(),
                                ),
                                category = category ?: item.post.category,
                            ),
                        )
                    } else {
                        item
                    }
                },
            )
        }
        persistCurrentFeedStack()
    }
}

private fun mapReason(reasonCode: String): String {
    return when (reasonCode) {
        "FAVORITE" -> "✨ Любимое"
        "FAVORITE_AUTHOR" -> "👤 Любимый автор"
        "FAVORITE_CATEGORY" -> "🏷️ Любимая категория"
        "SIMILAR" -> "👥 Похожие интересы"
        "NEW" -> "🆕 Новое"
        "RECYCLED" -> "🔄 Вспомнить забытое"
        else -> "🎯 Специально для вас"
    }
}

private fun SharedFeedItem.toSnapshotItem(): FeedStackSnapshotItem {
    return FeedStackSnapshotItem(
        postId = post.id,
        authorId = post.author.id,
        authorName = post.author.name?.value,
        authorUsername = post.author.username?.value,
        authorAvatarUrl = post.author.avatarUrl,
        imageUrls = post.content.imageUrls,
        imageVariants = post.content.imageVariants,
        commentersPreview = post.commentersPreview,
        description = post.content.description,
        category = post.category,
        createdAt = post.createdAt,
        likesCount = post.likesCount,
        commentsCount = post.commentsCount,
        recommendationReason = recommendationReason,
        impressionId = impressionId,
        restoredByActionId = restoredByActionId,
    )
}

private fun FeedHolderVmState.toFeedStackSnapshot() = FeedStackSnapshot(
    items = items.map { it.toSnapshotItem() },
    lastUndo = lastUndoSwipe?.let { FeedStackUndo(it.item.toSnapshotItem(), it.isLiked, it.clientActionId) },
)

@OptIn(RawValueObjectCreate::class)
private fun FeedStackSnapshotItem.toSharedFeedItem(entryId: Long): SharedFeedItem {
    return SharedFeedItem(
        entryId = entryId,
        post = Post(
            id = postId,
            author = PostAuthor(
                id = authorId,
                name = authorName?.let(ProfileName::createRaw),
                username = authorUsername?.let(ProfileUsername::createRaw),
                avatarUrl = authorAvatarUrl,
            ),
            content = PostContent(
                imageUrls = imageUrls,
                description = description,
                imageVariants = imageVariants,
            ),
            category = category,
            createdAt = createdAt,
            likesCount = likesCount,
            commentsCount = commentsCount,
            commentersPreview = commentersPreview,
        ),
        recommendationReason = recommendationReason,
        impressionId = impressionId,
        restoredByActionId = restoredByActionId,
    )
}
