package me.floow.shared.auth

import me.floow.domain.auth.AuthTokenState
import me.floow.domain.auth.AuthTokens
import me.floow.domain.auth.TokenStorage

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Foundation.NSUserDefaults
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import platform.posix.memcpy
import platform.posix.uint8_tVar

actual fun createTokenStorage(): TokenStorage {
    return IosKeychainTokenStorage()
}

/**
 * iOS Keychain Token Storage implementation using Apple Security framework.
 * Securely stores access and refresh tokens in the iOS Keychain.
 */
class IosKeychainTokenStorage : TokenStorage {
    private val initialized = CompletableDeferred<Unit>()
    private val _authState = MutableStateFlow<AuthTokenState>(AuthTokenState.Loading)
    private val cachedUserId = MutableStateFlow<String?>(null)
    override val authState: StateFlow<AuthTokenState> = _authState.asStateFlow()

    private companion object {
        private const val SERVICE_NAME = "me.floow.auth"
        private const val ACCOUNT_ACCESS_TOKEN = "access_token"
        private const val ACCOUNT_REFRESH_TOKEN = "refresh_token"
        private const val ACCOUNT_USER_ID = "user_id"

        private const val PREF_ACCESS_TOKEN = "flow_auth_access_token"
        private const val PREF_REFRESH_TOKEN = "flow_auth_refresh_token"
        private const val PREF_CLEANUP_PENDING = "flow_account_cleanup_pending"
        private const val PREF_USER_ID = "flow_auth_user_id"
    }

