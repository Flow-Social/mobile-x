package me.floow.uikit.chat.common

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.layer.GraphicsLayer
import me.floow.uikit.components.menu.FloatingContextMenuForeground
import me.floow.uikit.components.menu.fitFloatingMenuForeground

data class ElevatedMessageData(
	val messageId: Long,
	val sourceBounds: Rect,
	val progress: Animatable<Float, AnimationVector1D>,
	val tapOffset: Offset?,
	val foregroundLayer: GraphicsLayer?,
) {
	internal val foreground = FloatingContextMenuForeground(foregroundLayer, progress)
	internal val isInForeground: Boolean get() = foreground.isInForeground
}

internal fun fitMessageMenuForeground(
	source: Rect,
	viewport: Rect,
	liftPx: Float,
	marginPx: Float,
): Rect? = fitFloatingMenuForeground(source, viewport, liftPx, marginPx)
