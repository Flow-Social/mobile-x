package me.floow.uikit.chat.states

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import me.floow.uikit.R
import me.floow.uikit.components.misc.ErrorWithButtonContentBox
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

@Composable
fun ErrorState(
	onRetryClick: () -> Unit,
	modifier: Modifier = Modifier
) {
	ErrorWithButtonContentBox(
		title = stringResource(R.string.chat_error_generic),
		description = stringResource(R.string.chat_error_description),
		onButtonClick = onRetryClick,
		buttonContent = {
			Text(text = stringResource(R.string.chat_retry_action))
		},
		modifier = modifier
	)
}

@Preview
@Composable
private fun ErrorStatePreview() {
	FlowPreview(darkTheme = false) {
		ErrorState(
			onRetryClick = {},
			modifier = Modifier.fillMaxSize()
		)
	}
}

@Preview
@Composable
private fun ErrorStateDarkPreview() {
	FlowPreview(darkTheme = true) {
		ErrorState(
			onRetryClick = {},
			modifier = Modifier.fillMaxSize()
		)
	}
}
