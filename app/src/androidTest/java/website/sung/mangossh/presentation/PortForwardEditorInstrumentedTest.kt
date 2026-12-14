package website.sung.mangossh.presentation

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import website.sung.mangossh.R
import website.sung.mangossh.data.vault.PortForwardRule
import website.sung.mangossh.data.vault.PortForwardType
import website.sung.mangossh.domain.AuthenticationMethod
import website.sung.mangossh.domain.ConnectionProfile
import website.sung.mangossh.domain.ConnectionProtocol
import website.sung.mangossh.domain.ConnectionRoute
import website.sung.mangossh.session.PortForwardCarrier
import website.sung.mangossh.session.PortForwardRestart
import website.sung.mangossh.session.localClientAddress
import website.sung.mangossh.session.PortForwardRuntimePhase
import website.sung.mangossh.session.PortForwardRuntimeState
import website.sung.mangossh.session.PortForwardStopOutcome
import website.sung.mangossh.session.SessionRoute
import website.sung.mangossh.session.TerminalSessionPhase
import website.sung.mangossh.session.TerminalSessionState

/** Pure editor tests use synthetic endpoints and never touch the application's vault. */
class PortForwardEditorInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val example = ConnectionProfile(id = "synthetic", label = "Example",
        hostname = "synthetic.invalid", username = "test", authentication = AuthenticationMethod.AUTOMATIC)
    private fun show(initial: PortForwardRule? = null, hosts: List<ConnectionProfile> = listOf(example),
        onSave: (PortForwardRule, EditorSaveOperation) -> Unit = { _, _ -> }) {
        compose.setContent { MaterialTheme {
            PortForwardRuleDialog(initial, hosts, {}, onSave)
        } }
    }

    private fun showRunning(
        actual: PortForwardRule,
        saved: List<PortForwardRule>,
        hosts: List<ConnectionProfile> = listOf(example, example.copy(id = "other", label = "Other")),
        runtime: PortForwardRuntimeState = PortForwardRuntimeState(actual.id, "session", actual, PortForwardRuntimePhase.ACTIVE),
        sessions: () -> List<TerminalSessionState> = { emptyList() },
        restart: ((PortForwardRestart, EditorSaveOperation) -> Unit)? = null,
        copy: (PortForwardRuntimeState) -> Unit = {},
        stop: (String, String) -> Unit = { _, _ -> },
    ) {
        compose.setContent { MaterialTheme {
            PortForwardsScreen(
                hosts = hosts,
                rules = saved,
                activeForwards = listOf(runtime),
                sessions = sessions(),
                onSaveRule = { _, _ -> },
                onRemoveRule = {},
                onStartRule = { _, _ -> },
                onStartOnNewConnection = { _, _ -> },
                onSaveAndRestart = restart,
                onCopyAddress = copy,
                onStopRule = stop,
            )
        } }
    }

    private val session = TerminalSessionState("session", example.id, example.label, example.endpoint,
        ConnectionProtocol.SSH, TerminalSessionPhase.OPEN, username = example.username, route = SessionRoute(example.route))
    private val proxy = PortForwardRule("proxy", example.id, PortForwardType.DYNAMIC, bindPort = 1080)

    @Test fun changedHostShowsTheLiveServerAndTheSavedServerSeparately() {
        val changed = example.copy(label = "Replacement", username = "next", hostname = "new.invalid", port = 2222)
        showRunning(proxy, listOf(proxy), hosts = listOf(changed), sessions = { listOf(session) })
        val type = context.getString(R.string.port_forward_type_dynamic)
        val current = context.getString(R.string.port_forward_title, type, example.label)
        val saved = context.getString(R.string.port_forward_title, type, changed.label)
        compose.onNodeWithText(context.getString(R.string.port_forward_in_use, current)).assertExists()
        compose.onNodeWithText("test@synthetic.invalid", substring = true).assertExists()
        compose.onNodeWithText(context.getString(R.string.port_forward_saved_next_start, saved)).assertExists()
        compose.onNodeWithText("next@new.invalid:2222", substring = true).assertExists()
        compose.onNodeWithText(context.getString(R.string.port_forward_restart_notice)).assertExists()
    }

    @Test fun renamedHostKeepsItsConnectionTitleWithoutRequiringARestart() {
        showRunning(proxy, listOf(proxy), hosts = listOf(example.copy(label = "Renamed")), sessions = { listOf(session) })
        val type = context.getString(R.string.port_forward_type_dynamic)
        compose.onNodeWithText(context.getString(R.string.port_forward_title, type, example.label)).assertExists()
        compose.onNodeWithText("test@synthetic.invalid", substring = true).assertExists()
        compose.onNodeWithText(context.getString(R.string.port_forward_restart_notice)).assertDoesNotExist()
    }

    @Test fun routeChangeRequiresRestartEvenWithTheSameServerAndAccount() {
        val changed = example.copy(route = ConnectionRoute.TSNET)
        showRunning(proxy, listOf(proxy), hosts = listOf(changed), sessions = { listOf(session) })
        compose.onNodeWithText(context.getString(R.string.connection_route_direct), substring = true).assertExists()
        compose.onNodeWithText(context.getString(R.string.connection_route_embedded_tailscale), substring = true).assertExists()
        compose.onNodeWithText(context.getString(R.string.port_forward_restart_notice)).assertExists()
    }

    @Test fun deletedRemoteStopWarningLastsOnlyWhileTheOriginalSessionIsOpen() {
        val rule = PortForwardRule("rule", example.id, PortForwardType.REMOTE, "127.0.0.1", 1080, "localhost", 8080)
        val runtime = PortForwardRuntimeState(rule.id, session.id, rule, PortForwardRuntimePhase.STOPPED,
            stopOutcome = PortForwardStopOutcome.UNCONFIRMED)
        val sessions = mutableStateOf(listOf(session))
        showRunning(rule, emptyList(), runtime = runtime, sessions = { sessions.value })
        val warning = context.getString(R.string.port_forward_removed_unconfirmed)
        compose.onNodeWithText(warning).assertExists()
        compose.onNodeWithText("localhost:8080", substring = true).assertExists()
        compose.onNodeWithText(context.getString(R.string.common_start)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.common_stop)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.common_edit)).assertDoesNotExist()
        compose.runOnIdle { sessions.value = listOf(session.copy(id = "replacement")) }
        compose.onNodeWithText(warning).assertDoesNotExist()
        compose.onNodeWithText("localhost:8080", substring = true).assertDoesNotExist()
    }

    @Test fun savedEditShowsBothEndpointsAndWarnsBeforeRestart() {
        val actual = PortForwardRule("rule", example.id, PortForwardType.LOCAL, "127.0.0.1", 1080, "localhost", 8080)
        showRunning(actual, listOf(actual.copy(profileId = "other", destinationPort = 9090)))
        val type = context.getString(R.string.port_forward_type_local)
        val current = context.getString(R.string.port_forward_title, type, example.label)
        val saved = context.getString(R.string.port_forward_title, type, "Other")
        compose.onNodeWithText(context.getString(R.string.port_forward_in_use, current)).assertExists()
        compose.onNodeWithText("localhost:8080", substring = true).assertExists()
        compose.onNodeWithText(context.getString(R.string.port_forward_saved_next_start, saved)).assertExists()
        compose.onNodeWithText("localhost:9090", substring = true).assertExists()
        compose.onNodeWithText(context.getString(R.string.port_forward_restart_notice)).assertExists()
        compose.onNodeWithText(context.getString(R.string.common_edit)).performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.port_forward_save_hint)).assertExists()
    }

    @Test fun missingRuleStillExposesTheActualListenerAndItsStopAction() {
        val actual = PortForwardRule("rule", example.id, PortForwardType.DYNAMIC, "127.0.0.1", 1080)
        var stopped: Pair<String, String>? = null
        showRunning(actual, emptyList()) { session, id -> stopped = session to id }
        compose.onNodeWithText(context.getString(R.string.port_forward_missing_rule)).assertExists()
        compose.onNodeWithText("127.0.0.1:1080", substring = true).assertExists()
        compose.onNodeWithText(context.getString(R.string.common_edit)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.common_stop)).performScrollTo().performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals("session" to actual.id, stopped) }
    }

    @Test fun copyUsesRunningBindingEvenAfterSavingADifferentType() {
        val live = PortForwardRuntimeState(proxy.id, session.id, proxy, PortForwardRuntimePhase.ACTIVE,
            boundAddress = "[::1]:4567", carrier = PortForwardCarrier.SSH_SESSION, listenerGeneration = 3)
        val saved = proxy.copy(type = PortForwardType.REMOTE, bindPort = 9000, destinationHost = "localhost", destinationPort = 80)
        var copied: String? = null
        showRunning(proxy, listOf(saved), runtime = live, sessions = { listOf(session) }, copy = { copied = it.localClientAddress() })
        compose.onNodeWithText(context.getString(R.string.port_forward_bound, live.boundAddress), substring = true).assertExists()
        compose.onNodeWithText(context.getString(R.string.port_forward_carrier_ssh), substring = true).assertExists()
        compose.onNodeWithContentDescription(context.getString(R.string.forward_copy_address)).performScrollTo().performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals("[::1]:4567", copied) }
    }

    @Test fun phoneKeepsActionsTogetherAndCopiesTheLocalAddressBesideTheWildcardBinding() {
        val rule = proxy.copy(bindHost = "0.0.0.0")
        val live = PortForwardRuntimeState(rule.id, session.id, rule, PortForwardRuntimePhase.ACTIVE,
            boundAddress = "0.0.0.0:1080", carrier = PortForwardCarrier.SSH_SESSION)
        val forwards = mutableStateOf(listOf(live))
        var copied: String? = null
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(360.dp, 720.dp)) then
                DeviceConfigurationOverride.FontScale(1f)) {
                MaterialTheme {
                    PortForwardsScreen(
                        hosts = listOf(example), rules = listOf(rule), activeForwards = forwards.value,
                        sessions = listOf(session), onSaveRule = { _, _ -> }, onRemoveRule = {},
                        onStartRule = { _, _ -> }, onStartOnNewConnection = { _, _ -> }, onStopRule = { _, _ -> },
                        onCopyAddress = { copied = it.localClientAddress() },
                    )
                }
            }
        }
        fun assertSingleRow(primary: Int) {
            val actions = listOf(primary, R.string.common_edit, R.string.common_remove)
                .map { compose.onNodeWithText(context.getString(it)) }
            actions.last().performScrollTo()
            assertEquals(1, actions.map { it.assertIsDisplayed().getUnclippedBoundsInRoot().top }.distinct().size)
        }
        assertSingleRow(R.string.common_stop)
        val label = context.getString(R.string.forward_copy_address)
        compose.onNodeWithText(label).assertDoesNotExist()
        val copy = compose.onNodeWithContentDescription(label).performScrollTo().assertHasClickAction()
        val icon = copy.getUnclippedBoundsInRoot()
        val binding = compose.onNodeWithText(context.getString(R.string.port_forward_bound, live.boundAddress))
            .getUnclippedBoundsInRoot()
        assertTrue(binding.right <= icon.left && binding.top < icon.bottom && binding.bottom > icon.top)
        copy.performClick()
        compose.runOnIdle {
            assertEquals("127.0.0.1:1080", copied)
            forwards.value = emptyList()
        }
        copy.assertDoesNotExist()
        assertSingleRow(R.string.common_start)
    }

    @Test fun remoteListenerHasNoLocalCopyAction() {
        val remote = proxy.copy(type = PortForwardType.REMOTE, destinationHost = "localhost", destinationPort = 80)
        val runtime = PortForwardRuntimeState(remote.id, session.id, remote, PortForwardRuntimePhase.ACTIVE,
            boundAddress = "127.0.0.1:1080", carrier = PortForwardCarrier.MOSH_COMPANION)
        showRunning(remote, listOf(remote), runtime = runtime)
        compose.onNodeWithText(context.getString(R.string.port_forward_carrier_mosh), substring = true).assertExists()
        compose.onNodeWithContentDescription(context.getString(R.string.forward_copy_address)).assertDoesNotExist()
    }

    @Test fun backoffShowsTheScheduledTimeAndCancelsTheRightRule() {
        val at = 1_800_000_012_000L
        val runtime = PortForwardRuntimeState(proxy.id, session.id, proxy, PortForwardRuntimePhase.RECONNECTING,
            carrier = PortForwardCarrier.DEDICATED, recovering = true, nextRetryEpochMillis = at)
        var stopped: Pair<String, String>? = null
        showRunning(proxy, listOf(proxy), runtime = runtime) { carrier, rule -> stopped = carrier to rule }
        val displayed = java.text.DateFormat.getTimeInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(at))
        compose.onNodeWithText(context.getString(R.string.forward_next_retry, displayed)).assertExists()
        compose.onNodeWithText(context.getString(R.string.ui_own_connection), substring = true).assertExists()
        compose.onNodeWithContentDescription(context.getString(R.string.forward_copy_address)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.forward_cancel_retry)).performScrollTo().performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(session.id to proxy.id, stopped) }
    }

    // Typing resizes the rule editor. A nested dialog can also hand focus back to
    // the editor before the keyboard has reached its final position.
    private fun awaitEditorWindow() {
        val save = compose.onNodeWithText(context.getString(R.string.common_save))
        compose.awaitDialogWindow(save)
        save.assertIsDisplayed()
    }

    private fun respondToRestart(approve: Boolean) {
        val restart = compose.onNodeWithTag("forward_save_restart")
        compose.awaitDialogWindow(restart)
        restart.assertIsEnabled().assertIsDisplayed().performTouchInput { click() }
        val action = compose.onNodeWithTag(if (approve) "forward_confirm_restart" else "forward_cancel_restart")
        compose.awaitDialogWindow(action)
        compose.onNodeWithText(context.getString(R.string.forward_restart_warning)).assertExists()
        action.assertIsEnabled().assertIsDisplayed().performTouchInput { click() }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("forward_confirm_restart").fetchSemanticsNodes().isEmpty() }
    }

    private fun searchHosts(query: String) {
        awaitEditorWindow()
        compose.onNodeWithTag("forward_host").performScrollTo().assertIsDisplayed().performTouchInput { click() }
        val search = compose.onNodeWithTag("forward_host_search")
        compose.awaitDialogWindow(search)
        search.performTextInput(query)
        compose.awaitDialogWindow(search)
    }

    @Test fun restartNeedsConsentAndAFailedWriteKeepsTheDraftForRetry() {
        val runtime = PortForwardRuntimeState(proxy.id, session.id, proxy, PortForwardRuntimePhase.ACTIVE, listenerGeneration = 7)
        val submitted = mutableListOf<PortForwardRestart>()
        showRunning(proxy, listOf(proxy), runtime = runtime, restart = { request, operation ->
            org.junit.Assert.assertTrue(operation.begin())
            submitted += request
            operation.finish(if (submitted.size == 1) uiText(R.string.vault_write_failed) else null)
        })
        compose.onNodeWithText(context.getString(R.string.common_edit)).performScrollTo().performClick()
        compose.onNodeWithTag("forward_bind_address").performScrollTo().performTextReplacement("127.0.0.2")
        respondToRestart(approve = false)
        compose.runOnIdle { org.junit.Assert.assertTrue(submitted.isEmpty()) }
        respondToRestart(approve = true)
        compose.onNodeWithText(context.getString(R.string.vault_write_failed)).assertExists()
        compose.onNodeWithTag("forward_bind_address").performScrollTo().assertTextContains("127.0.0.2")
        compose.runOnIdle {
            val request = submitted.single()
            org.junit.Assert.assertEquals(proxy, request.saved)
            org.junit.Assert.assertEquals(runtime, request.listener)
            org.junit.Assert.assertEquals(proxy.copy(bindHost = "127.0.0.2"), request.replacement)
            org.junit.Assert.assertEquals(example, request.target)
        }
        respondToRestart(approve = true)
        compose.onNodeWithTag("forward_bind_address").assertDoesNotExist()
        compose.runOnIdle { org.junit.Assert.assertEquals(2, submitted.size) }
    }

    @Test fun newRulesPrefillLoopbackAndExplainAllThreeDirections() {
        show()
        compose.onNodeWithTag("forward_bind_address").performScrollTo().assertTextContains("127.0.0.1")
        compose.onNodeWithTag("forward_destination_address").performScrollTo().assertTextContains("127.0.0.1")
        compose.onNodeWithText(context.getString(R.string.port_forward_local_summary)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("forward_type_REMOTE").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.port_forward_remote_summary)).assertExists()
        compose.onNodeWithTag("forward_type_DYNAMIC").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.port_forward_dynamic_summary)).assertExists()
        compose.onNodeWithTag("forward_destination_address").assertDoesNotExist()
    }

    @Test fun switchingTypesAndEditingRetainsEnteredAddresses() {
        show(PortForwardRule("rule", "synthetic", PortForwardType.LOCAL, "127.0.0.2", 1080, "localhost", 8080))
        compose.onNodeWithTag("forward_bind_address").performScrollTo().assertTextContains("127.0.0.2")
        compose.onNodeWithTag("forward_destination_address").performScrollTo().assertTextContains("localhost")
            .performTextReplacement("127.0.0.3")
        awaitEditorWindow()
        compose.onNodeWithTag("forward_type_DYNAMIC").performScrollTo().performClick()
        compose.onNodeWithTag("forward_type_REMOTE").performScrollTo().performClick()
        compose.onNodeWithTag("forward_destination_address").performScrollTo().assertTextContains("127.0.0.3")
        compose.onNodeWithTag("forward_bind_address").performScrollTo().assertTextContains("127.0.0.2")
    }

    @Test fun manyHostsStayCollapsedAndSearchSelectsTheCorrectDuplicateName() {
        val hosts = (0..49).map { example.copy(id = "host-$it", label = "Example", hostname = "host-$it.synthetic.invalid") }
        var saved: PortForwardRule? = null
        show(PortForwardRule("rule", "host-17", PortForwardType.LOCAL, "127.0.0.2", 1080, "localhost", 8080), hosts) { rule, _ -> saved = rule }
        compose.onNodeWithTag("forward_host").performScrollTo().assertTextContains("Example")
        compose.onNodeWithTag("forward_host_options").assertDoesNotExist()
        compose.onNodeWithTag("forward_host_option_0").assertDoesNotExist()
        compose.onNodeWithTag("forward_bind_address").performScrollTo().performTextReplacement("127.0.0.3")
        searchHosts("HOST-42.SYNTHETIC.INVALID")
        compose.onNodeWithTag("forward_host_option_17").assertDoesNotExist()
        val match = compose.onNodeWithTag("forward_host_option_42")
        match.assertTextContains("test@host-42.synthetic.invalid", substring = true).performScrollTo()
        compose.awaitDialogWindow(match)
        match.assertIsDisplayed().performTouchInput { click() }
        awaitEditorWindow()
        compose.onNodeWithTag("forward_host_options").assertDoesNotExist()
        compose.onNodeWithTag("forward_bind_address").performScrollTo().assertTextContains("127.0.0.3")
        compose.onNodeWithText(context.getString(R.string.common_save)).performClick()
        compose.runOnIdle {
            org.junit.Assert.assertEquals("host-42", saved?.profileId)
            org.junit.Assert.assertEquals("127.0.0.3", saved?.bindHost)
        }
    }

    @Test fun cancellingAHostSearchPreservesTheEditedRuleHost() {
        var saved: PortForwardRule? = null
        show(PortForwardRule("rule", example.id, PortForwardType.LOCAL, "127.0.0.2", 1080, "localhost", 8080),
            listOf(example, example.copy(id = "other", label = "Other"))) { rule, _ -> saved = rule }
        searchHosts("no-matching-synthetic-host")
        compose.onNodeWithText(context.getString(R.string.jump_no_matches)).assertIsDisplayed()
        val cancel = compose.onAllNodesWithText(context.getString(R.string.common_cancel)).onLast()
        compose.awaitDialogWindow(cancel)
        cancel.assertIsDisplayed().performTouchInput { click() }
        awaitEditorWindow()
        compose.onNodeWithTag("forward_host_options").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.common_save)).performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(example.id, saved?.profileId) }
    }
}
