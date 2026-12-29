package me.floow.shared.login.auth

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.auth.models.AuthState
import me.floow.domain.auth.models.AuthenticationResult
import me.floow.shared.login.uilogic.AuthRepository
import me.floow.shared.login.uilogic.AuthRepositoryState

class AndroidAuthRepository(
    @Suppress("UNUSED_PARAMETER") context: Context,
    private val authenticationManager: AuthenticationManager,
) : AuthRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow(
        when {
            authenticationManager.hasPendingRegistration() -> AuthRepositoryState.PendingRegistration
            authenticationManager.isSignedIn() -> AuthRepositoryState.Authenticated
            else -> AuthRepositoryState.Idle
        }
    )
    override val state: StateFlow<AuthRepositoryState> = _state

    init {
        scope.launch {
            authenticationManager.authenticationStateFlow.collect { authState ->
                when (authState) {
                    AuthState.NoIdToken -> {
                        if (!authenticationManager.isSignedIn() && !authenticationManager.hasPendingRegistration()) {
                            _state.update { AuthRepositoryState.Idle }
                        }
                    }

                    AuthState.HandlingOAuth -> {
                        _state.update { AuthRepositoryState.Loading }
                    }

                    is AuthState.HasResult -> {
                        handleAuthenticationResult(authState.authenticationResult)
                    }
                }
            }
        }
    }

    override suspend fun signInWithGoogle() {
        _state.update { AuthRepositoryState.Loading }
        authenticationManager.startGoogleAuthentication()
    }

    override suspend fun resumeAuthorization() {
        if (!authenticationManager.isSignedIn() && !authenticationManager.hasPendingRegistration()) {
            val authState = authenticationManager.authenticationStateFlow.value
            if (authState !is AuthState.HandlingOAuth) {
                _state.update { AuthRepositoryState.Idle }
            }
        }
    }

    private fun handleAuthenticationResult(result: AuthenticationResult) {
        when (result) {
            is AuthenticationResult.Success -> {
                _state.update {
                    if (result.isRegistration) {
                        AuthRepositoryState.PendingRegistration
                    } else {
                        AuthRepositoryState.Authenticated
                    }
                }
            }

            AuthenticationResult.Failure -> {
                _state.update { AuthRepositoryState.Error("Login failed") }
            }
        }
    }
}
