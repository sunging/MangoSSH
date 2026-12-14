package website.sung.mangossh.presentation

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent as AndroidKeyEvent
import android.view.MotionEvent
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableSharedFlow
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.TerminalEmulatorFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import website.sung.mangossh.data.vault.CommandSnippet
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
 * Covers terminal chrome, zoom and manual snippet insertion. The text-selection overflow
 * keeps menu actions accessible even when the title bar is hidden.
 * Pointer-repeat and layout behavior of the shortcut bar itself is covered by
 * [TerminalShortcutBarInstrumentedTest].
 */
class TerminalSessionScreenChromeInstrumentedTest {
    @get:Rule val composeRule = createComposeRule()
    private var sessionFontSizeSp by mutableStateOf<Int?>(null)
    private var baseFontSizeSp by mutableIntStateOf(TerminalAppearance.DEFAULT_FONT_SIZE_SP)
    private var phaseState by mutableStateOf(TerminalSessionPhase.CONNECTING)
    private var generation by mutableLongStateOf(0L)
    @Volatile private var columns = 0
    private val sent = StringBuffer()
    private lateinit var terminal: TerminalEmulator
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
    fun snippetsPrecedeWorkspacesAndDiagnosticsEvenWhenEmpty() {
        mount(TerminalSessionPhase.OPEN)
        composeRule.onNodeWithTag("terminal_actions").performClick()
        fun top(tag: String) = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top
        val workspaces = top("terminal_menu_workspaces")
        assertTrue(top("terminal_menu_snippets") < workspaces)
        assertTrue(workspaces < top("terminal_menu_diagnostics"))
        composeRule.onNodeWithTag("terminal_menu_snippets").performClick()
        composeRule.onNodeWithTag("terminal_snippet_empty").assertExists()
        composeRule.onNodeWithTag("terminal_snippet_insert").assertIsNotEnabled()
    }

    @Test
    fun changingSelectionInsertsOnlyTheLastSingleLine() {
        val first = CommandSnippet("one", "Example", "first\nsecond")
        val last = CommandSnippet("two", "Other", "  echo ok  ", appendNewline = true)
        mount(TerminalSessionPhase.OPEN, snippets = listOf(first, last))
        composeRule.onNodeWithTag("terminal_actions").performClick()
        composeRule.onNodeWithTag("terminal_menu_snippets").performClick()
        composeRule.onNodeWithTag("terminal_snippet_item_0").performClick()
        composeRule.onNodeWithTag("terminal_snippet_item_1").performClick()
        composeRule.onNodeWithTag("terminal_snippet_warning").assertDoesNotExist()
        composeRule.onNodeWithTag("terminal_snippet_preview").assertTextEquals(last.script)
        composeRule.onNodeWithTag("terminal_snippet_insert").performClick()
        assertTerminalOutput(last.script)
    }

    @Test
    fun insertPastesOnlyThePreviewedScriptWithoutAnExtraNewline() {
        val snippet = CommandSnippet("one", "Example", "first\nsecond", appendNewline = true)
        val others = List(6) { CommandSnippet("other-$it", "Other $it", "other") }
        mount(TerminalSessionPhase.OPEN, snippets = listOf(snippet) + others)
        terminal.writeInput("\u001b[?2004h".encodeToByteArray())
        openChromeMenu()
        composeRule.onNodeWithTag("terminal_menu_snippets").performClick()
        composeRule.onNodeWithTag("terminal_snippet_picker").assertExists()
        composeRule.onNodeWithTag("terminal_snippet_insert").assertIsNotEnabled()
        composeRule.onNodeWithTag("terminal_snippet_item_0").performClick()
        composeRule.onNodeWithTag("terminal_snippet_preview").assertIsDisplayed().assertTextEquals(snippet.script)
        composeRule.onNodeWithTag("terminal_snippet_warning").assertIsDisplayed()
        assertEquals("", sent.toString())

        composeRule.onNodeWithTag("terminal_snippet_insert").assertIsEnabled().performClick()
        composeRule.onNodeWithTag("terminal_snippet_picker").assertDoesNotExist()
        assertTerminalOutput("\u001b[200~${snippet.script}\u001b[201~")
    }

