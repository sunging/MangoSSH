package website.sung.mangossh.domain

/** Device-local commands, unbound until the user chooses a Ctrl+Shift letter. */
enum class TerminalLocalAction(val preferenceValue: String) {
    SEARCH("search"),
    BOTTOM("bottom"),
    RECENT("recent"),
    ;

    companion object {
        /** Ctrl+Shift+V already invokes paste. No plain or AltGr combination is reserved. */
        val letters = ('A'..'Z').filterNot { it == 'V' }
    }
}

/** How the right-alt (AltGr) key behaves in the terminal keyboard handler. */
enum class TerminalRightAltMode(val preferenceValue: String) {
    CHARACTER_MODIFIER("character_modifier"),
    META("meta"),
    ;

    companion object {
        val DEFAULT: TerminalRightAltMode = CHARACTER_MODIFIER

        fun fromPreference(value: String?): TerminalRightAltMode? =
            entries.firstOrNull { it.preferenceValue == value }
    }
}

/** How the backspace/delete keys map to terminal characters. */
enum class TerminalDelKeyMode(val preferenceValue: String) {
    DELETE("delete"),
    BACKSPACE("backspace"),
    ;

    companion object {
        val DEFAULT: TerminalDelKeyMode = DELETE

        fun fromPreference(value: String?): TerminalDelKeyMode? =
            entries.firstOrNull { it.preferenceValue == value }
    }
}

/** Controls when validated terminal clipboard text requires confirmation before delivery. */
enum class TerminalPasteConfirmationMode(val preferenceValue: String) {
    ALWAYS("always"),
    MULTILINE_OR_LARGE("multiline_or_large"),
    NEVER("never"),
    ;

    companion object {
        val DEFAULT: TerminalPasteConfirmationMode = MULTILINE_OR_LARGE

        /** Looks up a persisted value, leaving unrecognized values for the caller to default. */
        fun fromPreference(value: String?): TerminalPasteConfirmationMode? =
            entries.firstOrNull { it.preferenceValue == value }
    }
}

/** Controls whether the terminal shortcut bar starts visible when opening a session. */
enum class TerminalShortcutBarVisibility(val preferenceValue: String) {
    SHOW("show"),
    HIDE_WITH_PHYSICAL_KEYBOARD("hide_with_physical_keyboard"),
    SHOW_WITH_SOFT_KEYBOARD("show_with_soft_keyboard"),
    HIDE("hide"),
    ;

    /** Returns whether the shortcut bar should initially appear for [hardwareKeyboardAttached]. */
    fun initiallyVisible(hardwareKeyboardAttached: Boolean): Boolean = when (this) {
        SHOW -> true
        HIDE_WITH_PHYSICAL_KEYBOARD -> !hardwareKeyboardAttached
        // The session screen shows the bar once the on-screen keyboard opens.
        SHOW_WITH_SOFT_KEYBOARD, HIDE -> false
    }

    companion object {
        val DEFAULT: TerminalShortcutBarVisibility = SHOW

        /** Looks up a persisted value, leaving unrecognized values for the caller to default. */
        fun fromPreference(value: String?): TerminalShortcutBarVisibility? =
            entries.firstOrNull { it.preferenceValue == value }
    }
}

/**
 * User-selectable terminal emulator and input behavior.
 *
 * This is intentionally device-local UI state: it does not contain
 * credentials and is not part of an encrypted profile or portable vault
 * backup. Every default reproduces the app's prior hardcoded behavior, so
 * upgrading installs see no change: [scrollbackLines] matches termlib's old
 * fixed 1000-line buffer, [boldAsBright] and [autoDetectUrls] match the
 * factory defaults MangoSSH already relied on, and [maxPinchZoomScale]
 * matches termlib's old fixed 3x pinch-zoom ceiling.
 *
 * [ctrlEnterSendsLineFeed] is the exception: it defaults to on, so Ctrl+Enter
 * inserts a newline in Claude Code and Codex (both bind Ctrl+J to newline but
 * not Ctrl+Enter) instead of submitting.
 *
 * [startInImmersiveMode] defaults to false and [shortcutBarVisibility] defaults
 * to [TerminalShortcutBarVisibility.SHOW] so existing installs keep seeing the
 * standard terminal chrome until opted in. [volumeKeysAdjustFontSize] defaults
 * to false so hardware volume keys keep controlling system media/ring volume
 * unless the user explicitly opts in.
 */
