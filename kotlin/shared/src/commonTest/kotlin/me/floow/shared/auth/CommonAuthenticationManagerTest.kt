package me.floow.shared.auth

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.launch
import kotlinx.coroutines.awaitCancellation
import me.floow.domain.auth.AccountWork
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.floow.domain.api.AuthApi
import me.floow.domain.api.models.AuthApiResult
import me.floow.domain.api.models.CompleteGoogleRegistrationResult
import me.floow.domain.api.models.EditProfileData
import me.floow.domain.auth.AuthTokenState
import me.floow.domain.auth.GoogleOAuth
import me.floow.domain.auth.models.AuthState
import me.floow.domain.auth.models.AuthenticationResult
import me.floow.domain.auth.models.GoogleOAuthResult
import me.floow.domain.utils.Logger
import me.floow.domain.cache.ProfileLocalStore
import me.floow.domain.cache.UsernameToIdCache
import me.floow.domain.data.UpdateDataResponse
import me.floow.domain.data.repos.ProfileRepository
import me.floow.domain.models.PublicProfile
import me.floow.shared.profile.uilogic.edit.AndroidProfileEditorRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class CommonAuthenticationManagerTest {
    @Test
    fun restoresTheSameSessionReadByTheApi() = runTest {
        val storage = FakeStorage(AuthTokenState.Loading)
        val auth = CommonAuthenticationManager(storage, logger, google, api(), scope = backgroundScope)
        assertEquals(AuthState.Restoring, auth.authenticationStateFlow.value)
        assertFalse(auth.isSignedIn())
        storage.saveTokens(accountA)
        runCurrent()
        assertTrue(auth.isSignedIn())
        assertEquals(accountA, auth.getAuthTokenOrNull())
        assertEquals("a", auth.getSelfUserIdOrNull())
    }

    @Test
    fun storageWriteFailureCanNeverReportSuccessfulOAuth() = runTest {
        val storage = FakeStorage().apply { failWrite = true }
        val auth = CommonAuthenticationManager(storage, logger, google, api(), scope = backgroundScope)
        auth.handleGoogleOAuthCode("synthetic-oauth-code")
        assertFalse(auth.isSignedIn())
        assertEquals(AuthState.HasResult(AuthenticationResult.Failure), auth.authenticationStateFlow.value)
        assertNull(auth.getAuthTokenOrNull())
    }

    @Test
    fun pendingRegistrationRemainsRecoverableAfterAWriteFailure() = runTest {
        val storage = FakeStorage().apply { failWrite = true }
        val auth = CommonAuthenticationManager(storage, logger, google, api(), scope = backgroundScope,
            initialRegistration = PendingGoogleRegistration("registration", null))
        assertTrue(auth.hasPendingRegistration())
        assertFalse(auth.completePendingRegistration("stale-registration", accountA))
        assertTrue(runCatching { auth.completePendingRegistration("registration", accountA) }.isFailure)
        assertEquals("registration", auth.getPendingRegistrationTokenOrNull())
        storage.failWrite = false
        assertTrue(auth.completePendingRegistration("registration", accountA))
        assertTrue(auth.isSignedIn())
        assertFalse(auth.hasPendingRegistration())
    }

    @Test
    fun lateUnauthorizedResponseCannotSignOutAnotherAccount() = runTest {
        val auth = CommonAuthenticationManager(FakeStorage(), logger, google, api(), scope = backgroundScope)
        auth.writeAuthToken(accountA)
        val old = checkNotNull(auth.currentSession())
        assertTrue(auth.endSession(expectedSession = old))
        auth.writeAuthToken(accountB)
        assertFalse(auth.endSession(expectedSession = old) { error("Cleanup must not run") })
        assertEquals("b", auth.getSelfUserIdOrNull())
    }

    @Test
    fun newSessionWaitsForPreviousAccountCleanup() = runTest {
        val auth = CommonAuthenticationManager(FakeStorage(), logger, google, api(), scope = backgroundScope)
        auth.writeAuthToken(accountA)
        val releaseCleanup = CompletableDeferred<Unit>()
        val logout = async { auth.endSession(cleanup = { releaseCleanup.await() }) }
        runCurrent()
        assertEquals(AuthState.EndingSession, auth.authenticationStateFlow.value)
        assertFalse(auth.isSignedIn())
        val signIn = async { auth.writeAuthToken(accountB) }
        runCurrent()
        assertFalse(signIn.isCompleted)
        releaseCleanup.complete(Unit)
        assertTrue(logout.await())
        signIn.await()
        assertEquals("b", auth.getSelfUserIdOrNull())
    }

    @Test
    fun failedDeletionStillRunsCleanupAndDoesNotAllowAnotherAccountUntilRetried() = runTest {
        val storage = FakeStorage()
        val auth = CommonAuthenticationManager(storage, logger, google, api(), scope = backgroundScope)
        auth.writeAuthToken(accountA)
        storage.failDelete = true
        var cleanupRuns = 0
        assertFalse(auth.endSession(cleanup = { cleanupRuns++ }))
        assertEquals(1, cleanupRuns)
        assertEquals(AuthState.SessionCleanupFailed, auth.authenticationStateFlow.value)
        assertFalse(auth.isSignedIn())
        assertTrue(runCatching { auth.writeAuthToken(accountB) }.isFailure)
        storage.failDelete = false
        assertTrue(auth.endSession(cleanup = { cleanupRuns++ }))
        assertEquals(2, cleanupRuns)
        auth.writeAuthToken(accountB)
        assertEquals("b", auth.getSelfUserIdOrNull())
    }

    @Test
    fun logoutJoinsOldAccountWorkBeforeAnotherAccountCanSignIn() = runTest {
        val auth = CommonAuthenticationManager(FakeStorage(), logger, google, api(), scope = backgroundScope)
        auth.writeAuthToken(accountA)
        val work = AccountWork(auth)
        val started = CompletableDeferred<Unit>()
        val releaseOldOperation = CompletableDeferred<Unit>()
        val writes = mutableListOf<String>()
        val old = launch {
            work.run {
                // Model a driver already inside a non-cancellable database callback.
                withContext(NonCancellable) {
                    started.complete(Unit)
                    releaseOldOperation.await()
                    writes += "a"
                }
            }
        }
        started.await()
        val logout = async { auth.endSession(cleanup = { work.stop(); writes.clear() }) }
        runCurrent()
        val signIn = async { auth.writeAuthToken(accountB) }
        runCurrent()
        assertFalse(logout.isCompleted)
        assertFalse(signIn.isCompleted)
        releaseOldOperation.complete(Unit)
        assertTrue(logout.await())
        old.join()
        signIn.await()
        work.run { writes += "b" }
        assertEquals(listOf("b"), writes)
        work.stop()
    }

    @Test
    fun stoppingAccountWorkCancelsSharedTransportEvenOnSameTokenRelogin() = runTest {
        val auth = CommonAuthenticationManager(FakeStorage(), logger, google, api(), scope = backgroundScope)
        auth.writeAuthToken(accountA)
        val work = AccountWork(auth)
        var openTransports = 0
        val old = launch {
            work.run {
                openTransports++
                try { awaitCancellation() } finally { openTransports-- }
            }
        }
        runCurrent()
        assertEquals(1, openTransports)
        assertTrue(auth.endSession(cleanup = { work.stop() }))
        old.join()
        assertEquals(0, openTransports)
        auth.writeAuthToken(accountA)
        work.run { assertEquals(0, openTransports) }
        work.stop()
    }

    @Test
    fun delayedHttpUnauthorizedCannotEndSameTokenNewSession() = runTest {
        val auth = CommonAuthenticationManager(FakeStorage(), logger, google, api(), scope = backgroundScope)
        auth.writeAuthToken(accountA)
        var requestedEnd: AuthenticationResult.Success? = null
        val late401 = checkNotNull(auth.captureUnauthorizedHandler(accountA) { requestedEnd = it })
        assertTrue(auth.endSession())
        auth.writeAuthToken(accountA)
        late401()
        assertFalse(auth.endSession(expectedSession = checkNotNull(requestedEnd)))
        assertTrue(auth.isSignedIn())
        assertEquals(accountA, auth.getAuthTokenOrNull())
    }

    @Test
    fun interruptedCleanupSurvivesFreshManagerEvenIfOldTokenStillExists() = runTest {
        val storage = FakeStorage(AuthTokenState.Authenticated(AuthTokens(accountA))).apply {
            setPendingAccountCleanup(true)
        }
        val restored = CommonAuthenticationManager(storage, logger, google, api(), scope = backgroundScope)
        assertEquals(AuthState.SessionCleanupFailed, restored.authenticationStateFlow.value)
        assertNull(restored.getAuthTokenOrNull())
        assertTrue(runCatching { restored.writeAuthToken(accountB) }.isFailure)
        assertTrue(restored.endSession(cleanup = { assertTrue(storage.hasPendingAccountCleanup()) }))
        assertFalse(storage.hasPendingAccountCleanup())
        restored.writeAuthToken(accountB)
        assertEquals(accountB, restored.getAuthTokenOrNull())
    }

    @Test
    fun preparationFailureKeepsTheOldOwnerButBlocksLoginAndSkipsDatabaseWipe() = runTest {
        val storage = FakeStorage()
        val first = CommonAuthenticationManager(storage, logger, google, api(), scope = backgroundScope)
        first.writeAuthToken(accountA)
        var wiped = false
        assertFalse(first.endSession(
            prepareCleanup = { owner ->
                assertEquals("a", owner)
                assertTrue(storage.hasPendingAccountCleanup())
                error("synthetic filesystem write failure")
            },
            cleanup = { wiped = true },
        ))
        assertFalse(wiped)
        assertNull(first.getAuthTokenOrNull())
        assertEquals(accountA, storage.getAccessToken())

        val restarted = CommonAuthenticationManager(storage, logger, google, api(), scope = backgroundScope)
        assertTrue(restarted.endSession(
            onlyIfCleanupPending = true,
            prepareCleanup = { assertEquals("a", it) },
            cleanup = { wiped = true },
        ))
        assertTrue(wiped)
        restarted.writeAuthToken(accountB)
        assertFalse(restarted.endSession(onlyIfCleanupPending = true) { error("Stale replay must not touch B") })
        assertEquals(accountB, restarted.getAuthTokenOrNull())
    }

    @Test
    fun endingSessionExposesStoredTokenOnlyToTheBoundedPushRevocation() = runTest {
        val auth = CommonAuthenticationManager(FakeStorage(), logger, google, api(), scope = backgroundScope)
        auth.writeAuthToken(accountA)
        val pushRevokeEntered = CompletableDeferred<Unit>()
        val releasePushRevoke = CompletableDeferred<Unit>()
        val logout = async {
            auth.endSession(beforeTokenRemoval = {
                withTimeout(3_000) {
                    assertEquals(accountA, auth.getAuthTokenOrNull())
                    pushRevokeEntered.complete(Unit)
                    releasePushRevoke.await()
                    assertEquals(accountA, auth.getAuthTokenOrNull())
                }
            }, cleanup = {
                assertNull(auth.getAuthTokenOrNull())
            })
        }
        pushRevokeEntered.await()
        assertEquals(AuthState.EndingSession, auth.authenticationStateFlow.value)
        assertFalse(auth.isSignedIn())
        assertNull(auth.getAuthTokenOrNull())
        releasePushRevoke.complete(Unit)
        assertTrue(logout.await())
        assertNull(auth.getAuthTokenOrNull())
    }

    @Test
    fun lateProfileSaveCannotWriteAnotherAccountsSelfCache() = runTest {
        val auth = CommonAuthenticationManager(FakeStorage(), logger, google, api(), scope = backgroundScope)
        auth.writeAuthToken(accountA)
        val lease = AccountWork(auth)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val profiles = MutableStateFlow<PublicProfile?>(null)
        val writes = mutableListOf<String>()
        val store = object : ProfileLocalStore {
            override fun observeProfile(userId: String) = profiles
            override suspend fun getProfile(userId: String) = profiles.value
            override suspend fun getLastUpdatedAt(userId: String): Long? = null
            override suspend fun upsertProfile(userId: String, profile: PublicProfile, updatedAt: Long) {
                writes += requireNotNull(profile.username).value
                profiles.value = profile
            }
            override suspend fun clearUser(userId: String) { profiles.value = null }
        }
        val remote = object : ProfileRepository {
            override suspend fun getSelfData() = error("Unexpected load")
            override suspend fun getUserProfile(userId: String) = error("Unexpected load")
            override suspend fun updateProfileMedia(kind: String, mediaUrl: String) = error("Unexpected media upload")
            override suspend fun checkUsername(username: String) = true
            override suspend fun edit(data: EditProfileData): UpdateDataResponse {
                if (data.username.value == "alice") withContext(NonCancellable) {
                    started.complete(Unit)
                    release.await()
                }
                return UpdateDataResponse.Success()
            }
        }
        val usernames = object : UsernameToIdCache {
            override fun getUserId(username: String): String? = null
            override fun put(username: String, userId: String) = Unit
            override fun clear() = Unit
        }
        val editor = AndroidProfileEditorRepository(remote, store, usernames, auth, api(), lease)
        val late = launch { editor.updateProfile("Alice", "alice", "old") }
        started.await()
        val logout = async { auth.endSession(cleanup = { lease.stop(); store.clearUser("me") }) }
        val signIn = async { auth.writeAuthToken(accountB) }
        runCurrent()
        assertFalse(logout.isCompleted)
        assertFalse(signIn.isCompleted)
        release.complete(Unit)
        assertTrue(logout.await())
        late.join()
        signIn.await()
        assertTrue(editor.updateProfile("Bob", "bobby", "new").isSuccess)
        assertEquals(listOf("bobby"), writes)
        assertEquals("bobby", profiles.value?.username?.value)
        lease.stop()
    }

    private class FakeStorage(initial: AuthTokenState = AuthTokenState.Unauthenticated) : TokenStorage {
        override val authState = MutableStateFlow(initial)
        var failWrite = false
        var failDelete = false
        private var cleanupPending = false

        override fun hasPendingAccountCleanup(): Boolean = cleanupPending
        override suspend fun setPendingAccountCleanup(pending: Boolean) { cleanupPending = pending }

        override suspend fun getAccessToken(): String? = getSyncAccessTokenOrNull()
        override fun getSyncAccessTokenOrNull(): String? = (authState.value as? AuthTokenState.Authenticated)?.tokens?.accessToken
        override suspend fun getRefreshToken(): String? = null

        override suspend fun saveTokens(accessToken: String, refreshToken: String?) {
            check(!failWrite)
            authState.value = AuthTokenState.Authenticated(AuthTokens(accessToken))
        }

        override suspend fun clearTokens() {
            authState.value = AuthTokenState.Unauthenticated
            check(!failDelete)
        }
    }

    private fun api() = object : AuthApi {
        override suspend fun getAuthTokenByGoogleIdToken(idToken: String) = AuthApiResult.Success(accountA, false)
        override suspend fun completeGoogleRegistration(pendingToken: String, data: EditProfileData, avatarUrl: String?) =
            CompleteGoogleRegistrationResult.Failure
    }

    private companion object {
        const val accountA = "test.eyJ1c2VyX2lkIjoiYSJ9.synthetic"
        const val accountB = "test.eyJ1c2VyX2lkIjoiYiJ9.synthetic"
        val google = object : GoogleOAuth {
            override suspend fun startSignIn() = Unit
            override suspend fun handleGoogleOAuthCode(code: String) = GoogleOAuthResult.Success("synthetic-google-id")
        }
        val logger = object : Logger {
            override fun d(tag: String?, message: String) = Unit
        }
    }
}
