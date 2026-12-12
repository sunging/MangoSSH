package org.connectbot.terminal

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A canceled pinch must neither commit its preview nor carry it into the next gesture. */
@RunWith(AndroidJUnit4::class)
class TerminalZoomGestureInstrumentedTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var fontSize by mutableStateOf(12.sp)
    private val commits = mutableListOf<TextUnit>()

    @Test
    fun hostFontChangeDuringPinchDiscardsPreviewAndNextPinchUsesNewSize() {
        mountTerminal()
        startPinch()
        // A host zoom shortcut changes the cell metrics while both pointers are down.
        composeRule.runOnIdle { fontSize = 16.sp }
        composeRule.waitForIdle()
        releasePinch()
        composeRule.runOnIdle { assertTrue(commits.isEmpty()) }

        startPinch()
        releasePinch()
        composeRule.runOnIdle { assertEquals(listOf(24.sp), commits) }
    }

    @Test
    fun canceledTouchDoesNotCommitPinch() {
        mountTerminal()
        startPinch()
        composeRule.onNodeWithTag(TERMINAL_TAG).performTouchInput { cancel() }
        composeRule.runOnIdle { assertTrue(commits.isEmpty()) }

        startPinch()
        releasePinch()
        composeRule.runOnIdle { assertEquals(listOf(18.sp), commits) }
    }

    private fun mountTerminal() {
        val emulator = TerminalEmulatorFactory.create(
            initialRows = 24,
            initialCols = 80,
            defaultForeground = Color.White,
            defaultBackground = Color.Black,
            onKeyboardInput = {},
        )
        composeRule.setContent {
            DisposableEffect(emulator) { onDispose { emulator.close() } }
            TerminalWithAccessibility(
                terminalEmulator = emulator,
                modifier = Modifier.testTag(TERMINAL_TAG),
                forceAccessibilityEnabled = false,
                fontSizeOverride = fontSize,
                onFontSizeCommit = { commits.add(it) },
            )
        }
    }

    /** Increase the span by 50% and shift the centroid, leaving both fingers down. */
    private fun startPinch() {
        composeRule.onNodeWithTag(TERMINAL_TAG).performTouchInput {
            val span = width / 4f
            down(0, center - Offset(span, 0f))
            down(1, center)
            moveTo(1, center + Offset(span / 2f, 0f))
        }
    }

    private fun releasePinch() {
        composeRule.onNodeWithTag(TERMINAL_TAG).performTouchInput {
            up(1)
            up(0)
        }
    }

    private companion object {
        const val TERMINAL_TAG = "terminal_zoom_gesture"
    }
}
