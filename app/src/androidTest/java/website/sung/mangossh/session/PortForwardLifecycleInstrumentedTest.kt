package website.sung.mangossh.session

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.Socket
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject
import website.sung.mangossh.diagnostics.CiRegressionDiagnostics
import website.sung.mangossh.data.settings.*
import website.sung.mangossh.data.vault.*
import website.sung.mangossh.domain.*
import website.sung.mangossh.session.ssh.SshConnection
import website.sung.mangossh.session.tsnet.EmbeddedTsnetManager
import org.connectbot.sshlib.transport.KtorTcpTransportFactory
import org.connectbot.sshlib.transport.Transport
import org.connectbot.sshlib.transport.TransportFactory

/** All files, preferences and Keystore aliases are isolated; only a disposable loopback peer is used. */
class PortForwardLifecycleInstrumentedTest {
    /** Hold the next server reply after an explicit SSH round trip, without inspecting transport data. */
    private class ReplyGate {
        private val armed = CompletableDeferred<Unit>()
        private val sent = CompletableDeferred<Unit>()
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()

        suspend fun arm(connection: SshConnection) {
            connection.keepalive()
            armed.complete(Unit)
        }

        fun wrap(delegate: Transport) = object : Transport by delegate {
            override suspend fun write(data: ByteArray) {
                if (armed.isCompleted) sent.complete(Unit)
                delegate.write(data)
            }

            override suspend fun read(count: Int): ByteArray {
                val bytes = delegate.read(count)
                if (sent.isCompleted && held.complete(Unit)) release.await()
                return bytes
            }

            override suspend fun close() {
                try { delegate.close() } finally {
                    closed.complete(Unit)
                    release.complete(Unit)
                }
            }
        }
    }

