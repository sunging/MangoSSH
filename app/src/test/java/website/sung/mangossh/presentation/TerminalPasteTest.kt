package website.sung.mangossh.presentation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import website.sung.mangossh.domain.TerminalPasteConfirmationMode
import website.sung.mangossh.session.TERMINAL_INPUT_BUFFER_BYTES

class TerminalPasteTest {
    @Test fun requiresConfirmationAtAnyLineEndingOrMoreThan4096Utf8Bytes() {
        val mode = TerminalPasteConfirmationMode.DEFAULT
        assertFalse(snapshot("a".repeat(4_096)).requiresConfirmation(mode))
        assertTrue(snapshot("a".repeat(4_097)).requiresConfirmation(mode))
        assertFalse(snapshot("\u00e9".repeat(2_048)).requiresConfirmation(mode))
        assertTrue(snapshot("\u00e9".repeat(2_048) + "b").requiresConfirmation(mode))
        assertEquals(4_096, snapshot("\ud83d\ude00".repeat(1_024)).utf8Bytes)
        listOf("a\nb", "a\rb", "a\r\nb").forEach {
            val snapshot = snapshot(it)
            assertTrue(snapshot.requiresConfirmation(mode))
            assertEquals(it, snapshot.text)
        }
    }

    @Test fun alwaysAndNeverApplyToBothOrdinaryAndMultilineOrLargeText() {
        listOf("short text", "first\nsecond", "a".repeat(4_097)).forEach { text ->
            val snapshot = snapshot(text)
            assertTrue(snapshot.requiresConfirmation(TerminalPasteConfirmationMode.ALWAYS))
            assertFalse(snapshot.requiresConfirmation(TerminalPasteConfirmationMode.NEVER))
        }
    }

    @Test fun rejectsEscapeAndOtherControlBytesInExplicitPaste() {
        listOf('\u001b', '\u0000', '\u0008', '\u007f', '\u009b', '\ud800').forEach {
            assertNull(TerminalPasteSnapshot.fromText("ordinary text" + it))
        }
    }

    @Test fun previewMakesInvisibleFormattingVisibleWithoutModifyingThePayload() {
        val text = "a\r\nb\u202e\tc"
        val snapshot = snapshot(text)
        assertEquals("a\\r\nb\\u202e\\tc", snapshot.preview())
        assertEquals(text, snapshot.text)
        assertTrue(snapshot("a".repeat(4_097)).previewWasShortened)
    }

    @Test fun aTargetExpiresWhenItsScreenOrLockGenerationChanges() {
        var generation: Long? = 14
        val target = TerminalPasteTarget(open = true) { generation }
        assertTrue(target.isCurrent(14))
        generation = null
        assertFalse(target.isCurrent(14))
        generation = 15
        assertFalse(target.isCurrent(14))
        assertTrue(target.isCurrent(15))
        target.invalidate()
        assertFalse(target.isCurrent(15))
        assertNull(TerminalPasteTarget(open = false) { 15 }.currentGeneration())
    }

    @Test fun snippetWarningsIncludeTrailingAndOffscreenLineEndingsButNotLongSingleLines() {
        val longLine = "a".repeat(4_097)
        assertFalse(snapshot(longLine).hasLineEnding)
        for (ending in listOf("\r", "\n", "\r\n")) {
            val script = longLine + ending
            val pending = snapshot(script)
            assertTrue(pending.hasLineEnding)
            assertTrue(pending.previewWasShortened)
            assertEquals(script, pending.text)
        }
    }

    @Test fun snippetLimitAccountsForUtf8AndBothBracketedPasteMarkers() {
        val script = "\u00e9".repeat((TERMINAL_INPUT_BUFFER_BYTES - 12) / 2)
        assertTrue(snapshot(script).fitsInputBuffer)
        assertFalse(snapshot(script + "a").fitsInputBuffer)
    }

    private fun snapshot(text: String) = requireNotNull(TerminalPasteSnapshot.fromText(text))
}
