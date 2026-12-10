package website.sung.mangossh.presentation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableSharedFlow
import org.connectbot.terminal.TerminalEmulatorFactory
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import website.sung.mangossh.domain.ConnectionProtocol
import website.sung.mangossh.domain.TerminalAppearance
import website.sung.mangossh.domain.TerminalBehavior
import website.sung.mangossh.domain.TerminalShortcutBarVisibility
import website.sung.mangossh.domain.TerminalShortcutConfig
import website.sung.mangossh.session.TerminalClipboardCopy
import website.sung.mangossh.session.TerminalSessionPhase
import website.sung.mangossh.session.TerminalSessionState
import org.connectbot.terminal.R as TerminalR

/**
 * Covers the terminal screen's chrome visibility controls: the immersive toggle, the title
 * bar's long-press menu, and the same two toggles reachable from the terminal's text-selection
 * overflow menu — the escape hatch that stays reachable even once the title bar itself is
 * hidden. Pointer-repeat and layout behavior of the shortcut bar itself is covered by
 * [TerminalShortcutBarInstrumentedTest].
 */
class TerminalSessionScreenChromeInstrumentedTest {
    @get:Rule val composeRule = createComposeRule()
    private var sessionFontSizeSp by mutableStateOf<Int?>(null)
    private var mounted by mutableStateOf(true)
    private var instanceKey by mutableIntStateOf(0)
    private var behaviorState by mutableStateOf(TerminalBehavior())
    private var hardwareKeyboardAttachedState by mutableStateOf(false)

    @Test
    fun closedTerminalDoesNotAddARecoveryBarAboveTheKeyboard() {
        mount(TerminalSessionPhase.CLOSED)
        composeRule.onNodeWithTag("terminal_reconnect").assertDoesNotExist()
        composeRule.onNodeWithTag("terminal_surface").assertExists()
    }

    @Test
    fun titleBarAndShortcutBarShowByDefault() {
        mount()
        composeRule.onNodeWithTag("terminal_title_bar").assertExists()
        composeRule.onNodeWithTag("terminal_shortcut_bar").assertExists()
    }

