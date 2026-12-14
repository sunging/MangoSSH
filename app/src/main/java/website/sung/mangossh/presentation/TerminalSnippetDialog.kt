package website.sung.mangossh.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import website.sung.mangossh.R
import website.sung.mangossh.data.vault.CommandSnippet
import website.sung.mangossh.session.TerminalSessionState

@Composable
internal fun TerminalSnippetMenuItem(prefix: String, onClick: () -> Unit) {
    DropdownMenuItem(
        modifier = Modifier.testTag("${prefix}_snippets"),
        text = { Text(stringResource(R.string.terminal_insert_snippet)) },
        leadingIcon = { Icon(Icons.Outlined.Code, contentDescription = null) },
        onClick = onClick,
    )
}

/**
 * Selection is local to this dialog and expires when the vault list changes. Never save a
 * script in instance state or apply the host's startup-only appendNewline option here.
 */
@Composable
internal fun TerminalSnippetDialog(
    session: TerminalSessionState,
    snippets: List<CommandSnippet>,
    onDismiss: () -> Unit,
    onInsert: (TerminalPasteSnapshot) -> Unit,
) {
    var selected by remember(snippets) { mutableStateOf<CommandSnippet?>(null) }
    val snapshot = remember(selected) {
        selected?.script?.takeIf { it.isNotBlank() }?.let { TerminalPasteSnapshot.fromText(it) }
    }
    val insertable = snapshot?.takeIf { it.fitsInputBuffer }
    AlertDialog(
        modifier = Modifier.testTag("terminal_snippet_picker"),
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.terminal_insert_snippet)) },
        text = {
            val scroll = rememberScrollState()
            // Keep the warning and preview in view when the keyboard or landscape limits height.
            LaunchedEffect(selected, scroll.maxValue) {
                if (selected != null) scroll.scrollTo(scroll.maxValue)
            }
            Column(
                modifier = Modifier.verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(terminalPasteDestination(session), maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (snippets.isEmpty()) {
                    Text(stringResource(R.string.terminal_snippet_empty), Modifier.testTag("terminal_snippet_empty"))
                } else {
                    LazyColumn(Modifier.heightIn(max = 192.dp).selectableGroup()) {
                        itemsIndexed(snippets, key = { _, snippet -> snippet.id }) { index, snippet ->
                            val checked = selected == snippet
                            val lines = remember(snippet.script) { snippet.script.lineSequence().count() }
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .testTag("terminal_snippet_item_$index")
                                    .selectable(checked, role = Role.RadioButton, onClick = { selected = snippet })
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                RadioButton(selected = checked, onClick = null)
                                Text(
                                    plainTerminalPreview(snippet.label, singleLine = true),
                                    modifier = Modifier.weight(1f),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (lines > 1) {
                                    Text(
                                        pluralStringResource(R.plurals.terminal_snippet_lines, lines, lines),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                    }
                }
                if (insertable != null) {
                    key(insertable) { TerminalSnippetPreview(insertable) }
                } else if (selected != null) {
                    val message = if (snapshot == null) R.string.terminal_snippet_blocked else R.string.terminal_snippet_too_large
                    Text(
                        stringResource(message),
                        modifier = Modifier.testTag("terminal_snippet_blocked"),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                modifier = Modifier.testTag("terminal_snippet_insert"),
                enabled = insertable != null,
                onClick = { if (insertable != null) onInsert(insertable) },
            ) {
                val label = if (insertable?.hasLineEnding == true) {
                    R.string.terminal_snippet_insert_multiline
                } else {
                    R.string.terminal_snippet_insert
                }
                Text(stringResource(label))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("terminal_snippet_cancel")) {
                Text(stringResource(R.string.terminal_cancel))
            }
        },
    )
}

@Composable
private fun TerminalSnippetPreview(snapshot: TerminalPasteSnapshot) {
    Text(
        text = remember(snapshot) { snapshot.preview() },
        modifier = Modifier.fillMaxWidth().heightIn(max = 144.dp)
            .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.medium)
            .verticalScroll(rememberScrollState())
            .padding(12.dp)
            .testTag("terminal_snippet_preview"),
        color = MaterialTheme.colorScheme.onSurface,
        fontFamily = FontFamily.Monospace,
    )
    if (snapshot.previewWasShortened) Text(stringResource(R.string.terminal_snippet_shortened))
    if (snapshot.hasLineEnding) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            Text(
                stringResource(R.string.terminal_snippet_warning),
                modifier = Modifier.testTag("terminal_snippet_warning"),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    } else {
        Text(stringResource(R.string.terminal_snippet_no_enter))
    }
}
