package website.sung.mangossh.presentation

import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import website.sung.mangossh.R
import website.sung.mangossh.data.vault.AuthenticationSummary
import website.sung.mangossh.domain.*
import website.sung.mangossh.session.BoundedProtocolReader

/** Import has no side effects until all identities, jumps, and incompatibilities have been reviewed. */
@Composable
internal fun SshConfigImportDialog(
    authentications: List<AuthenticationSummary>,
    hosts: List<ConnectionProfile>,
    onSave: (List<ConnectionProfile>, EditorSaveOperation) -> Unit,
    onDismiss: () -> Unit,
) {
    val save = retainedEditorSave(onDismiss)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Retain the review as a unit across rotation, including the generated jump IDs.
    // It may contain host details and must never enter a saved-state Bundle.
    var contents by retain { mutableStateOf("") }
    var review by retain { mutableStateOf<SshConfigReview?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by retain { mutableStateOf(false) }
    val picker = rememberAppDocumentLauncher(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                contents = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { BoundedProtocolReader.bytes(it, 256 * 1024).toString(Charsets.UTF_8) }
                        ?: error("Unreadable configuration")
                }
                review = null
                failed = false
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    val current = review
    val index = remember(current, hosts, authentications) {
        current?.let { SshReviewIndex(it, hosts, authentications) }
    }
    val ready by remember(index) {
        derivedStateOf { current != null && index != null && current.ready(index) }
    }
    AlertDialog(onDismissRequest = { if (!save.busy) onDismiss() },
        properties = DialogProperties(decorFitsSystemWindows = false),
        modifier = Modifier.safeDrawingPadding(),
        title = { Text(stringResource(R.string.ssh_config_import)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (current == null || index == null) {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.ssh_config_no_commands))
                        TextButton(enabled = !busy, onClick = { picker.launch(arrayOf("text/*", "application/octet-stream")) }) {
                            Text(stringResource(R.string.ssh_config_pick))
                        }
                        OutlinedTextField(contents, { if (it.length <= 256 * 1024) contents = it },
                            label = { Text(stringResource(R.string.ssh_config_contents)) }, maxLines = 8, enabled = !busy)
                        TextButton(enabled = !busy && contents.isNotBlank(), onClick = {
                            val input = contents
                            scope.launch {
                                busy = true
                                try {
                                    review = withContext(Dispatchers.Default) { SshConfigReview(SshConfigImport.parse(input)) }
                                    failed = false
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    failed = true
                                } finally {
                                    busy = false
                                }
                            }
                        }) { Text(stringResource(R.string.ssh_config_preview)) }
                        if (failed) Text(stringResource(R.string.ssh_config_invalid))
                        if (busy) CircularProgressIndicator()
                    }
                } else {
                    save.error?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
                    LazyColumn(Modifier.fillMaxWidth().testTag("ssh-review"),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(current.rows, key = { it.id }) { row ->
                            SshReviewItem(row, current, index, save.busy)
                        }
                        if (current.issues.isNotEmpty()) {
                            item { Text(stringResource(R.string.ssh_config_unsupported)) }
                            items(current.issues) { Text("${it.line}: ${it.directive}") }
                            item {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(current.acceptedIssues, { current.acceptedIssues = it }, enabled = !save.busy)
                                    Text(stringResource(R.string.ssh_config_accept_unsupported))
                                }
                            }
                        }
                        if (!ready) item { Text(stringResource(R.string.ssh_config_resolve)) }
                    }
                }
            }
        }, confirmButton = {
            TextButton(enabled = ready && !busy && !save.busy, onClick = {
                if (!save.busy && current != null && index != null && current.ready(index)) {
                    onSave(current.profiles(index), save)
                }
            }) {
                Text(stringResource(if (save.busy) R.string.vault_saving else R.string.ssh_config_save))
            }
        }, dismissButton = {
            TextButton(onClick = onDismiss, enabled = !save.busy) { Text(stringResource(R.string.common_cancel)) }
        })
    // The parent list can recycle its focused row when focus moves to the picker window.
    if (current != null && index != null && !save.busy) {
        current.pickingJump?.let { raw ->
            JumpPicker(raw, index, onSelect = { current.jumps[raw] = it }, close = { current.pickingJump = null })
        }
    }
}

