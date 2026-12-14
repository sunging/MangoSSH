package website.sung.mangossh.session.tsnet

import android.content.Context
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tsnetbridge.StatusListener
import website.sung.mangossh.core.MangoLog
import website.sung.mangossh.core.MangoLogEvent
import website.sung.mangossh.data.tsnet.AndroidTsnetStateStore
import website.sung.mangossh.data.tsnet.EmbeddedTsnetStateStore
import website.sung.mangossh.session.AppForegroundState
import website.sung.mangossh.session.SessionForegroundService

internal enum class EmbeddedTsnetPhase {
    UNENROLLED,
    STARTING,
    WAITING_FOR_LOGIN,
    WAITING_FOR_APPROVAL,
    READY_IDLE,
    ACTIVE,
    FAILED,
}

internal data class EmbeddedTsnetStatus(
    val phase: EmbeddedTsnetPhase,
    val activeSessions: Int = 0,
    val authKeyAllowed: Boolean = true,
    /** False only until the stored identity has been read; [phase] is a placeholder until then. */
    val identityResolved: Boolean = true,
    val loggingOut: Boolean = false,
    val logoutCleanupPending: Boolean = false,
)

/** Fixed failure used when a TSNET profile is selected before enrollment. */
internal class TsnetEnrollmentRequiredException : Exception()

/** Fixed failure used when an enrolled TSNET node fails to start. */
internal class TsnetStartFailedException : java.io.IOException()

/** A local readiness deadline is a failed connection, while caller cancellation remains cancellation. */
internal class TsnetReadinessTimeoutException(val awaitingApproval: Boolean) : Exception()

/** Fixed failure used when logout is attempted while TSNET sessions are live. */
internal class TsnetSessionsActiveException : Exception()

/**
 * Owns the single process-wide embedded tsnet node.
 *
 * Concurrent SSH/Mosh sessions share one runtime. Pending acquisitions prevent
 * a just-started node from closing before the first lease is issued, and the
 * final idempotent lease close tears down relays, sockets, and Go goroutines.
 */
