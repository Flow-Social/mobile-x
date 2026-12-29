package me.floow.comments.uilogic

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.auth.models.AuthState
import me.floow.domain.auth.models.PendingRegistrationInitialData
import me.floow.domain.data.GetDataResponse
import me.floow.domain.data.UpdateDataResponse
import me.floow.domain.data.repos.CommentsReadCursorStore
import me.floow.domain.data.repos.CommentsRepository
import me.floow.domain.models.Comment
import me.floow.domain.models.CommentAuthor
import me.floow.domain.models.CommentReply
import me.floow.domain.models.CommentRealtimeEvent
import me.floow.domain.models.CommentsPage
import me.floow.domain.utils.Logger
import me.floow.uikit.chat.model.ChatContextMenuAction
import me.floow.uikit.chat.model.ChatMessageDeliveryStatus
import me.floow.uikit.chat.model.ChatScreenUiState
import me.floow.uikit.chat.model.ChatViewportSnapshot
import me.floow.uikit.chat.model.PrimaryInMessage
import me.floow.uikit.chat.model.PrimaryOutMessage
import me.floow.uikit.chat.model.ReplyInMessage
import me.floow.uikit.chat.model.ReplyOutMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentsOwnershipTest {

	@Test
	fun `opening and closing the same discussion never leaves a subscriber behind`(): Unit = runBlocking {
		val events = kotlinx.coroutines.flow.MutableSharedFlow<CommentRealtimeEvent>()
		val checkpoints = mutableListOf<Long>()
		val repo = object : CommentsRepository by TestCommentsRepository(listOf(comment("41", "peer", "Before"))) {
			override fun subscribePostComments(postId: String, afterSeq: Long, replayLimit: Int) = events.also {
				checkpoints += afterSeq
			}
		}
		repeat(3) { visit ->
			val holder = CommentsStateHolder(
				commentsRepository = repo,
				commentsReadCursorStore = TestCommentsReadCursorStore(),
				authenticationManager = TestAuthenticationManager(signedIn = true, selfUserId = "self"),
				logger = TestLogger(),
				scope = CoroutineScope(coroutineContext + SupervisorJob()),
			)
			fun open(title: String) {
				holder.setInitialData(
					postId = "10", postAuthorId = "peer", postAuthorName = "Author",
					postAuthorAvatarUrl = null, postAuthorUsername = null, postImageUrls = emptyList(),
					postImageVariants = emptyList(), postDescription = null, postCreatedAt = 0L,
					postLikesCount = 0, defaultTitle = title,
				)
				holder.startInitialLoad(null, null)
			}
			try {
				open("Comments")
				withTimeout(3_000) { events.subscriptionCount.first { it == 1 } }
				open("Discussion")
				val updated = "Updated on visit $visit"
				val seq = (visit + 1).toLong()
				events.emit(CommentRealtimeEvent.CommentUpdated(
					"10", null, comment("41", "peer", updated).copy(updatedAt = seq + 1),
					seq, 0, 0, null, seq,
				))
				withTimeout(3_000) {
					holder.state.first { state ->
						state is ChatScreenUiState.HasData &&
							state.messages.any { group -> group.messages.any { it.messageText == updated } }
					}
				}
				assertEquals(1, events.subscriptionCount.value)
				holder.setScreenVisible(false)
				withTimeout(3_000) { events.subscriptionCount.first { it == 0 } }
				holder.setScreenVisible(true)
				withTimeout(3_000) { events.subscriptionCount.first { it == 1 } }
				assertEquals(seq, checkpoints.last())
			} finally {
				holder.dispose()
			}
			withTimeout(3_000) { events.subscriptionCount.first { it == 0 } }
		}
	}

	@Test
	fun `failed delete can be retried independently and replaces the surviving quote`(): Unit = runBlocking {
		val first = comment("41", "self", "First")
		val second = comment("42", "self", "Second")
		val reply = comment("43", "self", "Reply", replyTo = first)
		val firstAttempt = CompletableDeferred<UpdateDataResponse>()
		val requests = kotlinx.coroutines.channels.Channel<String>(3)
		var attempts = 0
		val repo = object : CommentsRepository by TestCommentsRepository(listOf(first, second, reply)) {
			override suspend fun deleteComment(commentId: String): UpdateDataResponse {
				requests.send(commentId)
				return if (commentId == first.id && attempts++ == 0) firstAttempt.await()
				else UpdateDataResponse.Success()
			}
		}
		val holder = CommentsStateHolder(
			commentsRepository = repo,
			commentsReadCursorStore = TestCommentsReadCursorStore(),
			authenticationManager = TestAuthenticationManager(signedIn = true, selfUserId = "self"),
			logger = TestLogger(),
			scope = CoroutineScope(coroutineContext + SupervisorJob()),
		)
		try {
			holder.setInitialData(
				postId = "post_1", postAuthorId = "peer", postAuthorName = "Author",
				postAuthorAvatarUrl = null, postAuthorUsername = null, postImageUrls = emptyList(),
				postImageVariants = emptyList(), postDescription = null, postCreatedAt = 0L,
				postLikesCount = 0, defaultTitle = "Comments",
			)
			holder.loadInitial(null)
			suspend fun awaitIds(ids: Set<Long>) = withTimeout(3_000) {
				holder.state.first { state ->
					state is ChatScreenUiState.HasData &&
						state.messages.flatMap { it.messages }.map { it.id }.toSet() == ids
				}
			}
			awaitIds(setOf(41L, 42L, 43L))
			holder.deleteComment(41)
			holder.deleteComment(41)
			holder.deleteComment(42)
			assertEquals(listOf("41", "42"), withTimeout(3_000) { List(2) { requests.receive() } })
			awaitIds(setOf(41L, 43L))
			firstAttempt.complete(UpdateDataResponse.Failure(message = "offline"))
			withTimeout(3_000) {
				holder.state.first { (it as? ChatScreenUiState.HasData)?.mutationError != null }
			}
			assertEquals(setOf(41L, 43L), renderedMessages(holder).map { it.id }.toSet())
			holder.deleteComment(41)
			assertEquals("41", withTimeout(3_000) { requests.receive() })
			awaitIds(setOf(43L))
			val surviving = renderedMessages(holder).single() as ReplyOutMessage
			assertEquals(41L, surviving.replyMessageId)
			assertEquals("Комментарий удалён", surviving.replyMessageText)
		} finally {
			holder.dispose()
		}
	}

	@Test
	fun `failed resync keeps visible rows and retries the same window`(): Unit = runBlocking {
		val current = comment("41", "peer", "visible")
		val events = kotlinx.coroutines.flow.MutableSharedFlow<CommentRealtimeEvent>()
		val anchors = kotlinx.coroutines.channels.Channel<Long>(3)
		val sendResult = CompletableDeferred<GetDataResponse<Comment>>()
		val repo = object : CommentsRepository by DeferredCreateCommentsRepository(listOf(current), sendResult) {
			var fail = true
			override fun subscribePostComments(postId: String, afterSeq: Long, replayLimit: Int) = events
			override suspend fun getCommentsContext(
				postId: String, targetCommentId: Long, anchorBefore: Int?, anchorAfter: Int?
			): GetDataResponse<CommentsPage> {
				anchors.send(targetCommentId)
				if (fail) error("offline")
				return GetDataResponse.Success(CommentsPage(items = listOf(current), realtimeSeq = 20))
			}
		}
		val holder = CommentsStateHolder(
			commentsRepository = repo,
			commentsReadCursorStore = TestCommentsReadCursorStore(),
			authenticationManager = TestAuthenticationManager(signedIn = true, selfUserId = "self"),
			logger = TestLogger(),
			scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
		)
		try {
			holder.setInitialData(
				postId = "10", postAuthorId = "peer", postAuthorName = "Author",
				postAuthorAvatarUrl = null, postAuthorUsername = null, postImageUrls = emptyList(),
				postImageVariants = emptyList(), postDescription = null, postCreatedAt = 0L,
				postLikesCount = 0, defaultTitle = "Comments",
			)
			holder.loadInitial(null)
			withTimeout(3_000) { events.subscriptionCount.first { it == 1 } }
			holder.onViewportSnapshotChanged(ChatViewportSnapshot(setOf(41L), 41L, 57, 1, 57, null, false))
			holder.updateMessageInputField("unsent")
			holder.sendComment()
			events.emit(CommentRealtimeEvent.ResyncRequired("10", null, 20, 0, 0, null, 20))
			assertEquals(41L, withTimeout(3_000) { anchors.receive() })
			withTimeout(3_000) {
				holder.state.first { (it as? ChatScreenUiState.HasData)?.initialContentLoadFailed == true }
			}
			assertTrue(renderedMessages(holder).any { it.messageText == "visible" })
			assertTrue(renderedMessages(holder).any { it.messageText == "unsent" })
			repo.fail = false
			holder.loadInitial(null)
			assertEquals(41L, withTimeout(3_000) { anchors.receive() })
			val restored = withTimeout(3_000) {
				holder.state.first { (it as? ChatScreenUiState.HasData)?.anchorRequest != null }
			} as ChatScreenUiState.HasData
			assertEquals(57, restored.anchorRequest?.initialOffsetPx)
			assertTrue(renderedMessages(holder).any { it.messageText == "unsent" })
		} finally {
			holder.dispose()
		}
	}

	@Test
	fun `reopening restores the failed comment and retries its original operation`(): Unit = runBlocking {
		val saved = MutableStateFlow<PendingComment?>(null)
		val store = object : PendingCommentStore {
			override suspend fun load(accountId: String, postId: String) = listOfNotNull(saved.value)
			override suspend fun save(accountId: String, postId: String, comment: PendingComment) {
				saved.value = comment
			}
			override suspend fun remove(accountId: String, postId: String, clientId: String) {
				if (saved.value?.clientId == clientId) saved.value = null
			}
		}
		val requests = kotlinx.coroutines.channels.Channel<String>(2)
		val repo = object : CommentsRepository by TestCommentsRepository(emptyList()) {
			var offline = true
			override suspend fun createCommentWithClientId(
				postId: String, text: String, replyToId: Long?, clientCommentId: String
			): GetDataResponse<Comment> {
				requests.send(clientCommentId)
				if (offline) error("offline")
				return GetDataResponse.Success(comment("99", "self", text))
			}
		}
		fun open(): CommentsStateHolder = CommentsStateHolder(
			commentsRepository = repo,
			commentsReadCursorStore = TestCommentsReadCursorStore(),
			authenticationManager = TestAuthenticationManager(signedIn = true, selfUserId = "self"),
			logger = TestLogger(),
			scope = CoroutineScope(coroutineContext + SupervisorJob()),
			pendingCommentStore = store,
		).apply {
			setInitialData(
				postId = "10", postAuthorId = "author", postAuthorName = "Author",
				postAuthorAvatarUrl = null, postAuthorUsername = null, postImageUrls = emptyList(),
				postImageVariants = emptyList(), postDescription = null, postCreatedAt = 0L,
				postLikesCount = 0, defaultTitle = "Comments",
			)
			loadInitial(null)
		}
		val first = open()
		first.updateMessageInputField("Same operation")
		first.sendComment()
		val clientId = withTimeout(3_000) { requests.receive() }
		assertEquals(clientId, saved.value?.clientId)
		first.dispose()

		val reopened = open()
		try {
			val restored = withTimeout(3_000) {
				reopened.state.first { state ->
					(state as? ChatScreenUiState.HasData)?.messages?.any { group ->
						group.messages.any { it.deliveryStatus == ChatMessageDeliveryStatus.FAILED }
					} == true
				}
			}
			assertTrue(restored is ChatScreenUiState.HasData)
			val failed = renderedMessages(reopened).single { it.deliveryStatus == ChatMessageDeliveryStatus.FAILED }
			assertEquals("Same operation", failed.messageText)
			repo.offline = false
			reopened.retrySend(failed)
			assertEquals(clientId, withTimeout(3_000) { requests.receive() })
			withTimeout(3_000) { saved.first { it == null } }
		} finally {
			reopened.dispose()
		}
	}

	@Test
	fun `late response does not replace comments of another post`() = runBlocking {
		val gate = CompletableDeferred<Unit>()
		val holder = CommentsStateHolder(
			commentsRepository = TestCommentsRepository(listOf(comment(id = "1", authorId = "self")), delayedPost = "old", gate = gate),
			commentsReadCursorStore = TestCommentsReadCursorStore(),
			authenticationManager = TestAuthenticationManager(signedIn = true, selfUserId = "self"),
			logger = TestLogger(), scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
		)
		fun select(id: String) = holder.setInitialData(
			postId = id, postAuthorId = "author", postAuthorName = "Author $id",
			postAuthorAvatarUrl = null, postAuthorUsername = null, postImageUrls = emptyList(),
			postImageVariants = emptyList(), postDescription = null, postCreatedAt = 0L,
			postLikesCount = 0, defaultTitle = "Comments",
		)
		select("old")
		holder.loadInitial(null)
		delay(50)
		select("new")
		gate.complete(Unit)
		delay(150)
		assertTrue(holder.state.value !is ChatScreenUiState.HasData)
		holder.dispose()
	}

	@Test
	fun `unexpected request failure ends comments loading`() = runBlocking {
		val holder = CommentsStateHolder(
			commentsRepository = TestCommentsRepository(emptyList(), shouldThrow = true),
			commentsReadCursorStore = TestCommentsReadCursorStore(),
			authenticationManager = TestAuthenticationManager(signedIn = true, selfUserId = "self"),
			logger = TestLogger(),
			scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
		)
		holder.setInitialData(
			postId = "post_error", postAuthorId = "author", postAuthorName = "Author",
			postAuthorAvatarUrl = null, postAuthorUsername = null, postImageUrls = emptyList(),
			postImageVariants = emptyList(), postDescription = null, postCreatedAt = 0L,
			postLikesCount = 0, defaultTitle = "Comments",
		)
		holder.loadInitial(null)
		withTimeout(2_000L) { holder.state.first { it is ChatScreenUiState.Error } }
		holder.dispose()
	}

	@Test
	fun `loaded comments flip to mine after self user id restore`() = runBlocking {
		val authManager = TestAuthenticationManager(
			signedIn = true,
			selfUserId = null
		)
		val stateHolder = CommentsStateHolder(
			commentsRepository = TestCommentsRepository(
				initialComments = listOf(comment(id = "1", authorId = "self"))
			),
			commentsReadCursorStore = TestCommentsReadCursorStore(),
			authenticationManager = authManager,
			logger = TestLogger(),
			scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
		)

		stateHolder.setInitialData(
			postId = "post_1",
			postAuthorId = "author_1",
			postAuthorName = "Author",
			postAuthorAvatarUrl = null,
			postAuthorUsername = null,
			postImageUrls = emptyList(),
			postImageVariants = emptyList(),
			postDescription = null,
			postCreatedAt = 0L,
			postLikesCount = 0,
			defaultTitle = "Comments"
		)
		stateHolder.loadInitial(anchorCommentId = null)
		delay(150L)

		assertTrue(firstRenderedMessage(stateHolder) is PrimaryInMessage)

		authManager.saveSelfUserId("self")
		delay(350L)

		assertTrue(firstRenderedMessage(stateHolder) is PrimaryOutMessage)
		stateHolder.dispose()
	}

	@Test
	fun `locally owned optimistic comments stay outgoing without fake self id`() {
		val optimisticComment = buildOptimisticComment(
			state = CommentsVmState(postId = "post_1"),
			selfUserId = null,
			temporaryCommentId = "temp_1",
			text = "Hello",
			replyToId = null,
			createdAt = 42L
		)

		assertEquals("", optimisticComment.author.id)
		assertTrue(
			optimisticComment.toChatMessage(
				selfUserId = null,
				messageIdByCommentId = emptyMap(),
				locallyOwnedCommentIds = setOf(optimisticComment.id)
			) is PrimaryOutMessage
		)
		assertNull(
			optimisticComment.resolveForeignAuthorId(
				selfUserId = null,
				locallyOwnedCommentIds = setOf(optimisticComment.id)
			)
		)
	}

	@Test
	fun `optimistic comments use a separate id namespace from server reply targets`() = runBlocking {
		val targetComment = comment(
			id = "1700000000000",
			authorId = "author_1",
			text = "Target"
		)
		val replyComment = comment(
			id = "1700000000001",
			authorId = "author_2",
			text = "Reply",
			replyTo = targetComment
		)
		val createDeferred = CompletableDeferred<GetDataResponse<Comment>>()
		val stateHolder = CommentsStateHolder(
			commentsRepository = DeferredCreateCommentsRepository(
				initialComments = listOf(targetComment, replyComment),
				createDeferred = createDeferred
			),
			commentsReadCursorStore = TestCommentsReadCursorStore(),
			authenticationManager = TestAuthenticationManager(
				signedIn = true,
				selfUserId = "self"
			),
			logger = TestLogger(),
			scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
		)

		stateHolder.setInitialData(
			postId = "post_1",
			postAuthorId = "author_1",
			postAuthorName = "Author",
			postAuthorAvatarUrl = null,
			postAuthorUsername = null,
			postImageUrls = emptyList(),
			postImageVariants = emptyList(),
			postDescription = null,
			postCreatedAt = 0L,
			postLikesCount = 0,
			defaultTitle = "Comments"
		)
		stateHolder.loadInitial(anchorCommentId = null)
		delay(150L)
		stateHolder.updateMessageInputField("Mine")
		stateHolder.sendComment()
		delay(150L)

		val renderedMessages = renderedMessages(stateHolder)
		val optimisticMessage = renderedMessages
			.filterIsInstance<PrimaryOutMessage>()
			.first { it.messageText == "Mine" }
		val replyMessage = renderedMessages
			.filterIsInstance<ReplyInMessage>()
			.first { it.messageText == "Reply" }

		assertTrue(optimisticMessage.id < 0L)
		assertFalse(renderedMessages.map { it.id }.groupingBy { it }.eachCount().values.any { it > 1 })
		assertEquals(targetComment.id.toLong(), replyMessage.replyMessageId)

		createDeferred.complete(GetDataResponse.Success(comment(id = "3", authorId = "self", text = "Mine")))
		delay(150L)
		stateHolder.dispose()
	}

	@Test
	fun `comments context menu excludes pin actions and keeps owner actions`() {
		val stateHolder = CommentsStateHolder(
			commentsRepository = TestCommentsRepository(initialComments = emptyList()),
			commentsReadCursorStore = TestCommentsReadCursorStore(),
			authenticationManager = TestAuthenticationManager(
				signedIn = true,
				selfUserId = "self"
			),
			logger = TestLogger(),
			scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
		)

		val ownActions = stateHolder.resolveContextMenuActions(
			PrimaryOutMessage(
				id = 1L,
				messageText = "hello",
				createdAtMillis = 1L
			)
		)
		val foreignActions = stateHolder.resolveContextMenuActions(
			PrimaryInMessage(
				id = 2L,
				messageText = "hello",
				createdAtMillis = 1L
			)
		)

		assertFalse(ChatContextMenuAction.Pin in ownActions)
		assertFalse(ChatContextMenuAction.Unpin in ownActions)
		assertTrue(ChatContextMenuAction.Edit in ownActions)
		assertTrue(ChatContextMenuAction.Delete in ownActions)
		assertFalse(ChatContextMenuAction.Pin in foreignActions)
		assertFalse(ChatContextMenuAction.Unpin in foreignActions)
		assertFalse(ChatContextMenuAction.Edit in foreignActions)
		assertFalse(ChatContextMenuAction.Delete in foreignActions)

		stateHolder.dispose()
	}

	@Test
	fun `edit uses the server id and preserves a draft typed during the request`() = runBlocking {
		val repository = RecordingCommentsRepository(
			initialComments = listOf(comment(id = "1700000000000", authorId = "self", text = "Before"))
		)
		val stateHolder = CommentsStateHolder(
			commentsRepository = repository,
			commentsReadCursorStore = TestCommentsReadCursorStore(),
			authenticationManager = TestAuthenticationManager(
				signedIn = true,
				selfUserId = "self"
			),
			logger = TestLogger(),
			scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
		)

		stateHolder.setInitialData(
			postId = "post_1",
			postAuthorId = "author_1",
			postAuthorName = "Author",
			postAuthorAvatarUrl = null,
			postAuthorUsername = null,
			postImageUrls = emptyList(),
			postImageVariants = emptyList(),
			postDescription = null,
			postCreatedAt = 0L,
			postLikesCount = 0,
			defaultTitle = "Comments"
		)
		stateHolder.loadInitial(anchorCommentId = null)
		withTimeout(3_000) { stateHolder.state.first { it is ChatScreenUiState.HasData } }

		val messageId = renderedMessages(stateHolder).single().id
		assertEquals(1700000000000L, messageId)

		stateHolder.startEditingComment(messageId, "Before")
		stateHolder.updateMessageInputField("After")
		stateHolder.editComment(messageId, "After")
		assertEquals("1700000000000" to "After", withTimeout(3_000) { repository.updateRequest.await() })
		stateHolder.updateMessageInputField("New draft")
		repository.updateResult.complete(Unit)
		val edited = withTimeout(3_000) {
			stateHolder.state.first { state ->
				state is ChatScreenUiState.HasData && state.messages.any { group ->
					group.messages.any { it.messageText == "After" }
				}
			}
		}
		assertEquals("New draft", edited.messageFieldValue)
		assertEquals("After", renderedMessages(stateHolder).single().messageText)

		stateHolder.dispose()
	}
}

