package me.floow.database.localstore

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import me.floow.database.AppDatabase
import me.floow.database.withTransaction
import me.floow.domain.utils.currentTimeMillis
import me.floow.database.dao.DirectChatsDao
import me.floow.database.dbo.DirectChatConversationEntity
import me.floow.database.dbo.DirectChatMessageEntity
import me.floow.database.dbo.DirectChatOutboxCommandEntity
import me.floow.database.dbo.DirectChatProgressEntity
import me.floow.database.dbo.DirectChatReadStateEntity
import me.floow.domain.cache.DirectChatsLocalStore
import me.floow.domain.models.DirectChatAnchoredMessagesWindow
import me.floow.domain.models.DirectChatConversation
import me.floow.domain.models.DirectChatMessage
import me.floow.domain.models.DirectChatMessageMedia
import me.floow.domain.models.DirectChatMessagesPage
import me.floow.domain.models.DirectChatOutboxCommand
import me.floow.domain.models.DirectChatOutboxState
import me.floow.domain.models.DirectChatPeer
import me.floow.domain.models.DirectChatReadState
import me.floow.domain.models.DirectChatUploadStage
import me.floow.domain.models.MessageDeliveryStatus

class DirectChatsLocalStoreImpl(
	private val database: AppDatabase,
	private val dao: DirectChatsDao
) : DirectChatsLocalStore {
	override suspend fun getConversationByPeerId(peerUserId: String): DirectChatConversation? =
		peerUserId.takeIf(String::isNotBlank)?.let { dao.getConversationByPeerId(it)?.toDomain() }

	override fun observeConversations(): Flow<List<DirectChatConversation>> =
		dao.observeConversations().map { entities -> entities.map { it.toDomain() } }

	override fun observeLocalReadStates(): Flow<Map<Long, DirectChatReadState>> {
		return dao.observeReadStates().map { entities ->
			entities.associate { entity ->
				entity.conversationId to DirectChatReadState(
					conversationId = entity.conversationId,
					lastReadMessageId = entity.lastReadMessageId,
					unreadCount = entity.unreadCount.coerceAtLeast(0),
					firstUnreadId = entity.firstUnreadId,
					maxMessageId = entity.maxMessageId,
					readStateVersion = entity.readStateVersion,
				)
			}
		}
	}

	override suspend fun getConversations(limit: Int, offset: Int): List<DirectChatConversation> {
		return dao.getConversations(limit = limit, offset = offset).map { it.toDomain() }
	}

	override suspend fun upsertConversations(items: List<DirectChatConversation>) {
		if (items.isEmpty()) return
		database.withTransaction {
			items.forEach { item ->
				upsertMergedConversation(item.toEntity())
				storeReadProjection(item.toReadState())
			}
		}
	}

	override suspend fun upsertConversation(item: DirectChatConversation) {
		database.withTransaction {
			upsertMergedConversation(item.toEntity())
			storeReadProjection(item.toReadState())
		}
	}

	private fun DirectChatConversation.toReadState() = DirectChatReadState(
		conversationId = id,
		lastReadMessageId = lastReadMessageId,
		unreadCount = unreadCount,
		firstUnreadId = firstUnreadId,
		maxMessageId = lastMessage?.id ?: 0L,
		readStateVersion = readStateVersion,
	)

	private suspend fun storeReadProjection(incoming: DirectChatReadState) {
		val conversation = dao.getConversationById(incoming.conversationId)
		val current = dao.getReadState(incoming.conversationId)
		val decision = resolveReadProjection(incoming, current, conversation?.lastReadMessageId ?: 0L)
		val cursor = decision.cursor
		val version = decision.version
		val useIncoming = decision.useIncoming
		val unread = when {
			useIncoming -> incoming.unreadCount
			decision.keepKnownUnread && current != null -> current.unreadCount
			conversation != null -> dao.getUnreadIncomingCount(incoming.conversationId, conversation.peerId, cursor)
			else -> current?.unreadCount ?: 0
		}.coerceAtLeast(0)
		val first = when {
			useIncoming -> incoming.firstUnreadId
			decision.keepKnownUnread && current != null -> current.firstUnreadId
			conversation != null -> dao.getFirstUnreadIncomingMessageId(incoming.conversationId, conversation.peerId, cursor)
			else -> current?.firstUnreadId
		}?.takeIf { it > cursor && unread > 0 }
		val merged = DirectChatReadStateEntity(incoming.conversationId, cursor, unread, first,
			maxOf(incoming.maxMessageId, current?.maxMessageId ?: 0L, cursor), version, now())
		dao.upsertReadState(merged)
		dao.applyConversationReadState(incoming.conversationId, cursor, unread)
	}

	private suspend fun upsertMergedConversation(incoming: DirectChatConversationEntity) {
		val existing = dao.getConversationById(incoming.id)
		val pending = dao.getLastPendingMessage(incoming.id)
		val merged = incoming.copy(
			peerAvatarThumb = resolveMergedThumb(
				newUrl = incoming.peerAvatarUrl,
				newThumb = incoming.peerAvatarThumb,
				cachedUrl = existing?.peerAvatarUrl,
				cachedThumb = existing?.peerAvatarThumb,
			),
			lastMessageMediaThumbnailUrl = incoming.lastMessageMediaThumbnailUrl
				?: existing?.takeIf { it.lastMessageId == incoming.lastMessageId }?.lastMessageMediaThumbnailUrl,
			isPinned = existing?.isPinned == true || incoming.isPinned,
			pinnedAt = existing?.pinnedAt ?: incoming.pinnedAt,
			updatedAt = maxOf(incoming.updatedAt, existing?.updatedAt ?: incoming.updatedAt),
			lastReadMessageId = maxOf(existing?.lastReadMessageId ?: 0L, incoming.lastReadMessageId),
			peerLastReadMessageId = maxOf(existing?.peerLastReadMessageId ?: 0L, incoming.peerLastReadMessageId ?: 0L)
				.takeIf { it > 0L },
		)
		dao.upsertConversation(if (pending == null) merged else merged.withLastMessage(pending))
	}

	override suspend fun getConversationById(conversationId: Long): DirectChatConversation? {
		return dao.getConversationById(conversationId)?.toDomain()
	}

	override suspend fun setConversationPinned(
		conversationId: Long,
		isPinned: Boolean,
		pinnedAt: Long?
	): DirectChatConversation? {
		if (conversationId <= 0L) return null
		val resolvedPinnedAt = if (isPinned) pinnedAt ?: now() else null
		dao.setConversationPinned(
			conversationId = conversationId,
			isPinned = isPinned,
			pinnedAt = resolvedPinnedAt,
		)
		return dao.getConversationById(conversationId)?.toDomain()
	}

	override fun observeMessages(
		conversationId: Long,
		limit: Int
	): Flow<DirectChatMessagesPage> {
		val sanitizedLimit = limit.coerceAtLeast(1)
		return dao.observeMessagesDesc(
			conversationId = conversationId,
			limit = sanitizedLimit
		).map { descItems ->
			val ascendingItems = descItems
				.asReversed()
				.map { entity -> entity.toDomain() }
			val nextBeforeId = if (descItems.size == sanitizedLimit) {
				descItems.lastOrNull()?.id?.takeIf { it > 0L }
			} else {
				null
			}
			DirectChatMessagesPage(
				items = ascendingItems,
				nextBeforeId = nextBeforeId,
				peerLastReadMessageId = null
			)
		}
	}

	override suspend fun getMessages(
		conversationId: Long,
		limit: Int,
		beforeId: Long?
	): DirectChatMessagesPage {
		val sanitizedLimit = limit.coerceAtLeast(1)
		val boundary = beforeId ?: 0L
		val descItems = dao.getMessagesDesc(
			conversationId = conversationId,
			beforeId = boundary,
			limit = sanitizedLimit
		)
		val ascendingItems = descItems
			.asReversed()
			.map { entity -> entity.toDomain() }
		val nextBeforeId = if (descItems.size == sanitizedLimit) {
			descItems.lastOrNull()?.id?.takeIf { it > 0L }
		} else {
			null
		}
		return DirectChatMessagesPage(
			items = ascendingItems,
			nextBeforeId = nextBeforeId,
			peerLastReadMessageId = dao.getConversationById(conversationId)?.peerLastReadMessageId
		)
	}

    override suspend fun getVerifiedWindow(conversationId: Long, oldest: Long, newest: Long): List<DirectChatMessage> =
        dao.getVerifiedWindow(conversationId, oldest, newest).map { it.toDomain() }

	override suspend fun getAnchoredMessagesWindow(
		conversationId: Long,
		anchorMessageId: Long,
		olderLimit: Int,
		newerLimit: Int
	): DirectChatAnchoredMessagesWindow? {
		if (conversationId <= 0L || anchorMessageId <= 0L) return null
		return database.withTransaction {
			val anchorEntity = dao.getMessageById(
				conversationId = conversationId,
				messageId = anchorMessageId
			) ?: return@withTransaction null
			val sanitizedOlderLimit = olderLimit.coerceAtLeast(0)
			val sanitizedNewerLimit = newerLimit.coerceAtLeast(0)
			val olderMessages = dao.getMessagesBeforeAnchorDesc(
				conversationId = conversationId,
				anchorMessageId = anchorMessageId,
				limit = sanitizedOlderLimit
			).asReversed()
			val newerMessages = dao.getMessagesAfterAnchorAsc(
				conversationId = conversationId,
				anchorMessageId = anchorMessageId,
				limit = sanitizedNewerLimit
			)
			val totalOlderCached = dao.countOlderMessages(
				conversationId = conversationId,
				anchorMessageId = anchorMessageId
			).coerceAtLeast(0)
			val newerCachedCount = dao.countNewerMessages(
				conversationId = conversationId,
				anchorMessageId = anchorMessageId
			).coerceAtLeast(0)
			val latestCachedMessageId = dao.getLatestConfirmedMessageId(conversationId) ?: anchorMessageId
			val items = buildList {
				addAll(olderMessages.map { entity -> entity.toDomain() })
				add(anchorEntity.toDomain())
				addAll(newerMessages.map { entity -> entity.toDomain() })
			}
			DirectChatAnchoredMessagesWindow(
				items = items,
				anchorMessageId = anchorMessageId,
				anchorIndex = olderMessages.size,
				hasOlderMessages = totalOlderCached > olderMessages.size,
				newerCachedCount = newerCachedCount,
				hasNewerMessages = newerCachedCount > newerMessages.size,
				latestCachedMessageId = latestCachedMessageId,
				peerLastReadMessageId = dao.getConversationById(conversationId)?.peerLastReadMessageId
			)
		}
	}

	override suspend fun upsertMessages(conversationId: Long, items: List<DirectChatMessage>) {
		if (items.isEmpty()) return
		database.withTransaction {
			items.forEach { item ->
				upsertMergedMessage(item.toEntity())
			}
			rebuildConversationLastMessage(conversationId, keepNewerServerPreview = true)
		}
	}

	override suspend fun replaceLatestMessagesWindow(
		conversationId: Long,
		limit: Int,
		items: List<DirectChatMessage>
	) {
		if (conversationId <= 0L) return
		val sanitizedLimit = limit.coerceAtLeast(1)
		database.withTransaction {
			val currentLatest = dao.getLatestConfirmedMessages(
				conversationId = conversationId,
				limit = sanitizedLimit
			)
			val protectedLocalIds = dao.getProtectedPendingLocalIds(conversationId).toSet()
			if (items.isNotEmpty()) {
				items.forEach { item -> upsertMergedMessage(item.toEntity()) }
			}
			val incomingIds = items.asSequence()
				.map(DirectChatMessage::id)
				.filter { id -> id > 0L }
				.toSet()
			val staleLocalIds = currentLatest
				.filter { entity -> entity.id > 0L }
				.filterNot { entity -> entity.id in incomingIds }
				.filterNot { entity -> entity.localId in protectedLocalIds }
				.map(DirectChatMessageEntity::localId)
			if (staleLocalIds.isNotEmpty()) {
				dao.deleteMessagesByLocalIds(
					conversationId = conversationId,
					localIds = staleLocalIds
				)
			}
			rebuildConversationLastMessage(conversationId)
		}
	}

	override suspend fun timelineCheckpoint(accountId: String, conversationId: Long): Long =
		dao.getProgress(accountId, conversationId)?.lastEventSeq ?: 0L

	override suspend fun saveTimelineCheckpoint(accountId: String, conversationId: Long, seq: Long) {
		database.withTransaction {
			dao.insertProgress(DirectChatProgressEntity(accountId, conversationId, bottomPinned = false))
			dao.advanceTimelineCheckpoint(accountId, conversationId, seq)
		}
	}

	override suspend fun replaceTimelineSnapshot(
		accountId: String, conversation: DirectChatConversation, items: List<DirectChatMessage>, seq: Long,
	) {
		val conversationId = conversation.id
		database.withTransaction {
			// Keep local drafts/active retries and evict confirmed cached pages that
			// are no longer covered by the retained journal.
			val protected = dao.getProtectedPendingLocalIds(conversationId)
			dao.evictServerMessagesForTimelineReset(conversationId, protected)
			upsertMergedConversation(conversation.toEntity())
			items.distinctBy(DirectChatMessage::id).forEach { upsertMergedMessage(it.toEntity()) }
			storeReadProjection(conversation.toReadState())
			rebuildConversationLastMessage(conversationId)
			dao.insertProgress(DirectChatProgressEntity(accountId, conversationId, bottomPinned = false))
			dao.replaceTimelineCheckpoint(accountId, conversationId, seq)
		}
	}

	override suspend fun upsertMessage(message: DirectChatMessage) {
		database.withTransaction {
			upsertMergedMessage(message.toEntity())
			rebuildConversationLastMessage(message.conversationId, keepNewerServerPreview = true)
		}
	}

	override suspend fun enqueueOutgoingText(message: DirectChatMessage): DirectChatOutboxCommand? {
		val normalizedClientMessageId = message.clientMessageId?.trim()?.takeIf(String::isNotEmpty) ?: return null
		if (message.conversationId <= 0L || message.text.isBlank()) return null
		val createdAt = message.createdAt.takeIf { it > 0L } ?: now()
		val updatedAt = maxOf(message.updatedAt, createdAt)
		return database.withTransaction {
			val existingCommand = dao.getOutgoingCommand(normalizedClientMessageId)
			if (existingCommand != null) {
				return@withTransaction existingCommand.takeIf {
					it.conversationId == message.conversationId && (it.contentType.isNullOrEmpty() || it.contentType == "text")
				}?.toDomain()
			}
			val confirmedMessage = dao.getMessageByClientMessageId(message.conversationId, normalizedClientMessageId)
				?.takeIf { it.id > 0L }
			val nextCommand = DirectChatOutboxCommandEntity(
				clientMessageId = normalizedClientMessageId,
				conversationId = message.conversationId,
				text = message.text,
				contentType = message.contentType?.trim()?.takeIf(String::isNotEmpty),
				replyToMessageId = message.replyToMessageId?.takeIf { it > 0L },
				state = if (confirmedMessage == null) DirectChatOutboxState.QUEUED.name else DirectChatOutboxState.SENT.name,
				attemptCount = 0,
				nextAttemptAt = 0L,
				lastError = null,
				createdAt = createdAt,
				updatedAt = updatedAt
			)
			dao.upsertOutgoingCommand(nextCommand)
			if (confirmedMessage == null) {
				upsertMergedMessage(
					message.copy(
						clientMessageId = normalizedClientMessageId,
						deliveryStatus = MessageDeliveryStatus.SENDING,
						createdAt = createdAt,
						updatedAt = updatedAt,
					).toEntity()
				)
				rebuildConversationLastMessage(message.conversationId)
			}
			nextCommand.toDomain()
		}
	}

	override suspend fun enqueueOutgoingMedia(
		message: DirectChatMessage,
		localFilePath: String,
		mediaMimeType: String,
		mediaSizeBytes: Long,
		mediaDurationMs: Long?,
		mediaWidth: Int?,
		mediaHeight: Int?,
		mediaWaveform: String?,
		groupId: String?,
		mediaPosition: Int
	): DirectChatOutboxCommand? = database.withTransaction {
		enqueueOutgoingMediaRow(message, localFilePath, mediaMimeType, mediaSizeBytes, mediaDurationMs,
			mediaWidth, mediaHeight, mediaWaveform, groupId, mediaPosition).also {
			if (it != null) rebuildConversationLastMessage(message.conversationId)
		}
	}

	private suspend fun enqueueOutgoingMediaRow(
		message: DirectChatMessage,
		localFilePath: String,
		mediaMimeType: String,
		mediaSizeBytes: Long,
		mediaDurationMs: Long?,
		mediaWidth: Int?,
		mediaHeight: Int?,
		mediaWaveform: String?,
		groupId: String?,
		mediaPosition: Int
	): DirectChatOutboxCommand? {
		val normalizedClientMessageId = message.clientMessageId?.trim()?.takeIf(String::isNotEmpty) ?: return null
		if (message.conversationId <= 0L) return null
		val createdAt = message.createdAt.takeIf { it > 0L } ?: now()
		val updatedAt = maxOf(message.updatedAt, createdAt)
		val existingCommand = dao.getOutgoingCommand(normalizedClientMessageId)
		if (existingCommand != null && (existingCommand.conversationId != message.conversationId ||
			existingCommand.groupId != groupId)
		) return null
		val nextCommand = DirectChatOutboxCommandEntity(
			clientMessageId = normalizedClientMessageId,
			conversationId = message.conversationId,
			text = message.text,
			contentType = message.contentType?.trim()?.takeIf(String::isNotEmpty),
			replyToMessageId = message.replyToMessageId?.takeIf { it > 0L },
			state = when (existingCommand?.state) {
				DirectChatOutboxState.SENT.name -> DirectChatOutboxState.SENT.name
				DirectChatOutboxState.CANCELLED.name -> DirectChatOutboxState.CANCELLED.name
				else -> DirectChatOutboxState.QUEUED.name
			},
			attemptCount = existingCommand?.attemptCount ?: 0,
			nextAttemptAt = 0L,
			lastError = null,
			createdAt = existingCommand?.createdAt ?: createdAt,
			updatedAt = updatedAt,
			localFilePath = localFilePath,
			mediaUrl = existingCommand?.mediaUrl ?: message.media?.url?.takeIf { it.isNotBlank() },
			mediaObjectKey = existingCommand?.mediaObjectKey,
			mediaThumbnailUrl = existingCommand?.mediaThumbnailUrl ?: message.media?.thumbnailUrl?.takeIf { it.isNotBlank() },
			mediaMimeType = mediaMimeType,
			mediaSizeBytes = mediaSizeBytes,
			mediaDurationMs = mediaDurationMs ?: 0L,
			mediaWidth = mediaWidth ?: 0,
			mediaHeight = mediaHeight ?: 0,
			mediaWaveform = mediaWaveform,
			groupId = groupId,
			mediaPosition = mediaPosition,
			uploadStage = existingCommand?.uploadStage ?: DirectChatUploadStage.QUEUED.name,
			idempotencyKey = normalizedClientMessageId,
		)
		dao.upsertOutgoingCommand(nextCommand)
		if (nextCommand.state != DirectChatOutboxState.CANCELLED.name) {
			upsertMergedMessage(
				message.copy(
					clientMessageId = normalizedClientMessageId,
					deliveryStatus = if (nextCommand.state == DirectChatOutboxState.SENT.name) {
						MessageDeliveryStatus.SENT
					} else {
						MessageDeliveryStatus.SENDING
					},
					createdAt = createdAt,
					updatedAt = updatedAt
				).toEntity()
			)
		}
		return nextCommand.toDomain()
	}

	override suspend fun enqueueOutgoingImages(messages: List<DirectChatMessage>): Boolean {
		val first = messages.firstOrNull() ?: return false
		val group = first.media?.groupId
		if (first.conversationId <= 0L || messages.size !in 1..10 ||
			(messages.size > 1 && (group.isNullOrBlank() || group.substringAfterLast("_n", "").toIntOrNull() != messages.size)) ||
			messages.map { it.clientMessageId }.distinct().size != messages.size ||
			messages.withIndex().any { (index, item) ->
				item.conversationId != first.conversationId || item.clientMessageId.isNullOrBlank() ||
				item.media?.groupId != group || item.media?.position != index || item.media?.localPath.isNullOrBlank()
			}
		) return false
		return database.withTransaction {
			if (messages.any { dao.getOutgoingCommand(requireNotNull(it.clientMessageId)) != null }) return@withTransaction false
			for (message in messages) {
				val media = requireNotNull(message.media)
				checkNotNull(enqueueOutgoingMediaRow(
					message, requireNotNull(media.localPath), media.mimeType, media.sizeBytes ?: 0L,
					null, media.width, media.height, null, group, media.position,
				))
			}
			rebuildConversationLastMessage(first.conversationId)
			true
		}
	}

	override suspend fun recordPreparedOutgoingImage(
		clientMessageId: String,
		path: String,
		sizeBytes: Long,
		width: Int,
		height: Int,
		thumbnailUrl: String?,
	): Boolean = database.withTransaction {
		val command = dao.getOutgoingCommand(clientMessageId) ?: return@withTransaction false
		val message = dao.getMessageByClientMessageId(command.conversationId, clientMessageId)?.toDomain()
			?: return@withTransaction false
		val media = message.media ?: return@withTransaction false
		if (dao.recordPreparedOutgoingImage(clientMessageId, path, sizeBytes, width, height, thumbnailUrl, now()) != 1) {
			return@withTransaction false
		}
		upsertMergedMessage(message.copy(
			media = media.copy(localPath = path, mimeType = "image/jpeg", sizeBytes = sizeBytes,
				width = width, height = height, thumbnailUrl = thumbnailUrl),
		).toEntity())
		true
	}

	override suspend fun recordOutgoingMediaFailure(
		clientMessageId: String, error: String, nextAttemptAt: Long, terminal: Boolean,
	) {
		database.withTransaction {
			val updated = dao.recordOutgoingMediaFailure(clientMessageId, error.take(400), nextAttemptAt, terminal, now())
			if (updated != 0 && terminal) {
				val command = dao.getOutgoingCommand(clientMessageId) ?: return@withTransaction
				dao.updateMessageDeliveryStatusByClientMessageId(command.conversationId, clientMessageId, MessageDeliveryStatus.FAILED.name)
				rebuildConversationLastMessage(command.conversationId)
			}
		}
	}

	override suspend fun resetOutgoingMediaRetry(clientMessageId: String) {
		database.withTransaction {
			if (dao.resetOutgoingMediaRetry(clientMessageId) != 0) {
				val command = dao.getOutgoingCommand(clientMessageId) ?: return@withTransaction
				dao.updateMessageDeliveryStatusByClientMessageId(command.conversationId, clientMessageId, MessageDeliveryStatus.SENDING.name)
				rebuildConversationLastMessage(command.conversationId)
			}
		}
	}

	override suspend fun cancelOutgoingMediaGroup(conversationId: Long, clientMessageId: String): List<String> =
		database.withTransaction {
			val command = dao.getOutgoingCommand(clientMessageId) ?: return@withTransaction emptyList()
			if (command.contentType !in setOf("video_circle", "voice", "image") ||
				(conversationId > 0L && conversationId != command.conversationId)) {
				return@withTransaction emptyList()
			}
			val members = command.groupId?.let { dao.getOutgoingAlbum(command.conversationId, it) } ?: listOf(command)
			for (member in members) {
				if (member.state == DirectChatOutboxState.SENT.name || member.uploadStage == DirectChatUploadStage.SENT.name ||
					(dao.getMessageByClientMessageId(command.conversationId, member.clientMessageId)?.id ?: 0L) > 0L
				) return@withTransaction emptyList()
			}
			val cancelledAt = now()
			val ids = members.map { member ->
				check(dao.cancelOutgoing(command.conversationId, member.clientMessageId, cancelledAt) == 1)
				dao.deletePendingMessageByClientMessageId(command.conversationId, member.clientMessageId)
				member.clientMessageId
			}
			rebuildConversationLastMessage(command.conversationId)
			ids
		}

    override suspend fun getTerminalMediaCommandsWithFiles(limit: Int): List<String> =
        dao.getTerminalMediaCommandsWithFiles(limit).map { it.clientMessageId }

    override suspend fun markTerminalMediaFilesRemoved(clientMessageId: String) {
        dao.markTerminalMediaFilesRemoved(clientMessageId)
    }

	override suspend fun getActiveMediaCommands(): List<DirectChatOutboxCommand> {
		return dao.getActiveMediaCommands().map { it.toDomain() }
	}

	override fun observeActiveMediaCommands(): Flow<List<DirectChatOutboxCommand>> {
		return dao.observeActiveMediaCommands().map { list ->
			list.map { it.toDomain() }
		}
	}

	override suspend fun recordUploadedMedia(clientMessageId: String, mediaUrl: String, objectKey: String, sizeBytes: Long): Boolean =
		dao.recordUploadedMedia(clientMessageId, mediaUrl, objectKey, sizeBytes, now()) > 0

	override suspend fun updateOutboxMediaStage(
		clientMessageId: String,
		uploadStage: DirectChatUploadStage,
		mediaUrl: String?,
		mediaThumbnailUrl: String?,
		error: String?
	) {
		val normalizedClientMessageId = clientMessageId.trim().takeIf(String::isNotEmpty) ?: return
		val now = now()
		dao.updateOutboxMediaStage(
			clientMessageId = normalizedClientMessageId,
			uploadStage = uploadStage.name,
			mediaUrl = mediaUrl,
			mediaThumbnailUrl = mediaThumbnailUrl,
			error = error,
			now = now
		)
	}

	override fun observePendingOutboxMessages(conversationId: Long): Flow<List<DirectChatMessage>> {
		if (conversationId <= 0L) return kotlinx.coroutines.flow.flowOf(emptyList())
		return dao.observePendingOutboxMessages(conversationId)
			.map { list -> list.map { entity -> entity.toDomain() } }
	}

	override suspend fun getOutgoingCommand(clientMessageId: String): DirectChatOutboxCommand? {
		val normalizedClientMessageId = clientMessageId.trim().takeIf(String::isNotEmpty) ?: return null
		return dao.getOutgoingCommand(normalizedClientMessageId)?.toDomain()
	}

	override fun observeNextTextOutgoingAttempt(): Flow<Long?> = dao.observeNextTextOutgoingAttempt()

	override suspend fun pruneTerminalOutbox(now: Long) {
        // Preserve the server deduplication/replay window and every member of an unfinished album.
        // Small bounded batches avoid blocking the writer for long on legacy accounts.
        repeat(4) {
            if (dao.pruneTerminalOutgoing(now - 30L * 24 * 60 * 60 * 1000, 100) < 100) return
        }
    }

	override suspend fun getDueOutgoingCommands(
		now: Long,
		limit: Int
	): List<DirectChatOutboxCommand> {
		return dao.getDueOutgoingCommands(
			now = now,
			limit = limit.coerceAtLeast(1)
		).map { entity -> entity.toDomain() }
	}

	override suspend fun markOutgoingSending(
		clientMessageId: String,
		now: Long
	): DirectChatOutboxCommand? {
		val normalizedClientMessageId = clientMessageId.trim().takeIf(String::isNotEmpty) ?: return null
		return database.withTransaction {
			dao.markOutgoingSending(normalizedClientMessageId, now)
			val command = dao.getOutgoingCommand(normalizedClientMessageId)
			if (command != null && command.state == DirectChatOutboxState.SENDING.name) {
				dao.updateMessageDeliveryStatusByClientMessageId(
					conversationId = command.conversationId,
					clientMessageId = normalizedClientMessageId,
					deliveryStatus = MessageDeliveryStatus.SENDING.name
				)
				rebuildConversationLastMessage(command.conversationId)
			}
			command?.toDomain()
		}
	}

	override suspend fun markOutgoingFailed(
		clientMessageId: String,
		error: String?,
		nextAttemptAt: Long,
		now: Long
	): DirectChatOutboxCommand? {
		val normalizedClientMessageId = clientMessageId.trim().takeIf(String::isNotEmpty) ?: return null
		return database.withTransaction {
			dao.markOutgoingFailed(
				clientMessageId = normalizedClientMessageId,
				error = error?.take(400),
				nextAttemptAt = nextAttemptAt,
				now = now
			)
			val command = dao.getOutgoingCommand(normalizedClientMessageId)
			if (command != null && command.state == DirectChatOutboxState.FAILED.name) {
				dao.updateMessageDeliveryStatusByClientMessageId(
					conversationId = command.conversationId,
					clientMessageId = normalizedClientMessageId,
					deliveryStatus = MessageDeliveryStatus.FAILED.name
				)
				rebuildConversationLastMessage(command.conversationId)
			}
			command?.toDomain()
		}
	}

	override suspend fun markOutgoingSent(
		clientMessageId: String,
		serverMessage: DirectChatMessage,
		now: Long
	): DirectChatMessage? {
		val normalizedClientMessageId = clientMessageId.trim().takeIf(String::isNotEmpty) ?: return null
		if (serverMessage.conversationId <= 0L || serverMessage.id <= 0L) return null
		return database.withTransaction {
			val command = dao.getOutgoingCommand(normalizedClientMessageId) ?: return@withTransaction null
			if (serverMessage.conversationId != command.conversationId ||
				serverMessage.clientMessageId?.trim()?.takeIf(String::isNotEmpty)?.let { it != normalizedClientMessageId } == true
			) return@withTransaction null
			if (command.state == DirectChatOutboxState.CANCELLED.name) return@withTransaction null
			val boundKey = dao.getMessageById(command.conversationId, serverMessage.id)?.clientMessageId
				?.trim()?.takeIf(String::isNotEmpty)
			if (boundKey != null && boundKey != normalizedClientMessageId) return@withTransaction null

			val sent = serverMessage.copy(
				clientMessageId = serverMessage.clientMessageId?.trim()?.takeIf(String::isNotEmpty) ?: normalizedClientMessageId,
				deliveryStatus = MessageDeliveryStatus.SENT,
				updatedAt = maxOf(serverMessage.updatedAt, now)
			)
			if (dao.markOutgoingSent(normalizedClientMessageId, now) != 1) return@withTransaction null
			upsertMergedMessage(sent.toEntity())
			rebuildConversationLastMessage(sent.conversationId)
			val stored = checkNotNull(dao.getMessageByClientMessageId(
				conversationId = sent.conversationId,
				clientMessageId = normalizedClientMessageId
			))
			check(stored.id == sent.id && stored.deliveryStatus == MessageDeliveryStatus.SENT.name)
			stored.toDomain()
		}
	}

	override suspend fun markOutgoingAlbumSent(
		conversationId: Long,
		groupId: String,
		messages: List<DirectChatMessage>,
		now: Long,
	): Boolean {
		if (conversationId <= 0L || groupId.isBlank() || messages.size !in 2..10) return false
		if (messages.any { it.id <= 0L || it.conversationId != conversationId || it.groupId != groupId } ||
			messages.map { it.id }.distinct().size != messages.size
		) return false
		val byClientId = messages.associateBy { it.clientMessageId }
		if (byClientId.size != messages.size) return false
		val expectedSize = groupId.substringAfterLast("_n", "").toIntOrNull()
		if (expectedSize != null && expectedSize != messages.size) return false
		return database.withTransaction {
			val commands = dao.getOutgoingAlbum(conversationId, groupId)
			if (commands.size != messages.size ||
				commands.indices.any { index ->
					val command = commands[index]
					command.mediaPosition != index || command.state == DirectChatOutboxState.CANCELLED.name ||
						byClientId[command.clientMessageId]?.position != index
				}
			) return@withTransaction false

			for (command in commands) {
				check(dao.markOutgoingSent(command.clientMessageId, now) == 1)
				val server = byClientId.getValue(command.clientMessageId)
				upsertMergedMessage(server.copy(deliveryStatus = MessageDeliveryStatus.SENT).toEntity())
			}
			rebuildConversationLastMessage(conversationId)
			true
		}
	}

	override suspend fun cancelOutgoing(
		conversationId: Long,
		clientMessageId: String
	) {
		val normalizedClientMessageId = clientMessageId.trim().takeIf(String::isNotEmpty) ?: return
		database.withTransaction {
			val existing = dao.getOutgoingCommand(normalizedClientMessageId)
			if (existing?.state == DirectChatOutboxState.SENT.name ||
				(conversationId > 0L && existing != null && existing.conversationId != conversationId)
			) return@withTransaction
			val resolvedConversationId = existing?.conversationId ?: conversationId
			// A terminal command may have been pruned while the screen was stale.
			// Cancelling an outbox item cannot delete a confirmed server message.
			if (resolvedConversationId > 0L &&
				dao.getMessageByClientMessageId(resolvedConversationId, normalizedClientMessageId)?.id?.let { it > 0L } == true
			) return@withTransaction
			dao.cancelOutgoing(resolvedConversationId, normalizedClientMessageId, now())
			dao.deleteMessageByClientMessageId(
				conversationId = resolvedConversationId,
				clientMessageId = normalizedClientMessageId
			)
			if (resolvedConversationId > 0L) {
				rebuildConversationLastMessage(resolvedConversationId)
			}
		}
	}

	private suspend fun upsertMergedMessage(entity: DirectChatMessageEntity) {
		val clientMessageId = entity.clientMessageId?.trim()?.takeIf(String::isNotEmpty)
		val outboxCommand = clientMessageId?.let { dao.getOutgoingCommand(it) }
			?.takeIf { it.conversationId == entity.conversationId }
		if (outboxCommand?.state == DirectChatOutboxState.CANCELLED.name &&
			(entity.id <= 0L || outboxCommand.contentType !in setOf("video_circle", "voice", "image"))
		) {
			dao.deletePendingMessageByClientMessageId(entity.conversationId, clientMessageId)
			return
		}
		// Cancelling the outbox prevents resends, not an already committed server write.
		// Retain authoritative media from realtime/history after a lost response.
		val existingByClient = clientMessageId?.let { id ->
			dao.getMessageByClientMessageId(
				conversationId = entity.conversationId,
				clientMessageId = id
			)
		}
		val existingByServerId = entity.id.takeIf { it > 0L }?.let { id ->
			dao.getMessageById(
				conversationId = entity.conversationId,
				messageId = id
			)
		}
		val target = existingByClient ?: existingByServerId
		if (entity.id <= 0L && target != null && target.id > 0L) return
		if (clientMessageId != null && outboxCommand != null && entity.id > 0L &&
			entity.deliveryStatus == MessageDeliveryStatus.SENT.name &&
			(outboxCommand.contentType.isNullOrEmpty() || outboxCommand.contentType == "text") &&
			outboxCommand.state != DirectChatOutboxState.SENT.name
		) {
			// A matching history/realtime row is also a server acknowledgement, even if the HTTP response was lost.
			dao.markOutgoingSent(clientMessageId, now())
		}
		if (target == null) {
			dao.upsertMessage(entity.copy(localId = 0L, clientMessageId = clientMessageId))
			return
		}

		if (existingByClient != null && existingByServerId != null && existingByServerId.localId != existingByClient.localId) {
			dao.deleteMessageByLocalId(existingByServerId.localId)
		}

		val shouldPreservePendingCreatedAt = target.id <= 0L && entity.id > 0L
		val next = entity.copy(
			localId = target.localId,
			clientMessageId = clientMessageId ?: target.clientMessageId,
			contentType = entity.contentType ?: target.contentType,
			mediaObjectKey = entity.mediaObjectKey ?: target.mediaObjectKey,
			mediaMimeType = entity.mediaMimeType ?: target.mediaMimeType,
			mediaSizeBytes = entity.mediaSizeBytes ?: target.mediaSizeBytes,
			mediaLocalPath = if (entity.id > 0L && !entity.mediaUrl.isNullOrBlank() && outboxCommand?.contentType in setOf("video_circle", "voice", "image")) null
				else entity.mediaLocalPath ?: target.mediaLocalPath,
			mediaUrl = entity.mediaUrl ?: target.mediaUrl,
			mediaThumbnailUrl = entity.mediaThumbnailUrl ?: target.mediaThumbnailUrl,
			mediaWidth = entity.mediaWidth ?: target.mediaWidth,
			mediaHeight = entity.mediaHeight ?: target.mediaHeight,
			mediaDurationMs = entity.mediaDurationMs ?: target.mediaDurationMs,
			mediaWaveform = entity.mediaWaveform ?: target.mediaWaveform,
			groupId = entity.groupId ?: target.groupId,
			mediaPosition = if (entity.mediaPosition != 0) entity.mediaPosition else target.mediaPosition,
			createdAt = if (shouldPreservePendingCreatedAt) target.createdAt else entity.createdAt
		)
		dao.updateMessageByLocalId(
			localId = next.localId,
			id = next.id,
			senderId = next.senderId,
			senderUsername = next.senderUsername,
			senderName = next.senderName,
			senderAvatarUrl = next.senderAvatarUrl,
			text = next.text,
			contentType = next.contentType,
			mediaUrl = next.mediaUrl,
			mediaObjectKey = next.mediaObjectKey,
			mediaMimeType = next.mediaMimeType,
			mediaSizeBytes = next.mediaSizeBytes,
			mediaDurationMs = next.mediaDurationMs,
			mediaLocalPath = next.mediaLocalPath,
			mediaWidth = next.mediaWidth,
			mediaHeight = next.mediaHeight,
			mediaThumbnailUrl = next.mediaThumbnailUrl,
			mediaWaveform = next.mediaWaveform,
			groupId = next.groupId,
			mediaPosition = next.mediaPosition,
			clientMessageId = next.clientMessageId,
			replyToMessageId = next.replyToMessageId,
			replyToMessageText = next.replyToMessageText,
			forwardedFrom = next.forwardedFrom,
			forwardedUserId = next.forwardedUserId,
			isPinned = next.isPinned,
			pinnedAt = next.pinnedAt,
			pinnedByUserId = next.pinnedByUserId,
			deliveryStatus = next.deliveryStatus,
			createdAt = next.createdAt,
			updatedAt = next.updatedAt
		)
	}

	private suspend fun rebuildConversationLastMessage(conversationId: Long, keepNewerServerPreview: Boolean = false) {
		val existing = dao.getConversationById(conversationId)
		val latest = dao.getLastMessage(conversationId)
		// Backfill/realtime upserts can contain an older page than the list's server summary.
		// Only a replacement/deletion can authoritatively lower the confirmed preview.
		if (keepNewerServerPreview && latest != null && latest.id > 0L &&
			(existing?.lastMessageId ?: 0L) > latest.id
		) return
		val baseline = existing ?: latest?.let {
			DirectChatConversationEntity(
				id = conversationId,
				kind = "direct",
				peerId = it.senderId,
				peerUsername = it.senderUsername,
				peerName = it.senderName,
				peerAvatarUrl = it.senderAvatarUrl,
				lastMessageId = null,
				lastMessageSenderId = null,
				lastMessageSenderUsername = null,
				lastMessageSenderName = null,
				lastMessageSenderAvatarUrl = null,
				lastMessageText = null,
				lastMessageContentType = null,
				lastMessageMediaUrl = null,
				lastMessageMediaObjectKey = null,
				lastMessageMediaMimeType = null,
				lastMessageMediaSizeBytes = null,
				lastMessageMediaDurationMs = null,
				lastMessageMediaWidth = null,
				lastMessageMediaHeight = null,
				lastMessageMediaThumbnailUrl = null,
				lastMessageCreatedAt = null,
				lastMessageUpdatedAt = null,
				unreadCount = 0,
				lastReadMessageId = 0L,
				peerLastReadMessageId = 0L,
				isPinned = false,
				pinnedAt = null,
				createdAt = it.createdAt,
				updatedAt = it.updatedAt,
			)
		} ?: return
		dao.upsertConversation(baseline.withLastMessage(latest))
	}

	private fun DirectChatConversationEntity.withLastMessage(latest: DirectChatMessageEntity?) = copy(
		lastMessageId = latest?.id,
		lastMessageSenderId = latest?.senderId,
		lastMessageSenderUsername = latest?.senderUsername,
		lastMessageSenderName = latest?.senderName,
		lastMessageSenderAvatarUrl = latest?.senderAvatarUrl,
		lastMessageText = latest?.text,
		lastMessageContentType = latest?.contentType,
		lastMessageMediaUrl = latest?.mediaUrl,
		lastMessageMediaObjectKey = latest?.mediaObjectKey,
		lastMessageMediaMimeType = latest?.mediaMimeType,
		lastMessageMediaSizeBytes = latest?.mediaSizeBytes,
		lastMessageMediaDurationMs = latest?.mediaDurationMs,
		lastMessageMediaWidth = latest?.mediaWidth,
		lastMessageMediaHeight = latest?.mediaHeight,
		lastMessageMediaThumbnailUrl = latest?.mediaThumbnailUrl,
		lastMessageClientMessageId = latest?.clientMessageId,
		lastMessageDeliveryStatus = latest?.deliveryStatus,
		lastMessageCreatedAt = latest?.createdAt,
		lastMessageUpdatedAt = latest?.updatedAt,
		updatedAt = if (latest == null) updatedAt else maxOf(updatedAt, latest.updatedAt, latest.createdAt),
	)

    override suspend fun replacePinnedMessages(conversationId: Long, items: List<DirectChatMessage>) {
        database.withTransaction {
            dao.clearPinsAbsentFrom(conversationId, items.map { it.id }.ifEmpty { listOf(0L) })
            items.forEach { upsertMergedMessage(it.toEntity()) }
            if (items.isNotEmpty()) rebuildConversationLastMessage(conversationId, keepNewerServerPreview = true)
        }
    }

    override suspend fun getPinnedMessages(
		conversationId: Long,
		limit: Int
	): List<DirectChatMessage> {
		if (conversationId <= 0L) return emptyList()
		return dao.getPinnedMessages(
			conversationId = conversationId,
			limit = limit.coerceAtLeast(1)
		).map { entity -> entity.toDomain() }
	}

	override fun observePinnedMessages(
		conversationId: Long,
		limit: Int
	): Flow<List<DirectChatMessage>> {
		if (conversationId <= 0L) return kotlinx.coroutines.flow.flowOf(emptyList())
		return dao.observePinnedMessages(
			conversationId = conversationId,
			limit = limit.coerceAtLeast(1)
		).map { list -> list.map { entity -> entity.toDomain() } }
	}

	override suspend fun getMessageByClientMessageId(
		conversationId: Long,
		clientMessageId: String
	): DirectChatMessage? {
		if (conversationId <= 0L || clientMessageId.isBlank()) return null
		return dao.getMessageByClientMessageId(
			conversationId = conversationId,
			clientMessageId = clientMessageId
		)?.toDomain()
	}

	override suspend fun getPendingOutgoingMessages(limit: Int): List<DirectChatMessage> {
		return dao.getPendingOutgoingMessages(limit.coerceAtLeast(1))
			.map { entity -> entity.toDomain() }
	}

	override suspend fun setMessagePinned(
		conversationId: Long,
		messageId: Long,
		isPinned: Boolean,
		pinnedAt: Long?,
		pinnedByUserId: String?
	): DirectChatMessage? {
		if (conversationId <= 0L || messageId <= 0L) return null
		return database.withTransaction {
			val updates = dao.setMessagePinned(
				conversationId = conversationId,
				messageId = messageId,
				isPinned = isPinned,
				pinnedAt = if (isPinned) pinnedAt ?: now() else null,
				pinnedByUserId = if (isPinned) pinnedByUserId else null
			)
			if (updates <= 0) return@withTransaction null
			dao.getMessageById(
				conversationId = conversationId,
				messageId = messageId
			)?.toDomain()
		}
	}

	override suspend fun deleteMessage(conversationId: Long, messageId: Long) {
		if (conversationId <= 0L || messageId <= 0L) return
		database.withTransaction {
			dao.deleteMessage(conversationId = conversationId, messageId = messageId)
			rebuildConversationLastMessage(conversationId = conversationId)
		}
	}

	override suspend fun deleteMessages(conversationId: Long, messageIds: List<Long>) {
		val validIds = messageIds.filter { it > 0L }
		if (conversationId <= 0L || validIds.isEmpty()) return
		database.withTransaction {
			dao.deleteMessagesByIds(conversationId = conversationId, messageIds = validIds)
            dao.clearDeletedReplyPreviews(conversationId, validIds)
			rebuildConversationLastMessage(conversationId = conversationId)
		}
	}

	override suspend fun deleteMessageByClientMessageId(
		conversationId: Long,
		clientMessageId: String
	) {
		val normalizedClientMessageId = clientMessageId.trim()
		if (normalizedClientMessageId.isEmpty()) return
		cancelOutgoing(
			conversationId = conversationId,
			clientMessageId = normalizedClientMessageId
		)
	}

	override suspend fun applyReadState(state: DirectChatReadState) {
		if (state.conversationId <= 0L) return
		database.withTransaction { storeReadProjection(state) }
	}

	override suspend fun applyLocalReadUpTo(
		conversationId: Long,
		messageId: Long
	): DirectChatReadState? {
		if (conversationId <= 0L || messageId <= 0L) return null
		return database.withTransaction {
			val conversation = dao.getConversationById(conversationId) ?: return@withTransaction null
			val currentReadState = dao.getReadState(conversationId)
			val normalizedReadMessageId = maxOf(
				messageId,
				conversation.lastReadMessageId,
				currentReadState?.lastReadMessageId ?: 0L
			)
			val maxIncomingMessageId = dao.getMaxIncomingMessageId(
				conversationId = conversationId,
				peerUserId = conversation.peerId
			) ?: 0L
			val unreadIncomingCount = dao.getUnreadIncomingCount(
				conversationId = conversationId,
				peerUserId = conversation.peerId,
				afterMessageId = normalizedReadMessageId
			).coerceAtLeast(0)
			val firstUnreadIncomingId = dao.getFirstUnreadIncomingMessageId(
				conversationId = conversationId,
				peerUserId = conversation.peerId,
				afterMessageId = normalizedReadMessageId
			)

			val nextVersion = currentReadState?.readStateVersion ?: 0L
			val localState = DirectChatReadState(
				conversationId = conversationId,
				lastReadMessageId = normalizedReadMessageId,
				unreadCount = unreadIncomingCount,
				firstUnreadId = firstUnreadIncomingId,
				maxMessageId = maxOf(maxIncomingMessageId, currentReadState?.maxMessageId ?: 0L, normalizedReadMessageId),
				readStateVersion = nextVersion
			)
			dao.upsertReadState(
				DirectChatReadStateEntity(
					conversationId = localState.conversationId,
					lastReadMessageId = localState.lastReadMessageId,
					unreadCount = localState.unreadCount,
					firstUnreadId = localState.firstUnreadId,
					maxMessageId = localState.maxMessageId,
					readStateVersion = localState.readStateVersion,
					updatedAt = now()
				)
			)
			dao.applyConversationReadState(
				conversationId = localState.conversationId,
				lastReadMessageId = localState.lastReadMessageId,
				unreadCount = localState.unreadCount
			)
			localState
		}
	}

	override suspend fun applyPeerLastReadUpTo(
		conversationId: Long,
		messageId: Long,
		actorUserId: String?,
	) {
		if (conversationId <= 0L || messageId <= 0L) return
		database.withTransaction {
			if (actorUserId != null && dao.getConversationById(conversationId)?.peerId != actorUserId) return@withTransaction
			dao.applyPeerLastReadState(
				conversationId = conversationId,
				messageId = messageId
			)
		}
	}

	override suspend fun updateMessageDeliveryStatus(
		conversationId: Long,
		messageId: Long,
		deliveryStatus: me.floow.domain.models.MessageDeliveryStatus
	) {
		if (conversationId <= 0L || messageId <= 0L) return
		database.withTransaction {
			dao.updateMessageDeliveryStatus(
				conversationId = conversationId,
				messageId = messageId,
				deliveryStatus = deliveryStatus.name
			)
			rebuildConversationLastMessage(conversationId)
		}
	}

	override suspend fun updateMessageDeliveryStatusByClientMessageId(
		conversationId: Long,
		clientMessageId: String,
		deliveryStatus: me.floow.domain.models.MessageDeliveryStatus
	) {
		if (conversationId <= 0L) return
		val normalizedClientMessageId = clientMessageId.trim()
		if (normalizedClientMessageId.isEmpty()) return
		database.withTransaction {
			dao.updateMessageDeliveryStatusByClientMessageId(
				conversationId = conversationId,
				clientMessageId = normalizedClientMessageId,
				deliveryStatus = deliveryStatus.name
			)
			rebuildConversationLastMessage(conversationId)
		}
	}

	override suspend fun deleteConversation(conversationId: Long) {
		if (conversationId <= 0L) return
		database.withTransaction {
			dao.cancelStagedMediaForDeletedConversation(conversationId, now())
			dao.clearUnstagedCommandsForConversation(conversationId)
			dao.clearMessagesForConversation(conversationId)
			dao.clearReadStateForConversation(conversationId)
			dao.deleteConversation(conversationId)
		}
	}

	override suspend fun clear() {
		database.withTransaction {
			dao.clearOutgoingCommands()
			dao.clearMessages()
			dao.clearReadState()
			dao.clearConversations()
		}
	}

	private fun DirectChatConversation.toEntity(): DirectChatConversationEntity {
		val last = lastMessage
		return DirectChatConversationEntity(
			id = id,
			kind = kind,
			peerId = peer.id,
			peerUsername = peer.username,
			peerName = peer.name,
			peerAvatarUrl = peer.avatarUrl,
			peerAvatarThumb = peer.avatarThumb,
			lastMessageId = last?.id,
			lastMessageSenderId = last?.sender?.id,
			lastMessageSenderUsername = last?.sender?.username,
			lastMessageSenderName = last?.sender?.name,
			lastMessageSenderAvatarUrl = last?.sender?.avatarUrl,
			lastMessageText = last?.text,
			lastMessageContentType = last?.contentType,
			lastMessageMediaUrl = last?.media?.url,
			lastMessageMediaObjectKey = last?.media?.objectKey,
			lastMessageMediaMimeType = last?.media?.mimeType,
			lastMessageMediaSizeBytes = last?.media?.sizeBytes,
			lastMessageMediaDurationMs = last?.media?.durationMs,
			lastMessageMediaWidth = last?.media?.width,
			lastMessageMediaHeight = last?.media?.height,
			lastMessageMediaThumbnailUrl = last?.media?.thumbnailUrl,
			lastMessageClientMessageId = last?.clientMessageId,
			lastMessageDeliveryStatus = last?.deliveryStatus?.name,
			lastMessageCreatedAt = last?.createdAt,
			lastMessageUpdatedAt = last?.updatedAt,
			unreadCount = unreadCount.coerceAtLeast(0),
			lastReadMessageId = lastReadMessageId,
			peerLastReadMessageId = peerLastReadMessageId,
			isMuted = isMuted,
			isPinned = isPinned,
			pinnedAt = pinnedAt,
			createdAt = createdAt,
			updatedAt = updatedAt
		)
	}

	private fun DirectChatConversationEntity.toDomain(): DirectChatConversation {
		val message = if (lastMessageId != null) {
			DirectChatMessage(
				id = lastMessageId,
				conversationId = id,
				sender = DirectChatPeer(
					id = lastMessageSenderId ?: peerId,
					username = lastMessageSenderUsername,
					name = lastMessageSenderName,
					avatarUrl = lastMessageSenderAvatarUrl
				),
				text = lastMessageText.orEmpty(),
				contentType = lastMessageContentType,
				media = toMedia(
					url = lastMessageMediaUrl,
					objectKey = lastMessageMediaObjectKey,
					mimeType = lastMessageMediaMimeType,
					sizeBytes = lastMessageMediaSizeBytes,
					durationMs = lastMessageMediaDurationMs,
					localPath = null,
					width = lastMessageMediaWidth,
					height = lastMessageMediaHeight,
					thumbnailUrl = lastMessageMediaThumbnailUrl
				),
				replyToMessageId = null,
				replyToMessageText = null,
				isPinned = false,
				pinnedAt = null,
				pinnedByUserId = null,
				clientMessageId = lastMessageClientMessageId,
				deliveryStatus = runCatching {
					me.floow.domain.models.MessageDeliveryStatus.valueOf(lastMessageDeliveryStatus.orEmpty())
				}.getOrDefault(me.floow.domain.models.MessageDeliveryStatus.SENT),
				createdAt = lastMessageCreatedAt ?: updatedAt,
				updatedAt = lastMessageUpdatedAt ?: updatedAt
			)
		} else {
			null
		}

		return DirectChatConversation(
			id = id,
			kind = kind,
			peer = DirectChatPeer(
				id = peerId,
				username = peerUsername,
				name = peerName,
				avatarUrl = peerAvatarUrl,
				avatarThumb = peerAvatarThumb
			),
			lastMessage = message,
			unreadCount = unreadCount.coerceAtLeast(0),
			lastReadMessageId = lastReadMessageId,
			peerLastReadMessageId = peerLastReadMessageId,
			isMuted = isMuted,
			isPinned = isPinned,
			pinnedAt = pinnedAt,
			createdAt = createdAt,
			updatedAt = updatedAt
		)
	}

	private fun DirectChatMessage.toEntity(): DirectChatMessageEntity {
		return DirectChatMessageEntity(
			id = id,
			conversationId = conversationId,
			senderId = sender.id,
			senderUsername = sender.username,
			senderName = sender.name,
			senderAvatarUrl = sender.avatarUrl,
			text = text,
			contentType = contentType,
			mediaUrl = media?.url,
			mediaObjectKey = media?.objectKey,
			mediaMimeType = media?.mimeType,
			mediaSizeBytes = media?.sizeBytes,
			mediaDurationMs = media?.durationMs,
			mediaLocalPath = media?.localPath,
			mediaWidth = media?.width,
			mediaHeight = media?.height,
			mediaThumbnailUrl = media?.thumbnailUrl,
			mediaWaveform = media?.waveform?.takeIf { it.isNotEmpty() }?.joinToString(separator = ","),
			groupId = groupId ?: media?.groupId,
			mediaPosition = if (position > 0) position else (media?.position ?: 0),
			clientMessageId = clientMessageId?.trim()?.takeIf(String::isNotEmpty),
			replyToMessageId = replyToMessageId,
			replyToMessageText = replyToMessageText,
			forwardedFrom = forwardedFrom,
			forwardedUserId = forwardedUserId,
			isPinned = isPinned,
			pinnedAt = pinnedAt,
			pinnedByUserId = pinnedByUserId,
			deliveryStatus = deliveryStatus.name,
			createdAt = createdAt,
			updatedAt = updatedAt
		)
	}

	private fun DirectChatMessageEntity.toDomain(): DirectChatMessage {
		return DirectChatMessage(
			id = id,
			conversationId = conversationId,
			sender = DirectChatPeer(
				id = senderId,
				username = senderUsername,
				name = senderName,
				avatarUrl = senderAvatarUrl
			),
			text = text,
			contentType = contentType,
			media = toMedia(
				url = mediaUrl,
				objectKey = mediaObjectKey,
				mimeType = mediaMimeType,
				sizeBytes = mediaSizeBytes,
				durationMs = mediaDurationMs,
				localPath = mediaLocalPath,
				width = mediaWidth,
				height = mediaHeight,
				thumbnailUrl = mediaThumbnailUrl,
				waveform = mediaWaveform?.split(",")?.mapNotNull { it.trim().toIntOrNull() }?.takeIf { it.isNotEmpty() },
				groupId = groupId,
				position = mediaPosition,
			),
			clientMessageId = clientMessageId,
			replyToMessageId = replyToMessageId,
			replyToMessageText = replyToMessageText,
			forwardedFrom = forwardedFrom,
			forwardedUserId = forwardedUserId,
			isPinned = isPinned,
			pinnedAt = pinnedAt,
			pinnedByUserId = pinnedByUserId,
			deliveryStatus = runCatching { me.floow.domain.models.MessageDeliveryStatus.valueOf(deliveryStatus) }
				.getOrDefault(me.floow.domain.models.MessageDeliveryStatus.SENT),
			createdAt = createdAt,
			updatedAt = updatedAt,
			groupId = groupId,
			position = mediaPosition,
		)
	}

	private fun DirectChatOutboxCommandEntity.toDomain(): DirectChatOutboxCommand {
		return DirectChatOutboxCommand(
			clientMessageId = clientMessageId,
			conversationId = conversationId,
			text = text,
			contentType = contentType,
			replyToMessageId = replyToMessageId,
			state = runCatching { DirectChatOutboxState.valueOf(state) }
				.getOrDefault(DirectChatOutboxState.FAILED),
			attemptCount = attemptCount.coerceAtLeast(0),
			nextAttemptAt = nextAttemptAt,
			lastError = lastError,
			createdAt = createdAt,
			updatedAt = updatedAt,
			localFilePath = localFilePath,
			mediaUrl = mediaUrl,
			mediaObjectKey = mediaObjectKey,
			mediaThumbnailUrl = mediaThumbnailUrl,
			mediaMimeType = mediaMimeType,
			mediaSizeBytes = mediaSizeBytes,
			mediaDurationMs = mediaDurationMs,
			mediaWidth = mediaWidth,
			mediaHeight = mediaHeight,
			mediaWaveform = mediaWaveform,
			groupId = groupId,
			mediaPosition = mediaPosition,
			uploadStage = runCatching { DirectChatUploadStage.valueOf(uploadStage) }
				.getOrDefault(DirectChatUploadStage.QUEUED),
			idempotencyKey = idempotencyKey
		)
	}

	private fun toMedia(
		url: String?,
		objectKey: String?,
		mimeType: String?,
		sizeBytes: Long?,
		durationMs: Long?,
		localPath: String?,
		width: Int?,
		height: Int?,
		thumbnailUrl: String?,
		waveform: List<Int>? = null,
		groupId: String? = null,
		position: Int = 0,
	): DirectChatMessageMedia? {
		val normalizedLocalPath = localPath?.trim()?.takeIf(String::isNotEmpty)
		val normalizedUrl = url?.trim()?.takeIf(String::isNotEmpty)
		val normalizedObjectKey = objectKey?.trim()?.takeIf(String::isNotEmpty)
		val normalizedMimeType = mimeType?.trim()?.takeIf(String::isNotEmpty)
		val normalizedSizeBytes = sizeBytes?.takeIf { it > 0L }
		val normalizedDurationMs = durationMs?.takeIf { it > 0L }
		val normalizedThumbnailUrl = thumbnailUrl?.trim()?.takeIf(String::isNotEmpty)
		if (normalizedLocalPath == null && normalizedUrl == null) {
			return null
		}
		val effectiveMimeType = if (normalizedMimeType == null || normalizedMimeType.equals("application/octet-stream", ignoreCase = true)) {
			resolveMimeFromPath(normalizedLocalPath ?: normalizedUrl) ?: normalizedMimeType ?: "application/octet-stream"
		} else {
			normalizedMimeType
		}
		return DirectChatMessageMedia(
			url = normalizedUrl.orEmpty(),
			objectKey = normalizedObjectKey.orEmpty(),
			mimeType = effectiveMimeType,
			sizeBytes = normalizedSizeBytes ?: 0L,
			durationMs = normalizedDurationMs ?: 0L,
			localPath = normalizedLocalPath,
			width = width?.takeIf { it > 0 },
			height = height?.takeIf { it > 0 },
			thumbnailUrl = normalizedThumbnailUrl,
			waveform = waveform,
			groupId = groupId,
			position = position,
		)
	}

	private fun resolveMimeFromPath(path: String?): String? {
		if (path.isNullOrBlank()) return null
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
			else -> null
		}
	}

	private fun now(): Long = currentTimeMillis()
}


internal data class ReadProjectionDecision(
    val cursor: Long, val version: Long, val useIncoming: Boolean, val keepKnownUnread: Boolean,
)

internal fun resolveReadProjection(
    incoming: DirectChatReadState,
    current: DirectChatReadStateEntity?,
    conversationCursor: Long,
): ReadProjectionDecision {
    val cursor = maxOf(0L, incoming.lastReadMessageId, current?.lastReadMessageId ?: 0L, conversationCursor)
    val version = maxOf(incoming.readStateVersion, current?.readStateVersion ?: 0L)
    val useIncoming = incoming.lastReadMessageId == cursor && incoming.readStateVersion >= (current?.readStateVersion ?: 0L)
    return ReadProjectionDecision(cursor, version, useIncoming,
        !useIncoming && current != null && current.lastReadMessageId == cursor && incoming.maxMessageId <= current.maxMessageId)
}
