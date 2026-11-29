// Added by MangoSSH to verify wide-cell scrollback restoration writes CellData.WIDTH.
package org.connectbot.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

/** Unit tests guarding wire layout offsets used by [TerminalEmulatorImpl]. */
class CellDataWidthOffsetTest {
    @Test
    fun widthOffsetMatchesCodePointArrayLayout() {
        assertEquals(CellData.CODE_POINTS * 4, CellData.WIDTH)
        assertEquals(64, CellData.WIDTH)
    }
}
