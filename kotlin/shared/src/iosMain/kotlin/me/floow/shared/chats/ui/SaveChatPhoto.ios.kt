package me.floow.shared.chats.ui

import androidx.compose.runtime.Composable
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSURL
import platform.Photos.*
import kotlin.coroutines.resume

@Composable
internal actual fun rememberGalleryWriter(): suspend (String) -> Boolean = { path ->
    val url = if (path.startsWith("file:")) NSURL.URLWithString(path) else NSURL.fileURLWithPath(path)
    url != null && suspendCancellableCoroutine<Boolean> { continuation ->
        PHPhotoLibrary.requestAuthorizationForAccessLevel(PHAccessLevelAddOnly) { status ->
            if (continuation.isActive) {
                if (status == PHAuthorizationStatusAuthorized || status == PHAuthorizationStatusLimited) {
                    PHPhotoLibrary.sharedPhotoLibrary().performChanges({
                        PHAssetChangeRequest.creationRequestForAssetFromImageAtFileURL(url)
                    }, { ok, _ -> continuation.resume(ok) })
                } else continuation.resume(false)
            }
        }
    }
}
