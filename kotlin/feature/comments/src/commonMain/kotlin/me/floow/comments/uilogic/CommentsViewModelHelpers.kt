package me.floow.comments.uilogic

import me.floow.uikit.chat.model.DatedChatMessages
import me.floow.uikit.chat.model.chatLocalDayStartMillis
import me.floow.domain.models.Comment
import me.floow.domain.models.CommentAuthor
import me.floow.domain.models.CommentId
import me.floow.domain.models.CommentReply
import me.floow.domain.models.PostContent
import me.floow.domain.models.resolvedImageVariants
import me.floow.domain.models.resolveCommentTargetCandidates as resolveTargetCandidates
import me.floow.domain.realtime.shouldHandleRealtimeResync
import me.floow.domain.readmodel.TimelineReadItem
import me.floow.domain.readmodel.TimelineReadOpenMode
import me.floow.domain.readmodel.TimelineReadProjectorInput
import me.floow.domain.readmodel.TimelineReadProjection
import me.floow.domain.readmodel.projectTimelineReadModel
import me.floow.domain.utils.currentTimeMillis
import me.floow.uikit.chat.model.ChatMessage
import me.floow.uikit.chat.model.ChatPostImageVariant
import me.floow.uikit.chat.model.PostPreviewMessage
import me.floow.uikit.chat.model.PrimaryInMessage
import me.floow.uikit.chat.model.PrimaryOutMessage
import me.floow.uikit.chat.model.ChatMessageDeliveryStatus
import me.floow.uikit.chat.model.ReplyInMessage
import me.floow.uikit.chat.model.ReplyOutMessage

private const val COMMENTS_ANCHOR_WINDOW_BEFORE = 20
private const val COMMENTS_ANCHOR_WINDOW_AFTER = 40
private const val INITIAL_TARGET_AUTOLOAD_MAX_PAGES = 200

internal data class AnchorWindowParams(
	val before: Int?,
	val after: Int?
)

internal data class InitialTargetSearchState(
	val candidates: List<Long> = emptyList(),
	val activeIndex: Int = 0,
	val loadAttempts: Int = 0,
	val isResolved: Boolean = true
) {
	val activeTarget: Long?
		get() = candidates.getOrNull(activeIndex)

	val hasFallback: Boolean
		get() = activeIndex < candidates.lastIndex
}

internal data class InitialTargetSearchSnapshot(
	val canLoadMore: Boolean,
	val isLoadingMore: Boolean,
	val isTargetPresent: Boolean
)

internal sealed interface InitialTargetSearchAction {
	data object NoOp : InitialTargetSearchAction
	data object LoadMore : InitialTargetSearchAction
	data class ReloadWithAnchor(val anchorCommentId: Long) : InitialTargetSearchAction
}

internal fun <T> mergeByStableId(
	existing: List<T>,
	incoming: List<T>,
	idSelector: (T) -> String
): List<T> {
	val mergedById = LinkedHashMap<String, T>(existing.size + incoming.size)
	existing.forEach { item ->
		mergedById[idSelector(item)] = item
	}
	incoming.forEach { item ->
		mergedById[idSelector(item)] = item
	}
	return mergedById.values.toList()
}

internal fun mergeCommentsById(existing: List<Comment>, incoming: List<Comment>): List<Comment> {
	return mergeByStableId(existing = existing, incoming = incoming, idSelector = { it.id })
}

internal fun buildInitialTargetCandidates(
	primaryTargetCommentId: CommentId?,
	fallbackTargetCommentId: CommentId?
): List<Long> {
	return resolveTargetCandidates(primaryTargetCommentId, fallbackTargetCommentId)
		.map(CommentId::value)
}

