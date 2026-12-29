package me.floow.app.notifications

import org.junit.Assert.*
import org.junit.Test

class AccountRefreshThrottleTest {
    @Test fun accountAndSameAccountReloginDoNotInheritRefreshLimits() {
        val throttle = AccountRefreshThrottle()
        val a = AccountRefreshThrottle.Account("a", 0)
        val b = AccountRefreshThrottle.Account("b", 1)
        val next = AccountRefreshThrottle.Account("b", 2)
        assertTrue(throttle.shouldRefreshConversation(a, 1, 100))
        assertTrue(throttle.shouldRefreshConversations(a, 100))
        assertFalse(throttle.shouldRefreshConversation(a, 1, 101))
        assertFalse(throttle.shouldRefreshConversations(a, 101))
        assertTrue(throttle.shouldRefreshConversation(b, 1, 101))
        assertTrue(throttle.shouldRefreshConversations(b, 101))
        assertTrue(throttle.shouldRefreshConversation(next, 1, 102))
        assertTrue(throttle.shouldRefreshConversations(next, 102))
        assertTrue(throttle.shouldRefreshConversations(next, 103, force = true))
    }
}
