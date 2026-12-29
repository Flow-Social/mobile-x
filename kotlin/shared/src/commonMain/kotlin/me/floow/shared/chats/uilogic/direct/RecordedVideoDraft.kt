package me.floow.shared.chats.uilogic.direct

import kotlin.random.Random
import me.floow.domain.utils.currentTimeMillis

// Numeric account/peer identifiers (and "saved"/"conversation_*") are normal.
// An injective filename encoding avoids account/destination collisions.
private fun encodeIdentity(value: String): String = value.encodeToByteArray().joinToString("") {
    (it.toInt() and 255).toString(16).padStart(2, '0')
}

internal fun videoDraftOwnerPrefix(owner: String): String = "rv_${encodeIdentity(owner)}_"

internal fun videoDraftScope(owner: String, target: String): String? {
    if (owner.isBlank() || target.isBlank()) return null
    return "${videoDraftOwnerPrefix(owner)}${encodeIdentity(target)}_".takeIf { it.length <= 135 }
}

internal fun newVideoDraftId(scope: String): String =
    "${scope}${currentTimeMillis()}_${Random.nextLong().toULong()}"
