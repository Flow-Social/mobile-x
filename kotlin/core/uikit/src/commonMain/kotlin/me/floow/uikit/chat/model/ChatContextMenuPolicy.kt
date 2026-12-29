package me.floow.uikit.chat.model

fun ChatMessage.resolveDefaultContextMenuActions(
	allowEditAndDelete: Boolean = true
): List<ChatContextMenuAction> {
	val isOwnMessage = this is PrimaryOutMessage ||
		this is ReplyOutMessage ||
		(this is ImageMessage && this.isOutgoing) ||
		(this is VideoCircleOutMessage && this.isOutgoing) ||
		(this is VoiceMessage && this.isOutgoing)
    if (this is PostPreviewMessage) return emptyList()
    return messageActions(id, isOwnMessage, messageText.isNotBlank(), deliveryStatus == ChatMessageDeliveryStatus.FAILED,
        canEdit = allowEditAndDelete, canDelete = allowEditAndDelete)
}

fun messageActions(
    id: Long, outgoing: Boolean, hasText: Boolean, failed: Boolean,
    canEdit: Boolean, canDelete: Boolean = true, pinned: Boolean? = null,
): List<ChatContextMenuAction> = buildList {
    if (id > 0) {
        add(ChatContextMenuAction.Reply)
        add(ChatContextMenuAction.Forward)
        if (pinned != null) add(if (pinned) ChatContextMenuAction.Unpin else ChatContextMenuAction.Pin)
    }
    if (hasText) add(ChatContextMenuAction.CopyText)
    if (id > 0 && outgoing && canEdit) add(ChatContextMenuAction.Edit)
    if (id > 0) add(ChatContextMenuAction.Select)
    if (id <= 0 && outgoing && failed) add(ChatContextMenuAction.Retry)
    if (outgoing && canDelete) add(ChatContextMenuAction.Delete)
}
