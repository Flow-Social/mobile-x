package me.floow.comments.uilogic

import kotlinx.coroutines.flow.StateFlow
import me.floow.domain.models.CommentId
import me.floow.domain.models.PostImageVariant
import me.floow.uikit.chat.model.ChatMessage
import me.floow.uikit.chat.model.ChatContextMenuAction
import me.floow.uikit.chat.model.ChatScreenUiState
import me.floow.uikit.chat.model.ChatViewportSnapshot

interface CommentsRouteComponent {
	val state: StateFlow<ChatScreenUiState>
	val isInitialTargetResolved: StateFlow<Boolean>

	fun setInitialData(
		postId: String,
		postAuthorId: String,
		postAuthorName: String,
		postAuthorAvatarUrl: String?,
		postAuthorAvatarThumb: String? = null,
		postAuthorUsername: String?,
		postImageUrls: List<String>,
		postImageVariants: List<PostImageVariant>,
		postDescription: String?,
		postCreatedAt: Long,
		postLikesCount: Int,
		defaultTitle: String
	)

	fun startInitialLoad(
		primaryTargetCommentId: CommentId?,
		fallbackTargetCommentId: CommentId?
	)

	fun setScreenVisible(visible: Boolean) {}
	fun onInitialTargetSearchStateChanged()
	fun loadInitial(anchorCommentId: CommentId? = null)
	fun loadMore()
	fun loadPrevious()
	fun updateMessageInputField(newValue: String)
	fun setOnCommentCountDelta(listener: ((postId: String, delta: Int) -> Unit)?)
	fun closeCurrentReply()
	fun addCurrentReply(chatMessage: ChatMessage)
	fun sendComment()
	fun retrySend(message: ChatMessage)
	fun startEditingComment(messageId: Long, currentText: String)
	fun cancelEditing()
	fun editComment(messageId: Long, newText: String)
	fun deleteComment(messageId: Long)
	fun jumpToComment(messageId: Long)
	fun requestScrollToBottom()
	fun onVisibleMessageIdsChanged(visibleMessageIds: Set<Long>)
	fun onViewportSnapshotChanged(snapshot: ChatViewportSnapshot)
	fun getForeignAuthorIdByMessageId(messageId: Long): String?
	fun resolveContextMenuActions(message: ChatMessage): List<ChatContextMenuAction>
	fun dispose()
}
