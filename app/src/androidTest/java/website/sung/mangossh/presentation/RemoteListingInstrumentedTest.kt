package website.sung.mangossh.presentation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import website.sung.mangossh.R
import website.sung.mangossh.session.RemoteFileEntry
import website.sung.mangossh.session.RemoteFileKind

/** A small in-memory browser exercises the actual list, menu, dialog and selection command. */
class RemoteListingInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val items = listOf(
        RemoteFileEntry("notes", "/notes", RemoteFileKind.DIRECTORY),
        RemoteFileEntry("a.txt", "/a.txt", RemoteFileKind.FILE, 10L),
        RemoteFileEntry("b.txt", "/b.txt", RemoteFileKind.FILE, 20L),
    )
    private val initial = RemoteBrowserUiState("local", "Browser", "/", entries = items, truncated = true, isLoading = false)
    private var state by mutableStateOf(initial)
    private fun mount() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1.25f, 1.25f)) {
                MaterialTheme {
                    Box(Modifier.width(320.dp)) {
                        RemoteFileBrowserScreen(state, {}, {}, {}, {}, {}, { _, _, _ -> }, { _, _, _ -> },
                            { _, _, _ -> }, { _, _, _ -> }, {}, {},
                            onSelectAll = { state = state.selectVisiblePaths(state) },
                            onClearSelection = { state = state.copy(selectedPaths = emptySet()) },
                            onListingChange = { state = state.withListingView(it.project(items, 0L)) })
                    }
                }
            }
        }
    }

    private fun menu(action: Int) {
        compose.onNodeWithContentDescription(context.getString(R.string.fm_more)).performClick()
        compose.onNode(hasText(context.getString(action)) and hasClickAction()).performScrollTo().performClick()
    }

    /** A semantic click may succeed through the system keyboard, so check the actual window edge. */
    @Test fun applyStaysAboveTheImeWhileTypingInTheFilterDialog() {
        var applied: RemoteListingOptions? = null
        compose.setContent { MaterialTheme { RemoteListingDialog(initial, { applied = it }, {}) } }
        val field = compose.onNodeWithTag("listing-name")
        field.performTouchInput { click() }
        field.assertIsFocused().performTextInput("txt")
        awaitApplyPosition(imeVisible = true)
        compose.onNodeWithTag("listing-apply").performTouchInput { click() }
        compose.runOnIdle { assertEquals("txt", applied?.name) }
    }

    private fun awaitApplyPosition(imeVisible: Boolean? = null) {
        val apply = compose.onNodeWithTag("listing-apply")
        compose.awaitDialogWindow(apply, imeVisible)
        apply.assertIsDisplayed()
    }

    private fun awaitClosed() {
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("listing-name").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun sortThenSelectOnlyMatchingFilesAndResetWithoutChangingSelection() {
        mount()
        menu(R.string.listing_filter_sort)
        val name = compose.onNodeWithTag("listing-name")
        name.performTextReplacement(".TXT")
        awaitApplyPosition()
        name.assertIsFocused().performImeAction()
        awaitApplyPosition(imeVisible = false)
        compose.onNodeWithTag("listing-order").performScrollTo().performClick()
        compose.onNodeWithTag("listing-order_option_2").performClick()
        compose.onNodeWithTag("listing-descending").performScrollTo().performClick()
        compose.onNodeWithTag("listing-apply").performClick()
        awaitClosed()
        compose.onNodeWithText(context.getString(R.string.remote_file_directory_truncated, items.size)).assertIsDisplayed()
        compose.onNodeWithText("notes").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(items[2], items[1]), state.visibleEntries) }
        menu(R.string.fm_select_all)
        compose.runOnIdle { assertEquals(listOf("/b.txt", "/a.txt"), state.selectedPaths.toList()) }
        compose.onNodeWithTag("listing-reset").performClick()
        compose.onNodeWithText("notes").assertIsDisplayed()
        compose.runOnIdle { assertEquals(setOf("/a.txt", "/b.txt"), state.selectedPaths) }
    }

    @Test fun noMatchAndCancellationKeepTheTruncationNoticeAndDoNotLeakAQueryAcrossDirectories() {
        mount()
        menu(R.string.listing_filter_sort)
        compose.onNodeWithTag("listing-name").performTextReplacement("unavailable")
        awaitApplyPosition()
        compose.onNodeWithTag("listing-apply").performClick()
        awaitClosed()
        compose.onNodeWithText(context.getString(R.string.listing_no_matches)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.remote_file_directory_truncated, items.size)).assertIsDisplayed()
        compose.onNodeWithTag("listing-reset").performClick()
        menu(R.string.listing_filter_sort)
        compose.onNodeWithTag("listing-name").performTextReplacement("edited")
        awaitApplyPosition()
        compose.onNodeWithText(context.getString(R.string.common_cancel)).performClick()
        awaitClosed()
        compose.runOnIdle { assertNull(state.listingView) }
        menu(R.string.listing_filter_sort)
        compose.runOnIdle {
            state = initial.copy(path = "/notes", truncated = false,
                entries = listOf(RemoteFileEntry("nested.md", "/notes/nested.md", RemoteFileKind.FILE)))
        }
        compose.onNodeWithTag("listing-name").assertDoesNotExist()
        compose.onNodeWithTag("remote-breadcrumb-1").assertTextEquals("notes")
        compose.onNodeWithText("nested.md").assertIsDisplayed()
        compose.onNodeWithText("a.txt").assertDoesNotExist()
    }
}
