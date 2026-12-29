package me.floow.uikit.components.menu

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.launch
import me.floow.uikit.platform.PlatformBackHandler
import me.floow.uikit.theme.FlowIconSize
import kotlin.math.roundToInt

data class FloatingContextMenuAction(
    val label: String,
    val icon: Painter,
    val onClick: () -> Unit,
    val sectionBreakBefore: Boolean = false,
    val destructive: Boolean = false,
    val mirrorIcon: Boolean = false,
)

/** A live recording of the selected content, shown above the scrim during the menu animation. */
class FloatingContextMenuForeground(
    internal val layer: GraphicsLayer?,
    internal val progress: Animatable<Float, AnimationVector1D> = Animatable(0f),
) {
    internal var enabled by mutableStateOf(false)
    private val foregroundVisible by derivedStateOf(structuralEqualityPolicy()) {
        enabled && progress.value > 0f
    }
    val isInForeground: Boolean
        get() = foregroundVisible && layer?.size?.let { it != IntSize.Zero } == true
}

/** [anchorRect], [sourceBounds], and [hostBounds] are local to this full-size overlay host. */
@Composable
fun FloatingContextMenu(
    actions: List<FloatingContextMenuAction>,
    anchorRect: Rect,
    sourceBounds: Rect,
    hostBounds: Rect,
    contentBounds: Rect,
    foreground: FloatingContextMenuForeground,
    title: String,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val safeDrawing = WindowInsets.safeDrawing
    val viewport = contentBounds.intersect(
        Rect(
            left = safeDrawing.getLeft(density, direction).toFloat(),
            top = safeDrawing.getTop(density).toFloat(),
            right = hostBounds.right - safeDrawing.getRight(density, direction),
            bottom = hostBounds.bottom - safeDrawing.getBottom(density),
        ),
    )
    FloatingContextMenuOverlay(
        actions = actions,
        anchorRect = anchorRect,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        title = title,
        viewportRect = viewport,
        sourceBounds = sourceBounds,
        foreground = foreground,
        foregroundViewport = viewport,
    )
}