internal fun advanceInitialTargetSearch(
	state: InitialTargetSearchState,
	snapshot: InitialTargetSearchSnapshot
): Pair<InitialTargetSearchState, InitialTargetSearchAction> {
	if (state.isResolved) return state to InitialTargetSearchAction.NoOp
	if (snapshot.isTargetPresent) {
		return state.copy(isResolved = true) to InitialTargetSearchAction.NoOp
	}

	if (state.activeTarget == null) {
		return state.copy(isResolved = true) to InitialTargetSearchAction.NoOp
	}
	val canAutoPage = snapshot.canLoadMore && !snapshot.isLoadingMore
	if (canAutoPage && state.loadAttempts < INITIAL_TARGET_AUTOLOAD_MAX_PAGES) {
		return state.copy(loadAttempts = state.loadAttempts + 1) to InitialTargetSearchAction.LoadMore
	}

	if (!snapshot.canLoadMore && state.hasFallback) {
		val nextIndex = state.activeIndex + 1
		val nextTarget = state.candidates.getOrNull(nextIndex)
		if (nextTarget == null) {
			return state.copy(isResolved = true) to InitialTargetSearchAction.NoOp
		}
		return state.copy(
			activeIndex = nextIndex,
			loadAttempts = 0,
			isResolved = false
		) to InitialTargetSearchAction.ReloadWithAnchor(nextTarget)
	}

	if (!snapshot.canLoadMore || state.loadAttempts >= INITIAL_TARGET_AUTOLOAD_MAX_PAGES) {
		return state.copy(isResolved = true) to InitialTargetSearchAction.NoOp
	}

	return state to InitialTargetSearchAction.NoOp
}

internal fun resolveAnchorWindow(anchorCommentId: CommentId?): AnchorWindowParams {
	if (anchorCommentId == null) {
		return AnchorWindowParams(before = null, after = null)
	}
	return AnchorWindowParams(
		before = COMMENTS_ANCHOR_WINDOW_BEFORE,
		after = COMMENTS_ANCHOR_WINDOW_AFTER
	)
}

internal fun buildOptimisticComment(
	state: CommentsVmState,
	selfUserId: String?,
	temporaryCommentId: String,
	text: String,
	replyToId: Long?,
	createdAt: Long
): Comment {
	val reply = replyToId?.let { replyId ->
		state.comments.firstOrNull { comment -> comment.id == replyId.toString() }?.let { source ->
			CommentReply(
				id = source.id,
				text = source.text,
				authorId = source.author.id,
				authorName = source.author.name?.value
			)
		}
	}
	return Comment(
		id = temporaryCommentId,
		postId = state.postId,
		author = CommentAuthor(
			id = normalizeCommentSelfUserId(selfUserId).orEmpty(),
			name = null,
			username = null,
			avatarUrl = null
		),
		text = text,
		createdAt = createdAt,
		updatedAt = createdAt,
		replyTo = reply
	)
}

internal fun normalizeCommentSelfUserId(selfUserId: String?): String? {
	return selfUserId
		?.trim()
		?.takeIf(String::isNotEmpty)
}

internal fun Comment.isOwnedBy(
	selfUserId: String?,
	locallyOwnedCommentIds: Set<String> = emptySet()
): Boolean {
	if (locallyOwnedCommentIds.contains(id)) return true
	val normalizedSelfUserId = normalizeCommentSelfUserId(selfUserId) ?: return false
	val normalizedAuthorId = author.id.trim().takeIf(String::isNotEmpty) ?: return false
	return normalizedAuthorId == normalizedSelfUserId
}

internal fun Comment.resolveForeignAuthorId(
	selfUserId: String?,
	locallyOwnedCommentIds: Set<String> = emptySet()
): String? {
	val normalizedAuthorId = author.id.trim().takeIf(String::isNotEmpty) ?: return null
	return normalizedAuthorId.takeUnless { isOwnedBy(selfUserId, locallyOwnedCommentIds) }
}

