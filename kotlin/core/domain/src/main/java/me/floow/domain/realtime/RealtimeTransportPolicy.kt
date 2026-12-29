package me.floow.domain.realtime

import me.floow.domain.utils.computeExponentialBackoffWithJitter

/** Shared transport policy for every timeline: chats, comments and replies. */
object RealtimeTransportPolicy {
    const val INITIAL_RECONNECT_DELAY_MS = 1_000L
    const val MAX_RECONNECT_DELAY_MS = 30_000L

    fun nextReconnectDelay(currentDelayMs: Long, receivedAnyEvent: Boolean): Long {
        if (receivedAnyEvent) return INITIAL_RECONNECT_DELAY_MS
        return computeExponentialBackoffWithJitter(
            currentDelayMs = currentDelayMs,
            minDelayMs = INITIAL_RECONNECT_DELAY_MS,
            maxDelayMs = MAX_RECONNECT_DELAY_MS,
        )
    }
}
