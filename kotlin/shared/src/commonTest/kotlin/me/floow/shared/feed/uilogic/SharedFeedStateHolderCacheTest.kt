package me.floow.shared.feed.uilogic

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.floow.data.repos.FeedRepositoryImpl
import me.floow.domain.api.FeedApi
import me.floow.domain.api.models.FeedItem
import me.floow.domain.api.models.GetFeedResponse
import me.floow.domain.api.models.RecordSwipeResponse
import me.floow.domain.auth.AccountWork
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.auth.models.AuthState
import me.floow.domain.auth.models.AuthenticationResult
import me.floow.domain.auth.models.PendingRegistrationInitialData
import me.floow.domain.cache.FeedStackSnapshot
import me.floow.domain.cache.FeedStackSnapshotLocalStore
import me.floow.domain.cache.FeedSyncCommand
import me.floow.domain.cache.FeedSyncLocalStore
import me.floow.domain.cache.FeedSyncCommandType
import me.floow.domain.data.FailureError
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
import me.floow.domain.models.CategoryCatalogItem
import me.floow.domain.models.FeedPost
import me.floow.domain.models.Post
import me.floow.domain.models.PostAuthor
import me.floow.domain.models.PostCategories
import me.floow.domain.models.PostContent
import me.floow.domain.models.PublicProfile
import me.floow.domain.models.UserProfile
import me.floow.domain.utils.Logger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class SharedFeedStateHolderCacheTest {

    @Test
    fun `persist after append stores recommendation reason`() = runTest {
        val snapshotStore = FakeFeedStackSnapshotLocalStore()
        val holder = testHolder(
            feedRepository = QueueFeedRepository(
                FeedPost(testPost("post-1"), "FAVORITE_AUTHOR"),
            ),
            snapshotStore = snapshotStore,
        )

        holder.onFeedScreenVisible()
        advanceUntilIdle()

        val snapshot = snapshotStore.snapshotForSelf()
        assertEquals("👤 Любимый автор", snapshot?.items?.firstOrNull()?.recommendationReason)
        coroutineContext.cancelChildren()
    }

    @Test
    fun `restore cached stack preserves item and visible recommendation reason`() = runTest {
        val snapshotStore = FakeFeedStackSnapshotLocalStore()
        snapshotStore.replaceSnapshot(
            userId = PostsCacheKeys.feedStackUserId(PostsCacheKeys.SELF_USER_ID),
            snapshot = FeedStackSnapshot(
                items = listOf(
                    testSnapshotItem(
                        postId = "cached-post",
                        recommendationReason = "👥 Похожие интересы",
                    ),
                ),
            ),
            updatedAt = me.floow.domain.utils.currentTimeMillis(),
        )
        val holder = testHolder(
            feedRepository = QueueFeedRepository(),
            snapshotStore = snapshotStore,
        )

        holder.onFeedScreenVisible()
        advanceUntilIdle()

        val state = assertIs<SharedFeedScreenState.Success>(holder.state.value)
        assertEquals("👥 Похожие интересы", state.recommendationReason)
        assertEquals("👥 Похожие интересы", state.feedItems.first().recommendationReason)
        coroutineContext.cancelChildren()
    }

    @Test
    fun `older async persist cannot overwrite newer swipe state`() = runTest {
        val firstPersistStarted = CompletableDeferred<Unit>()
        val releaseFirstPersist = CompletableDeferred<Unit>()
        val snapshotStore = FakeFeedStackSnapshotLocalStore(
            onReplace = { snapshot ->
                if (snapshot.items.firstOrNull()?.postId == "post-1") {
                    firstPersistStarted.complete(Unit)
                    releaseFirstPersist.await()
                }
            },
        )
        val holder = testHolder(
            feedRepository = QueueFeedRepository(
                FeedPost(testPost("post-1"), "FAVORITE"),
                FeedPost(testPost("post-2"), "SIMILAR"),
            ),
            snapshotStore = snapshotStore,
        )

        holder.onFeedScreenVisible()
        firstPersistStarted.await()
        runCurrent()
        holder.onSwipeRight(assertIs<SharedFeedScreenState.Success>(holder.state.value).feedItems.first().entryId)
        releaseFirstPersist.complete(Unit)
        advanceUntilIdle()

        val cachedIds = snapshotStore.snapshotForSelf()?.items.orEmpty().map { it.postId }
        assertEquals(listOf("post-2"), cachedIds)
        coroutineContext.cancelChildren()
    }

    @Test
    fun `stale snapshot does not get deleted and restores immediately with stale while revalidate tail update`() = runTest {
        val snapshotStore = FakeFeedStackSnapshotLocalStore()
        val oldTimestamp = me.floow.domain.utils.currentTimeMillis() - 120_000L
        snapshotStore.replaceSnapshot(
            userId = PostsCacheKeys.feedStackUserId(PostsCacheKeys.SELF_USER_ID),
            snapshot = FeedStackSnapshot(
                items = listOf(
                    testSnapshotItem("cached-active", "Active Cached"),
                    testSnapshotItem("cached-stale-2", "Stale 2"),
                ),
            ),
            updatedAt = oldTimestamp,
        )

        val holder = testHolder(
            feedRepository = QueueFeedRepository(
                FeedPost(testPost("fresh-1"), "FRESH_1"),
                FeedPost(testPost("fresh-2"), "FRESH_2"),
                FeedPost(testPost("fresh-3"), "FRESH_3"),
            ),
            snapshotStore = snapshotStore,
        )

        holder.onFeedScreenVisible()
        advanceUntilIdle()

        val updatedState = assertIs<SharedFeedScreenState.Success>(holder.state.value)
        assertEquals("cached-active", updatedState.feedItems.first().post.id)
        val itemIds = updatedState.feedItems.map { it.post.id }
        assertEquals("cached-active", itemIds[0])
        assertEquals("fresh-1", itemIds[1])

        val storedIds = snapshotStore.snapshotForSelf()?.items.orEmpty().map { it.postId }
        assertEquals("cached-active", storedIds[0])
        assertEquals("fresh-1", storedIds[1])
        coroutineContext.cancelChildren()
    }

    @Test
    fun `stale snapshot preserves cached stack and offline queue when network fails`() = runTest {
        val snapshotStore = FakeFeedStackSnapshotLocalStore()
        val oldTimestamp = me.floow.domain.utils.currentTimeMillis() - 300_000L
        snapshotStore.replaceSnapshot(
            userId = PostsCacheKeys.feedStackUserId(PostsCacheKeys.SELF_USER_ID),
            snapshot = FeedStackSnapshot(
                items = listOf(
                    testSnapshotItem("cached-1", "Reason 1"),
                    testSnapshotItem("cached-2", "Reason 2"),
                ),
            ),
            updatedAt = oldTimestamp,
        )

        val holder = testHolder(
            feedRepository = QueueFeedRepository(),
            snapshotStore = snapshotStore,
        )

        holder.onFeedScreenVisible()
        advanceUntilIdle()

        val state = assertIs<SharedFeedScreenState.Success>(holder.state.value)
        assertEquals(2, state.feedItems.size)
        assertEquals("cached-1", state.feedItems[0].post.id)
        assertEquals("cached-2", state.feedItems[1].post.id)

        holder.onSwipeRight(assertIs<SharedFeedScreenState.Success>(holder.state.value).feedItems.first().entryId)
        advanceUntilIdle()

        val afterSwipe = assertIs<SharedFeedScreenState.Success>(holder.state.value)
        assertEquals("cached-2", afterSwipe.feedItems.first().post.id)
        coroutineContext.cancelChildren()
    }


    @Test
    fun `only foreground top card is recorded and refused undo removes optimistic card`() = runTest {
        val commands = FakeFeedSyncLocalStore(true)
        val holder = testHolder(
            feedRepository = QueueFeedRepository(FeedPost(testPost("first"), "NEW", "100"), FeedPost(testPost("second"), "NEW", "101"), rejectUndo = true),
            snapshotStore = FakeFeedStackSnapshotLocalStore(),
            syncStore = commands,
        )
        holder.onFeedScreenVisible()
        advanceUntilIdle()
        val first = assertIs<SharedFeedScreenState.Success>(holder.state.value).feedItems.first()
        val second = assertIs<SharedFeedScreenState.Success>(holder.state.value).feedItems[1]
        holder.onCardShown(second.entryId)
        holder.onCardShown(first.entryId)
        holder.onCardShown(first.entryId)
        holder.onSwipeRight(assertIs<SharedFeedScreenState.Success>(holder.state.value).feedItems.first().entryId)
        holder.undoLastSwipe()
        advanceUntilIdle()
        val current = assertIs<SharedFeedScreenState.Success>(holder.state.value)
        assertEquals(listOf("second"), current.feedItems.map { it.post.id })
        val shown = commands.observed.single { it.type == FeedSyncCommandType.SHOWN }
        assertEquals("100", shown.clientActionId)
        kotlin.test.assertTrue(shown.createdAt > 0L)
        assertEquals(1, commands.observed.filter { it.type != FeedSyncCommandType.SHOWN }.map { it.clientActionId }.distinct().size)
        holder.dispose()
        coroutineContext.cancelChildren()
    }

    @Test
    fun `old projected cards and slow snapshot writer cannot cross account or same-token logout`() = runTest {
        val auth = FakeAuthenticationManager("a", "fixture-token-a")
        val work = AccountWork(auth)
        val snapshotStarted = CompletableDeferred<Unit>()
        val releaseSnapshot = CompletableDeferred<Unit>()
        var firstWrite = true
        val snapshots = FakeFeedStackSnapshotLocalStore(onReplace = {
            if (firstWrite) {
                firstWrite = false
                snapshotStarted.complete(Unit)
                withContext(NonCancellable) { releaseSnapshot.await() }
            }
        })
        val commands = FakeFeedSyncLocalStore(true)
        val repo = object : FeedRepository {
            override suspend fun getNextPosts(limit: Int): GetDataResponse<List<FeedPost>> =
                GetDataResponse.Success(List(limit) { n ->
                    val id = "${auth.userId}-${work.sessionGeneration.value}-$n"
                    FeedPost(testPost(id), "NEW", id)
                })
            override suspend fun getNextPost(): GetDataResponse<FeedPost> = GetDataResponse.Error(GetDataError.NoData)
            override suspend fun recordSwipe(postId: String, isLiked: Boolean, clientActionId: String?) = UpdateDataResponse.Success()
            override suspend fun undoSwipe(postId: String, clientActionId: String?) = UpdateDataResponse.Success()
            override suspend fun markShown(impressionId: String, shownAtMillis: Long?) = UpdateDataResponse.Success()
        }
        val holder = testHolder(repo, snapshotStore = snapshots, syncStore = commands, auth = auth, work = work)
        holder.onFeedScreenVisible()
        runCurrent()
        snapshotStarted.await()
        val a = assertIs<SharedFeedScreenState.Success>(holder.state.value).feedItems.first()
        auth.end()
        var cleanupFinished = false
        val logout = launch {
            work.stop()
            snapshots.clearUser(PostsCacheKeys.feedStackUserId("a"))
            commands.clearUser(PostsCacheKeys.feedSyncQueueUserId("a"))
            cleanupFinished = true
        }
        runCurrent()
        assertEquals(false, cleanupFinished)
        assertIs<SharedFeedScreenState.Loading>(holder.state.value)
        holder.onCardShown(a.entryId)
        holder.onSwipeRight(a.entryId)
        releaseSnapshot.complete(Unit)
        logout.join()
        assertNull(snapshots.getSnapshot(PostsCacheKeys.feedStackUserId("a")))
        auth.signIn("b", "fixture-token-b")
        runCurrent()
        val b = assertIs<SharedFeedScreenState.Success>(holder.state.value).feedItems.first()
        assertEquals("b-1-0", b.post.id)
        holder.onCardShown(a.entryId)
        holder.onSwipeRight(a.entryId)
        runCurrent()
        assertEquals(emptyList(), commands.observed)
        holder.onCardShown(b.entryId)
        runCurrent()
        assertEquals("b-1-0", commands.observed.single().postId)
        auth.end()
        work.stop()
        snapshots.clearUser(PostsCacheKeys.feedStackUserId("b"))
        commands.clearUser(PostsCacheKeys.feedSyncQueueUserId("b"))
        auth.signIn("b", "fixture-token-b")
        runCurrent()
        val bAgain = assertIs<SharedFeedScreenState.Success>(holder.state.value).feedItems.first()
        assertEquals("b-2-0", bAgain.post.id)
        holder.onCardShown(b.entryId)
        holder.onSwipeRight(b.entryId)
        runCurrent()
        assertEquals(1, commands.observed.size)
        holder.onCardShown(bAgain.entryId)
        holder.onSwipeRight(bAgain.entryId)
        runCurrent()
        assertEquals(listOf("b-1-0", "b-2-0", "b-2-0"), commands.observed.map { it.postId })
        assertEquals(setOf(PostsCacheKeys.feedSyncQueueUserId("b")), commands.observed.map { it.userId }.toSet())
        holder.dispose()
        coroutineContext.cancelChildren()
    }

    @Test
    fun `repository buffer cannot replay an old response or same-token leftovers`() = runTest {
        val auth = FakeAuthenticationManager("a", "fixture-token-a")
        val work = AccountWork(auth)
        val lateStarted = CompletableDeferred<Unit>()
        val releaseLate = CompletableDeferred<Unit>()
        var requests = 0
        val api = object : FeedApi {
            override suspend fun getFeed(limit: Int): GetFeedResponse {
                val request = ++requests
                val prefix = "${auth.userId}-${work.sessionGeneration.value}-$request"
                if (request == 2) withContext(NonCancellable) {
                    lateStarted.complete(Unit)
                    releaseLate.await()
                }
                return GetFeedResponse.Success(List(5) { n ->
                    FeedItem(
                        id = "$prefix-$n", authorId = "fixture-author", authorName = null,
                        authorUsername = null, authorAvatarUrl = null, imageUrls = emptyList(),
                        description = null, category = "fixture", createdAt = 1L, reason = "NEW",
                    )
                })
            }
            override suspend fun recordSwipe(postId: String, isLiked: Boolean, clientActionId: String?) = RecordSwipeResponse.Success
            override suspend fun undoSwipe(postId: String, clientActionId: String?) = RecordSwipeResponse.Success
        }
        val repo = FeedRepositoryImpl(NoopLogger, api, work)
        suspend fun first() = assertIs<GetDataResponse.Success<FeedPost>>(repo.getNextPost()).data.post.id
        assertEquals("a-0-1-0", first())
        var latePublished = false
        val late = launch { repo.getNextPosts(6); latePublished = true }
        lateStarted.await()
        auth.end()
        val logout = launch { work.stop() }
        runCurrent()
        assertEquals(false, logout.isCompleted)
        releaseLate.complete(Unit)
        logout.join()
        late.join()
        assertEquals(false, latePublished)
        auth.signIn("b", "fixture-token-b")
        assertEquals("b-1-3-0", first())
        assertEquals("b-1-3-1", first())
        auth.end()
        work.stop()
        auth.signIn("b", "fixture-token-b")
        assertEquals("b-2-4-0", first())
    }

    @Test
    fun `Room failure leaves swipe and undo unacknowledged and retries original undo identity`() = runTest {
        val snapshots = FakeFeedStackSnapshotLocalStore()
        val commitStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var failSwipe = true
        var failUndo = true
        val commands = FakeFeedSyncLocalStore(store = true, beforeCommit = { isLiked ->
            if (isLiked != null && failSwipe) {
                commitStarted.complete(Unit)
                release.await()
                error("synthetic snapshot write failure")
            }
            if (isLiked == null && failUndo) error("synthetic queue write failure")
        })
        val holder = testHolder(
            QueueFeedRepository(FeedPost(testPost("first"), "NEW"), FeedPost(testPost("second"), "NEW")),
            snapshotStore = snapshots, syncStore = commands,
        )
        val effects = mutableListOf<SharedFeedUiEffect>()
        val collecting = launch { holder.uiEffects.collect { effects += it } }
        holder.onFeedScreenVisible()
        runCurrent()
        val entry = assertIs<SharedFeedScreenState.Success>(holder.state.value).feedItems.first().entryId
        val failed = checkNotNull(holder.onSwipeRight(entry))
        commitStarted.await()
        assertEquals("first", assertIs<SharedFeedScreenState.Success>(holder.state.value).feedItems.first().post.id)
        assertEquals(emptyList(), commands.observed)
        release.complete(Unit)
        failed.join()
        runCurrent()
        assertEquals(false, holder.canUndo.value)
        assertEquals(false, assertIs<SharedFeedScreenState.Success>(holder.state.value).isRecordingSwipe)
        assertEquals("first", snapshots.snapshotForSelf()?.items?.first()?.postId)
        assertEquals(listOf<SharedFeedUiEffect>(SharedFeedUiEffect.GestureSaveFailed), effects)

        failSwipe = false
        holder.onSwipeRight(entry)?.join()
        runCurrent()
        val originalId = commands.observed.single().clientActionId
        assertEquals("second", snapshots.snapshotForSelf()?.items?.first()?.postId)
        assertEquals(originalId, snapshots.snapshotForSelf()?.lastUndo?.clientActionId)
        holder.undoLastSwipe()
        runCurrent()
        assertEquals(true, holder.canUndo.value)
        assertEquals("second", assertIs<SharedFeedScreenState.Success>(holder.state.value).feedItems.first().post.id)
        assertEquals(1, commands.observed.size)
        assertEquals(List<SharedFeedUiEffect>(2) { SharedFeedUiEffect.GestureSaveFailed }, effects)

        failUndo = false
        holder.undoLastSwipe()
        runCurrent()
        assertEquals(false, holder.canUndo.value)
        assertEquals("first", snapshots.snapshotForSelf()?.items?.first()?.postId)
        assertEquals(listOf(originalId, originalId), commands.observed.map { it.clientActionId })
        assertIs<SharedFeedUiEffect.PlayUndoAnimation>(effects.last())
        holder.dispose()
        collecting.cancel()
    }

    @Test
    fun `offline last card and original undo survive owner reopen while pending swipe retries`() = runTest {
        val snapshots = FakeFeedStackSnapshotLocalStore()
        val pauseDelivery = CompletableDeferred<Unit>()
        val commands = FakeFeedSyncLocalStore(store = true)
        val offline = QueueFeedRepository(FeedPost(testPost("first"), "NEW"), beforeSwipe = { pauseDelivery.await() })
        val first = testHolder(offline, snapshotStore = snapshots, syncStore = commands)
        first.onFeedScreenVisible()
        runCurrent()
        val top = assertIs<SharedFeedScreenState.Success>(first.state.value).feedItems.first()
        first.onSwipeRight(top.entryId)?.join()
        runCurrent()
        val originalId = commands.observed.single().clientActionId
        assertEquals(true, first.canUndo.value)
        assertEquals(emptyList(), snapshots.snapshotForSelf()?.items)
        first.dispose()
        runCurrent()

        val reopened = testHolder(
            QueueFeedRepository(FeedPost(testPost("first"), "NEW"), beforeSwipe = { pauseDelivery.await() }),
            snapshotStore = snapshots, syncStore = commands,
        )
        reopened.onFeedScreenVisible()
        runCurrent()
        // The unacknowledged post is not replayed as a new candidate on restart.
        assertEquals(true, reopened.canUndo.value)
        assertEquals(emptyList(), snapshots.snapshotForSelf()?.items)
        reopened.undoLastSwipe()
        runCurrent()
        assertEquals("first", assertIs<SharedFeedScreenState.Success>(reopened.state.value).feedItems.first().post.id)
        assertEquals(listOf(FeedSyncCommandType.SWIPE, FeedSyncCommandType.UNDO), commands.observed.map { it.type })
        assertEquals(listOf(originalId, originalId), commands.observed.map { it.clientActionId })
        assertEquals(originalId, snapshots.snapshotForSelf()?.items?.first()?.restoredByActionId)
        pauseDelivery.complete(Unit)
        runCurrent()
        assertNull(snapshots.snapshotForSelf()?.items?.first()?.restoredByActionId)
        reopened.dispose()
    }

    @Test
    fun `continuously visible card retries SHOWN after four database failures without another callback`() = runTest {
        val attempted = mutableListOf<Long>()
        var dbAvailable = false
        val commands = FakeFeedSyncLocalStore(store = true, beforeShown = { time ->
            attempted += time
            if (!dbAvailable) error("synthetic Room failure")
        })
        val holder = testHolder(QueueFeedRepository(FeedPost(testPost("first"), "NEW", "impression-fixture")),
            snapshotStore = FakeFeedStackSnapshotLocalStore(), syncStore = commands)
        holder.onFeedScreenVisible()
        runCurrent()
        val top = assertIs<SharedFeedScreenState.Success>(holder.state.value).feedItems.first()
        holder.onCardShown(top.entryId)
        holder.onCardShown(top.entryId)
        runCurrent()
        assertEquals(1, attempted.size)
        assertEquals(emptyList(), commands.observed)
        // Attempts at 0, 2, 6, 14 seconds; recovering Room at 15 seconds does not
        // change the card, its eligibility, or the LaunchedEffect inputs.
        testScheduler.advanceTimeBy(15_000)
        assertEquals(4, attempted.size)
        assertEquals(emptyList(), commands.observed)
        dbAvailable = true
        testScheduler.advanceTimeBy(15_001)
        runCurrent()
        assertEquals(List(5) { attempted.first() }, attempted)
        assertEquals(attempted.first(), commands.observed.single().createdAt)
        holder.onCardShown(top.entryId)
        runCurrent()
        assertEquals(5, attempted.size)
        holder.dispose()
    }

    @Test
    fun `confirmed exposure survives a swipe and hide but hidden or stale entries cannot qualify`() = runTest {
        var dbAvailable = false
        val commands = FakeFeedSyncLocalStore(store = true, beforeShown = {
            if (!dbAvailable) error("synthetic Room failure")
        })
        val repo = QueueFeedRepository(
            FeedPost(testPost("first"), "NEW", "impression-first"),
            FeedPost(testPost("second"), "NEW", "impression-second"),
        )
        val holder = testHolder(repo, snapshotStore = FakeFeedStackSnapshotLocalStore(), syncStore = commands)
        holder.onFeedScreenVisible()
        runCurrent()
        val (first, second) = assertIs<SharedFeedScreenState.Success>(holder.state.value).feedItems
        holder.onCardShown(first.entryId)
        holder.onSwipeRight(first.entryId)
        runCurrent()
        holder.onCardShown(first.entryId) // a stale deck callback after top-card replacement
        holder.onFeedScreenHidden()
        holder.onCardShown(second.entryId) // current top, but not visible any more
        dbAvailable = true
        testScheduler.advanceTimeBy(2_001)
        assertEquals(listOf("impression-first"), commands.observed.filter { it.type == FeedSyncCommandType.SHOWN }.map { it.clientActionId })
        holder.dispose()
    }

    @Test
    fun `account stop cancels pending retries before database recovery`() = runTest {
        val auth = FakeAuthenticationManager("a", "fixture-token")
        val work = AccountWork(auth)
        var attempts = 0
        val commands = FakeFeedSyncLocalStore(store = true, beforeShown = {
            attempts++
            if (attempts == 1) error("synthetic Room failure")
        })
        val holder = testHolder(
            QueueFeedRepository(FeedPost(testPost("first"), "NEW", "impression-first")),
            snapshotStore = FakeFeedStackSnapshotLocalStore(), syncStore = commands, auth = auth, work = work,
        )
        holder.onFeedScreenVisible()
        runCurrent()
        val top = assertIs<SharedFeedScreenState.Success>(holder.state.value).feedItems.first()
        holder.onCardShown(top.entryId)
        runCurrent()
        auth.end()
        work.stop()
        auth.signIn("b", "fixture-token")
        testScheduler.advanceTimeBy(35_000)
        assertEquals(1, attempts)
        assertEquals(emptyList(), commands.observed)
        holder.dispose()
    }

    private fun TestScope.testHolder(
        feedRepository: FeedRepository,
        userProfileRepository: UserProfileRepository = FakeUserProfileRepository(),
        snapshotStore: FakeFeedStackSnapshotLocalStore,
        syncStore: FakeFeedSyncLocalStore = FakeFeedSyncLocalStore(),
        auth: FakeAuthenticationManager = FakeAuthenticationManager(),
        work: AccountWork = AccountWork(auth),
    ): SharedFeedStateHolder {
        syncStore.snapshots = snapshotStore
        return SharedFeedStateHolder(
            logger = NoopLogger,
            feedRepository = feedRepository,
            categoryCatalogRepository = FakeCategoryCatalogRepository(),
            postsRepository = FakePostsRepository(),
            userProfileRepository = userProfileRepository,
            profileLocalStore = FakeProfileLocalStore(),
            postsLocalStore = FakePostsLocalStore(),
            feedStackSnapshotLocalStore = snapshotStore,
            authenticationManager = auth,
            accountWork = work,
            feedSyncLocalStore = syncStore,
            scope = this,
        )
    }
}

