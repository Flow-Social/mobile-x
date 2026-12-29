package me.floow.uikit.chat.common

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import flow.core.uikit.generated.resources.Res
import flow.core.uikit.generated.resources.chat_menu_copy_outline
import flow.core.uikit.generated.resources.chat_menu_delete_outline
import flow.core.uikit.generated.resources.chat_menu_edit_outline
import flow.core.uikit.generated.resources.chat_menu_pin_outline
import flow.core.uikit.generated.resources.chat_menu_reply_outline
import flow.core.uikit.generated.resources.chat_menu_retry_outline
import flow.core.uikit.generated.resources.chat_menu_select_outline
import flow.core.uikit.generated.resources.chat_menu_unpin_outline
import me.floow.uikit.chat.model.ChatContextMenuAction
import me.floow.uikit.components.menu.FloatingContextMenuAction
import me.floow.uikit.components.menu.FloatingContextMenuOverlay
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview
import org.jetbrains.compose.resources.painterResource

@Composable
fun MessageContextMenuOverlay(
	actions: List<ChatContextMenuAction>,
	anchorRect: Rect? = null,
	highlightRect: Rect? = null,
	elevatedData: ElevatedMessageData? = null,
	isOutgoing: Boolean? = null,
	onActionClick: (ChatContextMenuAction) -> Unit,
	onDismissRequest: () -> Unit,
	modifier: Modifier = Modifier,
	aboveKeyboard: Boolean = false,
	messageViewport: Rect? = null,
) {
	if (actions.isEmpty()) return
	val uniqueActions = actions.distinct()
	val entries = uniqueActions.mapIndexed { index, action ->
		FloatingContextMenuAction(
			label = chatMenuLabel(action),
			icon = painterResource(chatActionIcon(action)),
			sectionBreakBefore = index > 0 &&
				(uniqueActions[index - 1] == ChatContextMenuAction.Reply || action == ChatContextMenuAction.Delete),
			destructive = action == ChatContextMenuAction.Delete,
			mirrorIcon = action == ChatContextMenuAction.Reply,
			onClick = { onActionClick(action) },
		)
	}

	val sourceBounds = elevatedData?.sourceBounds ?: highlightRect ?: anchorRect
	FloatingContextMenuOverlay(
		actions = entries,
		anchorRect = highlightRect ?: sourceBounds,
		onDismissRequest = onDismissRequest,
		modifier = modifier,
		viewportRect = messageViewport,
		alignToRight = isOutgoing,
		tapOffset = elevatedData?.tapOffset,
		topClearance = 72.dp,
		foreground = elevatedData?.foreground,
		sourceBounds = sourceBounds,
		foregroundViewport = messageViewport ?: highlightRect,
		sessionKey = elevatedData?.messageId,
		windowHost = if (aboveKeyboard) ({ dismiss, content -> ChatModalWindow(dismiss, content) }) else null,
	)
}

fun chatActionIcon(action: ChatContextMenuAction) = when (action) {
	ChatContextMenuAction.Forward -> Res.drawable.chat_menu_reply_outline
	ChatContextMenuAction.Reply -> Res.drawable.chat_menu_reply_outline
	ChatContextMenuAction.Pin -> Res.drawable.chat_menu_pin_outline
	ChatContextMenuAction.Unpin -> Res.drawable.chat_menu_unpin_outline
	ChatContextMenuAction.CopyText -> Res.drawable.chat_menu_copy_outline
	ChatContextMenuAction.Edit -> Res.drawable.chat_menu_edit_outline
	ChatContextMenuAction.Delete -> Res.drawable.chat_menu_delete_outline
	ChatContextMenuAction.Retry -> Res.drawable.chat_menu_retry_outline
	ChatContextMenuAction.Select -> Res.drawable.chat_menu_select_outline
}

@Composable
internal expect fun chatMenuLabel(action: ChatContextMenuAction): String

@Preview
@Composable
private fun MessageContextMenuOverlayPreview() {
	FlowPreview(darkTheme = false) {
		Box(Modifier.size(width = 360.dp, height = 520.dp)) {
			MessageContextMenuOverlay(
				actions = listOf(
					ChatContextMenuAction.Reply,
					ChatContextMenuAction.Pin,
					ChatContextMenuAction.CopyText,
					ChatContextMenuAction.Edit,
					ChatContextMenuAction.Select,
					ChatContextMenuAction.Delete,
				),
				isOutgoing = true,
				onActionClick = {},
				onDismissRequest = {},
				modifier = Modifier.fillMaxSize(),
			)
		}
	}
}

@Preview
@Composable
private fun MessageContextMenuOverlayDarkPreview() {
	FlowPreview(darkTheme = true) {
		Box(Modifier.size(width = 360.dp, height = 520.dp)) {
			MessageContextMenuOverlay(
				actions = listOf(
					ChatContextMenuAction.Reply,
					ChatContextMenuAction.Pin,
					ChatContextMenuAction.CopyText,
					ChatContextMenuAction.Edit,
					ChatContextMenuAction.Select,
					ChatContextMenuAction.Delete,
				),
				isOutgoing = false,
				onActionClick = {},
				onDismissRequest = {},
				modifier = Modifier.fillMaxSize(),
			)
		}
	}
}
