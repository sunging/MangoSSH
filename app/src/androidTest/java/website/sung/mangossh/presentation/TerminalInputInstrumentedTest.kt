package website.sung.mangossh.presentation

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import kotlinx.coroutines.flow.MutableSharedFlow
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.TerminalEmulatorFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import website.sung.mangossh.domain.ConnectionProtocol
import website.sung.mangossh.domain.TerminalAppearance
import website.sung.mangossh.domain.TerminalBehavior
import website.sung.mangossh.domain.TerminalDelKeyMode
import website.sung.mangossh.domain.TerminalModifier
import website.sung.mangossh.domain.TerminalShortcutAction
import website.sung.mangossh.domain.TerminalShortcutConfig
import website.sung.mangossh.domain.TerminalShortcutItem
import website.sung.mangossh.domain.TerminalShortcutKey
import website.sung.mangossh.domain.TerminalSpecialKey
import website.sung.mangossh.session.ServerResourceState
import website.sung.mangossh.session.TerminalClipboardCopy
import website.sung.mangossh.session.TerminalSessionPhase
import website.sung.mangossh.session.TerminalSessionState

/** Real terminal taps and JNI output, with no network connection, browser launch or system clipboard access. */
class TerminalInputInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var terminal: TerminalEmulator
    private var behavior by mutableStateOf(TerminalBehavior())
    private val batches = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val sent = StringBuffer()
    private var copied: String? = null
    private var opened: String? = null
    private val clipboard = object : Clipboard {
        override suspend fun getClipEntry(): ClipEntry? = null
        override suspend fun setClipEntry(clipEntry: ClipEntry?) {
            copied = clipEntry?.clipData?.getItemAt(0)?.text?.toString()
        }
    }
    private val uriHandler = object : UriHandler {
        override fun openUri(uri: String) {
            opened = uri
        }
    }

    @Test
    fun toolbarAndHardwareHonorTheSameSettingsInLegacyAndEnhancedKeyboardModes() {
        mount()
        val surface = compose.onNodeWithTag("terminal_surface")
        fun tap(id: String) = compose.onNodeWithTag("terminal_shortcut_button_$id").performClick()
        fun expect(output: String) {
            compose.waitUntil(5_000) { sent.length >= output.length }
            assertEquals(output, sent.toString())
            sent.setLength(0)
        }
        val protocols = listOf(
            "" to "\r",
            "\u001b[>4;2m" to "\u001b[27;5;13~",
            "\u001b[>1u" to "\u001b[13;5u",
        )
        for ((enable, encodedEnter) in protocols) {
            if (enable.isNotEmpty()) terminal.writeInput(enable.encodeToByteArray())
            for (remap in listOf(false, true)) {
                compose.runOnIdle {
                    behavior = behavior.copy(
                        ctrlEnterSendsLineFeed = remap,
                        delKeyMode = if (remap) TerminalDelKeyMode.BACKSPACE else TerminalDelKeyMode.DELETE,
                    )
                }
                val enter = if (remap) "\n" else encodedEnter
                val erase = if (remap) "\b\u007f" else "\u007f\u001b[3~"
                surface.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
                surface.performKeyInput {
                    keyDown(Key.CtrlLeft)
                    pressKey(Key.Enter)
                    keyUp(Key.CtrlLeft)
                    pressKey(Key.Backspace)
                    pressKey(Key.Delete)
                }
                expect(enter + erase)
                tap("fixed")
                tap("ctrl")
                tap("enter")
                tap("backspace")
                tap("delete")
                tap("ctrl")
                tap("macro")
                // The macro's initial CRLF consumes Ctrl once. Neither the text nor the next Enter inherits it.
                expect(enter + enter + erase + enter + "a\r")
            }
        }
    }

    @Test
    fun longMacrosAndHardwareAndToolbarArrowsKeepFifoAndOneCallbackPerMacro() {
        mount()
        val state = TerminalModifierState()
        val macro = "a".repeat(254) + "\uD83D\uDE00b"
        val surface = compose.onNodeWithTag("terminal_surface")
        surface.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        surface.performKeyInput { pressKey(Key.DirectionUp) }
        compose.runOnIdle {
            state.toggle(TerminalModifier.SHIFT)
            dispatchTerminalShortcut(TerminalShortcutAction.Text(macro), state, terminal, behavior) {}
            assertEquals(emptySet<TerminalModifier>(), state.activeModifiers)
            repeat(3) {
                dispatchTerminalShortcut(
                    TerminalShortcutAction.SpecialKey(TerminalSpecialKey.LEFT), state, terminal, behavior,
                ) {}
            }
            dispatchTerminalShortcut(TerminalShortcutAction.Text("\r\nq\r\n"), state, terminal, behavior) {}
        }
        surface.performKeyInput { pressKey(Key.DirectionRight) }
        compose.waitUntil(5_000) { batches.size >= 7 }
        assertEquals(
            listOf("\u001b[A", "A" + macro.drop(1), "\u001b[D", "\u001b[D", "\u001b[D", "\rq\r", "\u001b[C"),
            batches.toList(),
        )
    }

    @Test
    fun switchingTargetsOrLockGenerationBeforeDeliveryDropsOldMacroOnly() {
        mount()
        val state = TerminalModifierState()
        val generation = java.util.concurrent.atomic.AtomicLong()
        val retired = TerminalPasteTarget(true, generation::get)
        val current = TerminalPasteTarget(true, generation::get)
        fun submit(target: TerminalPasteTarget, value: String) {
            dispatchTerminalShortcut(TerminalShortcutAction.Text(value), state, terminal, behavior, target) {}
        }
        compose.runOnIdle {
            // Handler delivery cannot overtake invalidation within this main-loop turn.
            submit(retired, "first")
            retired.invalidate()
            submit(current, "second")
            generation.incrementAndGet()
            submit(retired, "third")
            submit(current, "ok")
        }
        compose.waitUntil(5_000) { sent.endsWith("ok") }
        assertEquals(listOf("ok"), batches.toList())
    }

    @Test
    fun plainUrlWaitsForAnExplicitOpenAndUsesTheTappedDestination() {
        mount()
        val url = "https://example.test/a"
        showAndTap(url, url)
        compose.onNodeWithTag("terminal_link_target").assertTextEquals(url)
        assertNull(opened)
        assertNull(copied)
        terminal.writeInput("\u001b[H\u001b[2Jchanged".encodeToByteArray())
        compose.onNodeWithTag("terminal_link_open").performClick()
        compose.onNodeWithTag("terminal_link_target").assertDoesNotExist()
        assertEquals(url, opened)
        assertNull(copied)
    }

    @Test
    fun aSoftWrappedUrlStillOpensAsOneExplicitDestination() {
        mount()
        val url = "https://example.test/" + "wrap".repeat(24)
        showAndTap(url, url)
        compose.onNodeWithTag("terminal_link_target").assertTextEquals(url)
        compose.onNodeWithTag("terminal_link_open").performClick()
        compose.runOnIdle { assertEquals(url, opened) }
    }

    @Test
    fun oscLinkShowsAndCopiesItsRealTargetEvenWhenPlainTextDetectionIsDisabled() {
        behavior = behavior.copy(autoDetectUrls = false)
        mount()
        val target = "https://actual.test/path"
        showAndTap("\u001b]8;;$target\u001b\\https://label.test\u001b]8;;\u001b\\", target)
        compose.onNodeWithTag("terminal_link_target").assertTextEquals(target)
        compose.onNodeWithTag("terminal_link_copy").performClick()
        compose.onNodeWithTag("terminal_link_target").assertDoesNotExist()
        assertEquals(target, copied)
        assertNull(opened)
    }

    @Test
    fun nonWebOscLinkHasNoOpenActionAndCancelDoesNothing() {
        mount()
        val target = "file:///example"
        showAndTap("\u001b]8;;$target\u001b\\label\u001b]8;;\u001b\\", target)
        compose.onNodeWithTag("terminal_link_target").assertTextEquals(target)
        compose.onNodeWithTag("terminal_link_open").assertDoesNotExist()
        compose.onNodeWithTag("terminal_link_cancel").performClick()
        compose.onNodeWithTag("terminal_link_target").assertDoesNotExist()
        assertNull(copied)
        assertNull(opened)
    }

    @Test
    fun disabledPlainUrlDetectionLeavesTextTapsAlone() {
        behavior = behavior.copy(autoDetectUrls = false)
        mount()
        val target = "https://example.test/"
        showAndTap(target, target)
        compose.onNodeWithTag("terminal_link_target").assertDoesNotExist()
        assertNull(copied)
        assertNull(opened)
    }

    private fun showAndTap(output: String, target: String) {
        terminal.writeInput(("\u001b[H" + output).encodeToByteArray())
        // One-shot extraction is independent of the tap-detection preference.
        compose.waitUntil(5_000) { terminal.getUrls().any { it.url == target } }
        // The drawing adapter applies incoming snapshots on the next frame. Exercise the very
        // first tap near the origin so it cannot be confused with a double tap for selection.
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.onNodeWithTag("terminal_surface").performTouchInput { click(Offset(6f, 6f)) }
        compose.mainClock.advanceTimeByFrame()
        if (behavior.autoDetectUrls || output.startsWith("\u001b]8;")) {
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("terminal_link_target").fetchSemanticsNodes().isNotEmpty() }
        }
    }

    private fun mount() {
        val shortcuts = TerminalShortcutConfig(
            listOf(
                TerminalShortcutItem("ctrl", TerminalShortcutAction.Modifier(TerminalModifier.CTRL)),
                TerminalShortcutItem("enter", TerminalShortcutAction.SpecialKey(TerminalSpecialKey.ENTER)),
                TerminalShortcutItem("backspace", TerminalShortcutAction.SpecialKey(TerminalSpecialKey.BACKSPACE)),
                TerminalShortcutItem("delete", TerminalShortcutAction.SpecialKey(TerminalSpecialKey.DELETE)),
                TerminalShortcutItem(
                    "fixed",
                    TerminalShortcutAction.Chord(
                        setOf(TerminalModifier.CTRL),
                        TerminalShortcutKey.Special(TerminalSpecialKey.ENTER),
                    ),
                ),
                TerminalShortcutItem("macro", TerminalShortcutAction.Text("\r\na\n"), "Macro"),
            ),
        )
        compose.setContent {
            val emulator = remember {
                TerminalEmulatorFactory.create(
                    onKeyboardInput = { bytes ->
                        val text = bytes.decodeToString()
                        batches.add(text)
                        sent.append(text)
                    },
                    autoDetectUrls = behavior.autoDetectUrls,
                ).also { terminal = it }
            }
            DisposableEffect(emulator) { onDispose(emulator::close) }
            CompositionLocalProvider(LocalClipboard provides clipboard, LocalUriHandler provides uriHandler) {
                TerminalSessionScreen(
                    session = TerminalSessionState(
                        id = "terminal-fixture",
                        profileId = "fixture",
                        title = "Terminal input",
                        endpoint = "terminal.invalid",
                        protocol = ConnectionProtocol.SSH,
                        phase = TerminalSessionPhase.OPEN,
                    ),
                    terminalEmulator = emulator,
                    appearance = TerminalAppearance(),
                    behavior = behavior,
                    shortcutConfig = shortcuts,
                    clipboardCopies = remember { MutableSharedFlow<TerminalClipboardCopy>() },
                    pasteGeneration = { 0L },
                    resourceState = ServerResourceState(),
                    onRequestResources = {},
                    onResourceMonitoringChange = {},
                    onOpenFileBrowser = {},
                    onRequestLeave = {},
                    sessionFontSizeSp = null,
                    onSessionFontSizeChange = {},
                )
            }
        }
        compose.waitForIdle()
    }
}
