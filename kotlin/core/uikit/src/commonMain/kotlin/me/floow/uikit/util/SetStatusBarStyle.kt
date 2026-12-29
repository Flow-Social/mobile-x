package me.floow.uikit.util

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import me.floow.uikit.theme.LocalSystemBarStyle
import me.floow.uikit.theme.SystemBarStyle

@Composable
fun SetSystemBarStyle(
    statusBarColor: Color? = null,
    darkStatusBarIcons: Boolean? = null,
    navigationBarColor: Color? = null,
    darkNavigationBarIcons: Boolean? = null,
    navigationBarContrastEnforced: Boolean? = null
) {
    if (androidx.compose.ui.platform.LocalInspectionMode.current) return

    val controller = LocalSystemBarStyle.current
    val token = remember { Any() }
    val style = SystemBarStyle(
        statusBarColor = statusBarColor,
        useDarkStatusBarIcons = darkStatusBarIcons,
        navigationBarColor = navigationBarColor,
        useDarkNavigationBarIcons = darkNavigationBarIcons,
        isNavigationBarContrastEnforced = navigationBarContrastEnforced
    )

    SideEffect {
        controller.update(token, style)
    }

    DisposableEffect(controller, token) {
        onDispose {
            controller.remove(token)
        }
    }
}

@Composable
fun SetStatusBarStyle(
    color: Color,
    darkIcons: Boolean
) {
    SetSystemBarStyle(
        statusBarColor = color,
        darkStatusBarIcons = darkIcons
    )
}

// Black and white have equal contrast at this luminance. Pick the more legible ink.
internal fun Color.prefersDarkSystemIcons(): Boolean = luminance() > 0.179f

@Composable
internal fun SetSheetStatusBarStyle(
    scrimOpacity: () -> Float,
    surfaceAtStatusBar: () -> Color?,
) {
    if (androidx.compose.ui.platform.LocalInspectionMode.current) return
    val controller = LocalSystemBarStyle.current
    val token = remember { Any() }
    val base = controller.styleBelow(token)
    val background = MaterialTheme.colorScheme.background
    val currentScrim by rememberUpdatedState(scrimOpacity)
    val currentSurface by rememberUpdatedState(surfaceAtStatusBar)
    val useDarkIcons by remember(base, background) {
        derivedStateOf {
            sheetUsesDarkStatusIcons(
                underlyingColor = (base.statusBarColor ?: background).compositeOver(background),
                underlyingUsesDarkIcons = base.useDarkStatusBarIcons,
                scrimOpacity = currentScrim(),
                surfaceAtStatusBar = currentSurface(),
            )
        }
    }
    val style = SystemBarStyle(
        statusBarColor = Color.Transparent,
        useDarkStatusBarIcons = useDarkIcons,
    )
    SideEffect { controller.update(token, style) }
    DisposableEffect(controller, token) {
        onDispose { controller.remove(token) }
    }
}

internal fun sheetUsesDarkStatusIcons(
    underlyingColor: Color,
    underlyingUsesDarkIcons: Boolean?,
    scrimOpacity: Float,
    surfaceAtStatusBar: Color?,
): Boolean {
    if (surfaceAtStatusBar != null) return surfaceAtStatusBar.prefersDarkSystemIcons()
    if (underlyingUsesDarkIcons == false) return false // Profile hero already uses light ink.
    return Color.Black.copy(alpha = scrimOpacity.coerceIn(0f, 1f))
        .compositeOver(underlyingColor).prefersDarkSystemIcons()
}
