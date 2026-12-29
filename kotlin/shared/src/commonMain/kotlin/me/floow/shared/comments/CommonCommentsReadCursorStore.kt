package me.floow.shared.comments

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.floow.domain.auth.AccountWork
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.data.GetDataResponse
import me.floow.domain.data.repos.CommentsReadCursorStore
import me.floow.domain.data.repos.CommentsRepository
import me.floow.domain.lifecycle.AppLifecycleBridge
import me.floow.domain.network.NetworkMonitor
import kotlinx.coroutines.flow.flowOf

internal interface CommentsReadCursorStorage {
    fun keys(): List<String>
    fun get(key: String): Long
    fun set(key: String, value: Long)
    fun remove(key: String)
}

internal expect fun createCommentsReadCursorStorage(): CommentsReadCursorStorage

class CommonCommentsReadCursorStore(
    private val auth: AuthenticationManager,
    private val repository: CommentsRepository,
    network: NetworkMonitor?,
    private val accountWork: AccountWork,
) : CommentsReadCursorStore {
    private val storage = createCommentsReadCursorStorage()
    private val lock = Mutex()

    init {
        // The shared binding owns this worker for the lifetime of the app.
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            combine(
                AppLifecycleBridge.isForeground,
                network?.isOnline ?: flowOf(true),
                accountWork.sessions,
            ) { foreground, online, session -> if (foreground && online) session else null }
                .collectLatest { session ->
                    if (session == null) return@collectLatest
                    accountWork.run(session) {
                        while (true) {
                            syncPending()
                            delay(2_000)
                        }
                    }
                }
        }
    }

    override suspend fun getLocalLastReadSeq(postId: String): Long {
        val key = scopedKey(postId) ?: return 0L
        return lock.withLock { storage.get("local:$key") }
    }

    override suspend fun setLocalLastReadSeq(postId: String, readSeq: Long) {
        val key = scopedKey(postId) ?: return
        lock.withLock { storage.set("local:$key", maxOf(storage.get("local:$key"), readSeq)) }
    }

    override suspend fun enqueueReadUpTo(postId: String, readUpToSeq: Long) {
        if (readUpToSeq <= 0L) return
        val key = scopedKey(postId) ?: return
        lock.withLock {
            storage.set("pending:$key", maxOf(storage.get("pending:$key"), readUpToSeq))
            storage.set("local:$key", maxOf(storage.get("local:$key"), readUpToSeq))
        }
    }

    override suspend fun getPendingReadUpTo(postId: String): Long {
        val key = scopedKey(postId) ?: return 0L
        return lock.withLock { storage.get("pending:$key") }
    }

    override suspend fun markPendingReadUpToApplied(postId: String, appliedReadSeq: Long) {
        val key = scopedKey(postId) ?: return
        lock.withLock {
            if (storage.get("pending:$key") <= appliedReadSeq) storage.remove("pending:$key")
        }
    }

    private fun account(): String? = auth.getSelfUserIdOrNull()?.trim()?.takeIf { auth.isSignedIn() && it.isNotEmpty() }

    private fun scopedKey(postId: String): String? {
        val user = account() ?: return null
        val post = postId.trim().takeIf(String::isNotEmpty) ?: return null
        return "comments:v2:$user:$post"
    }

    private suspend fun syncPending() {
        val user = account() ?: return
        val prefix = "pending:comments:v2:$user:"
        val pending = lock.withLock {
            storage.keys().filter { it.startsWith(prefix) }.map { it to storage.get(it) }
        }
        for ((key, seq) in pending) {
            if (account() != user) return
            if (seq <= 0) continue
            accountWork.ensureCurrent()
            val result = repository.markCommentsReadUpTo(key.removePrefix(prefix), seq)
            accountWork.ensureCurrent()
            if (result is GetDataResponse.Success) {
                lock.withLock {
                    // The server may clamp the watermark to the last surviving row.
                    // Retain any newer watermark queued during the request.
                    if (storage.get(key) <= seq) storage.remove(key)
                }
            }
        }
    }
}
