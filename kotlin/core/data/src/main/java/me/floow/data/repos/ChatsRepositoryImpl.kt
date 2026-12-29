package me.floow.data.repos

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.ExperimentalCoroutinesApi
import me.floow.domain.auth.AccountWork
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.auth.models.AuthState
import me.floow.domain.auth.models.AuthenticationResult
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.floow.domain.api.ChatsApi
import me.floow.domain.api.ChatsRealtimeApi
import me.floow.domain.api.models.ChatConversationItem
import me.floow.domain.api.models.ChatMessageItem
import me.floow.domain.api.models.ChatReadStateItem
import me.floow.domain.api.models.ChatsGetConversationInitialResponse
import me.floow.domain.api.models.ChatsGetConversationResponse
import me.floow.domain.api.models.ChatsGetConversationsResponse
import me.floow.domain.api.models.ChatsGetMessagesResponse
import me.floow.domain.api.models.ChatsGetMessageByClientMessageIdResponse
import me.floow.domain.api.models.ChatsGetMessagesAroundResponse
import me.floow.domain.api.models.ChatsGetOrCreateDirectResponse
import me.floow.domain.api.models.ChatsDeleteConversationResponse
import me.floow.domain.api.models.ChatsDeleteMessageResponse
import me.floow.domain.api.models.ChatsMarkReadUpToResponse
import me.floow.domain.api.models.ChatsRealtimeEvent
import me.floow.domain.api.models.ChatsGetPinnedMessagesResponse
import me.floow.domain.api.models.ChatsPinMessageResponse
import me.floow.domain.api.models.ChatsSendMessageResponse
import me.floow.domain.api.models.ChatsTypingResponse
import me.floow.domain.api.models.ChatsUnpinMessageResponse
import me.floow.domain.api.models.ChatsUpdateMessageResponse
import me.floow.domain.cache.DirectChatsLocalStore
import me.floow.domain.data.GetDataError
import me.floow.domain.data.GetDataResponse
import me.floow.domain.data.UpdateDataResponse
import me.floow.domain.data.repos.ChatsRepository
import me.floow.domain.data.repos.DirectMessagesOutgoingRetryScheduler
import me.floow.domain.models.DirectChatAnchoredMessagesWindow
import me.floow.domain.models.DirectChatConversation
import me.floow.domain.models.DirectChatInitialPage
import me.floow.domain.models.ChatForwardUnit
import me.floow.domain.models.ChatForwardResult
import me.floow.domain.api.models.ChatsForwardBatchResponse
import me.floow.domain.models.DirectChatMessage
import me.floow.domain.models.DirectChatMessageMedia
import me.floow.domain.models.DirectChatConversationsPage
import me.floow.domain.models.DirectChatMessagesPage
import me.floow.domain.models.DirectChatOutboxCommand
import me.floow.domain.models.DirectChatOutboxState
import me.floow.domain.models.DirectChatPeer
import me.floow.domain.models.DirectChatReadState
import me.floow.domain.models.DirectChatRealtimeEvent
import me.floow.domain.models.MessageDeliveryStatus
import me.floow.domain.media.DownloadableMediaType
import me.floow.domain.media.MediaDownloadController
import me.floow.data.util.platformFileExistsAndNotEmpty
import me.floow.domain.utils.Logger
import me.floow.domain.utils.currentTimeMillis

/**
 * Legacy Android/shared repository implementation of [ChatsRepository].
 *
 * ATTENTION:
 * Registered in `SharedDataModule.kt` (`:shared`) and `dataModule.kt` (`:app`), and tested by idempotency tests.
 * This class orchestrates caching, outbox, auto-download, and REST/realtime synchronization in the transitional KMP graph.
 * DO NOT delete or rename this class without updating DI registrations across all modules and migrating to common KMP repositories.
 */