@Composable
internal fun FloatingContextMenuOverlay(
    actions: List<FloatingContextMenuAction>,
    anchorRect: Rect?,
    onDismissRequest: () -> Unit,
    modifier: Modifier,
    viewportRect: Rect? = null,
    alignToRight: Boolean? = null,
    tapOffset: Offset? = null,
    topClearance: Dp = 12.dp,
    title: String? = null,
    sourceBounds: Rect? = null,
    foreground: FloatingContextMenuForeground? = null,
    foregroundViewport: Rect? = null,
    sessionKey: Any? = null,
    windowHost: (@Composable (dismiss: () -> Unit, content: @Composable () -> Unit) -> Unit)? = null,
) {
    if (actions.isEmpty()) return
    val isInspection = LocalInspectionMode.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val currentDismiss by rememberUpdatedState(onDismissRequest)
    val progress = foreground?.progress ?: remember { Animatable(if (isInspection) 1f else 0f) }
    var isClosing by remember(sessionKey) { mutableStateOf(false) }
    LaunchedEffect(progress, isInspection) {
        if (!isInspection) {
            haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
            progress.animateTo(1f, spring(dampingRatio = 0.86f, stiffness = 480f))
        }
    }
    fun close(action: (() -> Unit)? = null) {
        if (isClosing) return
        isClosing = true
        scope.launch {
            progress.animateTo(0f, tween(durationMillis = 140))
            if (action == null) currentDismiss() else action()
        }
    }

    val colorScheme = MaterialTheme.colorScheme
    val scrim = colorScheme.scrim
    val scrimOpacity = if (colorScheme.surface.luminance() < 0.5f) 0.58f else 0.42f
    val hostDensity = LocalDensity.current
    val keyboardHeightPx = WindowInsets.ime.getBottom(hostDensity)
    val settledForeground = if (sourceBounds != null && foreground?.layer != null && foregroundViewport != null) {
        with(hostDensity) {
            fitFloatingMenuForeground(sourceBounds, foregroundViewport, 3.dp.toPx(), 6.dp.toPx())
        }
    } else null
    val foregroundEnabled = settledForeground != null
    DisposableEffect(foreground, foregroundEnabled) {
        foreground?.enabled = foregroundEnabled
        onDispose { foreground?.enabled = false }
    }
    val dismissBackdrop = Modifier.clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        onClick = { close() },
    ).then(if (title != null) Modifier.clearAndSetSemantics {} else Modifier)

    if (title != null && windowHost == null) PlatformBackHandler { close() }

    // Keep any highlighted content in its own Compose root; an optional second window only hosts the card.
    Canvas(Modifier.fillMaxSize().then(if (windowHost == null) dismissBackdrop else Modifier)) {
        val p = progress.value.coerceIn(0f, 1f)
        drawRect(scrim.copy(alpha = p * scrimOpacity))
        if (foreground?.isInForeground != true || sourceBounds == null || foregroundViewport == null || settledForeground == null) {
            return@Canvas
        }
        val layer = foreground.layer ?: return@Canvas
        drawFloatingMenuForeground(layer, sourceBounds, foregroundViewport, settledForeground, p)
    }

    val content: @Composable () -> Unit = {
        val density = LocalDensity.current
        val direction = LocalLayoutDirection.current
        val systemBars = WindowInsets.systemBars
        val safeDrawing = WindowInsets.safeDrawing
        val statusTop = (if (title != null) safeDrawing else systemBars).getTop(density)
        val navigationBottom = systemBars.getBottom(density)
        val imeBottom = if (windowHost == null) WindowInsets.ime.getBottom(density) else 0
        val safeLeft = if (title != null) safeDrawing.getLeft(density, direction) else 0
        val safeRight = if (title != null) safeDrawing.getRight(density, direction) else 0
        val safeBottom = if (title != null) safeDrawing.getBottom(density) else 0

        SubcomposeLayout(modifier) { constraints ->
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val sidePadding = 16.dp.roundToPx().coerceAtMost(width / 2)
            val left = (safeLeft + sidePadding).coerceAtMost(width / 2)
            val right = (width - safeRight - sidePadding).coerceAtLeast(left)
            val bottom = (height - maxOf(navigationBottom, imeBottom, safeBottom) - 12.dp.roundToPx()).coerceAtLeast(0)
            val top = (statusTop + topClearance.roundToPx()).coerceAtMost(bottom)
            val gap = 8.dp.toPx()

            val card = subcompose("card") {
                FloatingContextMenuCard(actions, title, onDismissRequest = { close() }) { close(it.onClick) }
            }.single().measure(
                Constraints(maxWidth = right - left, maxHeight = bottom - top)
            )
            val viewport = viewportRect ?: Rect(0f, top.toFloat(), width.toFloat(), bottom.toFloat())
            val placement = placeFloatingContextMenu(
                safeBounds = Rect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat()),
                viewport = viewport,
                anchorRect = anchorRect,
                settledAnchorRect = settledForeground,
                menuSize = IntSize(card.width, card.height),
                gapPx = gap,
                alignToRight = alignToRight,
                tapOffset = tapOffset,
            )

            val windowBackdrop = if (windowHost != null) {
                subcompose("windowBackdrop") {
                    Canvas(dismissBackdrop) {
                        val keyboardHeight = keyboardHeightPx.toFloat().coerceIn(0f, size.height)
                        drawRect(
                            color = scrim.copy(alpha = progress.value.coerceIn(0f, 1f) * scrimOpacity),
                            topLeft = Offset(0f, size.height - keyboardHeight),
                            size = Size(size.width, keyboardHeight),
                        )
                    }
                }.single().measure(Constraints.fixed(width, height))
            } else null
            layout(width, height) {
                windowBackdrop?.place(0, 0)
                card.placeWithLayer(placement.offset.x, placement.offset.y) {
                    val p = progress.value.coerceIn(0f, 1f)
                    alpha = (p * 5f).coerceAtMost(1f)
                    scaleX = lerp(0.86f, 1f, p)
                    scaleY = lerp(0.72f, 1f, p)
                    transformOrigin = placement.pivot
                }
            }
        }
    }
    if (windowHost != null) windowHost({ close() }, content) else content()
}


internal fun fitFloatingMenuForeground(source: Rect, viewport: Rect, liftPx: Float, marginPx: Float): Rect? {
    if (source.isEmpty) return null
    val usableWidth = viewport.width - marginPx * 2
    val usableHeight = viewport.height - marginPx * 2
    if (usableWidth <= 0 || usableHeight <= 0) return null
    val scale = minOf(1.025f, usableWidth / source.width, usableHeight / source.height)
    val width = (source.width * scale).coerceAtMost(usableWidth)
    val height = (source.height * scale).coerceAtMost(usableHeight)
    val minX = viewport.left + marginPx
    val minY = viewport.top + marginPx
    return Rect(
        offset = Offset(
            x = (source.center.x - width / 2).coerceIn(minX, (viewport.right - marginPx - width).coerceAtLeast(minX)),
            y = (source.center.y - height / 2 - liftPx).coerceIn(minY, (viewport.bottom - marginPx - height).coerceAtLeast(minY)),
        ),
        size = Size(width, height),
    )
}

private fun DrawScope.drawFloatingMenuForeground(
    layer: GraphicsLayer,
    source: Rect,
    viewport: Rect,
    target: Rect,
    progress: Float,
) {
    val scale = lerp(1f, target.width / source.width, progress)
    val travel = (target.center - source.center) * progress
    clipRect(viewport.left, viewport.top, viewport.right, viewport.bottom) {
        withTransform({
            translate(left = travel.x, top = travel.y)
            scale(scale, scale, pivot = source.center)
            translate(left = source.left, top = source.top)
        }) {
            drawLayer(layer)
        }
    }
}

