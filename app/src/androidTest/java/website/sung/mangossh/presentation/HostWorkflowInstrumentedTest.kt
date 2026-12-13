package website.sung.mangossh.presentation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import website.sung.mangossh.R
import website.sung.mangossh.data.vault.VaultStatus
import website.sung.mangossh.domain.*

/** Uses synthetic hosts without accessing a vault, real server or global settings. */
class HostWorkflowInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int) = context.getString(id)

    private fun profile() = ConnectionProfile(label = UUID.randomUUID().toString(),
        hostname = UUID.randomUUID().toString() + ".invalid", username = UUID.randomUUID().toString())
    private val first = profile()
    private val second = profile()
    private var hosts by mutableStateOf(listOf(first, second))
    private var favoritesOnly by mutableStateOf(false)
    private val submissions = mutableListOf<List<String>>()

    /** Hold the first card over the second, leaving the gesture open for a vault or filter update. */
    private fun beginSwap() {
        var longPressTimeout = 0L
        compose.setContent {
            longPressTimeout = LocalViewConfiguration.current.longPressTimeoutMillis
            MaterialTheme {
                HostsScreen(
                    hosts = hosts.visibleInHostList("", favoritesOnly), hasAnyHost = true,
                    favoritesOnly = favoritesOnly, reorderable = !favoritesOnly,
                    sessions = emptyList(), vaultStatus = VaultStatus.Ready,
                    onEditHost = {}, onRemoveHost = {}, onConnectHost = { error("Unexpected connection") },
                    onBrowseHostFiles = {}, onOpenSession = {}, onDisconnectSession = {},
                    onReorderHosts = { submissions += it }, onMoveHost = { _, _ -> }, onMoveHostToTop = {},
                )
            }
        }
        fun centerOf(host: ConnectionProfile) =
            compose.onNodeWithText(host.label).fetchSemanticsNode().boundsInRoot.center
        val distance = centerOf(second) - centerOf(first)
        compose.onNodeWithText(first.label).performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(longPressTimeout + 100)
        compose.onRoot().performTouchInput { moveBy(distance) }
        assertTrue(centerOf(second).y < centerOf(first).y)
    }

    @Test fun deletionDuringDragRemovesTheCardAndRejectsTheStaleOrder() {
        beginSwap()
        compose.runOnIdle { hosts = listOf(first) }
        compose.waitForIdle()
        compose.onRoot().performTouchInput { up() }
        compose.onNodeWithText(second.label).assertDoesNotExist()
        compose.onNodeWithText(first.label).assertIsDisplayed()
        compose.runOnIdle { assertTrue(submissions.isEmpty()) }
    }

    @Test fun favoriteUpdateDuringDragSurvivesAValidReorder() {
        beginSwap()
        compose.runOnIdle { hosts = listOf(first.copy(favorite = true), second) }
        compose.onNode(hasText(first.label) and hasStateDescription(text(R.string.host_favorite_state))).assertIsDisplayed()
        compose.onRoot().performTouchInput { up() }
        compose.runOnIdle { assertEquals(listOf(listOf(second.id, first.id)), submissions) }
    }

    @Test fun enablingFavoritesDuringDragRestoresTheSourceOrderEvenIfAllHostsMatch() {
        hosts = hosts.map { it.copy(favorite = true) }
        beginSwap()
        compose.runOnIdle { favoritesOnly = true }
        compose.waitForIdle()
        compose.onRoot().performTouchInput { up() }
        val a = compose.onNodeWithText(first.label).fetchSemanticsNode().boundsInRoot
        val b = compose.onNodeWithText(second.label).fetchSemanticsNode().boundsInRoot
        assertTrue(a.top < b.top)
        compose.runOnIdle { assertTrue(submissions.isEmpty()) }
    }

    @Test fun cancellingDragKeepsUpdatedFieldsAndRestoresTheSourceOrder() {
        beginSwap()
        compose.runOnIdle { hosts = listOf(first.copy(favorite = true), second) }
        compose.waitForIdle()
        compose.onRoot().performTouchInput { cancel() }
        compose.onNode(hasText(first.label) and hasStateDescription(text(R.string.host_favorite_state))).assertIsDisplayed()
        val a = compose.onNodeWithText(first.label).fetchSemanticsNode().boundsInRoot
        val b = compose.onNodeWithText(second.label).fetchSemanticsNode().boundsInRoot
        assertTrue(a.top < b.top)
        compose.runOnIdle { assertTrue(submissions.isEmpty()) }
    }

    @Test fun favoriteMenuAndPresetDoNotConnectAndRemovingLastFavoriteLeavesAnExit() {
        var host by mutableStateOf(ConnectionProfile(label = UUID.randomUUID().toString(),
            hostname = UUID.randomUUID().toString() + ".invalid", username = UUID.randomUUID().toString()))
        var favorites by mutableStateOf(false)
        var preset by mutableStateOf(HostShortcutPreset.GLOBAL)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.width(320.dp)) {
                    HostSortMenu(HostSortMode.MANUAL, { error("Unexpected sort") }, favorites) { favorites = it }
                    if (favorites) ActiveFavoritesFilter { favorites = false }
                    HostsScreen(
                        hosts = listOf(host).visibleInHostList("", favorites), hasAnyHost = true,
                        reorderable = !favorites, sessions = emptyList(), vaultStatus = VaultStatus.Ready,
                        onEditHost = {}, onRemoveHost = {}, onConnectHost = { error("Unexpected connection") },
                        onBrowseHostFiles = {}, onOpenSession = {}, onDisconnectSession = {},
                        onReorderHosts = { error("Unexpected reorder") }, onMoveHost = { _, _ -> }, onMoveHostToTop = {},
                        favoritesOnly = favorites, presets = mapOf(host.id to preset),
                        onSetFavorite = { id, value -> check(id == host.id); host = host.copy(favorite = value) },
                        onSetPreset = { id, value -> check(id == host.id); preset = value },
                    )
                }
            }
        }
        fun openMenu() = compose.onNodeWithContentDescription(context.getString(R.string.ui_host_actions, host.label))
            .performClick()
        fun marker() = compose.onNode(hasStateDescription(text(R.string.host_favorite_state)), useUnmergedTree = true)
        fun title() = compose.onNodeWithText(host.label, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        marker().assertDoesNotExist()
        val unstarredTitle = title()
        openMenu()
        compose.onNodeWithText(text(R.string.host_star)).performClick()
        compose.runOnIdle { assertTrue(host.favorite) }
        compose.onNodeWithText(text(R.string.host_star)).assertDoesNotExist()
        marker().assertIsDisplayed().assertHasNoClickAction().assertWidthIsEqualTo(16.dp)
        val star = marker().fetchSemanticsNode().boundsInRoot
        val longTitle = title()
        assertEquals(unstarredTitle.left, longTitle.left, 1f)
        assertTrue(longTitle.right < star.left && star.right <= unstarredTitle.right + 1f)
        compose.runOnIdle { host = host.copy(label = "Dev") }
        val shortTitle = title()
        val gap = marker().fetchSemanticsNode().boundsInRoot.left - shortTitle.right
        assertEquals(with(compose.density) { 6.dp.toPx() }, gap, 1f)
        compose.onNodeWithContentDescription(text(R.string.ui_sort_hosts)).performClick()
        compose.onNodeWithText(text(R.string.host_favorites_only)).performClick()
        openMenu()
        compose.onNodeWithText(text(R.string.common_move_down)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.host_shortcut_preset)).performClick()
        compose.onNodeWithTag("host-preset-EDITOR").performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.common_save)).performClick()
        compose.runOnIdle { assertEquals(HostShortcutPreset.EDITOR, preset) }
        openMenu()
        compose.onNodeWithText(text(R.string.host_unstar)).performClick()
        compose.onNodeWithText(text(R.string.host_favorites_empty)).assertIsDisplayed()
        compose.onNodeWithTag("host-clear-favorites-filter").performClick()
        compose.onNodeWithText(host.label).assertIsDisplayed()
        marker().assertDoesNotExist()
        openMenu()
        compose.onNodeWithText(text(R.string.host_star)).assertIsDisplayed()
    }
}