/** Only the expanded row owns editable controls, and every row shows unresolved mappings. */
@Composable
private fun SshReviewItem(row: SshReviewRow, review: SshConfigReview, index: SshReviewIndex, busy: Boolean) {
    val candidate = row.candidate
    val expanded = review.expanded == row.id
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = !busy) {
            review.expanded = if (expanded) null else row.id
        }, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(candidate.alias, style = MaterialTheme.typography.titleSmall)
                val endpoint = "${candidate.hostname}:${candidate.port}"
                Text(if (expanded || row.username.isBlank()) endpoint else "${row.username}@$endpoint",
                    style = MaterialTheme.typography.bodySmall)
                if (!index.valid(row)) Text(stringResource(R.string.host_editor_needs_attention),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
            Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                stringResource(if (expanded) R.string.ssh_review_collapse else R.string.ssh_review_expand))
        }
        if (expanded) {
            OutlinedTextField(row.username, { row.username = it }, label = { Text(stringResource(R.string.ui_username)) },
                singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
            if (candidate.identityFiles.isNotEmpty()) Text(candidate.identityFiles.joinToString("\n"))
            if (row.needsKey) Text(stringResource(R.string.ssh_config_map_key))
            if (!busy) {
                AuthenticationChoice(row.authenticationId, if (row.needsKey) index.keyAuthentications else index.authentications,
                    { row.authenticationId = it }, "ssh_config_authentication_${row.id}")
            } else {
                Text(index.authenticationById[row.authenticationId]?.label ?: stringResource(R.string.authentication_ask_at_connection))
            }
            if (candidate.proxyJumps.size <= 4) candidate.proxyJumps.forEachIndexed { position, raw ->
                JumpMapping(raw, index, busy, position, pick = { review.pickingJump = raw }) { review.jumps[raw] = it }
            } else Text(stringResource(R.string.ssh_config_resolve), color = MaterialTheme.colorScheme.error)
        }
        HorizontalDivider()
    }
}

/** Filter only while picking. Names, addresses and the search query stay out of saved state. */
@Composable
private fun JumpMapping(
    raw: String, index: SshReviewIndex, busy: Boolean, position: Int, pick: () -> Unit, select: (String) -> Unit,
) {
    val selected = index.choicesById[index.jump(raw)]
    val title = stringResource(R.string.ssh_config_jump, raw)
    val only = index.choices.singleOrNull()
    if (only != null) {
        Text(title)
        FilterChip(selected = selected == only, enabled = !busy, onClick = { select(only.id) }, label = { Text(only.label) })
        Text(only.description, style = MaterialTheme.typography.bodySmall)
        return
    }
    Text(title)
    TextButton(enabled = !busy && index.choices.isNotEmpty(), onClick = pick,
        modifier = Modifier.testTag("ssh-jump-$position")) {
        Text(selected?.let { "${it.label} · ${it.description}" }
            ?: stringResource(if (index.choices.isEmpty()) R.string.jump_no_matches else R.string.jump_pick))
    }
}

/**
 * Long jump aliases must not take the entire viewport above the IME. Keep the heading, search
 * and options in a single list so a result can always scroll into the available space.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JumpPicker(raw: String, index: SshReviewIndex, onSelect: (String) -> Unit, close: () -> Unit) {
    var query by retain(raw) { mutableStateOf("") }
    val matches = remember(index, query) {
        index.choices.filter { it.label.contains(query, true) || it.description.contains(query, true) }
    }
    // Preserve both ends of the alias while typing. Closing the IME restores the full heading.
    val compactHeading = WindowInsets.isImeVisible && query.isNotEmpty()
    val selected = index.jump(raw)
    AlertDialog(
        onDismissRequest = close,
        properties = DialogProperties(decorFitsSystemWindows = false),
        modifier = Modifier.safeDrawingPadding(),
        text = {
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 480.dp).testTag("ssh-jump-options"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Text(
                        stringResource(R.string.ssh_config_jump, raw),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = if (compactHeading) 1 else Int.MAX_VALUE,
                        overflow = if (compactHeading) TextOverflow.MiddleEllipsis else TextOverflow.Clip,
                    )
                }
                item {
                    OutlinedTextField(
                        query, { query = it }, singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        label = { Text(stringResource(R.string.common_search)) },
                        modifier = Modifier.fillMaxWidth().testTag("ssh-jump-search"),
                    )
                }
                if (matches.isEmpty()) item { Text(stringResource(R.string.jump_no_matches)) }
                items(matches, key = { it.id }) { option ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(option.id == selected) {
                            onSelect(option.id)
                            close()
                        }.padding(vertical = 8.dp).testTag("ssh-jump-option"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(option.id == selected, null)
                        Column(Modifier.weight(1f).padding(start = 8.dp)) {
                            Text(option.label)
                            Text(stringResource(if (option.imported) R.string.ssh_review_imported else R.string.ssh_review_saved,
                                option.description), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.common_cancel)) } },
    )
}