@Deprecated(
	message = "Transitional legacy ChatsRepository implementation. Registered in SharedDataModule and dataModule. Do not delete until full migration to unified KMP direct chat repository.",
	level = DeprecationLevel.WARNING
)
class ChatsRepositoryImpl(
	private val logger: Logger,
	private val chatsApi: ChatsApi,
	private val chatsRealtimeApi: ChatsRealtimeApi,
	private val localStore: DirectChatsLocalStore,
	private val outgoingRetryScheduler: DirectMessagesOutgoingRetryScheduler,
	private val mediaDownloadManager: MediaDownloadController? = null,
	private val authenticationManager: AuthenticationManager? = null,
) : ChatsRepository {
	private val accountWork = authenticationManager?.let(::AccountWork)

	private suspend fun <T> inAccount(block: suspend () -> T): T =
		if (accountWork != null) accountWork.run(block) else block()

	private fun <T> accountFlow(source: () -> Flow<T>): Flow<T> =
		accountWork?.flow(source) ?: source()

	override val accountSessionGeneration get() = accountWork?.sessionGeneration

	override suspend fun <T> withAccountWork(block: suspend () -> T): T = inAccount(block)

	override suspend fun stopAccountWork() {
		accountWork?.stop()
		// All operations and their finally blocks are joined before resetting shared state.
		conversationsRequestMutex.withLock {
			inFlightConversationsRequests.values.forEach { it.cancel() }
			inFlightConversationsRequests.clear()
		}
		savedMessagesRequestMutex.withLock {
			inFlightSavedMessagesRequest?.cancel()
			inFlightSavedMessagesRequest = null
		}
		outgoingMutex.withLock { inFlightOutgoingClientMessageIds.clear() }
	}

	private data class ConversationsRequestKey(
		val limit: Int,
		val cursor: String?
	)

	private val inFlightOutgoingClientMessageIds = mutableSetOf<String>()
	private val outgoingMutex = Mutex()
	private val conversationsRequestMutex = Mutex()
	private val inFlightConversationsRequests = mutableMapOf<
		ConversationsRequestKey,
		CompletableDeferred<GetDataResponse<DirectChatConversationsPage>>
	>()
	private val savedMessagesRequestMutex = Mutex()
	private var inFlightSavedMessagesRequest: CompletableDeferred<GetDataResponse<DirectChatConversation>>? = null

	private suspend fun triggerAutoDownloadForMessage(message: DirectChatMessage) {
		val manager = mediaDownloadManager ?: return
		val media = message.media ?: return
		val url = media.url
		if (url.isBlank()) return

		val mediaType = when (message.contentType) {
			"image" -> DownloadableMediaType.PHOTO
			"audio_voice" -> DownloadableMediaType.VOICE
			"video_circle" -> DownloadableMediaType.VIDEO_CIRCLE
			else -> return
		}

		val localPath = media.localPath?.trim()?.takeIf(String::isNotEmpty)
		if (localPath != null) {
			if (platformFileExistsAndNotEmpty(localPath)) {
				manager.registerLocalFile(url, localPath, mediaType)
				return
			}
		}

		if (manager.isDownloaded(url, mediaType)) {
			val downloadedPath = manager.getLocalPathIfDownloaded(url, mediaType)
			if (downloadedPath != null) {
				manager.registerLocalFile(url, downloadedPath, mediaType)
				if (localPath == null) {
					localStore.upsertMessage(message.copy(media = media.copy(localPath = downloadedPath)))
				}
				return
			}
		}

		if (message.deliveryStatus == MessageDeliveryStatus.SENDING) {
			return
		}

		manager.enqueueAutoDownload(
			url = url,
			mediaType = mediaType,
			sizeBytes = media.sizeBytes,
		)
	}

	override fun observeConversations(): Flow<List<DirectChatConversation>> {
		return accountFlow { localStore.observeConversations() }
	}

	override fun observeLocalReadStates(): Flow<Map<Long, DirectChatReadState>> {
		return accountFlow { localStore.observeLocalReadStates() }
	}

	override fun observeMessages(
		conversationId: Long,
		limit: Int
	): Flow<DirectChatMessagesPage> {
		return accountFlow { localStore.observeMessages(
			conversationId = conversationId,
			limit = limit.coerceAtLeast(1)
		).onEach { page ->
			page.items.forEach { triggerAutoDownloadForMessage(it) }
		} }
	}

	override fun observePinnedMessages(
		conversationId: Long,
		limit: Int
	): Flow<List<DirectChatMessage>> {
		return accountFlow { localStore.observePinnedMessages(
			conversationId = conversationId,
			limit = limit.coerceAtLeast(1)
		) }
	}

	override suspend fun getOrCreateDirectConversation(peerUserId: String): GetDataResponse<DirectChatConversation> =
		inAccount { getOrCreateDirectConversationInAccount(peerUserId) }

	private suspend fun getOrCreateDirectConversationInAccount(peerUserId: String): GetDataResponse<DirectChatConversation>  {
		return when (val response = chatsApi.getOrCreateDirectConversation(peerUserId = peerUserId)) {
			is ChatsGetOrCreateDirectResponse.Success -> {
				val conversation = response.conversation.toDomain()
				localStore.upsertConversation(conversation)

				GetDataResponse.Success(conversation)
			}

			ChatsGetOrCreateDirectResponse.Error -> {
				logger.d("ChatsRepositoryImpl.getOrCreateDirectConversation", "Failure response")
				GetDataResponse.Error(error = GetDataError.Other)
			}
		}
	}

	override suspend fun getOrCreateSavedMessagesConversation(): GetDataResponse<DirectChatConversation> =
		inAccount { getOrCreateSavedMessagesConversationInAccount() }

	private suspend fun getOrCreateSavedMessagesConversationInAccount(): GetDataResponse<DirectChatConversation>  {
		var inFlightDeferred: CompletableDeferred<GetDataResponse<DirectChatConversation>>? = null
		var ownsRequest = false
		savedMessagesRequestMutex.withLock {
			val existing = inFlightSavedMessagesRequest
			if (existing != null) {
				inFlightDeferred = existing
			} else {
				val created = CompletableDeferred<GetDataResponse<DirectChatConversation>>()
				inFlightSavedMessagesRequest = created
				inFlightDeferred = created
				ownsRequest = true
			}
		}
		val request = inFlightDeferred ?: return GetDataResponse.Error(error = GetDataError.Other)
		if (!ownsRequest) return request.await()

		try {
			val result = try {
				when (val response = chatsApi.getOrCreateSavedMessagesConversation()) {
					is ChatsGetOrCreateDirectResponse.Success -> {
						val conversation = response.conversation.toDomain()
						localStore.upsertConversation(conversation)

						GetDataResponse.Success(conversation)
					}

					ChatsGetOrCreateDirectResponse.Error -> {
						logger.d("ChatsRepositoryImpl.getOrCreateSavedMessagesConversation", "Failure response")
						GetDataResponse.Error(error = GetDataError.Other)
					}
				}
			} catch (throwable: Throwable) {
				if (throwable is CancellationException) throw throwable
				logger.d(
					"ChatsRepositoryImpl.getOrCreateSavedMessagesConversation",
					"Exception: ${throwable.message}"
				)
				GetDataResponse.Error(error = GetDataError.Other)
			}
			request.complete(result)
			return result
		} catch (ce: CancellationException) {
			request.cancel(ce)
			throw ce
		} finally {
			withContext(NonCancellable) {
				savedMessagesRequestMutex.withLock {
					if (inFlightSavedMessagesRequest === request) inFlightSavedMessagesRequest = null
				}
			}
		}
	}

	override suspend fun getConversations(
		limit: Int,
		cursor: String?
	): GetDataResponse<DirectChatConversationsPage> =
		inAccount { getConversationsInAccount(limit, cursor) }

	private suspend fun getConversationsInAccount(
		limit: Int,
		cursor: String?
	): GetDataResponse<DirectChatConversationsPage>  {
		val requestKey = ConversationsRequestKey(
			limit = limit.coerceAtLeast(1),
			cursor = cursor?.trim()?.takeIf(String::isNotEmpty)
		)
		var inFlightDeferred: CompletableDeferred<GetDataResponse<DirectChatConversationsPage>>? = null
		var ownsRequest = false
		conversationsRequestMutex.withLock {
			val existing = inFlightConversationsRequests[requestKey]
			if (existing != null) {
				inFlightDeferred = existing
			} else {
				val created = CompletableDeferred<GetDataResponse<DirectChatConversationsPage>>()
				inFlightConversationsRequests[requestKey] = created
				inFlightDeferred = created
				ownsRequest = true
			}
		}
		val request = inFlightDeferred ?: return GetDataResponse.Error(error = GetDataError.Other)
		if (!ownsRequest) return request.await()

		try {
			val result = fetchConversationsWithFallback(
				limit = requestKey.limit,
				cursor = requestKey.cursor
			)
			request.complete(result)
			return result
		} catch (ce: CancellationException) {
			request.cancel(ce)
			throw ce
		} finally {
			withContext(NonCancellable) {
				conversationsRequestMutex.withLock {
					if (inFlightConversationsRequests[requestKey] === request) inFlightConversationsRequests.remove(requestKey)
				}
			}
		}
	}

	private suspend fun fetchConversationsWithFallback(
		limit: Int,
		cursor: String?
	): GetDataResponse<DirectChatConversationsPage> {
		return try {
			when (val response = chatsApi.getConversations(limit = limit, cursor = cursor)) {
				is ChatsGetConversationsResponse.Success -> {
					val items = response.items.map(ChatConversationItem::toDomain)
					localStore.upsertConversations(items)
					GetDataResponse.Success(
						DirectChatConversationsPage(
							items = items,
							nextCursor = response.nextCursor,
							hasMore = response.hasMore
						)
					)
				}

				ChatsGetConversationsResponse.Error -> {
					logger.d("ChatsRepositoryImpl.getConversations", "Failure response")
					val cached = localStore.getConversations(limit = limit.coerceAtLeast(1), offset = 0)
					if (cached.isNotEmpty()) {
						GetDataResponse.Success(
							DirectChatConversationsPage(
								items = cached,
								nextCursor = null,
								hasMore = false
							)
						)
					} else {
						GetDataResponse.Error(error = GetDataError.Other)
					}
				}
			}
		} catch (throwable: Throwable) {
			if (throwable is CancellationException) throw throwable
			logger.d(
				"ChatsRepositoryImpl.getConversations",
				"Exception: ${throwable.message}"
			)
			val cached = localStore.getConversations(limit = limit.coerceAtLeast(1), offset = 0)
			if (cached.isNotEmpty()) {
				GetDataResponse.Success(
					DirectChatConversationsPage(
						items = cached,
						nextCursor = null,
						hasMore = false
					)
				)
			} else {
				GetDataResponse.Error(error = GetDataError.Other)
			}
		}
	}

	override suspend fun getConversation(conversationId: Long): GetDataResponse<DirectChatConversation> =
		inAccount { getConversationInAccount(conversationId) }

	private suspend fun getConversationInAccount(conversationId: Long): GetDataResponse<DirectChatConversation>  {
		return storeConversation(chatsApi.getConversation(conversationId))
	}

	override suspend fun setConversationMuted(conversationId: Long, isMuted: Boolean) =
		inAccount { setConversationMutedInAccount(conversationId, isMuted) }

	private suspend fun setConversationMutedInAccount(conversationId: Long, isMuted: Boolean) =
		storeConversation(chatsApi.setConversationMuted(conversationId, isMuted))

	private suspend fun storeConversation(response: ChatsGetConversationResponse): GetDataResponse<DirectChatConversation> {
		return when (response) {
			is ChatsGetConversationResponse.Success -> {
				val conversation = response.conversation.toDomain()
				localStore.upsertConversation(conversation)

				GetDataResponse.Success(conversation)
			}

			ChatsGetConversationResponse.NotFound,
			ChatsGetConversationResponse.Error -> {
				logger.d("ChatsRepositoryImpl.getConversation", "Failure response")
				GetDataResponse.Error(error = GetDataError.Other)
			}
		}
	}

	override suspend fun setConversationPinned(
		conversationId: Long,
		isPinned: Boolean
	): GetDataResponse<DirectChatConversation> =
		inAccount { setConversationPinnedInAccount(conversationId, isPinned) }

	private suspend fun setConversationPinnedInAccount(
		conversationId: Long,
		isPinned: Boolean
	): GetDataResponse<DirectChatConversation>  {
		if (conversationId <= 0L) {
			return GetDataResponse.Error(error = GetDataError.Other)
		}
		val updated = localStore.setConversationPinned(
			conversationId = conversationId,
			isPinned = isPinned,
			pinnedAt = if (isPinned) currentTimeMillis() else null,
		)

		return when (val response = chatsApi.setConversationPinned(conversationId, isPinned)) {
			is ChatsGetConversationResponse.Success -> {
				val conversation = response.conversation.toDomain()
				localStore.upsertConversation(conversation)

				GetDataResponse.Success(conversation)
			}
			ChatsGetConversationResponse.NotFound,
			ChatsGetConversationResponse.Error -> {
				updated?.let { GetDataResponse.Success(it) }
					?: GetDataResponse.Error(error = GetDataError.Other)
			}
		}
	}

	override suspend fun getConversationInitial(
		conversationId: Long,
		messageLimit: Int,
		includePins: Boolean,
	): GetDataResponse<DirectChatInitialPage> =
		inAccount { getConversationInitialInAccount(conversationId, messageLimit, includePins) }

	private suspend fun getConversationInitialInAccount(
		conversationId: Long,
		messageLimit: Int,
		includePins: Boolean,
	): GetDataResponse<DirectChatInitialPage>  {
		if (conversationId <= 0L) {
			return GetDataResponse.Error(error = GetDataError.Other)
		}
		return when (
			val response = chatsApi.getConversationInitial(
				conversationId = conversationId,
				messageLimit = messageLimit,
				includePins = includePins,
			)
		) {
			is ChatsGetConversationInitialResponse.Success -> {
				val conversation = response.conversation.toDomain()
				val items = response.items
					.map(ChatMessageItem::toDomain)
					.sortedBy(DirectChatMessage::id)
				val pinnedMessages = response.pinnedItems
					.map(ChatMessageItem::toDomain)
					.sortedByDescending { it.pinnedAt ?: 0L }
				localStore.upsertConversation(conversation)
				localStore.upsertMessages(conversationId = conversationId, items = items + pinnedMessages)
				items.forEach { triggerAutoDownloadForMessage(it) }
				pinnedMessages.forEach { triggerAutoDownloadForMessage(it) }
				GetDataResponse.Success(
					DirectChatInitialPage(
						conversation = conversation,
						messages = DirectChatMessagesPage(
							items = items,
							nextBeforeId = response.nextBeforeId,
							peerLastReadMessageId = response.peerLastReadMessageId,
						),
						readStateVersion = response.readStateVersion,
						pinnedMessages = pinnedMessages,
					)
				)
			}

			ChatsGetConversationInitialResponse.NotFound,
			ChatsGetConversationInitialResponse.Error -> {
				logger.d("ChatsRepositoryImpl.getConversationInitial", "Failure response")
				GetDataResponse.Error(error = GetDataError.Other)
			}
		}
	}

	override suspend fun getMessages(
		conversationId: Long,
		limit: Int,
		beforeId: Long?
	): GetDataResponse<DirectChatMessagesPage> =
		inAccount { getMessagesInAccount(conversationId, limit, beforeId) }

	private suspend fun getMessagesInAccount(
		conversationId: Long,
		limit: Int,
		beforeId: Long?
	): GetDataResponse<DirectChatMessagesPage>  {
		return when (
			val response = chatsApi.getMessages(
				conversationId = conversationId,
				limit = limit,
				beforeId = beforeId
			)
		) {
			is ChatsGetMessagesResponse.Success -> {
				val items = response.items
					.map(ChatMessageItem::toDomain)
					.sortedBy(DirectChatMessage::id)
				localStore.upsertMessages(
					conversationId = conversationId,
					items = items
				)
				items.forEach { triggerAutoDownloadForMessage(it) }
				GetDataResponse.Success(
					DirectChatMessagesPage(
						items = items,
						nextBeforeId = response.nextBeforeId,
						peerLastReadMessageId = response.peerLastReadMessageId
					)
				)
			}

			ChatsGetMessagesResponse.NotFound,
			ChatsGetMessagesResponse.Error -> {
				logger.d("ChatsRepositoryImpl.getMessages", "Failure response")
				val cached = localStore.getMessages(
					conversationId = conversationId,
					limit = limit.coerceAtLeast(1),
					beforeId = beforeId
				)
				if (cached.items.isNotEmpty()) {
					GetDataResponse.Success(cached.copy(isCached = true))
				} else {
					GetDataResponse.Error(error = GetDataError.Other)
				}
			}
		}
	}

	override suspend fun getMessagesAround(
		conversationId: Long,
		anchorId: Long,
		olderLimit: Int,
		newerLimit: Int
	): GetDataResponse<DirectChatAnchoredMessagesWindow> =
		inAccount { getMessagesAroundInAccount(conversationId, anchorId, olderLimit, newerLimit) }

	private suspend fun getMessagesAroundInAccount(
		conversationId: Long,
		anchorId: Long,
		olderLimit: Int,
		newerLimit: Int
	): GetDataResponse<DirectChatAnchoredMessagesWindow>  {
		return when (
			val response = chatsApi.getMessagesAround(
				conversationId = conversationId,
				anchorId = anchorId,
				olderLimit = olderLimit,
				newerLimit = newerLimit
			)
		) {
			is ChatsGetMessagesAroundResponse.Success -> {
				val items = response.items
					.map(ChatMessageItem::toDomain)
					.sortedBy(DirectChatMessage::id)
				localStore.upsertMessages(
					conversationId = conversationId,
					items = items
				)
				items.forEach { triggerAutoDownloadForMessage(it) }
				val anchorIndex = response.anchorIndex
					.takeIf { it in items.indices }
					?: items.indexOfFirst { it.id == response.anchorId }
				val resolvedAnchorIndex = anchorIndex.takeIf { it >= 0 } ?: 0
				GetDataResponse.Success(
					DirectChatAnchoredMessagesWindow(
						items = items,
						anchorMessageId = response.anchorId,
						anchorIndex = resolvedAnchorIndex,
						hasOlderMessages = response.hasOlder,
						hasNewerMessages = response.hasNewer,
						newerCachedCount = if (resolvedAnchorIndex in items.indices) {
							items.size - resolvedAnchorIndex - 1
						} else {
							0
						},
						latestCachedMessageId = items.maxOfOrNull(DirectChatMessage::id) ?: 0L,
						peerLastReadMessageId = response.peerLastReadMessageId
					)
				)
			}

            ChatsGetMessagesAroundResponse.NotFound -> GetDataResponse.Error(GetDataError.NoData)
            ChatsGetMessagesAroundResponse.Error -> {
				logger.d("ChatsRepositoryImpl.getMessagesAround", "Failure response")
				GetDataResponse.Error(error = GetDataError.Other)
			}
		}
	}

	override suspend fun getAnchoredMessagesWindow(
		conversationId: Long,
		anchorMessageId: Long,
		olderLimit: Int,
		newerLimit: Int
	): GetDataResponse<DirectChatAnchoredMessagesWindow> =
		inAccount { getAnchoredMessagesWindowInAccount(conversationId, anchorMessageId, olderLimit, newerLimit) }

	private suspend fun getAnchoredMessagesWindowInAccount(
		conversationId: Long,
		anchorMessageId: Long,
		olderLimit: Int,
		newerLimit: Int
	): GetDataResponse<DirectChatAnchoredMessagesWindow>  {
		val cached = localStore.getAnchoredMessagesWindow(
			conversationId = conversationId,
			anchorMessageId = anchorMessageId,
			olderLimit = olderLimit.coerceAtLeast(0),
			newerLimit = newerLimit.coerceAtLeast(0)
		)
		return if (cached != null && cached.items.isNotEmpty()) {
			GetDataResponse.Success(cached)
		} else {
			getMessagesAround(
				conversationId = conversationId,
				anchorId = anchorMessageId,
				olderLimit = olderLimit,
				newerLimit = newerLimit,
			)
		}
	}

    override suspend fun getVerifiedWindow(conversationId: Long, oldest: Long, newest: Long): List<DirectChatMessage> =
		inAccount { getVerifiedWindowInAccount(conversationId, oldest, newest) }

    private suspend fun getVerifiedWindowInAccount(conversationId: Long, oldest: Long, newest: Long): List<DirectChatMessage>  =
        localStore.getVerifiedWindow(conversationId, oldest, newest)

    override suspend fun getCachedMessageAnchor(conversationId: Long, messageId: Long): DirectChatAnchoredMessagesWindow? =
		inAccount { getCachedMessageAnchorInAccount(conversationId, messageId) }

    private suspend fun getCachedMessageAnchorInAccount(conversationId: Long, messageId: Long): DirectChatAnchoredMessagesWindow?  =
        localStore.getAnchoredMessagesWindow(conversationId, messageId, olderLimit = 0, newerLimit = 0)

    override suspend fun refreshLatestMessagesWindow(
		conversationId: Long,
		limit: Int
	): GetDataResponse<DirectChatMessagesPage> =
		inAccount { refreshLatestMessagesWindowInAccount(conversationId, limit) }

    private suspend fun refreshLatestMessagesWindowInAccount(
		conversationId: Long,
		limit: Int
	): GetDataResponse<DirectChatMessagesPage>  {
		return when (
			val response = chatsApi.getMessages(
				conversationId = conversationId,
				limit = limit,
				beforeId = null
			)
		) {
			is ChatsGetMessagesResponse.Success -> {
				val items = response.items
					.map(ChatMessageItem::toDomain)
					.sortedBy(DirectChatMessage::id)
				localStore.replaceLatestMessagesWindow(
					conversationId = conversationId,
					limit = limit.coerceAtLeast(1),
					items = items
				)
				GetDataResponse.Success(
					DirectChatMessagesPage(
						items = items,
						nextBeforeId = response.nextBeforeId,
						peerLastReadMessageId = response.peerLastReadMessageId
					)
				)
			}

			ChatsGetMessagesResponse.NotFound,
			ChatsGetMessagesResponse.Error -> {
				logger.d("ChatsRepositoryImpl.refreshLatestMessagesWindow", "Failure response")
				GetDataResponse.Error(error = GetDataError.Other)
			}
		}
	}

    override suspend fun forwardBatch(
        conversationId: Long,
        units: List<ChatForwardUnit>,
        key: String,
    ): ChatForwardResult =
		inAccount { forwardBatchInAccount(conversationId, units, key) }

    private suspend fun forwardBatchInAccount(
        conversationId: Long,
        units: List<ChatForwardUnit>,
        key: String,
    ): ChatForwardResult  {
        return when (val result = chatsApi.forwardBatch(conversationId, units, key)) {
            ChatsForwardBatchResponse.Unsupported -> ChatForwardResult.Unsupported
            ChatsForwardBatchResponse.Error -> ChatForwardResult.Failed
            is ChatsForwardBatchResponse.Success -> {
                if (result.messages.isEmpty() || result.messages.any { it.conversationId != conversationId }) {
                    return ChatForwardResult.Failed
                }
                localStore.upsertMessages(conversationId, result.messages.map(ChatMessageItem::toDomain))

                if (result.isPartial) ChatForwardResult.Partial else ChatForwardResult.Sent
            }
        }
    }

    override suspend fun forwardMessage(conversationId: Long, sourceId: Long, comment: Boolean, hideAuthor: Boolean, key: String): Boolean =
		inAccount { forwardMessageInAccount(conversationId, sourceId, comment, hideAuthor, key) }

    private suspend fun forwardMessageInAccount(conversationId: Long, sourceId: Long, comment: Boolean, hideAuthor: Boolean, key: String): Boolean  {
        val result = chatsApi.forwardMessage(conversationId, sourceId, comment, hideAuthor, key)
        val item = when (result) {
            is ChatsSendMessageResponse.Success -> result.message
            is ChatsSendMessageResponse.Conflict -> result.existingMessage ?: return false
            else -> return false
        }
        if (item.conversationId != conversationId) return false
        localStore.upsertMessage(item.toDomain().asSentWithClientMessageId(key))

        return true
    }

    override suspend fun searchMessages(conversationId: Long, query: String, beforeId: Long?): DirectChatMessagesPage? =
		inAccount { searchMessagesInAccount(conversationId, query, beforeId) }

    private suspend fun searchMessagesInAccount(conversationId: Long, query: String, beforeId: Long?): DirectChatMessagesPage?  {
        val page = chatsApi.searchMessages(conversationId, query, beforeId) as? ChatsGetMessagesResponse.Success ?: return null
        return DirectChatMessagesPage(items = page.items.map(ChatMessageItem::toDomain), nextBeforeId = page.nextBeforeId, peerLastReadMessageId = page.peerLastReadMessageId)
    }

	override suspend fun sendMessage(
		conversationId: Long,
		text: String,
		clientMessageId: String?,
		replyToMessageId: Long?
	): GetDataResponse<DirectChatMessage> =
		inAccount { sendMessageInAccount(conversationId, text, clientMessageId, replyToMessageId) }

	private suspend fun sendMessageInAccount(
		conversationId: Long,
		text: String,
		clientMessageId: String?,
		replyToMessageId: Long?
	): GetDataResponse<DirectChatMessage>  {
		if (conversationId <= 0L || text.isBlank()) return GetDataResponse.Error(error = GetDataError.Other)
		val key = clientMessageId?.trim()?.takeIf(String::isNotEmpty)
			?: "direct-${conversationId}-${kotlin.random.Random.nextLong().toULong()}"
		val existing = localStore.getMessageByClientMessageId(conversationId, key)
		if (existing != null && existing.id > 0L && existing.deliveryStatus == MessageDeliveryStatus.SENT) {
			return GetDataResponse.Success(existing)
		}
		val nowMs = currentTimeMillis()
		val localMessage = existing ?: DirectChatMessage(
			id = -nowMs,
			conversationId = conversationId,
			sender = DirectChatPeer(
				id = "self",
				username = null,
				name = null,
				avatarUrl = null
			),
			text = text,
			contentType = null,
			media = null,
			clientMessageId = key,
			replyToMessageId = replyToMessageId?.takeIf { it > 0L },
			replyToMessageText = null,
			isPinned = false,
			pinnedAt = null,
			pinnedByUserId = null,
			deliveryStatus = MessageDeliveryStatus.SENDING,
			createdAt = nowMs,
			updatedAt = nowMs
		)
		val staged = localStore.getOutgoingCommand(key)
		val command = (staged ?: localStore.enqueueOutgoingText(localMessage))
			?.takeIf { it.conversationId == conversationId && it.state != DirectChatOutboxState.CANCELLED }
			?: return GetDataResponse.Error(error = GetDataError.Other)
		if (staged == null) {

			outgoingRetryScheduler.enqueue()
		}
		val sent = flushOutgoingCommand(command, force = true)
		// Success means a persisted message; callers must use its deliveryStatus, not the result envelope.
		val persisted = sent ?: localStore.getMessageByClientMessageId(conversationId, key)
		return persisted?.let { GetDataResponse.Success(it) } ?: GetDataResponse.Error(error = GetDataError.Other)
	}

	override suspend fun retryPendingOutgoingMessages(
		conversationId: Long,
		limit: Int
	) =
		inAccount { retryPendingOutgoingMessagesInAccount(conversationId, limit) }

	private suspend fun retryPendingOutgoingMessagesInAccount(
		conversationId: Long,
		limit: Int
	) {
		flushPendingOutgoingMessages(limit = limit.coerceAtLeast(1))
	}

	override suspend fun flushPendingOutgoingMessages(limit: Int) =
		inAccount { flushPendingOutgoingMessagesInAccount(limit) }

	private suspend fun flushPendingOutgoingMessagesInAccount(limit: Int) {
		val nowMs = currentTimeMillis()
		localStore.getDueOutgoingCommands(
			now = nowMs,
			limit = limit.coerceAtLeast(1)
		).forEach { command -> flushOutgoingCommand(command, force = false) }
	}

	override suspend fun retryOutgoingMessage(
		conversationId: Long,
		clientMessageId: String
	) =
		inAccount { retryOutgoingMessageInAccount(conversationId, clientMessageId) }

	private suspend fun retryOutgoingMessageInAccount(
		conversationId: Long,
		clientMessageId: String
	) {
		if (conversationId <= 0L) return
		val key = clientMessageId.trim().takeIf(String::isNotEmpty) ?: return
		val command = localStore.getOutgoingCommand(key)
			?.takeIf { it.conversationId == conversationId }
			?: return
		flushOutgoingCommand(command, force = true)
	}

	private suspend fun flushOutgoingCommand(
		command: DirectChatOutboxCommand,
		force: Boolean
	): DirectChatMessage? {
		val key = command.clientMessageId.trim()
		if (key.isEmpty() || command.conversationId <= 0L) return null
		if (!command.contentType.isNullOrBlank() && command.contentType != "text") return null
		if (!tryMarkOutgoingInFlight(key)) return null
		try {
			val currentCommand = localStore.getOutgoingCommand(key) ?: return null
			if (currentCommand.state == DirectChatOutboxState.CANCELLED || currentCommand.state == DirectChatOutboxState.SENT) return null
			if (
				!force &&
				currentCommand.state != DirectChatOutboxState.QUEUED &&
				currentCommand.state != DirectChatOutboxState.FAILED &&
				currentCommand.state != DirectChatOutboxState.SENDING
			) return null
			if (!force && currentCommand.nextAttemptAt > currentTimeMillis()) return null
			val sendingCommand = localStore.markOutgoingSending(key, now = currentTimeMillis()) ?: return null
			if (sendingCommand.state == DirectChatOutboxState.CANCELLED || sendingCommand.state == DirectChatOutboxState.SENT) return null
			val response = chatsApi.sendMessage(
				conversationId = sendingCommand.conversationId,
				text = sendingCommand.text,
				clientMessageId = key,
				replyToMessageId = sendingCommand.replyToMessageId,
			)
			val self = authenticationManager?.getSelfUserIdOrNull()
			val acknowledged = when (response) {
				is ChatsSendMessageResponse.Success -> response.message.toDomain()
					.takeIf { it.matchesTextOutgoingAcknowledgement(sendingCommand, self, requestBound = true) }
				is ChatsSendMessageResponse.Conflict -> response.existingMessage?.toDomain()
					?.takeIf { it.matchesTextOutgoingAcknowledgement(sendingCommand, self, requestBound = false) }
					?: (chatsApi.getMessageByClientMessageId(sendingCommand.conversationId, key) as? ChatsGetMessageByClientMessageIdResponse.Success)
						?.message?.toDomain()
						?.takeIf { it.matchesTextOutgoingAcknowledgement(sendingCommand, self, requestBound = true) }
				ChatsSendMessageResponse.NotFound, ChatsSendMessageResponse.Error -> null
			}
			if (acknowledged != null) {
				val sent = localStore.markOutgoingSent(key, acknowledged.asSentWithClientMessageId(key), now = currentTimeMillis())

				return sent
			}
			markOutgoingFailedWithBackoff(key, sendingCommand, "No matching server acknowledgement")
			return null
		} catch (t: Throwable) {
			if (t is CancellationException) throw t
			logger.d("ChatsRepositoryImpl.retryPendingOutgoing", "Exception: ${t.message}")
			markOutgoingFailedWithBackoff(
				clientMessageId = key,
				command = localStore.getOutgoingCommand(key) ?: command,
				error = t.message
			)
			return null
		} finally {
			withContext(NonCancellable) { unmarkOutgoingInFlight(key) }
		}
	}

	private suspend fun tryMarkOutgoingInFlight(clientMessageId: String): Boolean {
		if (clientMessageId.isBlank()) return true
		return outgoingMutex.withLock {
			if (clientMessageId in inFlightOutgoingClientMessageIds) {
				false
			} else {
				inFlightOutgoingClientMessageIds.add(clientMessageId)
				true
			}
		}
	}

	private suspend fun unmarkOutgoingInFlight(clientMessageId: String) {
		if (clientMessageId.isBlank()) return
		outgoingMutex.withLock {
			inFlightOutgoingClientMessageIds.remove(clientMessageId)
		}
	}

	private fun DirectChatMessage.asSentWithClientMessageId(clientMessageId: String): DirectChatMessage {
		return if (this.clientMessageId.isNullOrBlank() && clientMessageId.isNotBlank()) {
			copy(
				clientMessageId = clientMessageId,
				deliveryStatus = MessageDeliveryStatus.SENT
			)
		} else {
			copy(deliveryStatus = MessageDeliveryStatus.SENT)
		}
	}

	private suspend fun markOutgoingFailedWithBackoff(
		clientMessageId: String,
		command: DirectChatOutboxCommand,
		error: String?
	) {
		val attempt = command.attemptCount.coerceAtLeast(0) + 1
		val delayMs = minOf(5 * 60_000L, 1_000L * (1L shl attempt.coerceAtMost(8)))
		val nowMs = currentTimeMillis()
		localStore.markOutgoingFailed(
			clientMessageId = clientMessageId,
			error = error,
			nextAttemptAt = nowMs + delayMs,
			now = nowMs
		)
	}


	override suspend fun deleteMessage(conversationId: Long, messageId: Long): UpdateDataResponse =
		inAccount { deleteMessageInAccount(conversationId, messageId) }

	private suspend fun deleteMessageInAccount(conversationId: Long, messageId: Long): UpdateDataResponse  {
		if (conversationId <= 0L || messageId <= 0L) return UpdateDataResponse.Failure()
		return when (val response = chatsApi.deleteMessage(conversationId = conversationId, messageId = messageId)) {
			is ChatsDeleteMessageResponse.Success -> {
				localStore.deleteMessage(conversationId = conversationId, messageId = messageId)
				response.readState?.let { state ->
					localStore.applyReadState(state.toDomain())
				}
				UpdateDataResponse.Success()
			}

			ChatsDeleteMessageResponse.Forbidden,
			ChatsDeleteMessageResponse.NotFound,
			ChatsDeleteMessageResponse.Error -> {
				logger.d("ChatsRepositoryImpl.deleteMessage", "Failure response")
				UpdateDataResponse.Failure()
			}
		}
	}

	override suspend fun deleteMessagesBatch(conversationId: Long, messageIds: List<Long>): GetDataResponse<List<Long>> =
		inAccount { deleteMessagesBatchInAccount(conversationId, messageIds) }

	private suspend fun deleteMessagesBatchInAccount(conversationId: Long, messageIds: List<Long>): GetDataResponse<List<Long>>  {
		val validIds = messageIds.filter { it > 0L }.distinct()
		if (conversationId <= 0L || validIds.isEmpty()) return GetDataResponse.Error(error = GetDataError.Other)
		return when (val response = chatsApi.deleteMessagesBatch(conversationId = conversationId, messageIds = validIds)) {
			is me.floow.domain.api.models.ChatsDeleteMessagesBatchResponse.Success -> {
				val deleted = response.deletedMessageIds.intersect(validIds.toSet())
                if (deleted.isNotEmpty()) localStore.deleteMessages(conversationId, deleted.toList())
				response.readState?.let { state ->
					localStore.applyReadState(state.toDomain())
				}
				GetDataResponse.Success(deleted.toList())
			}

			me.floow.domain.api.models.ChatsDeleteMessagesBatchResponse.Forbidden,
			me.floow.domain.api.models.ChatsDeleteMessagesBatchResponse.NotFound,
			me.floow.domain.api.models.ChatsDeleteMessagesBatchResponse.Error -> {
				logger.d("ChatsRepositoryImpl.deleteMessagesBatch", "Failure response")
				GetDataResponse.Error(error = GetDataError.Other)
			}
		}
	}

	override suspend fun updateMessage(
		conversationId: Long,
		messageId: Long,
		text: String
	): GetDataResponse<DirectChatMessage> =
		inAccount { updateMessageInAccount(conversationId, messageId, text) }

	private suspend fun updateMessageInAccount(
		conversationId: Long,
		messageId: Long,
		text: String
	): GetDataResponse<DirectChatMessage>  {
		if (conversationId <= 0L || messageId <= 0L || text.isBlank()) {
			return GetDataResponse.Error(error = GetDataError.Other)
		}
		return when (
			val response = chatsApi.updateMessage(
				conversationId = conversationId,
				messageId = messageId,
				text = text
			)
		) {
			is ChatsUpdateMessageResponse.Success -> {
				val message = response.message.toDomain()
				localStore.upsertMessage(message)
				GetDataResponse.Success(message)
			}

			ChatsUpdateMessageResponse.Forbidden,
			ChatsUpdateMessageResponse.NotFound,
			ChatsUpdateMessageResponse.Error -> {
				logger.d("ChatsRepositoryImpl.updateMessage", "Failure response")
				GetDataResponse.Error(error = GetDataError.Other)
			}
		}
	}

    private val pinWrites = Mutex()
    private val pinRevision = mutableMapOf<Long, Long>()

    private suspend fun applyPinUpdate(message: DirectChatMessage) = pinWrites.withLock {
        localStore.upsertMessage(message)
        pinRevision[message.conversationId] = (pinRevision[message.conversationId] ?: 0L) + 1
    }

	override suspend fun getPinnedMessages(
		conversationId: Long,
		limit: Int
	): GetDataResponse<List<DirectChatMessage>> =
		inAccount { getPinnedMessagesInAccount(conversationId, limit) }

	private suspend fun getPinnedMessagesInAccount(
		conversationId: Long,
		limit: Int
	): GetDataResponse<List<DirectChatMessage>>  {
		if (conversationId <= 0L) {
			return GetDataResponse.Error(error = GetDataError.Other)
		}
        val startedAt = pinWrites.withLock { pinRevision[conversationId] ?: 0L }
        return when (val response = chatsApi.getPinnedMessages(conversationId = conversationId, limit = limit)) {
			is ChatsGetPinnedMessagesResponse.Success -> {
				val messages = response.items.map(ChatMessageItem::toDomain)
                pinWrites.withLock {
                    if (startedAt == (pinRevision[conversationId] ?: 0L)) {
                        localStore.replacePinnedMessages(conversationId, messages)
                    }
                }
                GetDataResponse.Success(messages)
			}

			ChatsGetPinnedMessagesResponse.NotFound,
			ChatsGetPinnedMessagesResponse.Error -> {
				logger.d("ChatsRepositoryImpl.getPinnedMessages", "Failure response")
				val cached = localStore.getPinnedMessages(
					conversationId = conversationId,
					limit = limit.coerceAtLeast(1)
				)
				if (cached.isNotEmpty()) {
					GetDataResponse.Success(cached)
				} else {
					GetDataResponse.Error(error = GetDataError.Other)
				}
			}
		}
	}

	override suspend fun setMessagePinned(
		conversationId: Long,
		messageId: Long,
		isPinned: Boolean
	): GetDataResponse<DirectChatMessage> =
		inAccount { setMessagePinnedInAccount(conversationId, messageId, isPinned) }

	private suspend fun setMessagePinnedInAccount(
		conversationId: Long,
		messageId: Long,
		isPinned: Boolean
	): GetDataResponse<DirectChatMessage>  {
		if (conversationId <= 0L || messageId <= 0L) {
			return GetDataResponse.Error(error = GetDataError.Other)
		}

		return if (isPinned) {
			when (val response = chatsApi.pinMessage(conversationId = conversationId, messageId = messageId)) {
				is ChatsPinMessageResponse.Success -> {
					val message = response.message.toDomain()
					applyPinUpdate(message)
					GetDataResponse.Success(message)
				}

                ChatsPinMessageResponse.Conflict -> GetDataResponse.Error(GetDataError.LimitExceeded)
                ChatsPinMessageResponse.NotFound,
                ChatsPinMessageResponse.Error -> {
					logger.d("ChatsRepositoryImpl.setMessagePinned", "Failure response pinned=true")
					GetDataResponse.Error(error = GetDataError.Other)
				}
			}
		} else {
			when (val response = chatsApi.unpinMessage(conversationId = conversationId, messageId = messageId)) {
				is ChatsUnpinMessageResponse.Success -> {
					val message = response.message.toDomain()
					applyPinUpdate(message)
					GetDataResponse.Success(message)
				}

				ChatsUnpinMessageResponse.NotFound,
				ChatsUnpinMessageResponse.Error -> {
					logger.d("ChatsRepositoryImpl.setMessagePinned", "Failure response pinned=false")
					GetDataResponse.Error(error = GetDataError.Other)
				}
			}
		}
	}

	override suspend fun storeOutgoingOptimisticMessage(message: DirectChatMessage) =
		inAccount { storeOutgoingOptimisticMessageInAccount(message) }

	private suspend fun storeOutgoingOptimisticMessageInAccount(message: DirectChatMessage) {
		val normalizedContentType = message.contentType?.trim()?.takeIf(String::isNotEmpty)
		val media = message.media
		val localPath = media?.localPath?.trim()?.takeIf(String::isNotEmpty)
		if (!message.clientMessageId.isNullOrBlank() && localPath != null) {
			val effectiveMime = if (media.mimeType.isBlank() || media.mimeType.equals("application/octet-stream", ignoreCase = true)) {
				resolveMimeFromPath(localPath)
			} else {
				media.mimeType
			}
			localStore.enqueueOutgoingMedia(
				message = message,
				localFilePath = localPath,
				mediaMimeType = effectiveMime,
				mediaSizeBytes = media.sizeBytes,
				mediaDurationMs = media.durationMs,
				mediaWidth = media.width,
				mediaHeight = media.height,
				mediaWaveform = media.waveform?.joinToString(","),
				groupId = media.groupId ?: message.groupId,
				mediaPosition = media.position
			)
		} else if (
			!message.clientMessageId.isNullOrBlank() &&
			(normalizedContentType == null || normalizedContentType == "text")
		) {
			val command = localStore.enqueueOutgoingText(message)
			if (command?.state == DirectChatOutboxState.QUEUED) outgoingRetryScheduler.enqueue()
		} else {
			localStore.upsertMessage(message)
		}
	}

	override suspend fun deleteLocalMessage(conversationId: Long, messageId: Long) =
		inAccount { deleteLocalMessageInAccount(conversationId, messageId) }

	private suspend fun deleteLocalMessageInAccount(conversationId: Long, messageId: Long) {
		localStore.deleteMessage(conversationId = conversationId, messageId = messageId)
	}

	override suspend fun deleteLocalMessageByClientMessageId(
		conversationId: Long,
		clientMessageId: String
	) =
		inAccount { deleteLocalMessageByClientMessageIdInAccount(conversationId, clientMessageId) }

	private suspend fun deleteLocalMessageByClientMessageIdInAccount(
		conversationId: Long,
		clientMessageId: String
	) {
		localStore.deleteMessageByClientMessageId(
			conversationId = conversationId,
			clientMessageId = clientMessageId
		)
	}

	override suspend fun applyLocalPinnedState(
		conversationId: Long,
		messageId: Long,
		isPinned: Boolean,
		pinnedAt: Long?,
		pinnedByUserId: String?
	): DirectChatMessage? =
		inAccount { applyLocalPinnedStateInAccount(conversationId, messageId, isPinned, pinnedAt, pinnedByUserId) }

	private suspend fun applyLocalPinnedStateInAccount(
		conversationId: Long,
		messageId: Long,
		isPinned: Boolean,
		pinnedAt: Long?,
		pinnedByUserId: String?
	): DirectChatMessage?  {
		return localStore.setMessagePinned(
			conversationId = conversationId,
			messageId = messageId,
			isPinned = isPinned,
			pinnedAt = pinnedAt,
			pinnedByUserId = pinnedByUserId
		)
	}

	override suspend fun markReadUpTo(conversationId: Long, messageId: Long): GetDataResponse<DirectChatReadState> =
		inAccount { markReadUpToInAccount(conversationId, messageId) }

	private suspend fun markReadUpToInAccount(conversationId: Long, messageId: Long): GetDataResponse<DirectChatReadState>  {
		return when (
			val response = chatsApi.markReadUpTo(
				conversationId = conversationId,
				messageId = messageId
			)
		) {
			is ChatsMarkReadUpToResponse.Success -> {
				val readState = response.readState.toDomain()
				localStore.applyReadState(readState)
				GetDataResponse.Success(readState)
			}

            ChatsMarkReadUpToResponse.NotFound -> GetDataResponse.Error(GetDataError.NoData)
            ChatsMarkReadUpToResponse.Error -> {
				logger.d("ChatsRepositoryImpl.markReadUpTo", "Failure response")
				GetDataResponse.Error(error = GetDataError.Other)
			}
		}
	}

	override suspend fun applyLocalReadUpTo(
		conversationId: Long,
		messageId: Long
	): DirectChatReadState? =
		inAccount { applyLocalReadUpToInAccount(conversationId, messageId) }

	private suspend fun applyLocalReadUpToInAccount(
		conversationId: Long,
		messageId: Long
	): DirectChatReadState?  {
		if (conversationId <= 0L || messageId <= 0L) return null
		return localStore.applyLocalReadUpTo(
			conversationId = conversationId,
			messageId = messageId
		)
	}

	override suspend fun applyPeerLastReadUpTo(
		conversationId: Long,
		messageId: Long
	) =
		inAccount { applyPeerLastReadUpToInAccount(conversationId, messageId) }

	private suspend fun applyPeerLastReadUpToInAccount(
		conversationId: Long,
		messageId: Long
	) {
		if (conversationId <= 0L || messageId <= 0L) return
		localStore.applyPeerLastReadUpTo(
			conversationId = conversationId,
			messageId = messageId
		)
	}

	override suspend fun updateLocalMessageDeliveryStatus(
		conversationId: Long,
		messageId: Long,
		status: me.floow.domain.models.MessageDeliveryStatus
	) =
		inAccount { updateLocalMessageDeliveryStatusInAccount(conversationId, messageId, status) }

	private suspend fun updateLocalMessageDeliveryStatusInAccount(
		conversationId: Long,
		messageId: Long,
		status: me.floow.domain.models.MessageDeliveryStatus
	) {
		if (conversationId <= 0L || messageId <= 0L) return
		localStore.updateMessageDeliveryStatus(
			conversationId = conversationId,
			messageId = messageId,
			deliveryStatus = status
		)
	}

	override suspend fun updateLocalMessageDeliveryStatusByClientMessageId(
		conversationId: Long,
		clientMessageId: String,
		status: me.floow.domain.models.MessageDeliveryStatus
	) =
		inAccount { updateLocalMessageDeliveryStatusByClientMessageIdInAccount(conversationId, clientMessageId, status) }

	private suspend fun updateLocalMessageDeliveryStatusByClientMessageIdInAccount(
		conversationId: Long,
		clientMessageId: String,
		status: me.floow.domain.models.MessageDeliveryStatus
	) {
		if (conversationId <= 0L) return
		val normalizedClientMessageId = clientMessageId.trim()
		if (normalizedClientMessageId.isEmpty()) return
		localStore.updateMessageDeliveryStatusByClientMessageId(
			conversationId = conversationId,
			clientMessageId = normalizedClientMessageId,
			deliveryStatus = status
		)
	}

	override suspend fun deleteConversation(
		conversationId: Long,
		forEveryone: Boolean
	): UpdateDataResponse =
		inAccount { deleteConversationInAccount(conversationId, forEveryone) }

	private suspend fun deleteConversationInAccount(
		conversationId: Long,
		forEveryone: Boolean
	): UpdateDataResponse  {
		if (conversationId <= 0L) return UpdateDataResponse.Failure()
		return when (chatsApi.deleteConversation(conversationId = conversationId, forEveryone = forEveryone)) {
			ChatsDeleteConversationResponse.Success -> {
                localStore.deleteConversation(conversationId)

                UpdateDataResponse.Success()
            }
			ChatsDeleteConversationResponse.NotFound,
			ChatsDeleteConversationResponse.Error -> {
				logger.d("ChatsRepositoryImpl.deleteConversation", "Failure response from backend")
				UpdateDataResponse.Failure()
			}
		}
	}

	override suspend fun sendTyping(
		conversationId: Long,
		isTyping: Boolean,
		action: String
	): UpdateDataResponse =
		inAccount { sendTypingInAccount(conversationId, isTyping, action) }

	private suspend fun sendTypingInAccount(
		conversationId: Long,
		isTyping: Boolean,
		action: String
	): UpdateDataResponse  {
		if (conversationId <= 0L) return UpdateDataResponse.Failure()
		return when (chatsApi.sendTyping(conversationId = conversationId, isTyping = isTyping, action = action)) {
			ChatsTypingResponse.Success -> UpdateDataResponse.Success()
			ChatsTypingResponse.NotFound,
			ChatsTypingResponse.Error -> {
				logger.d("ChatsRepositoryImpl.sendTyping", "Failure response")
				UpdateDataResponse.Failure()
			}
		}
	}

	override fun subscribeConversation(
		conversationId: Long,
		afterSeq: Long,
		replayLimit: Int
	): Flow<DirectChatRealtimeEvent> {
		return accountFlow { chatsRealtimeApi.subscribeConversation(
			conversationId = conversationId,
			afterSeq = afterSeq,
			replayLimit = replayLimit
		).map { event -> mapRealtimeEvent(event) } }
	}

	override fun subscribeConversationWithCheckpoint(
		accountId: String,
		conversationId: Long,
		afterSeq: Long,
		replayLimit: Int,
	): Flow<DirectChatRealtimeEvent> = accountFlow { flow {
		check(authenticationManager == null || authenticationManager.getSelfUserIdOrNull() == accountId)
		val checkpoint = localStore.timelineCheckpoint(accountId, conversationId)
		chatsRealtimeApi.subscribeConversationWithCheckpoint(
			accountId = accountId,
			conversationId = conversationId,
			afterSeq = afterSeq,
			replayLimit = replayLimit,
			afterEventSeq = checkpoint,
			onCheckpoint = { localStore.saveTimelineCheckpoint(accountId, conversationId, it) },
			onReset = reset@{ seq ->
				val snapshot = chatsApi.getConversationInitial(
					conversationId = conversationId, messageLimit = 100, includePins = true,
				) as? ChatsGetConversationInitialResponse.Success ?: return@reset false
				val conversation = snapshot.conversation.toDomain()
				if (conversation.id != conversationId) return@reset false
				val items = (snapshot.items + snapshot.pinnedItems).map(ChatMessageItem::toDomain)
				localStore.replaceTimelineSnapshot(accountId, conversation, items, seq)

				true
			},
		).collect { event -> emit(mapRealtimeEvent(event)) }
	} }

	// One publisher across every app consumer, explicitly rebuilt on a new session.
	private data class AccountEvent(val session: AccountWork.Session?, val event: DirectChatRealtimeEvent)
	private fun globalEvents(session: AccountWork.Session?): Flow<AccountEvent> =
		accountFlow {
			if (accountWork != null && accountWork.currentSession() != session) emptyFlow()
			else chatsRealtimeApi.subscribeAllConversations(afterSeq = 0L)
				.map { event -> AccountEvent(session, mapRealtimeEvent(event)) }
		}

	@OptIn(ExperimentalCoroutinesApi::class)
	private val allConversationsRealtime = (
		accountWork?.sessions?.flatMapLatest { session ->
			if (session != null) globalEvents(session) else emptyFlow()
		} ?: globalEvents(null)
		).buffer(0).shareIn(CoroutineScope(SupervisorJob() + Dispatchers.Default), SharingStarted.WhileSubscribed())

	override fun subscribeAllConversations(
		afterSeq: Long,
		replayLimit: Int
	): Flow<DirectChatRealtimeEvent> = allConversationsRealtime
		.filter { accountWork == null || it.session == accountWork.currentSession() }
		.map { it.event }

	private suspend fun mapRealtimeEvent(event: ChatsRealtimeEvent): DirectChatRealtimeEvent {
		return when (event) {
			is ChatsRealtimeEvent.Hello -> DirectChatRealtimeEvent.Hello(
				conversationId = event.conversationId,
				eventId = event.eventId,
				seq = event.seq,
				lastReadMessageId = event.lastReadMessageId,
				unreadCount = event.unreadCount,
				firstUnreadId = event.firstUnreadId,
				maxMessageId = event.maxMessageId,
				readStateVersion = event.readStateVersion,
				peerLastReadMessageId = event.peerLastReadMessageId
			).also {
				applyReadState(event)
			}

			is ChatsRealtimeEvent.MessageCreated -> DirectChatRealtimeEvent.MessageCreated(
				conversationId = event.conversationId,
				eventId = event.eventId,
				message = event.message.toDomain(),
				seq = event.seq,
				lastReadMessageId = event.lastReadMessageId,
				unreadCount = event.unreadCount,
				firstUnreadId = event.firstUnreadId,
				maxMessageId = event.maxMessageId,
				readStateVersion = event.readStateVersion,
				isMuted = event.isMuted,
				isReplay = event.isReplay
			).also {
				val domainMessage = event.message.toDomain()
				localStore.upsertMessage(domainMessage)
				triggerAutoDownloadForMessage(domainMessage)
				applyReadState(event)

			}

			is ChatsRealtimeEvent.ReadUpToUpdated -> DirectChatRealtimeEvent.ReadUpToUpdated(
				conversationId = event.conversationId,
				eventId = event.eventId,
				actorUserId = event.actorUserId,
				actorLastReadMessageId = event.actorLastReadMessageId,
				seq = event.seq,
				lastReadMessageId = event.lastReadMessageId,
				unreadCount = event.unreadCount,
				firstUnreadId = event.firstUnreadId,
				maxMessageId = event.maxMessageId,
				readStateVersion = event.readStateVersion
			).also {
				applyReadState(event)
					event.actorLastReadMessageId
						.takeIf { it != null && it > 0L }
						?.let { messageId ->
					localStore.applyPeerLastReadUpTo(
						conversationId = event.conversationId,
						messageId = messageId,
						actorUserId = event.actorUserId,
					)
				}

			}

			is ChatsRealtimeEvent.MessageDeleted -> DirectChatRealtimeEvent.MessageDeleted(
				conversationId = event.conversationId,
				eventId = event.eventId,
				deletedMessageId = event.deletedMessageId,
				actorUserId = event.actorUserId,
				seq = event.seq,
				lastReadMessageId = event.lastReadMessageId,
				unreadCount = event.unreadCount,
				firstUnreadId = event.firstUnreadId,
				maxMessageId = event.maxMessageId,
				readStateVersion = event.readStateVersion
			).also {
				localStore.deleteMessage(
					conversationId = event.conversationId,
					messageId = event.deletedMessageId
				)
				applyReadState(event)

			}

			is ChatsRealtimeEvent.MessageUpdated -> DirectChatRealtimeEvent.MessageUpdated(
				conversationId = event.conversationId,
				eventId = event.eventId,
				message = event.message.toDomain(),
				seq = event.seq,
				lastReadMessageId = event.lastReadMessageId,
				unreadCount = event.unreadCount,
				firstUnreadId = event.firstUnreadId,
				maxMessageId = event.maxMessageId,
				readStateVersion = event.readStateVersion
			).also {
				localStore.upsertMessage(event.message.toDomain())
				applyReadState(event)

			}

			is ChatsRealtimeEvent.MessagePinnedUpdated -> DirectChatRealtimeEvent.MessagePinnedUpdated(
				conversationId = event.conversationId,
				eventId = event.eventId,
				message = event.message.toDomain(),
				pinnedMessageId = event.pinnedMessageId,
				isPinned = event.isPinned,
				pinnedAt = event.pinnedAt,
				pinnedByUserId = event.pinnedByUserId,
				actorUserId = event.actorUserId,
				seq = event.seq,
				lastReadMessageId = event.lastReadMessageId,
				unreadCount = event.unreadCount,
				firstUnreadId = event.firstUnreadId,
				maxMessageId = event.maxMessageId,
				readStateVersion = event.readStateVersion
			).also {
                applyPinUpdate(it.message.copy(
                    isPinned = event.isPinned,
                    pinnedAt = event.pinnedAt,
                    pinnedByUserId = event.pinnedByUserId,
                ))
				applyReadState(event)
			}

			is ChatsRealtimeEvent.Typing -> DirectChatRealtimeEvent.Typing(
				conversationId = event.conversationId,
				eventId = event.eventId,
				actorUserId = event.actorUserId,
				isTyping = event.isTyping,
				action = event.action,
				typingTtlMs = event.typingTtlMs,
				seq = event.seq,
				lastReadMessageId = event.lastReadMessageId,
				unreadCount = event.unreadCount,
				firstUnreadId = event.firstUnreadId,
				maxMessageId = event.maxMessageId,
				readStateVersion = event.readStateVersion
			)

			is ChatsRealtimeEvent.ConversationDeleted -> {
				localStore.deleteConversation(event.conversationId)
				DirectChatRealtimeEvent.ConversationDeleted(
					conversationId = event.conversationId,
					actorUserId = event.actorUserId
				)
			}

			is ChatsRealtimeEvent.ResyncRequired -> DirectChatRealtimeEvent.ResyncRequired(
				conversationId = event.conversationId,
				eventId = event.eventId,
				seq = event.seq,
				lastReadMessageId = event.lastReadMessageId,
				unreadCount = event.unreadCount,
				firstUnreadId = event.firstUnreadId,
				maxMessageId = event.maxMessageId,
				readStateVersion = event.readStateVersion
			)
		}
	}

	private suspend fun applyReadState(event: ChatsRealtimeEvent) {
		localStore.applyReadState(
			DirectChatReadState(
				conversationId = event.conversationId,
				lastReadMessageId = event.lastReadMessageId,
				unreadCount = event.unreadCount,
				firstUnreadId = event.firstUnreadId,
				maxMessageId = event.maxMessageId,
				readStateVersion = event.readStateVersion
			)
		)
	}
}