internal fun CommentsVmState.buildPostPreviewMessage(): PostPreviewMessage? {
	val description = postDescription.orEmpty()
	val variants = PostContent(
		imageUrls = postImageUrls,
		description = postDescription,
		imageVariants = postImageVariants
	).resolvedImageVariants()
	if (description.isBlank() && variants.isEmpty()) return null
	val createdAtMillis = if (postCreatedAt > 0) postCreatedAt else currentTimeMillis()
	val messageId = ("post:" + postId).hashCode().toLong() * -1L
	return PostPreviewMessage(
		id = messageId,
		messageText = description,
		createdAtMillis = createdAtMillis,
		imageVariants = variants.map { variant ->
			ChatPostImageVariant(
				thumbUrl = variant.thumbUrl,
				fullUrl = variant.fullUrl,
				width = variant.width,
				height = variant.height
			)
		},
		likesCount = postLikesCount,
		authorAvatarUrl = postAuthorAvatarUrl,
		authorAvatarThumb = postAuthorAvatarThumb,
		authorName = postAuthorName,
		authorUsername = postAuthorUsername
	)
}

internal fun Comment.toChatMessage(
	selfUserId: String?,
	messageIdByCommentId: Map<Long, Long>,
	locallyOwnedCommentIds: Set<String> = emptySet(),
	deliveryStatus: ChatMessageDeliveryStatus = ChatMessageDeliveryStatus.SENT
): ChatMessage {
	val isMine = isOwnedBy(
		selfUserId = selfUserId,
		locallyOwnedCommentIds = locallyOwnedCommentIds
	)
	val authorName = author.name?.value
	val authorUsername = author.username?.value
	val reply = replyTo
	val messageId = id.toLongOrNull() ?: createdAt
	return if (reply != null) {
		val replyId = reply.id.toLongOrNull()
			?.let { messageIdByCommentId[it] ?: it }
			?: reply.id.hashCode().toLong()
		if (isMine) {
			ReplyOutMessage(
				id = messageId,
				deliveryStatus = deliveryStatus,
				messageText = text,
				createdAtMillis = createdAt,
				replyMessageId = replyId,
				replyMessageText = reply.text,
				authorName = authorName,
				authorUsername = authorUsername,
				authorAvatarUrl = author.avatarUrl,
				authorAvatarThumb = author.avatarThumb
			)
		} else {
			ReplyInMessage(
				id = messageId,
				replyMessageId = replyId,
				replyMessageText = reply.text,
				messageText = text,
				createdAtMillis = createdAt,
				authorName = authorName,
				authorUsername = authorUsername,
				authorAvatarUrl = author.avatarUrl,
				authorAvatarThumb = author.avatarThumb
			)
		}
	} else {
		if (isMine) {
			PrimaryOutMessage(
				id = messageId,
				deliveryStatus = deliveryStatus,
				messageText = text,
				createdAtMillis = createdAt,
				authorName = authorName,
				authorUsername = authorUsername,
				authorAvatarUrl = author.avatarUrl,
				authorAvatarThumb = author.avatarThumb
			)
		} else {
			PrimaryInMessage(
				id = messageId,
				messageText = text,
				createdAtMillis = createdAt,
				authorName = authorName,
				authorUsername = authorUsername,
				authorAvatarUrl = author.avatarUrl,
				authorAvatarThumb = author.avatarThumb
			)
		}
	}
}

internal fun rebuildCommentMessageMaps(
	comments: List<Comment>
): Pair<Map<Long, Long>, Map<Long, Long>> {
	val commentIdByMessageId = LinkedHashMap<Long, Long>(comments.size)
	val messageIdByCommentId = LinkedHashMap<Long, Long>(comments.size)
	for (comment in comments) {
		val messageId = commentToMessageId(comment)
		val commentId = comment.id.toLongOrNull()
		if (commentId != null) {
			commentIdByMessageId[messageId] = commentId
			messageIdByCommentId[commentId] = messageId
		}
	}
	return commentIdByMessageId to messageIdByCommentId
}

internal fun commentToMessageId(comment: Comment): Long {
	return comment.id.toLongOrNull() ?: comment.createdAt
}

