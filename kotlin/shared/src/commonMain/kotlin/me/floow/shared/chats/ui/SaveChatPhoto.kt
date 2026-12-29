package me.floow.shared.chats.ui

import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import me.floow.domain.media.DownloadableMediaType
import me.floow.domain.media.MediaDownloadController
import me.floow.domain.media.MediaDownloadState
import org.koin.compose.koinInject

@Composable
internal expect fun rememberGalleryWriter(): suspend (String) -> Boolean

@Composable
internal fun rememberSaveChatPhoto(): (String) -> Unit {
    val writer = rememberGalleryWriter()
    val controller = koinInject<MediaDownloadController>()
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    if (saving || result != null) AlertDialog(
        onDismissRequest = { result = null },
        text = { Text(result ?: "Сохраняем фотографию…") },
        confirmButton = { if (!saving) TextButton(onClick = { result = null }) { Text("ОК") } },
    )
    return { url ->
        if (!saving) {
            saving = true
            scope.launch {
                try {
                    val path = if (url.startsWith("https://") || url.startsWith("http://")) {
                        controller.getLocalPathIfDownloaded(url, DownloadableMediaType.PHOTO) ?: run {
                            controller.enqueue(url, DownloadableMediaType.PHOTO)
                            withTimeoutOrNull(60_000) {
                                val states = controller.states.first {
                                    it[url] is MediaDownloadState.Completed || it[url] is MediaDownloadState.Failed
                                }
                                (states[url] as? MediaDownloadState.Completed)?.localPath
                            }
                        }
                    } else url
                    result = if (path != null && writer(path)) "Фото сохранено" else "Не удалось сохранить фото. Проверьте доступ к галерее."
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    result = "Не удалось сохранить фото"
                } finally {
                    saving = false
                }
            }
        }
    }
}
