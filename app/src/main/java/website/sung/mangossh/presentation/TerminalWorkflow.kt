package website.sung.mangossh.presentation

import android.view.KeyEvent
import website.sung.mangossh.domain.HostShortcutPreset
import website.sung.mangossh.domain.TerminalLocalAction
import website.sung.mangossh.session.EndedTerminalRecord
import website.sung.mangossh.session.SessionEndReason
import website.sung.mangossh.session.SessionKind
import website.sung.mangossh.session.TerminalSessionPhase
import website.sung.mangossh.session.TerminalSessionState

/** Only live terminal transports can become switch targets. Never open a transfer or forwarding carrier. */
internal fun TerminalSessionState.canSwitchToTerminal(): Boolean =
    kind == SessionKind.TERMINAL && phase != TerminalSessionPhase.CLOSED && phase != TerminalSessionPhase.FAILED

/** Ephemeral UI preferences keyed by session identity, never by reusable profile identity. */
internal data class TerminalVisits(
    val recent: List<String> = emptyList(),
    val expanded: Set<String> = emptySet(),
    val presetOverrides: Map<String, HostShortcutPreset> = emptyMap(),
) {
    fun visit(id: String) = copy(recent = listOf(id) + (recent - id))

    fun forget(id: String) = copy(recent = recent - id, expanded = expanded - id)

    /** An absent override follows the host, whereas GLOBAL explicitly bypasses the host default. */
    fun withPreset(id: String, preset: HostShortcutPreset?) = copy(
        presetOverrides = if (preset == null) presetOverrides - id else presetOverrides + (id to preset),
    )

    /** A dropped terminal can be reconnected from history. Explicit closes must forget the preset. */
    fun retainPresets(live: List<TerminalSessionState>, ended: List<EndedTerminalRecord>): TerminalVisits {
        if (presetOverrides.isEmpty()) return this
        return copy(presetOverrides = presetOverrides.filterKeys { id ->
            val record = ended.firstOrNull { it.session.id == id }
            if (record != null) record.reason != SessionEndReason.USER_REQUEST
            else live.any { it.id == id && it.kind == SessionKind.TERMINAL }
        })
    }

    fun expand(id: String, show: Boolean) = copy(expanded = if (show) expanded + id else expanded - id)

    /** Unvisited terminals follow the actual visit history in the session list's stable order. */
    fun alternatives(current: String, sessions: List<TerminalSessionState>): List<TerminalSessionState> {
        val order = recent.withIndex().associate { it.value to it.index }
        return sessions.filter { it.id != current && it.canSwitchToTerminal() }
            .sortedBy { order[it.id] ?: Int.MAX_VALUE }
    }
}

/**
 * Only explicit Ctrl+Shift bindings may divert physical letter keys. Leave paste, AltGr,
 * Meta, dead keys, sticky toolbar modifiers and every unassigned chord to existing handlers.
 */
internal inline fun terminalLocalAction(
    bindings: Map<TerminalLocalAction, Char>,
    code: Int,
    metaState: Int,
    unmodifiedCharacter: () -> Int,
): TerminalLocalAction? {
    if (bindings.isEmpty() || code !in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z ||
        code == KeyEvent.KEYCODE_V || metaState and KeyEvent.META_CTRL_MASK == 0 ||
        metaState and KeyEvent.META_SHIFT_MASK == 0 ||
        metaState and (KeyEvent.META_ALT_MASK or KeyEvent.META_META_MASK) != 0
    ) return null
    val scalar = unmodifiedCharacter()
    if (scalar !in 1..Char.MAX_VALUE.code) return null
    val letter = scalar.toChar().uppercaseChar()
    return bindings.entries.firstOrNull { it.value == letter }?.key
}

/** A two-row toolbar should leave enough room for at least twelve terminal lines in auto mode. */
internal const val MIN_AUTO_TERMINAL_ROWS = 12

/**
 * Always test the hypothetical two-row layout against the same total space. Using the
 * emulator's current row count here would oscillate when folding frees the missing rows.
 */
internal fun compactTerminalRows(
    autoCompact: Boolean,
    expanded: Boolean,
    legacyCompact: Boolean,
    availablePx: Int,
    twoRowBarPx: Int,
    cellHeightPx: Int,
): Boolean {
    if (!autoCompact) return legacyCompact
    if (expanded) return false
    if (availablePx <= 0 || cellHeightPx <= 0) return legacyCompact
    return (availablePx - twoRowBarPx) / cellHeightPx < MIN_AUTO_TERMINAL_ROWS
}
