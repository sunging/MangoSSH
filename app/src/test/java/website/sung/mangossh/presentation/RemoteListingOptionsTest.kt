package website.sung.mangossh.presentation

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import website.sung.mangossh.session.MAX_REMOTE_DIRECTORY_ENTRIES
import website.sung.mangossh.session.RemoteDirectoryListing
import website.sung.mangossh.session.RemoteFileEntry
import website.sung.mangossh.session.RemoteFileKind
import website.sung.mangossh.session.RemoteFilePaths

/** No server calls. The fixture is the exact list the browser is allowed to act on. */
class RemoteListingOptionsTest {
    private val now = 10_000_000L
    private val mib = 1L shl 20
    private val folder = RemoteFileEntry("Logs", "/Logs", RemoteFileKind.DIRECTORY)
    private val large = RemoteFileEntry("z.LOG", "/z.LOG", RemoteFileKind.FILE, 10 * mib, now - 86_400L)
    private val small = RemoteFileEntry("a.log", "/a.log", RemoteFileKind.FILE, 500, now)
    private val link = RemoteFileEntry("current", "/current", RemoteFileKind.SYMLINK, -1, 10L)
    private val entries = RemoteFilePaths.sortForDisplay(listOf(link, small, large, folder))
    private fun visible(options: RemoteListingOptions) = options.project(entries, now)?.entries ?: entries

    @Test fun filtersComposeWithoutChangingTheLoadedDirectory() {
        val original = entries.toList()
        val options = RemoteListingOptions(name = "lOG", kind = RemoteFileKind.FILE,
            size = ListingSize.TEN_TO_HUNDRED, modified = ListingAge.DAY)
        assertEquals(listOf(large), visible(options))
        assertEquals(listOf(small), visible(options.copy(size = ListingSize.BELOW_MIB)))
        assertEquals(emptyList<RemoteFileEntry>(), visible(options.copy(modified = ListingAge.OLDER)))
        assertNull(RemoteListingOptions().project(entries, now))
        assertEquals(original, entries)
    }

    @Test fun rangesAreUnambiguousAndUnknownMetadataNeverMeansZero() {
        listOf(null to ListingSize.UNKNOWN, -1L to ListingSize.UNKNOWN, 0L to ListingSize.BELOW_MIB,
            mib - 1 to ListingSize.BELOW_MIB, mib to ListingSize.ONE_TO_TEN, 10 * mib to ListingSize.TEN_TO_HUNDRED,
            100 * mib to ListingSize.HUNDRED_OR_MORE, Long.MAX_VALUE to ListingSize.HUNDRED_OR_MORE)
            .forEach { (size, band) ->
                assertEquals(listOf(ListingSize.ANY, band), ListingSize.entries.filter { it.includes(size) })
            }
        assertTrue(ListingAge.MONTH.includes(now - 30 * 86_400L, now))
        assertFalse(ListingAge.OLDER.includes(now - 30 * 86_400L, now))
        assertTrue(ListingAge.OLDER.includes(Long.MIN_VALUE, now))
        assertFalse(ListingAge.DAY.includes(Long.MAX_VALUE, now))
        assertTrue(ListingAge.UNKNOWN.includes(null, now))
        assertFalse(ListingAge.WEEK.includes(null, now))
    }

    @Test fun sortingIsStableWithUnknownValuesLastInEitherDirection() {
        assertEquals(listOf(folder, large, link, small), visible(RemoteListingOptions(descending = true)))
        assertEquals(listOf(folder, small, large, link), visible(RemoteListingOptions(sort = ListingSort.KIND)))
        val bySize = RemoteListingOptions(sort = ListingSort.SIZE)
        assertEquals(listOf(small, large, link, folder), visible(bySize))
        assertEquals(listOf(large, small, link, folder), visible(bySize.copy(descending = true)))
        assertEquals(listOf(small, large, link, folder),
            visible(RemoteListingOptions(sort = ListingSort.MODIFIED, descending = true)))
    }

    @Test fun changingViewDropsHiddenSelectionsAndRejectsStaleBulkActions() {
        val original = RemoteBrowserUiState("session", "Browser", "/", entries = entries, isLoading = false,
            truncated = true, selectedPaths = setOf(folder.path, large.path))
        val filtered = original.withListingView(RemoteListingOptions(kind = RemoteFileKind.FILE).project(entries, now))
        assertEquals(setOf(large.path), filtered.selectedPaths)
        assertEquals(listOf(small.path, large.path), filtered.selectVisiblePaths(filtered).selectedPaths.toList())
        assertSame(filtered, filtered.selectVisiblePaths(original))
        val refreshed = filtered.copy(entries = entries.toMutableList(), selectedPaths = emptySet())
        for (replacement in listOf(refreshed, filtered.copy(path = "/next"), filtered.copy(sessionId = "new"),
            filtered.copy(isLoading = true), filtered.copy(isConnecting = true))) {
            assertSame(replacement, replacement.selectVisiblePaths(filtered))
        }
        assertEquals(setOf(large.path), filtered.withListingView(null).selectedPaths)
        assertTrue(filtered.truncated)
    }

    @Test fun equalRefreshStillReplacesTheDisplayedSnapshotWhenLoadingWasMissed() {
        val listing = RemoteDirectoryListing("session", "/", entries)
        val original = RemoteBrowserUiState("session", "Browser", "/").withLoadedListing(listing, null)
        for (loaded in listOf(entries.toMutableList(), entries)) {
            // A stopped collector sees only the final state, with no intervening loading indicator.
            val displayed = MutableStateFlow(original)
            val refreshed = original.copy(isLoading = true).withLoadedListing(listing.copy(entries = loaded), null)
            displayed.value = refreshed
            assertSame(refreshed, displayed.value)
            assertFalse(refreshed.isCurrentListing(original))
            assertSame(refreshed, refreshed.selectVisiblePaths(original))
            assertTrue(refreshed.isCurrentListing(displayed.value))
            assertEquals(entries.map { it.path }, refreshed.selectVisiblePaths(displayed.value).selectedPaths.toList())
        }
    }

    @Test fun bulkSelectionAtTheLimitCannotReachAnUnloadedEntry() {
        val loaded = List(MAX_REMOTE_DIRECTORY_ENTRIES) { i -> small.copy(name = "$i", path = "/$i", sizeBytes = i.toLong()) }
        val view = RemoteListingOptions(name = "499", sort = ListingSort.SIZE, descending = true).project(loaded, now)
        val state = RemoteBrowserUiState("fixture", "Browser", "/", entries = loaded, isLoading = false, truncated = true)
            .withListingView(view)
        assertEquals(loaded.filter { "499" in it.name }.reversed().map { it.path },
            state.selectVisiblePaths(state).selectedPaths.toList())
        assertEquals(MAX_REMOTE_DIRECTORY_ENTRIES, state.entries.size)
    }
}
