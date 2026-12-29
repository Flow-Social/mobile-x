package me.floow.data.repos

import me.floow.domain.api.models.NotificationActorItem
import me.floow.domain.api.models.NotificationItem
import me.floow.domain.api.models.NotificationsRealtimeEvent
import me.floow.domain.models.UserNotification
import me.floow.domain.models.UserNotificationActor
import me.floow.domain.models.UserNotificationsPage
import org.junit.Assert.assertEquals
import org.junit.Test

class RepliesRealtimeGapPolicyTest {
	@Test
	fun `hello and read updates do not advance the replay position`() {
		val hello = NotificationsRealtimeEvent.Hello("replies", 90L, 3, 100L, 134L)
		val read = NotificationsRealtimeEvent.ReadStateUpdated("replies", 107L, 1, 134L, 134L)
		assertEquals(0L, hello.toMeta().maxSeq)
		assertEquals(0L, read.toMeta().maxSeq)
		assertEquals(107L, read.toMeta().lastReadSeq)
	}

	@Test
	fun `sparse global IDs advance only through the individual event`() {
		assertEquals(listOf(100L, 107L, 134L), listOf(100L, 107L, 134L).map { seq ->
			val notification = NotificationItem(
				id = seq.toString(), seq = seq, type = "comment_on_post", channel = "replies",
				actor = NotificationActorItem("5", null, null, null), postId = "1", commentId = "2",
				threadId = "2", replyToCommentId = null, commentText = null, replyToCommentText = null,
				title = "test", body = "fixture", isRead = false, readAt = null, createdAt = 1L, updatedAt = 1L,
			)
			NotificationsRealtimeEvent.NotificationCreated("replies", notification, 90L, 3, 100L, 134L, true)
				.toMeta().maxSeq
		})
	}

	@Test fun `disjoint cached history resumes from new page and fills gap beyond durable cap`() {
		fun items(r: IntRange) = r.map { n -> UserNotification(n.toString(), n.toLong(), "comment_on_post", "replies", UserNotificationActor("1",null,null,null), "1","1","1", null,null,null,"title","body",false,null,n.toLong(),n.toLong()) }
		val cached=items(1..100)
		val head=UserNotificationsPage(items(201..300), "after201")
		val start=mergeOlderReplies(null,cached,head)
		assertEquals("after201",displayRepliesPage(head,start).nextCursor)
		val filled=mergeOlderReplies(start,cached,UserNotificationsPage(items(101..200),"after101"))
		assertEquals((1L..300L).toList(),displayRepliesPage(head,filled).items.map { it.seq })
		val capped=UserNotificationsPage(items(201..700),"cache-boundary",lastReadSeq=120)
		val history=mergeOlderReplies(null,capped.items,UserNotificationsPage(items(101..200),"after101"))
		assertEquals(600,displayRepliesPage(capped,history).items.size)
		assertEquals("after101",displayRepliesPage(capped,history).nextCursor)
		assertEquals(true,displayRepliesPage(capped,history).items.first().isRead)
	}
}
