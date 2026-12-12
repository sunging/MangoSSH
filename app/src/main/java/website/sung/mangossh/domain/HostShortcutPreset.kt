package website.sung.mangossh.domain

/**
 * Optional device-local key arrangements. A profile can follow the user's live custom layout or
 * override its keys without changing row count, adaptive sizing, visibility or keyboard behavior.
 */
internal enum class HostShortcutPreset {
    GLOBAL, TERMINAL, EDITOR, SHELL;

    fun applyTo(global: TerminalShortcutConfig): TerminalShortcutConfig = when (this) {
        GLOBAL -> global
        TERMINAL -> global.copy(items = TerminalShortcutConfig.defaults().items)
        EDITOR -> global.copy(items = editorKeys)
        SHELL -> global.copy(items = shellKeys)
    }

    companion object {
        private fun item(id: String, action: TerminalShortcutAction) = TerminalShortcutItem("preset-$id", action)
        private fun key(key: TerminalSpecialKey) = item(key.name, TerminalShortcutAction.SpecialKey(key))
        private fun ctrl(character: Char) = item("ctrl-$character", TerminalShortcutAction.Chord(
            setOf(TerminalModifier.CTRL), TerminalShortcutKey.Character(character)))
        private val control = item("control", TerminalShortcutAction.Modifier(TerminalModifier.CTRL))
        private val alt = item("alt", TerminalShortcutAction.Modifier(TerminalModifier.ALT))
        private val paste = item("paste", TerminalShortcutAction.Paste)

        // Row-major layouts keep the arrow cluster together in the first five columns.
        private val editorKeys = listOf(
            key(TerminalSpecialKey.ESCAPE), control, alt, key(TerminalSpecialKey.UP),
            key(TerminalSpecialKey.HOME), key(TerminalSpecialKey.PAGE_UP), ctrl('F'), key(TerminalSpecialKey.BACKSPACE),
            key(TerminalSpecialKey.TAB), paste, key(TerminalSpecialKey.LEFT), key(TerminalSpecialKey.DOWN),
            key(TerminalSpecialKey.RIGHT), key(TerminalSpecialKey.PAGE_DOWN), key(TerminalSpecialKey.END), key(TerminalSpecialKey.DELETE),
        )
        private val shellKeys = listOf(
            control, ctrl('C'), ctrl('R'), key(TerminalSpecialKey.UP), ctrl('A'), ctrl('E'), alt, key(TerminalSpecialKey.TAB),
            paste, ctrl('U'), key(TerminalSpecialKey.LEFT), key(TerminalSpecialKey.DOWN),
            key(TerminalSpecialKey.RIGHT), ctrl('K'), ctrl('L'), key(TerminalSpecialKey.ESCAPE),
        )
    }
}
