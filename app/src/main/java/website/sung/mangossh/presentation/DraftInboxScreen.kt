package website.sung.mangossh.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import website.sung.mangossh.R
import website.sung.mangossh.data.drafts.DraftEntry
import website.sung.mangossh.data.drafts.RemoteDraftStore
import website.sung.mangossh.domain.ConnectionProfile
import website.sung.mangossh.session.QuickConnectIdentity

/** On narrower phones both actions share the space of one top-bar icon. */
@Composable
internal fun HostFileActions(wide: Boolean, onImport: () -> Unit, onDrafts: () -> Unit) {
    if (wide) {
        TextButton(onClick = onImport) { Text(stringResource(R.string.ssh_config_import_short)) }
        IconButton(onClick = onDrafts) { Icon(Icons.Outlined.Description, stringResource(R.string.draft_title)) }
    } else {
        var expanded by remember { mutableStateOf(false) }
        Box {
            IconButton(onClick = { expanded = true }, modifier = Modifier.testTag("host-file-actions")) {
                Icon(Icons.Outlined.MoreVert, stringResource(R.string.fm_more))
            }
            DropdownMenu(expanded, { expanded = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.ssh_config_import)) },
                    onClick = { expanded = false; onImport() })
                DropdownMenuItem(text = { Text(stringResource(R.string.draft_title)) },
                    onClick = { expanded = false; onDrafts() })
            }
        }
    }
}

/** Warn while the user can still export older work, before saving another distinct path evicts it. */
@Composable
internal fun DraftCapacityWarning(count: Int) {
    if (count >= RemoteDraftStore.WARN_AT) {
        Text(stringResource(R.string.draft_capacity, count, RemoteDraftStore.MAX_DRAFTS),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}

/** Rendered exclusively behind the app lock. Paths, preview text and pending selections stay in memory. */
@Composable
internal fun DraftInboxScreen(state: DraftInboxState, hosts: List<ConnectionProfile>, inbox: DraftInboxCoordinator) {
    val profiles = remember(hosts) { hosts.associateBy { it.id } }
    val preview = state.preview
    var confirmDelete by remember(preview) { mutableStateOf(false) }
    var confirmExport by remember(preview) { mutableStateOf(false) }
    var request by retain { mutableStateOf<DraftExportRequest?>(null) }
    val picker = rememberAppDocumentLauncher(SystemDocumentContract("text/plain", localOnly = true)) { uri ->
        val launched = request
        request = null
        if (launched != null) inbox.finishExport(launched, uri)
    }
    BackHandler(onBack = inbox::back)
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = inbox::back) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.settings_back))
                }
                Text(stringResource(R.string.draft_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                if (preview == null) IconButton(enabled = !state.busy, onClick = inbox::refresh) {
                    Icon(Icons.Outlined.Refresh, stringResource(R.string.common_refresh))
                }
            }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.message?.let {
                Text(stringResource(it), color = if (it == R.string.draft_exported) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 8.dp))
            }
            val inventory = state.inventory
            if (preview == null && inventory != null) {
                LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        DraftCapacityWarning(inventory.count)
                        Text(stringResource(R.string.draft_intro), style = MaterialTheme.typography.bodySmall)
                        if (inventory.unreadable > 0) {
                            Text(
                                pluralStringResource(R.plurals.draft_unreadable, inventory.unreadable, inventory.unreadable),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        if (inventory.count == 0) Text(stringResource(R.string.draft_empty), Modifier.padding(top = 16.dp))
                    }
                    items(inventory.entries) { entry ->
                        Column(Modifier.fillMaxWidth().clickable(enabled = !state.busy) { inbox.preview(entry) }
                            .padding(vertical = 12.dp)) {
                            DraftHeading(entry, profiles[entry.profileId], compact = true)
                        }
                        HorizontalDivider()
                    }
                }
            } else if (preview != null) {
                val entry = preview.entry
                val profile = profiles[entry.profileId]
                val quick = QuickConnectIdentity.isQuickDraft(entry.owner)
                val legacy = !entry.hasProfileMetadata && !quick
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DraftHeading(entry, profile, compact = false)
                    Text(stringResource(when {
                        legacy && profile != null -> R.string.draft_legacy
                        !quick && profile == null -> R.string.draft_orphan
                        else -> R.string.draft_restore_help
                    }), style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (quick || (!legacy && profile != null)) {
                            Button(enabled = !state.busy, onClick = { inbox.restore(entry) }) {
                                Text(stringResource(R.string.draft_open))
                            }
                        }
                        OutlinedButton(enabled = !state.busy, onClick = { confirmExport = true }) {
                            Text(stringResource(R.string.draft_export))
                        }
                        TextButton(enabled = !state.busy, onClick = { confirmDelete = true }) {
                            Text(stringResource(R.string.editor_discard), color = MaterialTheme.colorScheme.error)
                        }
                    }
                    HorizontalDivider()
                    if (preview.truncated) Text(stringResource(R.string.draft_truncated))
                    Text(preview.text.ifEmpty { stringResource(R.string.draft_empty_file) },
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.padding(bottom = 24.dp))
                }
                if (confirmDelete) DestructiveConfirmationDialog(
                    title = stringResource(R.string.editor_discard),
                    message = stringResource(R.string.draft_delete_confirm, entry.path),
                    onDismiss = { confirmDelete = false },
                    onConfirm = { confirmDelete = false; inbox.deleteConfirmed(entry) },
                )
                if (confirmExport) AlertDialog(onDismissRequest = { confirmExport = false },
                    title = { Text(stringResource(R.string.draft_export)) },
                    text = { Text(stringResource(R.string.draft_export_confirm)) },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmExport = false
                            inbox.beginExport(entry)?.let { launched ->
                                request = launched
                                try { picker.launch("draft.txt") } catch (_: Exception) {
                                    request = null
                                    inbox.finishExport(launched, null, launchFailed = true)
                                }
                            }
                        }) { Text(stringResource(R.string.common_save)) }
                    }, dismissButton = {
                        TextButton(onClick = { confirmExport = false }) { Text(stringResource(R.string.common_cancel)) }
                    })
            }
        }
    }
}

@Composable
private fun DraftHeading(entry: DraftEntry, profile: ConnectionProfile?, compact: Boolean) {
    val quick = QuickConnectIdentity.isQuickDraft(entry.owner) || QuickConnectIdentity.isTemporary(entry.profileId)
    val label = entry.hostLabel ?: profile?.label
    val title = when {
        quick -> stringResource(R.string.draft_quick)
        profile == null -> stringResource(R.string.draft_missing)
        else -> null
    }
    val display = listOfNotNull(label, title).joinToString(" · ")
    Text(display, style = MaterialTheme.typography.titleMedium)
    Text(entry.path.substringAfterLast('/'), style = MaterialTheme.typography.bodyLarge)
    Text(entry.path, maxLines = if (compact) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodySmall)
    val locale = LocalResources.current.configuration.locales[0]
    val saved = remember(locale, entry.savedAtEpochMillis) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM, locale).format(Date(entry.savedAtEpochMillis))
    }
    Text(saved,
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
