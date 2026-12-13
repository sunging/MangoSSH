package website.sung.mangossh.presentation

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.connectbot.terminal.ModifierManager
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.VTermKey
import org.connectbot.terminal.dispatchConfiguredKey
import website.sung.mangossh.domain.TerminalBehavior
import website.sung.mangossh.domain.TerminalModifier
import website.sung.mangossh.domain.TerminalShortcutAction
import website.sung.mangossh.domain.TerminalShortcutKey
import website.sung.mangossh.domain.TerminalSpecialKey

/** Session-local, observable implementation of termlib's transient modifier contract. */
@Stable
internal class TerminalModifierState : ModifierManager {
    var activeModifiers: Set<TerminalModifier> by mutableStateOf(emptySet())
        private set

    fun toggle(modifier: TerminalModifier) {
        activeModifiers = if (modifier in activeModifiers) {
            activeModifiers - modifier
        } else {
            activeModifiers + modifier
        }
    }

    fun isActive(modifier: TerminalModifier): Boolean = modifier in activeModifiers

    override fun isCtrlActive(): Boolean = isActive(TerminalModifier.CTRL)

    override fun isAltActive(): Boolean = isActive(TerminalModifier.ALT)

    override fun isShiftActive(): Boolean = isActive(TerminalModifier.SHIFT)

    override fun clearTransients() {
        activeModifiers = emptySet()
    }
}

/** Captures a hold's modifiers once; normal dispatch consumes the global one-shot state. */
internal fun captureTerminalShortcutRepeat(
    action: TerminalShortcutAction,
    modifierState: TerminalModifierState,
): TerminalShortcutAction {
    require(action.isRepeatableArrow())
    val key = (action as TerminalShortcutAction.SpecialKey).key
    return if (modifierState.activeModifiers.isEmpty()) action else TerminalShortcutAction.Chord(
        modifiers = modifierState.activeModifiers.toSet(),
        key = TerminalShortcutKey.Special(key),
    )
}

/**
 * Dispatches one configured action without ever logging its label or payload.
 *
 * Fixed chord modifiers are unioned with the transient toolbar state. A text
 * macro consumes modifiers on its first logical key only; subsequent code
 * points are emitted normally.
 */
internal fun dispatchTerminalShortcut(
    action: TerminalShortcutAction,
    modifierState: TerminalModifierState,
    terminalEmulator: TerminalEmulator,
    behavior: TerminalBehavior,
    target: TerminalPasteTarget? = null,
    onPaste: () -> Unit,
) {
    prepareShortcut(action, modifierState, onPaste) { modifiers ->
        val generation = target?.currentGeneration()
        if (target != null && generation == null) return@prepareShortcut
        terminalEmulator.enqueueKeyBatch(
            canSend = { target == null || (generation != null && target.isCurrent(generation)) },
        ) { terminal ->
            dispatchShortcutKeys(
                action, modifiers,
                dispatchKey = { mask, key ->
                    terminal.dispatchConfiguredKey(
                        mask, key, behavior.delKeyMode.toTermlib(), behavior.ctrlEnterSendsLineFeed,
                    )
                },
                dispatchCharacter = terminal::dispatchCharacter,
            )
        }
    }
}

/** Function-based dispatch seam used to verify terminal output without a live JNI emulator. */
internal fun dispatchTerminalShortcut(
    action: TerminalShortcutAction,
    modifierState: TerminalModifierState,
    dispatchKey: (modifiers: Int, key: Int) -> Unit,
    dispatchCharacter: (modifiers: Int, codePoint: Int) -> Unit,
    onPaste: () -> Unit,
) {
    prepareShortcut(action, modifierState, onPaste) { modifiers ->
        dispatchShortcutKeys(action, modifiers, dispatchKey, dispatchCharacter)
    }
}

/** Consume one-shot state on the caller before a following key can read or change it. */
private inline fun prepareShortcut(
    action: TerminalShortcutAction,
    modifierState: TerminalModifierState,
    onPaste: () -> Unit,
    submit: (Int) -> Unit,
) {
    if (action is TerminalShortcutAction.Modifier) {
        modifierState.toggle(action.modifier)
        return
    }
    val modifiers = modifierState.activeModifiers.modifierMask() or
        ((action as? TerminalShortcutAction.Chord)?.modifiers?.modifierMask() ?: 0)
    modifierState.clearTransients()
    if (action == TerminalShortcutAction.Paste) onPaste() else submit(modifiers)
}

private fun dispatchShortcutKeys(
    action: TerminalShortcutAction,
    modifiers: Int,
    dispatchKey: (Int, Int) -> Unit,
    dispatchCharacter: (Int, Int) -> Unit,
) {
    when (action) {
        is TerminalShortcutAction.Text -> dispatchText(dispatchKey, dispatchCharacter, action.value, modifiers)
        is TerminalShortcutAction.SpecialKey -> dispatchKey(modifiers, action.key.vtermKey())
        is TerminalShortcutAction.Chord -> dispatchShortcutKey(dispatchKey, dispatchCharacter, action.key, modifiers)
        is TerminalShortcutAction.Modifier, TerminalShortcutAction.Paste -> error("Local shortcut cannot emit keys")
    }
}

/**
 * Whether a key event that bubbled up to the session screen unconsumed should be redirected
 * into the terminal as an Escape rather than left to the platform.
 *
 * Android's `Generic.kcm` rewrites an unconsumed ESCAPE into BACK (which opens the
 * leave-session dialog) and, with Ctrl or Alt/Meta held, into MENU or HOME. While a session
 * is interactive Esc always belongs to the shell, so it is claimed here regardless of chord.
 * Every other key is left alone — Tab and the arrow keys must keep driving focus traversal
 * when the surrounding chrome holds focus.
 */
