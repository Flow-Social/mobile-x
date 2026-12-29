package me.floow.data.repos

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.floow.domain.api.NotificationsRealtimeApi
import me.floow.domain.api.models.NotificationItem
import me.floow.domain.api.models.NotificationsRealtimeEvent
import me.floow.domain.auth.AccountWork
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.cache.RepliesInboxLocalStore
import me.floow.domain.cache.RepliesInboxMeta
import me.floow.domain.data.GetDataResponse
import me.floow.domain.data.repos.NotificationsRealtimeRepository
import me.floow.domain.data.repos.NotificationsRepository
import me.floow.domain.data.repos.RepliesRealtimeState
import me.floow.domain.models.UserNotification
import me.floow.domain.models.UserNotificationActor
import me.floow.domain.models.UserNotificationsPage
import me.floow.domain.utils.Logger

private const val REPLIES_CHANNEL = "replies"
private const val REPLIES_SNAPSHOT_LIMIT = 100
private const val RECONNECT_BACKOFF_MIN_MS = 1_000L
private const val RECONNECT_BACKOFF_MAX_MS = 10_000L
private val REPLY_NOTIFICATION_TYPES = setOf("comment_on_post", "reply_to_comment", "comment_reply")

class NotificationsRealtimeRepositoryImpl(
	private val logger: Logger,
	private val notificationsRepository: NotificationsRepository,
	private val notificationsRealtimeApi: NotificationsRealtimeApi,
	authenticationManager: AuthenticationManager,
	private val repliesInboxLocalStore: RepliesInboxLocalStore,
	private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
	private val accountWork: AccountWork = AccountWork(authenticationManager),
) : NotificationsRealtimeRepository {
	private val realtimeRequested = MutableStateFlow<AccountWork.Session?>(null)
	private val _repliesState = MutableStateFlow(RepliesRealtimeState())
	private val pages = Mutex()
	// Room has a bounded durable window. User-requested older rows and their exact
	// cursor belong to the visible browsing session; don't trim them as they load.
	private val olderView = MutableStateFlow<OlderRepliesView?>(null)

	override val repliesState: StateFlow<RepliesRealtimeState> = _repliesState

	init {
		scope.launch {
			accountWork.sessions.collectLatest { session ->
				if (session == null) return@collectLatest
				accountWork.run(session) {
					repliesInboxLocalStore.observeRepliesPage().combine(olderView, ::displayRepliesPage).collect { page ->
						accountWork.ensureCurrent()
						_repliesState.update { it.copy(page = page, pageVersion = it.pageVersion + 1L) }
					}
				}
			}
		}
		scope.launch {
			realtimeRequested.collectLatest { session ->
				if (session != null) accountWork.run(session) { runRepliesRealtimeLoop() }
			}
		}
	}

	override fun start() {
		realtimeRequested.value = accountWork.currentSession()
	}

	override fun stop(resetState: Boolean) {
		realtimeRequested.value = null
		_repliesState.update { it.copy(isBootstrapping = false, isConnected = false, hasError = false) }
	}

	override suspend fun stopAccountWork() {
		realtimeRequested.value = null
		accountWork.stop()
		olderView.value = null
		_repliesState.value = RepliesRealtimeState(isBootstrapping = false)
		// AccountLogout clears Replies and all other account Room rows in one transaction.
	}

	override suspend fun <T> withAccountWork(block: suspend () -> T): T = accountWork.run(block)

	override suspend fun ensureAccountCurrent() = accountWork.ensureCurrent()

	override suspend fun refresh() {
		accountWork.run { pages.withLock { loadRepliesPage(null) } }
	}

	override suspend fun loadOlderReplies(): Boolean = accountWork.run {
		pages.withLock {
			val old = olderView.value
			val cursor = (if (old == null) repliesInboxLocalStore.getRepliesPage().nextCursor else old.nextCursor)
				?: return@withLock true
			loadRepliesPage(cursor)
		}
	}

	override fun releaseOlderReplies() {
		olderView.value = null
	}

	override suspend fun applyLocalReadState(lastReadSeq: Long) {
		if (lastReadSeq <= 0L) return
		accountWork.run {
			repliesInboxLocalStore.applyReadCursor(lastReadSeq)
			accountWork.ensureCurrent()
			_repliesState.update { it.copy(hasError = false) }
		}
	}

	private suspend fun runRepliesRealtimeLoop() {
		var reconnectDelay = RECONNECT_BACKOFF_MIN_MS
		while (currentCoroutineContext().isActive) {
			val localPage = repliesInboxLocalStore.getRepliesPage()
			if (localPage.items.isEmpty()) refresh()

			val afterSeq = repliesInboxLocalStore.getRepliesPage().maxSeq.coerceAtLeast(0L)
			accountWork.ensureCurrent()
			_repliesState.update { it.copy(isConnected = false) }

			val streamResult = runCatching {
				notificationsRealtimeApi.subscribeReplies(afterSeq).collect { event ->
					applyRepliesRealtimeEvent(event)
				}
			}
			streamResult.onFailure { throwable ->
				if (throwable is CancellationException) throw throwable
				logger.d("NotificationsRealtimeRepositoryImpl.runRepliesRealtimeLoop", "realtime stream failure: ${throwable.message}")
			}
			if (streamResult.isSuccess) reconnectDelay = RECONNECT_BACKOFF_MIN_MS

			accountWork.ensureCurrent()
			_repliesState.update { it.copy(isConnected = false) }
			delay(reconnectDelay)
			reconnectDelay = (reconnectDelay * 2).coerceAtMost(RECONNECT_BACKOFF_MAX_MS)
		}
	}

	private suspend fun loadRepliesPage(cursor: String?): Boolean {
		if (cursor == null) _repliesState.update { it.copy(isBootstrapping = true, hasError = false) }
		val result = notificationsRepository.getNotifications(
			cursor = cursor,
			limit = REPLIES_SNAPSHOT_LIMIT,
			types = REPLY_NOTIFICATION_TYPES,
			channel = REPLIES_CHANNEL,
		)
		accountWork.ensureCurrent() // HTTP may return even while A is being invalidated.
		return when (result) {
			is GetDataResponse.Success -> {
				val items = result.data.items.filter { it.channel == REPLIES_CHANNEL }
				val old = olderView.value
				val cached = repliesInboxLocalStore.getRepliesPage().items
				accountWork.ensureCurrent()
				val filtered = result.data.copy(items = items)
				repliesInboxLocalStore.mergeRepliesPage(filtered, cursor)
				val durablePage = repliesInboxLocalStore.getRepliesPage()
				// A head refresh can be much shallower than the committed offline range.
				// Start at its verified frontier; reserve the raw subsequent HTTP cursor
				// for deliberately browsing past it in this open view.
				val nextOlderView = when {
					cursor != null -> mergeOlderReplies(old, cached, filtered)
					old != null -> mergeOlderReplies(old, cached, filtered.copy(nextCursor = durablePage.nextCursor))
					else -> null
				}
				val localPage = displayRepliesPage(durablePage, nextOlderView)
				accountWork.ensureCurrent()
				olderView.value = nextOlderView
				_repliesState.update { it.copy(isBootstrapping = false, hasError = false, page = localPage) }
				true
			}

			is GetDataResponse.Error -> {
				val cachedPage = displayRepliesPage(repliesInboxLocalStore.getRepliesPage(), olderView.value)
				accountWork.ensureCurrent()
				_repliesState.update { it.copy(isBootstrapping = false, hasError = cursor == null, page = cachedPage) }
				false
			}
		}
	}

	private suspend fun applyRepliesRealtimeEvent(event: NotificationsRealtimeEvent) {
		accountWork.ensureCurrent()
		if (event.channel != REPLIES_CHANNEL) return
		val meta = event.toMeta()
		when (event) {
			is NotificationsRealtimeEvent.Hello,
			is NotificationsRealtimeEvent.ReadStateUpdated -> repliesInboxLocalStore.applyRepliesMeta(meta)
			is NotificationsRealtimeEvent.NotificationCreated -> {
				// Global IDs are sparse. Upserts also accept a late or duplicate frame;
				// only an actually applied item advances the reconnect checkpoint.
				if (event.notification.seq > 0) {
					repliesInboxLocalStore.upsertReplyNotification(event.notification.toDomainNotification(), meta)
				}
			}
		}
		accountWork.ensureCurrent()
		_repliesState.update { it.copy(isBootstrapping = false, isConnected = true, hasError = false) }
	}
}

