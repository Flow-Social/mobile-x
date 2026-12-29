package me.floow.shared.media.pipeline

import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import me.floow.shared.profile.ui.addpost.IosGalleryAssetRegistry
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSize
import platform.CoreGraphics.CGSizeMake
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFURLCreateWithString
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFNumberIntType
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreGraphics.CGImageRelease
import platform.ImageIO.CGImageSourceCreateThumbnailAtIndex
import platform.ImageIO.CGImageSourceCreateWithURL
import platform.ImageIO.kCGImageSourceCreateThumbnailFromImageAlways
import platform.ImageIO.kCGImageSourceCreateThumbnailWithTransform
import platform.ImageIO.kCGImageSourceThumbnailMaxPixelSize
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.base64EncodedStringWithOptions
import platform.Foundation.writeToFile
import platform.UIKit.UIGraphicsBeginImageContextWithOptions
import platform.UIKit.UIGraphicsEndImageContext
import platform.UIKit.UIGraphicsGetImageFromCurrentImageContext
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import kotlin.random.Random

@OptIn(ExperimentalForeignApi::class)
class IosLocalMediaPreparer : LocalMediaPreparer {

    override suspend fun prepareMedia(
        sourceUriOrPath: String,
        policy: MediaUploadPolicy,
    ): MediaPreparationResult = withContext(Dispatchers.IO) {
        if (sourceUriOrPath.isBlank()) {
            return@withContext MediaPreparationResult.Failure(MediaPreparationError.FILE_NOT_FOUND)
        }

        val resolvedPath = resolveHighQualityPathIfNeeded(sourceUriOrPath)
        val url = if (resolvedPath.startsWith("file://") || resolvedPath.startsWith("http")) {
            NSURL.URLWithString(resolvedPath)
        } else {
            NSURL.fileURLWithPath(resolvedPath)
        } ?: return@withContext MediaPreparationResult.Failure(MediaPreparationError.FILE_NOT_FOUND)

        val processedImage = decodeThumbnail(url, policy.maxDimensionPx)
            ?: return@withContext MediaPreparationResult.Failure(MediaPreparationError.CORRUPTED_IMAGE)
        val qualities = listOf(policy.jpegQuality / 100.0, 0.75, 0.65, 0.55, 0.45, 0.35)
        val jpegData = qualities.asSequence().mapNotNull { quality ->
            UIImageJPEGRepresentation(processedImage, quality.coerceIn(0.1, 1.0))
        }.firstOrNull { it.length.toLong() in 1..policy.maxFileSizeBytes }
            ?: return@withContext MediaPreparationResult.Failure(MediaPreparationError.FILE_TOO_LARGE)

        val originalName = url.lastPathComponent ?: "image.jpg"
        val fileName = if (originalName.contains('.')) {
            originalName.substringBeforeLast('.') + ".jpg"
        } else {
            "$originalName.jpg"
        }

        val tempDir = NSTemporaryDirectory()
        val tempFilePath = "$tempDir/media_${Random.nextLong(100000, 999999)}_$fileName"
        val written = jpegData.writeToFile(tempFilePath, true)
        if (!written) {
            return@withContext MediaPreparationResult.Failure(MediaPreparationError.CORRUPTED_IMAGE)
        }

        val finalW = processedImage.size.useContents { width.toInt() }
        val finalH = processedImage.size.useContents { height.toInt() }

        val microThumbDataUri = runCatching {
            val microImage = resizeImageIfNeeded(processedImage, 16.0)
            val microJpeg = UIImageJPEGRepresentation(microImage, 0.3)
            val base64String = microJpeg?.base64EncodedStringWithOptions(0UL)
            if (base64String != null) "data:image/jpeg;base64,$base64String" else null
        }.getOrNull()

        MediaPreparationResult.Success(
            PreparedMediaFile(
                filePath = tempFilePath,
                fileName = fileName,
                contentType = "image/jpeg",
                sizeBytes = jpegData.length.toLong(),
                width = finalW,
                height = finalH,
                microThumbnail = microThumbDataUri,
            )
        )
    }

