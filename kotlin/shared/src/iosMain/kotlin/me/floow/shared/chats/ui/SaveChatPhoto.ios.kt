@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package me.floow.shared.chats.ui

import androidx.compose.runtime.Composable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSURL
import platform.Photos.*
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIImage
import platform.UIKit.UIPasteboard
import platform.UIKit.popoverPresentationController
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

@Composable
internal actual fun rememberNativeChatPhotoAction(): suspend (ChatPhotoAction, String) -> Boolean = perform@{ action, path ->
    val url = if (path.startsWith("file:")) NSURL.URLWithString(path) else NSURL.fileURLWithPath(path)
    val localPath = url?.path ?: return@perform false
    when (action) {
        ChatPhotoAction.Save -> false
        ChatPhotoAction.Copy -> {
            val image = withContext(Dispatchers.Default) { UIImage(contentsOfFile = localPath) } ?: return@perform false
            UIPasteboard.generalPasteboard.image = image
            true
        }
        ChatPhotoAction.Share -> {
            val root = UIApplication.sharedApplication.keyWindow?.rootViewController ?: return@perform false
            var presenter = root
            while (presenter.presentedViewController != null) {
                presenter = presenter.presentedViewController ?: break
            }
            val sheet = UIActivityViewController(activityItems = listOf(url), applicationActivities = null)
            sheet.popoverPresentationController?.apply {
                sourceView = presenter.view
                sourceRect = CGRectMake(16.0, 16.0, 1.0, 1.0)
            }
            presenter.presentViewController(sheet, animated = true, completion = null)
            true
        }
    }
}
