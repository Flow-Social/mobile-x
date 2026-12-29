package me.floow.app.notifications

import me.floow.domain.data.GetDataResponse
import me.floow.domain.data.repos.ChatsRepository
import me.floow.domain.utils.Logger
import me.floow.domain.utils.currentTimeMillis

class DirectChatsRefreshOrchestrator(
	private val chatsRepository: ChatsRepository,
	private val logger: Logger,
	private val currentUserIdProvider: () -> String?,
) {
	private val throttle = AccountRefreshThrottle()
	private fun currentAccount(): AccountRefreshThrottle.Account? =
		currentUserIdProvider()?.takeIf(String::isNotBlank)?.let {
			AccountRefreshThrottle.Account(it, chatsRepository.accountSessionGeneration?.value ?: 0L)
		}

	suspend fun onIncomingMessage(
		conversationId: Long,
		source: String,
	) {
		if (conversationId <= 0L) return
		val account = currentAccount() ?: return
		val now = currentTimeMillis()
		if (throttle.shouldRefreshConversation(account, conversationId, now)) {
			val startedAt = currentTimeMillis()
			when (val response = chatsRepository.refreshLatestMessagesWindow(conversationId = conversationId, limit = 50)) {
				is GetDataResponse.Success -> logger.d(
					"DirectChatsRefreshOrchestrator",
					"apply_event_latency_ms=${currentTimeMillis() - startedAt} source=$source kind=latest_window conversation_id=$conversationId items=${response.data.items.size}"
				)
				is GetDataResponse.Error -> logger.d(
					"DirectChatsRefreshOrchestrator",
					"apply_event_failed source=$source kind=latest_window conversation_id=$conversationId"
				)
			}
		}
		refreshConversationsIfNeeded(account = account, source = source, reason = "incoming_message", force = false)
	}

	suspend fun onResyncRequired(
		conversationId: Long?,
		source: String,
	) {
		val account = currentAccount() ?: return
		conversationId?.takeIf { it > 0L }?.let { targetConversationId ->
			val now = currentTimeMillis()
			if (throttle.shouldRefreshConversation(account, targetConversationId, now, force = true)) {
				when (chatsRepository.refreshLatestMessagesWindow(conversationId = targetConversationId, limit = 50)) {
					is GetDataResponse.Success -> Unit
					is GetDataResponse.Error -> logger.d(
						"DirectChatsRefreshOrchestrator",
						"resync_refresh_failed source=$source kind=latest_window conversation_id=$targetConversationId"
					)
				}
			}
		}
		refreshConversationsIfNeeded(account = account, source = source, reason = "resync_required", force = true)
	}

	private suspend fun refreshConversationsIfNeeded(
		account: AccountRefreshThrottle.Account,
		source: String,
		reason: String,
		force: Boolean,
	) {
		val now = currentTimeMillis()
		if (currentAccount() != account || !throttle.shouldRefreshConversations(account, now, force)) return
		val startedAt = currentTimeMillis()
		when (val response = chatsRepository.getConversations(limit = 50, cursor = null)) {
			is GetDataResponse.Success -> logger.d(
				"DirectChatsRefreshOrchestrator",
				"apply_event_latency_ms=${currentTimeMillis() - startedAt} source=$source kind=conversations reason=$reason items=${response.data.items.size}"
			)
			is GetDataResponse.Error -> logger.d(
				"DirectChatsRefreshOrchestrator",
				"apply_event_failed source=$source kind=conversations reason=$reason"
			)
		}
	}

}

/** Throttling state is confined to the currently signed-in account/session. */
internal class AccountRefreshThrottle {
    data class Account(val userId: String, val generation: Long)
    private val lock = Any()
    private var current: Account? = null
    private val lastConversationRefreshAtMs = mutableMapOf<Long, Long>()
    private var lastConversationsRefreshAtMs: Long? = null

    private fun switchAccount(account: Account) {
        if (current == account) return
        current = account
        lastConversationRefreshAtMs.clear()
        lastConversationsRefreshAtMs = null
    }

    fun shouldRefreshConversation(account: Account, conversationId: Long, nowMs: Long, force: Boolean = false): Boolean =
        synchronized(lock) {
            switchAccount(account)
            val last = lastConversationRefreshAtMs[conversationId]
            if (!force && last != null && nowMs - last < 1_000L) return@synchronized false
            lastConversationRefreshAtMs[conversationId] = nowMs
            if (lastConversationRefreshAtMs.size > 256) {
                val cutoff = nowMs - 60_000L
                lastConversationRefreshAtMs.entries.removeAll { it.value < cutoff }
            }
            true
        }

    fun shouldRefreshConversations(account: Account, nowMs: Long, force: Boolean = false): Boolean =
        synchronized(lock) {
            switchAccount(account)
            val last = lastConversationsRefreshAtMs
            if (!force && last != null && nowMs - last < 1_500L) return@synchronized false
            lastConversationsRefreshAtMs = nowMs
            true
        }
}