    /** ImageIO decodes directly at the output bound and applies source EXIF orientation. */
    private fun decodeThumbnail(url: NSURL, maxPixels: Int): UIImage? = memScoped {
        val urlString = CFStringCreateWithCString(null, url.absoluteString, kCFStringEncodingUTF8)
            ?: return@memScoped null
        try {
            val sourceUrl = CFURLCreateWithString(null, urlString, null) ?: return@memScoped null
            try {
                val source = CGImageSourceCreateWithURL(sourceUrl, null) ?: return@memScoped null
                try {
                    val options = CFDictionaryCreateMutable(null, 3, null, null) ?: return@memScoped null
                    try {
                        val dimension = alloc<IntVar>().apply { value = maxPixels.coerceAtLeast(1) }
                        val limit = CFNumberCreate(null, kCFNumberIntType, dimension.ptr) ?: return@memScoped null
                        try {
                            CFDictionarySetValue(options, kCGImageSourceCreateThumbnailFromImageAlways, kCFBooleanTrue)
                            CFDictionarySetValue(options, kCGImageSourceCreateThumbnailWithTransform, kCFBooleanTrue)
                            CFDictionarySetValue(options, kCGImageSourceThumbnailMaxPixelSize, limit)
                            val thumbnail = CGImageSourceCreateThumbnailAtIndex(source, 0uL, options)
                                ?: return@memScoped null
                            try {
                                UIImage.imageWithCGImage(thumbnail)
                            } finally {
                                CGImageRelease(thumbnail)
                            }
                        } finally {
                            CFRelease(limit)
                        }
                    } finally {
                        CFRelease(options)
                    }
                } finally {
                    CFRelease(source)
                }
            } finally {
                CFRelease(sourceUrl)
            }
        } finally {
            CFRelease(urlString)
        }
    }

    private fun resizeImageIfNeeded(image: UIImage, maxDimension: Double): UIImage {
        val size: CValue<CGSize> = image.size
        val width = size.useContents { this.width }
        val height = size.useContents { this.height }

        if (width <= maxDimension && height <= maxDimension) {
            return image
        }

        val scale = minOf(1.0, maxDimension / maxOf(width, height))
        val targetWidth = (width * scale).coerceAtLeast(1.0)
        val targetHeight = (height * scale).coerceAtLeast(1.0)
        val targetSize = CGSizeMake(targetWidth, targetHeight)

        UIGraphicsBeginImageContextWithOptions(targetSize, false, 1.0)
        image.drawInRect(CGRectMake(0.0, 0.0, targetWidth, targetHeight))
        val resized = UIGraphicsGetImageFromCurrentImageContext()
        UIGraphicsEndImageContext()

        return resized ?: image
    }

}

@OptIn(ExperimentalForeignApi::class)
private fun resolveHighQualityPathIfNeeded(uriString: String): String {
    if (!uriString.contains("post_gallery_cache") || !uriString.contains("thumb_")) {
        return uriString
    }
    val fullPath = uriString.replace("thumb_", "full_")
    if (NSFileManager.defaultManager.fileExistsAtPath(fullPath)) {
        return fullPath
    }
    val fileName = uriString.substringAfterLast('/')
    val safeId = fileName.removePrefix("thumb_").removeSuffix(".jpg")
    val localId = IosGalleryAssetRegistry.getLocalId(safeId)
    if (localId != null) {
        val exported = IosGalleryAssetRegistry.exportHighQualityAsset(localId, fullPath)
        if (exported && NSFileManager.defaultManager.fileExistsAtPath(fullPath)) {
            return fullPath
        }
    }
    return uriString
}

internal actual suspend fun resolveLocalMediaSource(sourcePath: String): String =
    withContext(Dispatchers.IO) { resolveHighQualityPathIfNeeded(sourcePath) }

actual fun createLocalMediaPreparer(): LocalMediaPreparer = IosLocalMediaPreparer()

@OptIn(ExperimentalForeignApi::class)
actual fun deletePreparedTempFile(filePath: String): Boolean {
    val fileManager = NSFileManager.defaultManager
    return if (fileManager.fileExistsAtPath(filePath)) {
        fileManager.removeItemAtPath(filePath, error = null)
    } else {
        false
    }
}
