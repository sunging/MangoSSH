package website.sung.mangossh.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.*
import org.junit.Test
import website.sung.mangossh.data.vault.PortForwardRule
import website.sung.mangossh.data.vault.PortForwardType
import website.sung.mangossh.data.vault.VaultSnapshot
import website.sung.mangossh.domain.AuthenticationMethod
import website.sung.mangossh.domain.ConnectionProfile
import website.sung.mangossh.domain.ConnectionProtocol
import website.sung.mangossh.domain.ConnectionRoute
import website.sung.mangossh.session.ssh.SshFailure
import website.sung.mangossh.session.ssh.awaitOwnedSshOperation

/** No sockets or persisted profiles: exercises ownership and recovery scheduling. */
class PortForwardRecoveryTest {
    private class Fixture {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val network = MutableStateFlow(NetworkStatus())
        val phases = mutableMapOf<String, PortForwardRuntimePhase>()
        val retry = Channel<Unit>(Channel.UNLIMITED)
        val delays = mutableListOf<Long>()
        var opens = 0
        var canOpen: (PortForwardRecovery.Intent) -> Boolean = { true }
        var action: suspend (PortForwardRecovery.Intent) -> Unit = { intent ->
            opens++
            intent.sessionId = "carrier-$opens"
            phases[intent.runtimeId] = PortForwardRuntimePhase.ACTIVE
        }
        val recovery = PortForwardRecovery(scope, network, { action(it) }, { intent, phase, _ ->
            phases[intent.runtimeId] = phase
        }, { it is java.io.IOException }, { delays += it; retry.receive() }, { 0 }, canOpen = { canOpen(it) })
        val rule = PortForwardRule("rule", "profile", PortForwardType.DYNAMIC, bindPort = 1080)
        fun close() { recovery.stopAll(); scope.cancel() }
    }

    @Test fun automaticStartsRequireCurrentRuleHostAndOptInWhileManualStartsIgnoreTheFlag() {
        val profile = ConnectionProfile("host", "Fixture", "synthetic.invalid", username = "fixture",
            authentication = AuthenticationMethod.AUTOMATIC)
        val rule = PortForwardRule("id", profile.id, PortForwardType.LOCAL, bindPort = 1080,
            destinationHost = "127.0.0.1", destinationPort = 1234, startOnConnect = true)
        val snapshot = VaultSnapshot(profiles = listOf(profile), portForwards = listOf(rule))
        val intent = PortForwardRecovery.Intent(rule, "terminal", automatic = true, profile = profile)
        val disabled = snapshot.copy(portForwards = listOf(rule.copy(startOnConnect = false)))
        assertEquals(profile, intent.currentProfile(snapshot))
        assertFalse(intent.canKeep(disabled))
        assertEquals(profile, disabled.forwardProfile(rule, automatic = false))
        assertNull(intent.currentProfile(snapshot.copy(profiles = listOf(profile.copy(hostname = "other.invalid")))))
        assertNull(intent.currentProfile(snapshot.copy(profiles = listOf(profile.copy(username = "other")))))
        assertNull(intent.currentProfile(snapshot.copy(portForwards = listOf(rule.copy(profileId = "other")))))
        assertNull(intent.currentProfile(snapshot.copy(portForwards = listOf(rule.copy(bindPort = 1081)))))
        val edited = snapshot.copy(portForwards = listOf(rule.copy(destinationPort = 2345)))
        assertFalse(intent.canKeep(edited))
        intent.listening = true
        assertTrue(intent.canKeep(edited))
        assertFalse(intent.canKeep(snapshot.copy(portForwards = emptyList())))
        assertFalse(intent.canKeep(snapshot.copy(profiles = emptyList())))
        intent.lost.complete(Unit)
        assertFalse(intent.canKeep(edited))
    }

