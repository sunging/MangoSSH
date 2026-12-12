/*
 * Copyright 2026 MangoSSH contributors
 * SPDX-License-Identifier: Apache-2.0
 */
// Modified by MangoSSH in 2026 to search immutable terminal frames locally.
package org.connectbot.terminal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

/**
 * Local, literal, case-sensitive search for one displayed terminal. Keep this state in memory
 * only and discard it when the search closes or the emulator changes. No clipboard, input,
 * network, or native terminal calls are used to find or navigate matches.
 */
@Stable
class TerminalSearchState {
    /** Editing the query retires the old frame and its selection immediately. */
    var query by mutableStateOf("")
        private set

    private var results by mutableStateOf<TerminalSearchIndex?>(null)
    internal var selection by mutableStateOf<TerminalSearchMatch?>(null)
        private set
    internal var revealRevision by mutableIntStateOf(0)
        private set

    /** Total matches in the last completed search of the active screen. */
    val count: Int get() = results?.count ?: 0

    /** Zero-based position in reading order, or -1 if there is no current match. */
    var selectedIndex by mutableIntStateOf(-1)
        private set

    /** True until the first scan for a non-empty query completes. */
    val searching: Boolean get() = query.isNotEmpty() && results == null

    /** A new query starts at the most recent occurrence. */
    fun updateQuery(value: String) {
        if (query == value) return
        query = value
        clearMatches()
    }

    internal fun clearMatches() {
        results = null
        selection = null
        selectedIndex = -1
    }

    /** Selects the preceding match, wrapping to the newest at the top. */
    fun previous() = move(-1)

    /** Selects the following match, wrapping to the oldest at the bottom. */
    fun next() = move(1)

    private fun move(delta: Int) {
        val index = results ?: return
        if (index.count == 0) return
        selectedIndex = (selectedIndex + delta + index.count) % index.count
        selection = index.match(selectedIndex)
        revealRevision++
    }

    /** A delayed scan may still be useful after unrelated output. Never reveal replaced rows. */
    internal fun publish(index: TerminalSearchIndex, current: TerminalSnapshot) {
        val next = index.positionOf(selection) ?: (index.count - 1)
        val hit = if (next < 0) null else index.match(next)
        if (hit != null && !index.retained(hit, current)) return
        val previous = selectionFor(current)
        results = index
        selectedIndex = next
        selection = hit
        if (previous != hit) revealRevision++
    }

    /** Validate again at navigation and draw time, independently of scan completion. */
    internal fun selectionFor(frame: TerminalSnapshot): TerminalSearchMatch? =
        selection?.takeIf { results?.retained(it, frame) == true }
}

/** Coordinates remain attached to the original primary rows when the history buffer evicts. */
internal data class TerminalSearchMatch(
    val alternate: Boolean,
    val firstRow: Long,
    val lastRow: Long,
    val startOffsetInRow: Int,
    val firstColumn: Int,
    val lastColumn: Int,
)

/**
 * One primitive offset per occurrence, including overlaps. The row table converts UTF-16
 * offsets to cells only for the selected hit, so a common one-letter query never allocates
 * a separate object per cell. The index retains only an immutable frame and its offsets.
 */
internal class TerminalSearchIndex(
    private val alternate: Boolean,
    private val origin: Long,
    private val lines: List<TerminalLine>,
    private val rowStarts: IntArray,
    private val starts: IntArray,
    private val length: Int,
    val count: Int,
) {
    /**
     * Compare only the matched rows at absolute history positions. Rows that moved through
     * the scrollback boundary may have fresh objects, so compare their glyphs and widths too.
     */
    fun retained(hit: TerminalSearchMatch, frame: TerminalSnapshot): Boolean {
        if (frame.alternateScreen != alternate) return false
        val start = if (alternate) 0L else frame.scrollbackStart
        val history = if (alternate) 0 else frame.scrollback.size
        if (hit.firstRow < start || hit.lastRow >= start + history + frame.lines.size) return false
        for (absolute in hit.firstRow..hit.lastRow) {
            val old = lines[(absolute - origin).toInt()]
            val row = (absolute - start).toInt()
            val current = if (row < history) frame.scrollback[row] else frame.lines[row - history]
            if (current !== old && (current.softWrapped != old.softWrapped || current.cells != old.cells)) return false
        }
        return true
    }

    fun positionOf(previous: TerminalSearchMatch?): Int? {
        if (previous == null || previous.alternate != alternate || count == 0) return null
        val row = previous.firstRow - origin
        if (row < 0) return 0
        if (row >= lines.size) return null
        val position = starts.binarySearch(rowStarts[row.toInt()] + previous.startOffsetInRow, 0, count)
        return if (position >= 0) position else position.inv().coerceAtMost(count - 1)
    }

    fun match(index: Int): TerminalSearchMatch {
        val start = starts[index]
        val end = start + length - 1
        val first = rowAt(start)
        val last = rowAt(end)
        val offset = start - rowStarts[first]
        val lastCells = lines[last].cells
        val lastCol = lastCells.columnForTextOffset(end - rowStarts[last])
        return TerminalSearchMatch(
            alternate, origin + first, origin + last, offset, lines[first].cells.columnForTextOffset(offset),
            lastCol + lastCells.width(lastCol).coerceAtLeast(1) - 1,
        )
    }

    private fun rowAt(offset: Int): Int {
        var low = 0
        var high = rowStarts.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (rowStarts[mid] <= offset) low = mid + 1 else high = mid
        }
        return low - 1
    }
}

