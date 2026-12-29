package me.floow.shared.profile.ui.segments.content

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import flow.shared.generated.resources.Res
import flow.shared.generated.resources.delete
import flow.shared.generated.resources.edit
import flow.shared.generated.resources.profile_post_menu_title
import flow.shared.generated.resources.profile_post_retry
import flow.shared.generated.resources.share
import flow.shared.generated.resources.share_nodes
import me.floow.shared.profile.ui.model.ProfilePostItem
import me.floow.shared.profile.uilogic.ProfilePostSyncState
import me.floow.uikit.chat.common.chatActionIcon
import me.floow.uikit.chat.model.ChatContextMenuAction
import me.floow.uikit.components.menu.FloatingContextMenu
import me.floow.uikit.components.menu.FloatingContextMenuAction
import me.floow.uikit.components.menu.FloatingContextMenuForeground
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

internal data class ProfilePostMenuAnchor(
    val boundsInWindow: Rect,
    val sourceBoundsInWindow: Rect,
    val foreground: FloatingContextMenuForeground,
    val restoreFocus: (() -> Unit)?,
)

internal enum class ProfilePostMenuAction(val sectionBreakBefore: Boolean = false) {
    Share,
    Edit(sectionBreakBefore = true),
    Retry,
    Delete(sectionBreakBefore = true),
}

internal fun ProfilePostItem.hasFailedUpload(): Boolean =
    syncState == ProfilePostSyncState.FAILED || optimisticState == "FAILED"

internal fun profilePostMenuActions(post: ProfilePostItem, isSelf: Boolean): List<ProfilePostMenuAction> =
    when {
        post.hasFailedUpload() -> if (isSelf) listOf(ProfilePostMenuAction.Retry, ProfilePostMenuAction.Delete) else emptyList()
        post.isOptimistic || post.optimisticState != null -> emptyList()
        isSelf -> listOf(ProfilePostMenuAction.Share, ProfilePostMenuAction.Edit, ProfilePostMenuAction.Delete)
        else -> listOf(ProfilePostMenuAction.Share)
    }

@Composable
internal fun ProfilePostMenu(
    actions: List<ProfilePostMenuAction>,
    anchorRect: Rect,
    sourceBounds: Rect,
    hostBounds: Rect,
    contentBounds: Rect,
    foreground: FloatingContextMenuForeground,
    onDismissRequest: () -> Unit,
    onAction: (ProfilePostMenuAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    FloatingContextMenu(
        actions = actions.map { action ->
            val (label, icon) = when (action) {
                ProfilePostMenuAction.Share -> Res.string.share to Res.drawable.share_nodes
                ProfilePostMenuAction.Edit -> Res.string.edit to chatActionIcon(ChatContextMenuAction.Edit)
                ProfilePostMenuAction.Retry -> Res.string.profile_post_retry to chatActionIcon(ChatContextMenuAction.Retry)
                ProfilePostMenuAction.Delete -> Res.string.delete to chatActionIcon(ChatContextMenuAction.Delete)
            }
            FloatingContextMenuAction(
                label = stringResource(label),
                icon = painterResource(icon),
                sectionBreakBefore = action.sectionBreakBefore,
                destructive = action == ProfilePostMenuAction.Delete,
                onClick = { onAction(action) },
            )
        },
        anchorRect = anchorRect,
        sourceBounds = sourceBounds,
        hostBounds = hostBounds,
        contentBounds = contentBounds,
        foreground = foreground,
        title = stringResource(Res.string.profile_post_menu_title),
        onDismissRequest = onDismissRequest,
        modifier = modifier,
    )
}
