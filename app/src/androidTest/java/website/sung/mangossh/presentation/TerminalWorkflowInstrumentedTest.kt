package website.sung.mangossh.presentation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableSharedFlow
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.TerminalEmulatorFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import website.sung.mangossh.R
import website.sung.mangossh.domain.ConnectionProtocol
import website.sung.mangossh.domain.HostShortcutPreset
import website.sung.mangossh.domain.TerminalAppearance
import website.sung.mangossh.domain.TerminalBehavior
import website.sung.mangossh.domain.TerminalLocalAction
import website.sung.mangossh.domain.TerminalShortcutConfig
import website.sung.mangossh.session.ServerResourceState
import website.sung.mangossh.session.TerminalClipboardCopy
import website.sung.mangossh.session.TerminalSessionPhase
import website.sung.mangossh.session.TerminalSessionState

/** Exercises the production menu, local editor and measured toolbar without a network or vault. */
class TerminalWorkflowInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var terminal: TerminalEmulator
    private val sent = StringBuffer()
    private var behavior by mutableStateOf(TerminalBehavior())
    private var zoom by mutableStateOf<Int?>(null)
    private var expanded by mutableStateOf(false)
    private val selected = mutableListOf<String>()
    private var sessionPreset by mutableStateOf<HostShortcutPreset?>(null)

    @Test
    fun presetsApplyImmediatelyAndCanReturnToTheHostOrBypassIt() {
        mount(TerminalSessionPhase.OPEN, hostPreset = HostShortcutPreset.EDITOR)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val apply = compose.onNodeWithText(context.getString(R.string.session_preset_apply))
        val editor = compose.onNodeWithTag("terminal_shortcut_button_preset-ESCAPE")
        val shell = compose.onNodeWithTag("terminal_shortcut_button_preset-ctrl-R")
        editor.assertExists()
        menu("shortcut_preset")
        compose.onNodeWithTag("host-preset-HOST").assertIsSelected()
        compose.onNodeWithTag("host-preset-SHELL").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.common_cancel)).performClick()
        editor.assertExists()
        menu("shortcut_preset")
        compose.onNodeWithTag("host-preset-SHELL").performScrollTo().performClick()
        apply.performClick()
        shell.assertExists()
        menu("shortcut_preset")
        compose.onNodeWithTag("host-preset-GLOBAL").performScrollTo().performClick()
        apply.performClick()
        compose.runOnIdle { assertEquals(HostShortcutPreset.GLOBAL, sessionPreset) }
        shell.assertDoesNotExist()
        editor.assertDoesNotExist()
        menu("shortcut_preset")
        compose.onNodeWithTag("host-preset-HOST").performScrollTo().performClick()
        apply.performClick()
        editor.assertExists()
        compose.runOnIdle { assertEquals(null, sessionPreset); assertTrue(sent.isEmpty()) }
    }

    @Test
    fun temporaryConnectionsOfferTheGlobalLayoutAndBuiltInsWithoutAHostDefault() {
        mount(TerminalSessionPhase.OPEN)
        menu("shortcut_preset")
        compose.onNodeWithTag("host-preset-HOST").assertDoesNotExist()
        compose.onNodeWithTag("host-preset-GLOBAL").assertIsSelected()
        compose.onNodeWithTag("host-preset-EDITOR").performScrollTo().performClick()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNodeWithText(context.getString(R.string.session_preset_apply)).performClick()
        compose.onNodeWithTag("terminal_shortcut_button_preset-ESCAPE").assertExists()
    }

    @Test
    fun openingFindPreservesAnAlreadyWrappedLiveMatchThroughToolbarAndEditorResizes() {
        mount(phase = TerminalSessionPhase.OPEN)
        compose.waitUntil(5_000) { terminal.dimensions.widthPixels > 0 && terminal.dimensions.columns > 6 }
        val initial = terminal.dimensions
        val output = "x".repeat(initial.columns - 3) + "needle\r\nhttps://ready.test/"
        terminal.writeInput(output.encodeToByteArray())
        // The crossing line must be in a published frame before the real menu changes height.
        compose.waitUntil(5_000) { terminal.getUrls().isNotEmpty() }
        repeat(2) {
            menu("find")
            compose.waitUntil(5_000) { terminal.dimensions.rows != initial.rows }
            assertEquals(initial.columns, terminal.dimensions.columns)
            compose.onNodeWithTag("terminal_find_query").performTextReplacement("needle")
            expectCount(1, 1)
            compose.onNodeWithTag("terminal_find_close").performClick()
            compose.onNodeWithTag("terminal_shortcut_bar").assertExists()
        }
        compose.runOnIdle { assertTrue(sent.isEmpty()) }
    }

    @Test
    fun searchNavigatesHistoryWithoutSendingTextAndDoesNotRetainAClosedQuery() {
        mount(phase = TerminalSessionPhase.OPEN)
        terminal.writeInput(("needle\r\n" + "row\r\n".repeat(150) + "needle\r\n").encodeToByteArray())
        menu("find")
        compose.onNodeWithTag("terminal_find_query").assertIsFocused().performTextReplacement("needle")
        expectCount(2, 2)
        compose.onNodeWithTag("terminal_find_previous").performClick()
        expectCount(1, 2)
        compose.onNodeWithTag("terminal_find_next").performClick()
        expectCount(2, 2)
        compose.onNodeWithTag("terminal_find_bottom").performClick()
        compose.onNodeWithTag("terminal_find_query").assertDoesNotExist()
        menu("find")
        compose.onNodeWithTag("terminal_find_count").assertDoesNotExist()
        compose.onNodeWithTag("terminal_find_close").performClick()
        compose.runOnIdle { assertEquals("", sent.toString()) }
    }

    @Test
    fun visibleMenuOpensSearchWithoutRequiringAFullscreenGesture() {
        mount(phase = TerminalSessionPhase.OPEN)
        compose.onNodeWithTag("terminal_actions").assertIsDisplayed().performClick()
        compose.onNodeWithTag("terminal_menu_find").performScrollTo().performClick()
        compose.onNodeWithTag("terminal_find_query").assertIsFocused()
        compose.onNodeWithTag("terminal_find_close").performClick()
        compose.onNodeWithTag("terminal_actions").assertIsDisplayed()
        compose.runOnIdle { assertTrue(sent.isEmpty()) }
    }

    @Test
    fun unassignedChordsReachTheShellAndBoundChordsUseTheMostRecentTerminal() {
        mount(phase = TerminalSessionPhase.OPEN)
        chord(Key.F)
        compose.waitUntil(5_000) { sent.isNotEmpty() }
        compose.onNodeWithTag("terminal_find_query").assertDoesNotExist()
        menu("recent")
        compose.onNodeWithText("Earlier").performClick()
        compose.runOnIdle {
            assertEquals(listOf("older"), selected)
            sent.setLength(0)
            behavior = behavior.copy(
                localShortcuts = mapOf(TerminalLocalAction.SEARCH to 'F', TerminalLocalAction.RECENT to 'S'),
            )
        }
        chord(Key.S)
        compose.runOnIdle { assertEquals(listOf("older", "last"), selected) }
        chord(Key.F)
        compose.onNodeWithTag("terminal_find_query").assertIsFocused()
        compose.runOnIdle { assertEquals("", sent.toString()) }
    }

    @Test
    fun automaticRowsFollowRenderedCellHeightAndCanBeTemporarilyExpanded() {
        zoom = 30
        mount(phase = TerminalSessionPhase.CONNECTING, automatic = true)
        expectRows(1)
        menu("rows")
        expectRows(2)
        compose.runOnIdle { assertTrue(expanded) }
        menu("rows")
        expectRows(1)
        compose.runOnIdle { zoom = 6 }
        expectRows(2)
        compose.runOnIdle { zoom = 30 }
        expectRows(1)
    }

    private fun menu(item: String) {
        compose.onNodeWithTag("terminal_immersive_toggle").performTouchInput { longClick() }
        compose.onNodeWithTag("terminal_menu_" + item).performScrollTo().performClick()
    }

    private fun chord(key: Key) {
        val surface = compose.onNodeWithTag("terminal_surface")
        surface.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        surface.performKeyInput {
            keyDown(Key.CtrlLeft)
            keyDown(Key.ShiftLeft)
            pressKey(key)
            keyUp(Key.ShiftLeft)
            keyUp(Key.CtrlLeft)
        }
    }

    private fun expectCount(position: Int, count: Int) {
        val expected = InstrumentationRegistry.getInstrumentation().targetContext
            .getString(R.string.terminal_find_position, position, count)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(expected).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("terminal_find_count").assertTextEquals(expected)
    }

    private fun expectRows(rows: Int) {
        compose.waitForIdle()
        val bar = compose.onNodeWithTag("terminal_shortcut_bar").fetchSemanticsNode()
        assertEquals(bar.layoutInfo.density.expectedShortcutHeightPx(rows), bar.size.height)
    }

    private fun mount(phase: TerminalSessionPhase, automatic: Boolean = false, hostPreset: HostShortcutPreset? = null) {
        val current = TerminalSessionState(
            "current", "fixture", "Current", "example.invalid", ConnectionProtocol.SSH, phase,
        )
        val alternatives = listOf(current.copy(id = "last", title = "Last"), current.copy(id = "older", title = "Earlier"))
        compose.setContent {
            val emulator = remember {
                TerminalEmulatorFactory.create(onKeyboardInput = { sent.append(it.decodeToString()) })
                    .also { terminal = it }
            }
            DisposableEffect(emulator) { onDispose(emulator::close) }
            Box(if (automatic) Modifier.heightIn(max = 400.dp) else Modifier) {
                TerminalSessionScreen(
                    session = current,
                    terminalEmulator = emulator,
                    appearance = TerminalAppearance(),
                    behavior = behavior,
                    shortcutConfig = TerminalShortcutConfig.defaults().copy(autoCompact = automatic),
                    clipboardCopies = remember { MutableSharedFlow<TerminalClipboardCopy>() },
                    pasteGeneration = { 0L },
                    resourceState = ServerResourceState(),
                    onRequestResources = {},
                    onResourceMonitoringChange = {},
                    onOpenFileBrowser = {},
                    onRequestLeave = {},
                    sessionFontSizeSp = zoom,
                    onSessionFontSizeChange = { zoom = it },
                    recentSessions = alternatives,
                    onSwitchSession = { selected.add(it) },
                    expandedRows = expanded,
                    onExpandedRowsChange = { expanded = it },
                    hostPreset = hostPreset,
                    sessionPreset = sessionPreset,
                    onSessionPresetChange = { sessionPreset = it },
                )
            }
        }
        compose.waitForIdle()
    }
}
