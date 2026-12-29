package me.floow.shared.media.outbox

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runCurrent
import kotlin.test.assertFalse
import me.floow.domain.models.DirectChatOutboxCommand
import me.floow.domain.models.DirectChatOutboxState
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import me.floow.domain.api.UploadsApi
import me.floow.domain.api.models.CreateUploadPresignData
import me.floow.domain.api.models.CreateUploadPresignResponse
import me.floow.domain.models.DirectChatUploadStage
import me.floow.domain.models.MessageDeliveryStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MediaOutboxEngineTest {

    @Test
    fun cancelledBeforePreparationFinishesCannotBeEnqueued() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val api = FakeUploadsApi()
        val engine = MediaOutboxEngine(FakeMediaOutboxStore(), api, scope = scope, dispatcher = dispatcher)
        assertTrue(engine.cancel("prepared-late", 42L))
        engine.enqueue("prepared-late", 42L, "/tmp/photo.jpg", "image/jpeg", sizeBytes = 1000L)
        testScheduler.advanceUntilIdle()
        assertEquals(0, api.uploadCallCount)
        assertTrue(engine.tasks.value["prepared-late"]?.status != MediaOutboxStatus.Sent)
    }

    @Test
    fun queuedAndUploadingCancellationSurviveEngineRestartAndFailuresDoNotLie() = runTest {
        for (album in listOf(false, true)) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val lifetime = CoroutineScope(SupervisorJob() + dispatcher)
            val group = "album_test_n2"
            val ids = if (album) listOf("photo-a", "photo-b") else listOf("video")
            val store = FakeMediaOutboxStore().apply {
                activeCommands = ids.mapIndexed { index, id ->
                    DirectChatOutboxCommand(
                        clientMessageId = id, conversationId = 42, text = "",
                        contentType = if (album) "image" else "video_circle", replyToMessageId = null,
                        state = DirectChatOutboxState.QUEUED, attemptCount = 0, nextAttemptAt = 0,
                        lastError = null, createdAt = 0, updatedAt = 0, localFilePath = "/staged/$id.mp4",
                        mediaSizeBytes = 512, mediaMimeType = if (album) "image/jpeg" else "video/mp4",
                        groupId = group.takeIf { album }, mediaPosition = index,
                    )
                }
            }
            val originalUploads = FakeUploadsApi().apply { simulateDelay = true }
            val engine = MediaOutboxEngine(store, originalUploads, MediaOutboxVideoCircleTest.FakeChatsApi(), lifetime, dispatcher)

            if (album) runCurrent() // Other iteration cancels queued work before restore starts.
            store.failCancellation = true
            val failed = runCatching { engine.cancel(ids.first(), 42) }
            assertTrue(failed.isFailure)
            assertEquals(ids, store.activeCommands.map { it.clientMessageId })
            assertTrue(store.cleanedFiles.isEmpty())

            store.failCancellation = false
            val transaction = CompletableDeferred<Unit>()
            store.beforeCancelCommit = { transaction.await() }
            val response = async { engine.cancel(ids.first(), 42) }
            runCurrent()
            assertFalse(response.isCompleted)
            assertTrue(store.cancelledCommands.isEmpty())
            transaction.complete(Unit)
            runCurrent()
            assertTrue(response.await())
            assertEquals(ids, store.cancelledCommands)
            assertEquals(ids.toSet(), store.cleanedFiles.toSet())
            assertTrue(store.activeCommands.isEmpty())
            lifetime.cancel()

            val restartedLifetime = CoroutineScope(SupervisorJob() + dispatcher)
            val restartedUploads = FakeUploadsApi()
            val restarted = MediaOutboxEngine(store, restartedUploads, MediaOutboxVideoCircleTest.FakeChatsApi(), restartedLifetime, dispatcher)
            testScheduler.advanceUntilIdle()
            assertTrue(restarted.tasks.value.isEmpty())
            assertEquals(0, restartedUploads.uploadCallCount)
            restartedLifetime.cancel()
        }
    }

    private class FakeUploadsApi(
        var presignSuccess: Boolean = true,
        var uploadSuccess: Boolean = true,
    ) : UploadsApi {
        var uploadCallCount = 0
        var recordedProgresses = mutableListOf<Float>()

        override suspend fun createPresign(data: CreateUploadPresignData): CreateUploadPresignResponse {
            return if (presignSuccess) {
                CreateUploadPresignResponse.Success(
                    uploadUrl = "https://s3.amazonaws.com/test-bucket/upload",
                    fileUrl = "https://cdn.floow.me/media/test.mp4",
                    objectKey = "media/test.mp4",
                    expiresInSeconds = 3600L,
                    maxSizeBytes = 100 * 1024 * 1024L,
                )
            } else {
                CreateUploadPresignResponse.Error
            }
        }

        override suspend fun uploadFile(
            uploadUrl: String,
            contentType: String,
            bytes: ByteArray,
            onProgress: ((Float) -> Unit)?
        ): Boolean {
            uploadCallCount++
            onProgress?.invoke(0.5f)
            onProgress?.invoke(1.0f)
            return uploadSuccess
        }

        var maxConcurrentUploads = 0
        var currentConcurrentUploads = 0
        var simulateDelay = false

        override suspend fun uploadFilePath(
            uploadUrl: String,
            contentType: String,
            filePath: String,
            onProgress: ((Float) -> Unit)?
        ): Boolean {
            currentConcurrentUploads++
            if (currentConcurrentUploads > maxConcurrentUploads) {
                maxConcurrentUploads = currentConcurrentUploads
            }
            uploadCallCount++
            if (simulateDelay) {
                kotlinx.coroutines.delay(100)
            }
            onProgress?.invoke(0.5f)
            recordedProgresses.add(0.5f)
            onProgress?.invoke(1.0f)
            recordedProgresses.add(1.0f)
            currentConcurrentUploads--
            return uploadSuccess
        }
    }

    private class FakeMediaOutboxStore : MediaOutboxStore {
        val updatedStages = mutableListOf<Pair<String, DirectChatUploadStage>>()
        val updatedStatuses = mutableListOf<Triple<Long, String, MessageDeliveryStatus>>()
        val cancelledCommands = mutableListOf<String>()
        var activeCommands = emptyList<DirectChatOutboxCommand>()
        var beforeCancelCommit: suspend () -> Unit = {}
        var failCancellation = false
        val cleanedFiles = mutableListOf<String>()
        override suspend fun removeTerminalFiles(clientMessageIds: Collection<String>) { cleanedFiles.addAll(clientMessageIds) }
        override suspend fun getActiveMediaCommands() = activeCommands
        override suspend fun markOutgoingSent(clientMessageId: String, serverMessage: me.floow.domain.models.DirectChatMessage, now: Long): me.floow.domain.models.DirectChatMessage {
            updatedStages.add(clientMessageId to DirectChatUploadStage.SENT)
            updatedStatuses.add(Triple(serverMessage.conversationId, clientMessageId, MessageDeliveryStatus.SENT))
            return serverMessage
        }

        override suspend fun recordOutgoingMediaFailure(clientMessageId: String, error: String, nextAttemptAt: Long, terminal: Boolean) {
            if (terminal) {
                updatedStages.add(clientMessageId to DirectChatUploadStage.FAILED)
                updatedStatuses.add(Triple(-1L, clientMessageId, MessageDeliveryStatus.FAILED))
            }
        }

        override suspend fun updateOutboxMediaStage(
            clientMessageId: String,
            uploadStage: DirectChatUploadStage,
            mediaUrl: String?,
            mediaThumbnailUrl: String?,
            error: String?
        ) {
            updatedStages.add(clientMessageId to uploadStage)
        }

        override suspend fun updateMessageDeliveryStatusByClientMessageId(
            conversationId: Long,
            clientMessageId: String,
            deliveryStatus: MessageDeliveryStatus
        ) {
            updatedStatuses.add(Triple(conversationId, clientMessageId, deliveryStatus))
        }

        override suspend fun cancelOutgoing(conversationId: Long, clientMessageId: String): List<String> {
            beforeCancelCommit()
            if (failCancellation) error("synthetic failed Room commit")
            val target = activeCommands.firstOrNull { it.clientMessageId == clientMessageId }
            val group = target?.groupId
            val ids = if (group == null) listOf(clientMessageId) else activeCommands
                .filter { it.conversationId == conversationId && it.groupId == group }.map { it.clientMessageId }
            cancelledCommands.addAll(ids)
            activeCommands = activeCommands.filterNot { it.clientMessageId in ids }
            return ids
        }
    }

    @Test
    fun restoredUploadedMediaDoesNotUploadAgain() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val api = FakeUploadsApi()
        val store = FakeMediaOutboxStore().apply {
            activeCommands = listOf(me.floow.domain.models.DirectChatOutboxCommand(
                clientMessageId = "restored",
                conversationId = 42L,
                text = "",
                contentType = "image",
                replyToMessageId = null,
                state = me.floow.domain.models.DirectChatOutboxState.QUEUED,
                attemptCount = 0,
                nextAttemptAt = 0,
                lastError = null,
                createdAt = 1,
                updatedAt = 1,
                localFilePath = "/tmp/photo.jpg",
                mediaUrl = "https://cdn.example/media/photo.jpg",
                mediaObjectKey = "media/photo.jpg",
                mediaMimeType = "image/jpeg",
                mediaSizeBytes = 1000,
                uploadStage = DirectChatUploadStage.UPLOADED,
            ))
        }
        val engine = MediaOutboxEngine(store, api, MediaOutboxVideoCircleTest.FakeChatsApi(), scope = scope, dispatcher = dispatcher)
        testScheduler.advanceUntilIdle()
        assertEquals(0, api.uploadCallCount)
        assertEquals(MediaOutboxStatus.Sent, engine.tasks.value["restored"]?.status)
    }

    @Test
    fun cancelDuringUploadDoesNotMarkSent() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val api = FakeUploadsApi().apply { simulateDelay = true }
        val store = FakeMediaOutboxStore()
        val engine = MediaOutboxEngine(store, api, MediaOutboxVideoCircleTest.FakeChatsApi(), scope = scope, dispatcher = dispatcher)
        engine.enqueue("cancel-active", 42L, "/tmp/photo.jpg", "image/jpeg", sizeBytes = 1000L)
        testScheduler.runCurrent()
        assertEquals(1, api.uploadCallCount)
        engine.cancel("cancel-active")
        testScheduler.advanceUntilIdle()
        assertEquals(MediaOutboxStatus.Cancelled, engine.tasks.value["cancel-active"]?.status)
        assertTrue(store.updatedStages.none { it.second == DirectChatUploadStage.SENT })
    }

    @Test
    fun successfulUploadTransitionsToSent() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val testScope = TestScope(testDispatcher)
        val uploadsApi = FakeUploadsApi(presignSuccess = true, uploadSuccess = true)
        val localStore = FakeMediaOutboxStore()

        val engine = MediaOutboxEngine(
            localStore = localStore,
            uploadsApi = uploadsApi,
            chatsApi = MediaOutboxVideoCircleTest.FakeChatsApi(),
            scope = testScope,
            dispatcher = testDispatcher,
        )

        engine.enqueue(
            clientMessageId = "msg_123",
            conversationId = 42L,
            filePath = "/tmp/video.mp4",
            mimeType = "video/mp4",
            sizeBytes = 1024 * 1024L,
        )

        testScheduler.advanceUntilIdle()

        val task = engine.tasks.value["msg_123"]
        assertEquals(MediaOutboxStatus.Sent, task?.status)
        assertEquals(1.0f, task?.progress)
        assertEquals("https://cdn.floow.me/media/test.mp4", task?.remoteMediaUrl)

        // Verify LocalStore was notified
        assertTrue(localStore.updatedStages.any { it.first == "msg_123" && it.second == DirectChatUploadStage.SENT })
        assertTrue(localStore.updatedStatuses.any { it.second == "msg_123" && it.third == MessageDeliveryStatus.SENT })
    }

    @Test
    fun failedUploadRetriesAndEventuallyFails() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val testScope = TestScope(testDispatcher)
        val uploadsApi = FakeUploadsApi(presignSuccess = false)
        val localStore = FakeMediaOutboxStore()

        val engine = MediaOutboxEngine(
            localStore = localStore,
            uploadsApi = uploadsApi,
            chatsApi = MediaOutboxVideoCircleTest.FakeChatsApi(),
            scope = testScope,
            dispatcher = testDispatcher,
            maxRetries = 2,
            retryBackoffBaseMs = 1000L,
        )

        engine.enqueue(
            clientMessageId = "msg_fail",
            conversationId = 42L,
            filePath = "/tmp/voice.ogg",
            mimeType = "audio/ogg",
            sizeBytes = 2048L,
        )

        // Run the first attempt
        testScheduler.runCurrent()

        // First attempt failed, retries is 1 < 2 -> Queued, scheduled with 1000ms backoff
        assertEquals(MediaOutboxStatus.Queued, engine.tasks.value["msg_fail"]?.status)
        assertEquals(1, engine.tasks.value["msg_fail"]?.attemptCount)

        // Advance time partially; retry shouldn't have fired yet
        testScheduler.advanceTimeBy(500L)
        assertEquals(MediaOutboxStatus.Queued, engine.tasks.value["msg_fail"]?.status)
        assertEquals(1, engine.tasks.value["msg_fail"]?.attemptCount)

        // Advance past backoff delay -> second attempt triggers automatically
        testScheduler.advanceUntilIdle()

        // Max retries reached (2) -> Failed automatically without manual intervention
        assertEquals(MediaOutboxStatus.Failed, engine.tasks.value["msg_fail"]?.status)
        assertTrue(localStore.updatedStages.any { it.first == "msg_fail" && it.second == DirectChatUploadStage.FAILED })
        assertTrue(localStore.updatedStatuses.any { it.second == "msg_fail" && it.third == MessageDeliveryStatus.FAILED })
    }

    @Test
    fun cancelUpdatesStatusAndCancelsInLocalStore() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val testScope = TestScope(testDispatcher)
        val uploadsApi = FakeUploadsApi()
        val localStore = FakeMediaOutboxStore()

        val engine = MediaOutboxEngine(
            localStore = localStore,
            uploadsApi = uploadsApi,
            chatsApi = MediaOutboxVideoCircleTest.FakeChatsApi(),
            scope = testScope,
            dispatcher = testDispatcher,
        )

        engine.enqueue(
            clientMessageId = "msg_cancel",
            conversationId = 42L,
            filePath = "/tmp/video.mp4",
            mimeType = "video/mp4",
            sizeBytes = 1000L,
        )

        engine.cancel("msg_cancel")
        testScheduler.advanceUntilIdle()

        assertEquals(MediaOutboxStatus.Cancelled, engine.tasks.value["msg_cancel"]?.status)
        assertTrue(localStore.cancelledCommands.contains("msg_cancel"))
    }

    @Test
    fun boundedParallelUploadConcurrencyUpToThree() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val testScope = TestScope(testDispatcher)
        val uploadsApi = FakeUploadsApi(presignSuccess = true, uploadSuccess = true).apply {
            simulateDelay = true
        }
        val localStore = FakeMediaOutboxStore()

        val engine = MediaOutboxEngine(
            localStore = localStore,
            uploadsApi = uploadsApi,
            chatsApi = MediaOutboxVideoCircleTest.FakeChatsApi(),
            scope = testScope,
            dispatcher = testDispatcher,
        )

        for (i in 1..5) {
            engine.enqueue(
                clientMessageId = "msg_parallel_$i",
                conversationId = 42L,
                filePath = "/tmp/img_$i.jpg",
                mimeType = "image/jpeg",
                sizeBytes = 1000L,
            )
        }

        testScheduler.advanceUntilIdle()

        assertEquals(3, uploadsApi.maxConcurrentUploads)
        for (i in 1..5) {
            assertEquals(MediaOutboxStatus.Sent, engine.tasks.value["msg_parallel_$i"]?.status)
        }
    }
}
