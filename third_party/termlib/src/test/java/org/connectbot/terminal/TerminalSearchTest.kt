/*
 * Copyright 2026 MangoSSH contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.connectbot.terminal

import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Logical rows and UTF-16 offsets must stay independent of terminal cell width. */
class TerminalSearchTest {
    @Test
    fun softWrapCanCrossHistoryBoundaryWithoutSplittingWideOrCombiningCells() = runBlocking {
        val frame = TerminalSnapshot.empty(1, 4).copy(
            scrollbackStart = 17,
            scrollback = listOf(line("x", "\uD83D\uDE00", "e\u0301", soft = true)),
            lines = listOf(line("\u754C", "a", "b")),
        )
        val matches = frame.findOccurrences("\uD83D\uDE00e\u0301\u754C")
        assertEquals(1, matches.count)
        assertEquals(TerminalSearchMatch(false, 17, 18, 1, 1, 1), matches.match(0))
        assertEquals(3, frame.findOccurrences("\u0301").match(0).firstColumn)
        assertEquals(2, frame.findOccurrences("ab").match(0).firstColumn)
        val hardBreak = frame.copy(scrollback = listOf(frame.scrollback.single().copy(softWrapped = false)))
        assertEquals(0, hardBreak.findOccurrences("e\u0301\u754C").count)
        assertEquals(0, frame.copy(alternateScreen = true).findOccurrences("x").count)
    }

    @Test
    fun delayedNavigationRequiresAllMatchedRowsAtTheirOriginalAbsolutePositions() = runBlocking {
        val original = TerminalSnapshot.empty(1, 2).copy(
            scrollbackStart = 10,
            scrollback = listOf(line("x", "x"), line("a", "b", soft = true)),
            lines = listOf(line("c", "d")),
        )
        val state = TerminalSearchState()
        state.updateQuery("bc")
        val index = original.findOccurrences("bc")
        state.publish(index, original)
        val match = checkNotNull(state.selection)
        val shifted = original.copy(
            scrollbackStart = 11,
            scrollback = listOf(original.scrollback.last(), original.lines.first()),
            lines = listOf(line("z", "z")),
        )
        assertEquals(match, state.selectionFor(shifted))
        assertNull(state.selectionFor(shifted.copy(scrollbackStart = 12)))
        assertNull(state.selectionFor(original.copy(lines = listOf(line("q", "d")))))
        assertNull(state.selectionFor(original.copy(alternateScreen = true)))
        val hard = original.copy(scrollback = listOf(original.scrollback.first(), line("a", "b")))
        assertNull(state.selectionFor(hard))
        state.publish(hard.findOccurrences("bc"), hard)
        state.publish(index, hard)
        assertEquals(0, state.count)
    }

    @Test
    fun overlappingHitsNavigateBothWaysAndRemainAnchoredAfterEviction() = runBlocking {
        val frame = TerminalSnapshot.empty(1, 3).copy(
            scrollback = listOf(line("x"), line("a", "a", "a")),
            lines = listOf(line("a", "a")),
        )
        val state = TerminalSearchState()
        state.updateQuery("aa")
        state.publish(frame.findOccurrences("aa"), frame)
        assertEquals(3, state.count)
        assertEquals(2, state.selectedIndex)
        state.next()
        assertEquals(0, state.selectedIndex)
        state.previous()
        assertEquals(2, state.selectedIndex)
        state.previous()
        val hit = state.selection
        assertEquals(1, hit?.firstColumn)
        val changed = frame.copy(
            scrollbackStart = 1L,
            scrollback = listOf(frame.scrollback.last(), frame.lines.single()),
            lines = listOf(line("a", "a")),
        )
        state.publish(changed.findOccurrences("aa"), changed)
        assertEquals(hit, state.selection)
        state.updateQuery("new")
        assertNull(state.selection)
        assertEquals(0, state.count)
    }

    private fun line(vararg glyphs: String, soft: Boolean = false) = TerminalLine(
        row = 0,
        cells = glyphs.map {
            TerminalLine.Cell(
                char = it.first(), combiningChars = it.drop(1).toList(),
                fgColor = Color.White, bgColor = Color.Black,
                width = if (it.first().isHighSurrogate() || it.first() == '\u754C') 2 else 1,
            )
        },
        softWrapped = soft,
    )
}
