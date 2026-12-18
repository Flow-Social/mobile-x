package me.floow.app.posts

import android.content.Context
import androidx.work.*
import me.floow.shared.media.outbox.PostOutbox
import org.koin.core.context.GlobalContext

class PendingPostsSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val koin = GlobalContext.getKoinApplicationOrNull()?.koin ?: return Result.retry()
        return if (koin.get<PostOutbox>().awaitPending()) Result.success() else Result.retry()
    }

    companion object {
        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<PendingPostsSyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("flow-posts", ExistingWorkPolicy.REPLACE, request)
        }
    }
}