internal class EmbeddedTsnetManager(
    context: Context,
    private val stateStore: EmbeddedTsnetStateStore = AndroidTsnetStateStore(context),
    private val backendFactory: EmbeddedTsnetBackendFactory =
        GomobileTsnetBackendFactory(context.applicationContext),
    // The Go backend reports status through a callback that hops onto this
    // scope. `SupervisorJob` alone would still let a failure there reach the
    // default uncaught handler and close the app, so the scope carries a
    // reporting handler of its own.
    private val scope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO +
            CoroutineExceptionHandler { _, error ->
                MangoLog.warn(MangoLogEvent.SESSION_COROUTINE_FAILED, error)
            },
    ),
    private val foregroundStarter: (Context) -> Unit = SessionForegroundService::start,
    private val appForegroundState: AppForegroundState = AppForegroundState.fixed(true),
    private val readinessTimeoutMillis: Long = START_TIMEOUT_MILLIS,
) {
    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private val stateDirectory = File(appContext.noBackupFilesDir, "embedded-tsnet-runtime")
    private var backend: EmbeddedTsnetBackend? = null
    private var backendToken: Any? = null
    private var backendNeedsLogin = false
    private var runtimeStarting = false
    private val leases = linkedMapOf<Long, EmbeddedTsnetLease>()
    private var nextLeaseId = 0L
    private val activeLeases: Int get() = leases.size
    private val pendingRequests = mutableMapOf<Any, kotlinx.coroutines.CompletableDeferred<Unit>>()
    private val pendingAcquires: Int get() = pendingRequests.size
    private var enrollmentHold = false
    private var loggingOut = false
    private var logoutCleanupPending = false
    private var runtimeGeneration = 0L
    private var enrolledIdentity = false
    private var registrationExists = false

    // Device browsing keeps an enrolled node up while the Tailscale settings
    // page is visible. The app is in the foreground then, so a browse-only
    // node never asks for the foreground service.
    private var browseHold = false
    private val browsingRequested = MutableStateFlow(false)

    private val _status = MutableStateFlow(
        EmbeddedTsnetStatus(EmbeddedTsnetPhase.UNENROLLED, identityResolved = false),
    )
    val status = _status.asStateFlow()

    private val _controlUrl = MutableStateFlow("")

    /** Coordination server of the stored identity, or of the pending enrollment; "" is Tailscale's default. */
    val controlUrl = _controlUrl.asStateFlow()

    private val _authorizationUrls = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    /** One-shot in-memory browser URL events. Callers must not display, persist, or log them. */
    val authorizationUrls = _authorizationUrls.asSharedFlow()

    private val _foregroundRequired = MutableStateFlow(false)
    val foregroundRequired = _foregroundRequired.asStateFlow()

    private val _network = MutableStateFlow<TsnetNetworkSnapshot?>(null)

    /**
     * Latest tailnet view, refreshed only while device browsing is held and
     * cleared when it is released so peer names are not kept in memory.
     */
    val network = _network.asStateFlow()

    init {
        scope.launch {
            mutex.withLock {
                if (!loggingOut && !_status.value.identityResolved) {
                    val enrolled = runCatching { stateStore.hasEnrolledIdentity() }.getOrDefault(false)
                    runCatching { stateStore.controlUrl() }.onSuccess { _controlUrl.value = it }
                    enrolledIdentity = enrolled
                    registrationExists = enrolled
                    updateStatusLocked(idlePhase())
                }
            }
        }
        // One collector applies visibility changes in order; a newer request
        // cancels a pending release or an older hold's snapshot polling.
        scope.launch {
            browsingRequested.collectLatest { visible ->
                if (visible) {
                    holdForBrowsing()
                    pollNetworkSnapshots()
                } else {
                    delay(BROWSE_RELEASE_DELAY_MILLIS)
                    releaseBrowsing()
                }
            }
        }
        scope.launch {
            appForegroundState.foreground.collect {
                mutex.withLock { backend?.setActive(appForegroundState.foreground.value) }
            }
        }
    }

    /** Name this installation registers with; stable across restarts and sign-outs. */
    suspend fun nodeName(): String = withContext(Dispatchers.IO) { stateStore.nodeName() }

    /**
     * Keeps an enrolled node running while the device list is on screen.
     *
     * Hiding the list releases the hold after [BROWSE_RELEASE_DELAY_MILLIS], so
     * a quick connect that navigates away can take its session lease before
     * the node would otherwise stop and restart.
     */
    fun setDeviceBrowsing(visible: Boolean) {
        browsingRequested.value = visible
    }

    private suspend fun holdForBrowsing() {
        val generation = mutex.withLock {
            browseHold = true
            if (!loggingOut && !logoutCleanupPending && backend == null && !runtimeStarting &&
                stateStore.hasEnrolledIdentity()
            ) {
                reserveRuntimeLocked()
            } else {
                null
            }
        }
        // Started outside the collector so a quick hide cannot cancel it
        // half-way; the release path detaches whatever it produced.
        if (generation != null) scope.launch { startRuntime(generation, null) }
    }

    private suspend fun releaseBrowsing() {
        val toClose = mutex.withLock {
            if (!browseHold) return
            browseHold = false
            _network.value = null
            if (backend != null || runtimeStarting) {
                detachIfIdleLocked() ?: run {
                    // Still owned by sessions or enrollment: only the
                    // foreground requirement may have changed.
                    updateStatusLocked(_status.value.phase)
                    null
                }
            } else {
                updateStatusLocked(_status.value.phase)
                null
            }
        }
        toClose?.let { closeBackend(it) }
    }

    private suspend fun pollNetworkSnapshots() {
        while (true) {
            status.first { it.phase == EmbeddedTsnetPhase.ACTIVE }
            val current = mutex.withLock { backend.takeIf { browseHold && !loggingOut } }
            if (current == null) {
                delay(SNAPSHOT_INTERVAL_MILLIS)
                continue
            }
            try {
                val snapshot = withContext(Dispatchers.IO) {
                    TsnetNetworkSnapshotCodec.decode(current.networkSnapshotJson())
                }
                mutex.withLock {
                    if (browseHold && !loggingOut && backend === current) _network.value = snapshot
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                MangoLog.warn(MangoLogEvent.TSNET_SNAPSHOT_FAILED, error)
            }
            delay(SNAPSHOT_INTERVAL_MILLIS)
        }
    }

    /**
     * Starts browser sign-in. [controlUrl] selects the server for a new
     * identity and is ignored while one is registered: re-authentication
     * always returns to the server the identity already belongs to.
     */
    suspend fun beginBrowserEnrollment(controlUrl: String = "") {
        val server = requireNotNull(EmbeddedTsnetControlServer.normalize(controlUrl))
        restartForEnrollment(null, server)
    }

    /**
     * Starts first-time enrollment and clears the caller's mutable key buffer
     * on every path. The generated Java String is passed directly to Go and is
     * not retained in manager state, exceptions, SavedState, or persistence.
     */
    suspend fun beginAuthKeyEnrollment(authKey: CharArray, controlUrl: String = "") {
        try {
            val server = requireNotNull(EmbeddedTsnetControlServer.normalize(controlUrl))
            require(authKey.isNotEmpty() && !hasIdentity())
            restartForEnrollment(authKey, server)
        } finally {
            authKey.fill('\u0000')
        }
    }

    suspend fun acquire(): EmbeddedTsnetLease {
        val requestId = Any()
        val retired = kotlinx.coroutines.CompletableDeferred<Unit>()
        val generation = mutex.withLock {
            if (loggingOut || logoutCleanupPending) throw TsnetEnrollmentRequiredException()
            pendingRequests[requestId] = retired
            // A browse-only runtime can gain a pending session without changing its phase.
            updateForegroundLocked()
            if (backend == null && !runtimeStarting) reserveRuntimeLocked() else null
        }
        try {
            if (generation != null) startRuntime(generation, null)
            val ready = kotlinx.coroutines.coroutineScope {
                val waiting = async {
                    withTimeoutOrNull(readinessTimeoutMillis) {
                        status.first {
                            it.phase == EmbeddedTsnetPhase.ACTIVE ||
                                (it.phase == EmbeddedTsnetPhase.WAITING_FOR_LOGIN && it.authKeyAllowed) ||
                                it.phase == EmbeddedTsnetPhase.FAILED
                        }
                    } ?: throw TsnetReadinessTimeoutException(
                        awaitingApproval = status.value.phase == EmbeddedTsnetPhase.WAITING_FOR_APPROVAL,
                    )
                }
                try {
                    kotlinx.coroutines.selects.select {
                        retired.onAwait { throw TsnetEnrollmentRequiredException() }
                        waiting.onAwait { it }
                    }
                } finally { waiting.cancel() }
            }
            if (ready.phase == EmbeddedTsnetPhase.FAILED) {
                throw TsnetStartFailedException()
            }
            if (ready.phase != EmbeddedTsnetPhase.ACTIVE) {
                throw TsnetEnrollmentRequiredException()
            }
            return mutex.withLock {
                if (retired.isCompleted) {
                    if (_status.value.phase == EmbeddedTsnetPhase.FAILED) throw TsnetStartFailedException()
                    throw TsnetEnrollmentRequiredException()
                }
                val current = backend ?: throw TsnetStartFailedException()
                if (_status.value.phase != EmbeddedTsnetPhase.ACTIVE) throw TsnetStartFailedException()
                val proxy = TsnetProxyData(current.socksAddress(), current.socksSecret())
                val leaseId = ++nextLeaseId
                val lease = EmbeddedTsnetLease(
                    manager = this,
                    backend = current,
                    leaseId = leaseId,
                    generation = requireNotNull(backendToken),
                    proxyData = proxy,
                )
                pendingRequests.remove(requestId)
                leases[leaseId] = lease
                updateStatusLocked(EmbeddedTsnetPhase.ACTIVE)
                lease
            }
        } catch (error: Exception) {
            val toClose = withContext(NonCancellable) {
                mutex.withLock {
                    pendingRequests.remove(requestId)
                    // Browsing can keep the node alive after the last session request leaves.
                    updateForegroundLocked()
                    detachIfIdleLocked()
                }
            }
            toClose?.let { closeBackend(it) }
            throw error
        }
    }

    /** Owns the identity exclusively until the native call and local cleanup have settled. */
    suspend fun logout() {
        var nativeLogoutCompleted = mutex.withLock {
            checkNoActiveSessionsLocked()
            check(!loggingOut && !(runtimeStarting && enrollmentHold))
            loggingOut = true
            _network.value = null
            updateStatusLocked(_status.value.phase)
            logoutCleanupPending
        }
        var cleared = false
        try {
            val current = if (nativeLogoutCompleted) null else backendForLogout()
            currentCoroutineContext().ensureActive()
            // Gomobile's logout is a blocking call with a native deadline. If it
            // succeeds, complete the local deletion even if the caller cancels.
            withContext(NonCancellable + Dispatchers.IO) {
                if (current != null) {
                    current.logout()
                    nativeLogoutCompleted = true
                }
                retireLogoutBackend()
                stateStore.clearIdentity()
                cleared = true
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            MangoLog.warn(MangoLogEvent.TSNET_LOGOUT_FAILED, error)
            throw IllegalStateException()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                retireLogoutBackend()
                val registered = if (cleared) false else
                    runCatching { stateStore.hasEnrolledIdentity() }.getOrDefault(registrationExists)
                val controlUrl = if (cleared) "" else
                    runCatching { stateStore.controlUrl() }.getOrDefault(_controlUrl.value)
                mutex.withLock {
                    enrollmentHold = false
                    loggingOut = false
                    logoutCleanupPending = nativeLogoutCompleted && !cleared
                    enrolledIdentity = registered
                    registrationExists = registered
                    _controlUrl.value = controlUrl
                    updateStatusLocked(if (logoutCleanupPending) EmbeddedTsnetPhase.FAILED else idlePhase())
                }
            }
        }
        currentCoroutineContext().ensureActive()
        MangoLog.info(MangoLogEvent.TSNET_LOGOUT_SUCCEEDED)
    }

    private suspend fun backendForLogout(): EmbeddedTsnetBackend {
        val registered = hasIdentity()
        val generation = mutex.withLock {
            if (backend != null || runtimeStarting) {
                // A NeedsLogin observed before logout can be hidden by the
                // normal startup phase when it has no interactive login URL.
                if (backend != null && backendNeedsLogin) updateStatusLocked(EmbeddedTsnetPhase.WAITING_FOR_LOGIN)
                null
            } else if (registered) {
                reserveRuntimeLocked()
            } else {
                error("Embedded tsnet has no identity to log out")
            }
        }
        if (generation != null) scope.launch { startRuntime(generation, null) }
        checkNotNull(withTimeoutOrNull(START_TIMEOUT_MILLIS) {
            status.first { it.phase != EmbeddedTsnetPhase.STARTING }
        })
        return mutex.withLock {
            val current = checkNotNull(backend)
            when (_status.value.phase) {
                EmbeddedTsnetPhase.ACTIVE,
                EmbeddedTsnetPhase.WAITING_FOR_LOGIN,
                EmbeddedTsnetPhase.WAITING_FOR_APPROVAL -> Unit
                else -> error("Embedded tsnet did not start for logout")
            }
            // Native logout may synchronously report Stopped. No status from
            // this runtime may publish or rewrite the identity during cleanup.
            backendToken = null
            current
        }
    }

    private suspend fun retireLogoutBackend() {
        val detached = mutex.withLock {
            runtimeStarting = false
            backendToken = null
            backend.also { backend = null }
        }
        detached?.let { closeBackend(it) }
    }

    /**
     * Abandons work that Android refused to protect with a foreground service.
     *
     * Active and pending session leases retain the backend reference until
     * their normal release path decrements the counters. Enrollment-only work
     * has no such owner, so its backend is detached immediately.
     */
    internal fun onForegroundServiceUnavailable() {
        // Begin undispatched so the service cannot stop before this state has
        // withdrawn its foreground requirement.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val detached = mutex.withLock {
                if (!_foregroundRequired.value || loggingOut) return@withLock null
                runtimeStarting = false
                enrollmentHold = false
                invalidateLeasesLocked(backendToken)
                backendToken = null
                backend.also { backend = null }.also {
                    updateStatusLocked(EmbeddedTsnetPhase.FAILED)
                }
            }
            if (detached != null) {
                // The undispatched section can run on the service's main thread even
                // though the scope uses IO. Dispatch the close after releasing the mutex.
                launch(Dispatchers.IO) { closeBackend(detached) }
            }
        }
    }

    private suspend fun restartForEnrollment(authKey: CharArray?, controlUrl: String) {
        val (generation, previous) = mutex.withLock {
            checkNoActiveSessionsLocked()
            check(!loggingOut && !logoutCleanupPending && !(runtimeStarting && enrollmentHold))
            enrollmentHold = true
            val previousBackend = backend.also { backend = null }
            backendToken = null
            reserveRuntimeLocked() to previousBackend
        }
        try {
            previous?.let { closeBackend(it) }
            currentCoroutineContext().ensureActive()
            mutex.withLock {
                check(runtimeStarting && runtimeGeneration == generation)
            }
            // The reservation publishes the keepalive requirement before the
            // service starts collecting it.
            foregroundStarter(appContext)
            // Close the previous node before changing its stored identity.
            withContext(Dispatchers.IO) {
                mutex.withLock {
                    check(runtimeStarting && runtimeGeneration == generation)
                    bindControlUrl(controlUrl, firstEnrollment = authKey != null)
                }
            }
        } catch (error: CancellationException) {
            failEnrollmentPreparation(generation)
            throw error
        } catch (error: Exception) {
            failEnrollmentPreparation(generation)
            MangoLog.warn(MangoLogEvent.TSNET_FAILED, error)
            throw error
        }
        startRuntime(generation, authKey)
    }

    private suspend fun failEnrollmentPreparation(generation: Long): Unit = withContext(NonCancellable) {
        mutex.withLock {
            if (runtimeGeneration == generation) {
                runtimeStarting = false
                enrollmentHold = false
                updateStatusLocked(EmbeddedTsnetPhase.FAILED)
            }
        }
    }

    /**
     * Records [requested] as the server of a new identity. A registered
     * identity keeps its server. Switching servers before registration
     * completes discards the half-enrolled state, so the new server never
     * sees keys that were presented to the old one.
     */
    private fun bindControlUrl(requested: String, firstEnrollment: Boolean) {
        val registered = stateStore.hasEnrolledIdentity()
        check(!firstEnrollment || !registered)
        if (!registered && stateStore.controlUrl() != requested) {
            stateStore.clearIdentity()
            stateStore.setControlUrl(requested)
        }
        _controlUrl.value = stateStore.controlUrl()
    }

    private fun reserveRuntimeLocked(): Long {
        val generation = ++runtimeGeneration
        runtimeStarting = true
        updateStatusLocked(EmbeddedTsnetPhase.STARTING)
        return generation
    }

    private suspend fun startRuntime(generation: Long, authKey: CharArray?): Unit = withContext(Dispatchers.IO + NonCancellable) {
        if (!mutex.withLock { runtimeStarting && runtimeGeneration == generation }) return@withContext
        val token = Any()
        val listener = object : StatusListener {
            override fun onStatus(state: String, authURL: String) {
                scope.launch { handleBackendStatus(token, state, authURL) }
            }
        }
        val controlUrl: String
        val registered: Boolean
        val created = try {
            check(stateDirectory.mkdirs() || stateDirectory.isDirectory)
            controlUrl = stateStore.controlUrl()
            registered = stateStore.hasEnrolledIdentity()
            val delegate = backendFactory.create(
                stateDirectory = stateDirectory.absolutePath,
                hostname = stateStore.nodeName(),
                controlUrl = controlUrl,
                store = stateStore,
                listener = listener,
            )
            object : EmbeddedTsnetBackend by delegate {
                private var closed = false

                // tsnet.Server requires Close to wait for Start. This monitor
                // belongs to the backend so manager state can still change.
                @Synchronized
                override fun start(authKey: String) {
                    if (!closed) delegate.start(authKey)
                }

                @Synchronized
                override fun logout() {
                    check(!closed)
                    delegate.logout()
                }

                @Synchronized
                override fun close() {
                    if (closed) return
                    closed = true
                    delegate.close()
                }
            }
        } catch (error: Exception) {
            mutex.withLock {
                if (runtimeStarting && runtimeGeneration == generation) {
                    invalidateLeasesLocked(backendToken)
                    runtimeStarting = false
                    enrollmentHold = false
                    updateStatusLocked(EmbeddedTsnetPhase.FAILED)
                }
            }
            MangoLog.warn(MangoLogEvent.TSNET_FAILED, error)
            return@withContext
        }
        val accepted = mutex.withLock {
            if (
                backend == null &&
                runtimeStarting &&
                runtimeGeneration == generation
            ) {
                runtimeStarting = false
                backend = created
                backendToken = token
                backendNeedsLogin = false
                if (!registrationExists || !registered) enrolledIdentity = registered
                registrationExists = registered
                _controlUrl.value = controlUrl
                created.setActive(appForegroundState.foreground.value)
                updateStatusLocked(EmbeddedTsnetPhase.STARTING)
                true
            } else {
                false
            }
        }
        if (!accepted) {
            closeBackend(created)
            return@withContext
        }
        MangoLog.info(MangoLogEvent.TSNET_STARTING)
        try {
            created.start(authKey?.concatToString().orEmpty())
        } catch (error: Exception) {
            val toClose = mutex.withLock {
                if (backend === created) {
                    invalidateLeasesLocked(backendToken)
                    backend = null
                    backendToken = null
                    runtimeStarting = false
                    enrollmentHold = false
                    updateStatusLocked(EmbeddedTsnetPhase.FAILED)
                    created
                } else {
                    null
                }
            }
            toClose?.let { closeBackend(it) }
            MangoLog.warn(tsnetStartFailureEvent(error))
        }
    }

    private fun tsnetStartFailureEvent(error: Exception): MangoLogEvent =
        when (error.message) {
            "embedded tsnet server start failed" -> MangoLogEvent.TSNET_SERVER_START_FAILED
            "embedded tsnet local client failed" -> MangoLogEvent.TSNET_LOCAL_CLIENT_FAILED
            "embedded tsnet loopback failed" -> MangoLogEvent.TSNET_LOOPBACK_FAILED
            else -> MangoLogEvent.TSNET_FAILED
        }

    private suspend fun handleBackendStatus(token: Any, rawState: String, authorizationUrl: String) {
        val toClose = mutex.withLock {
            if (token !== backendToken) return
            backendNeedsLogin = rawState == "needs_login"
            // Merely viewing the device list must never open a browser; login
            // stays an explicit enrollment action.
            if (authorizationUrl.isNotEmpty() && !browseOnlyLocked() && !loggingOut) {
                _authorizationUrls.tryEmit(authorizationUrl)
            }
            when (rawState) {
                "starting" -> {
                    updateStatusLocked(EmbeddedTsnetPhase.STARTING)
                    null
                }
                // A registered node can report NeedsLogin while it loads
                // its saved state. tsnet requests an authorization URL when a
                // sign-in is really needed, so until one arrives the node is
                // still starting and must not look signed out.
                "needs_login" -> {
                    val registrationStillExists = stateStore.hasEnrolledIdentity()
                    if (registrationStillExists && authorizationUrl.isEmpty() && !loggingOut) {
                        updateStatusLocked(EmbeddedTsnetPhase.STARTING)
                    } else {
                        enrolledIdentity = false
                        registrationExists = registrationStillExists
                        updateStatusLocked(EmbeddedTsnetPhase.WAITING_FOR_LOGIN)
                    }
                    null
                }
                "needs_approval" -> {
                    updateStatusLocked(EmbeddedTsnetPhase.WAITING_FOR_APPROVAL)
                    null
                }
                "running" -> {
                    stateStore.markEnrolled()
                    enrolledIdentity = true
                    registrationExists = true
                    enrollmentHold = false
                    updateStatusLocked(EmbeddedTsnetPhase.ACTIVE)
                    val idle = detachIfIdleLocked()
                    MangoLog.info(MangoLogEvent.TSNET_RUNNING)
                    idle
                }
                "stopped" -> {
                    val close = backend
                    invalidateLeasesLocked(backendToken)
                    backend = null
                    backendToken = null
                    runtimeStarting = false
                    enrollmentHold = false
                    updateStatusLocked(idlePhase())
                    close
                }
                else -> {
                    val close = backend
                    invalidateLeasesLocked(backendToken)
                    backend = null
                    backendToken = null
                    runtimeStarting = false
                    enrollmentHold = false
                    updateStatusLocked(EmbeddedTsnetPhase.FAILED)
                    MangoLog.warn(MangoLogEvent.TSNET_FAILED)
                    close
                }
            }
        }
        toClose?.let { closeBackend(it) }
    }

    private fun checkNoActiveSessionsLocked() {
        if (activeLeases > 0 || pendingAcquires > 0) {
            throw TsnetSessionsActiveException()
        }
    }

    private fun detachIfIdleLocked(): EmbeddedTsnetBackend? {
        if (activeLeases != 0 || pendingAcquires != 0 || enrollmentHold || browseHold || loggingOut) return null
        val current = backend
        backend = null
        backendToken = null
        runtimeStarting = false
        updateStatusLocked(idlePhase())
        return current
    }

    private fun idlePhase(): EmbeddedTsnetPhase =
        if (enrolledIdentity) EmbeddedTsnetPhase.READY_IDLE else EmbeddedTsnetPhase.UNENROLLED

    private suspend fun hasIdentity(): Boolean =
        withContext(Dispatchers.IO) { stateStore.hasEnrolledIdentity() }

    private fun updateStatusLocked(phase: EmbeddedTsnetPhase) {
        _status.value = EmbeddedTsnetStatus(
            phase = phase,
            activeSessions = activeLeases,
            authKeyAllowed = !registrationExists,
            loggingOut = loggingOut,
            logoutCleanupPending = logoutCleanupPending,
        )
        updateForegroundLocked()
    }

    /** Ownership changes can require or release the service independently of backend status. */
    private fun updateForegroundLocked() {
        val phase = _status.value.phase
        val converging = phase == EmbeddedTsnetPhase.STARTING ||
            phase == EmbeddedTsnetPhase.WAITING_FOR_LOGIN ||
            phase == EmbeddedTsnetPhase.WAITING_FOR_APPROVAL
        _foregroundRequired.value = (converging && !browseOnlyLocked() && !loggingOut) ||
            activeLeases > 0 ||
            pendingAcquires > 0
    }

    /** True when only the visible device list owns the node. */
    private fun browseOnlyLocked(): Boolean =
        browseHold && !enrollmentHold && activeLeases == 0 && pendingAcquires == 0

    private suspend fun closeBackend(value: EmbeddedTsnetBackend) = withContext(NonCancellable + Dispatchers.IO) {
        runCatching { value.close() }
        Unit
    }

    /** Settles leases only in the generation being retired; callbacks are not executed in this lock. */
    private fun invalidateLeasesLocked(generation: Any?) {
        runtimeGeneration++
        pendingRequests.values.forEach { it.complete(Unit) }
        pendingRequests.clear()
        val invalid = leases.values.filter { it.generation === generation }
        invalid.forEach { leases.remove(it.leaseId); it.invalidate() }
    }

    private suspend fun release(leaseId: Long, generation: Any) {
        val toClose = mutex.withLock {
            val lease = leases[leaseId] ?: return
            if (lease.generation !== generation) return
            leases.remove(leaseId)
            updateStatusLocked(if (backend != null) _status.value.phase else idlePhase())
            detachIfIdleLocked()
        }
        toClose?.let { closeBackend(it) }
    }

    internal fun releaseAsync(leaseId: Long, generation: Any) {
        scope.launch { release(leaseId, generation) }
    }

    private companion object {
        const val START_TIMEOUT_MILLIS = 30_000L
        const val BROWSE_RELEASE_DELAY_MILLIS = 5_000L
        const val SNAPSHOT_INTERVAL_MILLIS = 5_000L
    }
}

