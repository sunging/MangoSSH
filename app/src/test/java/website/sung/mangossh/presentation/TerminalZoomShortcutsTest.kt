package website.sung.mangossh.presentation

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import website.sung.mangossh.domain.TerminalRightAltMode

class TerminalZoomShortcutsTest {
    private val ctrlAlt = KeyEvent.META_CTRL_ON or KeyEvent.META_ALT_ON
    private val shift = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON

    private fun chord(
        keyCode: Int,
        glyph: Char,
        modifiers: Int = ctrlAlt,
        rightAltMode: TerminalRightAltMode = TerminalRightAltMode.DEFAULT,
    ) = terminalZoomActionForKey(keyCode, modifiers, false, rightAltMode) { glyph.code }

    @Test
    fun germanLayoutUsesShiftZeroForEqualsAndRightBracketForPlus() {
        val modifiers = ctrlAlt or KeyEvent.META_CTRL_RIGHT_ON or KeyEvent.META_ALT_LEFT_ON
        fun zeroKey(metaState: Int) = terminalZoomActionForKey(
            KeyEvent.KEYCODE_0, metaState, false, TerminalRightAltMode.DEFAULT,
        ) { layoutState ->
            assertEquals(metaState and shift, layoutState)
            if (layoutState and KeyEvent.META_SHIFT_ON != 0) '='.code else '0'.code
        }

        assertEquals(TerminalZoomAction.RESET, zeroKey(modifiers))
        assertEquals(TerminalZoomAction.ZOOM_IN, zeroKey(modifiers or shift))
        assertEquals(TerminalZoomAction.ZOOM_IN, chord(KeyEvent.KEYCODE_RIGHT_BRACKET, '+'))
        assertEquals(TerminalZoomAction.ZOOM_OUT, chord(KeyEvent.KEYCODE_MINUS, '-'))
        assertNull(chord(KeyEvent.KEYCODE_PLUS, '<'))
        assertNull(chord(KeyEvent.KEYCODE_SLASH, 'ß'))
        assertNull(chord(KeyEvent.KEYCODE_EQUALS, '\u0000'))
    }

    @Test
    fun usLayoutLeavesUnrelatedShiftedPunctuationForTheShell() {
        assertEquals(TerminalZoomAction.ZOOM_IN, chord(KeyEvent.KEYCODE_EQUALS, '='))
        assertEquals(TerminalZoomAction.ZOOM_IN, chord(KeyEvent.KEYCODE_EQUALS, '+', ctrlAlt or shift))
        assertEquals(TerminalZoomAction.ZOOM_OUT, chord(KeyEvent.KEYCODE_MINUS, '-'))
        assertEquals(TerminalZoomAction.RESET, chord(KeyEvent.KEYCODE_0, '0'))
        assertNull(chord(KeyEvent.KEYCODE_0, ')', ctrlAlt or shift))
        assertNull(chord(KeyEvent.KEYCODE_MINUS, '_', ctrlAlt or shift))
        assertNull(chord(KeyEvent.KEYCODE_A, 'a'))
    }

    @Test
    fun missingModifierOrMetaLeavesKeysForTheShell() {
        listOf(0, KeyEvent.META_CTRL_ON, KeyEvent.META_ALT_ON, ctrlAlt or KeyEvent.META_META_ON).forEach {
            assertNull(chord(KeyEvent.KEYCODE_EQUALS, '=', it))
            assertNull(chord(KeyEvent.KEYCODE_NUMPAD_ADD, '+', it))
        }
    }

    @Test
    fun rightAltOnlyActsAsShortcutModifierInMetaMode() {
        val rightAlt = ctrlAlt or KeyEvent.META_ALT_RIGHT_ON
        assertNull(chord(KeyEvent.KEYCODE_EQUALS, '=', rightAlt))
        assertEquals(
            TerminalZoomAction.ZOOM_IN,
            chord(KeyEvent.KEYCODE_EQUALS, '=', rightAlt, TerminalRightAltMode.META),
        )
    }

    @Test
    fun dedicatedZoomKeysAndCtrlAltNumpadNeedNoLayoutLookup() {
        assertEquals(TerminalZoomAction.ZOOM_IN, dedicatedKey(KeyEvent.KEYCODE_ZOOM_IN))
        assertEquals(TerminalZoomAction.ZOOM_OUT, dedicatedKey(KeyEvent.KEYCODE_ZOOM_OUT))
        assertEquals(TerminalZoomAction.ZOOM_IN, dedicatedKey(KeyEvent.KEYCODE_NUMPAD_ADD, ctrlAlt))
        assertEquals(TerminalZoomAction.ZOOM_OUT, dedicatedKey(KeyEvent.KEYCODE_NUMPAD_SUBTRACT, ctrlAlt))
        assertEquals(TerminalZoomAction.RESET, dedicatedKey(KeyEvent.KEYCODE_NUMPAD_0, ctrlAlt))
    }