    @Test fun serverAccountAndFirstJumpChangesInvalidateTheRouteButLabelsDoNot() {
        val hop = ConnectionProfile("hop", "Gateway", "jump.invalid", username = "via", route = ConnectionRoute.TSNET)
        val profile = ConnectionProfile("host", "Host", "synthetic.invalid", username = "fixture",
            jumpProfileIds = listOf(hop.id))
        val route = profile.sessionRoute(listOf(profile, hop))
        assertEquals(ConnectionRoute.TSNET, route.network)
        assertEquals(listOf(SessionJump(hop.id, hop.endpoint, hop.username)), route.jumps)
        val session = TerminalSessionState("session", profile.id, profile.label, profile.endpoint,
            ConnectionProtocol.SSH, TerminalSessionPhase.OPEN, username = profile.username, route = route)
        assertTrue(session.matchesForwardHost(profile.copy(label = "Other"), route))
        assertFalse(session.matchesForwardHost(profile.copy(username = "other"), route))
        assertFalse(session.matchesForwardHost(profile.copy(port = 2222), route))
        val rule = PortForwardRule("id", profile.id, PortForwardType.DYNAMIC, bindPort = 1080)
        val intent = PortForwardRecovery.Intent(rule, "session", profile = profile, route = route)
        fun snapshot(jump: ConnectionProfile) = VaultSnapshot(profiles = listOf(profile, jump), portForwards = listOf(rule))
        assertEquals(profile, intent.currentProfile(snapshot(hop.copy(label = "Renamed"))))
        for (changed in listOf(hop.copy(hostname = "other.invalid"), hop.copy(username = "other"),
            hop.copy(route = ConnectionRoute.DIRECT))) {
            val saved = snapshot(changed)
            assertFalse(session.matchesForwardHost(profile, profile.sessionRoute(saved.profiles)))
            assertNull(intent.currentProfile(saved))
        }
    }

    @Test fun cancellingAuthenticationReleasesOwnershipWithoutBackoff() = runBlocking {
        val fixture = Fixture()
        fixture.action = { throw CancellationException() }
        try {
            fixture.recovery.start(fixture.rule)
            assertEquals(PortForwardRuntimePhase.STOPPED, fixture.phases["rule"])
            assertNull(fixture.recovery.current("rule"))
            assertFalse(fixture.recovery.pending.value)
            assertTrue(fixture.recovery.opening.value.isEmpty())
            assertTrue(fixture.delays.isEmpty())
        } finally { fixture.close() }
    }

    @Test fun editingAnActiveListenerPreventsReopeningItOnDisconnect() = runBlocking {
        val fixture = Fixture()
        try {
            val intent = fixture.recovery.start(fixture.rule)
            fixture.canOpen = { false }
            fixture.recovery.disconnected(intent.sessionId)
            yield()
            assertEquals(1, fixture.opens)
            assertEquals(PortForwardRuntimePhase.STOPPED, fixture.phases["rule"])
            assertTrue(fixture.delays.isEmpty())
            assertFalse(fixture.recovery.pending.value)
        } finally { fixture.close() }
    }

    @Test fun editDuringBackoffCannotOpenObsoleteTarget() = runBlocking {
        val fixture = Fixture()
        try {
            val intent = fixture.recovery.start(fixture.rule)
            fixture.recovery.disconnected(intent.sessionId)
            assertEquals(listOf(1_000L), fixture.delays)
            fixture.canOpen = { false }
            fixture.retry.send(Unit)
            yield()
            assertEquals(1, fixture.opens)
            assertEquals(PortForwardRuntimePhase.STOPPED, fixture.phases["rule"])
            assertFalse(fixture.recovery.pending.value)
        } finally { fixture.close() }
    }

    @Test fun duplicateStartsAndConcurrentLossReportsShareOneRecovery() = runBlocking {
        val fixture = Fixture()
        try {
            val intent = fixture.recovery.start(fixture.rule)
            assertSame(intent, fixture.recovery.start(fixture.rule))
            assertEquals(1, fixture.opens)
            fixture.recovery.disconnected("carrier-1")
            fixture.recovery.disconnected("carrier-1")
            assertEquals(listOf(1_000L), fixture.delays)
            assertSame(intent, fixture.recovery.start(fixture.rule))
            fixture.retry.send(Unit)
            yield()
            assertEquals(2, fixture.opens)
            assertEquals("rule", intent.runtimeId)
            assertEquals("carrier-2", intent.sessionId)
        } finally { fixture.close() }
    }