private class QueueFeedRepository(
    vararg posts: FeedPost,
    private val rejectUndo: Boolean = false,
    private val beforeSwipe: suspend () -> Unit = {},
) : FeedRepository {
    private val queuedPosts = ArrayDeque(posts.toList())

    override suspend fun getNextPost(): GetDataResponse<FeedPost> {
        return queuedPosts.removeFirstOrNull()
            ?.let { GetDataResponse.Success(it) }
            ?: GetDataResponse.Error(GetDataError.NoData)
    }

    override suspend fun recordSwipe(postId: String, isLiked: Boolean, clientActionId: String?): UpdateDataResponse {
        beforeSwipe()
        return UpdateDataResponse.Success()
    }

    override suspend fun undoSwipe(postId: String, clientActionId: String?): UpdateDataResponse {
        return if (rejectUndo) UpdateDataResponse.Failure(FailureError.SwipeRejected) else UpdateDataResponse.Success()
    }

    override suspend fun markShown(impressionId: String, shownAtMillis: Long?): UpdateDataResponse = UpdateDataResponse.Success()
}

private class FakeFeedStackSnapshotLocalStore(
    private val onReplace: suspend (FeedStackSnapshot) -> Unit = {},
) : FeedStackSnapshotLocalStore {
    private val snapshots = mutableMapOf<String, FeedStackSnapshot>()
    private val updatedAt = mutableMapOf<String, Long>()

    fun snapshotForSelf(): FeedStackSnapshot? {
        return snapshots[PostsCacheKeys.feedStackUserId(PostsCacheKeys.SELF_USER_ID)]
    }

    override fun observeSnapshot(userId: String): Flow<FeedStackSnapshot?> = emptyFlow()

    override suspend fun getSnapshot(userId: String): FeedStackSnapshot? = snapshots[userId]

    override suspend fun getLastUpdatedAt(userId: String): Long? = updatedAt[userId]

    override suspend fun replaceSnapshot(userId: String, snapshot: FeedStackSnapshot, updatedAt: Long) {
        onReplace(snapshot)
        snapshots[userId] = snapshot
        this.updatedAt[userId] = updatedAt
    }

    override suspend fun clearUser(userId: String) {
        snapshots.remove(userId)
        updatedAt.remove(userId)
    }
}

