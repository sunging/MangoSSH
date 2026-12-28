package website.sung.mangossh.presentation

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.os.SystemClock
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import website.sung.mangossh.R
import website.sung.mangossh.domain.TerminalShortcutBarVisibility

/** Exercises real IME/window geometry across activity recreation without user sessions or storage. */
class TerminalImeRotationInstrumentedTest {
    @get:Rule val composeRule = createAndroidComposeRule<TerminalImeRegressionActivity>()

    @Test
    fun autoHideClearsOneShotModifiersForHardwareAndImeInput() {
        followKeyboardInPortrait()
        val sent = StringBuffer()
        composeRule.runOnIdle { composeRule.activity.onInput = { sent.append(it.decodeToString()) } }
        val surface = composeRule.onNodeWithTag("terminal_surface")
        val ctrl = composeRule.onNodeWithTag("terminal_shortcut_button_default-modifier-ctrl")
        ctrl.performClick().assertIsSelected()
        hideKeyboardAndAwaitShortcutBarDismissal()
        surface.performKeyInput { pressKey(Key.C) }
        composeRule.waitUntil(5_000) { sent.isNotEmpty() }
        assertEquals("c", sent.toString())

        surface.performTouchInput { click() }
        assertKeyboardDoesNotCoverShortcuts(rows = 2)
        val alt = composeRule.onNodeWithTag("terminal_shortcut_button_default-modifier-alt")
        val shift = composeRule.onNodeWithTag("terminal_shortcut_button_default-modifier-shift")
        alt.performClick().assertIsSelected()
        shift.performClick().assertIsSelected()
        hideKeyboardAndAwaitShortcutBarDismissal()
        surface.performTouchInput { click() }
        assertKeyboardDoesNotCoverShortcuts(rows = 2)
        alt.assertIsNotSelected()
        shift.assertIsNotSelected()
        composeRule.runOnUiThread {
            val editor = requireNotNull(composeRule.activity.currentFocus)
            assertTrue(requireNotNull(editor.onCreateInputConnection(EditorInfo())).commitText("a", 1))
        }
        composeRule.waitUntil(5_000) { sent.length >= 2 }
        assertEquals("ca", sent.toString())
    }