private fun firstRenderedMessage(stateHolder: CommentsStateHolder) =
	((stateHolder.state.value as ChatScreenUiState.HasData).messages.single().messages.single())

private fun renderedMessages(stateHolder: CommentsStateHolder) =
	(stateHolder.state.value as ChatScreenUiState.HasData).messages.flatMap { it.messages }

private fun comment(
	id: String,
	authorId: String,
	text: String = "Hello",
	replyTo: Comment? = null
) = Comment(
	id = id,
	postId = "post_1",
	author = CommentAuthor(
		id = authorId,
		name = null,
		username = null,
		avatarUrl = null
	),
	text = text,
	createdAt = 1L,
	updatedAt = 1L,
	replyTo = replyTo?.let { source ->
		CommentReply(
			id = source.id,
			text = source.text,
			authorId = source.author.id,
			authorName = source.author.name?.value
		)
	}
)

private class TestCommentsRepository(
	private val initialComments: List<Comment>,
	private val shouldThrow: Boolean = false,
	private val delayedPost: String? = null,
	private val gate: CompletableDeferred<Unit>? = null,
) : CommentsRepository {
	override suspend fun getComments(
		postId: String,
		cursor: String?,
		limit: Int,
		anchorCommentId: Long?,
		anchorBefore: Int?,
		anchorAfter: Int?
	): GetDataResponse<CommentsPage> {
		if (shouldThrow) error("Simulated comments request failure")
		if (postId == delayedPost) gate?.await()
		return GetDataResponse.Success(
			CommentsPage(
				items = initialComments,
				nextCursor = null
			)
		)
	}

	override suspend fun getCommentsContext(
		postId: String,
		targetCommentId: Long,
		anchorBefore: Int?,
		anchorAfter: Int?
	): GetDataResponse<CommentsPage> = getComments(postId, null, 30, targetCommentId, anchorBefore, anchorAfter)

	override suspend fun createComment(postId: String, text: String, replyToId: Long?): GetDataResponse<Comment> {
		return GetDataResponse.Success(comment(id = "2", authorId = "self", text = text))
	}

	override suspend fun updateComment(commentId: String, text: String): UpdateDataResponse =
		UpdateDataResponse.Success()

	override suspend fun deleteComment(commentId: String): UpdateDataResponse =
		UpdateDataResponse.Success()

	override suspend fun markCommentsReadUpTo(postId: String, readUpToSeq: Long): GetDataResponse<Long> =
		GetDataResponse.Success(readUpToSeq)

	override fun subscribePostComments(
		postId: String,
		afterSeq: Long,
		replayLimit: Int
	) = emptyFlow<CommentRealtimeEvent>()
}