    private fun fixture(protocol: ConnectionProtocol = ConnectionProtocol.SSH, automaticTrust: Boolean = true,
        transports: MutableList<Transport>? = null,
        username: String = "fixture",
        beforeDial: suspend () -> Unit = {},
        replyGate: ReplyGate? = null,
        vaultDirectory: (File) -> Unit = {},
        block: suspend CoroutineScope.(SshSessionController, ConnectionProfile, Int, MutableList<SshConnection>, VaultRepository) -> Unit) = runBlocking<Unit> {
        val args = InstrumentationRegistry.getArguments()
        val port = args.getString("fixturePort")?.toIntOrNull()
        val echoPort = args.getString("fixtureEchoPort")?.toIntOrNull()
        if (args.getString("requireFixtures") == "true") { assertNotNull(port); assertNotNull(echoPort) }
        assumeTrue(port != null && echoPort != null)
        if (protocol == ConnectionProtocol.MOSH) assumeTrue(args.getString("fixtureMosh") == "true")
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "forward-lifecycle-${UUID.randomUUID()}"
        val root = File(base.cacheDir, prefix).apply { mkdirs() }
        val preferences = ConcurrentHashMap.newKeySet<String>()
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(root, "private").apply { mkdirs() }
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
            override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences("$prefix-$name".also { preferences += it }, mode)
        }
        vaultDirectory(context.filesDir)
        val vault = VaultRepository(context, AndroidKeystoreVault(context, prefix))
        vault.open()
        val profile = ConnectionProfile(id = "synthetic", label = "Loopback fixture", hostname = args.getString("fixtureHost") ?: "127.0.0.1", port = port!!,
            username = username, authentication = AuthenticationMethod.AUTOMATIC, protocol = protocol)
        assertEquals(VaultMutationResult.Success, vault.upsertProfile(profile))
        val connections = java.util.Collections.synchronizedList(mutableListOf<SshConnection>())
        val controller = SshSessionController(context, vault, embeddedTsnetManager = EmbeddedTsnetManager(context),
            terminalAppearanceStore = TerminalAppearanceStore(context), terminalBehaviorStore = TerminalBehaviorStore(context),
            connectionPreferencesStore = ConnectionPreferencesStore(context), appForegroundState = AppForegroundState.fixed(false),
            foregroundStarter = {}, connectionFactory = { target ->
                val transportFactory = if (transports == null && replyGate == null) null else TransportFactory {
                    beforeDial()
                    val transport = KtorTcpTransportFactory(target.hostname, target.port).create()
                    transports?.add(transport)
                    replyGate?.wrap(transport) ?: transport
                }
                SshConnection(target.hostname, target.port, target.legacySshAlgorithms,
                    customTransport = transportFactory).also(connections::add)
            })
        val prompts = launch(Dispatchers.IO) {
            controller.prompts.collect { prompts -> prompts.filterIsInstance<SessionPrompt.HostKeyVerification>().filter { automaticTrust }.forEach {
                controller.respondToPrompt(it.requestId, listOf("trust"))
            } }
        }
        try { withTimeout(75_000) { block(controller, profile, echoPort!!, connections, vault) } }
        catch (timeout: TimeoutCancellationException) {
            runCatching {
                CiRegressionDiagnostics.record("forward_fixture_timeout", JSONObject()
                    .put("sessions", JSONArray(controller.sessions.value.map { it.phase.name }))
                    .put("rules", JSONArray(controller.portForwards.value.map {
                        JSONObject().put("rule", it.rule.id).put("port", it.rule.bindPort).put("phase", it.phase.name)
                    }))
                    .put("authorizationRequests", controller.forwardAuthorization.value.size)
                    .put("connections", connections.size).put("network", controller.network.value.health.name)
                    .put("pending", controller.forwardingWork.value.pending).put("awake", controller.forwardingWork.value.awake))
            }
            throw timeout
        }
        finally {
            controller.clear()
            prompts.cancelAndJoin()
            withTimeout(5_000) { controller.sessions.first { it.isEmpty() } }
            connections.toList().forEach { it.close() }
            preferences.forEach(base::deleteSharedPreferences)
            root.deleteRecursively()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(prefix) }
        }
    }

    private suspend fun active(controller: SshSessionController, id: String, stage: String = "activation"): PortForwardRuntimeState = try {
        withTimeout(15_000) { controller.portForwards.first { states -> states.any { it.rule.id == id && it.phase == PortForwardRuntimePhase.ACTIVE } }
            .first { it.rule.id == id } }
    } catch (timeout: TimeoutCancellationException) {
        CiRegressionDiagnostics.record("forward_timeout", JSONObject().put("stage", stage).put("rule", id)
            .put("states", JSONArray(controller.portForwards.value.map {
                // detail is a local resource selected by toSafeMessage(), never peer exception text.
                JSONObject().put("rule", it.rule.id).put("port", it.rule.bindPort)
                    .put("phase", it.phase.name).put("detail", it.detail)
            })))
        throw AssertionError("Synthetic rule $id at $stage: states=${controller.portForwards.value.map { "${it.rule.id}:${it.rule.bindPort}:${it.phase}:${it.detail}" }}, " +
            "session phases=${controller.sessions.value.map { it.phase }}", timeout)
    }

    private fun echo(socket: Socket, value: Int) {
        socket.soTimeout = 5_000
        socket.getOutputStream().write(value)
        assertEquals(value, socket.getInputStream().read())
    }

    private fun client(rule: PortForwardRule, echoPort: Int): Socket = Socket("127.0.0.1", rule.bindPort).also { socket ->
        socket.soTimeout = 5_000
        if (rule.type == PortForwardType.DYNAMIC) {
            val input = java.io.DataInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            output.write(byteArrayOf(5, 1, 0))
            assertEquals(5, input.readUnsignedByte()); assertEquals(0, input.readUnsignedByte())
            output.write(byteArrayOf(5, 1, 0, 1, 127, 0, 0, 1, (echoPort shr 8).toByte(), echoPort.toByte()))
            assertEquals(5, input.readUnsignedByte()); assertEquals(0, input.readUnsignedByte())
            input.readUnsignedByte()
            val length = when (input.readUnsignedByte()) { 1 -> 4; 4 -> 16; 3 -> input.readUnsignedByte(); else -> error("SOCKS reply") }
            input.readFully(ByteArray(length + 2))
        }
    }

    private fun shell(command: String): String = InstrumentationRegistry.getInstrumentation().uiAutomation
        .executeShellCommand(command).use { descriptor ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText().trim() }
        }

    private fun localRule(profile: ConnectionProfile, echoPort: Int, automatic: Boolean = false) =
        PortForwardRule(UUID.randomUUID().toString(), profile.id, PortForwardType.LOCAL,
            bindPort = java.net.ServerSocket(0).use { it.localPort },
            destinationHost = "127.0.0.1", destinationPort = echoPort, startOnConnect = automatic)

    private fun assertClosed(rule: PortForwardRule) {
        val failure = runCatching { Socket("127.0.0.1", rule.bindPort).close() }.exceptionOrNull()
        assertTrue("Expected a closed loopback port", failure is java.net.ConnectException)
    }

    private fun autoStartAfterDial(protocol: ConnectionProtocol) {
        val dial = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        fixture(protocol, transports = java.util.Collections.synchronizedList(mutableListOf()),
            beforeDial = { dial.complete(Unit); resume.await() }) { controller, profile, echoPort, _, vault ->
            val ports = mutableSetOf<Int>()
            fun automatic() = generateSequence { localRule(profile, echoPort, automatic = true) }
                .first { ports.add(it.bindPort) }
            val deleted = automatic()
            val disabled = automatic()
            val edited = automatic().copy(destinationPort = if (echoPort == 1) 2 else 1)
            val replacement = automatic().copy(id = edited.id)
            val added = automatic()
            for (rule in listOf(deleted, disabled, edited)) assertTrue(vault.upsertPortForward(rule).isSuccess)
            val session = controller.connect(profile)
            try {
                dial.await()
                assertTrue(controller.removePortForward(deleted.id).isSuccess)
                assertTrue(vault.upsertPortForward(disabled.copy(startOnConnect = false)).isSuccess)
                assertTrue(vault.upsertPortForward(replacement).isSuccess)
                assertTrue(vault.upsertPortForward(added).isSuccess)
                assertFalse(controller.hasForwardIntents)
            } finally {
                resume.complete(Unit)
            }
            for (rule in listOf(replacement, added)) {
                val state = active(controller, rule.id)
                assertEquals(session, state.sessionId)
                assertEquals(rule, state.rule)
                client(rule, echoPort).use { echo(it, 51) }
            }
            assertEquals(setOf(replacement, added), controller.portForwards.value.map { it.rule }.toSet())
            for (obsolete in listOf(deleted, disabled, edited)) assertClosed(obsolete)
            controller.stopPortForwardsForProfile(profile.id)
            controller.portForwards.first { states -> states.none { it.phase.isRunning } }
            assertFalse(controller.hasForwardIntents)
            assertTrue(controller.forwardAuthorization.value.isEmpty())
        }
    }

    @Test fun sshUsesLatestAutomaticRulesAfterDial() = autoStartAfterDial(ConnectionProtocol.SSH)

    @Test fun moshUsesLatestAutomaticRulesAfterDial() = autoStartAfterDial(ConnectionProtocol.MOSH)

    @Test fun savedEditPreservesClientsButCannotRecoverTheObsoleteTarget() {
        val transports = java.util.Collections.synchronizedList(mutableListOf<Transport>())
        fixture(transports = transports) { controller, profile, echoPort, connections, vault ->
            val rule = localRule(profile, echoPort)
            assertTrue(vault.upsertPortForward(rule).isSuccess)
            controller.startPortForwardOnNewConnection(profile, rule)
            val original = active(controller, rule.id)
            val saved = rule.copy(destinationPort = if (echoPort == 1) 2 else 1)
            client(rule, echoPort).use { existing ->
                echo(existing, 42)
                assertTrue(vault.upsertPortForward(saved).isSuccess)
                assertEquals(saved, vault.snapshot.value.portForwards.single())
                assertEquals(rule, controller.portForwards.value.single().rule)
                client(rule, echoPort).use { echo(it, 43) }
                echo(existing, 44)
            }
            transports.single().close()
            withTimeout(8_000) { controller.portForwards.first { it.single().phase == PortForwardRuntimePhase.STOPPED } }
            assertFalse(controller.hasForwardIntents)
            assertEquals(PortForwardExitReason.CONFIGURATION_CHANGED, controller.portForwards.value.single().exitReason)
            assertTrue(controller.forwardAuthorization.value.isEmpty())
            assertEquals(1, connections.size)
            assertClosed(rule)
            controller.startPortForward(original.sessionId, rule)
            assertFalse(controller.hasForwardIntents)
        }
    }

    @Test fun saveAndRestartCommitsBeforeReplacingOnlyTheApprovedListener() {
        lateinit var files: File
        fixture(vaultDirectory = { files = it }) { controller, profile, echoPort, connections, vault ->
            val initial = localRule(profile, echoPort)
            assertTrue(vault.upsertPortForward(initial).isSuccess)
            val session = controller.connect(profile)
            controller.sessions.first { it.singleOrNull()?.phase == TerminalSessionPhase.OPEN }
            controller.startPortForward(session, initial)
            val first = active(controller, initial.id)
            val replacement = localRule(profile, echoPort).copy(id = initial.id)
            val target = vault.snapshot.value.profiles.single()
            val restart = PortForwardRestart(first, initial, replacement, target, target.sessionRoute(listOf(target)))
            client(initial, echoPort).use { existing ->
                echo(existing, 31)
                // Isolated AtomicFile fails at startWrite. The encrypted file must still reopen.
                val blocker = File(files, "mangossh-vault.bin.new")
                check(blocker.mkdir())
                val rejected = try {
                    controller.saveAndRestartPortForward(restart) { true }
                } finally {
                    check(blocker.delete())
                }
                assertEquals(VaultMutationResult.StorageFailure, rejected.mutation)
                assertFalse(rejected.restartRequested)
                vault.open()
                assertEquals(VaultStatus.Ready, vault.status.value)
                assertEquals(initial, vault.snapshot.value.portForwards.single())
                assertTrue(controller.portForwards.value.single().ownsListener(first))
                echo(existing, 32)
                assertClosed(replacement)

                val expired = controller.saveAndRestartPortForward(restart) { false }
                assertEquals(VaultMutationResult.Invalid, expired.mutation)
                assertFalse(expired.restartRequested)
                echo(existing, 33)
                val accepted = controller.saveAndRestartPortForward(restart) { true }
                assertTrue(accepted.mutation.isSuccess && accepted.restartRequested)
                val current = active(controller, initial.id)
                assertEquals(replacement, current.rule)
                assertEquals(first.sessionId, current.sessionId)
                assertNotEquals(first.listenerGeneration, current.listenerGeneration)
                assertEquals("127.0.0.1:" + replacement.bindPort, current.localClientAddress())
                assertClosed(initial)
                try {
                    assertEquals(-1, existing.getInputStream().read())
                } catch (_: java.net.SocketException) {
                    // TCP reset is also a completed interruption. A read timeout must fail.
                }
                client(replacement, echoPort).use { live ->
                    echo(live, 34)
                    val late = PortForwardRestart(first, replacement, initial, target, restart.route)
                    val ignored = controller.saveAndRestartPortForward(late) { true }
                    assertEquals(VaultMutationResult.Invalid, ignored.mutation)
                    assertFalse(ignored.restartRequested)
                    vault.open()
                    assertEquals(VaultStatus.Ready, vault.status.value)
                    assertEquals(replacement, vault.snapshot.value.portForwards.single())
                    assertTrue(controller.portForwards.value.single().ownsListener(current))
                    assertEquals(1, connections.size)
                    assertClosed(initial)
                    echo(live, 35)

                    // The approval is withdrawn between the atomic write and dispatching the restart.
                    // The saved edit must survive and the still-live TCP connection must not be touched.
                    val revoke = PortForwardRestart(current, replacement, initial, target, restart.route)
                    val committed = controller.saveAndRestartPortForward(revoke) {
                        vault.snapshot.value.portForwards.single() == replacement
                    }
                    assertTrue(committed.mutation.isSuccess)
                    assertFalse(committed.restartRequested)
                    assertEquals(initial, vault.snapshot.value.portForwards.single())
                    assertTrue(controller.portForwards.value.single().ownsListener(current))
                    assertClosed(initial)
                    echo(live, 38)
                }
            }
        }
    }

    @Test fun lateRemoteBindClosesBeforeReplacementOnSharedCarrier() {
        val gate = ReplyGate()
        fixture(replyGate = gate) { controller, profile, echoPort, connections, vault ->
            val remote = PortForwardRule("late", profile.id, PortForwardType.REMOTE, bindPort = 22354,
                destinationHost = "127.0.0.1", destinationPort = echoPort)
            val replacement = localRule(profile, echoPort).copy(id = remote.id)
            assertTrue(vault.upsertPortForward(remote).isSuccess)
            val session = controller.connect(profile)
            controller.sessions.first { it.singleOrNull()?.phase == TerminalSessionPhase.OPEN }
            try {
                gate.arm(connections.single())
                controller.startPortForward(session, remote)
                withTimeout(10_000) { gate.held.await() }
                controller.stopPortForward(session, remote.id)
                assertFalse(controller.hasForwardIntents)
                assertTrue(vault.upsertPortForward(replacement).isSuccess)
                assertEquals(PortForwardRuntimePhase.STOPPING, controller.portForwards.value.single().phase)
                controller.startPortForward(session, replacement)
                withTimeout(5_000) {
                    controller.portForwards.first { it.single().phase == PortForwardRuntimePhase.WAITING_FOR_CLOSE }
                    controller.forwardingWork.first { it.pending && !it.awake }
                }
                assertFalse(gate.closed.isCompleted)
                assertClosed(replacement)
            } finally {
                gate.release.complete(Unit)
            }
            val states = withTimeout(10_000) {
                controller.portForwards.first { rows ->
                    rows.any { it.rule == replacement && it.phase == PortForwardRuntimePhase.ACTIVE }
                }
            }
            val old = states.single { it.previousListener }
            assertEquals(remote, old.rule)
            assertEquals(PortForwardExitReason.USER_REQUEST, old.exitReason)
            assertEquals("127.0.0.1:22354", old.boundAddress)
            assertTrue(old.awaitingRemoteStop(controller.sessions.value.single()))
            assertEquals(replacement, vault.snapshot.value.portForwards.single())
            client(replacement, echoPort).use { echo(it, 61) }

            // An actual rebind proves that the late handle was closed on this same carrier.
            val rebound = remote.copy(id = "rebound")
            assertTrue(vault.upsertPortForward(rebound).isSuccess)
            controller.startPortForward(session, rebound)
            assertEquals(session, active(controller, rebound.id).sessionId)
            assertTrue(controller.portForwards.value.none { it.previousListener })
            client(rebound, echoPort).use { echo(it, 62) }
            assertEquals(1, connections.size)
            assertFalse(gate.closed.isCompleted)
        }
    }

    @Test fun stoppingAnUnansweredBindReleasesItsDedicatedCarrier() {
        val gate = ReplyGate()
        fixture(replyGate = gate) { controller, profile, echoPort, connections, vault ->
            val remote = PortForwardRule("unanswered", profile.id, PortForwardType.REMOTE, bindPort = 22354,
                destinationHost = "127.0.0.1", destinationPort = echoPort)
            assertTrue(vault.upsertPortForward(remote).isSuccess)
            val session = controller.connectForPortForward(profile)
            controller.sessions.first { it.singleOrNull()?.phase == TerminalSessionPhase.OPEN }
            try {
                gate.arm(connections.single())
                controller.startPortForward(session, remote)
                withTimeout(10_000) { gate.held.await() }
                withTimeout(5_000) {
                    assertTrue(controller.removePortForward(remote.id).isSuccess)
                    gate.closed.await()
                    controller.sessions.first { it.isEmpty() }
                    controller.portForwards.first { rows ->
                        rows.singleOrNull()?.stopOutcome == PortForwardStopOutcome.STOPPED
                    }
                }
                assertFalse(controller.hasForwardIntents)
                assertTrue(vault.snapshot.value.portForwards.isEmpty())
                assertTrue(forwardConfigurations(emptyList(), controller.portForwards.value, emptyList()).isEmpty())
                assertEquals(1, connections.size)
            } finally {
                gate.release.complete(Unit)
            }
        }
    }

    @Test fun restartingOnSharedTerminalRetainsUnconfirmedRemoteStop() =
        fixture { controller, profile, echoPort, _, vault ->
            val remote = PortForwardRule("retained", profile.id, PortForwardType.REMOTE, bindPort = 22354,
                destinationHost = "127.0.0.1", destinationPort = echoPort)
            assertTrue(vault.upsertPortForward(remote).isSuccess)
            val session = controller.connect(profile)
            controller.sessions.first { it.singleOrNull()?.phase == TerminalSessionPhase.OPEN }
            controller.startPortForward(session, remote)
            val first = active(controller, remote.id)
            val replacement = localRule(profile, echoPort).copy(id = remote.id)
            val target = vault.snapshot.value.profiles.single()
            val restart = PortForwardRestart(first, remote, replacement, target, target.sessionRoute(listOf(target)))
            assertTrue(controller.saveAndRestartPortForward(restart) { true }.restartRequested)
            val states = controller.portForwards.first { rows ->
                rows.any { it.rule == replacement && it.phase == PortForwardRuntimePhase.ACTIVE }
            }
            val retained = states.single { it.previousListener }
            assertEquals(PortForwardExitReason.RESTART, retained.exitReason)
            assertEquals(remote, retained.rule)
            assertTrue(retained.awaitingRemoteStop(controller.sessions.value.single()))
            assertNull(retained.localClientAddress())
            client(replacement, echoPort).use { echo(it, 36) }
            assertTrue(controller.removePortForward(remote.id).isSuccess)
            val stopped = controller.portForwards.first { rows -> rows.none { it.phase.isRunning } }
            assertTrue(vault.snapshot.value.portForwards.isEmpty())
            assertClosed(replacement)
            assertEquals(retained, forwardConfigurations(emptyList(), stopped, controller.sessions.value).single().runtime)
            controller.close(session)
            controller.sessions.first { it.isEmpty() }
            controller.portForwards.first { rows -> rows.none { it.previousListener } }
        }

    @Test fun cancellingRecoveryDuringBackoffDoesNotDialAgain() {
        val transports = java.util.Collections.synchronizedList(mutableListOf<Transport>())
        fixture(transports = transports) { controller, profile, echoPort, connections, vault ->
            val rule = localRule(profile, echoPort)
            assertTrue(vault.upsertPortForward(rule).isSuccess)
            controller.startPortForwardOnNewConnection(profile, rule)
            val listener = active(controller, rule.id)
            client(rule, echoPort).use { echo(it, 37) }
            transports.single().close()
            val waiting = controller.portForwards.first { it.single().nextRetryEpochMillis != null }.single()
            assertEquals(PortForwardRuntimePhase.RECONNECTING, waiting.phase)
            assertTrue(waiting.recovering)
            assertEquals(listener.carrier, waiting.carrier)
            assertNull(waiting.localClientAddress())
            controller.stopPortForward(waiting.sessionId, rule.id)
            val stopped = controller.portForwards.first { it.single().phase == PortForwardRuntimePhase.STOPPED }.single()
            assertEquals(PortForwardExitReason.USER_REQUEST, stopped.exitReason)
            assertNull(stopped.nextRetryEpochMillis)
            assertFalse(stopped.recovering)
            assertNull(withTimeoutOrNull(1_500) { controller.forwardAuthorization.first { it.isNotEmpty() } })
            assertFalse(controller.hasForwardIntents)
            assertEquals(1, connections.size)
            assertTrue(controller.sessions.value.isEmpty())
            assertEquals(rule, vault.snapshot.value.portForwards.single())
            assertClosed(rule)
        }
    }

    @Test fun restartUsesNewBindingAndDeletingPreviousHostCannotStopIt() =
        fixture { controller, profile, echoPort, _, vault ->
            val rule = localRule(profile, echoPort)
            assertTrue(vault.upsertPortForward(rule).isSuccess)
            controller.startPortForwardOnNewConnection(profile, rule)
            val original = active(controller, rule.id)
            val other = profile.copy(id = "other", label = "Other")
            assertTrue(vault.upsertProfile(other).isSuccess)
            val saved = localRule(other, echoPort).copy(id = rule.id)
            assertTrue(vault.upsertPortForward(saved).isSuccess)
            controller.stopPortForward(original.sessionId, rule.id)
            controller.startPortForwardOnNewConnection(other, saved)
            val replacement = active(controller, rule.id)
            assertEquals(saved, replacement.rule)
            assertNotEquals(original.sessionId, replacement.sessionId)
            val dedicated = controller.sessions.value.single { it.id == replacement.sessionId }
            assertEquals(other.username, dedicated.username)
            assertEquals(SessionRoute(other.route), dedicated.route)
            assertTrue(controller.removeProfile(profile.id).isSuccess)
            controller.stopPortForward(original.sessionId, rule.id)
            assertEquals(saved, controller.portForwards.value.single().rule)
            assertClosed(rule)
            client(saved, echoPort).use { echo(it, 45) }
            controller.stopPortForward(replacement.sessionId, rule.id)
            controller.sessions.first { it.isEmpty() }
        }

    private fun cancelDedicatedAuthentication(account: String) =
        fixture(username = account) { controller, profile, echoPort, connections, vault ->
            val rule = localRule(profile, echoPort)
            assertTrue(vault.upsertPortForward(rule).isSuccess)
            controller.startPortForwardOnNewConnection(profile, rule)
            val prompt = controller.prompts.first { list -> list.any { it is SessionPrompt.Authentication } }
                .filterIsInstance<SessionPrompt.Authentication>().single()
            controller.respondToPrompt(prompt.requestId, null)
            withTimeout(8_000) {
                controller.sessions.first { it.isEmpty() }
                controller.portForwards.first { it.single().phase == PortForwardRuntimePhase.STOPPED }
                controller.forwardingWork.first { !it.pending && !it.awake }
            }
            assertEquals(PortForwardExitReason.CANCELLED, controller.portForwards.value.single().exitReason)
            // Cover the full first retry delay, including jitter.
            assertNull(withTimeoutOrNull(1_500) { controller.forwardAuthorization.first { it.isNotEmpty() } })
            assertTrue(controller.prompts.value.isEmpty())
            assertFalse(controller.hasForwardIntents)
            assertEquals(1, connections.size)
            assertClosed(rule)
        }

    @Test fun cancellingDedicatedPasswordDoesNotRetry() = cancelDedicatedAuthentication("fixture-password")

    @Test fun cancellingDedicatedInteractivePromptDoesNotRetry() = cancelDedicatedAuthentication("fixture-otp")

    @Test fun cancellingMoshCompanionReconnectRestoresLostHealth() {
        val transports = java.util.Collections.synchronizedList(mutableListOf<Transport>())
        val reconnecting = CompletableDeferred<Unit>()
        fixture(ConnectionProtocol.MOSH, transports = transports, beforeDial = {
            if (transports.isNotEmpty()) {
                reconnecting.complete(Unit)
                awaitCancellation()
            }
        }) { controller, profile, _, _, _ ->
            val session = controller.connect(profile)
            controller.sessionHealth.first { it[session]?.companion == CompanionHealth.CONNECTED }
            transports.single().close()
            controller.sessionHealth.first { it[session]?.companion == CompanionHealth.LOST }
            val request = launch(Dispatchers.IO) { controller.resolveRemoteHome(session) }
            reconnecting.await()
            assertEquals(CompanionHealth.RECONNECTING, controller.sessionHealth.value[session]?.companion)
            request.cancelAndJoin()
            assertEquals(CompanionHealth.LOST, controller.sessionHealth.value[session]?.companion)
            assertEquals(TerminalSessionPhase.OPEN, controller.sessions.value.single().phase)
        }
    }

    @Test fun closingSshTerminalKeepsExistingTcpClientsAndStoppingReleasesTheCarrier() = fixture { controller, profile, echoPort, connections, vault ->
        val listen = java.net.ServerSocket(0).use { it.localPort }
        val rule = PortForwardRule("local", profile.id, PortForwardType.LOCAL, bindPort = listen,
            destinationHost = "127.0.0.1", destinationPort = echoPort)
        vault.upsertPortForward(rule)
        val sessionId = controller.connect(profile)
        controller.sessions.first { it.any { state -> state.id == sessionId && state.phase == TerminalSessionPhase.OPEN } }
        controller.startPortForward(sessionId, rule)
        active(controller, rule.id)
        Socket("127.0.0.1", listen).use { socket ->
            echo(socket, 41)
            controller.forwardingWork.first { it.awake }
            controller.close(sessionId)
            val session = controller.sessions.value.single()
            assertEquals(SessionKind.PORT_FORWARD, session.kind)
            assertEquals(PortForwardCarrier.DEDICATED, controller.portForwards.value.single().carrier)
            echo(socket, 42)
            assertEquals(1, connections.size)
        }
        controller.forwardingWork.first { !it.awake }
        controller.stopPortForward(sessionId, rule.id)
        controller.sessions.first { it.isEmpty() }
        assertEquals(PortForwardRuntimePhase.STOPPED, controller.portForwards.value.single().phase)
    }

    @Test fun sharedDedicatedCarrierRecoversWithStableRuleIdsAndWaitsForAuthorization() {
        val transports = java.util.Collections.synchronizedList(mutableListOf<Transport>())
        fixture(transports = transports) { controller, profile, echoPort, connections, vault ->
            val rules = PortForwardType.entries.map { type -> PortForwardRule("shared-${type.name}", profile.id, type,
                bindPort = if (type == PortForwardType.REMOTE) 22354 else java.net.ServerSocket(0).use { it.localPort },
                destinationHost = "127.0.0.1", destinationPort = echoPort) }
            rules.forEach { vault.upsertPortForward(it); controller.startPortForwardOnNewConnection(profile, it) }
            CiRegressionDiagnostics.phase("forward-initial")
            rules.forEachIndexed { index, rule ->
                CiRegressionDiagnostics.phase("forward-initial-active", index = index)
                active(controller, rule.id, "initial")
            }
            assertEquals(1, connections.size)
            rules.forEachIndexed { index, rule ->
                CiRegressionDiagnostics.phase("forward-initial-echo", index = index)
                client(rule, echoPort).use { echo(it, 54) }
            }
            val ids = controller.portForwards.value.map { it.runtimeId }.toSet()
            CiRegressionDiagnostics.phase("forward-disconnect-begin")
            // Lose the wire while its monitor is alive; wrapper close cancels that monitor itself.
            synchronized(transports) { transports.single() }.close()
            CiRegressionDiagnostics.phase("forward-authorization-await")
            val request = controller.forwardAuthorization.first { it.isNotEmpty() }.single()
            // Reach the held carrier lock with every retry worker, rather than
            // observing an idle gap while another worker is still in backoff.
            CiRegressionDiagnostics.phase("forward-all-authorization-waiters")
            controller.portForwards.first { states ->
                states.size == rules.size && states.all { it.phase == PortForwardRuntimePhase.WAITING_FOR_OPERATION }
            }
            CiRegressionDiagnostics.phase("forward-idle-await")
            assertFalse(controller.forwardingWork.first { !it.awake }.awake)
            assertEquals(1, connections.size)
            CiRegressionDiagnostics.phase("forward-authorization-approve")
            controller.respondToForwardAuthorization(request.id, true)
            CiRegressionDiagnostics.phase("forward-recovery")
            rules.forEachIndexed { index, rule ->
                CiRegressionDiagnostics.phase("forward-recovery-active", index = index)
                active(controller, rule.id, "recovery")
            }
            assertEquals(ids, controller.portForwards.value.map { it.runtimeId }.toSet())
            assertEquals(2, connections.size)
            rules.forEachIndexed { index, rule ->
                CiRegressionDiagnostics.phase("forward-recovery-echo", index = index)
                client(rule, echoPort).use { echo(it, 55) }
            }
            CiRegressionDiagnostics.phase("forward-stop-first")
            controller.stopPortForward("", rules.first().id)
            controller.portForwards.first { states -> states.first { it.rule.id == rules.first().id }.phase == PortForwardRuntimePhase.STOPPED }
            assertEquals(1, controller.sessions.value.size)
            CiRegressionDiagnostics.phase("forward-stop-all")
            controller.stopPortForwardsForProfile(profile.id)
            controller.sessions.first { it.isEmpty() }
            CiRegressionDiagnostics.phase("forward-stopped")
        }
    }

    @Test fun occupiedLocalAndProxyPortsFailWithoutRetrying() = fixture { controller, profile, echoPort, connections, vault ->
        java.net.ServerSocket(0).use { occupied ->
            for (type in listOf(PortForwardType.LOCAL, PortForwardType.DYNAMIC)) {
                val rule = PortForwardRule("occupied-${type.name}", profile.id, type, bindPort = occupied.localPort,
                    destinationHost = "127.0.0.1", destinationPort = echoPort)
                vault.upsertPortForward(rule)
                controller.startPortForwardOnNewConnection(profile, rule)
                controller.portForwards.first { states -> states.any { it.rule.id == rule.id && it.phase == PortForwardRuntimePhase.FAILED } }
                controller.sessions.first { it.isEmpty() }
            }
            assertFalse(controller.hasForwardIntents)
            assertEquals(2, connections.size)
        }
    }

    @Test fun deletingARemoteForwardOnASharedTerminalKeepsTheStopUnconfirmed() =
        fixture { controller, profile, echoPort, _, vault ->
            val rule = PortForwardRule("remote", profile.id, PortForwardType.REMOTE, bindPort = 22354,
                destinationHost = "127.0.0.1", destinationPort = echoPort)
            assertTrue(vault.upsertPortForward(rule).isSuccess)
            val sessionId = controller.connect(profile)
            controller.sessions.first { list -> list.any { it.id == sessionId && it.phase == TerminalSessionPhase.OPEN } }
            controller.startPortForward(sessionId, rule)
            assertEquals(PortForwardCarrier.SSH_SESSION, active(controller, rule.id).carrier)
            assertTrue(controller.removePortForward(rule.id).isSuccess)
            val stopped = controller.portForwards.first { it.single().phase == PortForwardRuntimePhase.STOPPED }.single()
            assertTrue(vault.snapshot.value.portForwards.isEmpty())
            assertEquals(PortForwardExitReason.OWNER_REMOVED, stopped.exitReason)
            assertTrue(stopped.awaitingRemoteStop(controller.sessions.value.single()))
            controller.close(sessionId)
            controller.sessions.first { it.isEmpty() }
            assertFalse(stopped.awaitingRemoteStop(controller.sessions.value.firstOrNull()))
        }

    @Test fun occupiedRemotePortDoesNotStopTheExistingListener() = fixture { controller, profile, echoPort, connections, vault ->
        val first = PortForwardRule("remote-first", profile.id, PortForwardType.REMOTE, bindPort = 22354,
            destinationHost = "127.0.0.1", destinationPort = echoPort)
        val duplicate = first.copy(id = "remote-occupied")
        for (rule in listOf(first, duplicate)) {
            vault.upsertPortForward(rule)
            controller.startPortForwardOnNewConnection(profile, rule)
            if (rule == first) active(controller, rule.id)
            else controller.portForwards.first { states -> states.any { it.rule.id == rule.id && it.phase == PortForwardRuntimePhase.FAILED } }
        }
        assertEquals(1, connections.size)
        client(first, echoPort).use { echo(it, 57) }
        controller.stopPortForwardsForProfile(profile.id)
        controller.sessions.first { it.isEmpty() }
    }

    @Test fun hostConfirmationWaitsWithoutCpuLeaseAndCanBeCancelled() = fixture(automaticTrust = false) { controller, profile, echoPort, _, vault ->
        val rule = PortForwardRule("confirm", profile.id, PortForwardType.LOCAL,
            bindPort = java.net.ServerSocket(0).use { it.localPort }, destinationHost = "127.0.0.1", destinationPort = echoPort)
        vault.upsertPortForward(rule)
        controller.startPortForwardOnNewConnection(profile, rule)
        val prompt = controller.prompts.first { it.any { it is SessionPrompt.HostKeyVerification } }.single()
        controller.portForwards.first { it.single().phase == PortForwardRuntimePhase.WAITING_FOR_OPERATION }
        assertFalse(controller.forwardingWork.first { !it.awake }.awake)
        controller.respondToPrompt(prompt.requestId, null)
        controller.portForwards.first { it.single().phase == PortForwardRuntimePhase.FAILED }
        controller.sessions.first { it.isEmpty() }
        controller.forwardingWork.first { !it.pending }
        assertFalse(controller.hasForwardIntents)
    }

    @Test fun realNetworkLossWaitsAndStoppedRulesDoNotReturn() = fixture { controller, profile, echoPort, connections, vault ->
        // This opt-in test is only run on an audited idle emulator with both networks enabled.
        assumeTrue(InstrumentationRegistry.getArguments().getString("deviceNetworkFixture") == "true")
        val rule = PortForwardRule("network", profile.id, PortForwardType.LOCAL,
            bindPort = java.net.ServerSocket(0).use { it.localPort }, destinationHost = "127.0.0.1", destinationPort = echoPort)
        vault.upsertPortForward(rule)
        try {
            shell("svc wifi disable"); shell("svc data disable")
            withTimeout(15_000) { controller.network.first { it.health == NetworkHealth.LOST } }
            controller.startPortForwardOnNewConnection(profile, rule)
            controller.portForwards.first { it.single().phase == PortForwardRuntimePhase.WAITING_FOR_NETWORK }
            assertFalse(controller.forwardingWork.first { !it.awake }.awake)
            assertEquals(0, connections.size)
            shell("svc data enable"); shell("svc wifi enable")
            active(controller, rule.id)
            client(rule, echoPort).use { echo(it, 71) }
            controller.stopPortForward("", rule.id)
            controller.sessions.first { it.isEmpty() }
            // Restoring cellular and Wi-Fi can replace the default network and
            // legitimately retry the first carrier. After stopping it, no phase
            // of the next offline start/cancel cycle may create another carrier.
            val connectionsAfterStop = connections.size
            shell("svc wifi disable"); shell("svc data disable")
            withTimeout(15_000) { controller.network.first { it.health == NetworkHealth.LOST } }
            controller.startPortForwardOnNewConnection(profile, rule)
            controller.portForwards.first { it.single().phase == PortForwardRuntimePhase.WAITING_FOR_NETWORK }
            controller.stopPortForward("", rule.id)
            controller.portForwards.first { it.single().phase == PortForwardRuntimePhase.STOPPED }
            assertEquals(connectionsAfterStop, connections.size)
            shell("svc data enable"); shell("svc wifi enable")
            withTimeout(15_000) { controller.network.first { it.health == NetworkHealth.AVAILABLE } }
            delay(1_500)
            assertEquals(connectionsAfterStop, connections.size)
            assertFalse(controller.hasForwardIntents)
        } finally { shell("svc data enable"); shell("svc wifi enable") }
    }

    @Test fun backgroundClientsAcquireRealCpuLeaseAndIdleDozeReleasesIt() = fixture { controller, profile, echoPort, _, vault ->
        assumeTrue(InstrumentationRegistry.getArguments().getString("deviceIdleFixture") == "true")
        assertEquals("ACTIVE", shell("dumpsys deviceidle get deep"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val platform = context.getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "MangoSSH:isolated-forward-test").apply { setReferenceCounted(false) }
        val lease = SessionWakeLock(platform::acquire, { if (platform.isHeld) platform.release() }, { throw AssertionError(it) })
        val appliedWork = MutableStateFlow<ForwardingWork?>(null)
        val observer = launch(Dispatchers.Main) { controller.forwardingWork.collect {
            lease.update(hasSessions = it.pending, foregroundOwned = true, uiForeground = false, activeForwards = it.awake)
            appliedWork.value = it
        } }
        // A StateFlow emission can wake the test before the main collector has
        // applied it. Check the real lock only after that update, on Main.
        suspend fun assertAppliedLease(awake: Boolean) = withContext(Dispatchers.Main) {
            withTimeout(15_000) {
                appliedWork.first { it != null && it.pending && it.awake == awake }
                assertEquals("WakeLock for applied forwarding work (awake=$awake)", awake, platform.isHeld)
            }
        }
        val rule = PortForwardRule("power", profile.id, PortForwardType.LOCAL,
            bindPort = java.net.ServerSocket(0).use { it.localPort }, destinationHost = "127.0.0.1", destinationPort = echoPort)
        vault.upsertPortForward(rule)
        try {
            controller.startPortForwardOnNewConnection(profile, rule)
            active(controller, rule.id)
            assertAppliedLease(awake = false)
            shell("input keyevent 223")
            client(rule, echoPort).use {
                echo(it, 81)
                assertAppliedLease(awake = true)
            }
            assertAppliedLease(awake = false)
            shell("dumpsys deviceidle force-idle")
            assertEquals("IDLE", shell("dumpsys deviceidle get deep"))
            withContext(Dispatchers.Main) { assertFalse(platform.isHeld) }
            shell("dumpsys deviceidle unforce"); shell("input keyevent 224")
            withTimeout(15_000) { controller.network.first { it.health == NetworkHealth.AVAILABLE } }
            client(rule, echoPort).use { echo(it, 82) }
        } finally {
            shell("dumpsys deviceidle unforce"); shell("input keyevent 224")
            observer.cancelAndJoin()
            withContext(Dispatchers.Main) { lease.close() }
        }
    }

    @Test fun moshBootstrapExecutesTheConfiguredCommand() =
        fixture(ConnectionProtocol.MOSH) { controller, profile, _, _, _ ->
            val sessionId = controller.connect(profile.copy(
                username = "fixture-custom-mosh",
                moshServerCommand = "authbind mosh-server new -p 123 -s -l LANG=en_US.UTF-8",
            ))
            val sessions = controller.sessions.first { states ->
                val session = states.firstOrNull { it.id == sessionId }
                session == null || session.phase == TerminalSessionPhase.OPEN
            }
            assertEquals(
                "The fixture accepts only the configured Mosh bootstrap command for this account",
                TerminalSessionPhase.OPEN,
                sessions.firstOrNull { it.id == sessionId }?.phase,
            )
        }

    @Test fun moshCompanionRecoveryAndTerminalDetachPreserveTheForwardOwner() = fixture(ConnectionProtocol.MOSH) { controller, profile, echoPort, connections, vault ->
        val listen = java.net.ServerSocket(0).use { it.localPort }
        val rule = PortForwardRule("mosh-local", profile.id, PortForwardType.LOCAL, bindPort = listen,
            destinationHost = "127.0.0.1", destinationPort = echoPort)
        vault.upsertPortForward(rule)
        val sessionId = controller.connect(profile)
        controller.sessions.first { it.any { state -> state.id == sessionId && state.phase == TerminalSessionPhase.OPEN } }
        controller.startPortForward(sessionId, rule)
        assertEquals(PortForwardCarrier.MOSH_COMPANION, active(controller, rule.id).carrier)
        connections.single().close()
        val request = controller.forwardAuthorization.first { it.isNotEmpty() }.single()
        assertEquals(ConnectionProtocol.MOSH, controller.sessions.value.single().protocol)
        assertEquals(TerminalSessionPhase.OPEN, controller.sessions.value.single().phase)
        controller.respondToForwardAuthorization(request.id, true)
        active(controller, rule.id)
        Socket("127.0.0.1", listen).use { socket ->
            echo(socket, 61)
            controller.close(sessionId)
            assertEquals(SessionKind.PORT_FORWARD, controller.sessions.value.single().kind)
            echo(socket, 62)
            assertEquals(2, connections.size)
        }
        controller.stopPortForward(sessionId, rule.id)
        controller.sessions.first { it.isEmpty() }
    }

    @Test fun manualMoshCompanionReconnectKeepsTheBootstrapAccountAfterAProfileEdit() =
        fixture(ConnectionProtocol.MOSH) { controller, profile, _, connections, vault ->
            val sessionId = controller.connect(profile)
            controller.sessionHealth.first { it[sessionId]?.companion == CompanionHealth.CONNECTED }
            // A file query opens the companion even if the saved profile points at a
            // different account. It must authenticate as the running Mosh session's user.
            assertEquals(VaultMutationResult.Success, vault.upsertProfile(profile.copy(
                username = "edited-account", legacySshAlgorithms = true,
            )))
            val bootstrapConnection = connections.single()
            bootstrapConnection.close()
            controller.resolveRemoteHome(sessionId)
            assertEquals(2, connections.size)
            assertEquals(profile.username, requireNotNull(connections.last().authenticatedIdentity).username)
            assertTrue(bootstrapConnection.authenticatedIdentity?.hostKey == connections.last().authenticatedIdentity?.hostKey)
        }
}
