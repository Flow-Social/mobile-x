package me.floow.uikit.components.media.viewer2

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.painter.Painter

internal class ProfilePhotoFlightRef {
    var readFrame: ((Float) -> ProfilePhotoFlightFrame)? = null
}

internal data class ProfilePhotoFlightFrame(
    val viewport: Rect,
    val bitmap: Rect,
    val outsideShapeAlpha: Float,
    val opacity: Float,
)

internal fun profilePhotoFlightFrame(
    phase: ViewerPhase,
    progress: Float,
    openedRect: Rect,
    origin: Rect?,
    bitmapAspect: Float,
    closeStart: Rect?,
    closeBitmapStart: Rect?,
    progressAtClose: Float,
): ProfilePhotoFlightFrame {
    val p = progress.coerceIn(0f, 1f)
    if (phase == ViewerPhase.Closing) {
        val start = closeStart ?: openedRect
        val bitmap = closeBitmapStart ?: start
        if (origin != null) {
            return ProfilePhotoFlightFrame(
                viewport = lerpRect(start, origin, p),
                bitmap = lerpRect(bitmap, computeCropRectInBounds(origin, bitmapAspect), p),
                outsideShapeAlpha = shapeRelease(progressAtClose * (1f - p)),
                opacity = 1f,
            )
        }
        val target = transformRect(start, scale = 0.72f, offset = Offset.Zero)
        val frame = lerpRect(start, target, p)
        return ProfilePhotoFlightFrame(
            viewport = frame,
            bitmap = lerpRect(bitmap, computeCropRectInBounds(target, bitmapAspect), p),
            outsideShapeAlpha = 1f,
            opacity = 1f - p,
        )
    }
    if (origin != null) {
        return ProfilePhotoFlightFrame(
            viewport = lerpRect(origin, openedRect, p),
            bitmap = lerpRect(computeCropRectInBounds(origin, bitmapAspect), openedRect, p),
            outsideShapeAlpha = shapeRelease(p),
            opacity = 1f,
        )
    }
    val frame = transformRect(openedRect, scale = 0.94f + 0.06f * p, offset = Offset.Zero)
    return ProfilePhotoFlightFrame(frame, frame, outsideShapeAlpha = 1f, opacity = p)
}

private fun shapeRelease(progress: Float): Float {
    val t = (progress / 0.64f).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

@Composable
internal fun ProfilePhotoFlightLayer(
    painter: Painter,
    frame: () -> ProfilePhotoFlightFrame,
    sourceShape: Shape?,
    sourceSize: Size?,
    modifier: Modifier = Modifier,
) {
    androidx.compose.foundation.layout.Box(
        modifier.fillMaxSize().drawWithCache {
            // Cache the star in avatar-local coordinates. Scale the canvas instead of
            // rebuilding a moving path and taking its inverse on every frame.
            val sourcePath = if (sourceSize == null || sourceShape == null) null else Path().apply {
                when (val outline = sourceShape.createOutline(sourceSize, layoutDirection, this@drawWithCache)) {
                    is Outline.Rectangle -> addRect(outline.rect)
                    is Outline.Rounded -> addRoundRect(outline.roundRect)
                    is Outline.Generic -> addPath(outline.path)
                }
            }
            onDrawBehind {
                // Animation state is read at draw time; no layout or recomposition per frame.
                val (viewport, bitmap, outsideShapeAlpha, opacity) = frame()
                if (opacity <= 0f || viewport.isEmpty || bitmap.isEmpty) return@onDrawBehind
                val photoSize = bitmap.size
                clipRect(viewport.left, viewport.top, viewport.right, viewport.bottom) {
                    if (sourcePath == null || sourceSize == null || outsideShapeAlpha >= 1f) {
                        translate(bitmap.left, bitmap.top) {
                            with(painter) { draw(photoSize, alpha = opacity) }
                        }
                    } else {
                        if (outsideShapeAlpha > 0f) {
                            translate(bitmap.left, bitmap.top) {
                                with(painter) { draw(photoSize, alpha = outsideShapeAlpha * opacity) }
                            }
                        }
                        val scale = minOf(viewport.width / sourceSize.width, viewport.height / sourceSize.height)
                        val left = viewport.center.x - sourceSize.width * scale / 2f
                        val top = viewport.center.y - sourceSize.height * scale / 2f
                        // No inverse clip or temporary full-screen buffer. The star covers
                        // the faded portion behind it and carries the same bitmap geometry.
                        withTransform({
                            translate(left, top)
                            scale(scale, scale, Offset.Zero)
                        }) {
                            clipPath(sourcePath) {
                                translate((bitmap.left - left) / scale, (bitmap.top - top) / scale) {
                                    with(painter) { draw(Size(photoSize.width / scale, photoSize.height / scale), alpha = opacity) }
                                }
                            }
                        }
                    }
                }
            }
        },
    )
}
