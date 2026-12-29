package me.floow.domain.auth

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.floow.domain.auth.models.AuthState
import me.floow.domain.auth.models.AuthenticationResult

/**
 * One owner's operations belong to the same authenticated session.
 * The account logout barrier cancels and joins even an operation that is
 * executing on a different screen or dispatcher before account data is cleared.
 */
class AccountWork(private val auth: AuthenticationManager) {
    data class Session internal constructor(
        internal val token: String,
        val generation: Long,
        private val authGeneration: Long,
    ) {
        override fun toString(): String = "Authenticated session generation=$generation"
    }
    private class Lease(val session: Session, val job: Job = SupervisorJob())
    private class WorkContext(val owner: AccountWork, val lease: Lease) :
        AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<WorkContext>
    }

    private val lock = Mutex()
    private var active: Lease? = null

    private val generation = MutableStateFlow(0L)
    val sessionGeneration: StateFlow<Long> get() = generation
    private fun sessionOf(state: AuthState, epoch: Long): Session? =
        ((state as? AuthState.HasResult)?.authenticationResult as? AuthenticationResult.Success)
            ?.takeUnless { it.isRegistration }?.let { Session(it.token, epoch, it.sessionGeneration) }

    fun currentSession(): Session? = sessionOf(auth.authenticationStateFlow.value, generation.value)
    val sessions: Flow<Session?> = combine(auth.authenticationStateFlow, generation, ::sessionOf).distinctUntilChanged()

    private fun Lease.requireCurrent() {
        job.ensureActive()
        if (currentSession() != session) throw CancellationException("Account changed")
    }

    private suspend fun acquire(expected: Session): Lease {
        while (true) {
            var old: Lease? = null
            val acquired = lock.withLock {
                if (currentSession() != expected) throw CancellationException("Account changed")
                val current = active
                when {
                    current == null -> Lease(expected).also { active = it }
                    current.session == expected && current.job.isActive -> current
                    else -> {
                        old = current
                        current.job.cancel()
                        null
                    }
                }
            }
            if (acquired != null) return acquired
            val previous = checkNotNull(old)
            previous.job.join()
            lock.withLock { if (active === previous) active = null }
        }
    }

    /** Call before persisting a result returned by an untrusted/non-cooperative I/O boundary. */
    suspend fun ensureCurrent() {
        val context = currentCoroutineContext()
        context.ensureActive()
        val inherited = context[WorkContext]?.takeIf { it.owner === this }
            ?: throw CancellationException("No account operation")
        inherited.lease.requireCurrent()
    }

    suspend fun <T> run(block: suspend () -> T): T = run(
        currentSession() ?: throw CancellationException("No authenticated session"), block
    )

    suspend fun <T> run(expected: Session, block: suspend () -> T): T {
        val caller = currentCoroutineContext()
        val inherited = caller[WorkContext]?.takeIf { it.owner === this }
        if (inherited != null) {
            if (inherited.lease.session != expected) throw CancellationException("Account changed")
            inherited.lease.requireCurrent()
            return block().also { caller.ensureActive(); inherited.lease.requireCurrent() }
        }
        val lease = acquire(expected)
        val operation = CoroutineScope(caller.minusKey(Job) + lease.job + WorkContext(this, lease))
            .async(start = CoroutineStart.UNDISPATCHED) {
                currentCoroutineContext().ensureActive()
                lease.requireCurrent()
                block().also {
                    currentCoroutineContext().ensureActive()
                    lease.requireCurrent()
                }
            }
        return try {
            operation.await()
        } finally {
            // Cancellation of a calling screen must also stop its operation.
            if (!operation.isCompleted) withContext(NonCancellable) {
                operation.cancelAndJoin()
            }
        }
    }

    fun <T> flow(source: () -> Flow<T>): Flow<T> = channelFlow {
        this@AccountWork.run { source().collect { send(it) } }
    }.buffer(0)

    suspend fun stop() {
        val old = lock.withLock {
            // Invalidate queued callers before cancel/join, including same-token restarts.
            generation.value += 1
            active?.also { it.job.cancel() }
        }
        old?.job?.join()
        lock.withLock {
            if (active === old) active = null
        }
    }
}
