package website.sung.mangossh.presentation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
import website.sung.mangossh.R
import website.sung.mangossh.session.RemoteFileKind

/** Keeps unfinished text in memory only. Applying changes does no remote I/O. */
@Composable
internal fun RemoteListingDialog(state: RemoteBrowserUiState, apply: (RemoteListingOptions) -> Unit, close: () -> Unit) {
    var draft by retain(state.sessionId, state.path, state.listingView?.options) {
        mutableStateOf(state.listingView?.options ?: RemoteListingOptions())
    }
    AlertDialog(
        // Let the dialog window deliver IME insets. Keep the actions outside the scrollable fields.
        properties = DialogProperties(decorFitsSystemWindows = false),
        modifier = Modifier.safeDrawingPadding(),
        onDismissRequest = close,
        title = { Text(stringResource(R.string.listing_filter_sort)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (state.truncated) Text(
                    stringResource(R.string.remote_file_directory_truncated, state.entries.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                OutlinedTextField(
                    value = draft.name,
                    onValueChange = { if (it.length <= 1024) draft = draft.copy(name = it) },
                    modifier = Modifier.fillMaxWidth().testTag("listing-name"),
                    label = { Text(stringResource(R.string.listing_name_contains)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
                ListingChoice(R.string.ui_type, "listing-kind", draft.kind,
                    listOf(null) + RemoteFileKind.entries, { draft = draft.copy(kind = it) }) {
                    when (it) {
                        null -> R.string.listing_any
                        RemoteFileKind.FILE -> R.string.listing_file
                        RemoteFileKind.DIRECTORY -> R.string.listing_folder
                        RemoteFileKind.SYMLINK -> R.string.listing_symlink
                        RemoteFileKind.OTHER -> R.string.listing_other
                    }
                }
                ListingChoice(R.string.listing_size, "listing-size", draft.size, ListingSize.entries,
                    { draft = draft.copy(size = it) }) {
                    when (it) {
                        ListingSize.ANY -> R.string.listing_any
                        ListingSize.BELOW_MIB -> R.string.listing_size_small
                        ListingSize.ONE_TO_TEN -> R.string.listing_size_medium
                        ListingSize.TEN_TO_HUNDRED -> R.string.listing_size_large
                        ListingSize.HUNDRED_OR_MORE -> R.string.listing_size_huge
                        ListingSize.UNKNOWN -> R.string.listing_unknown
                    }
                }
                ListingChoice(R.string.listing_modified, "listing-age", draft.modified, ListingAge.entries,
                    { draft = draft.copy(modified = it) }) {
                    when (it) {
                        ListingAge.ANY -> R.string.listing_any
                        ListingAge.DAY -> R.string.listing_day
                        ListingAge.WEEK -> R.string.listing_week
                        ListingAge.MONTH -> R.string.listing_month
                        ListingAge.OLDER -> R.string.listing_older
                        ListingAge.UNKNOWN -> R.string.listing_unknown
                    }
                }
                HorizontalDivider()
                ListingChoice(R.string.listing_order, "listing-order", draft.sort, ListingSort.entries,
                    { draft = draft.copy(sort = it) }) {
                    when (it) {
                        ListingSort.NAME -> R.string.ui_name
                        ListingSort.KIND -> R.string.ui_type
                        ListingSort.SIZE -> R.string.listing_size
                        ListingSort.MODIFIED -> R.string.listing_modified
                    }
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("listing-descending")
                    .toggleable(draft.descending, role = Role.Switch) { draft = draft.copy(descending = it) }
                    .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.listing_descending), Modifier.weight(1f))
                    Switch(draft.descending, onCheckedChange = null)
                }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.common_cancel)) } },
        confirmButton = {
            TextButton(onClick = { apply(draft) }, enabled = !state.isLoading && state.errorMessage == null,
                modifier = Modifier.testTag("listing-apply")) { Text(stringResource(R.string.listing_apply)) }
        },
    )
}

@Composable
private fun <T> ListingChoice(label: Int, tag: String, current: T, choices: List<T>, change: (T) -> Unit, text: (T) -> Int) {
    HostEditorChoice(
        title = stringResource(label), summary = stringResource(text(current)), selected = current, options = choices,
        optionLabel = { stringResource(text(it)) }, onSelect = change, tag = tag, compact = true,
    )
}