    @Test fun queuedCarrierWaitDoesNotKeepAnAttemptActiveDuringAuthorization() = runBlocking {
        val fixture = Fixture()
        val carrier = Mutex()
        val authorization = CompletableDeferred<Unit>()
        fixture.action = { intent ->
            fixture.recovery.withCarrierLock(intent, carrier) {
                fixture.opens++
                if (fixture.opens == 1) {
                    fixture.phases[intent.runtimeId] = PortForwardRuntimePhase.WAITING_FOR_OPERATION
                    authorization.await()
                }
                fixture.phases[intent.runtimeId] = PortForwardRuntimePhase.ACTIVE
            }
        }
        try {
            fixture.recovery.start(fixture.rule)
            fixture.recovery.start(fixture.rule.copy(id = "queued"))
            assertEquals(1, fixture.opens)
            assertEquals(setOf("rule", "queued"), fixture.recovery.opening.value)
            assertTrue(fixture.phases.values.all { it == PortForwardRuntimePhase.WAITING_FOR_OPERATION })
            authorization.complete(Unit)
            yield()
            assertEquals(2, fixture.opens)
            assertTrue(fixture.phases.values.all { it == PortForwardRuntimePhase.ACTIVE })
        } finally { fixture.close() }
    }

    @Test fun stoppedCarrierWaiterCannotStartWhenTheProfileLockIsReleased() = runBlocking {
        val fixture = Fixture()
        val carrier = Mutex()
        val authorization = CompletableDeferred<Unit>()
        fixture.action = { intent ->
            fixture.recovery.withCarrierLock(intent, carrier) {
                fixture.opens++
                if (fixture.opens == 1) authorization.await()
                fixture.phases[intent.runtimeId] = PortForwardRuntimePhase.ACTIVE
            }
        }
        try {
            fixture.recovery.start(fixture.rule)
            fixture.recovery.start(fixture.rule.copy(id = "queued"))
            fixture.recovery.stop("queued")
            authorization.complete(Unit)
            yield()
            assertEquals(1, fixture.opens)
            assertNull(fixture.recovery.current("queued"))
            assertEquals(PortForwardRuntimePhase.ACTIVE, fixture.phases["rule"])
        } finally { fixture.close() }
    }

