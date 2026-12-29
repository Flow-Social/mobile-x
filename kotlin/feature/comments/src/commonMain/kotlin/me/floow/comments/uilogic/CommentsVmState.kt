package me.floow.comments.uilogic

import me.floow.domain.models.Comment
import me.floow.domain.models.PostImageVariant
import me.floow.uikit.chat.model.ChatHighlightRequest
import me.floow.uikit.chat.model.ChatAnchorRequest
import me.floow.uikit.chat.model.ChatScreenUiState
import me.floow.uikit.chat.model.ChatScrollRequest
import me.floow.uikit.chat.model.DatedChatMessages
import me.floow.uikit.chat.model.MessageFieldReply

internal data class CommentsVmState(
	val postId: String = "",
	val postAuthorId: String = "",
	val postAuthorName: String = "",
	val defaultTitle: String = "",
	val postAuthorAvatarUrl: String? = null,
	val postAuthorAvatarThumb: String? = null,
	val postAuthorUsername: String? = null,
	val postImageUrls: List<String> = emptyList(),
	val postImageVariants: List<PostImageVariant> = emptyList(),
	val postDescription: String? = null,
	val postCreatedAt: Long = 0L,
	val postLikesCount: Int = 0,
	val isLoading: Boolean = false,
	val isError: Boolean = false,
	val unreadCount: Int = 0,
	val comments: List<Comment> = emptyList(),
	val pendingSends: Map<String, PendingComment> = emptyMap(),
	val activeSends: Set<String> = emptySet(),
	val commentOrderById: Map<String, Long> = emptyMap(),
	val nextCommentOrder: Long = 0L,
	val commentIdByMessageId: Map<Long, Long> = emptyMap(),
	val messageIdByCommentId: Map<Long, Long> = emptyMap(),
	val nextCursor: String? = null,
	val previousCursor: String? = null,
	val failedPageIsOlder: Boolean? = null,
	val loadingPageIsOlder: Boolean? = null,
	val isLoadingMore: Boolean = false,
	val messageFieldValue: String = "",
	val messageFieldReply: MessageFieldReply? = null,
	val highlightedMessageId: Long? = null,
	val anchorRequest: ChatAnchorRequest? = null,
	val messageToEditId: Long? = null,
	val mutationError: String? = null,
	val scrollToBottomRequestToken: Long = 0L,
	val lastSuccessfulLoadAt: Long = 0L,
	val timelineSessionToken: Long = 0L
) {
	fun toUiState(groupedMessages: List<DatedChatMessages>): ChatScreenUiState {
		val title = postAuthorName.ifBlank { defaultTitle.ifBlank { "Comments" } }
		val hasRenderableMessages = groupedMessages.isNotEmpty()
		return when {
			isLoading && comments.isEmpty() && !hasRenderableMessages -> {
				ChatScreenUiState.Loading(
					chatInterlocutorId = postAuthorId,
					chatInterlocutorAvatarUrl = postAuthorAvatarUrl,
					messageFieldValue = messageFieldValue,
					chatInterlocutorName = title,
					messageFieldReply = messageFieldReply,
					peerIsOnline = false,
					peerLastSeenAtMillis = null
				)
			}

			isError && comments.isEmpty() && !hasRenderableMessages -> {
				ChatScreenUiState.Error(
					chatInterlocutorId = postAuthorId,
					chatInterlocutorAvatarUrl = postAuthorAvatarUrl,
					messageFieldValue = messageFieldValue,
					chatInterlocutorName = title,
					messageFieldReply = messageFieldReply,
					peerIsOnline = false,
					peerLastSeenAtMillis = null
				)
			}

			else -> {
				if (groupedMessages.isEmpty()) {
					return ChatScreenUiState.NoMessages(
						chatInterlocutorId = postAuthorId,
						chatInterlocutorAvatarUrl = postAuthorAvatarUrl,
						messageFieldValue = messageFieldValue,
						chatInterlocutorName = title,
						messageFieldReply = messageFieldReply,
						peerIsOnline = false,
						peerLastSeenAtMillis = null
					)
				}

				ChatScreenUiState.HasData(
					timelineSessionToken = timelineSessionToken,
					chatInterlocutorId = postAuthorId,
					chatInterlocutorName = title,
					chatInterlocutorAvatarUrl = postAuthorAvatarUrl,
					messageFieldValue = messageFieldValue,
					messages = groupedMessages,
					messageFieldReply = messageFieldReply,
					anchorRequest = anchorRequest,
					highlightRequest = highlightedMessageId?.let { messageId ->
						ChatHighlightRequest(messageId = messageId, requestToken = messageId)
					},
					typingUserNames = emptyList(),
					pinnedMessages = emptyList(),
					messageToEditId = messageToEditId,
					mutationError = mutationError,
					scrollRequest = scrollToBottomRequestToken
						.takeIf { token -> token > 0L }
						?.let(::ChatScrollRequest),
					scrollToBottomRequestToken = scrollToBottomRequestToken,
					scrollToBottomBadgeCount = unreadCount.coerceAtLeast(0),
					canLoadMore = previousCursor != null && failedPageIsOlder == null,
					canLoadNewer = nextCursor != null && failedPageIsOlder == null,
					pageLoadFailedAtOlderEdge = failedPageIsOlder,
					pageLoadingAtOlderEdge = loadingPageIsOlder,
					isLoadingInitialContent = isLoading,
					initialContentLoadFailed = isError,
					hasNewerHistory = nextCursor != null,
					isLoadingMore = isLoadingMore
				)
			}
		}
	}
}
