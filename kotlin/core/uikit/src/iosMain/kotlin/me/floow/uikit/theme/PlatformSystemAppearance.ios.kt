package me.floow.uikit.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.luminance

/** Supplies overrides to the owning Compose UIViewController, without changing its interface style. */
val LocalIosStatusBarOverride = staticCompositionLocalOf<(Boolean?) -> Unit> { {} }

@Composable
actual fun PlatformSystemAppearance(
    colorScheme: ColorScheme,
    systemBarStyle: SystemBarStyle,
) {
    val setDarkIcons = LocalIosStatusBarOverride.current
    SideEffect {
        setDarkIcons(systemBarStyle.useDarkStatusBarIcons ?: (colorScheme.background.luminance() > 0.5f))
    }
}
