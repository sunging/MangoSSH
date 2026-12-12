package website.sung.mangossh.domain

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class HostWorkflowTest {
    @Test fun favoritesIntersectSearchAndKeepTheSelectedOrder() {
        val all = List(5) { index ->
            ConnectionProfile(label = "Item $index", hostname = UUID.randomUUID().toString() + ".invalid",
                username = UUID.randomUUID().toString(), favorite = index % 2 == 0, position = 4 - index,
                lastConnectedAtEpochMillis = index.toLong(), connectionCount = index % 3)
        }
        for (mode in HostSortMode.entries) {
            val ordered = all.sortedWith(mode.comparator())
            assertEquals(ordered.filter { it.favorite }, ordered.visibleInHostList("ITEM", true))
            assertEquals(listOf(all[2]), ordered.visibleInHostList("item 2", true))
            assertTrue(ordered.visibleInHostList("item 1", true).isEmpty())
            assertEquals(ordered, ordered.visibleInHostList("", false))
            assertFalse(mode.canReorder("ITEM", false))
            assertFalse(mode.canReorder("", true))
            assertEquals(mode == HostSortMode.MANUAL, mode.canReorder("", false))
        }
    }

    @Test fun allPresetsKeepRowPolicyAndNeverMutateTheCustomLayout() {
        for (global in listOf(TerminalShortcutConfig(emptyList(), 1), TerminalShortcutConfig(emptyList(), 2, true))) {
            for (preset in HostShortcutPreset.entries) {
                val resolved = preset.applyTo(global)
                assertTrue(resolved.isValid())
                assertEquals(global.rowCount, resolved.rowCount)
                assertEquals(global.autoCompact, resolved.autoCompact)
                if (preset == HostShortcutPreset.GLOBAL) assertSame(global, resolved)
                else assertTrue(resolved.items.isNotEmpty())
            }
            assertTrue(global.items.isEmpty())
            assertNotEquals(HostShortcutPreset.EDITOR.applyTo(global), HostShortcutPreset.SHELL.applyTo(global))
            assertEquals(TerminalShortcutConfig.defaults().items, HostShortcutPreset.TERMINAL.applyTo(global).items)
        }
    }
}
