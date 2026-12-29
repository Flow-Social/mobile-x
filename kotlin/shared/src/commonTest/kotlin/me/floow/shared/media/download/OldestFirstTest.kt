package me.floow.shared.media.download

import me.floow.domain.media.OldestFirst
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OldestFirstTest {
    @Test fun partialEvictionHeapOrdersOnlyNeededOldestEntries() {
        var comparisons = 0
        val entries = (1..10000).reversed().toList()
        val heap = OldestFirst(entries, Comparator<Int> { a,b -> comparisons++; a.compareTo(b) })
        assertEquals((1..8).toList(), List(8) { heap.pop() })
        assertTrue(comparisons < entries.size * 3)
        assertEquals(10000,entries.first())
        assertNull(OldestFirst(emptyList<Int>(), naturalOrder()).pop())
    }
}
