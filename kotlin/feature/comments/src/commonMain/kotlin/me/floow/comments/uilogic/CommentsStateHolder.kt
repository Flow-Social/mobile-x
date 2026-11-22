package me.floow.comments.uilogic

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.models.CommentId
import me.floow.domain.data.GetDataResponse
import me.floow.domain.data.UpdateDataResponse
import me.floow.domain.data.repos.CommentsReadCursorStore
import me.floow.domain.data.repos.CommentsRepository
import me.floow.domain.models.Comment
import me.floow.domain.paging.TimelinePagingPolicy
import me.floow.domain.models.CommentRealtimeEvent
import me.floow.domain.models.PostImageVariant
import me.floow.domain.realtime.CommentTimelineMutation
import me.floow.domain.realtime.reduceCommentRealtimeEvent
import me.floow.domain.realtime.mergeRealtimeCursor
import me.floow.domain.realtime.RealtimeViewCursorState
import me.floow.domain.readmodel.resolveMaxVisibleUnreadCursor
import me.floow.domain.utils.currentTimeMillis
import me.floow.domain.utils.Logger
import me.floow.uikit.chat.model.ChatContextMenuAction
import me.floow.uikit.chat.model.ChatMessage
import me.floow.uikit.chat.model.ChatScreenUiState
import me.floow.uikit.chat.model.DatedChatMessages
import me.floow.uikit.chat.model.MessageFieldReply
import me.floow.uikit.chat.model.chatLocalDayStartMillis
import me.floow.uikit.chat.model.DEFAULT_CHAT_MESSAGE_MAX_LENGTH
import me.floow.uikit.chat.model.PostPreviewMessage
import me.floow.uikit.chat.model.isWithinCodePointLimit
import me.floow.uikit.chat.model.resolveDefaultContextMenuActions
import me.floow.uikit.chat.model.trimToCodePointLimit

private const val COMMENTS_PAGE_SIZE = 30
private const val UNDO_DELETE_TIMEOUT_MS = 4000L
private const val COMMENT_SEND_TAG = "CommentsViewModel.sendComment"
private const val COMMENTS_REUSE_FRESHNESS_TTL_MS = 30_000L