private object NoopLogger : Logger {
    override fun d(tag: String?, message: String) = Unit
}

private class FakeCategoryCatalogRepository : CategoryCatalogRepository {
    override val categoriesFlow = MutableStateFlow<List<CategoryCatalogItem>>(emptyList())

    override suspend fun getOrRefresh(): GetDataResponse<List<CategoryCatalogItem>> {
        return GetDataResponse.Success(emptyList())
    }

    override suspend fun refresh(force: Boolean): GetDataResponse<List<CategoryCatalogItem>> {
        return GetDataResponse.Success(emptyList())
    }
}

private class FakePostsRepository : PostsRepository {
    override suspend fun getPostById(postId: String): GetDataResponse<Post> {
        return GetDataResponse.Success(testPost(postId))
    }

    override suspend fun getUserPosts(
        userId: String,
        forceNetwork: Boolean,
        limit: Int,
        offset: Int,
        before: String?,
    ): GetDataResponse<me.floow.domain.data.repos.PostsPage<Post>> {
        return GetDataResponse.Success(me.floow.domain.data.repos.PostsPage(emptyList(), null))
    }

    override suspend fun createPost(data: me.floow.domain.api.models.CreatePostData): UpdateDataResponse {
        return UpdateDataResponse.Success()
    }

    override suspend fun deletePost(postId: String): UpdateDataResponse {
        return UpdateDataResponse.Success()
    }