/** Do not turn the unoccupied column before a wrapped wide glyph into an actual space. */
private fun TerminalLine.hasWideWrapPadding(next: TerminalLine?): Boolean =
    softWrapped && cells.emptyLastCell && next != null && next.cells.isNotEmpty() && next.cells.width(0) == 2

/**
 * Streaming KMP carries only the partial prefix across soft wraps. Hard breaks terminate
 * the prefix even when a line was filled to its last column. No history-sized joined string.
 */
internal suspend fun TerminalSnapshot.findOccurrences(query: String): TerminalSearchIndex {
    require(query.isNotEmpty())
    val context = currentCoroutineContext()
    val prefix = IntArray(query.length)
    var matched = 0
    for (i in 1 until query.length) {
        if (i % 4096 == 0) context.ensureActive()
        while (matched > 0 && query[matched] != query[i]) matched = prefix[matched - 1]
        if (query[matched] == query[i]) matched++
        prefix[i] = matched
    }
    val rows = if (alternateScreen) lines else scrollback + lines
    val rowStarts = IntArray(rows.size)
    var starts = IntArray(32)
    var count = 0
    var offset = 0
    matched = 0
    rows.forEachIndexed { index, line ->
        context.ensureActive()
        rowStarts[index] = offset
        val text = line.text
        val end = if (line.hasWideWrapPadding(rows.getOrNull(index + 1))) text.lastIndex else text.length
        for (i in 0 until end) {
            val char = text[i]
            while (matched > 0 && query[matched] != char) matched = prefix[matched - 1]
            if (query[matched] == char) matched++
            offset++
            if (matched == query.length) {
                if (count == starts.size) starts = starts.copyOf(count * 2)
                starts[count++] = offset - matched
                matched = prefix[matched - 1]
            }
        }
        if (!line.softWrapped) matched = 0
    }
    return TerminalSearchIndex(
        alternateScreen, if (alternateScreen) 0 else scrollbackStart,
        rows, rowStarts, starts, query.length, count,
    )
}

/**
 * Conflate busy output and complete each scan so sustained output cannot starve the UI.
 * Changing query or emulator cancels the old scan, and an alternate-screen switch invalidates
 * its result even if the new frame arrived during the scan.
 */
@Composable
internal fun TerminalSearchState.ObserveSearch(screen: TerminalScreenState) {
    val text = query
    val alternate by remember(screen) { derivedStateOf { screen.snapshot.alternateScreen } }
    LaunchedEffect(this, screen, text, alternate) {
        clearMatches()
        if (text.isEmpty()) return@LaunchedEffect
        snapshotFlow { screen.snapshot }
            .distinctUntilChanged { old, new ->
                old.lines === new.lines && old.scrollback === new.scrollback &&
                    old.scrollbackStart == new.scrollbackStart && old.alternateScreen == new.alternateScreen
            }
            .conflate()
            .collect { frame ->
                if (frame.alternateScreen != alternate) return@collect
                val index = withContext(Dispatchers.Default) { frame.findOccurrences(text) }
                if (query == text && frame.alternateScreen == screen.snapshot.alternateScreen) {
                    publish(index, screen.snapshot)
                    delay(150)
                }
            }
    }
}

internal fun TerminalScreenState.reveal(match: TerminalSearchMatch) {
    if (match.alternate != snapshot.alternateScreen || snapshot.alternateScreen) return
    val first = match.firstRow - snapshot.scrollbackStart
    val height = match.lastRow - match.firstRow + 1
    val margin = (snapshot.rows - height).coerceAtLeast(0L) / 2
    val target = (snapshot.scrollback.size - first + margin).coerceIn(0L, snapshot.scrollback.size.toLong())
    scrollBy(target.toInt() - scrollbackPosition)
}

/** Highlight logical cells through the same bidi map used by selection and cursor drawing. */
internal fun DrawScope.drawTerminalMatch(
    match: TerminalSearchMatch,
    screen: TerminalScreenState,
    paint: TerminalTextPaint,
    width: Float,
    height: Float,
) {
    val frame = screen.snapshot
    if (frame.alternateScreen != match.alternate) return
    val origin = if (frame.alternateScreen) 0L else frame.scrollbackStart
    for (row in 0 until frame.rows) {
        val absolute = origin + screen.visibleLineIndex(row)
        if (absolute !in match.firstRow..match.lastRow) continue
        val line = screen.getVisibleLine(row)
        val cells = line.cells
        val first = if (absolute == match.firstRow) match.firstColumn else 0
        val last = when {
            absolute == match.lastRow -> match.lastColumn
            line.hasWideWrapPadding(screen.getLine(screen.visibleLineIndex(row) + 1)) -> cells.lastIndex - 1
            else -> cells.lastIndex
        }
        for (col in first..minOf(last, cells.lastIndex, frame.cols - 1)) {
            if (cells.width(col) == 0) continue
            val visual = paint.visualColumn(screen, row, col, width)
            val cellWidth = width * cells.width(col)
            val left = visual * width
            drawRect(Color(0x66FFB300), Offset(left, row * height), Size(cellWidth, height))
            drawRect(Color(0xFFFFB300), Offset(left, (row + 1) * height - 2f), Size(cellWidth, 2f))
        }
    }
}
