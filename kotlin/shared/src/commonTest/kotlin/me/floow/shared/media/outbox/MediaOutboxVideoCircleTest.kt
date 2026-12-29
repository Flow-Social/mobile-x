package me.floow.shared.media.outbox

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.floow.domain.api.ChatsApi
import me.floow.domain.api.UploadsApi
import me.floow.domain.api.models.ChatAlbumItemPayload
import me.floow.domain.api.models.ChatMessageItem
import me.floow.domain.api.models.ChatMessageMediaItem
import me.floow.domain.api.models.ChatUserItem
import me.floow.domain.api.models.ChatsSendAlbumMessageResponse
import me.floow.domain.api.models.ChatsSendMessageResponse
import me.floow.domain.api.models.CreateUploadPresignData
import me.floow.domain.api.models.CreateUploadPresignResponse
import me.floow.domain.models.DirectChatMessage
import me.floow.domain.models.DirectChatOutboxCommand
import me.floow.domain.models.DirectChatOutboxState
import me.floow.domain.models.DirectChatUploadStage
import me.floow.domain.models.MessageDeliveryStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MediaOutboxVideoCircleTest {

    private class FakeMediaOutboxStore : MediaOutboxStore {
        val stages = mutableListOf<DirectChatUploadStage>()
        val deliveryStatuses = mutableListOf<MessageDeliveryStatus>()
        var restoredCommands = emptyList<DirectChatOutboxCommand>()
        var albumWrites = 0
        var rowsApplied = emptyList<DirectChatMessage>()

        override suspend fun getActiveMediaCommands() = restoredCommands
        var acceptAck = true
        var failRoom = false
        var beforeLocalCommit: suspend () -> Unit = {}
        var commits = 0

        override suspend fun markOutgoingSent(clientMessageId: String, serverMessage: DirectChatMessage, now: Long): DirectChatMessage? {
            beforeLocalCommit()
            if (failRoom) error("synthetic Room failure")
            if (!acceptAck) return null
            commits++
            stages.add(DirectChatUploadStage.SENT)
            deliveryStatuses.add(MessageDeliveryStatus.SENT)
            return serverMessage
        }

        override suspend fun markOutgoingAlbumSent(
            conversationId: Long,
            groupId: String,
            messages: List<DirectChatMessage>,
        ): Boolean {
            albumWrites++
            if (messages.size != restoredCommands.size) return false
            rowsApplied = messages.sortedBy(DirectChatMessage::position)
            return true
        }

        override suspend fun recordOutgoingMediaFailure(clientMessageId: String, error: String, nextAttemptAt: Long, terminal: Boolean) {
            if (terminal) {
                stages.add(DirectChatUploadStage.FAILED)
                deliveryStatuses.add(MessageDeliveryStatus.FAILED)
            }
        }

        override suspend fun updateOutboxMediaStage(
            clientMessageId: String,
            uploadStage: DirectChatUploadStage,
            mediaUrl: String?,
            mediaThumbnailUrl: String?,
            error: String?
        ) {
            stages.add(uploadStage)
        }

        override suspend fun updateMessageDeliveryStatusByClientMessageId(
            conversationId: Long,
            clientMessageId: String,
            deliveryStatus: MessageDeliveryStatus
        ) {
            deliveryStatuses.add(deliveryStatus)
        }

        override suspend fun cancelOutgoing(conversationId: Long, clientMessageId: String): List<String> = listOf(clientMessageId)
    }

    private class FakeUploadsApi : UploadsApi {
        var lastPresignData: CreateUploadPresignData? = null
        var uploadFilePathCalled = false

        override suspend fun createPresign(data: CreateUploadPresignData): CreateUploadPresignResponse {
            lastPresignData = data
            return CreateUploadPresignResponse.Success(
                uploadUrl = "https://s3.example.com/upload/circle.mp4",
                fileUrl = "https://cdn.example.com/circle.mp4",
                objectKey = "obj_circle_123",
                expiresInSeconds = 3600L,
                maxSizeBytes = 104857600L
            )
        }

        override suspend fun uploadFile(
            uploadUrl: String,
            contentType: String,
            bytes: ByteArray,
            onProgress: ((Float) -> Unit)?
        ): Boolean = true

        override suspend fun uploadFilePath(
            uploadUrl: String,
            contentType: String,
            filePath: String,
            onProgress: ((Float) -> Unit)?
        ): Boolean {
            uploadFilePathCalled = true
            onProgress?.invoke(1.0f)
            return true
        }
    }

    internal class FakeChatsApi : ChatsApi {
        var sentVideoCircle: Boolean = false
        var sentDurationMs: Long = 0L
        var sentSizeBytes: Long = 0L
        var sentThumbnailUrl: String? = null
        var albumCaption: String? = null
        var albumReply: Long? = null
        val albumSends = mutableListOf<Pair<String, List<String?>>>()
        var partialAlbumAck = false
        var transformAck: (ChatMessageItem) -> ChatMessageItem = { it }
        var beforeAck: suspend () -> Unit = {}

        override suspend fun sendVideoCircleMessage(
            conversationId: Long,
            clientMessageId: String?,
            mediaUrl: String,
            mediaObjectKey: String,
            mediaSizeBytes: Long,
            mediaDurationMs: Long,
            mediaWidth: Int,
            mediaHeight: Int,
            thumbnailUrl: String?,
            replyToMessageId: Long?
        ): ChatsSendMessageResponse {
            sentVideoCircle = true
            sentDurationMs = mediaDurationMs
            sentSizeBytes = mediaSizeBytes
            sentThumbnailUrl = thumbnailUrl

            val messageItem = ChatMessageItem(
                id = 1001L,
                conversationId = conversationId,
                sender = ChatUserItem(
                    id = "user_42",
                    username = "testuser",
                    name = "Test User",
                    avatar = null
                ),
                text = "",
                contentType = "video_circle",
                media = ChatMessageMediaItem(
                    url = mediaUrl,
                    objectKey = mediaObjectKey,
                    mimeType = "video/mp4",
                    sizeBytes = mediaSizeBytes,
                    durationMs = mediaDurationMs,
                    width = mediaWidth,
                    height = mediaHeight,
                    thumbnailUrl = thumbnailUrl
                ),
                clientMessageId = clientMessageId,
                replyToMessageId = replyToMessageId,
                replyToMessageText = null,
                isPinned = false,
                pinnedAt = null,
                pinnedByUserId = null,
                createdAt = 1700000000000L,
                updatedAt = 1700000000000L
            )
            beforeAck()
            return ChatsSendMessageResponse.Success(transformAck(messageItem), deduped = false)
        }

        override suspend fun getOrCreateDirectConversation(peerUserId: String) = error("Not implemented")
        override suspend fun getOrCreateSavedMessagesConversation() = error("Not implemented")
        override suspend fun getConversations(limit: Int, cursor: String?) = error("Not implemented")
        override suspend fun getConversation(conversationId: Long) = error("Not implemented")
        override suspend fun deleteConversation(conversationId: Long, forEveryone: Boolean) = error("Not implemented")
        override suspend fun setConversationMuted(conversationId: Long, isMuted: Boolean) = error("Not implemented")
        override suspend fun setConversationPinned(conversationId: Long, isPinned: Boolean) = error("Not implemented")
        override suspend fun getMessages(conversationId: Long, limit: Int, beforeId: Long?) = error("Not implemented")
        override suspend fun getMessagesAround(conversationId: Long, anchorId: Long, olderLimit: Int, newerLimit: Int) = error("Not implemented")
        override suspend fun sendMessage(conversationId: Long, text: String, clientMessageId: String?, replyToMessageId: Long?) = error("Not implemented")
        override suspend fun getMessageByClientMessageId(conversationId: Long, clientMessageId: String) = error("Not implemented")
        override suspend fun sendVoiceMessage(conversationId: Long, clientMessageId: String?, mediaUrl: String, mediaObjectKey: String, mediaSizeBytes: Long, mediaDurationMs: Long, waveform: List<Int>, replyToMessageId: Long?) = sendVideoCircleMessage(conversationId, clientMessageId, mediaUrl, mediaObjectKey, mediaSizeBytes, mediaDurationMs, 0, 0, null, replyToMessageId)
        override suspend fun sendImageMessage(conversationId: Long, clientMessageId: String?, mediaUrl: String, mediaObjectKey: String, mediaSizeBytes: Long, mediaWidth: Int, mediaHeight: Int, caption: String?, groupId: String?, position: Int, replyToMessageId: Long?, thumbnailUrl: String?) = sendVideoCircleMessage(conversationId, clientMessageId, mediaUrl, mediaObjectKey, mediaSizeBytes, 500L, mediaWidth, mediaHeight, thumbnailUrl, replyToMessageId)
        override suspend fun sendAlbumMessage(
            conversationId: Long, items: List<ChatAlbumItemPayload>, caption: String?,
            replyToMessageId: Long?, idempotencyKey: String,
        ): ChatsSendAlbumMessageResponse {
            albumSends += idempotencyKey to items.map { it.clientMessageId }
            albumCaption = caption
            albumReply = replyToMessageId
            val ack = items.mapIndexed { position, item ->
                ChatMessageItem(
                    id = 100L + position,
                    conversationId = conversationId,
                    sender = ChatUserItem("self", null, null, null),
                    text = if (position == 0) caption.orEmpty() else "",
                    contentType = "image",
                    clientMessageId = item.clientMessageId,
                    replyToMessageId = replyToMessageId,
                    replyToMessageText = null,
                    isPinned = false,
                    pinnedAt = null,
                    pinnedByUserId = null,
                    createdAt = 100L,
                    updatedAt = 100L,
                    groupId = idempotencyKey,
                    position = position,
                )
            }
            return ChatsSendAlbumMessageResponse.Conflict(
                if (partialAlbumAck) ack.take(1) else ack.reversed()
            )
        }
        override suspend fun deleteMessage(conversationId: Long, messageId: Long) = error("Not implemented")
        override suspend fun deleteMessagesBatch(conversationId: Long, messageIds: List<Long>) = error("Not implemented")
        override suspend fun updateMessage(conversationId: Long, messageId: Long, text: String) = error("Not implemented")
        override suspend fun getPinnedMessages(conversationId: Long, limit: Int) = error("Not implemented")
        override suspend fun pinMessage(conversationId: Long, messageId: Long) = error("Not implemented")
        override suspend fun unpinMessage(conversationId: Long, messageId: Long) = error("Not implemented")
        override suspend fun markReadUpTo(conversationId: Long, messageId: Long) = error("Not implemented")
        override suspend fun sendTyping(conversationId: Long, isTyping: Boolean, action: String) = error("Not implemented")
    }

    @Test
    fun restoresCompleteAlbumAfterLegacyPartialAckWithoutUploadingAgain() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        for (size in listOf(2, 5, 10)) {
            val store = FakeMediaOutboxStore().apply { restoredCommands = albumCommands(size) }
            val uploads = FakeUploadsApi()
            val chats = FakeChatsApi()
            val engine = MediaOutboxEngine(store, uploads, chats, this, dispatcher)
            advanceUntilIdle()
            assertEquals(1, store.albumWrites)
            assertEquals(1, chats.albumSends.size)
            assertEquals("synthetic_n$size" to (0 until size).map { "item-$it" }, chats.albumSends.single())
            assertEquals("caption", chats.albumCaption)
            assertEquals(11L, chats.albumReply)
            assertEquals((0 until size).toList(), store.rowsApplied.map { it.position })
            assertTrue(engine.tasks.value.values.all { it.status == MediaOutboxStatus.Sent })
            assertTrue(!uploads.uploadFilePathCalled)
        }
    }

    @Test
    fun partialServerAckCannotFinishTheAlbum() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeMediaOutboxStore().apply { restoredCommands = albumCommands(2, legacySent = false) }
        val chats = FakeChatsApi().apply { partialAlbumAck = true }
        val engine = MediaOutboxEngine(store, FakeUploadsApi(), chats, this, dispatcher, maxRetries = 1)
        advanceUntilIdle()
        assertTrue(store.rowsApplied.isEmpty())
        assertTrue(engine.tasks.value.values.none { it.status == MediaOutboxStatus.Sent })
        assertTrue(engine.tasks.value.values.any { it.status == MediaOutboxStatus.Failed })
    }

    private fun albumCommands(size: Int, legacySent: Boolean = true) = (0 until size).reversed().map { position ->
        val sent = legacySent && position == 0
        DirectChatOutboxCommand(
            clientMessageId = "item-$position",
            conversationId = 42L,
            text = if (position == 0) "caption" else "",
            contentType = "image",
            replyToMessageId = 11L,
            state = if (sent) DirectChatOutboxState.SENT else DirectChatOutboxState.QUEUED,
            attemptCount = 0,
            nextAttemptAt = 0L,
            lastError = null,
            createdAt = 1L + position,
            updatedAt = 1L + position,
            localFilePath = "/synthetic/photo-$position.jpg",
            mediaUrl = "https://cdn.example.com/photo-$position.jpg",
            mediaObjectKey = "object-$position",
            mediaMimeType = "image/jpeg",
            mediaSizeBytes = 2000L,
            mediaWidth = 100,
            mediaHeight = 100,
            groupId = "synthetic_n$size",
            mediaPosition = position,
            uploadStage = if (sent) DirectChatUploadStage.SENT else DirectChatUploadStage.UPLOADED,
        )
    }

    @Test
    fun rejectsMismatchedMissingAndFailedLocalAcknowledgements() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        for (scenario in 0..3) {
            val store = FakeMediaOutboxStore().apply {
                acceptAck = scenario != 2
                failRoom = scenario == 3
            }
            val api = FakeChatsApi().apply {
                transformAck = { when (scenario) {
                    0 -> it.copy(clientMessageId = "wrong-key")
                    1 -> it.copy(conversationId = 9999L)
                    else -> it
                } }
            }
            val engine = MediaOutboxEngine(store, FakeUploadsApi(), api, this, dispatcher, maxRetries = 1)
            engine.enqueue("key-$scenario", 42L, "/fake/video.mp4", "video/mp4", sizeBytes = 512)
            advanceUntilIdle()
            assertEquals(0, store.commits)
            assertEquals(MediaOutboxStatus.Failed, engine.tasks.value["key-$scenario"]?.status)
            assertTrue(MessageDeliveryStatus.SENT !in store.deliveryStatuses)
        }
    }

    @Test
    fun onceServerSubmissionStartsCancellationCannotPretendToUndoACommit() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeMediaOutboxStore()
        val remote = kotlinx.coroutines.CompletableDeferred<Unit>()
        val api = FakeChatsApi().apply { beforeAck = { remote.await() } }
        val engine = MediaOutboxEngine(store, FakeUploadsApi(), api, this, dispatcher)
        engine.enqueue("cancelled", 42L, "/fake/video.mp4", "video/mp4", sizeBytes = 512)
        testScheduler.runCurrent()
        assertEquals(MediaOutboxStatus.Confirming, engine.tasks.value["cancelled"]?.status)
        assertTrue(!engine.cancel("cancelled"))
        remote.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, store.commits)

        val local = kotlinx.coroutines.CompletableDeferred<Unit>()
        store.beforeLocalCommit = { local.await() }
        engine.enqueue("claimed", 42L, "/fake/video.mp4", "video/mp4", sizeBytes = 512)
        testScheduler.runCurrent()
        assertEquals(MediaOutboxStatus.Confirming, engine.tasks.value["claimed"]?.status)
        assertTrue(!engine.cancel("claimed"))
        local.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, store.commits)
        assertEquals(MediaOutboxStatus.Sent, engine.tasks.value["claimed"]?.status)
    }

    @Test
    fun testVideoCircleSuccessfulProcessing() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeMediaOutboxStore()
        val uploadsApi = FakeUploadsApi()
        val chatsApi = FakeChatsApi()

        val engine = MediaOutboxEngine(
            localStore = store,
            uploadsApi = uploadsApi,
            chatsApi = chatsApi,
            scope = this,
            dispatcher = testDispatcher
        )

        engine.enqueue(
            clientMessageId = "cmid_test_circle_1",
            conversationId = 777L,
            filePath = "/fake/path/circle.mp4",
            mimeType = "video/mp4",
            sizeBytes = 2048L,
            durationMs = 3500L,
            thumbnailUrl = "https://cdn.example.com/thumb.jpg",
        )

        advanceUntilIdle()

        // Проверяем статус в хранилище и задачи
        val task = engine.tasks.value["cmid_test_circle_1"]
        assertEquals(MediaOutboxStatus.Sent, task?.status)
        assertTrue(uploadsApi.uploadFilePathCalled)
        assertTrue(chatsApi.sentVideoCircle)
        assertEquals(3500L, chatsApi.sentDurationMs)
        assertEquals(2048L, chatsApi.sentSizeBytes)
        assertEquals("https://cdn.example.com/thumb.jpg", chatsApi.sentThumbnailUrl)
        assertTrue(store.deliveryStatuses.contains(MessageDeliveryStatus.SENT))
    }

    @Test
    fun testVideoCircleFiltersLocalThumbnailUrl() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeMediaOutboxStore()
        val uploadsApi = FakeUploadsApi()
        val chatsApi = FakeChatsApi()

        val engine = MediaOutboxEngine(
            localStore = store,
            uploadsApi = uploadsApi,
            chatsApi = chatsApi,
            scope = this,
            dispatcher = testDispatcher
        )

        // Передаем локальный file:// путь превью, который бэкенд реджектит
        engine.enqueue(
            clientMessageId = "cmid_test_circle_2",
            conversationId = 777L,
            filePath = "/fake/path/circle.mp4",
            mimeType = "video/mp4",
            sizeBytes = 1024L,
            durationMs = 2000L,
            thumbnailUrl = "file:///var/mobile/Containers/tmp/thumb.jpg",
        )

        advanceUntilIdle()

        val task = engine.tasks.value["cmid_test_circle_2"]
        assertEquals(MediaOutboxStatus.Sent, task?.status)
        assertTrue(chatsApi.sentVideoCircle)
        // Thumbnail URL локального файла должен быть отфильтрован в null перед отправкой на бэк
        assertEquals(null, chatsApi.sentThumbnailUrl)
    }
}
