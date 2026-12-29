package me.floow.uikit.components.misc

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.floow.uikit.R
import me.floow.uikit.theme.LocalTypography
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

@Composable
fun BlankContentBox(
	modifier: Modifier = Modifier,
	titleRes: Int = R.string.there_is_nothing,
	subtitleRes: Int = R.string.but_it_will_be_soon_we_promise,
	imageRes: Int = R.drawable.blank_girl
) {
	Box(
		contentAlignment = Alignment.Center,
		modifier = modifier
	) {
		Column(
			horizontalAlignment = Alignment.CenterHorizontally,
			modifier = Modifier
		) {
			Image(
				painter = painterResource(imageRes),
				contentDescription = null,
			)

			Spacer(Modifier.height(24.dp))

			Text(
				text = stringResource(titleRes),
				style = LocalTypography.current.titleLarge.copy(
					fontSize = 24.sp,
				),
			)

			Spacer(Modifier.height(10.dp))

			Text(
				text = stringResource(subtitleRes),
				style = LocalTypography.current.bodyMedium,
			)
		}
	}
}

@Preview
@Composable
private fun BlankContentBoxPreview() {
	FlowPreview(darkTheme = false) {
		BlankContentBox(
			modifier = Modifier.fillMaxSize()
		)
	}
}

@Preview
@Composable
private fun BlankContentBoxDarkPreview() {
	FlowPreview(darkTheme = true) {
		BlankContentBox(
			modifier = Modifier.fillMaxSize()
		)
	}
}