internal data class CommentsReadProjection(
	val projection: TimelineReadProjection,
	val cursorByMessageId: Map<Long, Long>
)

internal fun projectCommentsReadModel(
	comments: List<Comment>,
	selfUserId: String?,
	locallyOwnedCommentIds: Set<String> = emptySet(),
	serverReadUpToSeq: Long,
	localReadUpToSeq: Long
): CommentsReadProjection {
	val readItems = comments.map { comment ->
		TimelineReadItem(
			messageId = commentToMessageId(comment),
			cursor = comment.seq,
			isIncoming = !comment.isOwnedBy(
				selfUserId = selfUserId,
				locallyOwnedCommentIds = locallyOwnedCommentIds
			)
		)
	}
	val projection = projectTimelineReadModel(
		input = TimelineReadProjectorInput(
			items = readItems,
			serverReadUpToCursor = serverReadUpToSeq,
			localReadUpToCursor = localReadUpToSeq,
			firstUnreadCursor = null,
			storedOpenAnchorCursor = null,
			resolvedOpenAnchorCursor = null,
			openMode = TimelineReadOpenMode.FROM_UNREAD,
			messageLinkAnchorCursor = null,
			preferCeilOpenAnchor = true,
			fallbackToOldestOpenAnchor = false
		)
	)
	val cursorByMessageId = readItems
		.asSequence()
		.filter { item -> item.cursor > 0L }
		.associate { item -> item.messageId to item.cursor }
	return CommentsReadProjection(
		projection = projection,
		cursorByMessageId = cursorByMessageId
	)
}

internal data class RealtimeCommentUpsertResult(
	val state: CommentsVmState,
	val inserted: Boolean,
	val replacedOptimistic: Boolean
)

internal data class RealtimeCommentDeleteResult(
	val state: CommentsVmState,
	val removed: Boolean
)

internal fun CommentsVmState.withPendingSend(item: PendingComment, account: String, sending: Boolean): CommentsVmState {
	val id = item.id.toString()
	val row = buildOptimisticComment(this, account, id, item.text, item.replyToId, item.createdAt).let {
		if (it.replyTo != null || item.replyToId == null || item.replyText == null) it
		else it.copy(replyTo = CommentReply(item.replyToId.toString(), item.replyText, "", null))
	}
	val order = allocateOrderForComment(CommentOrderState(commentOrderById, nextCommentOrder), id)
	val rows = comments + row
	val (ids, messageIds) = rebuildCommentMessageMaps(rows)
	return copy(
		comments = rows,
		commentOrderById = order.orderById,
		nextCommentOrder = order.nextOrder,
		commentIdByMessageId = ids,
		messageIdByCommentId = messageIds,
		pendingSends = pendingSends + (id to item),
		activeSends = if (sending) activeSends + id else activeSends,
	)
}

