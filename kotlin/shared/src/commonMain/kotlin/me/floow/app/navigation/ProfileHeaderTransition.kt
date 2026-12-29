package me.floow.app.navigation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import me.floow.uikit.components.media.viewer2.lerpRect

internal enum class ProfileHeaderPart { Avatar, Name, Status }

internal class ProfileHeaderEndpoint {
    var page by mutableStateOf<LayoutCoordinates?>(null)
    var flight by mutableStateOf<ProfileHeaderFlight?>(null)
    private val parts = ProfileHeaderPart.entries.map { ProfileHeaderDrawing(this) }

    fun part(part: ProfileHeaderPart): ProfileHeaderDrawing = parts[part.ordinal]

    fun startFlight(): ProfileHeaderFlight? =
        if (parts.any { it.drawing != null && it.bounds() != null }) ProfileHeaderFlight(this) else null
}

internal class ProfileHeaderDrawing(private val endpoint: ProfileHeaderEndpoint) {
    var coordinates by mutableStateOf<LayoutCoordinates?>(null)
    var drawing by mutableStateOf<GraphicsLayer?>(null)

    fun bounds(): Rect? {
        val page = endpoint.page?.takeIf { it.isAttached } ?: return null
        val child = coordinates?.takeIf { it.isAttached } ?: return null
        // Page-local bounds exclude SwipeBackOverlay's animated horizontal offset.
        val full = page.localBoundingBoxOf(child, clipBounds = false)
        val visible = page.localBoundingBoxOf(child, clipBounds = true)
        if (full.isEmpty || visible.width < full.width - 1f || visible.height < full.height - 1f) return null
        return full
    }
}

internal class ProfileHeaderFlight(val source: ProfileHeaderEndpoint) {
    val target = ProfileHeaderEndpoint()
    var swipeProgress by mutableStateOf<(() -> Float)?>(null)

    fun visibleAt(part: ProfileHeaderPart, progress: Float): Boolean {
        if (progress <= 0f || progress >= 1f) return false
        val outgoing = source.part(part)
        val incoming = target.part(part)
        return outgoing.drawing != null && incoming.drawing != null &&
            outgoing.bounds() != null && incoming.bounds() != null
    }
}

private val LocalProfileHeaderEndpoint = staticCompositionLocalOf<ProfileHeaderEndpoint?> { null }

@Composable
internal fun ProfileHeaderScope(
    endpoint: ProfileHeaderEndpoint?,
    content: @Composable () -> Unit,
) {
    if (endpoint == null) {
        content()
        return
    }
    Box(Modifier.fillMaxSize().onGloballyPositioned { endpoint.page = it }) {
        CompositionLocalProvider(LocalProfileHeaderEndpoint provides endpoint, content = content)
    }
}

@Composable
internal fun profileHeaderTransitionModifier(part: ProfileHeaderPart): Modifier {
    val endpoint = LocalProfileHeaderEndpoint.current ?: return Modifier
    val captured = endpoint.part(part)
    val layer = rememberGraphicsLayer()
    // Only the lifted layer moves during an interactive swipe. Keeping the exact same
    // pixels recorded avoids re-rendering both avatars and labels on every swipe tick.
    val drawnByFlight by remember(endpoint, part) {
        derivedStateOf {
            val flight = endpoint.flight
            val progress = flight?.swipeProgress?.invoke()
            flight != null && progress != null && flight.visibleAt(part, progress)
        }
    }
    DisposableEffect(captured, layer) {
        onDispose {
            if (captured.drawing === layer) {
                captured.drawing = null
                captured.coordinates = null
            }
        }
    }
    return Modifier
        .onGloballyPositioned { captured.coordinates = it }
        .drawWithContent {
            // Lift the existing pixels; these drawing layers add neither hit targets nor semantics.
            layer.record { this@drawWithContent.drawContent() }
            if (captured.drawing !== layer) captured.drawing = layer
            if (!drawnByFlight) drawLayer(layer)
        }
}

