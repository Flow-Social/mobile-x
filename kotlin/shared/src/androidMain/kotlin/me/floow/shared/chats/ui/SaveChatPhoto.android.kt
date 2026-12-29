package me.floow.shared.chats.ui

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal actual fun rememberGalleryWriter(): suspend (String) -> Boolean {
    val context = LocalContext.current
    var permission by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permission?.complete(it) }
    return save@{ path ->
        if (Build.VERSION.SDK_INT < 29 && context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            val request = CompletableDeferred<Boolean>()
            permission = request
            launcher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            if (!request.await()) return@save false
        }
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val source = if (path.startsWith("/")) Uri.fromFile(File(path)) else Uri.parse(path)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(source)?.use { BitmapFactory.decodeStream(it, null, options) }
            val mime = options.outMimeType ?: return@withContext false
            val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: return@withContext false
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "Flow_${System.currentTimeMillis()}.$ext")
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Flow")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@withContext false
            var saved = false
            try {
                checkNotNull(resolver.openInputStream(source)).use { input ->
                    checkNotNull(resolver.openOutputStream(uri)).use { check(input.copyTo(it) > 0) }
                }
                if (Build.VERSION.SDK_INT >= 29) {
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    check(resolver.update(uri, values, null, null) > 0)
                }
                saved = true
                true
            } finally {
                if (!saved) resolver.delete(uri, null, null)
            }
        }
    }
}
