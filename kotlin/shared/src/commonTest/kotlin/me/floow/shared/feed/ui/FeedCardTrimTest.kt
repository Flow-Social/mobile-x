package me.floow.shared.feed.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FeedCardTrimTest {
    @Test
    fun keepsSurrogatePairsIntactAndDoesNotMeasureTheSameTrimmedPrefixTwice() {
        val probes = mutableSetOf<String>()
        val prefix = fittingFeedTextPrefix("ab😀        next", 13) {
            assertTrue(it.lastOrNull()?.isHighSurrogate() != true)
            assertTrue(probes.add(it), "duplicate measurement")
            it.length <= 4
        }
        assertEquals("ab😀", prefix)
        assertTrue(probes.size < 10)
    }
}
