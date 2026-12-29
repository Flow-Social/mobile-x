package me.floow.app.navigation

import me.floow.domain.deeplink.DeepLinkUrls
import me.floow.domain.deeplink.FlowLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FlowDeepLinkHandlerTest {
    @Test
    fun generatedShareAndQrLinksResolveToTheSameDestination() {
        for (alias in listOf("capital-cat", "Богдан", "profile", "post")) {
            assertEquals(FlowLink.Profile(alias), DeepLinkUrls.parse(DeepLinkUrls.profileUrl(alias)))
            assertEquals(FlowLink.Profile(alias), DeepLinkUrls.parse(DeepLinkUrls.profileQrIntentUrl(alias)))
            assertEquals(FlowLink.Post("848"), DeepLinkUrls.parse(DeepLinkUrls.postUrl("848", alias)))
        }
        assertEquals(FlowLink.Post("848"), DeepLinkUrls.parse(DeepLinkUrls.postUrl("848", null)))
        assertEquals(FlowLink.Post("848"), DeepLinkUrls.parse("https://floow.me//848"))
    }

    @Test
    fun pushKeepsConcreteMessageAndEscapedPeerData() {
        val avatar = "https://example.test/a?x=1&y=2"
        val expected = FlowLink.Chat(123, 456, "peer", "Кот + кот", avatar)
        val android = DeepLinkUrls.chatNotificationUrl(123, "456", "peer", "Кот + кот", avatar)!!
        assertEquals(expected, DeepLinkUrls.parse(android))
        assertEquals(expected, DeepLinkUrls.notificationTarget(mapOf(
            "conversation_id" to "123", "message_id" to "456", "sender_id" to "peer",
            "sender_name" to "Кот + кот", "sender_avatar_url" to avatar,
        )))
        assertEquals(456L, (expected.toSubscreen() as FlowSubscreen.DirectChat).anchorMessageId)
        assertEquals(FlowLink.Chat(123, 456), DeepLinkUrls.parse("floow://chat/123/456"))
        assertNull(DeepLinkUrls.parse("me.floow.app://chat?conversation_id=-1"))
    }

    @Test
    fun repliesPreserveCommentAndFallbackTargets() {
        val target = FlowLink.Comments("9", "8", "7")
        val android = DeepLinkUrls.repliesNotificationUrl("146", "9", "8", "7", "3")!!
        assertEquals(target, DeepLinkUrls.parse(android))
        assertEquals(target, DeepLinkUrls.notificationTarget(mapOf(
            "type" to "reply", "post_id" to "9", "comment_id" to "8",
            "reply_to_comment_id" to "7", "thread_id" to "3",
        )))
        assertEquals(FlowSubscreen.Comments("9", "8", "7"), target.toSubscreen())
        assertEquals(FlowLink.Replies, DeepLinkUrls.parse("floow://replies"))
    }

    @Test
    fun allowedHostsAreExactAndMalformedEscapesAreRejected() {
        assertNull(DeepLinkUrls.parse("https://flow.setka.cyou.evil.test/profile/123"))
        assertNull(DeepLinkUrls.parse("https://flow.setka.cyou@evil.test/profile/123"))
        assertNull(DeepLinkUrls.parse("https://flow.setka.cyou/profile/%F"))
        assertNull(DeepLinkUrls.parse("https://flow.setka.cyou/profile/%00"))
        assertNull(DeepLinkUrls.parse("https://flow.setka.cyou/terms"))
        assertEquals(FlowLink.Profile("name"), DeepLinkUrls.parse("https://FLOW-SOCIAL.GITHUB.IO/profile/name"))
    }

    @Test
    fun preCompositionLinkWaitsForAcknowledgementAndNeverReplaysAfterward() {
        val queue = PendingFlowLinks()
        val link = FlowLink.Chat(123, 456)
        queue.offer(link)
        queue.offer(link)
        val entry = queue.entries.value.single()
        assertEquals(link, entry.link)
        queue.offer(FlowLink.Replies)
        queue.acknowledge(entry)
        assertEquals(FlowLink.Replies, queue.entries.value.single().link)
        queue.clear()
        assertTrue(queue.entries.value.isEmpty())
    }
}
