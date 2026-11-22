package me.floow.api.util

import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.floow.domain.lifecycle.AppLifecycleBridge
import me.floow.domain.network.NetworkMonitor
import me.floow.domain.realtime.RealtimeTransportPolicy
import me.floow.domain.utils.Logger

/** Consumer failures propagate to the collector; only transport failures are retried here. */
internal suspend fun collectTimelineSocket(
    network: NetworkMonitor?,
    logger: Logger,
    label: String,
    connect: suspend () -> WebSocketSession?,
    onOpen: (WebSocketSession) -> Unit = {},
    onClose: (WebSocketSession) -> Unit = {},
    consume: suspend (String) -> Boolean,
) {
    var backoff = RealtimeTransportPolicy.INITIAL_RECONNECT_DELAY_MS
    while (currentCoroutineContext().isActive) {
        AppLifecycleBridge.isForeground.first { it }
        network?.isOnline?.first { it }
        val session = try {
            connect() ?: return
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            logger.d(label, "WebSocket connect failed: ${error.message}")
            AppLifecycleBridge.delayWithForegroundWakeup(backoff)
            backoff = RealtimeTransportPolicy.nextReconnectDelay(backoff, false)
            continue
        }
        var applied = false
        onOpen(session)
        try {
            coroutineScope {
                val lifecycle = launch {
                    AppLifecycleBridge.isForeground.first { !it }
                    session.close(CloseReason(CloseReason.Codes.NORMAL, "App in background"))
                }
                try {
                    while (true) {
                        val received = session.incoming.receiveCatching()
                        val frame = received.getOrNull()
                        if (frame == null) {
                            received.exceptionOrNull()?.let { logger.d(label, "WebSocket closed: ${it.message}") }
                            break
                        }
                        if (frame is Frame.Text && consume(frame.readText())) applied = true
                    }
                } finally {
                    lifecycle.cancel()
                }
            }
        } finally {
            onClose(session)
            session.outgoing.close()
        }
        backoff = RealtimeTransportPolicy.nextReconnectDelay(backoff, applied)
        AppLifecycleBridge.delayWithForegroundWakeup(backoff)
    }
}
