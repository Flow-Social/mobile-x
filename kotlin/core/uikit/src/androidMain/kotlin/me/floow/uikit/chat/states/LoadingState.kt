package me.floow.uikit.chat.states

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import me.floow.uikit.components.loading.FlowLoadingIndicator
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

@Composable
fun LoadingState(modifier: Modifier = Modifier) {
	Box(
		modifier = modifier,
		contentAlignment = Alignment.Center
	) {
		FlowLoadingIndicator()
	}
}

@Preview
@Composable
private fun LoadingStatePreview() {
	FlowPreview(darkTheme = false) {
		LoadingState(modifier = Modifier.fillMaxSize())
	}
}

@Preview
@Composable
private fun LoadingStateDarkPreview() {
	FlowPreview(darkTheme = true) {
		LoadingState(modifier = Modifier.fillMaxSize())
	}
}
