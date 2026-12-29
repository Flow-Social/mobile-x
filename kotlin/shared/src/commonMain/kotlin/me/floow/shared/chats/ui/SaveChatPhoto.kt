package me.floow.shared.chats.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import me.floow.domain.media.DownloadableMediaType
import me.floow.domain.media.MediaDownloadController
import me.floow.domain.media.MediaDownloadState
import org.koin.compose.koinInject

internal enum class ChatPhotoAction { Save, Copy, Share }

@Composable
internal expect fun rememberGalleryWriter(): suspend (String) -> Boolean

@Composable
internal expect fun rememberNativeChatPhotoAction(): suspend (ChatPhotoAction, String) -> Boolean

@Composable
internal fun rememberChatPhotoActions(): (ChatPhotoAction, String) -> Unit {
	val writer = rememberGalleryWriter()
	val nativeAction = rememberNativeChatPhotoAction()
	val controller = koinInject<MediaDownloadController>()
	val scope = rememberCoroutineScope()
	var inProgress by remember { mutableStateOf<ChatPhotoAction?>(null) }
	var result by remember { mutableStateOf<String?>(null) }
	if (inProgress == ChatPhotoAction.Save || inProgress == ChatPhotoAction.Copy || result != null) AlertDialog(
		onDismissRequest = { if (inProgress == null) result = null },
		text = { Text(result ?: if (inProgress == ChatPhotoAction.Save) "Сохраняем фотографию…" else "Открываем фотографию…") },
		confirmButton = { if (inProgress == null) TextButton(onClick = { result = null }) { Text("ОК") } },
	)
	return { action, url ->
		if (inProgress == null) {
			inProgress = action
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
					val succeeded = path != null && if (action == ChatPhotoAction.Save) writer(path) else nativeAction(action, path)
					result = if (!succeeded) action.failureMessage() else when (action) {
						ChatPhotoAction.Save -> "Фото сохранено"
						ChatPhotoAction.Copy -> "Фото скопировано"
						ChatPhotoAction.Share -> null
					}
				} catch (exception: CancellationException) {
					throw exception
				} catch (_: Exception) {
					result = action.failureMessage()
				} finally {
					inProgress = null
				}
			}
		}
	}
}

private fun ChatPhotoAction.failureMessage(): String = when (this) {
	ChatPhotoAction.Save -> "Не удалось сохранить фото. Проверьте доступ к галерее."
	ChatPhotoAction.Copy -> "Не удалось скопировать фото"
	ChatPhotoAction.Share -> "Не удалось поделиться фото"
}
