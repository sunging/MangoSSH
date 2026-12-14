package website.sung.mangossh.presentation

import android.view.KeyEvent
import website.sung.mangossh.domain.TerminalRightAltMode

/**
 * Shared bounds matching termlib's default pinch-to-zoom range (`6.sp..30.sp`),
 * so keyboard, mouse-wheel, and pinch zoom obey identical limits.
 */
internal const val TERMINAL_SESSION_MIN_FONT_SIZE_SP = 6
internal const val TERMINAL_SESSION_MAX_FONT_SIZE_SP = 30

/** A session-local text zoom adjustment requested by a key chord, volume key, or wheel. */
internal enum class TerminalZoomAction {
    ZOOM_IN,
    ZOOM_OUT,
    RESET,
}

/**
 * Uses the hardware event's modifiers and keyboard layout. Sticky shortcut-bar modifiers
 * never trigger zoom, and Shift remains effective (e.g. Shift+0 produces '=' in German).
 */
internal fun terminalZoomActionForKey(
    event: KeyEvent,
    volumeKeysZoom: Boolean,
    rightAltMode: TerminalRightAltMode,
): TerminalZoomAction? = terminalZoomActionForKey(
    event.keyCode,
    event.metaState,
    volumeKeysZoom,
    rightAltMode,
) { event.getUnicodeChar(it) }

internal inline fun terminalZoomActionForKey(
    keyCode: Int,
    metaState: Int,
    volumeKeysZoom: Boolean,
    rightAltMode: TerminalRightAltMode,
    unicodeChar: (Int) -> Int,
): TerminalZoomAction? {
    when (keyCode) {
        KeyEvent.KEYCODE_ZOOM_IN -> return TerminalZoomAction.ZOOM_IN
        KeyEvent.KEYCODE_ZOOM_OUT -> return TerminalZoomAction.ZOOM_OUT
        KeyEvent.KEYCODE_VOLUME_UP -> return if (volumeKeysZoom) TerminalZoomAction.ZOOM_IN else null
        KeyEvent.KEYCODE_VOLUME_DOWN -> return if (volumeKeysZoom) TerminalZoomAction.ZOOM_OUT else null
    }

    if (metaState and KeyEvent.META_CTRL_MASK == 0 || metaState and KeyEvent.META_ALT_MASK == 0) return null
    if (metaState and KeyEvent.META_META_MASK != 0) return null
    val rightAltOnly = metaState and KeyEvent.META_ALT_RIGHT_ON != 0 && metaState and KeyEvent.META_ALT_LEFT_ON == 0
    if (rightAltOnly && rightAltMode == TerminalRightAltMode.CHARACTER_MODIFIER) return null

    when (keyCode) {
        KeyEvent.KEYCODE_NUMPAD_ADD -> return TerminalZoomAction.ZOOM_IN
        KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> return TerminalZoomAction.ZOOM_OUT
        KeyEvent.KEYCODE_NUMPAD_0 -> return TerminalZoomAction.RESET
    }

    val layoutState = metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK).inv()
    return when (unicodeChar(layoutState)) {
        '='.code, '+'.code -> TerminalZoomAction.ZOOM_IN
        '-'.code -> TerminalZoomAction.ZOOM_OUT
        '0'.code -> TerminalZoomAction.RESET
        else -> null
    }
}

/** Applies a signed step count to [currentSp], clamped to the session zoom bounds. */
internal fun stepSessionFontSize(currentSp: Int, deltaSteps: Int): Int =
    (currentSp + deltaSteps).coerceIn(
        TERMINAL_SESSION_MIN_FONT_SIZE_SP,
        TERMINAL_SESSION_MAX_FONT_SIZE_SP,
    )

/**
 * Computes the next session-local font size in sp for [action].
 *
 * [TerminalZoomAction.RESET] returns the global [baseSp] (clamped to session bounds) rather
 * than clearing the override, matching the session menu's reset-zoom behavior.
 */
internal fun nextSessionFontSize(
    currentSp: Int,
    baseSp: Int,
    action: TerminalZoomAction,
): Int = when (action) {
    TerminalZoomAction.ZOOM_IN -> stepSessionFontSize(currentSp, +1)
    TerminalZoomAction.ZOOM_OUT -> stepSessionFontSize(currentSp, -1)
    TerminalZoomAction.RESET -> baseSp.coerceIn(
        TERMINAL_SESSION_MIN_FONT_SIZE_SP,
        TERMINAL_SESSION_MAX_FONT_SIZE_SP,
    )
}

/**
 * Accumulates Compose scroll deltas into whole zoom steps so high-resolution mice and
 * trackpads zoom smoothly without losing fractional ticks or over-reacting to jitter.
 */
internal class TerminalWheelZoomAccumulator {
    private var pendingSteps = 0f

    /**
     * Adds Compose's vertical [deltaY] (negative = wheel up = zoom in) and returns the signed
     * whole zoom steps reached, preserving any fractional remainder.
     */
    fun consume(deltaY: Float): Int {
        if (!deltaY.isFinite() || deltaY == 0f) return 0
        pendingSteps += -deltaY
        val wholeSteps = pendingSteps.toInt()
        pendingSteps -= wholeSteps
        return wholeSteps
    }

    /** Drops any fractional remainder (e.g. after a non-Ctrl scroll). */
    fun reset() {
        pendingSteps = 0f
    }
}
