package me.floow.uikit.theme

import android.app.Activity
import android.graphics.drawable.ColorDrawable
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

@Composable
actual fun PlatformSystemAppearance(
    colorScheme: ColorScheme,
    systemBarStyle: SystemBarStyle
) {
    if (androidx.compose.ui.platform.LocalInspectionMode.current) return

    val view = LocalView.current
    if (view.isInEditMode) return

    val activity = view.context as? Activity ?: return
    @Suppress("DEPRECATION")
    val defaultStatusBarContrastEnforced = remember(view) {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && activity.window.isStatusBarContrastEnforced
    }
    val defaultNavigationBarContrastEnforced = remember(view) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            activity.window.isNavigationBarContrastEnforced
        } else {
            false
        }
    }

    @Suppress("DEPRECATION")
    SideEffect {
        val window = activity.window
        window.setBackgroundDrawable(ColorDrawable(colorScheme.surfaceContainer.toArgb()))

        val appliedStatusBarColor = systemBarStyle.statusBarColor ?: colorScheme.background
        val appliedNavigationBarColor = systemBarStyle.navigationBarColor
            ?: colorScheme.surfaceContainer

        window.statusBarColor = appliedStatusBarColor.toArgb()
        window.navigationBarColor = appliedNavigationBarColor.toArgb()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Explicitly transparent screens are already choosing ink against their real canvas.
            // Don't let Android insert a second, rectangular scrim over that content.
            window.isStatusBarContrastEnforced =
                (systemBarStyle.statusBarColor?.alpha != 0f) && defaultStatusBarContrastEnforced
            window.isNavigationBarContrastEnforced =
                systemBarStyle.isNavigationBarContrastEnforced ?: defaultNavigationBarContrastEnforced
        }

        WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars =
            systemBarStyle.useDarkStatusBarIcons ?: (appliedStatusBarColor.luminance() > 0.5f)
        WindowCompat.getInsetsController(window, view).isAppearanceLightNavigationBars =
            systemBarStyle.useDarkNavigationBarIcons ?: (appliedNavigationBarColor.luminance() > 0.5f)
    }
}