/** Reference-counted access to one running process-wide embedded node. */
internal class EmbeddedTsnetLease(
    private val manager: EmbeddedTsnetManager,
    private val backend: EmbeddedTsnetBackend,
    val leaseId: Long,
    val generation: Any,
    val proxyData: TsnetProxyData,
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val relays = mutableSetOf<EmbeddedTsnetUdpRelay>()
    private val invalidation = kotlinx.coroutines.CompletableDeferred<Unit>()
    val invalidated: kotlinx.coroutines.Deferred<Unit> get() = invalidation

    /** Signals loss without running blocking relay cleanup while the manager holds its mutex. */
    internal fun invalidate() { invalidation.complete(Unit) }

    @Synchronized
    fun startUdpRelay(host: String, port: Int): EmbeddedTsnetUdpRelay {
        check(!closed.get() && !invalidation.isCompleted)
        val delegate = backend.startUdpRelay(host, port)
        val relay = object : EmbeddedTsnetUdpRelay {
            private val released = AtomicBoolean(false)
            override val localPort: Int get() = delegate.localPort
            override fun close() { if (released.compareAndSet(false, true)) delegate.close() }
        }
        if (invalidation.isCompleted) { relay.close(); error("Embedded node stopped") }
        return relay.also(relays::add)
    }

    @Synchronized
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        relays.toList().forEach { runCatching { it.close() } }
        relays.clear()
        manager.releaseAsync(leaseId, generation)
    }
}
