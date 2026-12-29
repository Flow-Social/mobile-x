package me.floow.uikit.components.media.viewer2

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import me.floow.uikit.theme.LocalSystemBarStyle
import me.floow.uikit.theme.SystemBarStyle
import me.floow.uikit.util.prefersDarkSystemIcons

@Composable
internal fun ViewerStatusChrome(
    backdropOpacity: () -> Float,
    modifier: Modifier = Modifier,
) {
    val theme = MaterialTheme.colorScheme
    val darkStatusIcons = if (LocalInspectionMode.current) {
        theme.background.prefersDarkSystemIcons()
    } else {
        val controller = LocalSystemBarStyle.current
        val token = remember { Any() }
        val base = controller.styleBelow(token)
        val statusBackdrop = (base.statusBarColor ?: theme.background).compositeOver(theme.background)
        val navBackdrop = (base.navigationBarColor ?: theme.surfaceContainer).compositeOver(theme.surfaceContainer)
        val nativeIncomingInk = platformViewerIncomingDarkStatusIcons()
        // SystemUI applies an ink change asynchronously; keep the actual incoming ink for the
        // whole session, including a reversed swipe, and animate only the contrast behind it.
        val sessionDarkStatusIcons = remember(token) {
            initialViewerUsesDarkStatusIcons(statusBackdrop, nativeIncomingInk ?: base.useDarkStatusBarIcons)
        }
        val currentBackdrop by rememberUpdatedState(backdropOpacity)
        val darkNavigationIcons by remember(navBackdrop, base.useDarkNavigationBarIcons) {
            derivedStateOf {
                iconsOnDimmedBackground(navBackdrop, base.useDarkNavigationBarIcons, currentBackdrop())
            }
        }
        val style = SystemBarStyle(
            statusBarColor = Color.Transparent,
            useDarkStatusBarIcons = sessionDarkStatusIcons,
            navigationBarColor = Color.Transparent,
            useDarkNavigationBarIcons = darkNavigationIcons,
            isNavigationBarContrastEnforced = false,
        )
        SideEffect { controller.update(token, style) }
        DisposableEffect(controller, token) {
            onDispose { controller.remove(token) }
        }
        PlatformViewerDialogBars(sessionDarkStatusIcons, darkNavigationIcons)
        sessionDarkStatusIcons
    }

    val inset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    if (inset > 0.dp) {
        // One continuous fade along the media edge, with no stop or boundary at the system inset.
        val tint = viewerStatusFadeTint(darkStatusIcons)
        Box(modifier.fillMaxWidth().height(inset + 112.dp).drawWithCache {
            val brush = Brush.verticalGradient(
                0f to tint,
                0.28f to tint.copy(alpha = 0.95f),
                0.58f to tint.copy(alpha = 0.56f),
                1f to tint.copy(alpha = 0f),
                endY = size.height,
            )
            onDrawBehind {
                val opacity = viewerStatusFadeOpacity(backdropOpacity())
                if (opacity > 0f) drawRect(brush, alpha = opacity)
            }
        })
    }
}

@Composable
internal expect fun platformViewerIncomingDarkStatusIcons(): Boolean?

@Composable
internal expect fun PlatformViewerDialogBars(darkStatusIcons: Boolean, darkNavigationIcons: Boolean)

internal fun viewerBackdropOpacity(
    phase: ViewerPhase,
    progress: Float,
    closeSceneStartProgress: Float,
    dismissProgress: Float,
): Float = when (phase) {
    ViewerPhase.Closed -> 0f
    ViewerPhase.Opening -> progress.coerceIn(0f, 1f)
    ViewerPhase.Opened -> 1f - dismissProgress.coerceIn(0f, 1f)
    ViewerPhase.Closing -> closeSceneStartProgress.coerceIn(0f, 1f) * (1f - progress.coerceIn(0f, 1f))
}

internal fun viewerStatusFadeTint(darkIcons: Boolean): Color =
    if (darkIcons) Color(0xFFE4E5EC) else Color.Black

internal fun viewerStatusFadeOpacity(backdrop: Float): Float {
    val progress = (backdrop / 0.25f).coerceIn(0f, 1f)
    val remainder = 1f - progress
    return 0.76f * (1f - remainder * remainder)
}

internal fun initialViewerUsesDarkStatusIcons(
    underlying: Color,
    incomingUsesDarkIcons: Boolean?,
): Boolean = incomingUsesDarkIcons ?: underlying.prefersDarkSystemIcons()

private fun iconsOnDimmedBackground(
    underlying: Color,
    underlyingUsesDarkIcons: Boolean?,
    opacity: Float,
): Boolean {
    if (underlyingUsesDarkIcons == false) return false
    return Color.Black.copy(alpha = opacity.coerceIn(0f, 1f))
        .compositeOver(underlying).prefersDarkSystemIcons()
}
