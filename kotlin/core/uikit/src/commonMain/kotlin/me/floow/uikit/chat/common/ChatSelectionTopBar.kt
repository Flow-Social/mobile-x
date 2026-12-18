package me.floow.uikit.chat.common

import me.floow.uikit.theme.FlowIconSize

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import flow.core.uikit.generated.resources.Res
import flow.core.uikit.generated.resources.chat_selection_copy_icon
import flow.core.uikit.generated.resources.chat_menu_reply_outline
import flow.core.uikit.generated.resources.chat_selection_delete_icon
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview
import org.jetbrains.compose.resources.painterResource

@Composable
fun ChatSelectionTopBar(
	selectedCount: Int,
	canCopy: Boolean,
	canDelete: Boolean,
	onCloseClick: () -> Unit,
	onCopyClick: () -> Unit,
	onDeleteClick: () -> Unit,
	onForwardClick: (() -> Unit)? = null,
	selectedCountLabel: String = "Выбрано: $selectedCount",
	closeContentDescription: String = "Закрыть выбор",
	copyContentDescription: String = "Скопировать",
	deleteContentDescription: String = "Удалить",
	dividerColor: androidx.compose.ui.graphics.Color? = null,
	modifier: Modifier = Modifier,
) {
	Column(
		modifier = modifier
			.fillMaxWidth()
			.background(MaterialTheme.colorScheme.surface)
	) {
		Row(
			modifier = Modifier
				.fillMaxWidth()
				.height(TopAppBarDefaults.TopAppBarExpandedHeight)
				.padding(horizontal = 12.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			IconButton(onClick = onCloseClick) {
				Icon(
					imageVector = me.floow.assetboard.coreuikit.AssetIconsFilledClose,
					contentDescription = closeContentDescription,
                        modifier = Modifier.size(FlowIconSize.Default),
				)
			}

			Text(
				text = selectedCountLabel,
				style = MaterialTheme.typography.titleMedium.copy(
					fontSize = 18.sp,
					fontWeight = FontWeight.Medium,
				),
				modifier = Modifier.weight(1f),
			)

            if (onForwardClick != null) {
                IconButton(onClick = onForwardClick) {
                    Icon(painterResource(flow.core.uikit.generated.resources.Res.drawable.chat_menu_reply_outline),
                        contentDescription = "Переслать", modifier = Modifier.size(FlowIconSize.Default))
                }
            }
			IconButton(
				onClick = onCopyClick,
				enabled = canCopy,
			) {
				Icon(
					painter = painterResource(Res.drawable.chat_selection_copy_icon),
					contentDescription = copyContentDescription,
					modifier = Modifier.size(FlowIconSize.Default),
				)
			}

			IconButton(
				onClick = onDeleteClick,
				enabled = canDelete,
			) {
				Icon(
					painter = painterResource(Res.drawable.chat_selection_delete_icon),
					contentDescription = deleteContentDescription,
					modifier = Modifier.size(FlowIconSize.Default),
				)
			}
		}

		HorizontalDivider(color = dividerColor ?: MaterialTheme.colorScheme.outlineVariant)
	}
}

@Preview
@Composable
private fun ChatSelectionTopBarPreview() {
	FlowPreview(darkTheme = false) {
		ChatSelectionTopBar(
			selectedCount = 3,
			canCopy = true,
			canDelete = true,
			onCloseClick = {},
			onCopyClick = {},
			onDeleteClick = {},
			modifier = Modifier.fillMaxWidth()
		)
	}
}

@Preview
@Composable
private fun ChatSelectionTopBarDarkPreview() {
	FlowPreview(darkTheme = true) {
		ChatSelectionTopBar(
			selectedCount = 1,
			canCopy = true,
			canDelete = false,
			onCloseClick = {},
			onCopyClick = {},
			onDeleteClick = {},
			modifier = Modifier.fillMaxWidth()
		)
	}
}