    @Test fun losingAConnectionWhileOpeningRetriesWithoutDroppingTheIntent() = runBlocking {
        val fixture = Fixture()
        val connection = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val opening = kotlinx.coroutines.CompletableDeferred<Unit>()
        fixture.action = { intent ->
            fixture.opens++
            intent.sessionId = "carrier-${fixture.opens}"
            if (fixture.opens == 2) awaitOwnedSshOperation(connection) {
                opening.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
            fixture.phases[intent.runtimeId] = PortForwardRuntimePhase.ACTIVE
        }
        try {
            val intent = fixture.recovery.start(fixture.rule)
            fixture.recovery.disconnected(intent.sessionId)
            fixture.retry.send(Unit)
            opening.await()
            connection.cancel()
            yield()
            assertSame(intent, fixture.recovery.current(fixture.rule.id))
            assertEquals(PortForwardRuntimePhase.RECONNECTING, fixture.phases[intent.runtimeId])
            assertEquals(listOf(1_000L, 2_000L), fixture.delays)
            fixture.retry.send(Unit)
            yield()
            assertEquals(3, fixture.opens)
            assertEquals(PortForwardRuntimePhase.ACTIVE, fixture.phases[intent.runtimeId])
        } finally { connection.cancel(); fixture.close() }
    }

    @Test fun slowCompanionCloseCannotDisconnectNewListenersOnTheSameMoshSession() = runBlocking {
        val fixture = Fixture()
        fixture.action = { intent ->
            fixture.opens++
            intent.sessionId = "mosh"
            fixture.phases[intent.runtimeId] = PortForwardRuntimePhase.ACTIVE
        }
        try {
            val first = fixture.recovery.start(fixture.rule)
            val other = fixture.rule.copy(id = "other")
            fixture.recovery.start(other)
            val closed = fixture.recovery.captureCompanionLoss("mosh", setOf("rule", "other"))

            // Old handles are still closing. A replacement companion takes a fresh rule and
            // another explicit start of the same rule ID before the old cleanup returns.
            fixture.recovery.stop(other.id)
            val restarted = fixture.recovery.start(other)
            val fresh = fixture.recovery.start(fixture.rule.copy(id = "fresh"))
            closed()
            yield()
            assertEquals(listOf(1_000L), fixture.delays)
            assertEquals(PortForwardRuntimePhase.RECONNECTING, fixture.phases[first.runtimeId])
            assertFalse(restarted.lost.isCompleted)
            assertFalse(fresh.lost.isCompleted)

            fixture.retry.send(Unit)
            yield()
            closed()
            yield()
            assertEquals(5, fixture.opens)
            assertEquals(listOf(1_000L), fixture.delays)
            assertTrue(fixture.phases.values.all { it == PortForwardRuntimePhase.ACTIVE })
            assertFalse(first.lost.isCompleted)
        } finally { fixture.close() }
    }

    @Test fun lateListenerShutdownCannotDisconnectTheReplacementAttempt() = runBlocking {
        val fixture = Fixture()
        try {
            val intent = fixture.recovery.start(fixture.rule)
            val oldListener = intent.lost
            fixture.recovery.disconnected(intent.sessionId)
            fixture.retry.send(Unit)
            yield()
            assertEquals(2, fixture.opens)
            val replacementListener = intent.lost
            assertNotSame(oldListener, replacementListener)
            // The old listener's close can finish after another detector already recovered.
            fixture.recovery.listenerLost(intent, oldListener)
            yield()
            assertEquals(listOf(1_000L), fixture.delays)
            assertEquals(PortForwardRuntimePhase.ACTIVE, fixture.phases[intent.runtimeId])
            assertFalse(replacementListener.isCompleted)
            fixture.recovery.listenerLost(intent, replacementListener)
            fixture.retry.send(Unit)
            yield()
            assertEquals(3, fixture.opens)
        } finally { fixture.close() }
    }

    @Test fun unavailableOrBlockedNetworksWaitButUnvalidatedLanIsAllowed() = runBlocking {
        val fixture = Fixture()
        fixture.network.value = NetworkStatus(NetworkHealth.LOST)
        try {
            fixture.recovery.start(fixture.rule)
            assertTrue(fixture.recovery.pending.value)
            assertTrue(fixture.recovery.opening.value.isEmpty())
            assertEquals(PortForwardRuntimePhase.WAITING_FOR_NETWORK, fixture.phases["rule"])
            fixture.network.value = NetworkStatus(NetworkHealth.BLOCKED)
            yield()
            assertEquals(0, fixture.opens)
            fixture.network.value = NetworkStatus(NetworkHealth.AVAILABLE, validated = false)
            yield()
            assertEquals(1, fixture.opens)
        } finally { fixture.close() }
    }

    @Test fun stoppingDuringBackoffCancelsRecoveryAndRejectsLatePublication() = runBlocking {
        val fixture = Fixture()
        try {
            val intent = fixture.recovery.start(fixture.rule)
            fixture.recovery.disconnected(intent.sessionId)
            assertTrue(fixture.recovery.opening.value.isEmpty())
            fixture.recovery.stop(fixture.rule.id)
            fixture.retry.send(Unit)
            yield()
            assertEquals(1, fixture.opens)
            assertFalse(fixture.recovery.pending.value)
            assertNull(fixture.recovery.whileCurrent(intent) { error("stale publication") })
            val replacement = fixture.recovery.start(fixture.rule)
            assertNotSame(intent, replacement)
            assertNull(fixture.recovery.whileCurrent(intent) { error("old generation") })
        } finally { fixture.close() }
    }

    @Test fun stoppingAnOpeningCannotPublishAfterCancellationEvenIfItIgnoresCancellation() = runBlocking {
        val fixture = Fixture()
        val finish = kotlinx.coroutines.CompletableDeferred<Unit>()
        var published = false
        fixture.action = { intent ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { finish.await() }
            fixture.recovery.whileCurrent(intent) { published = true }
        }
        try {
            fixture.recovery.start(fixture.rule)
            assertEquals(setOf("rule"), fixture.recovery.opening.value)
            fixture.recovery.stop(fixture.rule.id)
            finish.complete(Unit)
            yield()
            assertFalse(published)
            assertTrue(fixture.recovery.opening.value.isEmpty())
        } finally { fixture.close() }
    }

    @Test fun permanentFailuresReleaseOwnershipAndDoNotRetry() = runBlocking {
        val fixture = Fixture()
        fixture.action = { throw SecurityException("synthetic rejection") }
        try {
            fixture.recovery.start(fixture.rule)
            assertEquals(PortForwardRuntimePhase.FAILED, fixture.phases["rule"])
            assertFalse(fixture.recovery.pending.value)
            assertTrue(fixture.delays.isEmpty())
        } finally { fixture.close() }
    }

    @Test fun terminalFailureIsPublishedAfterOwnershipIsReleased() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        lateinit var recovery: PortForwardRecovery
        var pendingAtFailure: Boolean? = null
        var ownedAtFailure: Boolean? = null
        recovery = PortForwardRecovery(scope, MutableStateFlow(NetworkStatus()),
            { throw SecurityException("synthetic rejection") },
            { intent, phase, _ ->
                if (phase == PortForwardRuntimePhase.FAILED) {
                    pendingAtFailure = recovery.pending.value
                    ownedAtFailure = recovery.current(intent.rule.id) != null
                }
            }, { false })
        try {
            recovery.start(PortForwardRule("rule", "profile", PortForwardType.LOCAL, bindPort = 1080))
            assertEquals(false, pendingAtFailure)
            assertEquals(false, ownedAtFailure)
        } finally { scope.cancel() }
    }

