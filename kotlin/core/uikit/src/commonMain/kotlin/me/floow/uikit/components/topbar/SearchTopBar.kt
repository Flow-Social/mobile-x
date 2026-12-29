package me.floow.uikit.components.topbar

import me.floow.uikit.theme.FlowIconSize

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import flow.core.uikit.generated.resources.Res
import flow.core.uikit.generated.resources.nav_back_icon
import me.floow.uikit.theme.LocalTypography
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview
import org.jetbrains.compose.resources.painterResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchTopBar(
	onBackClick: () -> Unit,
	placeholder: String,
	searchFieldValue: String,
	onSearchFieldUpdate: (String) -> Unit,
	autoFocusOnStart: Boolean = false,
	modifier: Modifier = Modifier
) {
	val focusRequester = remember { FocusRequester() }
	val keyboardController = LocalSoftwareKeyboardController.current

	LaunchedEffect(autoFocusOnStart) {
		if (!autoFocusOnStart) return@LaunchedEffect
		focusRequester.requestFocus()
		keyboardController?.show()
	}

	Column(
		modifier = modifier
	) {
		Row(
			verticalAlignment = Alignment.CenterVertically,
			modifier = Modifier
				.height(TopAppBarDefaults.TopAppBarExpandedHeight)
				.padding(horizontal = 24.dp),
		) {
			IconButton(
				onClick = onBackClick,
				modifier = Modifier.size(FlowIconSize.TopBar)
			) {
				Icon(
					painter = painterResource(Res.drawable.nav_back_icon),
					contentDescription = null,
					modifier = Modifier.size(FlowIconSize.TopBar)
				)
			}

			Spacer(Modifier.width(10.dp))

			BasicTextField(
				value = searchFieldValue,
				onValueChange = onSearchFieldUpdate,
				singleLine = true,
				cursorBrush = SolidColor(MaterialTheme.colorScheme.onBackground),
				textStyle = LocalTypography.current.bodyMedium.copy(
					color = MaterialTheme.colorScheme.onBackground
				),
				decorationBox = { innerTextField ->
					Row(
						modifier = Modifier
							.padding(
								horizontal = 14.dp,
								vertical = 20.dp
							)
							.fillMaxWidth()
					) {
						Box(Modifier.fillMaxWidth()) {
							innerTextField()

							if (searchFieldValue.isEmpty()) {
								Text(
									text = placeholder,
									style = LocalTypography.current.bodyMedium,
									color = MaterialTheme.colorScheme.secondary,
									modifier = Modifier
								)
							}
						}
					}
				},
				modifier = Modifier
					.weight(1f)
					.focusRequester(focusRequester)
					.height(58.dp)
			)
		}

		HorizontalDivider()
	}
}

@Preview
@Composable
private fun SearchTopBarPreview() {
	FlowPreview(darkTheme = false) {
		SearchTopBar(
			onBackClick = {},
			placeholder = "Поиск по сообщениям",
			searchFieldValue = "",
			onSearchFieldUpdate = {},
			autoFocusOnStart = false,
			modifier = Modifier.fillMaxWidth()
		)
	}
}

@Preview
@Composable
private fun SearchTopBarDarkPreview() {
	FlowPreview(darkTheme = true) {
		SearchTopBar(
			onBackClick = {},
			placeholder = "Поиск по сообщениям",
			searchFieldValue = "Котики",
			onSearchFieldUpdate = {},
			autoFocusOnStart = false,
			modifier = Modifier.fillMaxWidth()
		)
	}
}
