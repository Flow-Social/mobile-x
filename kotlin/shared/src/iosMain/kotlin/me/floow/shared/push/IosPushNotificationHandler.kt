package me.floow.shared.push

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.auth.models.AuthState
import me.floow.domain.auth.models.AuthenticationResult
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSLocale
import platform.Foundation.NSTimeZone
import platform.Foundation.NSUserDefaults
import platform.Foundation.currentLocale
import platform.Foundation.languageCode
import platform.Foundation.localTimeZone

private object IosPushNotificationHandler {
    private const val tokenKey = "flow_apns_device_token"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val token = MutableStateFlow(NSUserDefaults.standardUserDefaults.stringForKey(tokenKey))
    private var registration: Job? = null

    @OptIn(ExperimentalForeignApi::class)
    fun onTokenReceived(deviceToken: NSData) {
        val length = deviceToken.length.toInt()
        val bytes = deviceToken.bytes?.reinterpret<kotlinx.cinterop.ByteVar>() ?: return
        val hex = buildString(length * 2) {
            for (i in 0 until length) append((bytes[i].toInt() and 0xff).toString(16).padStart(2, '0'))
        }
        if (hex.isEmpty()) return
        NSUserDefaults.standardUserDefaults.setObject(hex, forKey = tokenKey)
        token.value = hex
        start()
    }

    fun start() {
        if (registration?.isActive == true) return
        val koin = KoinPlatformTools.defaultContext().getOrNull() ?: return
        val registrar = koin.getOrNull<PushTokenRegistrar>() ?: return
        val auth = koin.getOrNull<AuthenticationManager>() ?: return
        token.value?.let(registrar::rememberDeviceToken)
        val version = NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: "1.0.0"
        registration = scope.launch {
            combine(auth.authenticationStateFlow, token) { state, deviceToken ->
                val result = (state as? AuthState.HasResult)?.authenticationResult as? AuthenticationResult.Success
                result?.takeUnless { it.isRegistration }?.token to deviceToken
            }.collectLatest { (session, deviceToken) ->
                deviceToken?.let(registrar::rememberDeviceToken)
                if (session == null || deviceToken == null) return@collectLatest
                var retryMs = 1_000L
                while (auth.isSignedIn()) {
                    if (registrar.register(deviceToken, "ios", version, NSLocale.currentLocale.languageCode, NSTimeZone.localTimeZone.name)) {
                        break
                    }
                    delay(retryMs)
                    retryMs = (retryMs * 2).coerceAtMost(60_000)
                }
            }
        }
    }
}

fun onIosPushTokenReceived(deviceToken: NSData) {
    IosPushNotificationHandler.onTokenReceived(deviceToken)
}

fun flushPendingIosPushToken() {
    IosPushNotificationHandler.start()
}
