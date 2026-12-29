package me.floow.app.notifications

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.auth.models.AuthState
import me.floow.shared.chats.uilogic.direct.ChatThreadRepository
import org.koin.core.context.GlobalContext

/** Both foreground and background flush the account-scoped Room queue. */
class DirectMessagesReadSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        val koin = GlobalContext.getKoinApplicationOrNull()?.koin ?: return Result.retry()
        val auth = koin.get<AuthenticationManager>()
        if (auth.authenticationStateFlow.value == AuthState.Restoring) return Result.retry()
        if (!auth.isSignedIn()) return Result.success()
        val accountId = auth.getSelfUserIdOrNull() ?: return Result.retry()
        return if (koin.get<ChatThreadRepository>().flushPendingReads(accountId)) {
            Result.success()
        } else Result.retry()
    }
}