private class DeferredCreateCommentsRepository(
	private val initialComments: List<Comment>,
	private val createDeferred: CompletableDeferred<GetDataResponse<Comment>>
) : CommentsRepository {
	override suspend fun getComments(
		postId: String,
		cursor: String?,
		limit: Int,
		anchorCommentId: Long?,
		anchorBefore: Int?,
		anchorAfter: Int?
	): GetDataResponse<CommentsPage> {
		return GetDataResponse.Success(
			CommentsPage(
				items = initialComments,
				nextCursor = null
			)
		)
	}

	override suspend fun getCommentsContext(
		postId: String,
		targetCommentId: Long,
		anchorBefore: Int?,
		anchorAfter: Int?
	): GetDataResponse<CommentsPage> = getComments(postId, null, 30, targetCommentId, anchorBefore, anchorAfter)

	override suspend fun createComment(postId: String, text: String, replyToId: Long?): GetDataResponse<Comment> =
		createDeferred.await()

	override suspend fun updateComment(commentId: String, text: String): UpdateDataResponse =
		UpdateDataResponse.Success()

	override suspend fun deleteComment(commentId: String): UpdateDataResponse =
		UpdateDataResponse.Success()

	override suspend fun markCommentsReadUpTo(postId: String, readUpToSeq: Long): GetDataResponse<Long> =
		GetDataResponse.Success(readUpToSeq)

	override fun subscribePostComments(
		postId: String,
		afterSeq: Long,
		replayLimit: Int
	) = emptyFlow<CommentRealtimeEvent>()
}