internal fun applyRealtimeCommentUpsert(
	state: CommentsVmState,
	comment: Comment
): RealtimeCommentUpsertResult {
	val pendingId = comment.clientCommentId?.let { key ->
		state.pendingSends.entries.firstOrNull { it.value.clientId == key }?.key
	}
	if (state.comments.any { existing -> existing.id == comment.id }) {
		val updated = state.comments.filterNot { it.id == pendingId }.map { existing ->
			if (existing.id == comment.id && existing.updatedAt <= comment.updatedAt) comment else existing
		}
		val (commentIdByMessageId, messageIdByCommentId) = rebuildCommentMessageMaps(updated)
		return RealtimeCommentUpsertResult(
			state = state.copy(
				comments = updated,
				pendingSends = pendingId?.let { state.pendingSends - it } ?: state.pendingSends,
				activeSends = pendingId?.let { state.activeSends - it } ?: state.activeSends,
				commentIdByMessageId = commentIdByMessageId,
				messageIdByCommentId = messageIdByCommentId
			),
			inserted = false,
			replacedOptimistic = false
		)
	}

	val optimisticMatch = state.comments.firstOrNull { it.id == pendingId }

	val baseComments = if (optimisticMatch != null) {
		state.comments.map { existing -> if (existing.id == optimisticMatch.id) comment else existing }
	} else {
		state.comments + comment
	}.distinctBy(Comment::id)

	val initialOrderState = CommentOrderState(
		orderById = state.commentOrderById,
		nextOrder = state.nextCommentOrder
	)
	val orderState = if (optimisticMatch != null) {
		transferOrderBetweenComments(
			state = initialOrderState,
			fromCommentId = optimisticMatch.id,
			toCommentId = comment.id
		)
	} else {
		appendMissingOrderForComments(
			state = initialOrderState,
			commentIds = baseComments.map(Comment::id)
		)
	}
	val orderedComments = sortCommentsByOrder(
		comments = baseComments,
		orderById = orderState.orderById,
		idSelector = Comment::id,
		createdAtSelector = Comment::createdAt
	)
	val (commentIdByMessageId, messageIdByCommentId) = rebuildCommentMessageMaps(orderedComments)
	return RealtimeCommentUpsertResult(
		state = state.copy(
			comments = orderedComments,
			pendingSends = pendingId?.let { state.pendingSends - it } ?: state.pendingSends,
			activeSends = pendingId?.let { state.activeSends - it } ?: state.activeSends,
			commentOrderById = orderState.orderById,
			nextCommentOrder = orderState.nextOrder,
			commentIdByMessageId = commentIdByMessageId,
			messageIdByCommentId = messageIdByCommentId
		),
		inserted = optimisticMatch == null,
		replacedOptimistic = optimisticMatch != null
	)
}

internal fun applyRealtimeCommentDelete(
	state: CommentsVmState,
	deletedCommentId: String
): RealtimeCommentDeleteResult {
	val removed = state.comments.any { comment -> comment.id == deletedCommentId }
	val hasQuote = state.comments.any { it.replyTo?.id == deletedCommentId }
	if (!removed && !hasQuote) return RealtimeCommentDeleteResult(state = state, removed = false)
	val filtered = state.comments.mapNotNull { comment ->
		val reply = comment.replyTo
		when {
			comment.id == deletedCommentId -> null
			reply?.id == deletedCommentId ->
				comment.copy(replyTo = reply.copy(text = "Комментарий удалён"))
			else -> comment
		}
	}
	val orderState = removeOrderForComment(
		state = CommentOrderState(
			orderById = state.commentOrderById,
			nextOrder = state.nextCommentOrder
		),
		commentId = deletedCommentId
	)
	val orderedComments = sortCommentsByOrder(
		comments = filtered,
		orderById = orderState.orderById,
		idSelector = Comment::id,
		createdAtSelector = Comment::createdAt
	)
	val (commentIdByMessageId, messageIdByCommentId) = rebuildCommentMessageMaps(orderedComments)
	return RealtimeCommentDeleteResult(
		state = state.copy(
			comments = orderedComments,
			commentOrderById = orderState.orderById,
			nextCommentOrder = orderState.nextOrder,
			commentIdByMessageId = commentIdByMessageId,
			messageIdByCommentId = messageIdByCommentId
		),
		removed = removed
	)
}

internal fun applyRealtimeReadUpTo(
	state: CommentsVmState,
	selfUserId: String?,
	locallyOwnedCommentIds: Set<String> = emptySet(),
	readUpToSeq: Long
): CommentsVmState {
	if (readUpToSeq <= 0L) return state
	val readProjection = projectCommentsReadModel(
		comments = state.comments,
		selfUserId = selfUserId,
		locallyOwnedCommentIds = locallyOwnedCommentIds,
		serverReadUpToSeq = readUpToSeq,
		localReadUpToSeq = readUpToSeq
	)
	val unreadMessageIds = readProjection.projection.unreadMessageIds
	val updatedComments = state.comments.map { comment ->
		val messageId = commentToMessageId(comment)
		val shouldBeRead = comment.isOwnedBy(
			selfUserId = selfUserId,
			locallyOwnedCommentIds = locallyOwnedCommentIds
		) || !unreadMessageIds.contains(messageId)
		if (comment.isRead == shouldBeRead) {
			comment
		} else {
			comment.copy(isRead = shouldBeRead)
		}
	}
	return state.copy(comments = updatedComments)
}

