@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package website.sung.mangossh.presentation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import website.sung.mangossh.R
import website.sung.mangossh.domain.HostSortMode

/** Replaces the host list's top bar while search is active; a back arrow restores it. */
@Composable
internal fun HostSearchTopBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    focusRequester: FocusRequester,
    focusRequested: Boolean,
    onFocusRequestConsumed: () -> Unit,
) {
    // The filter can survive a terminal visit; only opening Search explicitly should
    // ask for input, not remounting the search bar when the shell exits.
    LaunchedEffect(focusRequested) {
        if (focusRequested) {
            focusRequester.requestFocus()
            onFocusRequestConsumed()
        }
    }
    TopAppBar(
        title = {
            TextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
                placeholder = { Text(stringResource(R.string.ui_search_hosts)) },
                singleLine = true,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )
        },
        navigationIcon = {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.common_close))
            }
        },
        actions = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.ui_clear_search))
                }
            }
        },
    )
}

/** Top bar overflow menu that switches the host list between manual, name, recency, and usage order. */
@Composable
internal fun HostSortMenu(
    sortMode: HostSortMode,
    onSelect: (HostSortMode) -> Unit,
    favoritesOnly: Boolean,
    onFavorites: (Boolean) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.AutoMirrored.Outlined.Sort, contentDescription = stringResource(R.string.ui_sort_hosts))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.host_favorites_only)) },
                leadingIcon = { if (favoritesOnly) Icon(Icons.Outlined.Check, null) },
                onClick = { expanded = false; onFavorites(!favoritesOnly) },
            )
            HorizontalDivider()
            val options = listOf(
                HostSortMode.MANUAL to R.string.ui_sort_mode_manual,
                HostSortMode.LABEL to R.string.ui_sort_mode_label,
                HostSortMode.RECENT to R.string.ui_sort_mode_recent,
                HostSortMode.MOST_USED to R.string.ui_sort_mode_most_used,
            )
            options.forEach { (mode, labelRes) ->
                DropdownMenuItem(
                    text = { Text(stringResource(labelRes)) },
                    leadingIcon = {
                        if (mode == sortMode) {
                            Icon(Icons.Outlined.Check, contentDescription = null)
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelect(mode)
                    },
                )
            }
        }
    }
}