    override suspend fun updatePost(
        postId: String,
        description: String?,
        imageUrls: List<String>?,
        category: String?,
    ): UpdateDataResponse {
        return UpdateDataResponse.Success()
    }
}

private class FakeUserProfileRepository(
    private val resetResult: UpdateDataResponse = UpdateDataResponse.Failure(),
) : UserProfileRepository {
    override suspend fun getUserProfile(): GetDataResponse<UserProfile> {
        return GetDataResponse.Success(UserProfile())
    }

    override suspend fun updateUserProfile(profile: UserProfile): UpdateDataResponse {
        return UpdateDataResponse.Success()
    }

    override suspend fun getSimilarUsers(myProfile: UserProfile): GetDataResponse<List<String>> {
        return GetDataResponse.Success(emptyList())
    }

    override suspend fun getAuthorLikes(authorUsername: String): GetDataResponse<List<String>> {
        return GetDataResponse.Success(emptyList())
    }

    override suspend fun clearProfile(): UpdateDataResponse {
        return UpdateDataResponse.Success()
    }

    override suspend fun resetRecommendations(): UpdateDataResponse {
        return resetResult
    }
}

private class FakeProfileLocalStore : ProfileLocalStore {
    override fun observeProfile(userId: String): Flow<PublicProfile?> = emptyFlow()
    override suspend fun getProfile(userId: String): PublicProfile? = null
    override suspend fun getLastUpdatedAt(userId: String): Long? = null
    override suspend fun upsertProfile(userId: String, profile: PublicProfile, updatedAt: Long) = Unit
    override suspend fun clearUser(userId: String) = Unit
}

