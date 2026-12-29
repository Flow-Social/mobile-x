package me.floow.database.localstore

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class RepliesDurableBoundaryTest {
    @Test
    fun sixHundredFiftyAfterOfflineReopenStillHaveTheCompleteLoadedRange() {
        val history = (1L..650L).map { it * 5 } // sparse server IDs
        val cached = mutableSetOf<Long>()
        var durable: RepliesDurableBoundary? = null
        var requestedCursor: String? = null
        val pages = history.asReversed().chunked(100)
        pages.forEachIndexed { index, batch ->
            cached.addAll(batch)
            val nextCursor = pages.getOrNull(index + 1)?.let { "after:${batch.last()}" }
            durable = updateRepliesBoundary(durable, requestedCursor, nextCursor, batch.last(), index > 0, null)
            requestedCursor = nextCursor
        }
        // Only retained rows and persisted metadata survive the close. Refresh is offline.
        assertEquals(history, cached.sorted())
        assertNull(displayedRepliesBoundary(durable?.encode(), cached.max()))
        assertEquals(durable, decodeRepliesBoundary(durable?.encode()))
    }

    @Test
    @OptIn(ExperimentalEncodingApi::class)
    fun evictedRowsCannotBeSkippedByTerminalSessionCursor() {
        val history = (1L..980L).map { it * 5 }
        val cached = mutableSetOf<Long>()
        val browsing = mutableSetOf<Long>()
        var durable: RepliesDurableBoundary? = null
        var requestedCursor: String? = null
        val pages = history.asReversed().chunked(100)
        pages.forEachIndexed { index, batch ->
            browsing.addAll(batch)
            cached.addAll(batch)
            val evicted = cached.sortedDescending().drop(MAX_CACHED_REPLIES)
            cached.removeAll(evicted)
            val nextCursor = pages.getOrNull(index + 1)?.let { "after:${batch.last()}" }
            durable = updateRepliesBoundary(durable, requestedCursor, nextCursor, batch.last(), index > 0,
                cached.min().takeIf { evicted.isNotEmpty() })
            requestedCursor = nextCursor
        }
        assertEquals(history, browsing.sorted())
        assertNull(requestedCursor) // the viewing session has finished
        assertEquals(MAX_CACHED_REPLIES, cached.size)

        val bookmark = assertNotNull(displayedRepliesBoundary(durable?.encode(), cached.max()))
        val upperBoundMicros = Base64.decode(bookmark).decodeToString().split(':')[1].toLong()
        assertEquals((cached.min() + 1L) * 1_000L, upperBoundMicros)
        val fetchedAfterReconnect = history.filter { it * 1_000L < upperBoundMicros }
        assertEquals(history, (cached + fetchedAfterReconnect).sorted())
    }

    @Test
    fun legacyAndDisjointHeadNeverUseAnUnverifiedOlderCursor() {
        val old = displayedRepliesBoundary("past-an-evicted-page", 600L)
        assertEquals(conservativeRepliesCursor(600L), old)
        val verified = RepliesDurableBoundary(1L, null)
        val disjoint = updateRepliesBoundary(verified, null, "head-next", 201L, false, 40L)
        assertEquals("head-next", disjoint?.cursor)
        val bridged = updateRepliesBoundary(disjoint, "head-next", "bridge-next", 101L, true, null)
        assertEquals("bridge-next", bridged?.cursor)
    }
}
