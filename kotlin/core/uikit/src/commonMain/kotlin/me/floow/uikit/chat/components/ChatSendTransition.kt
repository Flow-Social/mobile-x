package me.floow.uikit.chat.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

enum class ChatMediaSendAnchor { ImageDraft, VoiceDraft, SendControl }

sealed interface ChatSendSource

data class ChatMediaSendSource(val boundsInRoot: Rect) : ChatSendSource

/** Video already has its own preview flight; it only participates in the timeline lift. */
data object ChatVideoSendSource : ChatSendSource

data class ChatTextSendSource(
    val layout: TextLayoutResult,
    val originInRoot: Offset,
    val viewportInRoot: Rect,
) : ChatSendSource {
    private val lastVisibleLine = (0 until layout.lineCount).lastOrNull {
        originInRoot.y + layout.getLineTop(it) < viewportInRoot.bottom &&
            originInRoot.y + layout.getLineBottom(it) > viewportInRoot.top
    } ?: (layout.lineCount - 1).coerceAtLeast(0)

    // Use the line's visual caret so wrapped and right-to-left text start from the same place as typing.
    internal val trailingCaretInRoot = if (layout.lineCount > 0) {
        val caret = layout.getCursorRect(layout.getLineEnd(lastVisibleLine, visibleEnd = true))
        val point = originInRoot + caret.center
        Offset(point.x.coerceIn(viewportInRoot.left, viewportInRoot.right),
            point.y.coerceIn(viewportInRoot.top, viewportInRoot.bottom))
    } else originInRoot
}

@Stable
class ChatSendTransitions {
    private val pending = mutableStateMapOf<String, ChatSendFlight>()
    private var prepareTimeline: (() -> ChatSendTail?)? = null
    private var latestKey by mutableStateOf<String?>(null)

    internal val isPlacingAtTail: Boolean get() = pending.values.any { it.tail != null }

    internal fun attachTimeline(prepare: () -> ChatSendTail?): () -> Unit {
        prepareTimeline = prepare
        return { if (prepareTimeline === prepare) prepareTimeline = null }
    }

    fun start(key: String, source: ChatSendSource) {
        val prepare = prepareTimeline
        val tail = prepare?.invoke()
        // A send from old history still follows the usual scroll policy.
        if (prepare == null || tail != null) {
            pending[key] = ChatSendFlight(source, tail)
            latestKey = key
        }
    }

    internal operator fun get(key: String): ChatSendFlight? = pending[key]
    internal fun entries() = pending.toMap()
    internal fun latest() = latestKey?.let { pending[it] }
    internal fun latestText() = latest()?.takeIf { it.source is ChatTextSendSource }

    internal fun finish(key: String, flight: ChatSendFlight) {
        if (pending[key] === flight) {
            pending.remove(key)
            if (latestKey == key) latestKey = pending.keys.lastOrNull()
        }
    }
}

val LocalChatSendTransitions = staticCompositionLocalOf<ChatSendTransitions?> { null }

internal data class ChatSendTarget(val rectInRoot: Rect, val bubble: GraphicsLayer)

@Stable
internal class ChatSendFlight(
    val source: ChatSendSource,
    val tail: ChatSendTail?,
) {
    val progress = Animatable(0f)
    var target by mutableStateOf<ChatSendTarget?>(null)
    var videoTargetReady by mutableStateOf(false)
}

/** Retains the previous layout positions of the rows visible when the send starts. */
internal class ChatSendTail(
    private val before: Map<String, Float>,
    private val readTop: (String) -> Int?,
) {
    private var offsets by mutableStateOf<Map<String, Float>?>(null)
    private val progress = Animatable(0f)

    suspend fun animate() {
        progress.animateTo(1f, tween(TimelineLiftDuration, easing = FlyToBubble))
    }

    fun contains(key: String) = key in before

    fun freezeOffsets() {
        if (offsets == null) offsets = before.mapValues { (key, _) -> unfrozenOffset(key) }
    }

    private fun unfrozenOffset(key: String): Float {
        val old = before[key] ?: return 0f
        val new = readTop(key) ?: return 0f
        return (old - new).coerceAtLeast(0f)
    }

    fun translation(key: String): Float {
        val offset = offsets?.get(key) ?: unfrozenOffset(key)
        return offset * (1f - progress.value)
    }
}

private val FlyToBubble = CubicBezierEasing(0.20f, 0.01f, 0.28f, 0.91f)
private val HorizontalFlight = CubicBezierEasing(0.20f, 0.06f, 0.32f, 1f)
private const val TextFlightDuration = 155
private const val MediaFlightDuration = 205
private const val TimelineLiftDuration = 225

