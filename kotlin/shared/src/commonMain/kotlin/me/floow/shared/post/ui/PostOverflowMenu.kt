package me.floow.shared.post.ui

import androidx.compose.runtime.Composable
import flow.shared.generated.resources.Res
import flow.shared.generated.resources.delete
import flow.shared.generated.resources.edit
import flow.shared.generated.resources.profile_post_menu_title
import flow.shared.generated.resources.share
import flow.shared.generated.resources.share_nodes
import me.floow.uikit.chat.common.chatActionIcon
import me.floow.uikit.chat.model.ChatContextMenuAction
import me.floow.uikit.components.menu.FloatingMenuDivider
import me.floow.uikit.components.menu.FloatingMenuItem
import me.floow.uikit.components.menu.FloatingOverflowMenu
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun PostOverflowMenu(
    expanded: Boolean,
    canManage: Boolean,
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    fun choose(action: () -> Unit) {
        onDismiss()
        action()
    }

    FloatingOverflowMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.profile_post_menu_title),
    ) {
        FloatingMenuItem(stringResource(Res.string.share), painterResource(Res.drawable.share_nodes)) {
            choose(onShare)
        }
        if (canManage) {
            FloatingMenuDivider()
            FloatingMenuItem(stringResource(Res.string.edit), painterResource(chatActionIcon(ChatContextMenuAction.Edit))) {
                choose(onEdit)
            }
            FloatingMenuDivider()
            FloatingMenuItem(
                stringResource(Res.string.delete),
                painterResource(chatActionIcon(ChatContextMenuAction.Delete)),
                destructive = true,
            ) {
                choose(onDelete)
            }
        }
    }
}