internal data class FloatingContextMenuPlacement(val offset: IntOffset, val pivot: TransformOrigin)

internal fun placeFloatingContextMenu(
    safeBounds: Rect,
    viewport: Rect,
    anchorRect: Rect?,
    settledAnchorRect: Rect?,
    menuSize: IntSize,
    gapPx: Float,
    alignToRight: Boolean?,
    tapOffset: Offset?,
): FloatingContextMenuPlacement {
    val anchor = settledAnchorRect ?: anchorRect?.intersect(viewport)?.takeUnless { it.isEmpty }
    val isTall = anchor != null && anchor.height >= safeBounds.height * 0.45f
    val reference = if (isTall && tapOffset != null && viewport.contains(tapOffset)) Rect(tapOffset, Size.Zero) else anchor
    val roomBelow = reference != null && reference.bottom + gapPx + menuSize.height <= safeBounds.bottom
    val x = when {
        anchor == null -> safeBounds.center.x - menuSize.width / 2f
        alignToRight == true || (alignToRight == null && anchor.center.x > viewport.center.x) ->
            anchor.right - menuSize.width
        else -> anchor.left
    }.roundToInt().coerceIn(safeBounds.left.roundToInt(), (safeBounds.right - menuSize.width).roundToInt().coerceAtLeast(safeBounds.left.roundToInt()))
    val y = when {
        reference == null -> safeBounds.center.y - menuSize.height / 2f
        roomBelow -> reference.bottom + gapPx
        else -> reference.top - gapPx - menuSize.height
    }.roundToInt().coerceIn(safeBounds.top.roundToInt(), (safeBounds.bottom - menuSize.height).roundToInt().coerceAtLeast(safeBounds.top.roundToInt()))
    val pivotX = if (menuSize.width > 0 && (tapOffset != null || anchor != null)) {
        (((tapOffset ?: checkNotNull(anchor).center).x - x) / menuSize.width).coerceIn(0.15f, 0.85f)
    } else 0.5f
    return FloatingContextMenuPlacement(
        offset = IntOffset(x, y),
        pivot = TransformOrigin(pivotX, if (roomBelow) 0f else 1f),
    )
}

@Composable
private fun FloatingContextMenuCard(
    actions: List<FloatingContextMenuAction>,
    title: String?,
    onDismissRequest: () -> Unit,
    onActionClick: (FloatingContextMenuAction) -> Unit,
) {
    val firstActionFocus = if (title != null) remember { FocusRequester() } else null
    FloatingMenuCardSurface(
        modifier = if (title == null) Modifier else Modifier
            .semantics {
                paneTitle = title
                isTraversalGroup = true
                dismiss { onDismissRequest(); true }
            }
            .onPreviewKeyEvent { event ->
                if (event.key == Key.Escape && event.type == KeyEventType.KeyUp) {
                    onDismissRequest()
                    true
                } else false
            },
    ) {
        actions.forEachIndexed { index, action ->
            if (index > 0 && action.sectionBreakBefore) FloatingMenuDivider()
            FloatingMenuItem(
                label = action.label,
                icon = action.icon,
                destructive = action.destructive,
                mirrorIcon = action.mirrorIcon,
                modifier = if (index == 0 && firstActionFocus != null) Modifier.focusRequester(firstActionFocus) else Modifier,
                onClick = { onActionClick(action) },
            )
        }
    }
    if (firstActionFocus != null && !LocalInspectionMode.current) {
        LaunchedEffect(firstActionFocus) { firstActionFocus.requestFocus() }
    }
}

@Composable
internal fun FloatingMenuCardSurface(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .width(240.dp)
            .shadow(24.dp, shape)
            .clip(shape)
            .background(colors.surfaceContainerHigh)
            .border(0.5.dp, colors.outlineVariant, shape)
            .verticalScroll(rememberScrollState()),
        content = content,
    )
}

@Composable
fun FloatingMenuDivider() {
    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
}

internal val LocalFloatingMenuInteractive = staticCompositionLocalOf { true }

@Composable
fun FloatingMenuItem(
    label: String,
    icon: Painter,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    destructive: Boolean = false,
    mirrorIcon: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val baseColor = if (destructive) colors.error else colors.onSurface
    val color = if (enabled) baseColor else baseColor.copy(alpha = 0.38f)
    val canClick = enabled && LocalFloatingMenuInteractive.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled = canClick, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            painter = icon,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(FlowIconSize.ContextMenu).then(
                if (mirrorIcon) Modifier.graphicsLayer(scaleX = -1f) else Modifier
            ),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = color,
            modifier = if (trailing != null) Modifier.weight(1f) else Modifier,
        )
        trailing?.invoke()
    }
}
