package website.sung.mangossh.presentation

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import website.sung.mangossh.R
import website.sung.mangossh.data.vault.PortForwardRule
import website.sung.mangossh.data.vault.PortForwardType
import website.sung.mangossh.domain.AuthenticationMethod
import website.sung.mangossh.domain.ConnectionProfile
import website.sung.mangossh.domain.ConnectionProtocol
import website.sung.mangossh.domain.ConnectionRoute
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
        compose.onNodeWithTag("forward_host").performScrollTo().performClick()
        compose.onNodeWithTag("forward_host_search").performTextInput("HOST-42.SYNTHETIC.INVALID")
        compose.onNodeWithTag("forward_host_option_17").assertDoesNotExist()
        compose.onNodeWithTag("forward_host_option_42").assertTextContains("test@host-42.synthetic.invalid", substring = true)
            .performClick()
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
        compose.onNodeWithTag("forward_host").performScrollTo().performClick()
        compose.onNodeWithTag("forward_host_search").performTextInput("no-matching-synthetic-host")
        compose.onNodeWithText(context.getString(R.string.jump_no_matches)).assertIsDisplayed()
        compose.onAllNodesWithText(context.getString(R.string.common_cancel))[
            compose.onAllNodesWithText(context.getString(R.string.common_cancel)).fetchSemanticsNodes().lastIndex].performClick()
        compose.onNodeWithTag("forward_host_options").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.common_save)).performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(example.id, saved?.profileId) }
    }
}
