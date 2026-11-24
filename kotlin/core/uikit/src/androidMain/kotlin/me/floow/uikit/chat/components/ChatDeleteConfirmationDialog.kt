package me.floow.uikit.chat.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

@Composable
internal fun ChatDeleteConfirmationDialog(
	title: String,
	text: String,
	confirmText: String,
	cancelText: String,
	onConfirm: () -> Unit,
	onDismiss: () -> Unit
) {
	AlertDialog(
		onDismissRequest = onDismiss,
		title = { Text(title) },
		text = { Text(text) },
		confirmButton = {
			Button(onClick = onConfirm) {
				Text(confirmText)
			}
		},
		dismissButton = {
			TextButton(onClick = onDismiss) {
				Text(cancelText)
			}
		}
	)
}

@Preview
@Composable
private fun ChatDeleteConfirmationDialogPreview() {
	FlowPreview(darkTheme = false) {
		ChatDeleteConfirmationDialog(
			title = "Удалить сообщение?",
			text = "Это действие нельзя будет отменить.",
			confirmText = "Удалить",
			cancelText = "Отмена",
			onConfirm = {},
			onDismiss = {}
		)
	}
}

@Preview
@Composable
private fun ChatDeleteConfirmationDialogDarkPreview() {
	FlowPreview(darkTheme = true) {
		ChatDeleteConfirmationDialog(
			title = "Удалить чат?",
			text = "Чат будет удален для всех участников.",
			confirmText = "Удалить",
			cancelText = "Отмена",
			onConfirm = {},
			onDismiss = {}
		)
	}
}
