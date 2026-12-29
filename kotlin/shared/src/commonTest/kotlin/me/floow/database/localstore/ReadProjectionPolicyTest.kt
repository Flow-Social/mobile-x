package me.floow.database.localstore

import me.floow.database.dbo.DirectChatReadStateEntity
import me.floow.domain.models.DirectChatReadState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class ReadProjectionPolicyTest {
    private val pending = DirectChatReadStateEntity(7, 120, 0, null, 120, 7, 1)
    private fun server(cursor: Long, version: Long, maximum: Long) =
        DirectChatReadState(7, cursor, 20, cursor + 1, maximum, version)

    @Test fun sameVersionStaleEventNeverRollsBackOfflineRead() {
        val merged = resolveReadProjection(server(100, 7, 120), pending, 120)
        assertEquals(120L, merged.cursor)
        assertEquals(7L, merged.version)
        assertFalse(merged.useIncoming)
        assertTrue(merged.keepKnownUnread)
    }

    @Test fun higherServerVersionWithOlderCursorKeepsPendingReadAndAcceptsNewHistory() {
        val merged = resolveReadProjection(server(100, 8, 140), pending, 120)
        assertEquals(120L, merged.cursor)
        assertEquals(8L, merged.version)
        assertFalse(merged.useIncoming)
        assertFalse(merged.keepKnownUnread) // recalculate against known incoming rows
    }

    @Test fun anotherDeviceMayAdvanceReadAndOldVersionNeverWins() {
        val ack = resolveReadProjection(server(150, 8, 150), pending, 120)
        assertTrue(ack.useIncoming)
        assertEquals(150L, ack.cursor)
        val stale = resolveReadProjection(server(150, 6, 150), pending, 150)
        assertFalse(stale.useIncoming)
        assertEquals(150L, stale.cursor)
        assertEquals(7L, stale.version)
    }
}