internal data class OlderRepliesView(val items: Map<Long, UserNotification>, val nextCursor: String?)

internal fun mergeOlderReplies(old: OlderRepliesView?, cached: List<UserNotification>, page: UserNotificationsPage): OlderRepliesView =
	OlderRepliesView(old?.items.orEmpty() + cached.associateBy { it.seq } + page.items.associateBy { it.seq }, page.nextCursor)

internal fun displayRepliesPage(page: UserNotificationsPage, older: OlderRepliesView?): UserNotificationsPage {
	if (older == null) return page
	val items = (older.items + page.items.associateBy { it.seq }).values.map { item ->
		if (item.seq <= page.lastReadSeq && !item.isRead) item.copy(isRead = true) else item
	}.sortedBy { it.seq }
	return page.copy(items = items, nextCursor = older.nextCursor)
}

internal fun NotificationsRealtimeEvent.toMeta(): RepliesInboxMeta = RepliesInboxMeta(
	lastReadSeq = lastReadSeq.coerceAtLeast(0L),
	unreadCount = unreadCount.coerceAtLeast(0),
	firstUnreadSeq = firstUnreadSeq,
	maxSeq = (this as? NotificationsRealtimeEvent.NotificationCreated)?.notification?.seq?.coerceAtLeast(0L) ?: 0L,
)

private fun NotificationItem.toDomainNotification(): UserNotification {
	return UserNotification(
		id = id,
		seq = seq,
		type = type,
		channel = channel,
		actor = UserNotificationActor(
			id = actor.id,
			username = actor.username,
			name = actor.name,
			avatarUrl = actor.avatar
		),
		postId = postId,
		commentId = commentId,
		threadId = threadId,
		replyToCommentId = replyToCommentId,
		commentText = commentText,
		replyToCommentText = replyToCommentText,
		title = title,
		body = body,
		isRead = isRead,
		readAt = readAt,
		createdAt = createdAt,
		updatedAt = updatedAt
	)
}
