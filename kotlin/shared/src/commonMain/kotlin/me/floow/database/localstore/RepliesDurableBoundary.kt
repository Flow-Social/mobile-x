package me.floow.database.localstore

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

// Untagged v46-and-earlier values can already be past rows that were evicted.
private const val VERIFIED = "retained-v2:"

internal data class RepliesDurableBoundary(val oldestVerifiedMillis: Long?, val cursor: String?) {
    fun encode(): String = VERIFIED + (oldestVerifiedMillis?.toString() ?: "") + ":" + cursor.orEmpty()

    fun clipToRetained(oldestRetainedMillis: Long?): RepliesDurableBoundary =
        if (oldestRetainedMillis != null && oldestVerifiedMillis != null && oldestRetainedMillis >= oldestVerifiedMillis) {
            RepliesDurableBoundary(oldestRetainedMillis, conservativeRepliesCursor(oldestRetainedMillis))
        } else this
}

internal fun decodeRepliesBoundary(stored: String?): RepliesDurableBoundary? {
    if (stored?.startsWith(VERIFIED) != true) return null
    val parts = stored.removePrefix(VERIFIED).split(":", limit = 2)
    if (parts.size != 2) return null
    return RepliesDurableBoundary(parts[0].toLongOrNull(), parts[1].takeIf(String::isNotEmpty))
}

internal fun displayedRepliesBoundary(stored: String?, newestMillis: Long?): String? {
    val boundary = decodeRepliesBoundary(stored)
    return if (boundary != null) boundary.cursor else newestMillis?.let(::conservativeRepliesCursor)
}

internal fun updateRepliesBoundary(
    previous: RepliesDurableBoundary?,
    requestedCursor: String?,
    incomingCursor: String?,
    incomingOldestMillis: Long?,
    headIntersectsVerifiedHistory: Boolean,
    trimmedToOldestMillis: Long?,
): RepliesDurableBoundary? {
    val isHead = requestedCursor == null
    val advancesDurableRange = !isHead && previous != null && requestedCursor == previous.cursor
    val boundary = when {
        isHead && (previous == null || !headIntersectsVerifiedHistory || incomingCursor == null) ->
            RepliesDurableBoundary(incomingOldestMillis, incomingCursor)
        advancesDurableRange ->
            RepliesDurableBoundary(incomingOldestMillis ?: previous?.oldestVerifiedMillis, incomingCursor)
        else -> previous
    }
    return boundary?.clipToRetained(trimmedToOldestMillis)
}

// Go paginates at microsecond precision, while payloads and Room retain milliseconds.
// Start after the *whole* boundary millisecond: duplicate rows are harmless, skipped rows aren't.
@OptIn(ExperimentalEncodingApi::class)
internal fun conservativeRepliesCursor(createdAtMillis: Long): String =
    Base64.encode("v2:${(createdAtMillis + 1L) * 1000L}:${Long.MAX_VALUE}".encodeToByteArray())