@Composable
internal fun ProfileHeaderTransitionLayer(
    flight: ProfileHeaderFlight,
    swipeProgress: () -> Float,
    modifier: Modifier = Modifier,
) {
    val paint = remember { Paint() }
    val progress by rememberUpdatedState(swipeProgress)
    DisposableEffect(flight) {
        flight.source.flight = flight
        flight.target.flight = flight
        flight.swipeProgress = { progress() }
        onDispose {
            flight.swipeProgress = null
            if (flight.source.flight === flight) flight.source.flight = null
            flight.target.flight = null
        }
    }
    Canvas(modifier.fillMaxSize()) {
        val awayFromProfile = progress()
        val travel = 1f - awayFromProfile
        for (part in ProfileHeaderPart.entries) {
            if (!flight.visibleAt(part, awayFromProfile)) continue
            val source = flight.source.part(part)
            val target = flight.target.part(part)
            val start = source.bounds() ?: continue
            val finish = target.bounds() ?: continue
            val outgoing = source.drawing ?: continue
            val incoming = target.drawing ?: continue
            val frame = lerpRect(start, finish, travel)
            if (part == ProfileHeaderPart.Avatar) {
                val blend = ((travel - 0.2f) / 0.6f).coerceIn(0f, 1f)
                drawHeaderLayer(outgoing, frame, 1f - blend, paint)
                drawHeaderLayer(incoming, frame, blend, paint)
            } else {
                val labels = profileHeaderLabelFrame(start, finish, travel)
                drawHeaderLayer(outgoing, labels.outgoing, labels.outgoingAlpha, paint)
                drawHeaderLayer(incoming, labels.incoming, labels.incomingAlpha, paint)
            }
        }
    }
}

internal data class ProfileHeaderLabelFrame(
    val outgoing: Rect,
    val incoming: Rect,
    val outgoingAlpha: Float,
    val incomingAlpha: Float,
)

internal fun profileHeaderLabelFrame(start: Rect, finish: Rect, travel: Float): ProfileHeaderLabelFrame {
    val p = travel.coerceIn(0f, 1f)
    val center = start.center + (finish.center - start.center) * p
    // Different fonts/long names keep their own proportions instead of being stretched into each other.
    val scaleRatio = (finish.height / start.height).coerceIn(0.85f, 1.15f)
    val outgoingScale = 1f + (scaleRatio - 1f) * p
    val incomingScale = 1f + (1f / scaleRatio - 1f) * (1f - p)
    val outgoingSize = Size(start.width * outgoingScale, start.height * outgoingScale)
    val incomingSize = Size(finish.width * incomingScale, finish.height * incomingScale)
    return ProfileHeaderLabelFrame(
        outgoing = Rect(center - Offset(outgoingSize.width / 2f, outgoingSize.height / 2f), outgoingSize),
        incoming = Rect(center - Offset(incomingSize.width / 2f, incomingSize.height / 2f), incomingSize),
        // Cross briefly at the same point; prioritize legibility rather than stacking two full labels.
        outgoingAlpha = 1f - ((p - 0.08f) / 0.61f).coerceIn(0f, 1f),
        incomingAlpha = ((p - 0.28f) / 0.6f).coerceIn(0f, 1f),
    )
}

private fun DrawScope.drawHeaderLayer(layer: GraphicsLayer, bounds: Rect, alpha: Float, paint: Paint) {
    if (alpha == 0f || layer.size.width <= 0 || layer.size.height <= 0) return
    drawIntoCanvas { canvas ->
        if (alpha < 1f) {
            paint.alpha = alpha
            canvas.saveLayer(bounds, paint)
        }
        translate(bounds.left, bounds.top) {
            scale(bounds.width / layer.size.width, bounds.height / layer.size.height, Offset.Zero) {
                drawLayer(layer)
            }
        }
        if (alpha < 1f) canvas.restore()
    }
}
