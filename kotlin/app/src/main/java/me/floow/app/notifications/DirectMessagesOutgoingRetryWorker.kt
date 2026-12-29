package me.floow.app.notifications

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.mapLatest
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.auth.models.AuthState
import me.floow.domain.cache.DirectChatsLocalStore
import me.floow.domain.data.repos.ChatsRepository
import me.floow.domain.utils.Logger
import org.koin.core.context.GlobalContext

class DirectMessagesOutgoingRetryWorker(
	appContext: Context,
	workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

	@OptIn(ExperimentalCoroutinesApi::class)
	override suspend fun doWork(): Result {
		val koin = GlobalContext.getKoinApplicationOrNull()?.koin ?: return Result.retry()
		val logger = koin.get<Logger>()
		val authManager = koin.get<AuthenticationManager>()
		// Await the restored session projection before treating a cold start as signed out.
		return authManager.authenticationStateFlow.filter { it != AuthState.Restoring }.mapLatest {
			if (!authManager.isSignedIn()) return@mapLatest Result.success()
			try {
				koin.get<ChatsRepository>().flushPendingOutgoingMessages(limit = 200)
				val pending = koin.get<DirectChatsLocalStore>().observeNextTextOutgoingAttempt().first()
				if (pending == null) Result.success() else Result.retry()
			} catch (cancelled: CancellationException) {
				throw cancelled
			} catch (error: Exception) {
				logger.d("DirectMessagesOutgoingRetryWorker.doWork", "Retry failed")
				Result.retry()
			}
		}.first()
	}
}
