package me.floow.app.push

import android.content.Context
import android.content.res.Configuration
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.google.android.gms.tasks.Tasks
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.floow.domain.auth.models.AuthState
import me.floow.shared.push.PushTokenRegistrar
import java.util.concurrent.TimeUnit
import me.floow.app.BuildConfig
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.utils.Logger
import org.koin.core.context.GlobalContext
import java.util.Locale
import java.util.TimeZone

class PushTokenSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val koin = GlobalContext.getKoinApplicationOrNull()?.koin ?: return Result.retry()
        val logger = koin.get<Logger>()
        val authenticationManager = koin.get<AuthenticationManager>()
        val ready = withTimeoutOrNull(5_000) {
            authenticationManager.authenticationStateFlow.first { it != AuthState.Restoring }
        }
        if (ready == null) return Result.retry()
        if (!authenticationManager.isSignedIn()) return Result.success()

        val token = try {
            withContext(Dispatchers.IO) {
                Tasks.await(FirebaseMessaging.getInstance().token, 10, TimeUnit.SECONDS)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            logger.d("PushTokenSyncWorker", "Could not obtain current FCM token")
            return Result.retry()
        }
        if (token.isBlank()) return Result.retry()
        PushTokenStorage.save(applicationContext, token)

        val registrar = koin.getOrNull<PushTokenRegistrar>() ?: return Result.retry()
        val success = registrar.register(
            token = token,
            platform = "android",
            appVersion = BuildConfig.VERSION_NAME,
            locale = resolveLocaleTag(applicationContext.resources.configuration),
            timezone = TimeZone.getDefault().id,
        )
        return if (success) {
            Result.success()
        } else {
            logger.d("PushTokenSyncWorker.doWork", "Push token register failed")
            Result.retry()
        }
    }

    private fun resolveLocaleTag(configuration: Configuration): String? {
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
            configuration.locales.get(0)?.toLanguageTag()
        } else {
            @Suppress("DEPRECATION")
            configuration.locale?.let(Locale::toLanguageTag)
        }
    }
}