private fun ChatConversationItem.toDomain(): DirectChatConversation {
	return DirectChatConversation(
		id = id,
		kind = kind,
		peer = peer.toDomain(),
		lastMessage = lastMessage?.toDomain(),
		unreadCount = unreadCount,
		lastReadMessageId = lastReadMessageId,
		firstUnreadId = firstUnreadId,
		readStateVersion = readStateVersion,
		peerLastReadMessageId = peerLastReadMessageId,
		isMuted = isMuted,
		isPinned = isPinned,
		pinnedAt = pinnedAt,
		createdAt = createdAt,
		updatedAt = updatedAt
	)
}

private fun ChatReadStateItem.toDomain(): DirectChatReadState {
	return DirectChatReadState(
		conversationId = conversationId,
		lastReadMessageId = lastReadMessageId,
		unreadCount = unreadCount,
		firstUnreadId = firstUnreadId,
		maxMessageId = maxMessageId,
		readStateVersion = readStateVersion
	)
}

private fun ChatMessageItem.toDomain(): DirectChatMessage {
	return DirectChatMessage(
		id = id,
		conversationId = conversationId,
		sender = sender.toDomain(),
		text = text,
		contentType = contentType,
		media = media?.toDomain(),
		clientMessageId = clientMessageId,
		replyToMessageId = replyToMessageId,
		replyToMessageText = replyToMessageText,
		forwardedFrom = forwardedFrom,
		forwardedUserId = forwardedUserId,
		isPinned = isPinned,
		pinnedAt = pinnedAt,
		pinnedByUserId = pinnedByUserId,
		createdAt = createdAt,
		updatedAt = updatedAt,
		groupId = groupId ?: media?.groupId,
		position = if (position > 0) position else (media?.position ?: 0)
	)
}

