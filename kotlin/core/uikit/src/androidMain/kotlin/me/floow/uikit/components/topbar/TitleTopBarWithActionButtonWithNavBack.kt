package me.floow.uikit.components.topbar

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.clickable
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.floow.uikit.R
import me.floow.uikit.components.buttons.WideOutlinedIconButton
import me.floow.uikit.theme.LocalTypography
import me.floow.uikit.util.FlowPreview
import androidx.compose.ui.tooling.preview.Preview

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TitleTopBarWithActionButtonWithNavBack(
	titleText: String,
	onBackClick: () -> Unit,
	onActionButtonClick: () -> Unit,
	icon: @Composable () -> Unit,
    showActionButton: Boolean = true,
    useOutlinedActionButton: Boolean = true,
    wrapActionInIconButton: Boolean = true,
    showDivider: Boolean = true,
	modifier: Modifier = Modifier
) {
	Column(modifier) {
		Row(
			modifier = Modifier
				.fillMaxWidth()
				.height(TopAppBarDefaults.TopAppBarExpandedHeight)
				.padding(horizontal = 16.dp),
			verticalAlignment = Alignment.CenterVertically
		) {
			Box(
				modifier = Modifier
					.size(24.dp)
					.clickable { onBackClick() }
			) {
				Icon(
					painter = painterResource(R.drawable.nav_back_icon),
					contentDescription = null,
					modifier = Modifier
						.align(Alignment.Center)
						.size(16.dp)
				)
			}

			Spacer(Modifier.width(10.dp))

			Text(
				text = titleText,
				style = LocalTypography.current.titleLarge,
				maxLines = 1,
				overflow = TextOverflow.Ellipsis,
				modifier = Modifier.weight(1f)
			)

			TopBarAction(
				showActionButton = showActionButton,
				useOutlinedActionButton = useOutlinedActionButton,
				wrapActionInIconButton = wrapActionInIconButton,
				onActionButtonClick = onActionButtonClick,
				icon = icon
			)
		}

		if (showDivider) {
			HorizontalDivider()
		}
	}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TopBarAction(
	showActionButton: Boolean,
	useOutlinedActionButton: Boolean,
	wrapActionInIconButton: Boolean,
	onActionButtonClick: () -> Unit,
	icon: @Composable () -> Unit,
) {
	if (!showActionButton) return

	if (useOutlinedActionButton) {
		WideOutlinedIconButton(
			onClick = onActionButtonClick,
			buttonWidth = 60.dp
		) {
			icon()
		}
	} else if (wrapActionInIconButton) {
		IconButton(onClick = onActionButtonClick) {
			icon()
		}
	} else {
		Box(
			modifier = Modifier
				.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
				.clickable(onClick = onActionButtonClick),
			contentAlignment = Alignment.Center
		) {
			icon()
		}
	}
}

@Preview
@Composable
private fun TitleTopBarWithActionButtonWithNavBackPreview() {
	FlowPreview(darkTheme = false) {
		TitleTopBarWithActionButtonWithNavBack(
			titleText = "Чаты",
			onBackClick = {},
			icon = {
				Icon(
					painterResource(R.drawable.chats_icon),
					null
				)
			},
			onActionButtonClick = {},
			modifier = Modifier.fillMaxWidth()
		)
	}
}

@Preview
@Composable
private fun TitleTopBarWithActionButtonWithNavBackDarkPreview() {
	FlowPreview(darkTheme = true) {
		TitleTopBarWithActionButtonWithNavBack(
			titleText = "Чаты",
			onBackClick = {},
			icon = {
				Icon(
					painterResource(R.drawable.chats_icon),
					null
				)
			},
			onActionButtonClick = {},
			modifier = Modifier.fillMaxWidth()
		)
	}
}