    @Test
    fun volumeKeysRequireOptInSetting() {
        assertNull(dedicatedKey(KeyEvent.KEYCODE_VOLUME_UP))
        assertNull(dedicatedKey(KeyEvent.KEYCODE_VOLUME_DOWN))
        assertEquals(TerminalZoomAction.ZOOM_IN, dedicatedKey(KeyEvent.KEYCODE_VOLUME_UP, volumeKeysZoom = true))
        assertEquals(TerminalZoomAction.ZOOM_OUT, dedicatedKey(KeyEvent.KEYCODE_VOLUME_DOWN, volumeKeysZoom = true))
    }

    private fun dedicatedKey(keyCode: Int, modifiers: Int = 0, volumeKeysZoom: Boolean = false) =
        terminalZoomActionForKey(keyCode, modifiers, volumeKeysZoom, TerminalRightAltMode.DEFAULT) {
            error("Dedicated keys must not require a character lookup")
        }

    @Test
    fun nextSessionFontSizeClampsToBoundsAndResetsToBase() {
        assertEquals(13, nextSessionFontSize(currentSp = 12, baseSp = 12, action = TerminalZoomAction.ZOOM_IN))
        assertEquals(11, nextSessionFontSize(currentSp = 12, baseSp = 12, action = TerminalZoomAction.ZOOM_OUT))

        assertEquals(
            TERMINAL_SESSION_MAX_FONT_SIZE_SP,
            nextSessionFontSize(
                currentSp = TERMINAL_SESSION_MAX_FONT_SIZE_SP,
                baseSp = 12,
                action = TerminalZoomAction.ZOOM_IN,
            ),
        )
        assertEquals(
            TERMINAL_SESSION_MIN_FONT_SIZE_SP,
            nextSessionFontSize(
                currentSp = TERMINAL_SESSION_MIN_FONT_SIZE_SP,
                baseSp = 12,
                action = TerminalZoomAction.ZOOM_OUT,
            ),
        )

        assertEquals(14, nextSessionFontSize(currentSp = 22, baseSp = 14, action = TerminalZoomAction.RESET))
        assertEquals(
            TERMINAL_SESSION_MIN_FONT_SIZE_SP,
            nextSessionFontSize(currentSp = 12, baseSp = 2, action = TerminalZoomAction.RESET),
        )
        assertEquals(
            TERMINAL_SESSION_MAX_FONT_SIZE_SP,
            nextSessionFontSize(currentSp = 12, baseSp = 40, action = TerminalZoomAction.RESET),
        )
    }

    @Test
    fun stepSessionFontSizeAppliesMultiStepDeltasAndClamps() {
        assertEquals(15, stepSessionFontSize(currentSp = 12, deltaSteps = 3))
        assertEquals(9, stepSessionFontSize(currentSp = 12, deltaSteps = -3))
        assertEquals(TERMINAL_SESSION_MAX_FONT_SIZE_SP, stepSessionFontSize(currentSp = 28, deltaSteps = 5))
        assertEquals(TERMINAL_SESSION_MIN_FONT_SIZE_SP, stepSessionFontSize(currentSp = 8, deltaSteps = -5))
    }

    @Test
    fun wheelZoomAccumulatorConvertsFractionalDeltasAndResets() {
        val accumulator = TerminalWheelZoomAccumulator()

        assertEquals(1, accumulator.consume(-1f))
        assertEquals(-1, accumulator.consume(1f))

        assertEquals(0, accumulator.consume(-0.4f))
        assertEquals(0, accumulator.consume(-0.4f))
        assertEquals(1, accumulator.consume(-0.4f))
        // 0.2 remainder remains, so -0.8 more reaches +1 cleanly.
        assertEquals(1, accumulator.consume(-0.8f))

        // Reversal jitter cancels pending partial step without jumping.
        assertEquals(0, accumulator.consume(-0.4f))
        assertEquals(0, accumulator.consume(0.4f))

        // Non-finite inputs are ignored without corrupting state.
        assertEquals(0, accumulator.consume(Float.NaN))
        assertEquals(0, accumulator.consume(Float.POSITIVE_INFINITY))
        assertEquals(0, accumulator.consume(Float.NEGATIVE_INFINITY))
        assertEquals(1, accumulator.consume(-1f))

        assertEquals(0, accumulator.consume(-0.6f))
        accumulator.reset()
        assertEquals(0, accumulator.consume(-0.5f))
    }
}