    @Test fun retryTimeIncludesJitterAndClearsBeforeAttemptOrNetworkWait() = runBlocking {
        val network = MutableStateFlow(NetworkStatus())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val releases = Channel<Unit>(Channel.UNLIMITED)
        val published = mutableListOf<Pair<PortForwardRuntimePhase, Long?>>()
        val delays = mutableListOf<Long>()
        var now = 10_000L
        var calls = 0
        val recovery = PortForwardRecovery(scope, network,
            open = { calls++; throw java.io.IOException() },
            publish = { intent, phase, _ -> published += phase to intent.nextRetryEpochMillis },
            retryable = ::canRetryForward,
            waitRetry = { delays += it; releases.receive() }, jitter = { it / 10 }, nowMillis = { now })
        try {
            val rule = PortForwardRule("id", "profile", PortForwardType.DYNAMIC, bindPort = 1080)
            val intent = recovery.start(rule)
            assertEquals(PortForwardRuntimePhase.RECONNECTING to 11_100L, published.last())
            assertTrue(recovery.opening.value.isEmpty())
            network.value = NetworkStatus(NetworkHealth.LOST)
            releases.send(Unit)
            yield()
            assertEquals(PortForwardRuntimePhase.WAITING_FOR_NETWORK to null, published.last())
            assertEquals(1, calls)
            now = 15_000L
            network.value = NetworkStatus()
            yield()
            assertEquals(2, calls)
            assertEquals(listOf(1_100L, 2_200L), delays)
            assertEquals(PortForwardRuntimePhase.RECONNECTING to null, published[published.lastIndex - 1])
            assertEquals(PortForwardRuntimePhase.RECONNECTING to 17_200L, published.last())
            recovery.stop(rule.id)
            intent.job.join()
            assertNull(intent.nextRetryEpochMillis)
            assertFalse(recovery.pending.value)
        } finally { recovery.stopAll(); scope.cancel() }
    }

