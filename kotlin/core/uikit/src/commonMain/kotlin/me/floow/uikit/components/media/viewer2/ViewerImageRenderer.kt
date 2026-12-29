package me.floow.uikit.components.media.viewer2

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection

data class ViewerImageGeometry(
    val layoutRect: Rect,
    val drawRect: Rect,
    val clipRect: Rect,
    val visibleBitmapRect: Rect,
    val bitmapAspect: Float,
    val contentScale: ContentScale = ContentScale.Fit
)

@Composable
fun ViewerImageRenderer(
    painter: Painter,
    geometry: ViewerImageGeometry,
    cornerRadiusPx: Float = 0f,
    rotationZ: Float = 0f,
    alpha: Float = 1f,
    modifier: Modifier = Modifier,
    sourceShape: Shape? = null,
    sourceShapeReferenceSize: Size? = null,
    outsideShapeAlpha: Float = 1f,
) {
    if (
        geometry.layoutRect.width <= 0f ||
        geometry.layoutRect.height <= 0f ||
        geometry.drawRect.width <= 0f ||
        geometry.drawRect.height <= 0f
    ) return

    val reusablePath = remember { Path() }
    val transform = remember { Matrix() }
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val sourcePath = remember(sourceShape, sourceShapeReferenceSize, density, direction) {
        if (sourceShape == null || sourceShapeReferenceSize == null) null
        else Path().apply {
            when (val outline = sourceShape.createOutline(sourceShapeReferenceSize, direction, density)) {
                is Outline.Rectangle -> addRect(outline.rect)
                is Outline.Rounded -> addRoundRect(outline.roundRect)
                is Outline.Generic -> addPath(outline.path)
            }
        }
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer { this.alpha = alpha }
    ) {
        val layout = geometry.layoutRect
        val draw = geometry.drawRect

        val drawImage = { opacity: Float ->
            translate(left = draw.left, top = draw.top) {
                with(painter) { draw(size = Size(draw.width, draw.height), alpha = opacity) }
            }
        }
        val renderBlock = {
            when {
                sourcePath != null && sourceShapeReferenceSize != null && outsideShapeAlpha < 1f -> {
                    // Carry the original star outline at uniform scale. Only the photo's
                    // viewport changes aspect, so neither the pixels nor the frame stretch.
                    val scale = minOf(layout.width / sourceShapeReferenceSize.width, layout.height / sourceShapeReferenceSize.height)
                    val maskWidth = sourceShapeReferenceSize.width * scale
                    val maskHeight = sourceShapeReferenceSize.height * scale
                    transform.reset()
                    transform.translate(layout.center.x - maskWidth / 2f, layout.center.y - maskHeight / 2f)
                    transform.scale(scale, scale)
                    reusablePath.rewind()
                    reusablePath.addPath(sourcePath)
                    reusablePath.transform(transform)
                    clipRect(layout.left, layout.top, layout.right, layout.bottom) {
                        clipPath(reusablePath) { drawImage(1f) }
                        if (outsideShapeAlpha > 0f) {
                            clipPath(reusablePath, ClipOp.Difference) { drawImage(outsideShapeAlpha) }
                        }
                    }
                }
                cornerRadiusPx > 0.5f -> {
                    reusablePath.rewind()
                    reusablePath.addRoundRect(RoundRect(layout, CornerRadius(cornerRadiusPx)))
                    clipPath(reusablePath) { drawImage(1f) }
                }
                else -> {
                    clipRect(layout.left, layout.top, layout.right, layout.bottom) { drawImage(1f) }
                }
            }
        }

        if (kotlin.math.abs(rotationZ) > 0.01f) {
            withTransform({
                rotate(degrees = rotationZ, pivot = layout.center)
            }) {
                renderBlock()
            }
        } else {
            renderBlock()
        }
    }
}

fun viewerImageGeometry(
    frameRect: Rect,
    bitmapAspect: Float,
    fitBlend: Float = 1f,
    contentScale: ContentScale = ContentScale.Fit
): ViewerImageGeometry {
    val safeAspect = bitmapAspect.coerceAtLeast(0.01f)
    val drawRect = resolveMorphContentRect(
        frameRect = frameRect,
        painterAspectRatio = safeAspect,
        fitBlend = fitBlend
    )
    return ViewerImageGeometry(
        layoutRect = frameRect,
        drawRect = drawRect,
        clipRect = frameRect,
        visibleBitmapRect = frameRect,
        bitmapAspect = safeAspect,
        contentScale = contentScale
    )
}

fun resolveMorphContentRect(
    frameRect: Rect,
    painterAspectRatio: Float,
    fitBlend: Float
): Rect {
    val fitRect = fitRectInBounds(
        bounds = frameRect,
        aspectRatio = painterAspectRatio
    )
    val cropRect = computeCropRectInBounds(
        bounds = frameRect,
        aspectRatio = painterAspectRatio
    )
    return lerpRect(cropRect, fitRect, fitBlend.coerceIn(0f, 1f))
}

fun computeCropRectInBounds(
    bounds: Rect,
    aspectRatio: Float
): Rect {
    val safeAspect = aspectRatio.coerceAtLeast(0.01f)
    val boundsAspect = (bounds.width / bounds.height).coerceAtLeast(0.01f)
    return if (boundsAspect > safeAspect) {
        val width = bounds.width
        val height = width / safeAspect
        val top = bounds.top - (height - bounds.height) / 2f
        Rect(
            left = bounds.left,
            top = top,
            right = bounds.right,
            bottom = top + height
        )
    } else {
        val height = bounds.height
        val width = height * safeAspect
        val left = bounds.left - (width - bounds.width) / 2f
        Rect(
            left = left,
            top = bounds.top,
            right = left + width,
            bottom = bounds.bottom
        )
    }
}
