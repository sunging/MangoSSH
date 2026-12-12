package website.sung.mangossh.presentation

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import website.sung.mangossh.domain.ConnectionProtocol
import website.sung.mangossh.domain.TerminalBehavior
import website.sung.mangossh.domain.TerminalLocalAction
import website.sung.mangossh.session.SessionKind
import website.sung.mangossh.session.TerminalSessionPhase
import website.sung.mangossh.session.TerminalSessionState

/** Cross-action contracts for the terminal menu, session navigation and adaptive toolbar. */
class TerminalWorkflowTest {
    @Test
    fun visitOrderAndRowOverridesArePerSessionAndAreRetiredOnDisconnect() {
        val visits = TerminalVisits()
            .visit("a").visit("b").visit("c").visit("b")
            .expand("c", true)
        val sessions = listOf(
            session("a"), session("b"), session("c"), session("unseen"),
            session("file", SessionKind.FILE_TRANSFER), session("forward", SessionKind.PORT_FORWARD),
            session("closed").copy(phase = TerminalSessionPhase.CLOSED),
            session("failed").copy(phase = TerminalSessionPhase.FAILED),
        )
        assertEquals(listOf("c", "a", "unseen"), visits.alternatives("b", sessions).map { it.id })
        assertEquals(setOf("c"), visits.expanded)
        val ended = visits.forget("c")
        assertTrue(ended.expanded.isEmpty())
        assertEquals(listOf("b", "a"), ended.recent)
        assertEquals(listOf("a", "unseen"), ended.alternatives("b", sessions.filterNot { it.id == "c" }).map { it.id })
    }

    @Test
    fun localBindingsAreOptInAndCannotClaimPasteAltGrOrUnmodifiedKeys() {
        val ctrlShift = KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON
        assertNull(terminalLocalAction(TerminalBehavior().localShortcuts, KeyEvent.KEYCODE_F, ctrlShift) { 'f'.code })
        val bindings = TerminalBehavior(
            localShortcuts = mapOf(
                TerminalLocalAction.SEARCH to 'F',
                TerminalLocalAction.RECENT to 'F',
                TerminalLocalAction.BOTTOM to 'V',
            ),
        ).normalized().localShortcuts
        assertEquals(mapOf(TerminalLocalAction.SEARCH to 'F'), bindings)
        for (other in listOf(0, KeyEvent.META_CTRL_ON, ctrlShift or KeyEvent.META_ALT_RIGHT_ON, ctrlShift or KeyEvent.META_META_ON)) {
            assertNull(terminalLocalAction(bindings, KeyEvent.KEYCODE_F, other) { 'f'.code })
        }
        assertNull(terminalLocalAction(bindings, KeyEvent.KEYCODE_V, ctrlShift) { 'f'.code })
        assertNull(terminalLocalAction(bindings, KeyEvent.KEYCODE_F, ctrlShift) { 't'.code })
        assertEquals(TerminalLocalAction.SEARCH, terminalLocalAction(bindings, KeyEvent.KEYCODE_F, ctrlShift) { 'f'.code })
    }

    @Test
    fun autoRowsUseTheFullBarBudgetAtBoundaryAndRespectTemporaryAndLegacyModes() {
        val budget = 220 + 40 * MIN_AUTO_TERMINAL_ROWS
        fun compact(space: Int, height: Int = 40) =
            compactTerminalRows(true, false, false, space, 220, height)
        assertFalse(compact(budget))
        assertTrue(compact(budget - 1))
        assertTrue(compact(budget, height = 41))
        assertFalse(compact(budget - 1, height = 39))
        assertFalse(compactTerminalRows(true, true, true, budget - 1, 220, 40))
        assertTrue(compactTerminalRows(false, false, true, budget, 220, 40))
        assertFalse(compactTerminalRows(false, false, false, budget - 1, 220, 40))
    }

    private fun session(id: String, kind: SessionKind = SessionKind.TERMINAL) = TerminalSessionState(
        id, "shared", "Fixture", "example.invalid", ConnectionProtocol.SSH, TerminalSessionPhase.OPEN, kind = kind,
    )
}
