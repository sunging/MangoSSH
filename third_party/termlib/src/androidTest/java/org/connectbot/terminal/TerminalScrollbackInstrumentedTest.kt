package org.connectbot.terminal

import android.os.SystemClock
import androidx.compose.ui.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TerminalScrollbackInstrumentedTest {
    @Test
    fun scrollbackIsCappedAtTheConfiguredLimitDroppingTheOldestLineFirst() {
        val maxScrollbackLines = 5
        val emulator = TerminalEmulatorFactory.create(
            initialRows = 3,
            initialCols = 20,
            defaultForeground = Color.White,
            defaultBackground = Color.Black,
            onKeyboardInput = {},
            maxScrollbackLines = maxScrollbackLines,
        ) as TerminalEmulatorImpl

        val totalLines = maxScrollbackLines + 20
        val output = buildString {
            for (line in 1..totalLines) append("line$line\r\n")
        }
        emulator.writeInput(output.encodeToByteArray())

        val settled = awaitSnapshot(emulator) {
            it.lines.any { line -> line.text.trimEnd() == "line$totalLines" }
        }

        assertEquals(maxScrollbackLines, settled.scrollback.size)
        assertTrue(
            "Expected the oldest lines to be dropped first",
            settled.scrollback.none { it.text.trimEnd() == "line1" },
        )
    }

    @Test
    fun readingAnchorSurvivesCapacityCrossingEvictionsAndResizingUntilItsOwnRowIsGone() {
        val emulator = TerminalEmulatorFactory.create(initialRows = 6, initialCols = 40, maxScrollbackLines = 200)
            as TerminalEmulatorImpl
        emulator.use {
            fun feed(range: IntRange): TerminalSnapshot {
                emulator.writeInput(range.joinToString("") { "ROW-$it\r\n" }.encodeToByteArray())
                return awaitSnapshot(emulator) { frame ->
                    frame.lines.any { line -> line.text.trim() == "ROW-${range.last}" }
                }
            }

            val state = TerminalScreenState(feed(1..100))
            state.scrollBy(50)
            val anchor = state.getVisibleLine(0).text
            state.updateSnapshot(feed(101..105))
            assertEquals(55, state.scrollbackPosition)
            assertEquals(anchor, state.getVisibleLine(0).text)

            // Six visible rows including a blank final row leave exactly 200 history rows.
            state.updateSnapshot(feed(106..205))
            assertEquals(200, state.snapshot.scrollback.size)
            assertEquals(anchor, state.getVisibleLine(0).text)
            state.updateSnapshot(feed(206..210))
            assertEquals(160, state.scrollbackPosition)
            assertEquals(anchor, state.getVisibleLine(0).text)

            emulator.resize(newRows = 8, newCols = 40)
            state.updateSnapshot(awaitSnapshot(emulator) { frame -> frame.rows == 8 })
            assertEquals(anchor, state.getVisibleLine(0).text)
            state.updateSnapshot(feed(211..260))
            assertTrue(state.snapshot.scrollback.none { line -> line.text == anchor })
            assertEquals(state.snapshot.scrollback.first().text, state.getVisibleLine(0).text)

            state.scrollToBottom()
            state.updateSnapshot(feed(261..280))
            assertTrue(state.isAtBottom())
            assertEquals("ROW-280", state.getVisibleLine(6).text.trim())
        }
    }

    @Test
    fun alternateScreenKeepsSelectionAndScrollingInsideItsOwnBuffer() {
        val emulator = TerminalEmulatorFactory.create(initialRows = 6, initialCols = 40) as TerminalEmulatorImpl
        emulator.use {
            emulator.writeInput(("EARLIER\r\n" + "primary\r\n".repeat(10)).encodeToByteArray())
            val primary = awaitSnapshot(emulator) { frame -> frame.scrollback.isNotEmpty() }
            val state = TerminalScreenState(primary)
            val selection = SelectionManager()
            state.onSnapshotChanged = selection::onSnapshotChanged
            state.scrollBy(3)
            selection.selectAll(primary.rows, primary.cols, primary.scrollback.size)
            assertTrue(selection.getSelectedText(primary).contains("EARLIER"))

            emulator.writeInput("\u001b[?1049h\u001b[H\u001b[2J\u001b[3JCURRENT".encodeToByteArray())
            val alternate = awaitSnapshot(emulator) { frame ->
                frame.alternateScreen && frame.lines.first().text.trim() == "CURRENT"
            }
            state.updateSnapshot(alternate)
            assertEquals(SelectionMode.NONE, selection.mode)
            assertTrue(state.isAtBottom())
            assertTrue(alternate.scrollback.isEmpty())
            selection.selectAll(alternate.rows, alternate.cols, alternate.scrollback.size)
            assertEquals("CURRENT", selection.getSelectedText(alternate))
            selection.selectAllVisible(alternate.rows, alternate.cols, state.visibleLineIndex(0))
            assertEquals("CURRENT", selection.getSelectedText(alternate))

            selection.startSelection(alternate.rows - 1, 0, alternate.cols, snapshot = alternate)
            state.scrollBy(3)
            state.scrollToTop()
            assertEquals(0, state.consumeWheelDelta(3f))
            assertEquals(0, state.scrollbackPosition)
            selection.updateSelection(state.visibleLineIndex(0), 0)
            selection.endSelection()
            assertEquals("CURRENT", selection.getSelectedText(alternate))

            emulator.writeInput("\u001b[?1049l".encodeToByteArray())
            val restored = awaitSnapshot(emulator) { frame -> !frame.alternateScreen }
            state.updateSnapshot(restored)
            assertEquals(SelectionMode.NONE, selection.mode)
            assertEquals(primary.scrollback, restored.scrollback)
            selection.selectAll(restored.rows, restored.cols, restored.scrollback.size)
            val text = selection.getSelectedText(restored)
            assertTrue(text.contains("EARLIER"))
            assertFalse(text.contains("CURRENT"))
        }
    }

    @Test
    fun wrappedUrlsResolveFromEitherRowOnlyWhenPlainTextDetectionIsEnabled() {
        val emulator = TerminalEmulatorFactory.create(initialRows = 4, initialCols = 24) as TerminalEmulatorImpl
        emulator.use {
            val url = "https://example.test/long-path"
            emulator.writeInput(("$url\r\nplain text").encodeToByteArray())
            val snapshot = awaitSnapshot(emulator) { frame -> frame.lines[2].text.trim() == "plain text" }
            val state = TerminalScreenState(snapshot)
            assertEquals(url, state.getHyperlinkUrlAt(0, 2, autoDetectUrls = true))
            assertEquals(url, state.getHyperlinkUrlAt(1, 1, autoDetectUrls = true))
            assertNull(state.getHyperlinkUrlAt(1, 1, autoDetectUrls = false))
            assertNull(state.getHyperlinkUrlAt(2, 1, autoDetectUrls = true))
        }
    }

    private fun awaitSnapshot(
        emulator: TerminalEmulatorImpl,
        predicate: (TerminalSnapshot) -> Boolean,
    ): TerminalSnapshot {
        val deadline = SystemClock.uptimeMillis() + SNAPSHOT_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            val snapshot = emulator.snapshot.value
            if (predicate(snapshot)) return snapshot
            SystemClock.sleep(POLL_INTERVAL_MS)
        }
        val snapshot = emulator.snapshot.value
        assertTrue("Terminal snapshot did not settle before timeout", predicate(snapshot))
        return snapshot
    }

    private companion object {
        const val SNAPSHOT_TIMEOUT_MS = 2_000L
        const val POLL_INTERVAL_MS = 16L
    }
}
