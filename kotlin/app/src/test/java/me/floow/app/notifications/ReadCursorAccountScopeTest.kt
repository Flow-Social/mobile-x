package me.floow.app.notifications

import me.floow.domain.data.repos.ReadCursorScopes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadCursorAccountScopeTest {
    @Test
    fun samePostAndRepliesUseSeparateReadQueuesForEachAccount() {
        val comments = ReadCursorScopes.comments("same-post")
        val replies = ReadCursorScopes.replies("replies")
        assertNotEquals(ReadCursorScopes.forAccount("a", comments), ReadCursorScopes.forAccount("b", comments))
        assertNotEquals(ReadCursorScopes.forAccount("a", replies), ReadCursorScopes.forAccount("b", replies))
        assertNotEquals(ReadCursorScopes.forAccount("A", comments), ReadCursorScopes.forAccount("a", comments))
        assertNull(ReadCursorScopes.forAccount(null, comments))
        assertTrue(isOwnedCommentsReadWork("a", "a"))
        assertFalse(isOwnedCommentsReadWork("a", "b"))
        assertFalse(isOwnedCommentsReadWork(null, "b")) // pre-upgrade work has no provable owner
    }
}
