package me.floow.app.rescue

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RescueSyncAckTest {
    @Test
    fun onlyACompleteAccountScopedResponseConfirmsTheBatch() {
        val ids = setOf("10", "20")
        val response = RescueSyncAck(
            success = true, userId = 42, profileSaved = true, maintenanceOk = true,
            posts = listOf(RescuePostResult("10", "saved"), RescuePostResult("20", "already_present")),
        )
        assertTrue(response.confirms("42", ids))
        assertFalse(response.confirms("43", ids))
        assertFalse(response.copy(profileSaved = false).confirms("42", ids))
        assertFalse(response.copy(maintenanceOk = false).confirms("42", ids))
        assertFalse(response.copy(posts = response.posts.take(1)).confirms("42", ids))
        assertFalse(response.copy(posts = listOf(response.posts.first(), response.posts.first())).confirms("42", ids))
        assertFalse(response.copy(posts = response.posts + RescuePostResult("30", "saved")).confirms("42", ids))
        assertFalse(response.copy(posts = response.posts.map { it.copy(status = "retryable_error") }).confirms("42", ids))
        assertFalse(RescueSyncAck(success = true, userId = 42).confirms("42", emptySet()))
    }
}