private class FakePostsLocalStore : PostsLocalStore {
    override fun observePosts(userId: String): Flow<List<Post>> = emptyFlow()
    override suspend fun getPosts(userId: String): List<Post> = emptyList()
    override suspend fun getLastUpdatedAt(userId: String): Long? = null
    override suspend fun replacePosts(userId: String, posts: List<Post>, updatedAt: Long) = Unit
    override suspend fun clearUser(userId: String) = Unit
    override suspend fun getPost(userId: String, postId: String): Post? = null
    override suspend fun upsertPost(userId: String, post: Post, updatedAt: Long) = Unit
    override suspend fun deletePost(userId: String, postId: String) = Unit
}

private class FakeAuthenticationManager(
    var userId: String = PostsCacheKeys.SELF_USER_ID,
    token: String = "fixture-token",
) : AuthenticationManager {
    private var epoch = 0L
    override val authenticationStateFlow = MutableStateFlow<AuthState>(signedIn(token))
    private fun signedIn(token: String) = AuthState.HasResult(AuthenticationResult.Success(token, false, epoch))
    fun end() { authenticationStateFlow.value = AuthState.EndingSession }
    fun signIn(user: String, token: String) {
        userId = user
        epoch++
        authenticationStateFlow.value = signedIn(token)
    }
    override suspend fun handleGoogleOAuthCode(code: String) = Unit
    override suspend fun getAuthTokenOrNull(): String? = null
    override fun getSelfUserIdOrNull(): String? = userId.takeIf { isSignedIn() }
    override fun saveSelfUserId(userId: String) = Unit
    override fun isSignedIn(): Boolean = authenticationStateFlow.value is AuthState.HasResult
    override fun hasPendingRegistration(): Boolean = false
    override fun getPendingRegistrationTokenOrNull(): String? = null
    override fun getPendingRegistrationInitialDataOrNull(): PendingRegistrationInitialData? = null
    override suspend fun startGoogleAuthentication() = Unit
    override suspend fun writeAuthToken(token: String) = Unit
    override suspend fun clearPendingRegistration() = Unit
    override suspend fun clearAuth() = Unit
}