data class TerminalBehavior(
    val scrollbackLines: Int = DEFAULT_SCROLLBACK_LINES,
    val boldAsBright: Boolean = true,
    val autoDetectUrls: Boolean = true,
    val keepScreenOn: Boolean = false,
    val rightAltMode: TerminalRightAltMode = TerminalRightAltMode.DEFAULT,
    val delKeyMode: TerminalDelKeyMode = TerminalDelKeyMode.DEFAULT,
    val ctrlEnterSendsLineFeed: Boolean = true,
    val maxPinchZoomScale: Float = DEFAULT_MAX_PINCH_ZOOM_SCALE,
    val pasteConfirmationMode: TerminalPasteConfirmationMode = TerminalPasteConfirmationMode.DEFAULT,
    val startInImmersiveMode: Boolean = false,
    val shortcutBarVisibility: TerminalShortcutBarVisibility = TerminalShortcutBarVisibility.DEFAULT,
    val volumeKeysAdjustFontSize: Boolean = false,
    val localShortcuts: Map<TerminalLocalAction, Char> = emptyMap(),
) {
    /**
     * Produces a safe persisted value when preferences are damaged or from a
     * newer app version. Out-of-range values return to their bundled default.
     */
    fun normalized(): TerminalBehavior = copy(
        localShortcuts = buildMap {
            for (action in TerminalLocalAction.entries) {
                val letter = localShortcuts[action] ?: continue
                if (letter in TerminalLocalAction.letters && letter !in values) put(action, letter)
            }
        },
        scrollbackLines = scrollbackLines.takeIf { it in MIN_SCROLLBACK_LINES..MAX_SCROLLBACK_LINES }
            ?: DEFAULT_SCROLLBACK_LINES,
        maxPinchZoomScale = maxPinchZoomScale.takeIf { it in MIN_MAX_PINCH_ZOOM_SCALE..MAX_MAX_PINCH_ZOOM_SCALE }
            ?: DEFAULT_MAX_PINCH_ZOOM_SCALE,
    )

    companion object {
        const val MIN_SCROLLBACK_LINES = 200
        const val MAX_SCROLLBACK_LINES = 10_000
        const val DEFAULT_SCROLLBACK_LINES = 1_000

        /** Discrete choices offered by the UI; the store still accepts any in-range value. */
        val SCROLLBACK_CHOICES = listOf(200, 500, 1_000, 2_500, 5_000, 10_000)

        const val MIN_MAX_PINCH_ZOOM_SCALE = 1.5f
        const val MAX_MAX_PINCH_ZOOM_SCALE = 5f
        const val DEFAULT_MAX_PINCH_ZOOM_SCALE = 3f

        /** Discrete choices offered by the UI; the store still accepts any in-range value. */
        val PINCH_ZOOM_CHOICES = listOf(1.5f, 2f, 3f, 4f, 5f)

        /**
         * [SCROLLBACK_CHOICES] with the persisted [current] value merged in when
         * the store holds an in-range value the list does not offer, such as
         * 1500 lines. See [choicesIncludingCurrent].
         */
        fun scrollbackChoices(current: Int): List<Int> =
            choicesIncludingCurrent(SCROLLBACK_CHOICES, current) {
                it in MIN_SCROLLBACK_LINES..MAX_SCROLLBACK_LINES
            }

        /** [PINCH_ZOOM_CHOICES] with the persisted [current] value merged in; see [scrollbackChoices]. */
        fun pinchZoomChoices(current: Float): List<Float> =
            choicesIncludingCurrent(PINCH_ZOOM_CHOICES, current) {
                it in MIN_MAX_PINCH_ZOOM_SCALE..MAX_MAX_PINCH_ZOOM_SCALE
            }
    }
}
