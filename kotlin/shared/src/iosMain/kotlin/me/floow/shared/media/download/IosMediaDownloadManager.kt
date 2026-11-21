package me.floow.shared.media.download

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.isSuccess
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import me.floow.domain.media.DownloadableMediaType
import me.floow.domain.media.MediaDownloadController
import me.floow.domain.media.MediaDownloadPriority
import me.floow.domain.media.MediaDownloadState
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSData
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUserDomainMask
import platform.Foundation.closeFile
import platform.Foundation.create
import platform.Foundation.fileHandleForWritingAtPath
import platform.Foundation.writeData
import me.floow.shared.profile.ui.settings.CommonMediaAutoDownloadSettings
import me.floow.domain.settings.AutoDownloadPreset
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_get_status
import platform.Network.nw_path_status_satisfied
import platform.Network.nw_path_uses_interface_type
import platform.Network.nw_interface_type_wifi
import platform.Network.nw_interface_type_cellular
import platform.darwin.dispatch_get_main_queue

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class IosMediaDownloadManager(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : MediaDownloadController {

    private val httpClient = HttpClient(Darwin)

    private val _states = MutableStateFlow<Map<String, MediaDownloadState>>(emptyMap())
    override val states: StateFlow<Map<String, MediaDownloadState>> = _states.asStateFlow()

    private val activeJobs = mutableMapOf<String, Job>()
    private val downloadLimit = Semaphore(3)
    private val fileManager = NSFileManager.defaultManager
    private var networkKind = 0 // Unknown is deliberately treated as disallowed.
    private val networkMonitor = nw_path_monitor_create().also { monitor ->
        nw_path_monitor_set_update_handler(monitor) { path ->
            networkKind = when {
                nw_path_get_status(path) != nw_path_status_satisfied -> 0
                nw_path_uses_interface_type(path, nw_interface_type_wifi) -> 1
                nw_path_uses_interface_type(path, nw_interface_type_cellular) -> 2
                else -> 0
            }
        }
        nw_path_monitor_set_queue(monitor, dispatch_get_main_queue())
        nw_path_monitor_start(monitor)
    }

    private val cacheBaseDir: String by lazy {
        val caches = (NSSearchPathForDirectoriesInDomains(
            NSCachesDirectory,
            NSUserDomainMask,
            true
        ).firstOrNull() as? String) ?: NSTemporaryDirectory()
        val path = if (caches.endsWith("/")) "${caches}flow_media_cache/" else "$caches/flow_media_cache/"
        fileManager.createDirectoryAtPath(path, withIntermediateDirectories = true, attributes = null, error = null)
        path
    }

    override fun getDownloadState(url: String): MediaDownloadState {
        val current = _states.value[url]
        if (current != null) {
            if (current is MediaDownloadState.Completed) {
                if (!fileManager.fileExistsAtPath(current.localPath)) {
                    _states.update { it - url }
                    return MediaDownloadState.Idle
                }
            }
            return current
        }

        for (type in DownloadableMediaType.values()) {
            val targetPath = getTargetFilePath(url, type)
            if (fileManager.fileExistsAtPath(targetPath)) {
                val completed = MediaDownloadState.Completed(targetPath)
                _states.update { it + (url to completed) }
                return completed
            }
        }
        return MediaDownloadState.Idle
    }

    override fun isDownloaded(url: String, mediaType: DownloadableMediaType): Boolean {
        val path = getTargetFilePath(url, mediaType)
        return fileManager.fileExistsAtPath(path)
    }

    override fun getLocalPathIfDownloaded(url: String, mediaType: DownloadableMediaType): String? {
        val path = getTargetFilePath(url, mediaType)
        if (fileManager.fileExistsAtPath(path)) {
            if (_states.value[url] !is MediaDownloadState.Completed) {
                _states.update { it + (url to MediaDownloadState.Completed(path)) }
            }
            return path
        }
        return null
    }

    override fun registerLocalFile(url: String, localPath: String, mediaType: DownloadableMediaType) {
        if (url.isBlank() || localPath.isBlank()) return
        val cleanPath = if (localPath.startsWith("file://")) localPath.removePrefix("file://") else localPath
        if (!fileManager.fileExistsAtPath(cleanPath)) return

        activeJobs.remove(url)?.cancel()

        val targetPath = getTargetFilePath(url, mediaType)
        if (cleanPath != targetPath) {
            fileManager.removeItemAtPath(targetPath, error = null)
            fileManager.copyItemAtPath(cleanPath, toPath = targetPath, error = null)
        }
        val finalPath = if (fileManager.fileExistsAtPath(targetPath)) targetPath else cleanPath
        _states.update { it + (url to MediaDownloadState.Completed(finalPath)) }
    }

    override fun enqueue(url: String, mediaType: DownloadableMediaType, priority: MediaDownloadPriority) {
        if (url.isBlank() || url.startsWith("file://")) return

        val targetPath = getTargetFilePath(url, mediaType)
        if (fileManager.fileExistsAtPath(targetPath)) {
            _states.update { it + (url to MediaDownloadState.Completed(targetPath)) }
            return
        }

        if (activeJobs.containsKey(url)) return

        _states.update { it + (url to MediaDownloadState.Downloading(0f, 0L, 0L)) }

        val job = scope.launch(Dispatchers.IO) { downloadLimit.withPermit {
            val tempPath = "$targetPath.tmp"
            try {
                val effectiveUrl = when {
                    url.startsWith("//") -> "https:$url"
                    url.startsWith("/") -> "https://floow.me$url"
                    else -> url
                }

                fileManager.removeItemAtPath(tempPath, error = null)
                fileManager.createFileAtPath(tempPath, contents = null, attributes = null)
                val handle = NSFileHandle.fileHandleForWritingAtPath(tempPath)
                    ?: error("Failed to open file for writing at $tempPath")

                try {
                    httpClient.prepareGet(effectiveUrl).execute { response ->
                        if (!response.status.isSuccess()) {
                            error("HTTP ${response.status.value} from $effectiveUrl")
                        }
                        val channel = response.bodyAsChannel()
                        val buffer = ByteArray(64 * 1024)
                        val expected = response.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: -1L
                        val maxBytes = 100L * 1024L * 1024L
                        if (expected > maxBytes) error("Download exceeds size limit")
                        var total = 0L
                        while (!channel.isClosedForRead) {
                            val read = channel.readAvailable(buffer, 0, buffer.size)
                            if (read <= 0) break
                            total += read
                            if (total > maxBytes) error("Download exceeds size limit")
                            autoreleasepool {
                                val chunkData = buffer.usePinned { pinned ->
                                    NSData.create(bytes = pinned.addressOf(0), length = read.toULong())
                                }
                                handle.writeData(chunkData)
                            }
                            val progress = if (expected > 0) (total.toFloat() / expected).coerceIn(0f, 1f) else 0f
                            _states.update { it + (url to MediaDownloadState.Downloading(progress, total, expected)) }
                        }
                        if (total == 0L || (expected > 0 && total != expected)) error("Incomplete download")
                    }
                } finally {
                    handle.closeFile()
                }

                fileManager.removeItemAtPath(targetPath, error = null)
                val moved = fileManager.moveItemAtPath(tempPath, toPath = targetPath, error = null)
                if (!moved || !fileManager.fileExistsAtPath(targetPath)) {
                    error("Failed to move temporary file from $tempPath to $targetPath")
                }

                _states.update { it + (url to MediaDownloadState.Completed(targetPath)) }
            } catch (e: CancellationException) {
                fileManager.removeItemAtPath(tempPath, error = null)
                throw e
            } catch (e: Exception) {
                fileManager.removeItemAtPath(tempPath, error = null)
                if (priority == MediaDownloadPriority.BACKGROUND) {
                    _states.update { it - url }
                } else {
                    _states.update { it + (url to MediaDownloadState.Failed(e.message ?: "Download failed")) }
                }
            } finally {
                activeJobs.remove(url)
            }
        } }
        activeJobs[url] = job
    }

    override fun enqueueAutoDownload(url: String, mediaType: DownloadableMediaType, sizeBytes: Long) {
        val config = CommonMediaAutoDownloadSettings.config.value
        if (config.preset == AutoDownloadPreset.DISABLED || sizeBytes <= 0L) return
        val limit = when (mediaType) {
            DownloadableMediaType.PHOTO -> config.maxPhotoBytes
            DownloadableMediaType.VOICE -> config.maxVoiceBytes
            DownloadableMediaType.VIDEO_CIRCLE -> config.maxVideoBytes
        }
        if (sizeBytes > limit) return
        // NWPath does not expose roaming status. Require roaming permission for
        // cellular downloads until that status is available from the platform.
        if (networkKind == 1 && !config.wifiEnabled) return
        if (networkKind == 2 && (!config.cellularEnabled || !config.roamingEnabled)) return
        if (networkKind == 0) return
        enqueue(url, mediaType, MediaDownloadPriority.BACKGROUND)
    }

    override fun cancel(url: String) {
        activeJobs.remove(url)?.cancel()
        _states.update { it - url }
    }

    override fun resetAll() {
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
        _states.value = emptyMap()
    }

    private fun getTargetFilePath(url: String, mediaType: DownloadableMediaType): String {
        val ext = when (mediaType) {
            DownloadableMediaType.PHOTO -> ".jpg"
            DownloadableMediaType.VOICE -> ".ogg"
            DownloadableMediaType.VIDEO_CIRCLE -> ".mp4"
        }
        val safeHash = (url.hashCode().toLong() and 0xFFFFFFFFL).toString(16)
        return "${cacheBaseDir}media_${safeHash}$ext"
    }
}