private class FakeFeedSyncLocalStore(
    private val store: Boolean = false,
    private val beforeCommit: suspend (Boolean?) -> Unit = {},
    private val beforeShown: suspend (Long) -> Unit = {},
) : FeedSyncLocalStore {
    lateinit var snapshots: FakeFeedStackSnapshotLocalStore
    private val pending = mutableListOf<FeedSyncCommand>()
    val observed = mutableListOf<FeedSyncCommand>()
    private fun add(user: String, post: String, kind: FeedSyncCommandType, liked: Boolean?, action: String?, createdAt: Long = 0L) {
        if (!store) return
        val command = FeedSyncCommand(observed.size.toLong()+1,user,kind,post,liked,0,0L,action,createdAt)
        pending.add(command); observed.add(command)
    }
    override suspend fun commitGesture(ownerId: String, postId: String, isLiked: Boolean?, clientActionId: String, snapshot: FeedStackSnapshot) {
        beforeCommit(isLiked)
        snapshots.replaceSnapshot(PostsCacheKeys.feedStackUserId(ownerId), snapshot, me.floow.domain.utils.currentTimeMillis())
        add(PostsCacheKeys.feedSyncQueueUserId(ownerId), postId,
            if (isLiked == null) FeedSyncCommandType.UNDO else FeedSyncCommandType.SWIPE, isLiked, clientActionId)
    }
    override suspend fun completeGesture(ownerId: String, command: FeedSyncCommand, rejected: Boolean) {
        val key = PostsCacheKeys.feedStackUserId(ownerId)
        val actionId = command.clientActionId
        val original = snapshots.getSnapshot(key)
        if (original != null && actionId != null && (rejected || command.type == FeedSyncCommandType.UNDO)) {
            val items = if (rejected) original.items.filterNot { it.restoredByActionId == actionId }
            else original.items.map { if (it.restoredByActionId == actionId) it.copy(restoredByActionId = null) else it }
            snapshots.replaceSnapshot(key, original.copy(items = items,
                lastUndo = original.lastUndo?.takeUnless { rejected && it.clientActionId == actionId }), 0L)
        }
        remove(command.id)
    }
    override suspend fun enqueueShown(userId: String, postId: String, impressionId: String, shownAtMillis: Long) {
        beforeShown(shownAtMillis)
        add(userId,postId,FeedSyncCommandType.SHOWN,null,impressionId,shownAtMillis)
    }
    override suspend fun pendingSwipePostIds(userId: String, limit: Int): List<String> =
        pending.asReversed().filter { it.userId == userId && it.type == FeedSyncCommandType.SWIPE }.take(limit).map { it.postId }
    override suspend fun peekNext(userId: String, nowMs: Long): FeedSyncCommand? = pending.firstOrNull { it.userId == userId }
    override suspend fun nextAttemptAt(userId: String): Long? = pending.firstOrNull { it.userId == userId }?.nextAttemptAt
    override suspend fun remove(id: Long) { pending.removeAll { it.id==id } }
    override suspend fun incrementAttempts(id: Long, nextAttemptAt: Long) = Unit
    override suspend fun pendingCount(userId: String): Int = pending.count { it.userId == userId }
    override suspend fun clearUser(userId: String) { pending.removeAll { it.userId == userId } }
}

private fun testPost(id: String): Post {
    return Post(
        id = id,
        author = PostAuthor(
            id = "author-$id",
            name = null,
            username = null,
            avatarUrl = null,
        ),
        content = PostContent(
            imageUrls = listOf("https://example.com/$id.jpg"),
            description = "Post $id",
        ),
        category = PostCategories.ART,
        createdAt = id.hashCode().toLong(),
    )
}

private fun testSnapshotItem(
    postId: String,
    recommendationReason: String?,
): me.floow.domain.cache.FeedStackSnapshotItem {
    return me.floow.domain.cache.FeedStackSnapshotItem(
        postId = postId,
        authorId = "author-$postId",
        imageUrls = listOf("https://example.com/$postId.jpg"),
        description = "Post $postId",
        category = PostCategories.ART,
        createdAt = postId.hashCode().toLong(),
        recommendationReason = recommendationReason,
    )
}
