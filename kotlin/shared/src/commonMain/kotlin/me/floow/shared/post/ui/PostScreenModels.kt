package me.floow.shared.post.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import kotlin.math.abs
import me.floow.domain.models.PostImageVariant
import me.floow.uikit.components.media.transfer.PostMediaSourceSnapshot
import me.floow.uikit.components.media.viewer2.SharedImageOrigin
import me.floow.uikit.components.media.viewer2.SourceImageScaleMode
import me.floow.uikit.components.misc.textwrap.findFlowMarkdownMatches

data class PostScreenModel(
    val postId: String,
    val imageUrls: List<String>,
    val imageVariants: List<PostImageVariant> = emptyList(),
    val mediaTransferSnapshot: PostMediaSourceSnapshot? = null,
    val description: String?,
    val authorId: String = "",
    val authorName: String?,
    val authorUsername: String?,
    val authorAvatarUrl: String?,
    val authorAvatarThumb: String? = null,
    val category: String? = null,
    val createdAtLabel: String? = null,
    val topBarCreatedAtLabel: String? = null,
    val descriptionTimeLabel: String? = null,
    val likesCount: Int,
    val commentsCount: Int,
    val commentersPreview: List<String>,
    val isSelf: Boolean,
)

internal sealed interface PostCommenterAvatarUiModel {
    data class Remote(
        val url: String,
        val fallbackName: String = "?"
    ) : PostCommenterAvatarUiModel

    data class Initial(
        val name: String
    ) : PostCommenterAvatarUiModel
}

internal data class DetailVariantUrls(
    val lqUrl: String,
    val previewUrl: String
)

internal fun toDetailVariantUrls(fullUrl: String): DetailVariantUrls {
    return DetailVariantUrls(
        lqUrl = fullUrl,
        previewUrl = fullUrl
    )
}

internal fun List<String>.toPostCommenterAvatarUiModels(limit: Int = 3): List<PostCommenterAvatarUiModel> {
    return asSequence()
        .map(String::trim)
        .filter(String::isNotEmpty)
        .take(limit)
        .map { raw ->
            if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
                PostCommenterAvatarUiModel.Remote(url = raw)
            } else {
                PostCommenterAvatarUiModel.Initial(name = raw)
            }
        }
        .toList()
}

internal fun Rect.toPostGalleryOrigin(
    sourceKey: String,
    imageAspectRatio: Float? = null,
    cornerRadiusPx: Float = 0f,
    sourceScaleMode: SourceImageScaleMode = SourceImageScaleMode.Fit,
): SharedImageOrigin {
    val frameAspectRatio = width.takeIf { it > 0f }?.let { safeWidth ->
        height.takeIf { it > 0f }?.let { safeHeight -> safeWidth / safeHeight }
    } ?: (3f / 4f)
    val aspectRatio = (imageAspectRatio ?: frameAspectRatio).coerceAtLeast(0.01f)
    val contentRect = if (sourceScaleMode == SourceImageScaleMode.Fit) {
        fitRectInBounds(this, aspectRatio)
    } else {
        this
    }
    return SharedImageOrigin(
        sourceKey = sourceKey,
        rectInWindow = contentRect,
        aspectRatio = aspectRatio,
        contentRectInWindow = contentRect,
        cornerRadiusPx = cornerRadiusPx,
        sourceScaleMode = sourceScaleMode,
    )
}

private fun fitRectInBounds(bounds: Rect, aspectRatio: Float): Rect {
    val safeAspect = aspectRatio.coerceAtLeast(0.01f)
    val boundsAspect = (bounds.width / bounds.height.coerceAtLeast(1f)).coerceAtLeast(0.01f)
    return if (boundsAspect > safeAspect) {
        val height = bounds.height
        val width = height * safeAspect
        val left = bounds.left + (bounds.width - width) / 2f
        Rect(left, bounds.top, left + width, bounds.bottom)
    } else {
        val width = bounds.width
        val height = width / safeAspect
        val top = bounds.top + (bounds.height - height) / 2f
        Rect(bounds.left, top, bounds.right, top + height)
    }
}

internal fun sourceAlphaForTransition(
    sourceKey: String,
    hiddenSourceKey: String?,
    revealProgress: Float,
): Float {
    return if (hiddenSourceKey == sourceKey) revealProgress.coerceIn(0f, 1f) else 1f
}

internal fun viewerSourceKeyForPage(
    presentation: PostScreenPresentation,
    postId: String,
    page: Int,
): String {
    return when (presentation) {
        PostScreenPresentation.ProfileModal -> "post_modal_gallery_${postId}_$page"
        PostScreenPresentation.FullscreenLegacy -> "post_gallery_${postId}_$page"
    }
}

internal fun resolvePainterAspectRatioOrNull(painter: Painter): Float? {
    val size = painter.intrinsicSize
    val width = size.width
    val height = size.height
    return if (width.isFinite() && height.isFinite() && width > 0f && height > 0f) {
        (width / height).coerceAtLeast(0.01f)
    } else {
        null
    }
}

internal fun PostImageVariant.aspectRatioOrNull(): Float? {
    val safeWidth = width?.takeIf { it > 0 } ?: return null
    val safeHeight = height?.takeIf { it > 0 } ?: return null
    return (safeWidth.toFloat() / safeHeight.toFloat()).coerceAtLeast(0.01f)
}

internal fun extractTitleAndBody(description: String): Pair<String, String> {
    val trimmed = description.trim()
    if (trimmed.isEmpty()) return "" to ""

    val words = trimmed.split("\\s+".toRegex())
    if (words.size <= 3) {
        return trimmed to ""
    }

    var splitIndex = 0
    var wordCount = 0
    for (i in trimmed.indices) {
        if (i == 0 || (trimmed[i - 1].isWhitespace() && !trimmed[i].isWhitespace())) {
            wordCount++
            if (wordCount == 4) {
                splitIndex = i
                break
            }
        }
    }

    val matches = findFlowMarkdownMatches(trimmed)
    for (m in matches) {
        if (splitIndex in (m.start + 1) until m.end) {
            splitIndex = if (m.start == 0) m.end else m.start
            break
        }
    }

    val title = trimmed.substring(0, splitIndex).trim()
    val body = trimmed.substring(splitIndex).trim()
    return title to body
}

internal fun toDisplayTag(category: String): String {
    val normalized = category.trim()
    if (normalized.isBlank()) return "#unknown"
    return "#${normalized.lowercase().replace('_', ' ')}"
}

internal fun categoryColor(category: String): Color {
    val normalized = category.trim().uppercase()
    if (normalized.isBlank()) return Color(0xFF546E7A)

    val known = when (normalized) {
        "NATURE" -> Color(0xFF2E7D32)
        "FOOD" -> Color(0xFFF57C00)
        "ART" -> Color(0xFFD81B60)
        "TRAVEL" -> Color(0xFF0288D1)
        "TECH" -> Color(0xFF3949AB)
        "MEMES" -> Color(0xFF8E24AA)
        "LIFESTYLE" -> Color(0xFF00897B)
        "SPACE" -> Color(0xFF5E35B1)
        "PETS" -> Color(0xFF6D4C41)
        "SPORT" -> Color(0xFFC62828)
        else -> null
    }
    if (known != null) return known

    val seed = abs(normalized.hashCode())
    val r = 60 + (seed and 0x7F)
    val g = 60 + ((seed shr 8) and 0x7F)
    val b = 60 + ((seed shr 16) and 0x7F)
    val argb = 0xFF000000L or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong()
    return Color(argb)
}