    @Test
    fun selectionMenuBlocksUnsafeSnippetsAndCancelsATrailingNewlinePreview() {
        val blocked = CommandSnippet("one", "Control", "text\u001b[201~")
        val trailing = CommandSnippet("two", "Trailing", "last\n")
        mount(TerminalSessionPhase.OPEN, snippets = listOf(blocked, trailing))
        composeRule.onNodeWithTag("terminal_immersive_toggle").performClick()
        openSelectionMenu()
        composeRule.onNodeWithTag("terminal_selection_menu_snippets").performClick()
        composeRule.onNodeWithTag("terminal_snippet_item_0").performClick()
        composeRule.onNodeWithTag("terminal_snippet_blocked").assertExists()
        composeRule.onNodeWithTag("terminal_snippet_insert").assertIsNotEnabled()
        composeRule.onNodeWithTag("terminal_snippet_item_1").performClick()
        composeRule.onNodeWithTag("terminal_snippet_warning").assertExists()
        composeRule.onNodeWithTag("terminal_snippet_insert").assertIsEnabled()
        composeRule.onNodeWithTag("terminal_snippet_cancel").performClick()
        composeRule.onNodeWithTag("terminal_snippet_picker").assertDoesNotExist()
        assertTerminalOutput("")
    }

    @Test
    fun generationChangeAndDisconnectEachDismissTheSnippetPicker() {
        mount(TerminalSessionPhase.OPEN, snippets = listOf(CommandSnippet("one", "Example", "first")))
        fun preview() {
            openChromeMenu()
            composeRule.onNodeWithTag("terminal_menu_snippets").performClick()
            composeRule.onNodeWithTag("terminal_snippet_item_0").performClick()
            composeRule.onNodeWithTag("terminal_snippet_insert").assertIsEnabled()
            composeRule.onNodeWithTag("terminal_snippet_warning").assertDoesNotExist()
        }
        preview()
        composeRule.runOnIdle { generation++ }
        composeRule.onNodeWithTag("terminal_snippet_picker").assertDoesNotExist()
        preview()
        composeRule.runOnIdle { phaseState = TerminalSessionPhase.CLOSED }
        composeRule.onNodeWithTag("terminal_snippet_picker").assertDoesNotExist()
        openChromeMenu()
        composeRule.onNodeWithTag("terminal_menu_diagnostics").assertExists()
        composeRule.onNodeWithTag("terminal_menu_snippets").assertDoesNotExist()
        assertTerminalOutput("")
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

    @Test
    fun ctrlAltZoomShortcutsAdjustAndResetSessionFontSize() {
        mount()
        val target = composeRule.onNodeWithTag("terminal_session_screen")
        target.assertIsFocused()

        target.performKeyInput {
            keyDown(Key.CtrlLeft)
            keyDown(Key.AltLeft)
            pressKey(Key.Equals)
            keyUp(Key.AltLeft)
            keyUp(Key.CtrlLeft)
        }
        composeRule.runOnIdle {
            assertEquals(TerminalAppearance.DEFAULT_FONT_SIZE_SP + 1, sessionFontSizeSp)
        }

        target.performKeyInput {
            keyDown(Key.CtrlLeft)
            keyDown(Key.AltLeft)
            pressKey(Key.Minus)
            keyUp(Key.AltLeft)
            keyUp(Key.CtrlLeft)
        }
        composeRule.runOnIdle {
            assertEquals(TerminalAppearance.DEFAULT_FONT_SIZE_SP, sessionFontSizeSp)
        }

        composeRule.runOnIdle { sessionFontSizeSp = 20 }
        composeRule.waitForIdle()
        target.performKeyInput {
            keyDown(Key.CtrlLeft)
            keyDown(Key.AltLeft)
            pressKey(Key.Zero)
            keyUp(Key.AltLeft)
            keyUp(Key.CtrlLeft)
        }
        composeRule.runOnIdle {
            assertEquals(TerminalAppearance.DEFAULT_FONT_SIZE_SP, sessionFontSizeSp)
        }
    }

    @Test
    fun openTerminalConsumesZoomChordsAndForwardsOrdinaryInput() {
        mount(TerminalSessionPhase.OPEN, TerminalBehavior(volumeKeysAdjustFontSize = true))
        val target = composeRule.onNodeWithTag("terminal_surface")
        target.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        target.performKeyInput {
            keyDown(Key.CtrlLeft)
            keyDown(Key.AltLeft)
            keyDown(Key.ShiftLeft)
            pressKey(Key.Equals)
            keyUp(Key.ShiftLeft)
            keyUp(Key.AltLeft)
            keyUp(Key.CtrlLeft)
            pressKey(Key.VolumeUp)
            pressKey(Key.A)
        }
        composeRule.waitUntil(5_000) { sent.isNotEmpty() }
        composeRule.runOnIdle {
            assertEquals("a", sent.toString())
            assertEquals(TerminalAppearance.DEFAULT_FONT_SIZE_SP + 2, sessionFontSizeSp)
        }
    }

    @Test
    fun clearingOverrideAfterDisconnectRestoresTheRenderedGridBeforeZooming() {
        mount(TerminalSessionPhase.OPEN, TerminalBehavior(volumeKeysAdjustFontSize = true))
        composeRule.waitUntil(5_000) { columns > 0 }
        val baseColumns = columns
        composeRule.runOnIdle { sessionFontSizeSp = 20 }
        composeRule.waitUntil(5_000) { columns < baseColumns }
        val zoomedColumns = columns

        // Keep the same emulator and screen, as when a failed connection retains output.
        composeRule.runOnIdle { phaseState = TerminalSessionPhase.CLOSED }
        composeRule.runOnIdle { sessionFontSizeSp = null }
        composeRule.waitUntil(5_000) { columns == baseColumns }
        val target = composeRule.onNodeWithTag("terminal_session_screen")
        target.assertIsFocused()
        target.performKeyInput { pressKey(Key.VolumeUp) }
        composeRule.waitUntil(5_000) { columns in (zoomedColumns + 1) until baseColumns }
        composeRule.runOnIdle {
            assertEquals(TerminalAppearance.DEFAULT_FONT_SIZE_SP + 1, sessionFontSizeSp)
        }
    }

    @Test
    fun volumeKeysZoomOnlyWhenEnabled() {
        mount(behavior = TerminalBehavior(volumeKeysAdjustFontSize = false))
        val target = composeRule.onNodeWithTag("terminal_session_screen")
        target.assertIsFocused()

        target.performKeyInput { pressKey(Key.VolumeUp) }
        composeRule.runOnIdle {
            assertNull(sessionFontSizeSp)
            behaviorState = TerminalBehavior(volumeKeysAdjustFontSize = true)
        }
        composeRule.waitForIdle()

        target.performKeyInput { pressKey(Key.VolumeUp) }
        composeRule.runOnIdle {
            assertEquals(TerminalAppearance.DEFAULT_FONT_SIZE_SP + 1, sessionFontSizeSp)
        }

        target.performKeyInput { pressKey(Key.VolumeDown) }
        composeRule.runOnIdle {
            assertEquals(TerminalAppearance.DEFAULT_FONT_SIZE_SP, sessionFontSizeSp)
        }
    }

    private val ctrlMeta = AndroidKeyEvent.META_CTRL_ON or AndroidKeyEvent.META_CTRL_LEFT_ON

    private fun dispatchMouseWheel(vScroll: Float, metaState: Int = 0) {
        val terminalNode = composeRule.onNodeWithTag("terminal_surface").fetchSemanticsNode()
        val rootView = (terminalNode.root as ViewRootForTest).view
        val center = terminalNode.boundsInRoot.center
        composeRule.runOnIdle {
            val now = SystemClock.uptimeMillis()
            val props = arrayOf(
                MotionEvent.PointerProperties().apply {
                    id = 0
                    toolType = MotionEvent.TOOL_TYPE_MOUSE
                },
            )
            val coords = arrayOf(
                MotionEvent.PointerCoords().apply {
                    x = center.x
                    y = center.y
                    setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll)
                },
            )
            val event = MotionEvent.obtain(
                now,
                now,
                MotionEvent.ACTION_SCROLL,
                1,
                props,
                coords,
                metaState,
                0,
                1f,
                1f,
                0,
                0,
                InputDevice.SOURCE_MOUSE,
                0,
            )
            try {
                rootView.dispatchGenericMotionEvent(event)
            } finally {
                event.recycle()
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun wheelFollowsLiveBaseSizeAndKeyboardZoomOnTheSameScreen() {
        mount(behavior = TerminalBehavior(volumeKeysAdjustFontSize = true))
        dispatchMouseWheel(1f, ctrlMeta)
        composeRule.runOnIdle {
            assertEquals(TerminalAppearance.DEFAULT_FONT_SIZE_SP + 1, sessionFontSizeSp)
            baseFontSizeSp = 18
            sessionFontSizeSp = null
        }
        dispatchMouseWheel(1f, ctrlMeta)
        composeRule.runOnIdle { assertEquals(19, sessionFontSizeSp) }
        composeRule.onNodeWithTag("terminal_session_screen").performKeyInput { pressKey(Key.VolumeUp) }
        composeRule.runOnIdle { assertEquals(20, sessionFontSizeSp) }
        dispatchMouseWheel(1f, ctrlMeta)
        composeRule.runOnIdle { assertEquals(21, sessionFontSizeSp) }
    }

    @Test
    fun ctrlMouseWheelAdjustsSessionFontSizeAndIgnoresUnmodifiedScroll() {
        mount()
        val ctrlAltMeta = ctrlMeta or AndroidKeyEvent.META_ALT_ON or AndroidKeyEvent.META_ALT_LEFT_ON

        // Plain wheel and Ctrl+Alt+wheel must not zoom.
        dispatchMouseWheel(vScroll = 1f, metaState = 0)
        composeRule.runOnIdle { assertNull(sessionFontSizeSp) }

        dispatchMouseWheel(vScroll = 1f, metaState = ctrlAltMeta)
        composeRule.runOnIdle { assertNull(sessionFontSizeSp) }

        // Positive Android AXIS_VSCROLL = wheel up = zoom in.
        dispatchMouseWheel(vScroll = 1f, metaState = ctrlMeta)
        composeRule.runOnIdle {
            assertEquals(TerminalAppearance.DEFAULT_FONT_SIZE_SP + 1, sessionFontSizeSp)
        }

        // Fractional wheel ticks accumulate across events.
        dispatchMouseWheel(vScroll = 0.5f, metaState = ctrlMeta)
        composeRule.runOnIdle {
            assertEquals(TerminalAppearance.DEFAULT_FONT_SIZE_SP + 1, sessionFontSizeSp)
        }
        dispatchMouseWheel(vScroll = 0.5f, metaState = ctrlMeta)
        composeRule.runOnIdle {
            assertEquals(TerminalAppearance.DEFAULT_FONT_SIZE_SP + 2, sessionFontSizeSp)
        }

        // Negative Android AXIS_VSCROLL = wheel down = zoom out.
        dispatchMouseWheel(vScroll = -1f, metaState = ctrlMeta)
        composeRule.runOnIdle {
            assertEquals(TerminalAppearance.DEFAULT_FONT_SIZE_SP + 1, sessionFontSizeSp)
        }

        // Unmodified scroll clears any pending fractional remainder.
        dispatchMouseWheel(vScroll = 0.6f, metaState = ctrlMeta)
        dispatchMouseWheel(vScroll = 1f, metaState = 0)
        dispatchMouseWheel(vScroll = 0.5f, metaState = ctrlMeta)
        composeRule.runOnIdle {
            assertEquals(TerminalAppearance.DEFAULT_FONT_SIZE_SP + 1, sessionFontSizeSp)
        }
    }

    @Test
    fun plainWheelReachesMouseTrackingWithOrWithoutKeyboardAndCtrlOnlyZooms() {
        mount(
            phase = TerminalSessionPhase.OPEN,
            behavior = TerminalBehavior(shortcutBarVisibility = TerminalShortcutBarVisibility.HIDE_WITH_PHYSICAL_KEYBOARD),
            hardwareKeyboardAttached = true,
        )
        composeRule.onNodeWithTag("terminal_shortcut_bar").assertDoesNotExist()
        // The mode and marker are published in the same asynchronous emulator snapshot.
        terminal.writeInput("\u001B[?1000hhttps://wheel.test/".encodeToByteArray())
        composeRule.waitUntil(5_000) { terminal.getUrls().isNotEmpty() }
        // The emulator has published the mode. The UI consumes it inside withFrameNanos,
        // so advance the rendering clock before delivering the single real wheel event.
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        dispatchMouseWheel(1f)
        composeRule.waitUntil(2_000) { sent.length >= 6 }
        assertEquals("\u001B[M`", sent.substring(0, 4))
        composeRule.runOnIdle { assertNull(sessionFontSizeSp) }

        dispatchMouseWheel(1f, ctrlMeta)
        composeRule.runOnIdle {
            assertEquals(TerminalAppearance.DEFAULT_FONT_SIZE_SP + 1, sessionFontSizeSp)
            hardwareKeyboardAttachedState = false
        }
        composeRule.onNodeWithTag("terminal_shortcut_bar").assertExists()
        dispatchMouseWheel(-1f)
        composeRule.waitUntil(2_000) { sent.length >= 12 }
        assertEquals(12, sent.length)
        assertEquals("\u001B[Ma", sent.substring(6, 10))
    }

    private fun openChromeMenu() {
        composeRule.onNodeWithTag("terminal_immersive_toggle").performTouchInput { longClick() }
    }

    private fun assertTerminalOutput(expected: String) {
        // A marker in the same FIFO waits for queued paste callbacks, including unexpected ones.
        terminal.dispatchCharacter(0, '#'.code)
        composeRule.waitUntil(5_000) { sent.endsWith("#") }
        assertEquals(expected + "#", sent.toString())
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
        snippets: List<CommandSnippet> = emptyList(),
    ) {
        phaseState = phase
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
                            onKeyboardInput = { sent.append(it.decodeToString()) },
                            onResize = { columns = it.columns },
                        ).also { terminal = it }
                    }
                    DisposableEffect(emulator) { onDispose(emulator::close) }
                    TerminalSessionScreen(
                        session = TerminalSessionState(
                            id = "session-$instanceKey",
                            profileId = "profile-1",
                            title = "test-host",
                            endpoint = "test-host:22",
                            protocol = ConnectionProtocol.SSH,
                            phase = phaseState,
                        ),
                        terminalEmulator = emulator,
                        appearance = TerminalAppearance(fontSizeSp = baseFontSizeSp),
                        behavior = behaviorState,
                        shortcutConfig = TerminalShortcutConfig.defaults(),
                        clipboardCopies = remember(instanceKey) { MutableSharedFlow<TerminalClipboardCopy>() },
                        pasteGeneration = { generation },
                        snippets = snippets,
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
