package website.sung.mangossh.presentation

import androidx.compose.runtime.Immutable
import website.sung.mangossh.session.RemoteDirectoryListing
import website.sung.mangossh.session.RemoteFileEntry
import website.sung.mangossh.session.RemoteFileKind

/** A local view of one directory. Never part of a request to the server or a saved-state bundle. */
@Immutable
data class RemoteListingOptions(
    val name: String = "",
    val kind: RemoteFileKind? = null,
    val size: ListingSize = ListingSize.ANY,
    val modified: ListingAge = ListingAge.ANY,
    val sort: ListingSort = ListingSort.NAME,
    val descending: Boolean = false,
) {
    /** The default listing already arrives in folders-first, case-insensitive name order. */
    internal fun project(loaded: List<RemoteFileEntry>, nowSeconds: Long): RemoteListingView? {
        if (this == RemoteListingOptions()) return null
        val filtered = loaded.filter { entry ->
            (kind == null || entry.kind == kind) &&
                size.includes(entry.sizeBytes) &&
                modified.includes(entry.modifiedEpochSeconds, nowSeconds) &&
                entry.name.contains(name, ignoreCase = true)
        }
        val displayed = if (sort == ListingSort.NAME && !descending) filtered else filtered.sortedWith(order())
        return RemoteListingView(this, displayed)
    }

    private fun order(): Comparator<RemoteFileEntry> {
        val byName: Comparator<RemoteFileEntry> = compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        val primary = when (sort) {
            ListingSort.NAME -> compareBy<RemoteFileEntry> { it.kind != RemoteFileKind.DIRECTORY }
                .then(if (descending) byName.reversed() else byName)
            ListingSort.KIND -> compareBy<RemoteFileEntry> { it.kind }.let { if (descending) it.reversed() else it }
            ListingSort.SIZE -> byReportedValue { it.sizeBytes?.takeIf { value -> value >= 0 } }
            ListingSort.MODIFIED -> byReportedValue { it.modifiedEpochSeconds }
        }
        return primary.then(byName).thenBy { it.path }
    }

    // Missing metadata is last in both directions and never treated as zero.
    private fun byReportedValue(value: (RemoteFileEntry) -> Long?): Comparator<RemoteFileEntry> =
        compareBy(nullsLast(if (descending) reverseOrder<Long>() else naturalOrder<Long>()), value)
}

/** User-selectable primary key for the loaded entries. */
enum class ListingSort { NAME, KIND, SIZE, MODIFIED }

/** Nonoverlapping size bands. A missing size cannot qualify as an empty file. */
enum class ListingSize {
    ANY, BELOW_MIB, ONE_TO_TEN, TEN_TO_HUNDRED, HUNDRED_OR_MORE, UNKNOWN;

    internal fun includes(bytes: Long?): Boolean {
        val mib = 1L shl 20
        if (this == ANY) return true
        if (bytes == null || bytes < 0) return this == UNKNOWN
        return when (this) {
            BELOW_MIB -> bytes < mib
            ONE_TO_TEN -> bytes in mib until 10 * mib
            TEN_TO_HUNDRED -> bytes in 10 * mib until 100 * mib
            HUNDRED_OR_MORE -> bytes >= 100 * mib
            else -> false
        }
    }
}

/** Rolling periods are evaluated once per view change or refresh, independent of timezone. */
enum class ListingAge {
    ANY, DAY, WEEK, MONTH, OLDER, UNKNOWN;

    internal fun includes(epochSeconds: Long?, nowSeconds: Long): Boolean {
        if (this == ANY) return true
        if (epochSeconds == null) return this == UNKNOWN
        val day = 86_400L
        return when (this) {
            DAY -> epochSeconds in (nowSeconds - day)..nowSeconds
            WEEK -> epochSeconds in (nowSeconds - 7 * day)..nowSeconds
            MONTH -> epochSeconds in (nowSeconds - 30 * day)..nowSeconds
            OLDER -> epochSeconds < nowSeconds - 30 * day
            else -> false
        }
    }
}

/** Contains references into the loaded snapshot only. Null means the unmodified listing. */
@Immutable
class RemoteListingView internal constructor(
    val options: RemoteListingOptions,
    val entries: List<RemoteFileEntry>,
)

/** A successful refresh is distinct even when observers miss the loading state and all entries compare equal. */
@Immutable
class RemoteListingId internal constructor()

/** Publish the entries and their view together, invalidating callbacks for the previous snapshot. */
internal fun RemoteBrowserUiState.withLoadedListing(listing: RemoteDirectoryListing, view: RemoteListingView?) = copy(
    path = listing.path,
    entries = listing.entries,
    listingView = view,
    listingId = RemoteListingId(),
    truncated = listing.truncated,
    isLoading = false,
    errorMessage = null,
)

/** A previous filter or selection must never target a replacement directory, even on the same path. */
internal fun RemoteBrowserUiState.isCurrentListing(source: RemoteBrowserUiState): Boolean =
    !isLoading && !isConnecting && errorMessage == null && sessionId == source.sessionId &&
        path == source.path && listingId === source.listingId &&
        entries === source.entries && listingView === source.listingView

/** Drop hidden selections together with the view change, before any bulk command can use them. */
internal fun RemoteBrowserUiState.withListingView(view: RemoteListingView?): RemoteBrowserUiState {
    val retained = if (selectedPaths.isEmpty() || view == null) selectedPaths
    else view.entries.mapNotNullTo(linkedSetOf()) { it.path.takeIf(selectedPaths::contains) }
    return copy(listingView = view, selectedPaths = retained)
}

/** Select only the entries presented by this exact snapshot, in their visible order. */
internal fun RemoteBrowserUiState.selectVisiblePaths(source: RemoteBrowserUiState): RemoteBrowserUiState =
    if (!isCurrentListing(source)) this
    else copy(selectedPaths = visibleEntries.mapTo(linkedSetOf()) { it.path })
