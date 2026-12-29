package me.floow.uikit.chat.components.videocircle

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

private val FlightBackdropDim = Color(0x5B0F1015)
private val FlightBackdropGradient = listOf(Color(0x48FFFFFF), Color(0x4E121213), Color(0x7A121213))
private val FlightImageSize = 340.dp

@Stable
class VideoCircleFlight(
    val messageUiKey: String,
    val sourceBounds: Rect,
    val thumbnailPath: String?,
    val preview: ImageBitmap?,
) {
    var landed by mutableStateOf(false)
        internal set
}

@Composable
fun VideoCircleFlightOverlay(
    flight: VideoCircleFlight,
    targetBounds: () -> Rect?,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) = key(flight) {
    val isInspection = LocalInspectionMode.current
    val currentTarget by rememberUpdatedState(targetBounds)
    val currentOnFinished by rememberUpdatedState(onFinished)
    val movement = remember { Animatable(if (isInspection) 0.25f else 0f) }
    val landingFade = remember { Animatable(0f) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var lastTarget by remember { mutableStateOf<Rect?>(null) }
    val backdropGradient = remember { Brush.verticalGradient(FlightBackdropGradient) }

    // The destination can move while the chat follows the latest message and the recording
    // zoom is settling. Keep the most recent valid measurement through the handoff.
    LaunchedEffect(Unit) {
        snapshotFlow {
            currentTarget()?.takeIf { it.width > 0f && it.height >= it.width * 0.95f }
        }.filterNotNull().collect { lastTarget = it }
    }
    LaunchedEffect(isInspection) {
        if (isInspection) return@LaunchedEffect
        try {
            val target = withTimeoutOrNull(100L) { snapshotFlow { lastTarget }.filterNotNull().first() }
            if (target != null) movement.animateTo(1f, VideoCircleMotion.FlightSpec)
            flight.landed = true
            landingFade.animateTo(1f, tween(VideoCircleMotion.LandingFadeDurationMs, easing = FastOutLinearInEasing))
        } finally {
            currentOnFinished()
        }
    }

    Box(modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }) {
        val backdrop = Modifier.fillMaxSize().graphicsLayer {
            alpha = (1f - movement.value) * (1f - landingFade.value)
        }
        Box(backdrop.background(FlightBackdropDim))
        Box(backdrop.background(backdropGradient))

        Box(
            Modifier.size(FlightImageSize).graphicsLayer {
                val source = flight.sourceBounds
                val target = lastTarget ?: source
                val progress = movement.value
                val diameter = source.width + (target.width - source.width) * progress
                val center = source.center + (target.center - source.center) * progress - origin
                scaleX = diameter / size.width
                scaleY = scaleX
                translationX = center.x - size.width / 2f
                translationY = center.y - size.height / 2f
                alpha = 1f - landingFade.value
                clip = true
                shape = CircleShape
            },
        ) {
            val preview = flight.preview
            when {
                preview != null -> Image(
                    bitmap = preview,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                !flight.thumbnailPath.isNullOrBlank() -> AsyncImage(
                    model = flight.thumbnailPath,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                else -> VideoCircleShell(size = FlightImageSize)
            }
        }
    }
}

@Preview
@Composable
private fun VideoCircleFlightOverlayPreview() {
    FlowPreview(darkTheme = true) {
        val density = LocalDensity.current
        val sourceBounds = remember(density) {
            with(density) {
                Rect(70.dp.toPx(), 160.dp.toPx(), 290.dp.toPx(), 380.dp.toPx())
            }
        }
        val targetBounds = remember(density) {
            with(density) {
                Rect(120.dp.toPx(), 100.dp.toPx(), 280.dp.toPx(), 260.dp.toPx())
            }
        }
        val flight = remember(sourceBounds) {
            VideoCircleFlight(
                messageUiKey = "flight_preview",
                sourceBounds = sourceBounds,
                thumbnailPath = "https://images.unsplash.com/photo-1534528741775-53994a69daeb?w=600",
                preview = null,
            )
        }
        Box(
            Modifier
                .size(width = 360.dp, height = 560.dp)
                .background(Color(0xFF121217))
        ) {
            VideoCircleFlightOverlay(
                flight = flight,
                targetBounds = { targetBounds },
                onFinished = {},
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
