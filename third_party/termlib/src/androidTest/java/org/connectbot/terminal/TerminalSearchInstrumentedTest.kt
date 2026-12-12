/*
 * Copyright 2026 MangoSSH contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.connectbot.terminal

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A real libvterm frame and Compose scroll controller, isolated from any transport. */
@RunWith(AndroidJUnit4::class)
class TerminalSearchInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun wideGlyphWrapSkipsOnlyNativePaddingAcrossScreenHistoryAndPop() = runBlocking {
        for (space in listOf("", " ")) {
            val terminal = TerminalEmulatorFactory.create(initialRows = 2, initialCols = 4) as TerminalEmulatorImpl
            terminal.use {
                val text = "abc" + space + "\u754C"
                val other = if (space.isEmpty()) "abc \u754C" else "abc\u754C"
                suspend fun verify(expectedHistory: Int) {
                    val frame = terminal.flushFrame()
                    assertEquals(expectedHistory, frame.scrollback.size)
                    val first = frame.scrollback.firstOrNull() ?: frame.lines.first()
                    assertEquals(space.isEmpty(), first.cells.emptyLastCell)
                    assertTrue(first.softWrapped)
                    val found = frame.findOccurrences(text)
                    assertEquals(1, found.count)
                    assertEquals(1, found.match(0).lastColumn)
                    assertEquals(0, frame.findOccurrences(other).count)
                }
                terminal.writeInput((text + "x").encodeToByteArray())
                verify(0)
                terminal.writeInput("\r\nq".encodeToByteArray())
                verify(1)
                terminal.resize(3, 4)
                verify(0)
            }
        }
    }

    @Test
    fun separatelyDamagedNextRowRefreshesThePreviousBreakOnlyOnAutowrap() = runBlocking {
        for (separator in listOf("", "\r\n")) {
            val terminal = TerminalEmulatorFactory.create(initialRows = 3, initialCols = 4) as TerminalEmulatorImpl
            terminal.use {
                terminal.writeInput("abcd".encodeToByteArray())
                val before = terminal.flushFrame()
                assertFalse(before.lines.first().softWrapped)
                terminal.writeInput((separator + "e").encodeToByteArray())
                val after = terminal.flushFrame()
                assertEquals(separator.isEmpty(), after.lines.first().softWrapped)
                assertEquals(if (separator.isEmpty()) 1 else 0, after.findOccurrences("cde").count)
                assertFalse(before.lines.first().softWrapped)
            }
        }
    }

    @Test
    fun heightChangesPreserveEachOutgoingBreakOnBothActiveAndInactivePrimaryScreens() = runBlocking {
        for (alternate in listOf(false, true)) {
            val terminal = TerminalEmulatorFactory.create(initialRows = 6, initialCols = 4) as TerminalEmulatorImpl
            terminal.use {
                terminal.writeInput("abcdE\r\nwcxyF\r\nstop\r\nlast".encodeToByteArray())
                val original = terminal.flushFrame()
                val breaks = listOf(true, false, true, false, false, false)
                assertEquals(breaks, original.lines.map { it.softWrapped })
                if (alternate) {
                    terminal.writeInput("\u001B[?1049h\u001B[HABCDw".encodeToByteArray())
                    assertTrue(terminal.flushFrame().alternateScreen)
                }
                terminal.resize(3, 4)
                val short = terminal.flushFrame()
                if (alternate) {
                    assertTrue(short.scrollback.isEmpty())
                    assertEquals(1, short.findOccurrences("CDw").count)
                } else {
                    assertEquals(breaks.take(3), short.scrollback.map { it.softWrapped })
                    assertEquals(1, short.findOccurrences("xyF").count)
                }
                terminal.resize(6, 4)
                if (alternate) {
                    assertEquals(1, terminal.flushFrame().findOccurrences("CDw").count)
                    terminal.writeInput("\u001B[?1049l".encodeToByteArray())
                }
                val restored = terminal.flushFrame()
                assertTrue(restored.scrollback.isEmpty())
                assertEquals(breaks, restored.lines.map { it.softWrapped })
                assertEquals(1, restored.findOccurrences("cdE").count)
                assertEquals(1, restored.findOccurrences("xyF").count)
                assertEquals(0, restored.findOccurrences("oplast").count)
            }
        }
    }

    @Test
    fun delayedScanCannotRevealReplacedOrEvictedRows() = runBlocking {
        val terminal = TerminalEmulatorFactory.create(
            initialRows = 2, initialCols = 6, maxScrollbackLines = 2,
        ) as TerminalEmulatorImpl
        terminal.use {
            val search = TerminalSearchState()
            search.updateQuery("needle")
            terminal.writeInput("needle".encodeToByteArray())
            val original = terminal.flushFrame()
            val oldIndex = original.findOccurrences("needle")
            terminal.writeInput("\rchange".encodeToByteArray())
            val replaced = terminal.flushFrame()
            search.publish(oldIndex, replaced)
            assertEquals(0, search.count)
            terminal.writeInput("\rneedle\r\none\r\ntwo".encodeToByteArray())
            val history = terminal.flushFrame()
            val index = history.findOccurrences("needle")
            search.publish(index, history)
            assertEquals(1, search.count)
            terminal.writeInput("\r\nthree\r\nfour".encodeToByteArray())
            val latest = terminal.flushFrame()
            assertTrue(latest.scrollbackStart > history.scrollbackStart)
            assertNull(search.selectionFor(latest))
            search.next()
            assertNull(search.selectionFor(latest))
            search.publish(latest.findOccurrences("needle"), latest)
            search.publish(index, latest)
            assertEquals(0, search.count)
            assertNull(search.selectionFor(latest))
        }
    }

    private fun TerminalEmulatorImpl.flushFrame(): TerminalSnapshot {
        processPendingUpdates()
        return snapshot.value
    }

    @Test
    fun wrappedHistoryNavigationIsLocalAndAlternateScreenCannotRevealPrimaryMatches() {
        val output = AtomicBoolean()
        val emulator = TerminalEmulatorFactory.create(
            initialRows = 6, initialCols = 20, onKeyboardInput = { output.set(true) },
        ) as TerminalEmulatorImpl
        val search = TerminalSearchState()
        var active by mutableStateOf(true)
        var bottom by mutableIntStateOf(0)
        lateinit var controller: ScrollController
        compose.setContent {
            DisposableEffect(emulator) { onDispose(emulator::close) }
            TerminalWithAccessibility(
                emulator,
                modifier = Modifier.testTag("search_terminal"),
                forcedSize = 6 to 20,
                forceAccessibilityEnabled = false,
                onScrollControllerAvailable = { controller = it },
                searchState = if (active) search else null,
                scrollToBottomRequest = bottom,
            )
        }
        compose.waitForIdle()
        emulator.writeInput(buildString {
            append("\u001B[?1000h")
            append("x".repeat(17)).append("find\r\n")
            repeat(50) { append("row\r\n") }
            append("find\r\n")
        }.encodeToByteArray())
        compose.waitUntil(5_000) { emulator.snapshot.value.scrollback.size >= 45 }
        compose.runOnIdle { search.updateQuery("find") }
        compose.waitUntil(5_000) { search.count == 2 }
        compose.runOnIdle {
            assertEquals(1, search.selectedIndex)
            search.previous()
        }
        compose.waitUntil(5_000) { controller.scrollbackPosition == controller.maxScrollback }
        compose.runOnIdle {
            val hit = checkNotNull(search.selection)
            assertEquals(17, hit.firstColumn)
            assertEquals(0, hit.lastColumn)
            assertEquals(1L, hit.lastRow - hit.firstRow)
            assertTrue(controller.maxScrollback > 0)
        }
        compose.onNodeWithTag("search_terminal").performMouseInput { scroll(1f) }
        compose.runOnIdle { search.next() }
        compose.waitUntil(5_000) { controller.scrollbackPosition == 0 }
        emulator.writeInput("\u001B[?1049h\u001B[Halternate".encodeToByteArray())
        compose.waitUntil(5_000) { emulator.snapshot.value.alternateScreen && search.count == 0 }
        compose.runOnIdle {
            assertEquals(0, controller.scrollbackPosition)
            search.updateQuery("alternate")
        }
        compose.waitUntil(5_000) { search.count == 1 }
        emulator.writeInput("\u001B[?1049l".encodeToByteArray())
        compose.waitUntil(5_000) { !emulator.snapshot.value.alternateScreen && search.count == 0 }
        compose.runOnIdle { search.updateQuery("find") }
        compose.waitUntil(5_000) { search.count == 2 }
        compose.runOnIdle { search.previous() }
        compose.waitUntil(5_000) { controller.scrollbackPosition > 0 }
        compose.runOnIdle { active = false; bottom++ }
        compose.waitUntil(5_000) { controller.scrollbackPosition == 0 }
        compose.runOnIdle { assertFalse(output.get()) }
    }
}
