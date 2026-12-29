package me.floow.shared.chats.ui

import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import me.floow.uikit.components.avatar.NetworkAvatar
import me.floow.uikit.components.media.FlowImageSource
import me.floow.uikit.components.menu.FloatingMenuDivider
import me.floow.uikit.components.menu.FloatingMenuItem
import me.floow.uikit.components.menu.FloatingOverflowMenu

/** Place inside a Box whose other child is the overflow button. */
@Composable
internal fun ChatActionsPopup(
	expanded: Boolean,
	onDismiss: () -> Unit,
	content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
	FloatingOverflowMenu(expanded, onDismiss, title = "Действия", content = content)
}

@Composable
internal fun ChatActionItem(
	label: String,
	image: Painter,
	trailing: (@Composable () -> Unit)? = null,
	destructive: Boolean = false,
	mirror: Boolean = false,
	enabled: Boolean = true,
	onClick: () -> Unit,
) {
	FloatingMenuItem(label, image, trailing = trailing, destructive = destructive, mirrorIcon = mirror, enabled = enabled, onClick = onClick)
}

@Composable
internal fun DeleteConversationDialog(
	conversationId: Long,
	count: Int = 1,
	title: String,
	avatarSource: FlowImageSource,
	onDismiss: () -> Unit,
	onConfirm: (Boolean) -> Unit,
) {
	var deleteForEveryone by remember(conversationId, count) { mutableStateOf(false) }
	val multiple = count > 1
    val label = if (multiple) "Удалить чаты ($count)" else "Удалить чат"
    AlertDialog(
        shape = RoundedCornerShape(22.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.97f),
        tonalElevation = 0.dp,
		onDismissRequest = onDismiss,
		title = {
			Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
				if (!multiple) NetworkAvatar(name = title, imageSource = avatarSource, size = 36.dp, shape = CircleShape)
				Text(label, style = MaterialTheme.typography.titleLarge)
			}
		},
		text = {
			Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
				Text(if (multiple) "Удалить выбранные чаты и всю переписку? Это действие нельзя отменить." else "Удалить переписку с «$title»? Это действие нельзя отменить.")
				Row(
					modifier = Modifier.fillMaxWidth()
						.toggleable(deleteForEveryone, role = Role.Checkbox, onValueChange = { deleteForEveryone = it })
						.padding(vertical = 8.dp),
					horizontalArrangement = Arrangement.spacedBy(12.dp),
					verticalAlignment = Alignment.CenterVertically,
				) {
					Checkbox(checked = deleteForEveryone, onCheckedChange = null)
					Text(if (multiple) "Также удалить у собеседников" else "Также удалить у собеседника")
				}
			}
		},
		dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
		confirmButton = {
			TextButton(onClick = { onConfirm(deleteForEveryone) }) {
				Text(label, color = MaterialTheme.colorScheme.error)
			}
		},
	)
}

@Composable
internal fun ChatMenuDivider() {
	FloatingMenuDivider()
}