    @Test fun retryPolicyNeverRetriesAuthenticationBindingOrCancellation() {
        for (category in SshFailure.Category.entries) {
            val retry = when (category) {
                SshFailure.Category.CLOSED,
                SshFailure.Category.CONNECT,
                SshFailure.Category.KEEPALIVE -> true
                else -> false
            }
            assertEquals(retry, canRetryForward(SshFailure(category)))
        }
        assertFalse(canRetryForward(SshAuthenticationException()))
        assertFalse(canRetryForward(CancellationException()))
        assertFalse(canRetryForward(java.net.BindException()))
        assertTrue(canRetryForward(java.net.SocketTimeoutException()))
    }

    @Test fun sameSessionAndEndpointsDoNotGrantOwnershipOfAReplacementListener() {
        val rule = PortForwardRule("id", "profile", PortForwardType.DYNAMIC, bindPort = 1080)
        val original = PortForwardRuntimeState(rule.id, "session", rule, PortForwardRuntimePhase.ACTIVE,
            listenerGeneration = 1)
        assertTrue(original.copy(activeConnections = 2).ownsListener(original))
        assertFalse(original.copy(listenerGeneration = 2).ownsListener(original))
        assertFalse(original.copy(sessionId = "other").ownsListener(original))
        assertFalse(original.copy(phase = PortForwardRuntimePhase.STOPPING).ownsListener(original))
    }

    @Test fun copyUsesActualLocalEndpointAndNeverAServerListenerOrAnObsoleteBinding() {
        val rule = PortForwardRule("id", "profile", PortForwardType.LOCAL, bindPort = 1080)
        val state = PortForwardRuntimeState(rule.id, "session", rule, PortForwardRuntimePhase.ACTIVE,
            boundAddress = "[::1]:4321")
        assertEquals("[::1]:4321", state.localClientAddress())
        assertEquals("127.0.0.1:4321", state.copy(boundAddress = "0.0.0.0:4321").localClientAddress())
        assertEquals("[::1]:4321", state.copy(boundAddress = "[0:0:0:0:0:0:0:0]:4321").localClientAddress())
        assertEquals("[::1]:4321", state.copy(rule = rule.copy(type = PortForwardType.DYNAMIC)).localClientAddress())
        assertNull(state.copy(rule = rule.copy(type = PortForwardType.REMOTE)).localClientAddress())
        assertNull(state.copy(phase = PortForwardRuntimePhase.RECONNECTING).localClientAddress())
        assertNull(state.copy(boundAddress = null).localClientAddress())
    }

    @Test fun failedStopSurvivesDeletionAndAnUnrelatedStartFailureDoesNot() {
        val rule = PortForwardRule("id", "profile", PortForwardType.LOCAL, bindPort = 1080)
        val failed = PortForwardRuntimeState(rule.id, "session", rule, PortForwardRuntimePhase.FAILED,
            boundAddress = "127.0.0.1:1080", stopOutcome = PortForwardStopOutcome.FAILED)
        val current = failed.copy(runtimeId = "new", rule = rule.copy(id = "new"), stopOutcome = null)
        val rows = forwardConfigurations(emptyList(), listOf(failed, current), emptyList())
        assertEquals(failed, rows.single().runtime)
        assertNull(rows.single().saved)
        assertEquals(rule, rows.single().displayed)
    }

    @Test fun retryDelayIsExponentialAndBounded() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L),
            (0..7).map { PortForwardRecovery.retryDelayMillis(it) })
    }

    @Test fun shuttingDownAllIntentsAlsoCancelsOfflineRules() = runBlocking {
        val fixture = Fixture()
        fixture.network.value = NetworkStatus(NetworkHealth.LOST)
        try {
            fixture.recovery.start(fixture.rule)
            fixture.recovery.start(fixture.rule.copy(id = "second"))
            assertEquals(2, fixture.recovery.stopAll().size)
            fixture.network.value = NetworkStatus()
            yield()
            assertEquals(0, fixture.opens)
            assertFalse(fixture.recovery.pending.value)
        } finally { fixture.close() }
    }
}
