package website.sung.mangossh.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import website.sung.mangossh.data.vault.PortForwardRule
import website.sung.mangossh.domain.ConnectionProfile
import kotlin.random.Random

/**
 * Process-local forwarding intent, independent of an SSH connection generation.
 * Removing an intent invalidates publication before cancelling its worker; a late
 * connect or listener callback cannot resurrect a stopped or deleted rule.
 */
internal class PortForwardRecovery(
    scope: CoroutineScope,
    network: StateFlow<NetworkStatus>,
    open: suspend (Intent) -> Unit,
    publish: (Intent, PortForwardRuntimePhase, Throwable?) -> Unit,
    retryable: (Throwable) -> Boolean,
    waitRetry: suspend (Long) -> Unit = { delay(it) },
    jitter: (Long) -> Long = { Random.nextLong(it / 5 + 1) },
    private val canOpen: (Intent) -> Boolean = { true },
    private val nowMillis: () -> Long = System::currentTimeMillis,
    // The owner uses this same monitor when replacing the intent and its physical listener.
    private val lock: Any = Any(),
) {
    private val scope = scope
    private val network = network
    private val open = open
    private val publish = publish
    private val retryable = retryable
    private val waitRetry = waitRetry
    private val jitter = jitter
    /** One user start; its identity guards all asynchronous results until stopped. */
    class Intent(
        val rule: PortForwardRule,
        val preferredSession: String?,
        automatic: Boolean = false,
        val profile: ConnectionProfile? = null,
        val route: SessionRoute? = null,
    ) {
        /** Once a listener has been started, the automatic setting applies only to future starts. */
        @Volatile var requiresAutoStart = automatic
        val runtimeId: String = rule.id
        @Volatile var sessionId: String = preferredSession.orEmpty()
        @Volatile var recovering = false
        @Volatile var carrier: PortForwardCarrier? = null
        @Volatile var nextRetryEpochMillis: Long? = null
        @Volatile internal var opening = false
        @Volatile internal var listening = false
        @Volatile internal var lost = CompletableDeferred<Unit>()
        internal lateinit var job: Job
    }

    private val intents = mutableMapOf<String, Intent>()
    private val _pending = MutableStateFlow(false)
    /** Includes reconnect and prompt waits, so a foreground owner survives socket loss. */
    val pending = _pending.asStateFlow()
    private val _opening = MutableStateFlow<Set<String>>(emptySet())
    /** Only actual attempts need CPU time; backoff delays and network waits do not. */
    val opening = _opening.asStateFlow()

    /** Duplicate starts share the existing intent, including during a recovery wait. */
    fun start(
        rule: PortForwardRule,
        preferredSession: String? = null,
        automatic: Boolean = false,
        profile: ConnectionProfile? = null,
        route: SessionRoute? = null,
    ): Intent = synchronized(lock) {
        intents[rule.id]?.let { return it }
        val intent = Intent(rule, preferredSession, automatic, profile, route)
        intent.job = scope.launch(start = CoroutineStart.LAZY) { run(intent) }
        intents[rule.id] = intent
        _pending.value = true
        publish(intent, PortForwardRuntimePhase.STARTING, null)
        intent.job.start()
        intent
    }

    /** Runs a short publication only for the currently owned start generation. */
    fun <T> whileCurrent(intent: Intent, action: () -> T): T? = synchronized(lock) {
        if (intents[intent.rule.id] === intent) action() else null
    }

    fun current(ruleId: String): Intent? = synchronized(lock) { intents[ruleId] }

    /**
     * Queued carrier acquisition is an operation wait, including when another
     * rule holds the profile lock while asking for authentication. Only the
     * lock owner may publish an active attempt; stopped generations cannot enter.
     */
    suspend fun <T> withCarrierLock(intent: Intent, mutex: Mutex, action: suspend () -> T): T {
        whileCurrent(intent) { publish(intent, PortForwardRuntimePhase.WAITING_FOR_OPERATION, null) }
        return mutex.withLock {
            if (current(intent.rule.id) !== intent) throw CancellationException()
            whileCurrent(intent) { publish(intent, if (intent.recovering) PortForwardRuntimePhase.RECONNECTING
                else PortForwardRuntimePhase.STARTING, null) }
            action()
        }
    }

    /** Cancels before the caller closes sockets, preventing close-triggered recovery. */
    fun stop(ruleId: String): Intent? {
        val intent = synchronized(lock) {
            intents.remove(ruleId).also { _pending.value = intents.isNotEmpty(); _opening.value -= ruleId }
        }
        intent?.job?.cancel()
        return intent
    }

    fun stopAll(): List<Intent> {
        val removed = synchronized(lock) {
            intents.values.toList().also { intents.clear(); _pending.value = false; _opening.value = emptySet() }
        }
        removed.forEach { it.job.cancel() }
        return removed
    }

    /** Completion is idempotent; concurrent transport detectors trigger one recovery. */
    fun disconnected(sessionId: String) = synchronized(lock) {
        intents.values.filter { it.sessionId == sessionId && it.listening }.forEach { it.lost.complete(Unit) }
    }

    /**
     * Capture the listeners removed under the companion lock. Closing their handles may block,
     * and a new companion can install other listeners under the same Mosh session ID meanwhile.
     */
    fun captureCompanionLoss(sessionId: String, removedIds: Set<String>): () -> Unit {
        val removed = synchronized(lock) {
            removedIds.mapNotNull { id ->
                val intent = intents[id] ?: return@mapNotNull null
                if (intent.sessionId == sessionId && intent.listening) intent to intent.lost else null
            }
        }
        return { removed.forEach { (intent, attempt) -> listenerLost(intent, attempt) } }
    }

    /** A delayed close belongs to its listening attempt, never to a replacement attempt. */
    fun listenerLost(intent: Intent, generation: CompletableDeferred<Unit>) {
        whileCurrent(intent) { if (intent.lost === generation) generation.complete(Unit) }
    }

    fun waitingForOperation(sessionId: String, waiting: Boolean) = synchronized(lock) {
        intents.values.filter { it.sessionId == sessionId && it.opening && !it.listening }.forEach {
            publish(it, if (waiting) PortForwardRuntimePhase.WAITING_FOR_OPERATION
                else if (it.recovering) PortForwardRuntimePhase.RECONNECTING else PortForwardRuntimePhase.STARTING, null)
        }
    }

    private suspend fun run(intent: Intent) {
        var attempt = 0
        while (current(intent.rule.id) === intent) {
            try {
                if (!canOpen(intent)) throw CancellationException()
                if (network.value.health != NetworkHealth.AVAILABLE) {
                    whileCurrent(intent) { publish(intent, PortForwardRuntimePhase.WAITING_FOR_NETWORK, null) }
                    network.first { it.health == NetworkHealth.AVAILABLE }
                }
                whileCurrent(intent) {
                    intent.lost = CompletableDeferred()
                    intent.listening = false
                    intent.opening = true
                    _opening.value += intent.rule.id
                    publish(intent, if (intent.recovering) PortForwardRuntimePhase.RECONNECTING
                        else PortForwardRuntimePhase.STARTING, null)
                } ?: return
                try { open(intent) } finally {
                    intent.opening = false
                    synchronized(lock) { if (intents[intent.rule.id] === intent) _opening.value -= intent.rule.id }
                }
                whileCurrent(intent) {
                    intent.requiresAutoStart = false
                    intent.listening = true
                } ?: throw CancellationException()
                attempt = 0
                intent.lost.await()
            } catch (cancelled: CancellationException) {
                // A protocol prompt may cancel its own operation while this worker
                // remains alive. Explicit stop cancels the worker and wins here.
                currentCoroutineContext().ensureActive()
                finish(intent, PortForwardRuntimePhase.STOPPED)
                return
            } catch (error: Exception) {
                if (!retryable(error)) {
                    finish(intent, PortForwardRuntimePhase.FAILED, error)
                    return
                }
            }
            intent.listening = false
            // A saved edit may coexist with a live listener, but must never revive its old target.
            if (!canOpen(intent)) {
                finish(intent, PortForwardRuntimePhase.STOPPED)
                return
            }
            intent.recovering = true
            // Go straight to the network gate. An offline wait consumes no retry attempt.
            if (network.value.health != NetworkHealth.AVAILABLE) continue
            val base = retryDelayMillis(attempt++)
            val delayMillis = (base + jitter(base)).coerceAtMost(60_000)
            whileCurrent(intent) {
                intent.nextRetryEpochMillis = nowMillis() + delayMillis
                publish(intent, PortForwardRuntimePhase.RECONNECTING, null)
            } ?: return
            try {
                waitRetry(delayMillis)
            } finally {
                intent.nextRetryEpochMillis = null
            }
        }
    }

    private fun finish(intent: Intent, phase: PortForwardRuntimePhase, error: Throwable? = null) = synchronized(lock) {
        if (intents[intent.rule.id] === intent) {
            intents.remove(intent.rule.id)
            _opening.value -= intent.rule.id
            _pending.value = intents.isNotEmpty()
            // Terminal observers may immediately close the carrier or start another rule.
            // Release ownership before publishing so the terminal phase never exposes a live intent.
            publish(intent, phase, error)
        }
    }

    companion object {
        /** Bounded exponential retry; waiting for unavailable networks consumes no attempts. */
        fun retryDelayMillis(attempt: Int): Long = (1_000L shl attempt.coerceIn(0, 6)).coerceAtMost(60_000)
    }
}
