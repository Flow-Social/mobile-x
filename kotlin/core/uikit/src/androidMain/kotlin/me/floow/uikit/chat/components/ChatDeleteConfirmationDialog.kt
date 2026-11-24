package me.floow.uikit.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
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
	if (LocalInspectionMode.current) {
		Box(
			modifier = Modifier
				.width(360.dp)
				.background(Color.Black.copy(alpha = 0.4f))
				.padding(24.dp),
			contentAlignment = Alignment.Center
		) {
			Surface(
				shape = AlertDialogDefaults.shape,
				color = AlertDialogDefaults.containerColor,
				tonalElevation = AlertDialogDefaults.TonalElevation,
				modifier = Modifier.widthIn(min = 280.dp, max = 560.dp)
			) {
				Column(modifier = Modifier.padding(24.dp)) {
					Text(
						text = title,
						style = MaterialTheme.typography.headlineSmall,
						color = AlertDialogDefaults.titleContentColor
					)
					Spacer(modifier = Modifier.height(16.dp))
					Text(
						text = text,
						style = MaterialTheme.typography.bodyMedium,
						color = AlertDialogDefaults.textContentColor
					)
					Spacer(modifier = Modifier.height(24.dp))
					Row(
						modifier = Modifier.fillMaxWidth(),
						horizontalArrangement = Arrangement.End
					) {
						TextButton(onClick = onDismiss) {
							Text(cancelText)
						}
						Spacer(modifier = Modifier.width(8.dp))
						Button(onClick = onConfirm) {
							Text(confirmText)
						}
					}
				}
			}
		}
		return
	}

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
