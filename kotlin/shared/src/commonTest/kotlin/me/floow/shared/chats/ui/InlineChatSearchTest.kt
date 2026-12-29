package me.floow.shared.chats.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.floow.domain.models.DirectChatMessage
import me.floow.domain.models.DirectChatMessagesPage
import me.floow.domain.models.DirectChatPeer

class InlineChatSearchTest {
	@Test
	fun movesNewestFirstAndKeepsSelectedIndexAcrossOverlappingPages() {
		val search = InlineChatSearch()
		search.updateQuery("снег")
		assertTrue(search.loading)
		search.acceptPage(page(16, 18, next = 16))
		assertEquals(18L, search.activeMessageId)
		search.showOlder()
		assertEquals(16L, search.activeMessageId)
		search.showOlder()
		assertEquals(16L, search.requestedBeforeId)
		search.acceptPage(page(12, 16))
		assertEquals(listOf(18L, 16L, 12L), search.hits.map { it.id })
		assertEquals(12L, search.activeMessageId)
		search.showNewer()
		assertEquals(16L, search.activeMessageId)
		assertNull(search.nextBeforeId)
	}

	@Test
	fun filtersRequestsByTrimmedQueryAndResetsNavigationWhenQueryChanges() {
		val search = InlineChatSearch()
		search.updateQuery(" первая ")
		search.acceptPage(page(12, next = 12))
		val version = search.requestVersion
		search.updateQuery("первая")
		assertEquals(version, search.requestVersion)
		assertEquals(12L, search.activeMessageId)
		search.updateQuery("вторая")
		assertTrue(search.requestVersion > version)
		assertNull(search.activeMessageId)
		assertNull(search.requestedBeforeId)
		assertTrue(search.hits.isEmpty())
		search.updateQuery("")
		assertFalse(search.loading)
	}

	@Test
	fun retainsLoadedResultsOnPageFailureAndRetryHonorsNavigationIntent() {
		val search = InlineChatSearch()
		search.updateQuery("снег")
		search.acceptPage(page(14, next = 14))
		search.showOlder()
		search.acceptPage(null)
		assertTrue(search.failed)
		assertEquals(14L, search.activeMessageId)
		search.retry()
		assertTrue(search.loading)
		assertEquals(14L, search.requestedBeforeId)
		search.acceptPage(page(12, next = 14))
		assertEquals(12L, search.activeMessageId)
		assertFalse(search.failed)
		assertNull(search.nextBeforeId, "Repeated cursors must not loop")
	}

	@Test
	fun listSelectionReturnsToChatAtSelectedMatch() {
		val search = InlineChatSearch()
		search.updateQuery("снег")
		search.acceptPage(page(4, 7))
		search.showResults = true
		search.openHit(1)
		assertEquals(4L, search.activeMessageId)
		assertFalse(search.showResults)
	}

	private fun page(vararg ids: Long, next: Long? = null) = DirectChatMessagesPage(
		items = ids.map { id ->
			DirectChatMessage(
				id = id,
				conversationId = 1,
				sender = DirectChatPeer("peer", "peer", null, null),
				text = "снег",
				replyToMessageId = null,
				replyToMessageText = null,
				isPinned = false,
				pinnedAt = null,
				pinnedByUserId = null,
				createdAt = id,
				updatedAt = id,
			)
		},
		nextBeforeId = next,
		peerLastReadMessageId = null,
	)
}
