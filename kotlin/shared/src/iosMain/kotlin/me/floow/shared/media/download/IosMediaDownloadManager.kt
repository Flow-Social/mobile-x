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
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.floow.domain.media.DownloadableMediaType
import me.floow.domain.media.MediaDownloadController
import me.floow.domain.media.MediaCacheBudget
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
import platform.Foundation.NSFileSize
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSDate
import platform.Foundation.NSNumber
import platform.Foundation.NSLock
import platform.Foundation.timeIntervalSince1970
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
import platform.CoreCrypto.CC_SHA256

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class IosMediaDownloadManager(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : MediaDownloadController {

    private val httpClient = HttpClient(Darwin)

    private val _states = MutableStateFlow<Map<String, MediaDownloadState>>(emptyMap())
    override val states: StateFlow<Map<String, MediaDownloadState>> = _states.asStateFlow()

    private val activeJobs = mutableMapOf<String, Job>()
    private val jobsLock = NSLock()
    private val pendingAutoDownloads = linkedMapOf<String, Pair<DownloadableMediaType, Long>>()
    private val downloadLimit = Semaphore(3)
    private val cacheTrimMutex = Mutex()
    private val fileCacheLimitBytes = MediaCacheBudget.DOWNLOADS_BYTES
    private var clearingDownloads = false
    private val fileManager = NSFileManager.defaultManager
    private val networkKind = MutableStateFlow(0) // Unknown is deliberately treated as disallowed.
    private val networkMonitor = nw_path_monitor_create().also { monitor ->
        nw_path_monitor_set_update_handler(monitor) { path ->
            networkKind.value = when {
                nw_path_get_status(path) != nw_path_status_satisfied -> 0
                nw_path_uses_interface_type(path, nw_interface_type_wifi) -> 1
                nw_path_uses_interface_type(path, nw_interface_type_cellular) -> 2
                else -> 0
            }
            if (networkKind.value != 0) {
                val pending = withJobsLock { pendingAutoDownloads.toMap().also { pendingAutoDownloads.clear() } }
                pending.forEach { (url, request) -> enqueueAutoDownload(url, request.first, request.second) }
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
                if (!isUsableFile(current.localPath)) {
                    _states.update { it - url }
                    return MediaDownloadState.Idle
                }
            }
            return current
        }

        for (type in DownloadableMediaType.values()) {
            val targetPath = getTargetFilePath(url, type)
            if (isUsableFile(targetPath)) {
                fileManager.setAttributes(mapOf(NSFileModificationDate to NSDate()), ofItemAtPath = targetPath, error = null)
                val completed = MediaDownloadState.Completed(targetPath)
                _states.update { it + (url to completed) }
                return completed
            }
        }
        return MediaDownloadState.Idle
    }

    override fun isDownloaded(url: String, mediaType: DownloadableMediaType): Boolean {
        val path = getTargetFilePath(url, mediaType)
        return isUsableFile(path)
    }

    override fun getLocalPathIfDownloaded(url: String, mediaType: DownloadableMediaType): String? {
        val path = getTargetFilePath(url, mediaType)
        if (isUsableFile(path)) {
            fileManager.setAttributes(mapOf(NSFileModificationDate to NSDate()), ofItemAtPath = path, error = null)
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
        if (!isUsableFile(cleanPath)) return

        val targetPath = getTargetFilePath(url, mediaType)
        val accepted = withJobsLock {
            if (clearingDownloads) return@withJobsLock false
            activeJobs.remove(url)?.cancel()
            if (cleanPath != targetPath && !isUsableFile(targetPath)) {
                fileManager.removeItemAtPath(targetPath, error = null)
                fileManager.copyItemAtPath(cleanPath, toPath = targetPath, error = null)
            }
            val finalPath = if (isUsableFile(targetPath)) targetPath else cleanPath
            _states.update { it + (url to MediaDownloadState.Completed(finalPath)) }
            true
        }
        if (!accepted) return
        scope.launch(Dispatchers.IO) { trimFileCache(targetPath) }
    }

    override fun enqueue(url: String, mediaType: DownloadableMediaType, priority: MediaDownloadPriority) {
        if (url.isBlank() || url.startsWith("file://")) return

        val targetPath = getTargetFilePath(url, mediaType)
        if (isUsableFile(targetPath)) {
            fileManager.setAttributes(mapOf(NSFileModificationDate to NSDate()), ofItemAtPath = targetPath, error = null)
            _states.update { it + (url to MediaDownloadState.Completed(targetPath)) }
            return
        }

        val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
          try { downloadLimit.withPermit {
            val tempPath = "$targetPath.${kotlin.random.Random.nextLong().toULong()}.tmp"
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
                        val absoluteMaxBytes = 100L * 1024L * 1024L
                        val config = CommonMediaAutoDownloadSettings.config.value
                        val autoLimit = when (mediaType) {
                            DownloadableMediaType.PHOTO -> config.maxPhotoBytes
                            DownloadableMediaType.VOICE -> config.maxVoiceBytes
                            DownloadableMediaType.VIDEO_CIRCLE -> config.maxVideoBytes
                        }
                        val maxBytes = if (priority == MediaDownloadPriority.BACKGROUND) minOf(absoluteMaxBytes, autoLimit) else absoluteMaxBytes
                        if (expected > maxBytes) error("Download exceeds size limit")
                        var total = 0L
                        while (!channel.isClosedForRead) {
                            val read = channel.readAvailable(buffer, 0, buffer.size)
                            if (read <= 0) break
                            total += read
                            if (total > maxBytes) error("Download exceeds size limit")
                            if (priority == MediaDownloadPriority.BACKGROUND) {
                                val current = CommonMediaAutoDownloadSettings.config.value
                                val limit = when (mediaType) {
                                    DownloadableMediaType.PHOTO -> current.maxPhotoBytes
                                    DownloadableMediaType.VOICE -> current.maxVoiceBytes
                                    DownloadableMediaType.VIDEO_CIRCLE -> current.maxVideoBytes
                                }
                                if (current.preset == AutoDownloadPreset.DISABLED || total > limit || !networkAllowsAutoDownload(current)) {
                                    error("Auto-download no longer permitted")
                                }
                            }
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

                currentCoroutineContext().ensureActive()
                fileManager.removeItemAtPath(targetPath, error = null)
                val moved = fileManager.moveItemAtPath(tempPath, toPath = targetPath, error = null)
                if (!moved || !fileManager.fileExistsAtPath(targetPath)) {
                    error("Failed to move temporary file from $tempPath to $targetPath")
                }

                trimFileCache(targetPath)

                _states.update { it + (url to MediaDownloadState.Completed(targetPath)) }
            } catch (e: CancellationException) {
                fileManager.removeItemAtPath(tempPath, error = null)
                throw e
            } catch (e: Exception) {
                fileManager.removeItemAtPath(tempPath, error = null)
                currentCoroutineContext().ensureActive()
                if (priority == MediaDownloadPriority.BACKGROUND) {
                    _states.update { it - url }
                } else {
                    _states.update { it + (url to MediaDownloadState.Failed(e.message ?: "Download failed")) }
                }
            }
          } } finally {
              val thisJob = currentCoroutineContext()[Job]
              withJobsLock { if (activeJobs[url] === thisJob) activeJobs.remove(url) }
          }
        }
        val inserted = withJobsLock {
            if (clearingDownloads || activeJobs.containsKey(url)) false else { activeJobs[url] = job; true }
        }
        if (!inserted) { job.cancel(); return }
        _states.update { it + (url to MediaDownloadState.Downloading(0f, 0L, 0L)) }
        job.start()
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
        if (!networkAllowsAutoDownload(config)) {
            withJobsLock {
                if (!clearingDownloads && (pendingAutoDownloads.size < 100 || pendingAutoDownloads.containsKey(url))) {
                    pendingAutoDownloads[url] = mediaType to sizeBytes
                }
            }
            return
        }
        withJobsLock { pendingAutoDownloads.remove(url) }
        enqueue(url, mediaType, MediaDownloadPriority.BACKGROUND)
    }

    private fun networkAllowsAutoDownload(config: me.floow.domain.settings.AutoDownloadConfig): Boolean = when (networkKind.value) {
        1 -> config.wifiEnabled
        2 -> config.cellularEnabled && config.roamingEnabled
        else -> false
    }

    override fun cancel(url: String) {
        withJobsLock { pendingAutoDownloads.remove(url); activeJobs.remove(url) }?.cancel()
        _states.update { it - url }
    }

    override fun resetAll() {
        val jobs = withJobsLock { activeJobs.values.toList().also { activeJobs.clear(); pendingAutoDownloads.clear() } }
        jobs.forEach { it.cancel() }
        _states.value = emptyMap()
    }

    override suspend fun downloadCacheSizeBytes(): Long = withContext(Dispatchers.IO) {
        cacheEntries(includeTemporary = true).sumOf { it.second }
    }

    override suspend fun clearDownloadCache() = withContext(Dispatchers.IO) {
        val jobs = withJobsLock {
            if (clearingDownloads) return@withJobsLock null
            clearingDownloads = true
            pendingAutoDownloads.clear()
            activeJobs.values.toList().also { activeJobs.clear() }
        } ?: return@withContext
        try {
            jobs.forEach { it.cancel() }
            jobs.joinAll()
            cacheTrimMutex.withLock {
                val paths = cacheEntries(includeTemporary = true).map { it.first }
                paths.forEach { fileManager.removeItemAtPath(it, error = null) }
                _states.value = emptyMap()
                check(paths.none { fileManager.fileExistsAtPath(it) }) { "Download cache could not be cleared" }
            }
        } finally {
            withJobsLock { clearingDownloads = false }
        }
    }

    private fun <T> withJobsLock(block: () -> T): T {
        jobsLock.lock()
        return try { block() } finally { jobsLock.unlock() }
    }

    private fun cacheEntries(includeTemporary: Boolean): List<Triple<String, Long, Double>> {
        val names = fileManager.contentsOfDirectoryAtPath(cacheBaseDir, error = null) ?: return emptyList()
        return names.filterIsInstance<String>()
            .filter { it.startsWith("media_") && (includeTemporary || !it.endsWith(".tmp")) }
            .mapNotNull { name ->
                val path = cacheBaseDir + name
                val attributes = fileManager.attributesOfItemAtPath(path, error = null) ?: return@mapNotNull null
                val size = (attributes[NSFileSize] as? NSNumber)?.longLongValue
                    ?: (attributes[NSFileSize] as? Number)?.toLong() ?: return@mapNotNull null
                val date = (attributes[NSFileModificationDate] as? NSDate)?.timeIntervalSince1970 ?: 0.0
                Triple(path, size, date)
            }
    }

    private suspend fun trimFileCache(keepPath: String) = cacheTrimMutex.withLock {
        val files = cacheEntries(includeTemporary = false)
        var total = files.sumOf { it.second }
        if (total <= fileCacheLimitBytes) return@withLock
        val target = fileCacheLimitBytes * 7 / 8
        val queue = me.floow.domain.media.OldestFirst(files.filterNot { it.first == keepPath }, compareBy { it.third })
        while (total > target) {
            val (path, size) = queue.pop() ?: break
            if (fileManager.removeItemAtPath(path, error = null)) total -= size
        }
    }

    private fun isUsableFile(path: String): Boolean {
        val attrs = fileManager.attributesOfItemAtPath(path, error = null) ?: return false
        val size = (attrs[NSFileSize] as? NSNumber)?.longLongValue
            ?: (attrs[NSFileSize] as? Number)?.toLong() ?: 0L
        return size > 0L
    }

    private fun getTargetFilePath(url: String, mediaType: DownloadableMediaType): String {
        val ext = when (mediaType) {
            DownloadableMediaType.PHOTO -> ".jpg"
            DownloadableMediaType.VOICE -> ".ogg"
            DownloadableMediaType.VIDEO_CIRCLE -> ".mp4"
        }
        val bytes = url.encodeToByteArray()
        val hash = ByteArray(32)
        val input = if (bytes.isEmpty()) byteArrayOf(0) else bytes
        input.usePinned { source ->
            hash.usePinned { target ->
                CC_SHA256(source.addressOf(0), bytes.size.toUInt(), target.addressOf(0).reinterpret())
            }
        }
        val hex = "0123456789abcdef"
        val safeHash = buildString(64) {
            hash.forEach { value ->
                val byte = value.toInt() and 0xff
                append(hex[byte ushr 4])
                append(hex[byte and 15])
            }
        }
        return "${cacheBaseDir}media_${safeHash}$ext"
    }
}
