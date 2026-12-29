package me.floow.shared.profile.ui.settings

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import coil3.SingletonImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.floow.domain.media.MediaDownloadController
import me.floow.shared.chats.videocircle.VideoCircleCacheProvider
import me.floow.shared.media.voice.VoiceMediaCacheProvider
import org.koin.core.context.GlobalContext

@OptIn(UnstableApi::class)
actual object PlatformMediaCacheManager {
    private val clearMutex = Mutex()
    actual suspend fun getCacheSizeBytes(): Long = withContext(Dispatchers.IO) {
        val koin = GlobalContext.getOrNull() ?: return@withContext 0L
        val context = koin.getOrNull<Context>() ?: return@withContext 0L
        val coil = SingletonImageLoader.get(context).diskCache?.size ?: 0L
        val downloads = koin.getOrNull<MediaDownloadController>()?.downloadCacheSizeBytes() ?: 0L
        val playback = VoiceMediaCacheProvider(context).cache.cacheSpace + VideoCircleCacheProvider(context).cache.cacheSpace
        coil + downloads + playback
    }

    actual suspend fun clearCache(): Unit = clearMutex.withLock {
        withContext(Dispatchers.IO) {
            val koin = GlobalContext.getOrNull() ?: return@withContext
            val context = koin.getOrNull<Context>() ?: return@withContext
            // Whitelist disposable providers. Cache location alone does not make
            // recorder, composer, editor or handoff files safe to evict.
            koin.getOrNull<MediaDownloadController>()?.clearDownloadCache()
            val imageLoader = SingletonImageLoader.get(context)
            imageLoader.memoryCache?.clear()
            imageLoader.diskCache?.clear()
            listOf(VoiceMediaCacheProvider(context).cache, VideoCircleCacheProvider(context).cache).forEach { cache ->
                val keys = cache.keys.toList()
                keys.forEach(cache::removeResource)
                val remaining = cache.keys
                check(keys.none { it in remaining }) { "Playback cache could not be cleared" }
            }
        }
    }
}
