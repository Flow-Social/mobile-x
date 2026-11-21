package me.floow.shared.profile.ui.settings

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext
import java.io.File
import coil3.SingletonImageLoader
import me.floow.domain.media.MediaDownloadController
import me.floow.shared.media.voice.VoiceMediaCacheProvider
import me.floow.shared.chats.videocircle.VideoCircleCacheProvider
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi

actual object PlatformMediaCacheManager {
    private fun getCacheDirs(context: Context): List<File> = listOf(
        File(context.cacheDir, "flow_image_cache"),
        File(context.cacheDir, "image_cache"),
        File(context.cacheDir, "chat_images"),
        File(context.cacheDir, "voice_media_downloads"),
        File(context.cacheDir, "media3_voice_cache"),
        File(context.cacheDir, "voice_media_cache"),
        File(context.cacheDir, "video_circle_media_cache"),
        File(context.cacheDir, "video_circle_downloads"),
        File(context.cacheDir, "camera_photos"),
    )

    actual suspend fun getCacheSizeBytes(): Long = withContext(Dispatchers.IO) {
        val context = GlobalContext.getOrNull()?.getOrNull<Context>() ?: return@withContext 0L
        getCacheDirs(context).sumOf { getFolderSize(it) }
    }

    @OptIn(UnstableApi::class)
    actual suspend fun clearCache() = withContext(Dispatchers.IO) {
        val context = GlobalContext.getOrNull()?.getOrNull<Context>() ?: return@withContext
        GlobalContext.getOrNull()?.getOrNull<MediaDownloadController>()?.resetAll()
        val imageLoader = SingletonImageLoader.get(context)
        imageLoader.memoryCache?.clear()
        imageLoader.diskCache?.clear()
        listOf(VoiceMediaCacheProvider(context).cache, VideoCircleCacheProvider(context).cache).forEach { cache ->
            cache.keys.toList().forEach { key -> runCatching { cache.removeResource(key) } }
        }
        val ownedByLibraries = setOf("flow_image_cache", "media3_voice_cache", "video_circle_media_cache")
        getCacheDirs(context).filterNot { it.name in ownedByLibraries }.forEach { dir ->
            runCatching {
                if (dir.exists()) {
                    dir.listFiles()?.forEach { file ->
                        file.deleteRecursively()
                    }
                }
            }
        }
    }

    private fun getFolderSize(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.listFiles()?.sumOf { getFolderSize(it) } ?: 0L
    }
}
