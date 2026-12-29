package me.floow.uikit.components.menu

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

/** Anchored variant of the Flow context menu. Place beside the trigger inside a wrapping Box. */
@Composable
fun FloatingOverflowMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    val inspection = LocalInspectionMode.current
    val progress = remember { Animatable(if (inspection) 1f else 0f) }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(expanded) {
        if (inspection) return@LaunchedEffect
        if (expanded) visible = true
        progress.animateTo(
            targetValue = if (expanded) 1f else 0f,
            animationSpec = if (expanded) spring(dampingRatio = 0.86f, stiffness = 480f) else tween(durationMillis = 140),
        )
        if (!expanded) visible = false
    }
    if (!expanded && !visible) return

    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val safeDrawing = WindowInsets.safeDrawing
    val leftInset = safeDrawing.getLeft(density, direction)
    val rightInset = safeDrawing.getRight(density, direction)
    val topInset = safeDrawing.getTop(density)
    val bottomInset = safeDrawing.getBottom(density)
    val margin = with(density) { 12.dp.roundToPx() }
    val gap = with(density) { 8.dp.toPx() }
    val windowSize = LocalWindowInfo.current.containerSize
    val availableSpace = with(density) {
        val width = (windowSize.width - leftInset - rightInset - margin * 2).coerceAtLeast(0).toDp()
        val height = (windowSize.height - topInset - bottomInset - margin * 2).coerceAtLeast(0).toDp()
        if (width > 0.dp && height > 0.dp) Modifier.widthIn(max = width).heightIn(max = height) else Modifier
    }
    val position = remember(leftInset, rightInset, topInset, bottomInset, margin, gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset = placeFloatingOverflowMenu(
                anchorBounds, windowSize, popupContentSize,
                leftInset, topInset, rightInset, bottomInset, margin, gap,
                alignToRight = layoutDirection == LayoutDirection.Ltr,
            )
        }
    }

    Popup(
        popupPositionProvider = position,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
    ) {
        FloatingMenuCardSurface(
            modifier = availableSpace
                .graphicsLayer {
                    val p = progress.value.coerceIn(0f, 1f)
                    alpha = (p * 5f).coerceAtMost(1f)
                    scaleX = lerp(0.86f, 1f, p)
                    scaleY = lerp(0.72f, 1f, p)
                    transformOrigin = TransformOrigin(if (direction == LayoutDirection.Ltr) 0.85f else 0.15f, 0f)
                }
                .semantics {
                    paneTitle = title
                    isTraversalGroup = true
                    dismiss { onDismissRequest(); true }
                },
            content = {
                CompositionLocalProvider(LocalFloatingMenuInteractive provides expanded) {
                    content()
                }
            },
        )
    }
}

internal fun placeFloatingOverflowMenu(
    anchorBounds: IntRect,
    windowSize: IntSize,
    menuSize: IntSize,
    leftInset: Int,
    topInset: Int,
    rightInset: Int,
    bottomInset: Int,
    margin: Int,
    gapPx: Float,
    alignToRight: Boolean,
): IntOffset {
    val left = (margin + leftInset).coerceAtMost(windowSize.width)
    val top = (margin + topInset).coerceAtMost(windowSize.height)
    val right = (windowSize.width - margin - rightInset).coerceAtLeast(left)
    val bottom = (windowSize.height - margin - bottomInset).coerceAtLeast(top)
    return placeFloatingContextMenu(
        safeBounds = Rect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat()),
        viewport = Rect(0f, 0f, windowSize.width.toFloat(), windowSize.height.toFloat()),
        anchorRect = Rect(anchorBounds.left.toFloat(), anchorBounds.top.toFloat(), anchorBounds.right.toFloat(), anchorBounds.bottom.toFloat()),
        settledAnchorRect = null,
        menuSize = menuSize,
        gapPx = gapPx,
        alignToRight = alignToRight,
        tapOffset = null,
    ).offset
}
