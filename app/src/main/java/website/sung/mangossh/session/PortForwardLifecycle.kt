package website.sung.mangossh.session

import android.content.Context
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import website.sung.mangossh.R
import website.sung.mangossh.core.MangoLog
import website.sung.mangossh.core.MangoLogEvent
import website.sung.mangossh.data.vault.PortForwardRule
import website.sung.mangossh.data.vault.PortForwardType
import website.sung.mangossh.data.vault.VaultMutationResult
import website.sung.mangossh.data.vault.VaultRepository
import website.sung.mangossh.domain.ConnectionProfile
import website.sung.mangossh.session.ssh.SshConnection
import website.sung.mangossh.session.ssh.SshFailure
import website.sung.mangossh.session.ssh.SshForward

/** The approved listener, previous saved rule and destination are checked again at commit. */
internal class PortForwardRestart(
    val listener: PortForwardRuntimeState,
    val saved: PortForwardRule,
    val replacement: PortForwardRule,
    val target: ConnectionProfile,
    val route: SessionRoute,
)

/** A successful write remains committed if the listener changed before the restart could begin. */
internal class PortForwardRestartResult(val mutation: VaultMutationResult, val restartRequested: Boolean)

/**
 * Owns rule generations, listeners and pending closes independently of transport lifetime.
 * A carrier may be shared by several rules or replaced during recovery. The carrier lock
 * precedes the rule lock on attachment. Never acquire a carrier lock, wait for a job or
 * close a socket while holding the rule lock.
 */
