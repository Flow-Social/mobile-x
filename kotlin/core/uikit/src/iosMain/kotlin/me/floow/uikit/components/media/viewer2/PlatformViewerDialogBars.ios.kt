package me.floow.uikit.components.media.viewer2

import androidx.compose.runtime.Composable

// UIKit uses the app-level status bar owner; a Compose dialog doesn't have Android's separate WindowInsetsController.
@Composable
internal actual fun platformViewerIncomingDarkStatusIcons(): Boolean? = null

@Composable
internal actual fun PlatformViewerDialogBars(darkStatusIcons: Boolean, darkNavigationIcons: Boolean) = Unit