@Composable
fun ChatSendTransitionLayer(transitions: ChatSendTransitions, modifier: Modifier = Modifier) {
    val flights = transitions.entries()
    if (flights.isEmpty()) return
    var rootOrigin by remember { mutableStateOf(Offset.Zero) }
    val bubbleColor = ChatBubbleColors.Default.backgroundColor

    for ((id, flight) in flights) key(id, flight) {
        LaunchedEffect(flight) {
            try {
                val measured = withTimeoutOrNull(240L) {
                    snapshotFlow { flight.target != null || flight.videoTargetReady }.first { it }
                } == true
                if (measured) {
                    flight.tail?.freezeOffsets()
                    coroutineScope {
                        flight.tail?.let { tail -> launch { tail.animate() } }
                        val duration = when (flight.source) {
                            is ChatTextSendSource -> TextFlightDuration
                            is ChatMediaSendSource -> MediaFlightDuration
                            ChatVideoSendSource -> 0
                        }
                        flight.progress.animateTo(1f, tween(duration, easing = LinearEasing))
                    }
                }
            } finally {
                transitions.finish(id, flight)
            }
        }
    }
    Canvas(modifier.fillMaxSize().onGloballyPositioned { rootOrigin = it.positionInRoot() }) {
        for (flight in flights.values) {
            val source = flight.source
            if (source is ChatMediaSendSource) {
                val target = flight.target ?: continue
                val destination = target.rectInRoot.translate(-rootOrigin)
                if (destination.width <= 0f || destination.height <= 0f) continue
                val start = source.boundsInRoot.translate(-rootOrigin)
                val raw = flight.progress.value
                val travel = FlyToBubble.transform(raw)
                val center = start.center + (destination.center - start.center) * travel
                val initialScale = minOf(start.width / destination.width, start.height / destination.height)
                    .coerceIn(0.62f, 1f)
                val uniformScale = mix(initialScale, 1f, travel)
                target.bubble.alpha = mix(0.42f, 1f, travel)
                translate(center.x - destination.width * uniformScale / 2f, center.y - destination.height * uniformScale / 2f) {
                    scale(uniformScale, uniformScale, Offset.Zero) { drawLayer(target.bubble) }
                }
                continue
            }
            if (source !is ChatTextSendSource) continue
            val from = source.originInRoot - rootOrigin
            val clip = source.viewportInRoot.translate(-rootOrigin)
            val target = flight.target
            val raw = flight.progress.value
            if (target == null || raw == 0f) {
                clipRect(clip.left, clip.top, clip.right, clip.bottom) {
                    drawText(source.layout, topLeft = from)
                }
                continue
            }

            val launchProgress = ((raw - 0.08f) / 0.92f).coerceIn(0f, 1f)
            val x = HorizontalFlight.transform(launchProgress)
            val y = FlyToBubble.transform(launchProgress)
            val destination = target.rectInRoot.translate(-rootOrigin)
            val caret = source.trailingCaretInRoot - rootOrigin
            val launchShell = Rect(
                caret.x - 12.dp.toPx(),
                caret.y - 10.dp.toPx(),
                caret.x + 12.dp.toPx(),
                caret.y + 10.dp.toPx(),
            )
            // Load the spring at the caret, then settle at the measured position.
            // Only translation changes; the captured text and final bubble keep their size.
            val windUp = sin(PI * (raw / 0.21f).coerceIn(0f, 1f)).toFloat()
            val settle = sin(PI * ((raw - 0.69f) / 0.31f).coerceIn(0f, 1f)).toFloat()
            val springOffset = 4.dp.toPx() * windUp * windUp - 3.dp.toPx() * settle * settle
            val shell = Rect(
                mix(launchShell.left, destination.left, x),
                mix(launchShell.top, destination.top, y) + springOffset,
                mix(launchShell.right, destination.right, x),
                mix(launchShell.bottom, destination.bottom, y) + springOffset,
            )
            val actualBubbleAlpha = ((raw - 0.48f) / 0.46f).coerceIn(0f, 1f)
            val panelToBubble = (raw / 0.35f).coerceIn(0f, 1f)
            val sourceAlpha = 1f - actualBubbleAlpha
            if (sourceAlpha > 0f) {
                drawRoundRect(
                    color = bubbleColor,
                    topLeft = shell.topLeft,
                    size = shell.size,
                    cornerRadius = CornerRadius(mix(12.dp.toPx(), 20.dp.toPx(), y)),
                    alpha = panelToBubble,
                )
                val fontColor = source.layout.layoutInput.style.color
                val textColor = lerp(if (fontColor == Color.Unspecified) Color.Black else fontColor, Color.White, panelToBubble)
                val landingCaret = Offset(destination.right - 13.dp.toPx(), destination.bottom - 14.dp.toPx())
                val textPoint = from + Offset((landingCaret.x - caret.x) * x, (landingCaret.y - caret.y) * y + springOffset)
                clipRect(
                    mix(clip.left, 0f, x),
                    mix(clip.top, 0f, y),
                    mix(clip.right, size.width, x),
                    mix(clip.bottom, size.height, y),
                ) {
                    drawText(source.layout, color = textColor, topLeft = textPoint, alpha = sourceAlpha)
                }
            }
            if (actualBubbleAlpha > 0f && destination.width > 0 && destination.height > 0) {
                val layer = target.bubble
                layer.alpha = actualBubbleAlpha
                // Move the real bubble at its measured size. Scaling its layer also
                // stretches glyphs and makes the handoff look like a second resize.
                val tailAllowance = 8.dp.toPx() * ((raw - 0.68f) / 0.24f).coerceIn(0f, 1f)
                clipRect(shell.left - tailAllowance, shell.top, shell.right + tailAllowance, shell.bottom + tailAllowance) {
                    translate(shell.center.x - destination.width / 2f, shell.center.y - destination.height / 2f) {
                        drawLayer(layer)
                    }
                }
            }
        }
    }
}

private fun mix(from: Float, to: Float, fraction: Float): Float = from + (to - from) * fraction
