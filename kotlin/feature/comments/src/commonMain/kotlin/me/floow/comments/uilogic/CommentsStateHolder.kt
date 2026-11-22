package me.floow.comments.uilogic

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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
import me.floow.domain.realtime.RealtimeViewCursorState
import me.floow.domain.readmodel.resolveMaxVisibleUnreadCursor
import me.floow.domain.utils.currentTimeMillis
import me.floow.domain.utils.Logger
import me.floow.uikit.chat.model.ChatContextMenuAction
import me.floow.uikit.chat.model.ChatAnchorRequest
import me.floow.uikit.chat.model.ChatViewportSnapshot
import me.floow.uikit.chat.model.ChatMessage
import me.floow.uikit.chat.model.ChatMessageDeliveryStatus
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
private const val COMMENT_SEND_TAG = "CommentsViewModel.sendComment"
private const val COMMENTS_REUSE_FRESHNESS_TTL_MS = 30_000L

class CommentsStateHolder(
	private val commentsRepository: CommentsRepository,
	private val commentsReadCursorStore: CommentsReadCursorStore,
	private val authenticationManager: AuthenticationManager,
	private val logger: Logger,
	private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
	private val pendingCommentStore: PendingCommentStore? = null,
) : CommentsRouteComponent {
	override fun resolveContextMenuActions(message: ChatMessage): List<ChatContextMenuAction> {
		return message.resolveDefaultContextMenuActions()
			.filterNot { action ->
				action == ChatContextMenuAction.Pin || action == ChatContextMenuAction.Unpin
			}
	}

	private val _state = MutableStateFlow(CommentsVmState())
	private val activeMutations = mutableSetOf<String>()
	private val _isInitialTargetResolved = MutableStateFlow(true)
	private var initialTargetSearchState = InitialTargetSearchState()
	private var realtimeJob: Job? = null
	private var lastRealtimeSeq: Long = 0L
	private var lastHandledResyncSeq: Long = 0L
	private var visibleAnchor: ChatAnchorRequest? = null
	private var resyncAnchor: ChatAnchorRequest? = null
	private var retrySnapshotAnchor: CommentId? = null
	private var snapshotMutations: MutableList<Pair<Long, CommentTimelineMutation>>? = null
	private var pendingReadUpToSeq: Long? = null
	private var lastQueuedReadUpToSeq: Long = 0L
	private var enqueuePendingReadJob: Job? = null
	private var initialTargetStartedAtMs: Long? = null
	private var initialTargetResolutionLogged: Boolean = false
	private var nextOptimisticCommentIdValue: Long = 0L
	private var onCommentCountDelta: ((postId: String, delta: Int) -> Unit)? = null
	private val selfUserIdState =
		MutableStateFlow(normalizeCommentSelfUserId(authenticationManager.getSelfUserIdOrNull()))
	private val locallyOwnedCommentIdsState = MutableStateFlow<Set<String>>(emptySet())
	private var selfUserIdRefreshJob: Job? = null
	private var cachedGroupedSelfUserId: String? = null
	private var cachedGroupedLocallyOwnedCommentIds: Set<String> = emptySet()
	private var cachedGroupedCommentsRef: List<Comment>? = null
	private var cachedGroupedActiveSends: Set<String> = emptySet()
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
			cachedGroupedActiveSends != state.activeSends ||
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
					locallyOwnedCommentIds = locallyOwnedCommentIds,
					deliveryStatus = when (it.id) {
						in state.activeSends -> ChatMessageDeliveryStatus.SENDING
						in state.pendingSends -> ChatMessageDeliveryStatus.FAILED
						else -> ChatMessageDeliveryStatus.SENT
					}
				)
			}
		val postMessage = state.buildPostPreviewMessage()
		val messages = if (postMessage != null) {
			listOf(postMessage) + baseMessages
		} else {
			baseMessages
		}

		cachedGroupedActiveSends = state.activeSends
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
		val nextTimelineSessionToken = current.timelineSessionToken + 1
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
				previousCursor = if (isSamePost) it.previousCursor else null,
				failedPageIsOlder = if (isSamePost) it.failedPageIsOlder else null,
				isLoading = if (isSamePost) it.isLoading else false,
				isError = if (isSamePost) it.isError else false,
				isLoadingMore = if (isSamePost) it.isLoadingMore else false,
				pendingSends = if (isSamePost) it.pendingSends else emptyMap(),
				activeSends = if (isSamePost) it.activeSends else emptySet(),
				loadingPageIsOlder = if (isSamePost) it.loadingPageIsOlder else null,
				messageFieldValue = if (isSamePost) it.messageFieldValue else "",
				messageFieldReply = if (isSamePost) it.messageFieldReply else null,
				messageToEditId = if (isSamePost) it.messageToEditId else null,
				highlightedMessageId = if (isSamePost) it.highlightedMessageId else null,
				anchorRequest = if (isSamePost) it.anchorRequest else null,
				scrollToBottomRequestToken = if (isSamePost) it.scrollToBottomRequestToken else 0L,
				lastSuccessfulLoadAt = if (isSamePost) it.lastSuccessfulLoadAt else 0L,
				timelineSessionToken = if (isSamePost) it.timelineSessionToken else nextTimelineSessionToken
			)
		}
		if (!isSamePost) {
			realtimeJob?.cancel()
			realtimeJob = null
			lastRealtimeSeq = 0L
			lastHandledResyncSeq = 0L
			visibleAnchor = null
			resyncAnchor = null
			retrySnapshotAnchor = null
			snapshotMutations = null
			pendingReadUpToSeq = null
			lastQueuedReadUpToSeq = 0L
			enqueuePendingReadJob?.cancel()
			enqueuePendingReadJob = null
			locallyOwnedCommentIdsState.value = emptySet()
			resetGroupedMessagesCache()
			scope.launch {
				val localRead = commentsReadCursorStore.getLocalLastReadSeq(postId)
				if (_state.value.postId == postId) {
					lastQueuedReadUpToSeq = maxOf(lastQueuedReadUpToSeq, localRead)
				}
				restorePendingSends(postId, nextTimelineSessionToken)
			}
		}
		if (isSamePost) return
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
		if (current.isLoading || current.isLoadingMore) return
		val requestedAnchor = retrySnapshotAnchor ?: anchorCommentId
		val anchorWindow = resolveAnchorWindow(requestedAnchor)
		val mutations = mutableListOf<Pair<Long, CommentTimelineMutation>>()
		snapshotMutations = mutations

		_state.update { it.copy(isLoading = true, isError = false) }
		scope.launch {
			try {
			when (
				val result = if (requestedAnchor != null) {
					val contextResult = commentsRepository.getCommentsContext(
						postId = current.postId,
						targetCommentId = requestedAnchor.value,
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
							anchorCommentId = requestedAnchor.value,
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
					if (_state.value.timelineSessionToken != current.timelineSessionToken) return@launch
					lastQueuedReadUpToSeq = maxOf(lastQueuedReadUpToSeq, result.data.lastReadSeq)
					lastRealtimeSeq = maxOf(lastRealtimeSeq, result.data.realtimeSeq)
					val acceptedKeys = result.data.items.mapNotNullTo(mutableSetOf()) { it.clientCommentId }
					val acceptedPending = _state.value.pendingSends.filterValues { it.clientId in acceptedKeys }
					val localRows = _state.value.comments.filter { it.id in _state.value.pendingSends && it.id !in acceptedPending }
					val snapshot = result.data.items + localRows
					val orderState = createInitialCommentOrder(snapshot.map { it.id })
					val orderedComments = sortCommentsByOrder(
						comments = snapshot,
						orderById = orderState.orderById,
						idSelector = { it.id },
						createdAtSelector = { it.createdAt }
					)
					val (commentIdByMessageId, messageIdByCommentId) = rebuildCommentMessageMaps(orderedComments)
					val restore = resyncAnchor?.takeIf { it.messageId in commentIdByMessageId }
					_state.update {
						if (it.timelineSessionToken != current.timelineSessionToken) return@update it
						it.copy(
							isLoading = false,
							isError = false,
							anchorRequest = restore,
							unreadCount = result.data.unreadCount.coerceAtLeast(0),
							comments = orderedComments,
							pendingSends = it.pendingSends - acceptedPending.keys,
							activeSends = it.activeSends - acceptedPending.keys,
							commentOrderById = orderState.orderById,
							nextCommentOrder = orderState.nextOrder,
							commentIdByMessageId = commentIdByMessageId,
							messageIdByCommentId = messageIdByCommentId,
							nextCursor = result.data.nextCursor,
								previousCursor = result.data.prevCursor,
							lastSuccessfulLoadAt = currentTimeMillis(),
							failedPageIsOlder = null,
						).let { loaded ->
							mutations.fold(loaded) { window, (seq, mutation) ->
								if (seq <= result.data.realtimeSeq) window else when (mutation) {
									is CommentTimelineMutation.Upsert -> applyRealtimeCommentUpsert(window, mutation.comment).state
									is CommentTimelineMutation.Delete -> applyRealtimeCommentDelete(window, mutation.commentId).state
									CommentTimelineMutation.None -> window
								}
							}
						}
					}
					retrySnapshotAnchor = null
					resyncAnchor = null
					if (_state.value.postId != current.postId) return@launch
					refreshSelfUserId()
					scheduleSelfUserIdRefreshIfNeeded()
					startRealtimeSubscriptionIfNeeded(
						postId = current.postId,
						afterSeq = lastRealtimeSeq
					)
					refreshSelfUserId()?.let { account ->
						for (sent in acceptedPending.values) pendingCommentStore?.remove(account, current.postId, sent.clientId)
					}
				}

				is GetDataResponse.Error -> {
					if (_state.value.timelineSessionToken != current.timelineSessionToken) return@launch
					logger.d("CommentsViewModel.loadInitial", "Failed to load comments")
					retrySnapshotAnchor = requestedAnchor
					_state.update { if (it.timelineSessionToken == current.timelineSessionToken) it.copy(isLoading = false, isError = true) else it }
				}
			}
			} catch (cancelled: kotlinx.coroutines.CancellationException) {
				throw cancelled
			} catch (error: Exception) {
				logger.d("CommentsViewModel.loadInitial", "Failed to load comments: ${error.message}")
				if (_state.value.timelineSessionToken == current.timelineSessionToken) {
					retrySnapshotAnchor = requestedAnchor
					_state.update { it.copy(isLoading = false, isError = true) }
				}
			} finally {
				if (snapshotMutations === mutations) snapshotMutations = null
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

	override fun loadMore() = loadPage(older = false)

	override fun loadPrevious() = loadPage(older = true)

	private fun loadPage(older: Boolean) {
		val current = _state.value
		val cursor = (if (older) current.previousCursor else current.nextCursor)
			?.takeIf(String::isNotBlank) ?: return
		if (current.postId.isBlank() || current.isLoading ||
			!TimelinePagingPolicy.canRequest(current.isLoadingMore, true)) return

		_state.update { it.copy(isLoadingMore = true, failedPageIsOlder = null, loadingPageIsOlder = older) }
		scope.launch {
			try {
				val result = if (older) commentsRepository.getCommentsBefore(current.postId, cursor, COMMENTS_PAGE_SIZE)
				else commentsRepository.getComments(current.postId, cursor, COMMENTS_PAGE_SIZE)
				if (result is GetDataResponse.Success) {
					val page = result.data
					_state.update { state ->
						if (state.timelineSessionToken != current.timelineSessionToken) return@update state
						val existing = sortCommentsByOrder(state.comments, state.commentOrderById, { it.id }, { it.createdAt })
						val existingById = existing.associateBy { it.id }
						// The existing window may already contain a newer version from the socket.
						val merged = if (older) mergeCommentsById(page.items, existing)
						else mergeCommentsById(existing, page.items.map { item ->
							existingById[item.id]?.takeIf { it.updatedAt >= item.updatedAt } ?: item
						})
						val order = createInitialCommentOrder(merged.map { it.id })
						val (ids, messageIds) = rebuildCommentMessageMaps(merged)
						state.copy(
							comments = merged,
							commentOrderById = order.orderById,
							nextCommentOrder = order.nextOrder,
							commentIdByMessageId = ids,
							messageIdByCommentId = messageIds,
							previousCursor = if (older) TimelinePagingPolicy.advanceCursor(cursor, page.prevCursor) else state.previousCursor,
							nextCursor = if (older) state.nextCursor else TimelinePagingPolicy.advanceCursor(cursor, page.nextCursor),
							isLoadingMore = false,
							loadingPageIsOlder = null,
							lastSuccessfulLoadAt = currentTimeMillis()
						)
					}
				} else {
					failPage(current, older)
				}
			} catch (cancelled: kotlinx.coroutines.CancellationException) {
				throw cancelled
			} catch (error: Exception) {
				logger.d("CommentsStateHolder.loadPage", "Failed to load comments: ${error.message}")
				failPage(current, older)
			}
		}
	}

	private fun failPage(current: CommentsVmState, older: Boolean) {
		_state.update { state ->
			if (state.timelineSessionToken != current.timelineSessionToken) state
			else state.copy(isLoadingMore = false, failedPageIsOlder = older, loadingPageIsOlder = null)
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
		val text = current.messageFieldValue.trim()
		if (current.postId.isBlank() || text.isBlank() || !text.isWithinCodePointLimit(DEFAULT_CHAT_MESSAGE_MAX_LENGTH)) return
		val account = refreshSelfUserId() ?: if (pendingCommentStore != null) return else ""
		val now = currentTimeMillis()
		val reply = current.messageFieldReply
		val pending = PendingComment(
			id = nextOptimisticCommentId(now).toLong(),
			clientId = "comment-${kotlin.random.Random.nextLong().toULong().toString(16)}-${kotlin.random.Random.nextLong().toULong().toString(16)}",
			text = text,
			replyToId = reply?.replyId?.let { current.commentIdByMessageId[it] },
			replyText = reply?.replyId?.let { id -> current.comments.firstOrNull { it.id == id.toString() }?.text },
			createdAt = now,
		)
		_state.update {
			it.withPendingSend(pending, account, sending = true).copy(
				messageFieldValue = "", messageFieldReply = null, scrollToBottomRequestToken = now,
			)
		}
		sendPending(current, account, pending)
	}

	override fun retrySend(message: ChatMessage) {
		val current = _state.value
		val id = message.id.toString()
		val pending = current.pendingSends[id] ?: return
		val account = refreshSelfUserId() ?: return
		if (id in current.activeSends) return
		_state.update { it.copy(activeSends = it.activeSends + id) }
		sendPending(current, account, pending)
	}

	private suspend fun restorePendingSends(postId: String, session: Long) {
		val account = refreshSelfUserId() ?: return
		val items = pendingCommentStore?.load(account, postId).orEmpty()
		if (account != refreshSelfUserId()) return
		if (_state.value.timelineSessionToken != session) return
		val accepted = items.filter { item -> _state.value.comments.any { it.clientCommentId == item.clientId } }
		_state.update { state ->
			if (state.timelineSessionToken != session) state else items.fold(state) { window, item ->
				val known = window.pendingSends.values.any { it.clientId == item.clientId }
				val accepted = window.comments.any { it.clientCommentId == item.clientId }
				if (known || accepted) window else window.withPendingSend(item, account, sending = false)
			}
		}
		for (item in accepted) pendingCommentStore?.remove(account, postId, item.clientId)
	}

	private fun sendPending(window: CommentsVmState, account: String, pending: PendingComment) {
		val id = pending.id.toString()
		scope.launch(start = CoroutineStart.UNDISPATCHED) {
			try {
				kotlinx.coroutines.withContext(NonCancellable) {
					pendingCommentStore?.save(account, window.postId, pending)
				}
				if (account.isNotEmpty() && refreshSelfUserId() != account) return@launch
				when (val result = commentsRepository.createCommentWithClientId(window.postId, pending.text, pending.replyToId, pending.clientId)) {
					is GetDataResponse.Success -> {
						if (_state.value.timelineSessionToken == window.timelineSessionToken) {
							acceptSentComment(result.data.copy(clientCommentId = pending.clientId))
						}
						pendingCommentStore?.remove(account, window.postId, pending.clientId)
					}
					is GetDataResponse.Error -> logger.d(COMMENT_SEND_TAG, "Failed to create comment")
				}
			} catch (cancelled: CancellationException) {
				throw cancelled
			} catch (error: Exception) {
				logger.d(COMMENT_SEND_TAG, "Could not deliver queued comment: ${error.message}")
			} finally {
				_state.update {
					if (it.timelineSessionToken != window.timelineSessionToken) it else it.copy(activeSends = it.activeSends - id)
				}
			}
		}
	}

	private fun acceptSentComment(comment: Comment) {
		var inserted = false
		_state.update {
			val result = applyRealtimeCommentUpsert(it, comment)
			inserted = result.inserted || result.replacedOptimistic
			result.state
		}
		if (inserted) emitCommentCountDelta(comment.postId, 1)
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
		val session = _state.value.timelineSessionToken
		if (!activeMutations.add(commentIdValue)) return
		scope.launch {
			try {
			when (commentsRepository.updateComment(commentIdValue, updatedText)) {
				is UpdateDataResponse.Success -> {
					_state.update { state ->
						if (state.timelineSessionToken != session) return@update state
						val sameDraft = state.messageToEditId == messageId && state.messageFieldValue == newText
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
							messageToEditId = if (sameDraft) null else state.messageToEditId,
							messageFieldValue = if (sameDraft) "" else state.messageFieldValue,
							mutationError = if (sameDraft) null else state.mutationError
						)
					}
				}

				is UpdateDataResponse.Failure -> {
					logger.d("CommentsViewModel.editComment", "Failed to update comment")
					_state.update {
						if (it.timelineSessionToken == session && it.messageToEditId == messageId)
							it.copy(mutationError = "Не удалось изменить комментарий")
						else it
					}
				}
			}
			} catch (cancelled: CancellationException) {
				throw cancelled
			} catch (error: Exception) {
				showMutationError(session, "Не удалось изменить комментарий")
			} finally {
				activeMutations.remove(commentIdValue)
			}
		}
	}

	override fun deleteComment(messageId: Long) {
		val window = _state.value
		val id = window.commentIdByMessageId[messageId]?.toString() ?: return
		if (!activeMutations.add(id)) return
		scope.launch {
			try {
				when (commentsRepository.deleteComment(id)) {
					is UpdateDataResponse.Success -> applyDeletedComment(id, window.timelineSessionToken)
					is UpdateDataResponse.Failure -> showMutationError(window.timelineSessionToken, "Не удалось удалить комментарий")
				}
			} catch (cancelled: CancellationException) {
				throw cancelled
			} catch (error: Exception) {
				showMutationError(window.timelineSessionToken, "Не удалось удалить комментарий")
			} finally {
				activeMutations.remove(id)
			}
		}
	}

	private fun showMutationError(session: Long, message: String) {
		_state.update { if (it.timelineSessionToken == session) it.copy(mutationError = message) else it }
	}

	private fun applyDeletedComment(id: String, session: Long) {
		var removed = false
		_state.update {
			if (it.timelineSessionToken != session) return@update it
			val result = applyRealtimeCommentDelete(it, id)
			removed = result.removed
			result.state
		}
		if (removed) emitCommentCountDelta(_state.value.postId, -1)
	}

	override fun jumpToComment(messageId: Long) {
		if (messageId > 0 && !_state.value.commentIdByMessageId.containsKey(messageId)) {
			startInitialLoad(CommentId(messageId), null)
			return
		}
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

	override fun onViewportSnapshotChanged(snapshot: ChatViewportSnapshot) {
		val id = snapshot.firstVisibleMessageId
		if (id != null && id in _state.value.commentIdByMessageId) {
			visibleAnchor = ChatAnchorRequest(id, initialOffsetPx = snapshot.firstVisibleOffsetPx, keepAnchored = true)
		}
		onVisibleMessageIdsChanged(snapshot.readableIncomingIds)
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
			localReadUpToSeq = maxOf(lastQueuedReadUpToSeq, pendingReadUpToSeq ?: 0L)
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
				applyRealtimeEvent(event)
				if (event !is CommentRealtimeEvent.Hello && event !is CommentRealtimeEvent.ResyncRequired) {
					lastRealtimeSeq = maxOf(lastRealtimeSeq, event.seq)
				}
			}
		}
	}

	private suspend fun applyRealtimeEvent(event: CommentRealtimeEvent) {
		val decision = reduceCommentRealtimeEvent(
			state = RealtimeViewCursorState(
				readCursor = lastQueuedReadUpToSeq,
				lastHandledResyncCursor = lastHandledResyncSeq
			),
			event = event,
			isLoading = _state.value.isLoading || _state.value.isLoadingMore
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

		if (decision.mutation != CommentTimelineMutation.None) snapshotMutations?.add(event.seq to decision.mutation)
		when (val mutation = decision.mutation) {
			is CommentTimelineMutation.Upsert -> {
				acceptSentComment(mutation.comment)
				val account = refreshSelfUserId()
				val clientId = mutation.comment.clientCommentId
				if (clientId != null && account == mutation.comment.author.id) {
					pendingCommentStore?.remove(account, mutation.comment.postId, clientId)
				}
			}
			is CommentTimelineMutation.Delete -> applyDeletedComment(mutation.commentId, _state.value.timelineSessionToken)
			CommentTimelineMutation.None -> Unit
		}

		if (decision.cursorDecision.shouldHandleResync) {
			resyncAnchor = visibleAnchor?.copy(requestToken = currentTimeMillis())
			val anchor = resyncAnchor?.messageId?.let(_state.value.commentIdByMessageId::get)
			loadInitial(anchor?.let(::CommentId))
		}
	}

	private fun resolveInitialTargetSearch() {
		reportInitialTargetResolution(found = false)
		initialTargetSearchState = initialTargetSearchState.copy(isResolved = true)
		_isInitialTargetResolved.value = true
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
			scope.launch(NonCancellable, start = CoroutineStart.UNDISPATCHED) {
				commentsReadCursorStore.enqueueReadUpTo(postId, pendingRead)
			}
		}
		scope.cancel()
	}

}
