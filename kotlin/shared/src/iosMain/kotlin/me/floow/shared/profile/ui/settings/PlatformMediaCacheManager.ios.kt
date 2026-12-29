package me.floow.shared.profile.ui.settings

import coil3.PlatformContext
import coil3.SingletonImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.floow.domain.media.MediaDownloadController
import org.koin.mp.KoinPlatformTools

actual object PlatformMediaCacheManager {
    private val clearMutex = Mutex()
    private fun downloads() = KoinPlatformTools.defaultContext().getOrNull()?.getOrNull<MediaDownloadController>()

    actual suspend fun getCacheSizeBytes(): Long = withContext(Dispatchers.IO) {
        val coil = SingletonImageLoader.get(PlatformContext.INSTANCE).diskCache?.size ?: 0L
        coil + (downloads()?.downloadCacheSizeBytes() ?: 0L)
    }

    actual suspend fun clearCache(): Unit = clearMutex.withLock {
        withContext(Dispatchers.IO) {
            // Do not sweep NSTemporaryDirectory or Documents: UI/recorders own
            // local drafts and prepared files there, even when they are temporary.
            downloads()?.clearDownloadCache()
            val imageLoader = SingletonImageLoader.get(PlatformContext.INSTANCE)
            imageLoader.memoryCache?.clear()
            imageLoader.diskCache?.clear()
        }
    }
}
