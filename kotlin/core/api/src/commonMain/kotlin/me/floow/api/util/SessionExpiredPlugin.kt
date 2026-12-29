package me.floow.api.util

import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.util.AttributeKey

class SessionExpiredConfig {
    var captureUnauthorizedHandler: (String) -> (() -> Unit)? = { null }
}

val SessionExpiredPlugin = createClientPlugin("SessionExpiredPlugin", ::SessionExpiredConfig) {
    val capture = pluginConfig.captureUnauthorizedHandler
    val handlerKey = AttributeKey<() -> Unit>("FlowUnauthorizedSession")
    onRequest { request, _ ->
        val header = request.headers[HttpHeaders.Authorization] ?: request.headers["X-Authorization-Token"]
        val token = header?.trim()?.let { value ->
            if (value.startsWith("Bearer ", ignoreCase = true)) value.substring(7).trim() else value
        }?.takeIf(String::isNotEmpty)
        // Bind before the send/retry pipeline; a late response must not rebind the same token.
        token?.let(capture)?.let { request.attributes.put(handlerKey, it) }
    }
    on(Send) { request ->
        val call = proceed(request)
        if (call.response.status == HttpStatusCode.Unauthorized) request.attributes.getOrNull(handlerKey)?.invoke()
        // The server does not expose a refresh endpoint. Never replay a mutation on 401.
        call
    }
}
