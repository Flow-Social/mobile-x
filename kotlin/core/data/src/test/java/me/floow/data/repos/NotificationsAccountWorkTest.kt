package me.floow.data.repos

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import me.floow.domain.api.NotificationsRealtimeApi
import me.floow.domain.api.models.NotificationsRealtimeEvent
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.auth.models.AuthState
import me.floow.domain.auth.models.AuthenticationResult
import me.floow.domain.cache.RepliesInboxLocalStore
import me.floow.domain.cache.RepliesInboxMeta
import me.floow.domain.data.GetDataError
import me.floow.domain.data.GetDataResponse
import me.floow.domain.data.UpdateDataResponse
import me.floow.domain.data.repos.NotificationsRepository
import me.floow.domain.models.UserNotification
import me.floow.domain.models.UserNotificationActor
import me.floow.domain.models.UserNotificationsPage
import me.floow.domain.utils.Logger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationsAccountWorkTest {
    @Test
    fun lateAccountAPageAndTransportAreJoinedBeforeOneClearAndAccountB() = runTest {
        val auth = FakeAuth()
        auth.writeAuthToken("a")
        val store = FakeStore(page(10))
        val requestStarted = CompletableDeferred<Unit>()
        val releaseRequest = CompletableDeferred<Unit>()
        val streamStarted = CompletableDeferred<Unit>()
        val streamStopped = CompletableDeferred<Unit>()
        val releaseStream = CompletableDeferred<Unit>()
        val api = object : NotificationsRealtimeApi {
            override fun subscribeReplies(afterSeq: Long): Flow<NotificationsRealtimeEvent> = flow {
                try {
                    streamStarted.complete(Unit)
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        streamStopped.complete(Unit)
                        releaseStream.await()
                    }
                }
            }
        }
        val http = object : FakeNotifications() {
            override suspend fun getNotifications(cursor: String?, limit: Int, types: Set<String>, channel: String?): GetDataResponse<UserNotificationsPage> =
                if (auth.getAuthTokenOrNull() == "a") {
                    // A client/test server that returns a stale success despite cancellation.
                    withContext(NonCancellable) {
                        requestStarted.complete(Unit)
                        releaseRequest.await()
                        GetDataResponse.Success(page(99))
                    }
                } else GetDataResponse.Success(page(20))
        }
        val repo = NotificationsRealtimeRepositoryImpl(logger, http, api, auth, store, backgroundScope)
        repo.start()
        streamStarted.await()
        val refresh = launch { repo.refresh() }
        requestStarted.await()
        auth.clearAuth()
        val logout = async {
            repo.stopAccountWork()
            store.clear()  // AccountLogout's one coordinated Room transaction.
        }
        streamStopped.await()
        releaseStream.complete(Unit)
        runCurrent()
        assertFalse(logout.isCompleted)
        assertEquals(0, store.clears)
        releaseRequest.complete(Unit)
        logout.await()
        refresh.join()
        auth.writeAuthToken("b")
        repo.refresh()
        runCurrent()
        assertEquals(1, store.clears)
        assertEquals(listOf(20L), store.saved)
        assertEquals(listOf(20L), repo.repliesState.value.page.items.map { it.seq })
    }

    @Test
    fun offlineRefreshPublishesDurablePageEvenBeforeRoomCollectorRuns() = runTest {
        val auth = FakeAuth()
        auth.writeAuthToken("a")
        val cached = page(42).copy(nextCursor = "persisted-boundary")
        val store = FakeStore(cached)
        val api = object : NotificationsRealtimeApi {
            override fun subscribeReplies(afterSeq: Long): Flow<NotificationsRealtimeEvent> = flow { awaitCancellation() }
        }
        val repo = NotificationsRealtimeRepositoryImpl(logger, FakeNotifications(), api, auth, store, backgroundScope)
        repo.refresh()
        assertEquals(cached, repo.repliesState.value.page)
        assertTrue(repo.repliesState.value.hasError)
    }

    private class FakeStore(initial: UserNotificationsPage) : RepliesInboxLocalStore {
        val current = MutableStateFlow(initial)
        val saved = mutableListOf<Long>()
        var clears = 0
        override fun observeRepliesPage() = current
        override suspend fun getRepliesPage() = current.value
        override suspend fun mergeRepliesPage(page: UserNotificationsPage, requestedCursor: String?) {
            saved += page.items.map { it.seq }
            current.value = page
        }
        override suspend fun upsertReplyNotification(notification: UserNotification, meta: RepliesInboxMeta) = error("Unexpected WS event")
        override suspend fun applyRepliesMeta(meta: RepliesInboxMeta) = Unit
        override suspend fun applyReadCursor(lastReadSeq: Long) = Unit
        override suspend fun clear() { clears++; current.value = UserNotificationsPage(emptyList(), null) }
    }

    private open class FakeNotifications : NotificationsRepository {
        override suspend fun getNotifications(cursor: String?, limit: Int, types: Set<String>, channel: String?): GetDataResponse<UserNotificationsPage> = GetDataResponse.Error(GetDataError.Other)
        override suspend fun getUnreadNotificationsCount(types: Set<String>, channel: String?) = error("Unexpected request")
        override suspend fun markNotificationRead(notificationId: String): UpdateDataResponse = error("Unexpected request")
        override suspend fun markNotificationsReadUpTo(readUpToSeq: Long, channel: String): GetDataResponse<Long> = error("Unexpected request")
        override suspend fun markAllNotificationsRead(channel: String?): UpdateDataResponse = error("Unexpected request")
    }

    private class FakeAuth : AuthenticationManager {
        override val authenticationStateFlow = MutableStateFlow<AuthState>(AuthState.NoIdToken)
        private var token: String? = null
        private var generation = 0L
        override suspend fun writeAuthToken(token: String) {
            this.token = token
            authenticationStateFlow.value = AuthState.HasResult(AuthenticationResult.Success(token, false, ++generation))
        }
        override suspend fun clearAuth() { token = null; authenticationStateFlow.value = AuthState.NoIdToken }
        override suspend fun getAuthTokenOrNull() = token
        override fun getSelfUserIdOrNull() = token
        override fun isSignedIn() = token != null
        override suspend fun handleGoogleOAuthCode(code: String) = Unit
        override fun saveSelfUserId(userId: String) = Unit
        override fun hasPendingRegistration() = false
        override fun getPendingRegistrationTokenOrNull() = null
        override fun getPendingRegistrationInitialDataOrNull() = null
        override suspend fun startGoogleAuthentication() = Unit
        override suspend fun clearPendingRegistration() = Unit
    }

    private companion object {
        val logger = object : Logger { override fun d(tag: String?, message: String) = Unit }
        fun page(seq: Long) = UserNotificationsPage(
            listOf(UserNotification(seq.toString(), seq, "comment_on_post", "replies", UserNotificationActor("author", null, null, null), "post", "comment", "thread", null, null, null, "title", "body", false, null, seq, seq)),
            null, maxSeq = seq,
        )
    }
}