private class RecordingCommentsRepository(
	private val initialComments: List<Comment>
) : CommentsRepository {
	val updateRequest = CompletableDeferred<Pair<String, String>>()
	val updateResult = CompletableDeferred<Unit>()

	override suspend fun getComments(
		postId: String,
		cursor: String?,
		limit: Int,
		anchorCommentId: Long?,
		anchorBefore: Int?,
		anchorAfter: Int?
	): GetDataResponse<CommentsPage> {
		return GetDataResponse.Success(
			CommentsPage(
				items = initialComments,
				nextCursor = null
			)
		)
	}

	override suspend fun getCommentsContext(
		postId: String,
		targetCommentId: Long,
		anchorBefore: Int?,
		anchorAfter: Int?
	): GetDataResponse<CommentsPage> = getComments(postId, null, 30, targetCommentId, anchorBefore, anchorAfter)

	override suspend fun createComment(postId: String, text: String, replyToId: Long?): GetDataResponse<Comment> {
		return GetDataResponse.Success(comment(id = "2", authorId = "self", text = text))
	}

	override suspend fun updateComment(commentId: String, text: String): UpdateDataResponse {
		updateRequest.complete(commentId to text)
		updateResult.await()
		return UpdateDataResponse.Success()
	}

	override suspend fun deleteComment(commentId: String): UpdateDataResponse =
		UpdateDataResponse.Success()

	override suspend fun markCommentsReadUpTo(postId: String, readUpToSeq: Long): GetDataResponse<Long> =
		GetDataResponse.Success(readUpToSeq)

	override fun subscribePostComments(
		postId: String,
		afterSeq: Long,
		replayLimit: Int
	) = emptyFlow<CommentRealtimeEvent>()
}

