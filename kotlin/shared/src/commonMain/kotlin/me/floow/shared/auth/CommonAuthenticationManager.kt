package me.floow.shared.auth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import me.floow.domain.api.AuthApi
import me.floow.domain.api.models.AuthApiResult
import me.floow.domain.auth.AuthTokenState
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.auth.GoogleOAuth
import me.floow.domain.auth.models.AuthState
import me.floow.domain.auth.models.AuthenticationResult
import me.floow.domain.auth.models.GoogleOAuthResult
import me.floow.domain.auth.models.PendingRegistrationInitialData
import me.floow.domain.utils.Logger

data class PendingGoogleRegistration(val token: String, val initialData: PendingRegistrationInitialData?)

class CommonAuthenticationManager(
    private val tokenStorage: TokenStorage,
    private val logger: Logger,
    private val googleOAuth: GoogleOAuth?,
    private val authApi: AuthApi,
    initialRegistration: PendingGoogleRegistration? = null,
    private val persistRegistration: suspend (PendingGoogleRegistration?) -> Unit = {},
    private val onNewSessionPersisted: () -> Unit = {},
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : AuthenticationManager {
    private class PushRevocationAccess(val owner: CommonAuthenticationManager) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<PushRevocationAccess>
    }

    private val transitions = Mutex()
    private var registration = initialRegistration
    private var nextSessionGeneration = 0L
    private val state = MutableStateFlow(restoredState(tokenStorage.authState.value))
    override val authenticationStateFlow = state.asStateFlow()

    init {
        if (state.value == AuthState.Restoring) {
            scope.launch {
                tokenStorage.authState.first { it != AuthTokenState.Loading }
                transitions.withLock {
                    if (state.value == AuthState.Restoring) {
                        state.value = restoredState(tokenStorage.authState.value)
                    }
                }
            }
        }
    }

    private fun restoredState(snapshot: AuthTokenState): AuthState = when {
        tokenStorage.hasPendingAccountCleanup() -> AuthState.SessionCleanupFailed
        else -> when (snapshot) {
            AuthTokenState.Loading -> AuthState.Restoring
            is AuthTokenState.Authenticated -> signedIn(snapshot.tokens.accessToken)
            AuthTokenState.Unauthenticated -> registration?.let {
                AuthState.HasResult(AuthenticationResult.Success(it.token, isRegistration = true))
            } ?: AuthState.NoIdToken
        }
    }

    override suspend fun handleGoogleOAuthCode(code: String) {
        transitions.withLock {
            if (isSignedIn() || isEndingSession()) return
            state.value = AuthState.HandlingOAuth
            try {
                val google = googleOAuth?.handleGoogleOAuthCode(code)
                val result = (google as? GoogleOAuthResult.Success)
                    ?.let { authApi.getAuthTokenByGoogleIdToken(it.idToken) } as? AuthApiResult.Success
                when {
                    result == null -> failAuthentication()
                    result.isRegistration -> {
                        val pending = PendingGoogleRegistration(result.token, result.pendingInitialData)
                        withContext(NonCancellable) {
                            persistRegistration(pending)
                            registration = pending
                            state.value = AuthState.HasResult(AuthenticationResult.Success(result.token, isRegistration = true))
                        }
                    }
                    else -> persistSession(result.token)
                }
            } catch (cancelled: CancellationException) {
                state.value = restoredState(tokenStorage.authState.value)
                throw cancelled
            } catch (_: Exception) {
                // Storage/API exceptions are not a successful sign-in; never print credentials.
                failAuthentication()
            }
        }
    }

    override suspend fun getAuthTokenOrNull(): String? = when (state.value) {
        AuthState.Restoring -> {
            state.first { it != AuthState.Restoring }
            currentToken()
        }
        // Only the serialized, bounded push revoke can read the stored token during cleanup.
        AuthState.EndingSession -> if (coroutineContext[PushRevocationAccess]?.owner === this) {
            tokenStorage.getAccessToken().takeIf { state.value == AuthState.EndingSession }
        } else null
        else -> currentToken()
    }

    override fun getSelfUserIdOrNull(): String? {
        val token = currentToken() ?: return null
        return JwtPayloadParser.extractUserId(token) ?: tokenStorage.getSyncUserIdOrNull()
    }

    override fun saveSelfUserId(userId: String) {
        // The current server puts the account ID in every access token. Do not write a user ID
        // asynchronously outside the session transaction (it could land after logout).
    }

    override fun isSignedIn(): Boolean = currentToken() != null
    override fun hasPendingRegistration(): Boolean =
        ((state.value as? AuthState.HasResult)?.authenticationResult as? AuthenticationResult.Success)
            ?.isRegistration == true

    override fun getPendingRegistrationTokenOrNull(): String? = registration?.token?.takeIf { hasPendingRegistration() }
    override fun getPendingRegistrationInitialDataOrNull(): PendingRegistrationInitialData? =
        registration?.initialData?.takeIf { hasPendingRegistration() }

    override suspend fun startGoogleAuthentication() {
        transitions.withLock {
            if (isSignedIn() || isEndingSession()) return
            try {
                checkNotNull(googleOAuth).startSignIn()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failAuthentication()
            }
        }
    }

    override suspend fun writeAuthToken(token: String) {
        transitions.withLock {
            check(!isEndingSession()) { "Account cleanup has not completed" }
            check(currentToken() == null || currentToken() == token) { "Sign out before switching accounts" }
            persistSession(token)
        }
    }

    override suspend fun completePendingRegistration(pendingToken: String, token: String): Boolean =
        transitions.withLock {
            if (getPendingRegistrationTokenOrNull() != pendingToken) return@withLock false
            persistSession(token)
            true
        }

    override suspend fun clearPendingRegistration() {
        transitions.withLock {
            if (isSignedIn() || isEndingSession()) return
            persistRegistration(null)
            registration = null
            state.value = restoredState(tokenStorage.authState.value)
        }
    }

    override suspend fun clearAuth() {
        endSession()
    }

    internal suspend fun endSession(
        expectedSession: AuthenticationResult.Success? = null,
        onlyIfCleanupPending: Boolean = false,
        beforeTokenRemoval: suspend () -> Unit = {},
        prepareCleanup: (suspend (owner: String?) -> Unit)? = null,
        cleanup: suspend () -> Unit = {},
    ): Boolean = withContext(NonCancellable) {
        transitions.withLock {
            if (expectedSession != null && currentSession() != expectedSession) return@withLock false
            if (onlyIfCleanupPending && state.value != AuthState.SessionCleanupFailed &&
                !tokenStorage.hasPendingAccountCleanup()
            ) return@withLock false
            val signedInToken = currentToken()
            state.value = AuthState.EndingSession
            try {
                // Persist the intent before removing credentials or modifying account rows.
                tokenStorage.setPendingAccountCleanup(true)
            } catch (_: Exception) {
                state.value = AuthState.SessionCleanupFailed
                logger.d("Authentication", "Unable to persist account cleanup intent")
                return@withLock false
            }
            if (prepareCleanup != null) {
                try {
                    // The departure owner still exists in durable auth storage. Keep
                    // credentials intact (but inaccessible) until the file plan is safe.
                    val departingToken = signedInToken ?: tokenStorage.getAccessToken()
                    val owner = departingToken?.let(JwtPayloadParser::extractUserId) ?: tokenStorage.getUserId()
                    prepareCleanup(owner)
                } catch (_: Exception) {
                    state.value = AuthState.SessionCleanupFailed
                    logger.d("Authentication", "Unable to prepare account cleanup")
                    return@withLock false
                }
            }
            var failure: Exception? = null
            suspend fun step(block: suspend () -> Unit) {
                try {
                    block()
                } catch (error: Exception) {
                    if (failure == null) failure = error else failure?.addSuppressed(error)
                }
            }
            step {
                withContext(PushRevocationAccess(this@CommonAuthenticationManager)) { beforeTokenRemoval() }
            }
            step { tokenStorage.clearTokens() }
            registration = null
            step { persistRegistration(null) }
            step(cleanup)
            if (failure == null) step { tokenStorage.setPendingAccountCleanup(false) }
            state.value = if (failure == null) AuthState.NoIdToken else AuthState.SessionCleanupFailed
            if (failure != null) logger.d("Authentication", "Account cleanup did not complete")
            failure == null
        }
    }

    private suspend fun persistSession(token: String) = withContext(NonCancellable) {
        // Publish only after storage acknowledges the write. A pending token cannot replace
        // an active session, and a delayed response cannot bypass a running account cleanup.
        tokenStorage.saveTokens(token)
        registration = null
        try {
            persistRegistration(null)
            onNewSessionPersisted()
        } catch (_: Exception) {
            // Access token is already durable; it also takes precedence over legacy pending data on launch.
            logger.d("Authentication", "Unable to update legacy registration metadata")
        }
        if (currentToken() != token) nextSessionGeneration += 1
        state.value = signedIn(token)
    }

    private fun failAuthentication() {
        logger.d("Authentication", "Sign-in failed")
        state.value = if (registration != null) {
            restoredState(tokenStorage.authState.value)
        } else AuthState.HasResult(AuthenticationResult.Failure)
    }

    private fun signedIn(token: String) = AuthState.HasResult(
        AuthenticationResult.Success(token, isRegistration = false, sessionGeneration = nextSessionGeneration)
    )

    internal fun currentSession(): AuthenticationResult.Success? = ((state.value as? AuthState.HasResult)?.authenticationResult
        as? AuthenticationResult.Success)?.takeUnless { it.isRegistration }

    internal fun currentToken(): String? = currentSession()?.token

    fun captureUnauthorizedHandler(token: String, onUnauthorized: (AuthenticationResult.Success) -> Unit): (() -> Unit)? {
        val expected = currentSession()?.takeIf { it.token == token } ?: return null
        return { onUnauthorized(expected) }
    }

    private fun isEndingSession() = state.value == AuthState.EndingSession || state.value == AuthState.SessionCleanupFailed
}
