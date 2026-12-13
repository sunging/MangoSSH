package website.sung.mangossh.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.KeyboardDoubleArrowDown
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.connectbot.terminal.TerminalSearchState
import website.sung.mangossh.R
import website.sung.mangossh.session.TerminalSessionState

/** The same actions remain reachable through the selection menu when title chrome is hidden. */
@Composable
internal fun TerminalWorkflowMenuItems(
    prefix: String,
    hasOtherSessions: Boolean,
    autoCompact: Boolean,
    expanded: Boolean,
    onSearch: () -> Unit,
    onBottom: () -> Unit,
    onRecent: () -> Unit,
    onToggleRows: () -> Unit,
    dismiss: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(stringResource(R.string.terminal_find)) },
        leadingIcon = { Icon(Icons.Outlined.Search, null) },
        onClick = { dismiss(); onSearch() },
        modifier = Modifier.testTag(prefix + "_find"),
    )
    DropdownMenuItem(
        text = { Text(stringResource(R.string.terminal_live_bottom)) },
        leadingIcon = { Icon(Icons.Outlined.KeyboardDoubleArrowDown, null) },
        onClick = { dismiss(); onBottom() },
        modifier = Modifier.testTag(prefix + "_bottom"),
    )
    if (hasOtherSessions) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.terminal_recent_sessions)) },
            leadingIcon = { Icon(Icons.Outlined.SwapHoriz, null) },
            onClick = { dismiss(); onRecent() },
            modifier = Modifier.testTag(prefix + "_recent"),
        )
    }
    if (autoCompact) {
        DropdownMenuItem(
            text = {
                Text(stringResource(if (expanded) R.string.terminal_resume_auto_rows else R.string.terminal_show_both_rows))
            },
            leadingIcon = { Icon(Icons.Outlined.Keyboard, null) },
            onClick = { dismiss(); onToggleRows() },
            modifier = Modifier.testTag(prefix + "_rows"),
        )
    }
}

/** No saved text state or query history. The terminal's own editor is detached while this is visible. */
@Composable
internal fun TerminalFindBar(search: TerminalSearchState, onBottom: () -> Unit, onClose: () -> Unit) {
    // TextFieldState's saveable helper would serialize terminal queries during recreation.
    val fieldState = remember(search) { TextFieldState(search.query) }
    LaunchedEffect(fieldState) {
        snapshotFlow { fieldState.text.toString() }.collect { search.updateQuery(it) }
    }
    val focus = remember(search) { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    val hint = stringResource(R.string.terminal_find_hint)
    Row(
        Modifier.fillMaxWidth()
            .background(colors.surfaceContainer)
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
            .heightIn(min = 48.dp)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            BasicTextField(
                state = fieldState,
                lineLimits = TextFieldLineLimits.SingleLine,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                onKeyboardAction = { search.next() },
                modifier = Modifier.fillMaxWidth()
                    .focusRequester(focus)
                    .testTag("terminal_find_query")
                    .semantics { contentDescription = hint }
                    .onPreviewKeyEvent { event ->
                        if (event.key != Key.Enter && event.key != Key.NumPadEnter) return@onPreviewKeyEvent false
                        if (event.type == KeyEventType.KeyDown) {
                            if (event.isShiftPressed) search.previous() else search.next()
                        }
                        true
                    },
                decorator = { field ->
                    androidx.compose.foundation.layout.Box {
                        if (fieldState.text.isEmpty()) {
                            Text(hint, maxLines = 1, color = colors.onSurfaceVariant)
                        }
                        field()
                    }
                },
            )
            if (search.query.isNotEmpty()) {
                Text(
                    if (search.searching) stringResource(R.string.terminal_find_pending)
                    else stringResource(R.string.terminal_find_position, search.selectedIndex + 1, search.count),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.testTag("terminal_find_count"),
                )
            }
        }
        TerminalFindIconButton(
            icon = Icons.Outlined.KeyboardArrowUp,
            label = stringResource(R.string.terminal_find_previous),
            onClick = search::previous,
            enabled = search.count > 0,
            modifier = Modifier.testTag("terminal_find_previous"),
        )
        TerminalFindIconButton(
            icon = Icons.Outlined.KeyboardArrowDown,
            label = stringResource(R.string.terminal_find_next),
            onClick = search::next,
            enabled = search.count > 0,
            modifier = Modifier.testTag("terminal_find_next"),
        )
        TerminalFindIconButton(
            icon = Icons.Outlined.KeyboardDoubleArrowDown,
            label = stringResource(R.string.terminal_live_bottom),
            onClick = onBottom,
            modifier = Modifier.testTag("terminal_find_bottom"),
        )
        TerminalFindIconButton(
            icon = Icons.Outlined.Close,
            label = stringResource(R.string.terminal_find_close),
            onClick = onClose,
            modifier = Modifier.testTag("terminal_find_close"),
        )
    }
    LaunchedEffect(focus) { focus.requestFocus() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TerminalFindIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        focusable = false,
    ) {
        IconButton(onClick = onClick, enabled = enabled, modifier = modifier) {
            Icon(icon, label)
        }
    }
}

@Composable
internal fun RecentTerminalsDialog(
    sessions: List<TerminalSessionState>,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.terminal_recent_sessions)) },
        text = {
            LazyColumn(Modifier.fillMaxWidth()) {
                items(sessions, key = { it.id }) { session ->
                    ListItem(
                        onClick = { onSelect(session.id) },
                        supportingContent = { Text(session.endpoint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    ) {
                        Text(session.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