internal class PortForwardLifecycle(
    private val context: Context,
    private val vault: VaultRepository,
    private val scope: CoroutineScope,
    private val cleanupScope: CoroutineScope,
    network: StateFlow<NetworkStatus>,
    private val requireForeground: () -> Unit,
    private val acquire: suspend (PortForwardRecovery.Intent) -> Carrier,
    private val releaseIfIdle: (String) -> Unit,
    waitRetry: suspend (Long) -> Unit,
) {
    /** Obtained after authentication. A replaced Mosh companion can no longer accept a listener. */
    class Carrier(
        val connection: SshConnection,
        val lock: Any,
        val currentSource: () -> PortForwardCarrier?,
        val requirePermission: suspend (String) -> Unit,
    )

    private class Listener(
        val sessionId: String,
        val forward: ManagedPortForward,
        val observer: Job?,
    )

    /** A carrier loss also resolves unconfirmed stops still being processed on a cleanup worker. */
    private class StopBarrier(val sessionId: String, val previous: StopBarrier?, opening: Boolean) {
        val awaitingBind: Boolean = opening || previous?.awaitingBind == true
        val done = CompletableDeferred<PortForwardRuntimeState>()
        var carrierEnded = false
    }

    private val lock = Any()
    private val removingRules = mutableMapOf<String, Int>()
    private val removingProfiles = mutableMapOf<String, Int>()
    private val carrierLocks = ConcurrentHashMap<String, Mutex>()
    private val listeners = mutableMapOf<String, Listener>()
    private val openingListeners = mutableMapOf<String, CompletableDeferred<PortForwardRuntimeState?>>()
    private val stopping = mutableMapOf<String, StopBarrier>()
    private var generation = 0L
    private val _states = MutableStateFlow<List<PortForwardRuntimeState>>(emptyList())
    val states = _states.asStateFlow()
    private val recovery = PortForwardRecovery(
        scope, network, ::open, { intent, phase, error -> publish(intent, phase, error) }, ::canRetryForward, waitRetry,
        canOpen = { it.currentProfile(vault.snapshot.value) != null }, lock = lock,
    )
    val pending = recovery.pending
    val opening = recovery.opening

    init {
        scope.launch {
            vault.snapshot.collect {
                synchronized(lock) {
                    // An older emission can be delivered after a replacement has started.
                    val snapshot = vault.snapshot.value
                    states.value.forEach { state ->
                        val intent = recovery.current(state.runtimeId)
                        if (intent != null && !intent.canKeep(snapshot)) {
                            stop("", state.runtimeId, intent.obsoleteReason(snapshot))
                        }
                    }
                }
            }
        }
    }

    /** A saved edit takes effect on the next start. Only a current, opted-in rule can auto-start. */
    fun start(
        rule: PortForwardRule,
        sessionId: String? = null,
        requestedProfile: ConnectionProfile? = null,
        automaticRoute: SessionRoute? = null,
    ) {
        synchronized(lock) {
            if (blocked(rule) || recovery.current(rule.id) != null) return
            val snapshot = vault.snapshot.value
            val profile = snapshot.forwardProfile(rule, automaticRoute != null) ?: return
            val route = profile.sessionRoute(snapshot.profiles)
            if (requestedProfile != null && !requestedProfile.sameForwardTargetAs(profile)) return
            if (automaticRoute != null && automaticRoute != route) return
            if (ensureForeground(rule, sessionId.orEmpty())) {
                recovery.start(rule, sessionId, automaticRoute != null, profile, route)
            }
        }
    }

    private fun blocked(rule: PortForwardRule) = rule.id in removingRules || rule.profileId in removingProfiles

    /**
     * Authorization is for one pair of old and new endpoints. Do not close anything on a
     * rejected write, a competing edit/deletion, a changed route or a late approval.
     * Claim the replacement before releasing the command lock so Stop also cancels a queued restart.
     */
    suspend fun saveAndRestart(request: PortForwardRestart, allowed: () -> Boolean): PortForwardRestartResult {
        val next = request.replacement
        fun current(saved: PortForwardRule): Boolean {
            val snapshot = vault.snapshot.value
            return allowed() && !blocked(next) && !blocked(request.listener.rule) &&
                next.id == request.listener.runtimeId && request.saved.id == next.id &&
                snapshot.portForwards.firstOrNull { it.id == next.id } == saved &&
                snapshot.profiles.firstOrNull { it.id == next.profileId } == request.target &&
                request.target.sessionRoute(snapshot.profiles) == request.route &&
                states.value.any { it.ownsListener(request.listener) } && next.id in listeners
        }
        val mutation = vault.upsertPortForward(next) { synchronized(lock) { current(request.saved) } }
        val requested = mutation.isSuccess && synchronized(lock) {
            if (!current(next)) false
            else {
                val previous = request.listener
                val owner = recovery.current(next.id)
                // A profile ID can survive an account, server or jump change. Reserving its old
                // session for an incompatible replacement would strand a dedicated connection.
                val reuse = owner?.profile?.sameForwardTargetAs(request.target) == true && owner.route == request.route
                stop(previous.sessionId, next.id, PortForwardExitReason.RESTART)
                recovery.start(next, previous.sessionId.takeIf { reuse }, profile = request.target, route = request.route)
                true
            }
        }
        return PortForwardRestartResult(mutation, requested)
    }

    /** Prevents an in-flight handshake from starting the rule while the vault is committing its removal. */
    internal suspend fun removePortForward(ruleId: String): VaultMutationResult =
        removeForwardOwner(removingRules, ruleId, { stop("", ruleId, PortForwardExitReason.OWNER_REMOVED) }) { vault.removePortForward(ruleId) }

    /** Cancels the host's own listeners and blocks new starts until its saved rules disappear. */
    internal suspend fun removeProfile(profileId: String): VaultMutationResult =
        removeForwardOwner(removingProfiles, profileId, { stopForProfile(profileId, PortForwardExitReason.OWNER_REMOVED) }) { vault.removeProfile(profileId) }

    private suspend fun removeForwardOwner(
        removals: MutableMap<String, Int>,
        id: String,
        stop: () -> Unit,
        remove: suspend () -> VaultMutationResult,
    ): VaultMutationResult {
        synchronized(lock) { removals[id] = (removals[id] ?: 0) + 1 }
        return try {
            stop()
            remove()
        } finally {
            synchronized(lock) {
                val remaining = removals.getValue(id) - 1
                if (remaining == 0) removals.remove(id) else removals[id] = remaining
            }
        }
    }

    private fun publish(
        intent: PortForwardRecovery.Intent,
        phase: PortForwardRuntimePhase,
        error: Throwable?,
        shutdown: Boolean = false,
    ) {
        val exit = when {
            error != null -> PortForwardExitReason.FAILURE
            shutdown -> PortForwardExitReason.SHUTDOWN
            phase == PortForwardRuntimePhase.STOPPED -> {
                val snapshot = vault.snapshot.value
                if (intent.currentProfile(snapshot) == null) intent.obsoleteReason(snapshot) else PortForwardExitReason.CANCELLED
            }
            else -> null
        }
        val detail = if (error != null) error.toSafeSessionMessage(context) else context.appString(when (phase) {
            PortForwardRuntimePhase.WAITING_FOR_NETWORK -> R.string.port_forward_waiting_network
            PortForwardRuntimePhase.RECONNECTING -> R.string.port_forward_reconnecting
            PortForwardRuntimePhase.WAITING_FOR_CLOSE -> R.string.forward_waiting_for_close
            PortForwardRuntimePhase.WAITING_FOR_OPERATION -> R.string.port_forward_waiting_operation
            PortForwardRuntimePhase.STOPPED -> R.string.port_forward_stopped
            else -> R.string.port_forward_starting
        })
        put(PortForwardRuntimeState(intent.runtimeId, intent.sessionId, intent.rule, phase, detail,
            carrier = intent.carrier,
            exitReason = exit,
            recovering = intent.recovering && phase.isRunning,
            nextRetryEpochMillis = intent.nextRetryEpochMillis.takeIf { phase == PortForwardRuntimePhase.RECONNECTING },
        ))
        if (!phase.isRunning && !shutdown) cleanupScope.launch { releaseIfIdle(intent.sessionId) }
    }

    private fun ensureForeground(rule: PortForwardRule, sessionId: String): Boolean {
        return try {
            requireForeground()
            true
        } catch (error: RuntimeException) {
            MangoLog.warn(MangoLogEvent.FOREGROUND_SERVICE_START_DENIED, error)
            put(PortForwardRuntimeState(
                rule.id, sessionId, rule, PortForwardRuntimePhase.FAILED, error.toSafeSessionMessage(context),
                exitReason = PortForwardExitReason.FAILURE,
            ))
            false
        }
    }

    /** Authentication prompts park the worker without extending CPU ownership. */
    fun waitingForOperation(sessionId: String, waiting: Boolean) = recovery.waitingForOperation(sessionId, waiting)

    fun waitingForApproval(intent: PortForwardRecovery.Intent) {
        recovery.whileCurrent(intent) { publish(intent, PortForwardRuntimePhase.WAITING_FOR_OPERATION, null) }
            ?: throw CancellationException()
    }

    /** The connection may already have been withdrawn by the time the acquiring worker resumes. */
    fun bindCarrier(intent: PortForwardRecovery.Intent, sessionId: String, carrier: PortForwardCarrier) {
        recovery.whileCurrent(intent) {
            intent.sessionId = sessionId
            intent.carrier = carrier
            publish(intent, if (intent.recovering) PortForwardRuntimePhase.RECONNECTING
                else PortForwardRuntimePhase.STARTING, null)
        } ?: run { releaseIfIdle(sessionId); throw CancellationException() }
    }

    /** A new bind waits for the previous socket to close, including a cancelled, late bind. */
    private suspend fun open(intent: PortForwardRecovery.Intent) {
        val id = intent.runtimeId
        val pendingClose = synchronized(lock) { stopping[id] }
        if (pendingClose?.awaitingBind == true) {
            recovery.whileCurrent(intent) { publish(intent, PortForwardRuntimePhase.WAITING_FOR_CLOSE, null) }
                ?: throw CancellationException()
            // A queued replacement must not pin a carrier whose only work is the abandoned bind.
            releaseIfIdle(pendingClose.sessionId)
        }
        val prior = pendingClose?.done?.await()
        // A fast cleanup may have already withdrawn the barrier before this worker was dispatched.
        if (prior?.stopOutcome == PortForwardStopOutcome.FAILED ||
            states.value.any { it.rule.id == id && it.stopOutcome == PortForwardStopOutcome.FAILED }
        ) throw SshFailure(SshFailure.Category.CHANNEL)
        val carrier = recovery.withCarrierLock(intent, carrierLocks.getOrPut(intent.rule.profileId) { Mutex() }) {
            acquire(intent)
        }
        // Stopping during a permission prompt or DNS lookup must never dispatch a bind.
        val address = prepareBinding(carrier, intent.rule)
        val pending = recovery.whileCurrent(intent) {
            if (intent.currentProfile(vault.snapshot.value) == null) throw CancellationException()
            val opening = CompletableDeferred<PortForwardRuntimeState?>()
            openingListeners[id] = opening
            cleanupScope.async { bindAndInstall(intent, carrier, address, opening) }
        } ?: throw CancellationException()
        pending.await()
    }

    /**
     * Only this independent owner may settle the close barrier. Cancelling the intent releases
     * its waiter immediately, but an admitted SSH request still consumes the server reply. A
     * late success must close its exact handle before another bind is allowed. Transport shutdown
     * cancels the connection-owned operation even if the peer never responds.
     */
    private suspend fun bindAndInstall(
        intent: PortForwardRecovery.Intent,
        carrier: Carrier,
        address: InetSocketAddress,
        opening: CompletableDeferred<PortForwardRuntimeState?>,
    ) {
        val id = intent.runtimeId
        var discarded: PortForwardRuntimeState? = null
        try {
            if (recovery.current(id) !== intent || intent.currentProfile(vault.snapshot.value) == null) {
                throw CancellationException()
            }
            val forward = createPortForward(carrier.connection, intent.rule, address)
            val installed = synchronized(carrier.lock) {
                val source = carrier.currentSource()
                recovery.whileCurrent(intent) {
                    if (source == null || intent.currentProfile(vault.snapshot.value) == null) false
                    else {
                        intent.listening = true
                        intent.carrier = source
                        val observer = observe(intent, forward)
                        listeners[id] = Listener(intent.sessionId, forward, observer)
                        put(PortForwardRuntimeState(id, intent.sessionId, intent.rule, PortForwardRuntimePhase.ACTIVE,
                            detail = context.appString(R.string.port_forward_listening),
                            boundAddress = forward.handle.boundAddress(), carrier = source, listenerGeneration = ++generation,
                        ).withActivity(forward.handle.activity))
                        observer?.start()
                        true
                    }
                } == true
            }
            if (!installed) {
                discarded = closeListener(PortForwardRuntimeState(id, intent.sessionId, intent.rule,
                    PortForwardRuntimePhase.STOPPING, boundAddress = forward.handle.boundAddress(), carrier = intent.carrier), forward)
                if (recovery.current(id) !== intent || intent.currentProfile(vault.snapshot.value) == null) {
                    throw CancellationException()
                }
                throw SshFailure(SshFailure.Category.CLOSED)
            }
        } finally {
            // A vault edit can invalidate the listener before its collector dispatches Stop.
            // In that case no stop worker owns the result, so preserve any uncertainty here.
            synchronized(carrier.lock) {
                val current = carrier.currentSource() != null
                synchronized(lock) {
                    if (openingListeners.remove(id, opening) && current && discarded?.needsCleanup == true) {
                        retainPrevious(discarded.copy(exitReason = intent.obsoleteReason(vault.snapshot.value)))
                    }
                }
            }
            opening.complete(discarded)
        }
    }

    /** Observe only the exact handle. A delayed close notification cannot withdraw its successor. */
    private fun observe(intent: PortForwardRecovery.Intent, forward: ManagedPortForward): Job? {
        val status = forward.handle.status ?: return null
        val attempt = intent.lost
        val id = intent.runtimeId
        return scope.launch(start = CoroutineStart.LAZY) {
            status.collect { event ->
                synchronized(lock) {
                    val owned = listeners[id]?.takeIf { it.forward === forward } ?: return@collect
                    if (!event.isActive) {
                        listeners.remove(id)
                        owned.observer?.cancel()
                        cleanupScope.launch {
                            runCatching { forward.close() }
                            recovery.listenerLost(intent, attempt)
                        }
                    } else {
                        _states.update { states -> states.map { state ->
                            if (state.runtimeId != id || state.phase != PortForwardRuntimePhase.ACTIVE) state
                            else state.withActivity(forward.handle.activity).copy(pendingConnections = event.pendingConnections)
                        } }
                    }
                }
            }
        }
    }

    /** Stop invalidates publication synchronously. No socket or job is awaited by the caller. */
    fun stop(sessionId: String, ruleId: String, reason: PortForwardExitReason = PortForwardExitReason.USER_REQUEST) {
        synchronized(lock) {
            val state = states.value.firstOrNull { it.runtimeId == ruleId } ?: return
            if (sessionId.isNotEmpty() && sessionId != state.sessionId) return
            if (!state.phase.isRunning || state.phase == PortForwardRuntimePhase.STOPPING) return
            recovery.stop(ruleId)
            val owned = listeners.remove(ruleId)
            owned?.observer?.cancel()
            // Only this close may consume a discarded opening. A second stop queues behind it.
            val opening = openingListeners.remove(ruleId)
            val barrier = StopBarrier(state.sessionId, stopping[ruleId], opening != null && owned == null)
            stopping[ruleId] = barrier
            val closing = state.copy(phase = PortForwardRuntimePhase.STOPPING, exitReason = reason,
                detail = context.appString(R.string.port_forward_stopping), recovering = false, nextRetryEpochMillis = null)
            put(closing)
            cleanupScope.launch {
                // Only a dedicated carrier without other work may be closed to resolve a stuck reply.
                if (barrier.awaitingBind) releaseIfIdle(state.sessionId)
                val earlier = barrier.previous?.done?.await()
                val closed = opening?.await()?.copy(exitReason = reason) ?: closeListener(closing, owned?.forward)
                val result = synchronized(lock) {
                    val outcome = if (barrier.carrierEnded && closed.needsCleanup) closed.carrierClosed() else closed
                    if (stopping[ruleId] === barrier && recovery.current(ruleId) == null) {
                        put(outcome)
                    } else if (outcome.needsCleanup) {
                        retainPrevious(outcome)
                    }
                    outcome
                }
                try {
                    releaseIfIdle(state.sessionId)
                } finally {
                    synchronized(lock) { stopping.remove(ruleId, barrier) }
                    barrier.done.complete(if (earlier?.stopOutcome == PortForwardStopOutcome.FAILED) earlier else result)
                }
            }
        }
    }

    private fun PortForwardRuntimeState.carrierClosed() = copy(
        phase = PortForwardRuntimePhase.STOPPED,
        detail = context.appString(R.string.port_forward_session_closed),
        stopOutcome = PortForwardStopOutcome.STOPPED,
    )

    private fun closeListener(state: PortForwardRuntimeState, forward: ManagedPortForward?): PortForwardRuntimeState {
        val outcome = try {
            forward?.close()
            forward?.stopOutcome ?: PortForwardStopOutcome.STOPPED
        } catch (_: Exception) {
            PortForwardStopOutcome.FAILED
        }
        return state.copy(
            phase = if (outcome == PortForwardStopOutcome.FAILED) PortForwardRuntimePhase.FAILED else PortForwardRuntimePhase.STOPPED,
            detail = context.appString(when (outcome) {
                PortForwardStopOutcome.UNCONFIRMED -> R.string.port_forward_stop_unconfirmed
                PortForwardStopOutcome.FAILED -> R.string.port_forward_stop_failed
                PortForwardStopOutcome.STOPPED -> R.string.port_forward_stopped
            }),
            stopOutcome = outcome, activeConnections = 0, pendingConnections = 0,
            recovering = false, nextRetryEpochMillis = null,
        )
    }

    /** Retain unacknowledged cancellations even if a rule of the same ID starts elsewhere. */
    private fun retainPrevious(state: PortForwardRuntimeState) {
        _states.update { it + state.copy(runtimeId = UUID.randomUUID().toString(), previousListener = true) }
    }

    private fun put(state: PortForwardRuntimeState) {
        states.value.firstOrNull { it.runtimeId == state.runtimeId && it.needsCleanup }?.let(::retainPrevious)
        _states.update { current ->
            // A successful bind on this exact carrier and address supersedes an old stop warning.
            current.filterNot { old ->
                old.runtimeId == state.runtimeId || (old.previousListener && state.phase == PortForwardRuntimePhase.ACTIVE &&
                    old.sessionId == state.sessionId && old.boundAddress != null && old.boundAddress == state.boundAddress &&
                    old.rule.type == state.rule.type)
            } + state
        }
    }

    /** Deletes also cancel disconnected intents without a carrier. */
    fun stopForProfile(profileId: String, reason: PortForwardExitReason = PortForwardExitReason.USER_REQUEST) {
        synchronized(lock) {
            states.value.filter { it.rule.profileId == profileId }.forEach { stop("", it.runtimeId, reason) }
        }
    }

    /** Shutdown withdraws all intents. The controller closes the transports and their exact listeners. */
    fun stopAll(error: Throwable? = null) {
        synchronized(lock) {
            recovery.stopAll().forEach {
                publish(it, if (error == null) PortForwardRuntimePhase.STOPPED else PortForwardRuntimePhase.FAILED, error,
                    shutdown = true)
            }
        }
    }

    fun hasListeners(sessionId: String): Boolean = synchronized(lock) { listeners.values.any { it.sessionId == sessionId } }

    /** An unanswered bind being stopped must not prevent an otherwise idle dedicated SSH from closing. */
    fun needsCarrier(sessionId: String): Boolean = states.value.any {
        it.sessionId == sessionId && it.phase.isRunning && it.phase != PortForwardRuntimePhase.WAITING_FOR_CLOSE &&
            (it.phase != PortForwardRuntimePhase.STOPPING || it.boundAddress != null)
    }

    /** A detached terminal leaves the same authenticated carrier and TCP streams running. */
    fun terminalDetached(sessionId: String) {
        synchronized(lock) {
            states.value.filter { it.sessionId == sessionId }.forEach { state ->
                recovery.current(state.runtimeId)?.carrier = PortForwardCarrier.DEDICATED
            }
            _states.update { states -> states.map {
                if (it.sessionId != sessionId) it else it.copy(carrier = PortForwardCarrier.DEDICATED)
            } }
        }
    }

    /**
     * Capture the exact listeners while the carrier is being detached. A Mosh session can
     * already have a new companion by the time the old sockets finish closing.
     */
    fun detach(sessionId: String): () -> Unit = synchronized(lock) {
        stopping.values.forEach { last ->
            generateSequence(last) { it.previous }.filter { it.sessionId == sessionId }.forEach { it.carrierEnded = true }
        }
        val removed = listeners.filterValues { it.sessionId == sessionId }
        val notify = recovery.captureCompanionLoss(sessionId, removed.keys)
        removed.forEach { (id, listener) ->
            listeners.remove(id)
            listener.observer?.cancel()
        }
        _states.update { states -> states.mapNotNull { state ->
            when {
                state.sessionId != sessionId -> state
                state.previousListener -> null
                state.needsCleanup -> state.carrierClosed()
                state.runtimeId in removed && state.phase == PortForwardRuntimePhase.ACTIVE ->
                    state.copy(phase = PortForwardRuntimePhase.RECONNECTING, recovering = true,
                        detail = context.appString(R.string.port_forward_reconnecting),
                        boundAddress = null, activeConnections = 0, pendingConnections = 0)
                else -> state
            }
        } }
        val close = {
            removed.values.forEach { runCatching { it.forward.close() } }
            notify()
        }
        close
    }

    /** Only the visible screen samples timestamps. Connection counts arrive independently. */
    fun refreshActivity() {
        synchronized(lock) {
            _states.update { states -> states.map { state ->
                val listener = listeners[state.runtimeId]
                if (listener == null || state.phase != PortForwardRuntimePhase.ACTIVE) state
                else state.withActivity(listener.forward.handle.activity)
            } }
        }
    }

    /** Permission and phone-side DNS are cancellable preflight, before the SSH request is admitted. */
    private suspend fun prepareBinding(carrier: Carrier, rule: PortForwardRule): InetSocketAddress {
        require(rule.bindPort in 1..65535) { "Invalid listen port" }
        val bindHost = rule.bindHost.ifBlank { "127.0.0.1" }
        if (rule.type == PortForwardType.REMOTE) {
            carrier.requirePermission(rule.requireDestination().first)
            return InetSocketAddress.createUnresolved(bindHost, rule.bindPort)
        }
        carrier.requirePermission(bindHost)
        return runInterruptible { InetSocketAddress(bindHost, rule.bindPort) }
    }

    private suspend fun createPortForward(
        connection: SshConnection,
        rule: PortForwardRule,
        bindAddress: InetSocketAddress,
    ): ManagedPortForward {
        return when (rule.type) {
            PortForwardType.LOCAL -> {
                val (destinationHost, destinationPort) = rule.requireDestination()
                ManagedPortForward.Local(
                    connection.createLocalPortForwarder(bindAddress, destinationHost, destinationPort),
                )
            }

            PortForwardType.DYNAMIC -> ManagedPortForward.Dynamic(
                connection.createDynamicPortForwarder(bindAddress),
            )

            PortForwardType.REMOTE -> {
                val (destinationHost, destinationPort) = rule.requireDestination()
                ManagedPortForward.Remote(
                    connection.createRemotePortForwarder(
                        bindAddress.hostString,
                        bindAddress.port,
                        destinationHost,
                        destinationPort,
                    ),
                )
            }
        }
    }

    private fun PortForwardRule.requireDestination(): Pair<String, Int> {
        val host = requireNotNull(destinationHost?.trim()?.takeIf(String::isNotEmpty)) { "Destination host is required" }
        val port = requireNotNull(destinationPort) { "Destination port is required" }
        require(port in 1..65535) { "Invalid destination port" }
        return host to port
    }

    private fun SshForward.boundAddress(): String =
        if (':' in boundHost) "[$boundHost]:$boundPort" else "$boundHost:$boundPort"

    private fun PortForwardRuntimeState.withActivity(activity: org.connectbot.sshlib.PortForwardActivity) = copy(
        activeConnections = activity.activeConnections,
        totalConnections = activity.totalConnections,
        lastActivityEpochMillis = activity.lastActivityEpochMillis,
    )
}
