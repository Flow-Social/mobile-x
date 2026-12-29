package me.floow.shared.chats.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.cache.DirectChatsLocalStore
import me.floow.domain.data.repos.ChatsRepository
import me.floow.domain.lifecycle.AppLifecycleBridge
import me.floow.domain.utils.Logger
import me.floow.domain.utils.currentTimeMillis

/** The queue and its wake-up deadline are durable; this only owns the foreground drain. */
internal suspend fun runForegroundTextOutbox(
    auth: AuthenticationManager,
    repository: ChatsRepository,
    localStore: DirectChatsLocalStore,
    logger: Logger,
) {
    combine(auth.authenticationStateFlow, AppLifecycleBridge.isForeground) { _, foreground ->
        foreground && auth.isSignedIn()
    }.distinctUntilChanged().collectLatest { active ->
        if (!active) return@collectLatest
        try {
            localStore.pruneTerminalOutbox(currentTimeMillis())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            logger.d("ForegroundTextOutbox", "Could not prune completed messages")
        }
        val deadlines = localStore.observeNextTextOutgoingAttempt()
        while (true) {
            try {
                val deadline = deadlines.first { it != null } ?: continue
                val delayMillis = deadline - currentTimeMillis()
                if (delayMillis > 0) {
                    // New work can arrive before a scheduled retry. Room invalidation wakes us sooner.
                    withTimeoutOrNull(delayMillis) { deadlines.first { it != deadline } }
                } else {
                    repository.flushPendingOutgoingMessages()
                    // A UI send or Android worker may still own the next due command.
                    delay(100)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                logger.d("ForegroundTextOutbox", "Could not drain pending messages")
                delay(1_000)
            }
        }
    }
}