private class TestCommentsReadCursorStore : CommentsReadCursorStore {
	override suspend fun getLocalLastReadSeq(postId: String): Long = 0L
	override suspend fun setLocalLastReadSeq(postId: String, readSeq: Long) = Unit
	override suspend fun enqueueReadUpTo(postId: String, readUpToSeq: Long) = Unit
	override suspend fun getPendingReadUpTo(postId: String): Long = 0L
	override suspend fun markPendingReadUpToApplied(postId: String, appliedReadSeq: Long) = Unit
}

private class TestAuthenticationManager(
	private val signedIn: Boolean,
	selfUserId: String?
) : AuthenticationManager {
	private var storedSelfUserId = selfUserId
	override val authenticationStateFlow: StateFlow<AuthState> = MutableStateFlow(AuthState.NoIdToken)

	override suspend fun handleGoogleOAuthCode(code: String) = Unit
	override suspend fun getAuthTokenOrNull(): String? = null
	override fun getSelfUserIdOrNull(): String? = storedSelfUserId
	override fun saveSelfUserId(userId: String) {
		storedSelfUserId = userId
	}

	override fun isSignedIn(): Boolean = signedIn
	override fun hasPendingRegistration(): Boolean = false
	override fun getPendingRegistrationTokenOrNull(): String? = null
	override fun getPendingRegistrationInitialDataOrNull(): PendingRegistrationInitialData? = null
	override suspend fun startGoogleAuthentication() = Unit
	override suspend fun writeAuthToken(token: String) = Unit
	override suspend fun clearPendingRegistration() = Unit
	override suspend fun clearAuth() = Unit
}

private class TestLogger : Logger {
	override fun d(tag: String?, message: String) = Unit
}
