package me.floow.shared.chats.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.core.content.FileProvider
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

@Composable
internal actual fun rememberNativeChatPhotoAction(): suspend (ChatPhotoAction, String) -> Boolean {
    val context = LocalContext.current
    return perform@{ action, path ->
        if (action == ChatPhotoAction.Save) return@perform false
        val staged = withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val source = if (path.startsWith("/")) Uri.fromFile(File(path)) else Uri.parse(path)
            if (source.scheme != "file" && source.scheme != "content") return@withContext null
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(source)?.use { BitmapFactory.decodeStream(it, null, options) }
            val mime = options.outMimeType?.takeIf { it.startsWith("image/") } ?: return@withContext null
            val extension = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                ?: return@withContext null
            val directory = File(context.cacheDir, "chat_images/viewer_handoff")
            if (!directory.isDirectory && !directory.mkdirs()) return@withContext null
            val cutoff = System.currentTimeMillis() - 3 * 24 * 60 * 60 * 1000L
            directory.listFiles()?.filter { it.name.startsWith("Flow-") && it.lastModified() < cutoff }
                ?.forEach { it.delete() }
            val copy = File.createTempFile("Flow-", ".$extension", directory)
            try {
                val bytes = resolver.openInputStream(source)?.use { input ->
                    copy.outputStream().use { output -> input.copyTo(output) }
                }
                if (bytes == null || bytes <= 0L) {
                    copy.delete()
                    return@withContext null
                }
                FileProvider.getUriForFile(context, context.packageName + ".fileprovider", copy) to mime
            } catch (exception: Exception) {
                copy.delete()
                throw exception
            }
        } ?: return@perform false
        val (uri, mime) = staged
        val clip = ClipData.newUri(context.contentResolver, "Фото Flow", uri)
        when (action) {
            ChatPhotoAction.Copy -> {
                val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return@perform false
                clipboard.setPrimaryClip(clip)
            }
            ChatPhotoAction.Share -> {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = clip
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            ChatPhotoAction.Save -> return@perform false
        }
        true
    }
}