internal fun consumesUnhandledEscape(nativeKeyCode: Int, sessionOpen: Boolean): Boolean =
    sessionOpen && nativeKeyCode == android.view.KeyEvent.KEYCODE_ESCAPE

/**
 * Whether a hardware key chord pastes the clipboard instead of reaching the shell.
 *
 * Android's Paste key and Ctrl+Shift+V both request a clipboard paste. Plain Ctrl+V
 * still reaches the remote program for actions such as vim block selection.
 */
internal fun isTerminalPasteShortcut(nativeKeyCode: Int, ctrl: Boolean, shift: Boolean, alt: Boolean): Boolean =
    nativeKeyCode == android.view.KeyEvent.KEYCODE_PASTE ||
        nativeKeyCode == android.view.KeyEvent.KEYCODE_V && ctrl && shift && !alt

private fun dispatchText(
    dispatchKey: (Int, Int) -> Unit,
    dispatchCharacter: (Int, Int) -> Unit,
    text: String,
    initialModifiers: Int,
) {
    var index = 0
    var modifiers = initialModifiers
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        if (codePoint == '\n'.code || codePoint == '\r'.code) {
            dispatchKey(modifiers, VTermKey.ENTER)
            if (codePoint == '\r'.code && index + 1 < text.length && text[index + 1] == '\n') {
                index += 1
            }
        } else {
            dispatchCharacter(modifiers, shiftedCodePoint(codePoint, modifiers))
        }
        modifiers = 0
        index += Character.charCount(codePoint)
    }
}

private fun dispatchShortcutKey(
    dispatchKey: (Int, Int) -> Unit,
    dispatchCharacter: (Int, Int) -> Unit,
    key: TerminalShortcutKey,
    modifiers: Int,
) {
    when (key) {
        is TerminalShortcutKey.Character -> dispatchCharacter(
            modifiers,
            shiftedCodePoint(key.value.code, modifiers),
        )

        is TerminalShortcutKey.Special -> dispatchKey(modifiers, key.value.vtermKey())
    }
}

private fun Set<TerminalModifier>.modifierMask(): Int = fold(0) { mask, modifier -> mask or modifier.mask }

/** Applies the conventional US-ASCII shifted glyph for configured character buttons. */
private fun shiftedCodePoint(codePoint: Int, modifiers: Int): Int {
    if (modifiers and TerminalModifier.SHIFT.mask == 0 || codePoint !in 0x20..0x7E) return codePoint
    val character = codePoint.toChar()
    return when (character) {
        in 'a'..'z' -> character.uppercaseChar()
        '1' -> '!'
        '2' -> '@'
        '3' -> '#'
        '4' -> '$'
        '5' -> '%'
        '6' -> '^'
        '7' -> '&'
        '8' -> '*'
        '9' -> '('
        '0' -> ')'
        '-' -> '_'
        '=' -> '+'
        '[' -> '{'
        ']' -> '}'
        '\\' -> '|'
        ';' -> ':'
        '\'' -> '"'
        ',' -> '<'
        '.' -> '>'
        '/' -> '?'
        '`' -> '~'
        else -> character
    }.code
}

private fun TerminalSpecialKey.vtermKey(): Int = when (this) {
    TerminalSpecialKey.ESCAPE -> VTermKey.ESCAPE
    TerminalSpecialKey.TAB -> VTermKey.TAB
    TerminalSpecialKey.ENTER -> VTermKey.ENTER
    TerminalSpecialKey.BACKSPACE -> VTermKey.BACKSPACE
    TerminalSpecialKey.DELETE -> VTermKey.DEL
    TerminalSpecialKey.INSERT -> VTermKey.INS
    TerminalSpecialKey.UP -> VTermKey.UP
    TerminalSpecialKey.DOWN -> VTermKey.DOWN
    TerminalSpecialKey.LEFT -> VTermKey.LEFT
    TerminalSpecialKey.RIGHT -> VTermKey.RIGHT
    TerminalSpecialKey.HOME -> VTermKey.HOME
    TerminalSpecialKey.END -> VTermKey.END
    TerminalSpecialKey.PAGE_UP -> VTermKey.PAGEUP
    TerminalSpecialKey.PAGE_DOWN -> VTermKey.PAGEDOWN
    TerminalSpecialKey.F1 -> VTermKey.FUNCTION_1
    TerminalSpecialKey.F2 -> VTermKey.FUNCTION_2
    TerminalSpecialKey.F3 -> VTermKey.FUNCTION_3
    TerminalSpecialKey.F4 -> VTermKey.FUNCTION_4
    TerminalSpecialKey.F5 -> VTermKey.FUNCTION_5
    TerminalSpecialKey.F6 -> VTermKey.FUNCTION_6
    TerminalSpecialKey.F7 -> VTermKey.FUNCTION_7
    TerminalSpecialKey.F8 -> VTermKey.FUNCTION_8
    TerminalSpecialKey.F9 -> VTermKey.FUNCTION_9
    TerminalSpecialKey.F10 -> VTermKey.FUNCTION_10
    TerminalSpecialKey.F11 -> VTermKey.FUNCTION_11
    TerminalSpecialKey.F12 -> VTermKey.FUNCTION_12
}