internal fun shouldReloadCommentsOnResync(
	isLoading: Boolean,
	eventSeq: Long,
	eventMaxSeq: Long,
	lastHandledResyncSeq: Long
): Boolean {
	return shouldHandleRealtimeResync(
		isLoading = isLoading,
		eventSeq = eventSeq,
		eventMaxCursor = eventMaxSeq,
		lastHandledResyncCursor = lastHandledResyncSeq
	)
}

// Confined to the state projection collector. Retain only the last visible window.
internal class CommentGroups {
    private data class Row(val source: Comment, val status: ChatMessageDeliveryStatus,
                           val replyId: Long?, val message: ChatMessage, val day: Long)
    private var rows = emptyMap<String, Row>()
    private var previous: CommentsVmState? = null
    private var user: String? = null
    private var owned = emptySet<String>()
    private var result = emptyList<DatedChatMessages>()

    fun render(state: CommentsVmState, selfUserId: String?, locallyOwnedCommentIds: Set<String>): List<DatedChatMessages> {
        val old = previous
        val sameUser = old?.postId == state.postId && selfUserId == user && locallyOwnedCommentIds == owned
        if (sameUser && old.comments === state.comments &&
            old.messageIdByCommentId === state.messageIdByCommentId && old.activeSends == state.activeSends &&
            old.pendingSends === state.pendingSends && old.postImageUrls === state.postImageUrls &&
            old.postImageVariants === state.postImageVariants && old.postDescription == state.postDescription &&
            old.postAuthorName == state.postAuthorName && old.postAuthorAvatarUrl == state.postAuthorAvatarUrl &&
            old.postAuthorAvatarThumb == state.postAuthorAvatarThumb && old.postAuthorUsername == state.postAuthorUsername &&
            old.postCreatedAt == state.postCreatedAt && old.postLikesCount == state.postLikesCount) return result

        val next = HashMap<String, Row>(state.comments.size)
        val days = linkedMapOf<Long, MutableList<ChatMessage>>()
        val preview = state.buildPostPreviewMessage()
        val firstDay = preview?.let { chatLocalDayStartMillis(it.createdAtMillis) }
        if (firstDay != null) days[firstDay] = mutableListOf(preview)
        for (comment in state.comments) {
            val status = when (comment.id) {
                in state.activeSends -> ChatMessageDeliveryStatus.SENDING
                in state.pendingSends -> ChatMessageDeliveryStatus.FAILED
                else -> ChatMessageDeliveryStatus.SENT
            }
            val replyId = comment.replyTo?.id?.toLongOrNull()?.let(state.messageIdByCommentId::get)
            val cached = if (sameUser) rows[comment.id] else null
            val row = if (cached != null && cached.source == comment && cached.status == status && cached.replyId == replyId) {
                cached
            } else {
                val message = comment.toChatMessage(selfUserId, state.messageIdByCommentId, locallyOwnedCommentIds, status)
                Row(comment, status, replyId, message, chatLocalDayStartMillis(message.createdAtMillis))
            }
            next[comment.id] = row
            days.getOrPut(row.day) { mutableListOf() }.add(row.message)
        }
        rows = next
        previous = state
        user = selfUserId
        owned = locallyOwnedCommentIds
        result = days.entries.sortedBy { if (it.key == firstDay) Long.MIN_VALUE else it.key }
            .map { DatedChatMessages(dayStartMillis = it.key, messages = it.value) }
        return result
    }
}
