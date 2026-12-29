package me.floow.uikit.chat.states

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import me.floow.uikit.components.misc.BlankContentBox
import me.floow.uikit.R
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

@Composable
fun NoMessagesState(modifier: Modifier = Modifier) {
	BlankContentBox(
		modifier = modifier,
		titleRes = R.string.no_messages_title,
		subtitleRes = R.string.no_messages_subtitle
	)
}

@Preview
@Composable
private fun NoMessagesStatePreview() {
	FlowPreview(darkTheme = false) {
		NoMessagesState(modifier = Modifier.fillMaxSize())
	}
}

@Preview
@Composable
private fun NoMessagesStateDarkPreview() {
	FlowPreview(darkTheme = true) {
		NoMessagesState(modifier = Modifier.fillMaxSize())
	}
}