    @Test
    fun longPressMenuTogglesTheShortcutBarIndependentlyOfTheTitleBar() {
        mount()
        openChromeMenu()
        composeRule.onNodeWithTag("terminal_menu_toggle_shortcut_bar").performClick()

        composeRule.onNodeWithTag("terminal_shortcut_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("terminal_title_bar").assertExists()
    }

    @Test
    fun longPressMenuTogglesTheTitleBarAndItReappearsOnAFreshMount() {
        mount()
        openChromeMenu()
        composeRule.onNodeWithTag("terminal_menu_toggle_title_bar").performClick()
        composeRule.onNodeWithTag("terminal_title_bar").assertDoesNotExist()

        // The real app's escape hatch (leave the session in the background, then reopen it)
        // recomposes the whole screen from scratch; simulate that by remounting under a new
        // `key`, which resets every `rememberSaveable` slot including topBarVisible.
        composeRule.runOnIdle { mounted = false }
        composeRule.runOnIdle { instanceKey += 1; mounted = true }

        composeRule.onNodeWithTag("terminal_title_bar").assertExists()
    }

    @Test
    fun tappingImmersiveHidesBothBarsAndTheFloatingExitButtonRestoresThem() {
        mount()
        composeRule.onNodeWithTag("terminal_immersive_toggle").performClick()

        composeRule.onNodeWithTag("terminal_title_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("terminal_shortcut_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("terminal_immersive_exit").assertExists()

        composeRule.onNodeWithTag("terminal_immersive_exit").performClick()
        composeRule.onNodeWithTag("terminal_title_bar").assertExists()
        composeRule.onNodeWithTag("terminal_shortcut_bar").assertExists()
    }

    @Test
    fun resetZoomMenuItemReportsTheGlobalFontSize() {
        sessionFontSizeSp = 20
        mount()
        openChromeMenu()
        composeRule.onNodeWithTag("terminal_menu_reset_zoom").performClick()
        composeRule.runOnIdle {
            // The default TerminalAppearance() base size committed back by the menu item.
            assertEquals(TerminalAppearance.DEFAULT_FONT_SIZE_SP, sessionFontSizeSp)
        }
    }

    @Test
    fun selectionMenuRestoresTheTitleBarAfterItWasHiddenFromTheTopBarMenu() {
        mount()
        openChromeMenu()
        composeRule.onNodeWithTag("terminal_menu_toggle_title_bar").performClick()
        composeRule.onNodeWithTag("terminal_title_bar").assertDoesNotExist()

        // With the title bar (and its own long-press menu) gone, this is the only way back.
        openSelectionMenu()
        composeRule.onNodeWithTag("terminal_selection_menu_toggle_title_bar").performClick()

        composeRule.onNodeWithTag("terminal_title_bar").assertExists()
    }

    @Test
    fun selectionMenuTogglesTheShortcutBar() {
        mount()
        openSelectionMenu()
        composeRule.onNodeWithTag("terminal_selection_menu_toggle_shortcut_bar").performClick()

        composeRule.onNodeWithTag("terminal_shortcut_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("terminal_title_bar").assertExists()
    }

    @Test
    fun selectionMenuLeavesImmersiveModeWhenShowingABar() {
        mount()
        composeRule.onNodeWithTag("terminal_immersive_toggle").performClick()
        composeRule.onNodeWithTag("terminal_title_bar").assertDoesNotExist()

        openSelectionMenu()
        composeRule.onNodeWithTag("terminal_selection_menu_toggle_title_bar").performClick()

        composeRule.onNodeWithTag("terminal_title_bar").assertExists()
        composeRule.onNodeWithTag("terminal_immersive_exit").assertDoesNotExist()
    }

    @Test
    fun startsInImmersiveModeWhenConfiguredAndExitRestoresBothBars() {
        mount(behavior = TerminalBehavior(startInImmersiveMode = true))

        composeRule.onNodeWithTag("terminal_title_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("terminal_shortcut_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("terminal_immersive_exit").assertExists()

        composeRule.onNodeWithTag("terminal_immersive_exit").performClick()

        composeRule.onNodeWithTag("terminal_title_bar").assertExists()
        composeRule.onNodeWithTag("terminal_shortcut_bar").assertExists()
        composeRule.onNodeWithTag("terminal_immersive_exit").assertDoesNotExist()
    }

    @Test
    fun hidesShortcutBarByDefaultWhenConfiguredAndTopBarMenuRestoresIt() {
        mount(behavior = TerminalBehavior(shortcutBarVisibility = TerminalShortcutBarVisibility.HIDE))

        composeRule.onNodeWithTag("terminal_title_bar").assertExists()
        composeRule.onNodeWithTag("terminal_shortcut_bar").assertDoesNotExist()

        openChromeMenu()
        composeRule.onNodeWithTag("terminal_menu_toggle_shortcut_bar").performClick()

        composeRule.onNodeWithTag("terminal_shortcut_bar").assertExists()
    }

    @Test
    fun hidesShortcutBarWithPhysicalKeyboardAndSyncsWhenKeyboardChanges() {
        mount(
            behavior = TerminalBehavior(
                shortcutBarVisibility = TerminalShortcutBarVisibility.HIDE_WITH_PHYSICAL_KEYBOARD,
            ),
            hardwareKeyboardAttached = true,
        )

        composeRule.onNodeWithTag("terminal_title_bar").assertExists()
        composeRule.onNodeWithTag("terminal_shortcut_bar").assertDoesNotExist()

        composeRule.runOnIdle { hardwareKeyboardAttachedState = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("terminal_shortcut_bar").assertExists()

        composeRule.runOnIdle { hardwareKeyboardAttachedState = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("terminal_shortcut_bar").assertDoesNotExist()
    }

    @Test
    fun startingInImmersiveWithHiddenShortcutBarKeepsShortcutBarHiddenOnExit() {
        mount(
            behavior = TerminalBehavior(
                startInImmersiveMode = true,
                shortcutBarVisibility = TerminalShortcutBarVisibility.HIDE,
            ),
        )

        composeRule.onNodeWithTag("terminal_immersive_exit").assertExists()
        composeRule.onNodeWithTag("terminal_immersive_exit").performClick()

        composeRule.onNodeWithTag("terminal_title_bar").assertExists()
        composeRule.onNodeWithTag("terminal_shortcut_bar").assertDoesNotExist()
    }

    private fun openChromeMenu() {
        composeRule.onNodeWithTag("terminal_immersive_toggle").performTouchInput { longClick() }
    }

    private fun openSelectionMenu() {
        composeRule.onNodeWithTag("terminal_surface").performTouchInput { longClick() }
        composeRule.waitForIdle()
        val moreOptionsDescription = InstrumentationRegistry.getInstrumentation().targetContext
            .getString(TerminalR.string.terminal_selection_more_options_description)
        composeRule.onNodeWithContentDescription(moreOptionsDescription).performClick()
        composeRule.waitForIdle()
    }

    private fun mount(
        phase: TerminalSessionPhase = TerminalSessionPhase.CONNECTING,
        behavior: TerminalBehavior = TerminalBehavior(),
        hardwareKeyboardAttached: Boolean = false,
    ) {
        behaviorState = behavior
        hardwareKeyboardAttachedState = hardwareKeyboardAttached
        composeRule.setContent {
            if (mounted) {
                key(instanceKey) {
                    val emulator = remember(instanceKey) {
                        TerminalEmulatorFactory.create(
                            initialRows = 24,
                            initialCols = 80,
                            defaultForeground = Color.White,
                            defaultBackground = Color.Black,
                            onKeyboardInput = {},
                        )
                    }
                    TerminalSessionScreen(
                        session = TerminalSessionState(
                            id = "session-$instanceKey",
                            profileId = "profile-1",
                            title = "test-host",
                            endpoint = "test-host:22",
                            protocol = ConnectionProtocol.SSH,
                            // Kept off OPEN so the terminal never requests the real soft keyboard.
                            phase = phase,
                        ),
                        terminalEmulator = emulator,
                        appearance = TerminalAppearance(),
                        behavior = behaviorState,
                        shortcutConfig = TerminalShortcutConfig.defaults(),
                        clipboardCopies = remember(instanceKey) { MutableSharedFlow<TerminalClipboardCopy>() },
                        pasteGeneration = { 0L },
                        resourceState = website.sung.mangossh.session.ServerResourceState(),
                        onResourceMonitoringChange = {},
                        onRequestResources = {},
                        onOpenFileBrowser = {},
                        onRequestLeave = {},
                        sessionFontSizeSp = sessionFontSizeSp,
                        onSessionFontSizeChange = { sessionFontSizeSp = it },
                        hardwareKeyboardAttached = hardwareKeyboardAttachedState,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }
}
