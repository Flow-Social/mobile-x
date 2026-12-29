package me.floow.uikit.chat.input
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalDensity

@Composable
fun rememberChatInputLayoutState(
	controller: ChatInputController,
): Int {
	val density = LocalDensity.current
	val navigationBarBottomPx = WindowInsets.navigationBars.getBottom(density)
	val imeBottomPx = WindowInsets.ime.getBottom(density)
	val actualImeHeightPx = (imeBottomPx - navigationBarBottomPx).coerceAtLeast(0)

	SideEffect { controller.onImeHeightChanged(actualImeHeightPx) }
    val switching = controller.isSwitchingEmojiToKeyboard
    LaunchedEffect(controller, switching, actualImeHeightPx) {
        if (actualImeHeightPx > 0) {
            // A height change restarts this effect. Finish after stable frames at the device refresh rate.
            repeat(3) { androidx.compose.runtime.withFrameNanos { } }
            if (switching) controller.finishEmojiKeyboardHandoff()
            else controller.rememberSettledKeyboardHeight()
        }
    }
    LaunchedEffect(controller, switching, controller.keyboardRequestToken) {
        if (switching) {
            delay(750)
            controller.finishEmojiKeyboardHandoff()
        }
    }

	return actualImeHeightPx
}
