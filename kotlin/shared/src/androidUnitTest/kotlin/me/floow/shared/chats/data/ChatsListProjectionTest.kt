package me.floow.shared.chats.data

import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.auth.models.AuthState
import me.floow.domain.auth.models.AuthenticationResult
import me.floow.domain.data.repos.ChatsRepository
import me.floow.domain.data.repos.NotificationsRealtimeRepository
import me.floow.domain.data.repos.PresenceRepository
import me.floow.domain.data.repos.RepliesRealtimeState
import me.floow.domain.models.DirectChatConversation
import me.floow.domain.models.DirectChatMessage
import me.floow.domain.models.DirectChatMessageMedia
import me.floow.domain.models.DirectChatPeer
import me.floow.domain.models.DirectChatReadState
import me.floow.domain.models.DirectChatRealtimeEvent
import me.floow.domain.models.MessageDeliveryStatus
import me.floow.domain.models.UserPresence
import me.floow.shared.chats.model.ChatListItemModel
import me.floow.shared.chats.model.ConversationActivityState
import me.floow.shared.chats.uilogic.ConversationActivityStore
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChatsListProjectionTest {
    @Test
    fun oneRowUpdatesReuse399DialogProjectionsAndPreserveOrdering() = withFixture {
        replies.value = RepliesRealtimeState(page = replies.value.page.copy(unreadCount = 1))
        val start = rows()
        assertEquals(401, start.size)
        assertEquals(listOf("replies", "saved"), start.take(2).map { it.id })

        presence.value = mapOf(TARGET_KEY to status(TARGET_KEY, true))
        val online = rows()
        checkSingleRow(start, online)
        assertTrue(online[targetIndex].isOnline)

        read.value = mapOf(TARGET_ID to readState(0))
        val locallyRead = rows()
        checkSingleRow(online, locallyRead)
        assertEquals(0, locallyRead[targetIndex].unreadCount)
        read.value = emptyMap()
        assertEquals(start[targetIndex].unreadCount, rows()[targetIndex].unreadCount)

        activity.setDraftTextByKey(TARGET_KEY, "  unsent text  ")
        activity.setLocalActivity(TARGET_ID, ConversationActivityState.Draft(1, "unsent text"))
        assertEquals(ConversationActivityState.Draft(1, "unsent text"), rows()[targetIndex].activityState)
        activity.clearLocalActivity(TARGET_ID)
        assertEquals(ConversationActivityState.Draft(0, "unsent text"), rows()[targetIndex].activityState)
        assertTrue(events.tryEmit(typing(true)))
        assertTrue(rows()[targetIndex].activityState is ConversationActivityState.Typing)
        assertTrue(events.tryEmit(typing(false)))
        assertEquals(ConversationActivityState.Draft(0, "unsent text"), rows()[targetIndex].activityState)
        activity.setDraftTextByKey(TARGET_KEY, "")

        replies.value = RepliesRealtimeState(page = replies.value.page.copy(unreadCount = 3))
        val beforeReplies = rows()
        assertEquals(ConversationActivityState.None, beforeReplies[targetIndex].activityState)
        replies.value = RepliesRealtimeState(page = replies.value.page.copy(unreadCount = 4))
        val afterReplies = rows()
        assertEquals(4, afterReplies.first().unreadCount)
        assertEquals(400, beforeReplies.indices.count { beforeReplies[it] === afterReplies[it] })

        // Duplicates are keyed by visible row ID, not only conversation _id_.
        // An older but newly pinned row with the same peer wins, and an
        // older unpinned row remains hidden without losing the live projection.
        val target = conversations.value.single { it.id == TARGET_ID }
        val duplicate = target.copy(id = 9_000, isPinned = true, pinnedAt = Long.MAX_VALUE)
        conversations.value += duplicate
        assertEquals(401, rows().size)
        assertEquals(duplicate.id, rows()[2].conversationId)
        conversations.value = conversations.value.filterNot { it.id == duplicate.id }
        assertEquals(target.id, rows()[targetIndex].conversationId)
        assertTrue(rows()[targetIndex].isOnline)

        auth.value = AuthState.EndingSession
        assertNull(repository.observeChats().value)
    }

    @Test
    fun measureRepositorySingleRowUpdatesWith400SeededDialogs() = withFixture {
        assertEquals(401, rows().size)
        val onlineKeys = (1..80).map { "peer-$it" }
        val prior = onlineKeys.associateWith { status(it, true) }
        val presenceInputs = listOf(prior + (TARGET_KEY to status(TARGET_KEY, true)), prior + (TARGET_KEY to status(TARGET_KEY, false)))
        val priorRead = (1L..80L).associateWith { readState(0).copy(conversationId = it) }
        val readInputs = listOf(priorRead + (TARGET_ID to readState(0)), priorRead + (TARGET_ID to readState(2)))
        measure("presence", change = { presence.value = presenceInputs[it] }) { step, row ->
            assertEquals(step == 0, row.isOnline)
        }
        measure("read-state", change = { read.value = readInputs[it] }) { step, row ->
            assertEquals(step * 2, row.unreadCount)
        }
    }

    private fun Fixture.measure(name: String, change: (Int) -> Unit, verify: (Int, ChatListItemModel) -> Unit) {
        val bean = ManagementFactory.getPlatformMXBean(ThreadMXBean::class.java)
            ?.takeIf { it.isThreadAllocatedMemorySupported }
        if (bean?.isThreadAllocatedMemoryEnabled == false) bean.isThreadAllocatedMemoryEnabled = true
        @Suppress("DEPRECATION")
        val threadId = Thread.currentThread().id
        val rowIndex = targetIndex
        val warmup = 2_000
        val samples = 4_000
        repeat(warmup) { change(it and 1) }

        val timings = LongArray(samples)
        val firstRows = rows()
        val allocatedBefore = bean?.getThreadAllocatedBytes(threadId)
        repeat(samples) { i ->
            val step = i and 1
            val start = System.nanoTime()
            change(step)
            timings[i] = System.nanoTime() - start
            // Without this check a conflated/asynchronous source could make a
            // fake measurement that times sending instead of actual projection.
            verify(step, rows()[rowIndex])
        }
        val allocatedAfter = bean?.getThreadAllocatedBytes(threadId)
        val sum = timings.sum()
        timings.sort()

        // Compare opposite states, since the elapsed loop finishes at its start state.
        assertEquals(firstRows.map { it.id }, rows().map { it.id })
        val before = rows()
        change(0)
        val reused = checkSingleRow(before, rows())
        val bytes = allocatedBefore?.let { ((checkNotNull(allocatedAfter) - it) / samples).toString() } ?: "n/a"
        println("M20 $name dialogs=400 ns_mean=${sum / samples} ns_p50=${timings[samples / 2]} ns_p95=${timings[samples * 95 / 100]} ns_p99=${timings[samples * 99 / 100]} thread_bytes_per_update=$bytes reused_rows=$reused/${before.size}")
    }

    private fun checkSingleRow(before: List<ChatListItemModel>, after: List<ChatListItemModel>): Int {
        assertEquals(before.map { it.id }, after.map { it.id })
        val changed = before.indices.filter { before[it] !== after[it] }
        assertEquals(listOf(TARGET_ID), changed.map { after[it].conversationId })
        assertNotSame(before[changed.single()], after[changed.single()])
        return before.size - changed.size
    }

    private fun withFixture(block: Fixture.() -> Unit) {
        val fixture = Fixture()
        try {
            fixture.block()
        } finally {
            fixture.scope.cancel()
        }
    }

    private class Fixture {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val auth = MutableStateFlow<AuthState>(AuthState.HasResult(AuthenticationResult.Success("test-token", false)))
        val conversations = MutableStateFlow(List(400) { makeConversation(it + 1L) }.shuffled(kotlin.random.Random(42)))
        val read = MutableStateFlow<Map<Long, DirectChatReadState>>(emptyMap())
        val presence = MutableStateFlow<Map<String, UserPresence>>(emptyMap())
        val replies = MutableStateFlow(RepliesRealtimeState())
        val events = MutableSharedFlow<DirectChatRealtimeEvent>(extraBufferCapacity = 1)
        val activity = ConversationActivityStore()
        val repository = AndroidChatsListRepository(
            chatsRepository = stub<ChatsRepository> { method ->
                when (method) {
                    "observeConversations" -> conversations
                    "observeLocalReadStates" -> read
                    "subscribeAllConversations" -> events
                    else -> error("Unexpected chat call: $method")
                }
            },
            notificationsRealtimeRepository = stub<NotificationsRealtimeRepository> { method ->
                check(method == "getRepliesState") { "Unexpected notifications call: $method" }
                replies
            },
            presenceRepository = object : PresenceRepository {
                override val presences = presence
                override fun setTargets(owner: String, userIds: List<String>, priority: Boolean) = Unit
                override fun clearTargets(owner: String) = Unit
            },
            authenticationManager = stub<AuthenticationManager> { method ->
                when (method) {
                    "getAuthenticationStateFlow" -> auth
                    "getSelfUserIdOrNull" -> SELF
                    else -> error("Unexpected auth call: $method")
                }
            },
            activityStore = activity,
            scope = scope,
        )

        fun rows(): List<ChatListItemModel> = checkNotNull(repository.observeChats().value)
        val targetIndex: Int get() = rows().indexOfFirst { it.conversationId == TARGET_ID }
    }

    private companion object {
        const val SELF = "fixture-self"
        const val TARGET_ID = 207L
        const val TARGET_KEY = "peer-207"

        inline fun <reified T> stub(crossinline invoke: (String) -> Any?): T = Proxy.newProxyInstance(
            T::class.java.classLoader,
            arrayOf(T::class.java),
        ) { _, method, _ -> invoke(method.name) } as T

        fun status(id: String, online: Boolean) = UserPresence(id, online, null, 1_767_000_000_000L)
        fun readState(count: Int) = DirectChatReadState(TARGET_ID, 100, count, null, 103)
        fun typing(active: Boolean) = DirectChatRealtimeEvent.Typing(
            conversationId = TARGET_ID, eventId = null, actorUserId = TARGET_KEY, isTyping = active,
            typingTtlMs = 4_500, seq = 0, lastReadMessageId = 100, unreadCount = 1,
            firstUnreadId = 101, maxMessageId = 103,
        )

        fun makeConversation(id: Long): DirectChatConversation {
            val peer = DirectChatPeer(
                id = if (id == 1L) SELF else "peer-$id", username = "user$id",
                name = "User $id", avatarUrl = "https://example.test/avatars/$id.jpg",
            )
            val time = 1_767_000_000_000L - id * 3_600_000L
            val message = DirectChatMessage(
                id = if (id % 29 == 0L) -id else id * 15, conversationId = id,
                sender = if (id % 3 == 0L) peer.copy(id = SELF) else peer,
                text = if (id % 7 == 0L) "" else "Latest chat message $id",
                contentType = if (id % 7 == 0L) "image" else "text",
                media = if (id % 7 == 0L) DirectChatMessageMedia(
                    url = "https://example.test/chats/$id.jpg", objectKey = "fixture/$id",
                    mimeType = "image/jpeg", sizeBytes = 41_383,
                ) else null,
                isPinned = false, pinnedAt = null, pinnedByUserId = null,
                replyToMessageId = null, replyToMessageText = null,
                deliveryStatus = if (id % 29 == 0L) MessageDeliveryStatus.SENDING else MessageDeliveryStatus.SENT,
                createdAt = time, updatedAt = time,
            )
            val pinned = id % 51 == 0L
            return DirectChatConversation(
                id = id, kind = if (id == 1L) "saved_messages" else "direct", peer = peer,
                lastMessage = message.takeUnless { id % 13 == 0L },
                unreadCount = (id % 7).toInt(), lastReadMessageId = id * 15 - 5,
                createdAt = time - 86_400_000, updatedAt = time,
                isMuted = id % 11 == 0L, isPinned = pinned, pinnedAt = time.takeIf { pinned },
            )
        }
    }
}
