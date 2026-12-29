package me.floow.shared.push

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.data.UpdateDataResponse
import me.floow.domain.data.repos.PushTokensRepository
import me.floow.domain.utils.Logger

interface PushTokenRegistrar {
    suspend fun register(
        token: String,
        platform: String,
        appVersion: String = "1.0.0",
        locale: String? = null,
        timezone: String? = null,
    ): Boolean

    fun rememberDeviceToken(token: String) {}

    suspend fun revoke(token: String = ""): Boolean
}

class PushTokenRegistrarImpl(
    private val repository: PushTokensRepository,
    private val logger: Logger,
    private val auth: AuthenticationManager,
    private val persistedDeviceToken: () -> String? = { null },
) : PushTokenRegistrar {
    private val lock = Mutex()
    private val knownToken = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    override fun rememberDeviceToken(token: String) {
        if (token.isNotBlank()) knownToken.value = token
    }

    override suspend fun register(
        token: String,
        platform: String,
        appVersion: String,
        locale: String?,
        timezone: String?,
    ): Boolean = lock.withLock {
        if (token.isBlank() || !auth.isSignedIn()) return@withLock false
        rememberDeviceToken(token)
        val result = repository.registerToken(token, appVersion, locale, timezone, platform)
        if (result !is UpdateDataResponse.Success) {
            logger.d("PushTokenRegistrar", "Push registration failed for $platform")
        }
        result is UpdateDataResponse.Success
    }

    override suspend fun revoke(token: String): Boolean = lock.withLock {
        val target = token.ifBlank { knownToken.value ?: persistedDeviceToken().orEmpty() }
        if (target.isBlank()) return@withLock true
        repository.revokeToken(target) is UpdateDataResponse.Success
    }
}
