package me.floow.uikit.components.media.viewer2

import android.app.Activity
import android.content.ContextWrapper
import android.os.Build
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

@Composable
private fun rememberViewerDialogWindow(): Window? {
    val view = LocalView.current
    return remember(view) {
        generateSequence(view.parent) { it.parent }
            .filterIsInstance<DialogWindowProvider>().firstOrNull()?.window
    }
}

@Composable
internal actual fun platformViewerIncomingDarkStatusIcons(): Boolean? {
    val view = LocalView.current
    val dialogWindow = rememberViewerDialogWindow()
    val window = remember(view, dialogWindow) {
        dialogWindow ?: generateSequence(view.context) { context ->
            (context as? ContextWrapper)?.baseContext?.takeUnless { it === context }
        }.filterIsInstance<Activity>().firstOrNull()?.window
    } ?: return null
    return remember(window) { WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars }
}

@Suppress("DEPRECATION")
@Composable
internal actual fun PlatformViewerDialogBars(darkStatusIcons: Boolean, darkNavigationIcons: Boolean) {
    val window = rememberViewerDialogWindow() ?: return
    val controller = remember(window) { WindowCompat.getInsetsController(window, window.decorView) }
    DisposableEffect(controller) {
        val previousStatusIcons = controller.isAppearanceLightStatusBars
        val previousNavigationIcons = controller.isAppearanceLightNavigationBars
        val previousStatusColor = window.statusBarColor
        val previousStatusContrast = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            window.isStatusBarContrastEnforced
        onDispose {
            window.statusBarColor = previousStatusColor
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isStatusBarContrastEnforced = previousStatusContrast
            }
            controller.isAppearanceLightStatusBars = previousStatusIcons
            controller.isAppearanceLightNavigationBars = previousNavigationIcons
        }
    }
    SideEffect {
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isStatusBarContrastEnforced = false
        controller.isAppearanceLightStatusBars = darkStatusIcons
        controller.isAppearanceLightNavigationBars = darkNavigationIcons
    }
}
