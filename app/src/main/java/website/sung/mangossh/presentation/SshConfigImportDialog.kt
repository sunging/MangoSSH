package website.sung.mangossh.presentation

import website.sung.mangossh.presentation.rememberAppDocumentLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import website.sung.mangossh.R
import website.sung.mangossh.data.vault.AuthenticationSummary
import website.sung.mangossh.domain.*
import website.sung.mangossh.session.BoundedProtocolReader
import java.util.UUID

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
    var preview by retain { mutableStateOf<SshConfigPreview?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by retain { mutableStateOf(false) }
    var acceptedIssues by retain { mutableStateOf(false) }
    val usernames = retain(preview) { mutableStateMapOf<String, String>() }
    val authenticationIds = retain(preview) { mutableStateMapOf<String, String>() }
    val jumpMappings = retain(preview) { mutableStateMapOf<String, String>() }
    val ids = retain(preview) { preview?.candidates.orEmpty().associate { it.alias to UUID.randomUUID().toString() } }
    val picker = rememberAppDocumentLauncher(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                contents = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { BoundedProtocolReader.bytes(it, 256 * 1024).toString(Charsets.UTF_8) }
                        ?: error("Unreadable configuration")
                }
                preview = null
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
    fun mappedJump(raw: String): String? = jumpMappings[raw] ?: ids[raw] ?: hosts.singleOrNull { it.label == raw || it.hostname == raw }?.id
    val candidates = preview?.candidates.orEmpty()
    val profiles = candidates.map { candidate ->
        ConnectionProfile(id = ids.getValue(candidate.alias), label = candidate.alias, hostname = candidate.hostname,
            port = candidate.port, username = usernames[candidate.alias] ?: candidate.username.orEmpty(),
            authenticationId = authenticationIds[candidate.alias],
            agentForwarding = candidate.forwardAgent,
            overrides = HostConnectionOverrides(candidate.connectTimeoutSeconds, candidate.keepaliveSeconds),
            jumpProfileIds = candidate.proxyJumps.mapNotNull(::mappedJump))
    }
    val ready = candidates.isNotEmpty() && profiles.all { it.hostname.isNotBlank() && it.username.isNotBlank() && it.overrides.isValid() && it.jumpProfileIds.size <= 4 && it.id !in it.jumpProfileIds && it.jumpProfileIds.distinct().size == it.jumpProfileIds.size } &&
        candidates.all { candidate ->
            (!(candidate.identitiesOnly || candidate.identityFiles.isNotEmpty()) || authenticationIds[candidate.alias] != null) &&
                candidate.proxyJumps.all { raw -> mappedJump(raw)?.let { id -> (profiles + hosts).any { it.id == id && it.jumpProfileIds.isEmpty() && it.protocol == ConnectionProtocol.SSH } } == true }
        } && (preview?.issues.isNullOrEmpty() || acceptedIssues)
    AlertDialog(onDismissRequest = { if (!save.busy) onDismiss() }, title = { Text(stringResource(R.string.ssh_config_import)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.ssh_config_no_commands))
            if (preview == null) {
                TextButton(enabled = !busy, onClick = { picker.launch(arrayOf("text/*", "application/octet-stream")) }) { Text(stringResource(R.string.ssh_config_pick)) }
                OutlinedTextField(contents, { if (it.length <= 256 * 1024) contents = it }, label = { Text(stringResource(R.string.ssh_config_contents)) }, maxLines = 8)
                TextButton(enabled = !busy && contents.isNotBlank(), onClick = { scope.launch {
                    busy = true
                    try {
                        preview = withContext(Dispatchers.Default) { SshConfigImport.parse(contents) }
                        acceptedIssues = false
                        failed = false
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        busy = false
                    }
                } }) { Text(stringResource(R.string.ssh_config_preview)) }
            } else {
                candidates.forEach { candidate ->
                    Text(candidate.alias, style = MaterialTheme.typography.titleSmall)
                    Text("${candidate.hostname}:${candidate.port}")
                    OutlinedTextField(usernames[candidate.alias] ?: candidate.username.orEmpty(), { usernames[candidate.alias] = it },
                        label = { Text(stringResource(R.string.ui_username)) }, singleLine = true, enabled = !save.busy)
                    if (candidate.identityFiles.isNotEmpty()) Text(candidate.identityFiles.joinToString("\n"))
                    if (candidate.identitiesOnly || candidate.identityFiles.isNotEmpty()) Text(stringResource(R.string.ssh_config_map_key))
                    if (!save.busy) {
                        AuthenticationChoice(authenticationIds[candidate.alias], authentications.filter {
                            !(candidate.identitiesOnly || candidate.identityFiles.isNotEmpty()) || it.keyId != null
                        }, { id -> if (id == null) authenticationIds.remove(candidate.alias) else authenticationIds[candidate.alias] = id },
                            "ssh_config_authentication_${ids.getValue(candidate.alias)}")
                    } else {
                        Text(authentications.firstOrNull { it.id == authenticationIds[candidate.alias] }?.label
                            ?: stringResource(R.string.authentication_ask_at_connection))
                    }
                    candidate.proxyJumps.forEach { raw ->
                        Text(stringResource(R.string.ssh_config_jump, raw))
                        val options = hosts.filter { it.protocol == ConnectionProtocol.SSH && it.jumpProfileIds.isEmpty() }.map { it.id to it.label } +
                            candidates.filter { it.alias != candidate.alias && it.proxyJumps.isEmpty() }.map { ids.getValue(it.alias) to it.alias }
                        options.forEach { (id, label) -> FilterChip(selected = mappedJump(raw) == id, enabled = !save.busy, onClick = { jumpMappings[raw] = id }, label = { Text(label) }) }
                    }
                }
                if (!preview?.issues.isNullOrEmpty()) {
                    Text(stringResource(R.string.ssh_config_unsupported))
                    preview?.issues.orEmpty().forEach { Text("${it.line}: ${it.directive}") }
                    Row { Checkbox(acceptedIssues, { acceptedIssues = it }, enabled = !save.busy); Text(stringResource(R.string.ssh_config_accept_unsupported)) }
                }
                if (!ready) Text(stringResource(R.string.ssh_config_resolve))
            }
            if (failed) Text(stringResource(R.string.ssh_config_invalid))
            save.error?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
            if (busy) CircularProgressIndicator()
        }
    }, confirmButton = {
        TextButton(enabled = ready && !busy && !save.busy, onClick = { onSave(profiles, save) }) {
            Text(stringResource(if (save.busy) R.string.vault_saving else R.string.ssh_config_save))
        }
    }, dismissButton = {
        TextButton(onClick = onDismiss, enabled = !save.busy) { Text(stringResource(R.string.common_cancel)) }
    })
}