    @Test
    fun linkedBarTracksRotationImmersiveExitAndSessionChanges() {
        followKeyboardInPortrait()
        rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
        assertKeyboardDoesNotCoverShortcuts(rows = 1)
        rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
        assertKeyboardDoesNotCoverShortcuts(rows = 2)
        composeRule.onNodeWithTag("terminal_immersive_toggle").performClick()
        composeRule.onNodeWithTag("terminal_shortcut_bar").assertDoesNotExist()
        hideKeyboard()
        composeRule.onNodeWithTag("terminal_immersive_exit").performClick()
        composeRule.onNodeWithTag("terminal_shortcut_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("terminal_surface").performTouchInput { click() }
        assertKeyboardDoesNotCoverShortcuts(rows = 2)

        val ctrl = composeRule.onNodeWithTag("terminal_shortcut_button_default-modifier-ctrl")
        ctrl.performClick().assertIsSelected()
        composeRule.runOnIdle { composeRule.activity.sessionId = "second-terminal" }
        assertKeyboardDoesNotCoverShortcuts(rows = 2)
        ctrl.assertIsNotSelected()
    }

    @Test
    fun manualOverrideLastsUntilTheKeyboardChangesVisibility() {
        followKeyboardInPortrait()
        // Opening a focusable menu can itself dismiss the IME. Start with it already hidden.
        hideKeyboardAndAwaitShortcutBarDismissal()
        composeRule.onNodeWithTag("terminal_actions").performClick()
        composeRule.onNodeWithTag("terminal_menu_toggle_shortcut_bar").performClick()
        awaitHiddenKeyboard()
        composeRule.onNodeWithTag("terminal_shortcut_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("terminal_surface").performTouchInput { click() }
        assertKeyboardDoesNotCoverShortcuts(rows = 2)
        hideKeyboardAndAwaitShortcutBarDismissal()
    }

    private fun followKeyboardInPortrait() {
        rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
        composeRule.runOnIdle {
            composeRule.activity.shortcutBarVisibility = TerminalShortcutBarVisibility.SHOW_WITH_SOFT_KEYBOARD
        }
        assertKeyboardDoesNotCoverShortcuts(rows = 2)
    }

    @Test
    fun shortcutsStayAboveTheKeyboardWhenRotatingToLandscapeAndBack() {
        rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
        assertKeyboardDoesNotCoverShortcuts(rows = 2)
        rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
        assertKeyboardDoesNotCoverShortcuts(rows = 1)
        rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
        assertKeyboardDoesNotCoverShortcuts(rows = 2)
    }

    @Test
    fun explicitlyDismissingTheKeyboardAfterRotationDoesNotReopenIt() {
        rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
        assertKeyboardDoesNotCoverShortcuts(rows = 2)
        rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
        assertKeyboardDoesNotCoverShortcuts(rows = 1)
        hideKeyboard()
        // Stay in the same focused terminal beyond the delayed confirmation window.
        SystemClock.sleep(1_850)
        composeRule.runOnUiThread {
            val activity = composeRule.activity
            assertTrue(activity.window.decorView.hasWindowFocus())
            assertFalse(activity.keyboardFrame().isVisible)
            assertEquals(false, ViewCompat.getRootWindowInsets(activity.window.decorView)
                ?.isVisible(WindowInsetsCompat.Type.ime()))
        }
        rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
    }

    @Test
    fun shortcutsStayAboveTheKeyboardAfterImmersiveModeAndRotation() {
        rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
        assertKeyboardDoesNotCoverShortcuts(rows = 2)
        composeRule.onNodeWithTag("terminal_immersive_toggle").performClick()
        awaitKeyboard()
        composeRule.onNodeWithTag("terminal_immersive_exit").performClick()
        assertKeyboardDoesNotCoverShortcuts(rows = 2)
        rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
        assertKeyboardDoesNotCoverShortcuts(rows = 1)
        rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
        assertKeyboardDoesNotCoverShortcuts(rows = 2)
    }

    @Test
    fun leavingTerminalForHostListHidesTheKeyboardButNextTerminalCanShowItAgain() {
        awaitKeyboard()

        // Model a shell exit, which navigates without the user pressing system Back.
        composeRule.runOnIdle { composeRule.activity.terminalVisible = false }
        composeRule.onNodeWithTag("ime_test_hosts").assertIsDisplayed()
        composeRule.onNodeWithTag("terminal_surface").assertDoesNotExist()
        awaitHiddenKeyboard()

        composeRule.runOnIdle { composeRule.activity.terminalVisible = true }
        composeRule.onNodeWithTag("terminal_surface").assertIsDisplayed()
        awaitKeyboard()
    }

    @Test
    fun retainedHostSearchDoesNotReopenTheKeyboardUntilTapped() {
        composeRule.runOnIdle { composeRule.activity.terminalVisible = false }
        val search = composeRule.activity.getString(R.string.common_search)
        composeRule.onNodeWithContentDescription(search).performTouchInput { click() }
        val searchField = composeRule.onNode(hasSetTextAction())
        searchField.assertIsFocused()
        awaitKeyboard()
        searchField.performTextInput("Terminal")
        val host = composeRule.onNodeWithText("Terminal fixture")
        composeRule.onNodeWithText("Other host").assertDoesNotExist()
        host.performTouchInput { click() }
        composeRule.onNodeWithTag("terminal_surface").assertIsDisplayed()
        awaitKeyboard()
        composeRule.runOnIdle { composeRule.activity.terminalVisible = false }

        awaitHiddenKeyboard()
        searchField.assertIsDisplayed().assertTextEquals("Terminal").assertIsNotFocused()
        host.assertIsDisplayed()
        composeRule.onNodeWithText("Other host").assertDoesNotExist()
        searchField.performTouchInput { click() }
        awaitKeyboard()
    }

    private fun hideKeyboard() {
        composeRule.runOnUiThread {
            val window = composeRule.activity.window
            androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                .hide(WindowInsetsCompat.Type.ime())
        }
        awaitHiddenKeyboard()
        composeRule.waitForIdle()
    }

    private fun hideKeyboardAndAwaitShortcutBarDismissal() {
        hideKeyboard()
        // Root insets can change one frame before Compose applies the visibility effect.
        val bars = composeRule.onAllNodesWithTag("terminal_shortcut_bar")
        composeRule.waitUntil(5_000) { bars.fetchSemanticsNodes().isEmpty() }
    }

    private fun awaitHiddenKeyboard() {
        composeRule.waitUntil(timeoutMillis = 15_000) {
            composeRule.runOnUiThread {
                ViewCompat.getRootWindowInsets(composeRule.activity.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) == false
            }
        }
    }

    private fun rotate(requestedOrientation: Int, configurationOrientation: Int) {
        composeRule.runOnUiThread { composeRule.activity.requestedOrientation = requestedOrientation }
        composeRule.waitUntil(timeoutMillis = 15_000) {
            composeRule.activity.resources.configuration.orientation == configurationOrientation
        }
        composeRule.waitForIdle()
    }

    private fun awaitKeyboard() {
        composeRule.waitUntil(timeoutMillis = 15_000) {
            composeRule.runOnUiThread { composeRule.activity.keyboardFrame().isVisible }
        }
        composeRule.waitForIdle()
    }

    @Suppress("DEPRECATION")
    private fun assertKeyboardDoesNotCoverShortcuts(rows: Int) {
        val bars = composeRule.onAllNodesWithTag("terminal_shortcut_bar")
        var latestLayout: ShortcutLayout? = null
        var unchangedSince = 0L
        try {
            composeRule.waitUntil(timeoutMillis = 15_000) {
                val bar = bars.fetchSemanticsNodes(atLeastOneRootRequired = false).singleOrNull()
                // Read the live Compose node and Android's keyboard edge in the same UI turn.
                val layout = composeRule.runOnUiThread {
                    val activity = composeRule.activity
                    val placedBar = bar?.takeIf { it.layoutInfo.isAttached && it.layoutInfo.isPlaced }
                    ShortcutLayout(
                        keyboard = activity.keyboardFrame(),
                        barBottomPx = placedBar?.let { it.positionOnScreen.y + it.size.height },
                        barHeightPx = placedBar?.size?.height,
                        expectedHeightPx = placedBar?.layoutInfo?.density?.expectedShortcutHeightPx(rows),
                        adjustment = activity.window.attributes.softInputMode and
                            WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST,
                    )
                }
                val now = SystemClock.uptimeMillis()
                if (layout != latestLayout) {
                    latestLayout = layout
                    unchangedSince = now
                }
                // Let the IME animation and Compose layout settle after rotation.
                now - unchangedSince >= 350 && layout.fitsAboveKeyboard()
            }
        } catch (timeout: ComposeTimeoutException) {
            val imeState = composeRule.runOnUiThread {
                val activity = composeRule.activity
                val root = activity.window.decorView
                val insets = ViewCompat.getRootWindowInsets(root)
                val ime = WindowInsetsCompat.Type.ime()
                "initialEditor=" + activity.firstWindowFocusHadEditor +
                    ", windowFocused=" + root.hasWindowFocus() + ", editorFocused=" +
                    (activity.currentFocus?.onCheckIsTextEditor() == true) + ", imeVisible=" +
                    insets?.isVisible(ime) + ", bottomInsetPx=" + insets?.getInsets(ime)?.bottom
            }
            throw AssertionError(
                "Shortcut bar with $rows row(s) must settle above the visible keyboard " +
                    "with soft-input adjustment ${WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE}. " +
                    "Last sample = $latestLayout, $imeState",
                timeout,
            )
        }
        composeRule.onNodeWithTag("terminal_shortcut_bar").assertIsDisplayed()
        composeRule.runOnUiThread {
            assertEquals("A recreated terminal must own the editor before window focus", true,
                composeRule.activity.firstWindowFocusHadEditor)
        }
    }

    private fun TerminalImeRegressionActivity.keyboardFrame(): KeyboardFrame {
        val decor = window.decorView
        val visibleFrame = Rect()
        val decorLocation = IntArray(2)
        decor.getWindowVisibleDisplayFrame(visibleFrame)
        decor.getLocationOnScreen(decorLocation)
        return KeyboardFrame(
            topPx = visibleFrame.bottom,
            heightPx = decorLocation[1] + decor.height - visibleFrame.bottom,
            minimumHeightPx = (100 * resources.displayMetrics.density).toInt(),
        )
    }

    private data class KeyboardFrame(val topPx: Int, val heightPx: Int, val minimumHeightPx: Int) {
        val isVisible: Boolean get() = heightPx > minimumHeightPx
    }

    private data class ShortcutLayout(
        val keyboard: KeyboardFrame,
        val barBottomPx: Float?,
        val barHeightPx: Int?,
        val expectedHeightPx: Int?,
        val adjustment: Int,
    ) {
        @Suppress("DEPRECATION")
        fun fitsAboveKeyboard(): Boolean =
            keyboard.isVisible &&
                adjustment == WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE &&
                barHeightPx != null && barHeightPx == expectedHeightPx &&
                barBottomPx != null && barBottomPx <= keyboard.topPx
    }

    @Test
    @Suppress("DEPRECATION")
    fun independentlyRoundedHeightStillRejectsKeyboardOverlap() {
        assertEquals(204, Density(2f).expectedShortcutHeightPx(2))
        assertEquals(104, Density(2f).expectedShortcutHeightPx(1))
        assertEquals(231, Density(2.25f).expectedShortcutHeightPx(2))
        assertEquals(118, Density(2.25f).expectedShortcutHeightPx(1))
        val layout = ShortcutLayout(
            keyboard = KeyboardFrame(topPx = 702, heightPx = 738, minimumHeightPx = 225),
            barBottomPx = 702f,
            barHeightPx = 231,
            expectedHeightPx = 231,
            adjustment = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
        )
        assertTrue(layout.fitsAboveKeyboard())
        assertFalse(layout.copy(barBottomPx = 703f).fitsAboveKeyboard())
        assertFalse(layout.copy(barHeightPx = 230).fitsAboveKeyboard())
        assertFalse(layout.copy(keyboard = layout.keyboard.copy(heightPx = 0)).fitsAboveKeyboard())
        assertFalse(layout.copy(adjustment = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN).fitsAboveKeyboard())
    }
}