    init {
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val access = readValue(ACCOUNT_ACCESS_TOKEN, PREF_ACCESS_TOKEN)
                if (!access.isNullOrBlank()) {
                    cachedUserId.value = JwtPayloadParser.extractUserId(access) ?: readValue(ACCOUNT_USER_ID, PREF_USER_ID)
                    _authState.value = AuthTokenState.Authenticated(
                        AuthTokens(access, readValue(ACCOUNT_REFRESH_TOKEN, PREF_REFRESH_TOKEN))
                    )
                } else {
                    _authState.value = AuthTokenState.Unauthenticated
                }
            } catch (_: Exception) {
                println("[AuthStorage] Unable to restore session from Keychain")
                _authState.value = AuthTokenState.Unauthenticated
            } finally {
                initialized.complete(Unit)
            }
        }
    }

    override suspend fun getAccessToken(): String? {
        initialized.await()
        return getSyncAccessTokenOrNull()
    }

    override fun getSyncAccessTokenOrNull(): String? =
        (authState.value as? AuthTokenState.Authenticated)?.tokens?.accessToken

    override suspend fun getRefreshToken(): String? {
        initialized.await()
        return (authState.value as? AuthTokenState.Authenticated)?.tokens?.refreshToken
    }

    override suspend fun saveTokens(accessToken: String, refreshToken: String?) {
        initialized.await()
        withContext(Dispatchers.Default) {
            require(accessToken.isNotBlank())
            val userId = JwtPayloadParser.extractUserId(accessToken)
            // Commit the required access token last. An optional write failure must not
            // leave a new session restorable behind a failed sign-in result.
            writeValue(ACCOUNT_USER_ID, PREF_USER_ID, userId)
            writeValue(ACCOUNT_REFRESH_TOKEN, PREF_REFRESH_TOKEN, refreshToken)
            writeValue(ACCOUNT_ACCESS_TOKEN, PREF_ACCESS_TOKEN, accessToken)
            cachedUserId.value = userId
            _authState.value = AuthTokenState.Authenticated(AuthTokens(accessToken, refreshToken))
        }
    }

    override fun hasPendingAccountCleanup(): Boolean = NSUserDefaults.standardUserDefaults.boolForKey(PREF_CLEANUP_PENDING)

    override suspend fun setPendingAccountCleanup(pending: Boolean) {
        val defaults = NSUserDefaults.standardUserDefaults
        defaults.setBool(pending, forKey = PREF_CLEANUP_PENDING)
        check(defaults.synchronize()) { "Unable to persist account cleanup state" }
    }

    override suspend fun clearTokens() {
        initialized.await()
        withContext(Dispatchers.Default) {
            _authState.value = AuthTokenState.Unauthenticated
            cachedUserId.value = null
            val failures = listOf(
                ACCOUNT_ACCESS_TOKEN to PREF_ACCESS_TOKEN,
                ACCOUNT_REFRESH_TOKEN to PREF_REFRESH_TOKEN,
                ACCOUNT_USER_ID to PREF_USER_ID,
            ).mapNotNull { (account, key) ->
                runCatching { writeValue(account, key, null) }.exceptionOrNull()
            }
            failures.firstOrNull()?.let { throw it }
        }
    }

    override suspend fun getUserId(): String? {
        initialized.await()
        return getSyncUserIdOrNull()
    }

    override fun getSyncUserIdOrNull(): String? = cachedUserId.value.takeIf { getSyncAccessTokenOrNull() != null }

    override suspend fun saveUserId(userId: String) {
        initialized.await()
        withContext(Dispatchers.Default) {
            if (getSyncAccessTokenOrNull() != null) {
                val normalized = userId.takeIf(String::isNotBlank)
                writeValue(ACCOUNT_USER_ID, PREF_USER_ID, normalized)
                cachedUserId.value = normalized
            }
        }
    }

    private fun readValue(account: String, prefKey: String): String? {
        readKeychain(account)?.let { return it }
        val fromPrefs = NSUserDefaults.standardUserDefaults.stringForKey(prefKey)?.takeIf(String::isNotBlank) ?: return null
        writeValue(account, prefKey, fromPrefs)
        return fromPrefs
    }

    private fun writeValue(account: String, prefKey: String, value: String?) {
        if (value == null) {
            NSUserDefaults.standardUserDefaults.removeObjectForKey(prefKey)
            check(deleteKeychain(account)) { "Unable to delete Keychain item" }
        } else {
            check(saveKeychain(account, value)) { "Unable to save Keychain item" }
            NSUserDefaults.standardUserDefaults.removeObjectForKey(prefKey)
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun saveKeychain(account: String, value: String): Boolean {
        val bytes = value.encodeToByteArray()

        return memScoped {
            val cfService = CFStringCreateWithCString(null, SERVICE_NAME, kCFStringEncodingUTF8)
            val cfAccount = CFStringCreateWithCString(null, account, kCFStringEncodingUTF8)
            val cfData = if (bytes.isNotEmpty()) {
                bytes.usePinned { pinned ->
                    CFDataCreate(null, pinned.addressOf(0).reinterpret<uint8_tVar>(), bytes.size.toLong())
                }
            } else {
                null
            }

            val matchQuery = CFDictionaryCreateMutable(null, 3, null, null)
            CFDictionarySetValue(matchQuery, kSecClass, kSecClassGenericPassword)
            CFDictionarySetValue(matchQuery, kSecAttrService, cfService)
            CFDictionarySetValue(matchQuery, kSecAttrAccount, cfAccount)

            val updateFields = CFDictionaryCreateMutable(null, 1, null, null)
            if (cfData != null) {
                CFDictionarySetValue(updateFields, kSecValueData, cfData)
            }

            var status = SecItemUpdate(matchQuery, updateFields)
            if (status == errSecItemNotFound) {
                val addQuery = CFDictionaryCreateMutable(null, 4, null, null)
                CFDictionarySetValue(addQuery, kSecClass, kSecClassGenericPassword)
                CFDictionarySetValue(addQuery, kSecAttrService, cfService)
                CFDictionarySetValue(addQuery, kSecAttrAccount, cfAccount)
                if (cfData != null) {
                    CFDictionarySetValue(addQuery, kSecValueData, cfData)
                }
                status = SecItemAdd(addQuery, null)
                CFRelease(addQuery)
            }

            if (status != errSecSuccess) {
                println("[IosKeychainTokenStorage] Keychain save error for $account: status=$status")
            }

            CFRelease(updateFields)
            CFRelease(matchQuery)
            if (cfData != null) CFRelease(cfData)
            if (cfAccount != null) CFRelease(cfAccount)
            if (cfService != null) CFRelease(cfService)

            status == errSecSuccess
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun readKeychain(account: String): String? {
        memScoped {
            val cfService = CFStringCreateWithCString(null, SERVICE_NAME, kCFStringEncodingUTF8)
            val cfAccount = CFStringCreateWithCString(null, account, kCFStringEncodingUTF8)

            val query = CFDictionaryCreateMutable(null, 5, null, null)
            CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionarySetValue(query, kSecAttrService, cfService)
            CFDictionarySetValue(query, kSecAttrAccount, cfAccount)
            CFDictionarySetValue(query, kSecReturnData, kCFBooleanTrue)
            CFDictionarySetValue(query, kSecMatchLimit, kSecMatchLimitOne)

            val result = alloc<CFTypeRefVar>()
            val status = SecItemCopyMatching(query, result.ptr)

            CFRelease(query)
            if (cfAccount != null) CFRelease(cfAccount)
            if (cfService != null) CFRelease(cfService)

            if (status == errSecSuccess && result.value != null) {
                val cfData: CFDataRef = result.value!!.reinterpret()
                val length = CFDataGetLength(cfData)
                val ptr = CFDataGetBytePtr(cfData)
                if (ptr != null && length > 0) {
                    val byteArray = ByteArray(length.toInt())
                    byteArray.usePinned { pinned ->
                        memcpy(pinned.addressOf(0), ptr, length.toULong())
                    }
                    CFRelease(cfData)
                    return byteArray.decodeToString()
                }
                CFRelease(cfData)
            } else if (status != errSecSuccess && status != errSecItemNotFound) {
                error("Unable to read Keychain item (status $status)")
            }
            return null
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun deleteKeychain(account: String): Boolean {
        return memScoped {
            val cfService = CFStringCreateWithCString(null, SERVICE_NAME, kCFStringEncodingUTF8)
            val cfAccount = CFStringCreateWithCString(null, account, kCFStringEncodingUTF8)

            val query = CFDictionaryCreateMutable(null, 3, null, null)
            CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionarySetValue(query, kSecAttrService, cfService)
            CFDictionarySetValue(query, kSecAttrAccount, cfAccount)

            val status = SecItemDelete(query)

            CFRelease(query)
            if (cfAccount != null) CFRelease(cfAccount)
            if (cfService != null) CFRelease(cfService)

            status == errSecSuccess || status == platform.Security.errSecItemNotFound
        }
    }
}
