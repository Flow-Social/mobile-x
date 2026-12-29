package me.floow.shared.auth

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.floow.domain.auth.AuthTokenState
import me.floow.domain.auth.AuthTokens
import me.floow.domain.auth.TokenStorage
import org.koin.mp.KoinPlatformTools
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object AndroidTokenContext {
    private var appContext: Context? = null

    fun set(context: Context) {
        appContext = context.applicationContext
    }

    fun get(): Context? = appContext
}

actual fun createTokenStorage(): TokenStorage {
    val context = AndroidTokenContext.get()
        ?: KoinPlatformTools.defaultContext().getOrNull()?.getOrNull<Context>()
    return if (context != null) {
        AndroidKeystoreTokenStorage(context)
    } else {
        InMemoryTokenStorage()
    }
}

class AndroidKeystoreTokenStorage(
    private val context: Context,
) : TokenStorage {

    private companion object {
        private const val PREFS_NAME = "me.floow.secure_auth_tokens"
        private const val LEGACY_AUTH_PREFS = "flowme.auth"
        private const val LEGACY_AUTH_TOKEN_KEY = "authToken"
        private const val KEY_ACCESS_TOKEN = "access_token_enc"
        private const val KEY_REFRESH_TOKEN = "refresh_token_enc"
        private const val KEY_IV_ACCESS = "access_token_iv"
        private const val KEY_IV_REFRESH = "refresh_token_iv"
        private const val KEY_CLEANUP_PENDING = "account_cleanup_pending"
        private const val KEY_USER_ID = "user_id"
        private const val KEY_ALIAS = "me.floow.auth.tokens.v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_LENGTH = 128
    }

    private val initialized = CompletableDeferred<Unit>()
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val legacyPrefs = context.getSharedPreferences(LEGACY_AUTH_PREFS, Context.MODE_PRIVATE)

    private val _authState = MutableStateFlow<AuthTokenState>(AuthTokenState.Loading)
    override val authState: StateFlow<AuthTokenState> = _authState.asStateFlow()

    init {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                var access = readDecrypted(KEY_ACCESS_TOKEN, KEY_IV_ACCESS)
                val legacyToken = legacyPrefs.getString(LEGACY_AUTH_TOKEN_KEY, null)
                if (access.isNullOrBlank() && !legacyToken.isNullOrBlank()) {
                    persistAccess(legacyToken, refreshToken = null)
                    access = legacyToken
                    if (!legacyPrefs.edit().remove(LEGACY_AUTH_TOKEN_KEY).commit()) {
                        android.util.Log.w("AuthStorage", "Legacy token removal did not persist")
                    }
                }
                _authState.value = access?.takeIf(String::isNotBlank)?.let {
                    AuthTokenState.Authenticated(AuthTokens(it, readDecrypted(KEY_REFRESH_TOKEN, KEY_IV_REFRESH)))
                } ?: AuthTokenState.Unauthenticated
            } catch (_: Exception) {
                android.util.Log.w("AuthStorage", "Unable to restore session from Keystore")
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
        withContext(Dispatchers.IO) {
            require(accessToken.isNotBlank())
            persistAccess(accessToken, refreshToken)
            if (!legacyPrefs.edit().remove(LEGACY_AUTH_TOKEN_KEY).commit()) {
                android.util.Log.w("AuthStorage", "Legacy token removal did not persist")
            }
            _authState.value = AuthTokenState.Authenticated(AuthTokens(accessToken, refreshToken))
        }
    }

    private fun persistAccess(accessToken: String, refreshToken: String?) {
        val (encrypted, iv) = encrypt(accessToken)
        val refresh = refreshToken?.let(::encrypt)
        val saved = prefs.edit()
            .putString(KEY_ACCESS_TOKEN, encrypted)
            .putString(KEY_IV_ACCESS, iv)
            .putString(KEY_USER_ID, JwtPayloadParser.extractUserId(accessToken))
            .putString(KEY_REFRESH_TOKEN, refresh?.first)
            .putString(KEY_IV_REFRESH, refresh?.second)
            .commit()
        check(saved) { "Unable to persist encrypted session" }
    }

    override fun hasPendingAccountCleanup(): Boolean = prefs.getBoolean(KEY_CLEANUP_PENDING, false)

    override suspend fun setPendingAccountCleanup(pending: Boolean) {
        withContext(Dispatchers.IO) {
            check(prefs.edit().putBoolean(KEY_CLEANUP_PENDING, pending).commit()) {
                "Unable to persist account cleanup state"
            }
        }
    }

    override suspend fun clearTokens() {
        initialized.await()
        withContext(Dispatchers.IO) {
            _authState.value = AuthTokenState.Unauthenticated
            val cleared = prefs.edit().remove(KEY_ACCESS_TOKEN).remove(KEY_IV_ACCESS)
                .remove(KEY_REFRESH_TOKEN).remove(KEY_IV_REFRESH).remove(KEY_USER_ID).commit()
            val legacyCleared = legacyPrefs.edit().remove(LEGACY_AUTH_TOKEN_KEY).remove("authUserId").commit()
            check(cleared && legacyCleared) { "Unable to remove encrypted session" }
        }
    }

    override suspend fun getUserId(): String? {
        initialized.await()
        return getSyncUserIdOrNull()
    }

    override fun getSyncUserIdOrNull(): String? {
        val access = getSyncAccessTokenOrNull() ?: return null
        return JwtPayloadParser.extractUserId(access) ?: prefs.getString(KEY_USER_ID, null)
    }

    override suspend fun saveUserId(userId: String) {
        initialized.await()
        withContext(Dispatchers.IO) {
            if (getSyncAccessTokenOrNull() != null) {
                check(prefs.edit().putString(KEY_USER_ID, userId.takeIf(String::isNotBlank)).commit())
            }
        }
    }

    private fun readDecrypted(keyData: String, keyIv: String): String? {
        val enc = prefs.getString(keyData, null) ?: return null
        val iv = prefs.getString(keyIv, null) ?: return null
        return decrypt(enc, iv)
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()

        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encrypt(plainText: String): Pair<String, String> {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val encryptedBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val encString = Base64.encodeToString(encryptedBytes, Base64.NO_WRAP)
        val ivString = Base64.encodeToString(iv, Base64.NO_WRAP)
        return Pair(encString, ivString)
    }

    private fun decrypt(encryptedBase64: String, ivBase64: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val iv = Base64.decode(ivBase64, Base64.NO_WRAP)
        val encryptedBytes = Base64.decode(encryptedBase64, Base64.NO_WRAP)
        val spec = GCMParameterSpec(GCM_TAG_LENGTH, iv)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), spec)
        val decryptedBytes = cipher.doFinal(encryptedBytes)
        return String(decryptedBytes, Charsets.UTF_8)
    }
}