class CommentsStateHolder(
	private val commentsRepository: CommentsRepository,
	private val commentsReadCursorStore: CommentsReadCursorStore,
	private val authenticationManager: AuthenticationManager,
	private val logger: Logger,
	private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) : CommentsRouteComponent {
	override fun resolveContextMenuActions(message: ChatMessage): List<ChatContextMenuAction> {
		return message.resolveDefaultContextMenuActions()
			.filterNot { action ->
				action == ChatContextMenuAction.Pin || action == ChatContextMenuAction.Unpin
			}
	}

	private val _state = MutableStateFlow(CommentsVmState())
	private val _isInitialTargetResolved = MutableStateFlow(true)
	private var initialTargetSearchState = InitialTargetSearchState()
	private var pendingDelete: Comment? = null
	private var pendingDeleteOrder: Long? = null
	private var pendingDeleteJob: Job? = null
	private var realtimeJob: Job? = null
	private var lastRealtimeSeq: Long = 0L
	private var lastHandledResyncSeq: Long = 0L
	private var pendingReadUpToSeq: Long? = null
	private var lastQueuedReadUpToSeq: Long = 0L
	private var enqueuePendingReadJob: Job? = null
	private var initialTargetStartedAtMs: Long? = null
	private var initialTargetResolutionLogged: Boolean = false
	private var nextOptimisticCommentIdValue: Long = 0L
	private var onCommentCountDelta: ((postId: String, delta: Int) -> Unit)? = null
	private val pendingSendKeys = mutableSetOf<String>()
	private val selfUserIdState =
		MutableStateFlow(normalizeCommentSelfUserId(authenticationManager.getSelfUserIdOrNull()))
	private val locallyOwnedCommentIdsState = MutableStateFlow<Set<String>>(emptySet())
	private var selfUserIdRefreshJob: Job? = null
	private var cachedGroupedSelfUserId: String? = null
	private var cachedGroupedLocallyOwnedCommentIds: Set<String> = emptySet()
	private var cachedGroupedCommentsRef: List<Comment>? = null
	private var cachedGroupedMessageIdByCommentRef: Map<Long, Long>? = null
	private var cachedGroupedPostImageUrlsRef: List<String>? = null
	private var cachedGroupedPostImageVariantsRef: List<PostImageVariant>? = null
	private var cachedGroupedPostDescription: String? = null
	private var cachedGroupedPostAuthorName: String = ""
	private var cachedGroupedPostAuthorAvatarUrl: String? = null
	private var cachedGroupedPostAuthorUsername: String? = null
	private var cachedGroupedPostCreatedAt: Long = Long.MIN_VALUE
	private var cachedGroupedPostLikesCount: Int = Int.MIN_VALUE
	private var cachedGroupedMessages: List<DatedChatMessages> = emptyList()

	init {
		scope.launch {
			authenticationManager.authenticationStateFlow.collect {
				refreshSelfUserId()
				scheduleSelfUserIdRefreshIfNeeded()
			}
		}
		scheduleSelfUserIdRefreshIfNeeded()
	}

	override val state: StateFlow<ChatScreenUiState> = combine(
		_state,
		selfUserIdState,
		locallyOwnedCommentIdsState
	) { vmState, selfUserId, locallyOwnedCommentIds ->
		val groupedMessages = computeGroupedMessages(
			state = vmState,
			selfUserId = selfUserId,
			locallyOwnedCommentIds = locallyOwnedCommentIds
		)
		vmState.toUiState(groupedMessages)
	}
		.flowOn(Dispatchers.Default)
		.stateIn(
			scope,
			SharingStarted.Eagerly,
			ChatScreenUiState.Loading(
				chatInterlocutorId = "",
				chatInterlocutorAvatarUrl = null,
				messageFieldValue = "",
				chatInterlocutorName = "",
				messageFieldReply = null,
				peerIsOnline = false,
				peerLastSeenAtMillis = null
			)
		)

	override val isInitialTargetResolved: StateFlow<Boolean> = _isInitialTargetResolved.asStateFlow()

	private fun computeGroupedMessages(
		state: CommentsVmState,
		selfUserId: String?,
		locallyOwnedCommentIds: Set<String>
	): List<DatedChatMessages> {
		val shouldRebuild = cachedGroupedSelfUserId != selfUserId ||
			cachedGroupedLocallyOwnedCommentIds != locallyOwnedCommentIds ||
			cachedGroupedCommentsRef !== state.comments ||
			cachedGroupedMessageIdByCommentRef !== state.messageIdByCommentId ||
			cachedGroupedPostImageUrlsRef !== state.postImageUrls ||
			cachedGroupedPostImageVariantsRef !== state.postImageVariants ||
			cachedGroupedPostDescription != state.postDescription ||
			cachedGroupedPostAuthorName != state.postAuthorName ||
			cachedGroupedPostAuthorAvatarUrl != state.postAuthorAvatarUrl ||
			cachedGroupedPostAuthorUsername != state.postAuthorUsername ||
			cachedGroupedPostCreatedAt != state.postCreatedAt ||
			cachedGroupedPostLikesCount != state.postLikesCount
		if (!shouldRebuild) return cachedGroupedMessages

		val baseMessages = state.comments
			.map {
				it.toChatMessage(
					selfUserId = selfUserId,
					messageIdByCommentId = state.messageIdByCommentId,
					locallyOwnedCommentIds = locallyOwnedCommentIds
				)
			}
		val postMessage = state.buildPostPreviewMessage()
		val messages = if (postMessage != null) {
			listOf(postMessage) + baseMessages
		} else {
			baseMessages
		}

		val rebuiltGroups = messages
			.groupBy { chatLocalDayStartMillis(it.createdAtMillis) }
			.map { (dayStartMillis, list) ->
				DatedChatMessages(dayStartMillis = dayStartMillis, messages = list)
			}
			.sortedWith(
				compareBy<DatedChatMessages> {
					// The post preview is the root of this screen and must stay
					// before comments even when its creation date differs.
					if (it.messages.any { message -> message is PostPreviewMessage }) 0 else 1
				}.thenBy { it.dayStartMillis }
			)

		cachedGroupedSelfUserId = selfUserId
		cachedGroupedLocallyOwnedCommentIds = locallyOwnedCommentIds
		cachedGroupedCommentsRef = state.comments
		cachedGroupedMessageIdByCommentRef = state.messageIdByCommentId
		cachedGroupedPostImageUrlsRef = state.postImageUrls
		cachedGroupedPostImageVariantsRef = state.postImageVariants
		cachedGroupedPostDescription = state.postDescription
		cachedGroupedPostAuthorName = state.postAuthorName
		cachedGroupedPostAuthorAvatarUrl = state.postAuthorAvatarUrl
		cachedGroupedPostAuthorUsername = state.postAuthorUsername
		cachedGroupedPostCreatedAt = state.postCreatedAt
		cachedGroupedPostLikesCount = state.postLikesCount
		cachedGroupedMessages = rebuiltGroups
		return rebuiltGroups
	}

	override fun setInitialData(
		postId: String,
		postAuthorId: String,
		postAuthorName: String,
		postAuthorAvatarUrl: String?,
		postAuthorAvatarThumb: String?,
		postAuthorUsername: String?,
		postImageUrls: List<String>,
		postImageVariants: List<PostImageVariant>,
		postDescription: String?,
		postCreatedAt: Long,
		postLikesCount: Int,
		defaultTitle: String
	) {
		val current = _state.value
		val isSamePost = current.postId == postId && postId.isNotBlank()
		val nextTimelineSessionToken = currentTimeMillis()
		_state.update {
			it.copy(
				postId = postId,
				postAuthorId = postAuthorId,
				postAuthorName = postAuthorName,
				defaultTitle = defaultTitle,
				postAuthorAvatarUrl = postAuthorAvatarUrl,
				postAuthorAvatarThumb = postAuthorAvatarThumb,
				postAuthorUsername = postAuthorUsername,
				postImageUrls = postImageUrls,
				postImageVariants = postImageVariants,
				postDescription = postDescription,
				postCreatedAt = postCreatedAt,
				postLikesCount = postLikesCount,
				comments = if (isSamePost) it.comments else emptyList(),
				commentOrderById = if (isSamePost) it.commentOrderById else emptyMap(),
				nextCommentOrder = if (isSamePost) it.nextCommentOrder else 0L,
				commentIdByMessageId = if (isSamePost) it.commentIdByMessageId else emptyMap(),
				messageIdByCommentId = if (isSamePost) it.messageIdByCommentId else emptyMap(),
				nextCursor = if (isSamePost) it.nextCursor else null,
				isLoading = if (isSamePost) it.isLoading else false,
				isError = if (isSamePost) it.isError else false,
				isLoadingMore = if (isSamePost) it.isLoadingMore else false,
				messageFieldValue = if (isSamePost) it.messageFieldValue else "",
				messageFieldReply = if (isSamePost) it.messageFieldReply else null,
				messageToEditId = if (isSamePost) it.messageToEditId else null,
				highlightedMessageId = null,
				scrollToBottomRequestToken = 0L,
				lastSuccessfulLoadAt = if (isSamePost) it.lastSuccessfulLoadAt else 0L,
				timelineSessionToken = nextTimelineSessionToken
			)
		}
		pendingDeleteJob?.cancel()
		pendingDeleteJob = null
		pendingDelete = null
		pendingDeleteOrder = null
		if (!isSamePost) {
			realtimeJob?.cancel()
			realtimeJob = null
			lastRealtimeSeq = 0L
			lastHandledResyncSeq = 0L
			pendingReadUpToSeq = null
			lastQueuedReadUpToSeq = 0L
			enqueuePendingReadJob?.cancel()
			enqueuePendingReadJob = null
			locallyOwnedCommentIdsState.value = emptySet()
			resetGroupedMessagesCache()
			scope.launch {
				lastQueuedReadUpToSeq = commentsReadCursorStore.getLocalLastReadSeq(postId)
			}
		}
		initialTargetSearchState = InitialTargetSearchState()
		_isInitialTargetResolved.value = true
		initialTargetStartedAtMs = null
		initialTargetResolutionLogged = false
		refreshSelfUserId()
		scheduleSelfUserIdRefreshIfNeeded()
	}

	override fun startInitialLoad(
		primaryTargetCommentId: CommentId?,
		fallbackTargetCommentId: CommentId?
	) {
		val candidates = buildInitialTargetCandidates(
			primaryTargetCommentId = primaryTargetCommentId,
			fallbackTargetCommentId = fallbackTargetCommentId
		)
		val initialState = InitialTargetSearchState(
			candidates = candidates,
			activeIndex = 0,
			loadAttempts = 0,
			isResolved = candidates.isEmpty()
		)
		initialTargetSearchState = initialState
		initialTargetStartedAtMs = if (candidates.isNotEmpty()) currentTimeMillis() else null
		initialTargetResolutionLogged = false
		_isInitialTargetResolved.value = initialState.isResolved

		val current = _state.value
		if (current.postId.isBlank()) return
		if (current.comments.isNotEmpty()) {
			startRealtimeSubscriptionIfNeeded(
				postId = current.postId,
				afterSeq = lastRealtimeSeq
			)
			if (initialState.isResolved && !current.isError) {
				return
			}
			if (!initialState.isResolved) {
				onInitialTargetSearchStateChanged()
				if (_isInitialTargetResolved.value || current.isLoadingMore || !current.nextCursor.isNullOrBlank()) {
					return
				}
			}
		}

		loadInitial(anchorCommentId = initialState.activeTarget?.let(::CommentId))
	}

	override fun onInitialTargetSearchStateChanged() {
		val currentSearchState = initialTargetSearchState
		if (currentSearchState.isResolved) return
		val targetCommentIdValue = currentSearchState.activeTarget ?: run {
			resolveInitialTargetSearch()
			return
		}
		val targetCommentId = CommentId(targetCommentIdValue)
		val currentState = _state.value
		val isAwaitingFirstLoadResult = currentState.comments.isEmpty() &&
			currentState.nextCursor.isNullOrBlank() &&
			!currentState.isLoading &&
			!currentState.isLoadingMore &&
			!currentState.isError
		if (isAwaitingFirstLoadResult) return

		if (tryJumpToCommentId(targetCommentId)) {
			reportInitialTargetResolution(found = true)
			resolveInitialTargetSearch()
			return
		}

		val snapshot = InitialTargetSearchSnapshot(
			canLoadMore = !currentState.nextCursor.isNullOrBlank(),
			isLoadingMore = currentState.isLoading || currentState.isLoadingMore,
			isTargetPresent = false
		)
		val (nextState, action) = advanceInitialTargetSearch(
			state = currentSearchState,
			snapshot = snapshot
		)
		if (nextState != currentSearchState) {
			initialTargetSearchState = nextState
			_isInitialTargetResolved.value = nextState.isResolved
		}
		when (action) {
			InitialTargetSearchAction.NoOp -> Unit
			InitialTargetSearchAction.LoadMore -> loadMore()
			is InitialTargetSearchAction.ReloadWithAnchor -> {
				loadInitial(anchorCommentId = CommentId(action.anchorCommentId))
			}
		}
	}

	override fun loadInitial(anchorCommentId: CommentId?) {
		val current = _state.value
		if (current.postId.isBlank()) return
		if (current.isLoading) return
		val anchorWindow = resolveAnchorWindow(anchorCommentId)

		_state.update { it.copy(isLoading = true, isError = false) }
		scope.launch {
			try {
			when (
				val result = if (anchorCommentId != null) {
					val contextResult = commentsRepository.getCommentsContext(
						postId = current.postId,
						targetCommentId = anchorCommentId.value,
						anchorBefore = anchorWindow.before,
						anchorAfter = anchorWindow.after
					)
					if (contextResult is GetDataResponse.Success) {
						contextResult
					} else {
						commentsRepository.getComments(
							postId = current.postId,
							cursor = null,
							limit = COMMENTS_PAGE_SIZE,
							anchorCommentId = anchorCommentId.value,
							anchorBefore = anchorWindow.before,
							anchorAfter = anchorWindow.after
						)
					}
				} else {
					commentsRepository.getComments(
						postId = current.postId,
						cursor = null,
						limit = COMMENTS_PAGE_SIZE,
						anchorCommentId = null,
						anchorBefore = null,
						anchorAfter = null
					)
				}
			) {
				is GetDataResponse.Success -> {
					if (_state.value.postId != current.postId) return@launch
					lastQueuedReadUpToSeq = maxOf(lastQueuedReadUpToSeq, result.data.lastReadSeq)
					lastRealtimeSeq = maxOf(lastRealtimeSeq, result.data.realtimeSeq)
					val orderState = createInitialCommentOrder(result.data.items.map { it.id })
					val orderedComments = sortCommentsByOrder(
						comments = result.data.items,
						orderById = orderState.orderById,
						idSelector = { it.id },
						createdAtSelector = { it.createdAt }
					)
					val (commentIdByMessageId, messageIdByCommentId) = rebuildCommentMessageMaps(orderedComments)
					_state.update {
						if (it.postId != current.postId) return@update it
						it.copy(
							isLoading = false,
							isError = false,
								unreadCount = result.data.unreadCount.coerceAtLeast(0),
							comments = orderedComments,
							commentOrderById = orderState.orderById,
							nextCommentOrder = orderState.nextOrder,
							commentIdByMessageId = commentIdByMessageId,
							messageIdByCommentId = messageIdByCommentId,
							nextCursor = result.data.nextCursor,
								previousCursor = result.data.prevCursor,
							lastSuccessfulLoadAt = currentTimeMillis()
						)
					}
					if (_state.value.postId != current.postId) return@launch
					refreshSelfUserId()
					scheduleSelfUserIdRefreshIfNeeded()
					startRealtimeSubscriptionIfNeeded(
						postId = current.postId,
						afterSeq = lastRealtimeSeq
					)
				}

				is GetDataResponse.Error -> {
					if (_state.value.postId != current.postId) return@launch
					logger.d("CommentsViewModel.loadInitial", "Failed to load comments")
					_state.update { if (it.postId == current.postId) it.copy(isLoading = false, isError = true) else it }
				}
			}
			} catch (cancelled: kotlinx.coroutines.CancellationException) {
				throw cancelled
			} catch (error: Exception) {
				logger.d("CommentsViewModel.loadInitial", "Failed to load comments: ${error.message}")
				_state.update { if (it.postId == current.postId) it.copy(isLoading = false, isError = true) else it }
			}
		}
	}

	private fun resetGroupedMessagesCache() {
		cachedGroupedSelfUserId = null
		cachedGroupedLocallyOwnedCommentIds = emptySet()
		cachedGroupedCommentsRef = null
		cachedGroupedMessageIdByCommentRef = null
		cachedGroupedPostImageUrlsRef = null
		cachedGroupedPostImageVariantsRef = null
		cachedGroupedPostDescription = null
		cachedGroupedPostAuthorName = ""
		cachedGroupedPostAuthorAvatarUrl = null
		cachedGroupedPostAuthorUsername = null
		cachedGroupedPostCreatedAt = Long.MIN_VALUE
		cachedGroupedPostLikesCount = Int.MIN_VALUE
		cachedGroupedMessages = emptyList()
	}

	override fun loadMore() {
		val current = _state.value
		if (current.postId.isBlank()) return
		if (!TimelinePagingPolicy.canRequest(current.isLoadingMore, !current.nextCursor.isNullOrBlank())) return

		_state.update { it.copy(isLoadingMore = true) }
		scope.launch {
			try {
				when (val result = commentsRepository.getComments(postId = current.postId, cursor = current.nextCursor, limit = COMMENTS_PAGE_SIZE)) {
				is GetDataResponse.Success -> {
					if (_state.value.postId != current.postId) return@launch
					lastQueuedReadUpToSeq = maxOf(lastQueuedReadUpToSeq, result.data.lastReadSeq)
						lastRealtimeSeq = maxOf(lastRealtimeSeq, result.data.realtimeSeq)
					_state.update { state ->
						if (state.postId != current.postId) return@update state
						val merged = mergeCommentsById(
							existing = state.comments,
							incoming = result.data.items
						)

						val orderState = appendMissingOrderForComments(
							state = CommentOrderState(
								orderById = state.commentOrderById,
								nextOrder = state.nextCommentOrder
							),
							commentIds = merged.map { it.id }
						)
						val orderedComments = sortCommentsByOrder(
							comments = merged,
							orderById = orderState.orderById,
							idSelector = { it.id },
							createdAtSelector = { it.createdAt }
						)
						val (commentIdByMessageId, messageIdByCommentId) = rebuildCommentMessageMaps(orderedComments)
						state.copy(
							comments = orderedComments,
							commentOrderById = orderState.orderById,
							nextCommentOrder = orderState.nextOrder,
							commentIdByMessageId = commentIdByMessageId,
							messageIdByCommentId = messageIdByCommentId,
								unreadCount = maxOf(state.unreadCount, result.data.unreadCount.coerceAtLeast(0)),
								nextCursor = TimelinePagingPolicy.advanceCursor(current.nextCursor, result.data.nextCursor),
							isLoadingMore = false,
							lastSuccessfulLoadAt = currentTimeMillis()
						)
					}
					if (_state.value.postId != current.postId) return@launch
					refreshSelfUserId()
					scheduleSelfUserIdRefreshIfNeeded()
					startRealtimeSubscriptionIfNeeded(
						postId = current.postId,
						afterSeq = lastRealtimeSeq
					)
				}

				is GetDataResponse.Error -> {
					if (_state.value.postId != current.postId) return@launch
					logger.d("CommentsViewModel.loadMore", "Failed to load more comments")
					_state.update { if (it.postId == current.postId) it.copy(isLoadingMore = false) else it }
				}
			}
			} catch (cancelled: kotlinx.coroutines.CancellationException) {
				throw cancelled
			} catch (error: Exception) {
				logger.d("CommentsViewModel.loadMore", "Failed to load more comments: ${error.message}")
				_state.update { if (it.postId == current.postId) it.copy(isLoadingMore = false) else it }
			}
		}
	}

	override fun loadPrevious() {
		val current = _state.value
		val cursor = current.previousCursor ?: return
		if (current.isLoadingMore) return
		_state.update { it.copy(isLoadingMore = true) }
		scope.launch {
			when (val result = commentsRepository.getCommentsBefore(current.postId, cursor, COMMENTS_PAGE_SIZE)) {
				is GetDataResponse.Success -> _state.update { state ->
					val merged = mergeCommentsById(result.data.items, state.comments)
					val order = appendMissingOrderForComments(CommentOrderState(state.commentOrderById, state.nextCommentOrder), merged.map { it.id })
					state.copy(
						comments = sortCommentsByOrder(merged, order.orderById, { it.id }, { it.createdAt }),
						commentOrderById = order.orderById,
						nextCommentOrder = order.nextOrder,
						previousCursor = result.data.prevCursor,
						isLoadingMore = false
					)
				}
				is GetDataResponse.Error -> _state.update { it.copy(isLoadingMore = false) }
			}
		}
	}

	override fun updateMessageInputField(newValue: String) {
		val trimmed = newValue.trimToCodePointLimit(DEFAULT_CHAT_MESSAGE_MAX_LENGTH)
		_state.update { it.copy(messageFieldValue = trimmed, mutationError = null) }
	}

	override fun setOnCommentCountDelta(listener: ((postId: String, delta: Int) -> Unit)?) {
		onCommentCountDelta = listener
	}

	private fun emitCommentCountDelta(postId: String, delta: Int) {
		if (postId.isBlank() || delta == 0) return
		runCatching {
			onCommentCountDelta?.invoke(postId, delta)
		}.onFailure { error ->
			logger.d("CommentsStateHolder.emitCommentCountDelta", "Failed to dispatch comment delta: ${error.message}")
		}
	}

	override fun closeCurrentReply() {
		_state.update { it.copy(messageFieldReply = null) }
	}

	override fun addCurrentReply(chatMessage: ChatMessage) {
		val authorLabel = chatMessage.authorName
			?: chatMessage.authorUsername
			?: ""

		_state.update {
			it.copy(
				messageFieldReply = MessageFieldReply(
					replyId = chatMessage.id,
					replyAuthorName = authorLabel,
					replyMessageText = when {
						chatMessage.messageText.isNotBlank() -> chatMessage.messageText
						chatMessage is PostPreviewMessage -> "Запись на стене"
						else -> "Сообщение"
					}
				)
			)
		}
	}

	override fun sendComment() {
		val current = _state.value
		val text = current.messageFieldValue
		if (text.isBlank()) return
		if (!text.isWithinCodePointLimit(DEFAULT_CHAT_MESSAGE_MAX_LENGTH)) return
		if (current.postId.isBlank()) return

		val now = currentTimeMillis()
		val initialReply = current.messageFieldReply
		val replyToId = initialReply?.replyId?.let { current.commentIdByMessageId[it] }
		val sendKey = listOf(current.postId, replyToId?.toString().orEmpty(), text.trim()).joinToString(separator = "|")
		if (!pendingSendKeys.add(sendKey)) return
		val optimisticCommentId = nextOptimisticCommentId(now)
		val selfUserId = refreshSelfUserId()
		val optimisticComment = buildOptimisticComment(
			state = current,
			selfUserId = selfUserId,
			temporaryCommentId = optimisticCommentId,
			text = text,
			replyToId = replyToId,
			createdAt = now
		)
		markCommentAsLocallyOwned(optimisticComment.id)
		scheduleSelfUserIdRefreshIfNeeded()

		emitCommentCountDelta(current.postId, 1)
		_state.update { state ->
				val orderState = allocateOrderForComment(
					state = CommentOrderState(
						orderById = state.commentOrderById,
						nextOrder = state.nextCommentOrder
					),
					commentId = optimisticComment.id
				)
				val updatedComments = (state.comments + optimisticComment).distinctBy { comment -> comment.id }
				val orderedComments = sortCommentsByOrder(
					comments = updatedComments,
					orderById = orderState.orderById,
					idSelector = { it.id },
					createdAtSelector = { it.createdAt }
				)
				val (commentIdByMessageId, messageIdByCommentId) = rebuildCommentMessageMaps(orderedComments)
				state.copy(
					comments = orderedComments,
					commentOrderById = orderState.orderById,
					nextCommentOrder = orderState.nextOrder,
					commentIdByMessageId = commentIdByMessageId,
					messageIdByCommentId = messageIdByCommentId,
					messageFieldValue = "",
					messageFieldReply = null,
					scrollToBottomRequestToken = now
				)
		}

		scope.launch {
			try {
				when (val result = commentsRepository.createCommentWithClientId(current.postId, text, replyToId, optimisticComment.id)) {
				is GetDataResponse.Success -> {
					transferLocallyOwnedCommentId(
						fromCommentId = optimisticComment.id,
						toCommentId = result.data.id
					)
					_state.update { state ->
						val replacedComments = state.comments
							.map { comment ->
								if (comment.id == optimisticComment.id) result.data else comment
							}
							.distinctBy { comment -> comment.id }

						val orderState = transferOrderBetweenComments(
							state = CommentOrderState(
								orderById = state.commentOrderById,
								nextOrder = state.nextCommentOrder
							),
							fromCommentId = optimisticComment.id,
							toCommentId = result.data.id
						)
						val updatedComments = sortCommentsByOrder(
							comments = replacedComments,
							orderById = orderState.orderById,
							idSelector = { it.id },
							createdAtSelector = { it.createdAt }
						)
						val (commentIdByMessageId, messageIdByCommentId) = rebuildCommentMessageMaps(updatedComments)
						state.copy(
							comments = updatedComments,
							commentOrderById = orderState.orderById,
							nextCommentOrder = orderState.nextOrder,
							commentIdByMessageId = commentIdByMessageId,
							messageIdByCommentId = messageIdByCommentId,
							scrollToBottomRequestToken = currentTimeMillis()
						)
					}
				}

				is GetDataResponse.Error -> {
					logger.d(COMMENT_SEND_TAG, "Failed to create comment")
					emitCommentCountDelta(current.postId, -1)
					clearLocallyOwnedCommentId(optimisticComment.id)
					_state.update { state ->
						val restoredComments = state.comments
							.filterNot { comment -> comment.id == optimisticComment.id }
						val orderState = removeOrderForComment(
							state = CommentOrderState(
								orderById = state.commentOrderById,
								nextOrder = state.nextCommentOrder
							),
							commentId = optimisticComment.id
						)
						val orderedComments = sortCommentsByOrder(
							comments = restoredComments,
							orderById = orderState.orderById,
							idSelector = { it.id },
							createdAtSelector = { it.createdAt }
						)
						val (commentIdByMessageId, messageIdByCommentId) = rebuildCommentMessageMaps(orderedComments)
						state.copy(
							comments = orderedComments,
							commentOrderById = orderState.orderById,
							nextCommentOrder = orderState.nextOrder,
							commentIdByMessageId = commentIdByMessageId,
							messageIdByCommentId = messageIdByCommentId,
							messageFieldValue = state.messageFieldValue.ifBlank { text },
							messageFieldReply = state.messageFieldReply ?: initialReply,
						)
					}
				}
				}
			} finally {
				pendingSendKeys.remove(sendKey)
			}
		}
	}

	override fun startEditingComment(messageId: Long, currentText: String) {
		_state.update {
			it.copy(
				messageToEditId = messageId,
				messageFieldValue = currentText,
				messageFieldReply = null,
				mutationError = null
			)
		}
	}

	override fun cancelEditing() {
		_state.update {
			it.copy(
				messageToEditId = null,
				messageFieldValue = "",
				messageFieldReply = null
			)
		}
	}

	override fun editComment(messageId: Long, newText: String) {
		val updatedText = newText
		if (updatedText.isBlank()) return
		if (!updatedText.isWithinCodePointLimit(DEFAULT_CHAT_MESSAGE_MAX_LENGTH)) return

		val commentId = _state.value.commentIdByMessageId[messageId]
		if (commentId == null) {
			logger.d("CommentsViewModel.editComment", "Failed to resolve comment id for messageId=$messageId")
			return
		}
		val commentIdValue = commentId.toString()
		scope.launch {
			when (commentsRepository.updateComment(commentIdValue, updatedText)) {
				is UpdateDataResponse.Success -> {
					_state.update { state ->
						val updated = state.comments.map { comment ->
							if (comment.id == commentIdValue) {
								comment.copy(text = updatedText, updatedAt = currentTimeMillis())
							} else {
								comment
							}
						}
						val (commentIdByMessageId, messageIdByCommentId) = rebuildCommentMessageMaps(updated)
						state.copy(
							comments = updated,
							commentIdByMessageId = commentIdByMessageId,
							messageIdByCommentId = messageIdByCommentId,
							messageToEditId = null,
							messageFieldValue = "",
							messageFieldReply = null
						)
					}
				}

				is UpdateDataResponse.Failure -> {
					logger.d("CommentsViewModel.editComment", "Failed to update comment")
					_state.update { it.copy(mutationError = "Не удалось изменить комментарий") }
				}
			}
		}
	}

	override fun deleteComment(messageId: Long) {
		val comment = _state.value.comments.firstOrNull { it.id.toLongOrNull() == messageId } ?: return
		finalizePendingDelete()
		pendingDelete = comment
		pendingDeleteOrder = _state.value.commentOrderById[comment.id]

		_state.update { state ->
			val updated = state.comments.filterNot { it.id == comment.id }
			val orderState = removeOrderForComment(
				state = CommentOrderState(
					orderById = state.commentOrderById,
					nextOrder = state.nextCommentOrder
				),
				commentId = comment.id
			)
			val orderedComments = sortCommentsByOrder(
				comments = updated,
				orderById = orderState.orderById,
				idSelector = { it.id },
				createdAtSelector = { it.createdAt }
			)
			val (commentIdByMessageId, messageIdByCommentId) = rebuildCommentMessageMaps(orderedComments)
			state.copy(
				comments = orderedComments,
				commentOrderById = orderState.orderById,
				nextCommentOrder = orderState.nextOrder,
				commentIdByMessageId = commentIdByMessageId,
				messageIdByCommentId = messageIdByCommentId
			)
		}

		pendingDeleteJob?.cancel()
		pendingDeleteJob = scope.launch {
			delay(UNDO_DELETE_TIMEOUT_MS)
			val deleteResult = commentsRepository.deleteComment(comment.id)
			if (deleteResult is UpdateDataResponse.Failure) {
				restorePendingDelete()
			} else {
				emitCommentCountDelta(_state.value.postId, -1)
			}
			pendingDelete = null
			pendingDeleteOrder = null
		}
	}

	override fun undoDelete() {
		pendingDeleteJob?.cancel()
		pendingDeleteJob = null
		restorePendingDelete()
	}

	override fun jumpToComment(messageId: Long) {
		_state.update { it.copy(highlightedMessageId = messageId) }
		scope.launch {
			delay(2500)
			_state.update { state ->
				if (state.highlightedMessageId == messageId) {
					state.copy(highlightedMessageId = null)
				} else {
					state
				}
			}
		}
	}

	fun tryJumpToCommentId(commentId: CommentId): Boolean {
		val messageId = _state.value.messageIdByCommentId[commentId.value] ?: return false
		jumpToComment(messageId)
		return true
	}

	override fun requestScrollToBottom() {
		_state.update { it.copy(scrollToBottomRequestToken = currentTimeMillis()) }
	}

	override fun onVisibleMessageIdsChanged(visibleMessageIds: Set<Long>) {
		if (visibleMessageIds.isEmpty()) return
		val current = _state.value
		if (current.postId.isBlank()) return
		val readProjection = projectCommentsReadModel(
			comments = current.comments,
			selfUserId = refreshSelfUserId(),
			locallyOwnedCommentIds = locallyOwnedCommentIdsState.value,
			serverReadUpToSeq = lastQueuedReadUpToSeq,
			localReadUpToSeq = lastQueuedReadUpToSeq
		)
		val readUpToSeq = resolveMaxVisibleUnreadCursor(
			visibleMessageIds = visibleMessageIds,
			unreadMessageIds = readProjection.projection.unreadMessageIds,
			cursorByMessageId = readProjection.cursorByMessageId
		)
		if (readUpToSeq <= 0L) return
		val remainingLoadedUnread = readProjection.projection.unreadMessageIds.count { messageId ->
			(readProjection.cursorByMessageId[messageId] ?: Long.MAX_VALUE) > readUpToSeq
		}
		_state.update { state ->
			if (state.postId == current.postId) {
				state.copy(unreadCount = maxOf(remainingLoadedUnread, state.unreadCount - (readProjection.projection.unreadMessageIds.size - remainingLoadedUnread)))
			} else state
		}

		enqueueReadUpToSeq(current.postId, readUpToSeq)
	}

	fun getAuthorIdByMessageId(messageId: Long): String? {
		return _state.value.comments
			.firstOrNull { commentToMessageId(it) == messageId }
			?.author
			?.id
	}

	override fun getForeignAuthorIdByMessageId(messageId: Long): String? {
		val selfUserId = refreshSelfUserId()
		return _state.value.comments
			.firstOrNull { commentToMessageId(it) == messageId }
			?.resolveForeignAuthorId(
				selfUserId = selfUserId,
				locallyOwnedCommentIds = locallyOwnedCommentIdsState.value
			)
	}

	private fun startRealtimeSubscriptionIfNeeded(postId: String, afterSeq: Long) {
		if (postId.isBlank()) return
		if (realtimeJob?.isActive == true) return
		lastRealtimeSeq = maxOf(lastRealtimeSeq, afterSeq.coerceAtLeast(0L))
		realtimeJob = scope.launch {
			commentsRepository.subscribePostComments(
				postId = postId,
				afterSeq = lastRealtimeSeq
			).collect { event ->
				if (_state.value.postId != postId) {
					return@collect
				}
				lastRealtimeSeq = mergeRealtimeCursor(
					currentCursor = lastRealtimeSeq,
					eventSeq = event.seq,
					eventMaxCursor = event.maxSeq
				)
				applyRealtimeEvent(event)
			}
		}
	}

	private fun applyRealtimeEvent(event: CommentRealtimeEvent) {
		val decision = reduceCommentRealtimeEvent(
			state = RealtimeViewCursorState(
				readCursor = lastQueuedReadUpToSeq,
				lastHandledResyncCursor = lastHandledResyncSeq
			),
			event = event,
			isLoading = _state.value.isLoading
		)
		lastQueuedReadUpToSeq = decision.cursorDecision.nextCursorState.readCursor
		lastHandledResyncSeq = decision.cursorDecision.nextCursorState.lastHandledResyncCursor

		if (decision.cursorDecision.shouldApplyReadProjection) {
			val selfUserId = refreshSelfUserId()
			_state.update { state ->
				applyRealtimeReadUpTo(
					state = state,
					selfUserId = selfUserId,
					locallyOwnedCommentIds = locallyOwnedCommentIdsState.value,
					readUpToSeq = decision.cursorDecision.nextCursorState.readCursor
				)
			}
		}

		when (val mutation = decision.mutation) {
			is CommentTimelineMutation.Upsert -> {
				var delta = 0
				var replacedOptimistic = false
				_state.update { state ->
					val result = applyRealtimeCommentUpsert(
						state = state,
						comment = mutation.comment,
						locallyOwnedCommentIds = locallyOwnedCommentIdsState.value
					)
					delta = if (result.inserted) 1 else 0
					replacedOptimistic = result.replacedOptimistic
					result.state
				}

				if (delta != 0 && !replacedOptimistic) {
					emitCommentCountDelta(_state.value.postId, delta)
				}
			}
			is CommentTimelineMutation.Delete -> {
				clearLocallyOwnedCommentId(mutation.commentId)
				var removed = false
				val wasPendingDelete = pendingDelete?.id == mutation.commentId
				if (wasPendingDelete) {
					pendingDeleteJob?.cancel()
					pendingDeleteJob = null
					pendingDelete = null
					pendingDeleteOrder = null
				}
				_state.update { state ->
					val result = applyRealtimeCommentDelete(
						state = state,
						deletedCommentId = mutation.commentId
					)
					removed = result.removed
					result.state
				}
				if (removed || wasPendingDelete) {
					emitCommentCountDelta(_state.value.postId, -1)
				}
			}
			CommentTimelineMutation.None -> Unit
		}

		if (decision.cursorDecision.shouldHandleResync) {
			loadInitial()
		}
	}

	private fun resolveInitialTargetSearch() {
		reportInitialTargetResolution(found = false)
		initialTargetSearchState = initialTargetSearchState.copy(isResolved = true)
		_isInitialTargetResolved.value = true
	}

	private fun finalizePendingDelete() {
		val comment = pendingDelete ?: return
		pendingDeleteJob?.cancel()
		pendingDeleteJob = null
		pendingDelete = null
		pendingDeleteOrder = null
		scope.launch {
			when (commentsRepository.deleteComment(comment.id)) {
				is UpdateDataResponse.Success -> emitCommentCountDelta(_state.value.postId, -1)
				is UpdateDataResponse.Failure -> restorePendingDelete()
			}
		}
	}

	private fun enqueueReadUpToSeq(postId: String, readUpToSeq: Long) {
		if (postId.isBlank() || readUpToSeq <= 0L) return
		if (readUpToSeq <= lastQueuedReadUpToSeq) return
		pendingReadUpToSeq = maxOf(pendingReadUpToSeq ?: 0L, readUpToSeq)
		enqueuePendingReadJob?.cancel()
		enqueuePendingReadJob = scope.launch {
			delay(350L)
			flushPendingReadToQueue(postId)
		}
	}

	private suspend fun flushPendingReadToQueue(postId: String) {
		val seqToFlush = pendingReadUpToSeq ?: return
		pendingReadUpToSeq = null
		if (seqToFlush <= lastQueuedReadUpToSeq) return
		lastQueuedReadUpToSeq = seqToFlush
		commentsReadCursorStore.enqueueReadUpTo(postId = postId, readUpToSeq = seqToFlush)
	}

	private fun reportInitialTargetResolution(found: Boolean) {
		if (initialTargetResolutionLogged) return
		val startedAt = initialTargetStartedAtMs ?: return
		initialTargetResolutionLogged = true
		val latencyMs = (currentTimeMillis() - startedAt).coerceAtLeast(0L)
		if (found) {
			logger.d("CommentsMetrics.open_to_anchor_ms", latencyMs.toString())
		} else {
			logger.d("CommentsMetrics.anchor_miss_rate", "1")
			logger.d("CommentsMetrics.open_to_anchor_ms", latencyMs.toString())
		}
	}

	private fun refreshSelfUserId(): String? {
		val normalizedSelfUserId =
			normalizeCommentSelfUserId(authenticationManager.getSelfUserIdOrNull())
		if (selfUserIdState.value != normalizedSelfUserId) {
			selfUserIdState.value = normalizedSelfUserId
		}
		return normalizedSelfUserId
	}

	private fun scheduleSelfUserIdRefreshIfNeeded() {
		if (selfUserIdState.value != null || !authenticationManager.isSignedIn()) return
		if (selfUserIdRefreshJob?.isActive == true) return
		selfUserIdRefreshJob = scope.launch {
			repeat(40) {
				delay(250L)
				if (refreshSelfUserId() != null) {
					return@launch
				}
			}
		}
	}

	private fun markCommentAsLocallyOwned(commentId: String) {
		val normalizedCommentId = commentId.trim().takeIf(String::isNotEmpty) ?: return
		locallyOwnedCommentIdsState.update { existing ->
			if (existing.contains(normalizedCommentId)) existing else existing + normalizedCommentId
		}
	}

	private fun transferLocallyOwnedCommentId(fromCommentId: String, toCommentId: String) {
		val normalizedFrom = fromCommentId.trim().takeIf(String::isNotEmpty) ?: return
		val normalizedTo = toCommentId.trim().takeIf(String::isNotEmpty) ?: return
		locallyOwnedCommentIdsState.update { existing ->
			if (!existing.contains(normalizedFrom) && existing.contains(normalizedTo)) {
				existing
			} else {
				(existing - normalizedFrom) + normalizedTo
			}
		}
	}

	private fun clearLocallyOwnedCommentId(commentId: String) {
		val normalizedCommentId = commentId.trim().takeIf(String::isNotEmpty) ?: return
		locallyOwnedCommentIdsState.update { existing ->
			if (existing.contains(normalizedCommentId)) existing - normalizedCommentId else existing
		}
	}

	private fun restorePendingDelete() {
		val comment = pendingDelete ?: return
		_state.update { state ->
			val restored = (state.comments + comment).distinctBy { it.id }
			val restoredOrder = pendingDeleteOrder
			val orderById = buildMap {
				putAll(state.commentOrderById)
				if (restoredOrder != null) {
					put(comment.id, restoredOrder)
				}
			}
			val orderState = if (restoredOrder != null) {
				CommentOrderState(orderById = orderById, nextOrder = state.nextCommentOrder)
			} else {
				allocateOrderForComment(
					state = CommentOrderState(
						orderById = state.commentOrderById,
						nextOrder = state.nextCommentOrder
					),
					commentId = comment.id
				)
			}
			val orderedComments = sortCommentsByOrder(
				comments = restored,
				orderById = orderState.orderById,
				idSelector = { it.id },
				createdAtSelector = { it.createdAt }
			)
			val (commentIdByMessageId, messageIdByCommentId) = rebuildCommentMessageMaps(orderedComments)
			state.copy(
				comments = orderedComments,
				commentOrderById = orderState.orderById,
				nextCommentOrder = orderState.nextOrder,
				commentIdByMessageId = commentIdByMessageId,
				messageIdByCommentId = messageIdByCommentId
			)
		}
		pendingDelete = null
		pendingDeleteOrder = null
	}

	private fun nextOptimisticCommentId(nowMs: Long): String {
		val baseValue = nowMs.coerceAtLeast(1L) * -1000L
		nextOptimisticCommentIdValue = if (nextOptimisticCommentIdValue >= 0L) {
			baseValue
		} else {
			minOf(nextOptimisticCommentIdValue - 1L, baseValue)
		}
		return nextOptimisticCommentIdValue.toString()
	}

	override fun dispose() {
		// Persist the latest observed cursor before cancelling the screen scope.
		val postId = _state.value.postId
		val pendingRead = pendingReadUpToSeq
		if (postId.isNotBlank() && pendingRead != null && pendingRead > lastQueuedReadUpToSeq) {
			scope.launch { commentsReadCursorStore.enqueueReadUpTo(postId, pendingRead) }
		}
		val pending = pendingDelete
		if (pending != null) {
			pendingDeleteJob?.cancel()
			pendingDeleteJob = null
			pendingDelete = null
			pendingDeleteOrder = null
			CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
				commentsRepository.deleteComment(pending.id)
			}
		} else {
			pendingDeleteJob?.cancel()
			pendingDeleteJob = null
		}
		realtimeJob?.cancel()
		realtimeJob = null
		enqueuePendingReadJob?.cancel()
		enqueuePendingReadJob = null
		realtimeJob?.cancel()
		realtimeJob = null
		scope.cancel()
	}

}