private fun me.floow.domain.api.models.ChatMessageMediaItem.toDomain(): DirectChatMessageMedia {
	return DirectChatMessageMedia(
		url = url,
		objectKey = objectKey,
		mimeType = mimeType,
		sizeBytes = sizeBytes,
		durationMs = durationMs,
		width = width,
		height = height,
		thumbnailUrl = thumbnailUrl,
		waveform = waveform
	)
}

private fun me.floow.domain.api.models.ChatUserItem.toDomain(): DirectChatPeer {
	return DirectChatPeer(
		id = id,
		username = username,
		name = name,
		avatarUrl = avatar,
		avatarThumb = avatarThumb
	)
}

private fun resolveMimeFromPath(path: String?): String {
	if (path.isNullOrBlank()) return "application/octet-stream"
	val cleanPath = path.substringBefore('?').substringBefore('#')
	val ext = cleanPath.substringAfterLast('.', "").lowercase()
	return when (ext) {
		"jpg", "jpeg" -> "image/jpeg"
		"png" -> "image/png"
		"webp" -> "image/webp"
		"mp4" -> "video/mp4"
		"m4a" -> "audio/mp4"
		"aac" -> "audio/aac"
		"ogg", "opus" -> "audio/ogg"
		else -> "application/octet-stream"
	}
}
