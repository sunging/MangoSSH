@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package website.sung.mangossh.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
import java.util.UUID
import kotlinx.coroutines.delay
import website.sung.mangossh.R
import website.sung.mangossh.data.vault.PortForwardRule
import website.sung.mangossh.data.vault.PortForwardType
import website.sung.mangossh.domain.ConnectionProfile
import website.sung.mangossh.session.PortForwardCarrier
import website.sung.mangossh.session.PortForwardRuntimePhase
import website.sung.mangossh.session.PortForwardRuntimeState
import website.sung.mangossh.session.SessionKind
import website.sung.mangossh.session.SessionRoute
import website.sung.mangossh.session.TerminalSessionPhase
import website.sung.mangossh.session.TerminalSessionState
import website.sung.mangossh.session.awaitingRemoteStop
import website.sung.mangossh.session.matchesForwardHost
import website.sung.mangossh.session.forwardConfigurations
import website.sung.mangossh.session.needsCleanup
import website.sung.mangossh.session.localClientAddress
import website.sung.mangossh.session.PortForwardRestart
import website.sung.mangossh.session.PortForwardStopOutcome
import website.sung.mangossh.session.sessionRoute

private val LOOPBACK_BIND_HOSTS = setOf("127.0.0.1", "localhost", "::1")

/** Show saved rules alongside the listeners and retries they actually own. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PortForwardsScreen(
    hosts: List<ConnectionProfile>,
    rules: List<PortForwardRule>,
    activeForwards: List<PortForwardRuntimeState>,
    sessions: List<TerminalSessionState>,
    onSaveRule: (PortForwardRule, EditorSaveOperation) -> Unit,
    onRemoveRule: (String) -> Unit,
    onStartRule: (String, PortForwardRule) -> Unit,
    onStartOnNewConnection: (ConnectionProfile, PortForwardRule) -> Unit,
    onStopRule: (String, String) -> Unit,
    onRefreshActivity: () -> Unit = {},
    onSaveAndRestart: ((PortForwardRestart, EditorSaveOperation) -> Unit)? = null,
    onCopyAddress: (PortForwardRuntimeState) -> Unit = {},
) {
    var editingRuleId by rememberSaveable { mutableStateOf<String?>(null) }
    var showRuleEditor by rememberSaveable { mutableStateOf(false) }
    // Connection counts are read from the listeners only while this screen is shown.
    val anyActive = activeForwards.any { it.phase == PortForwardRuntimePhase.ACTIVE }
    LaunchedEffect(anyActive) {
        while (anyActive) {
            onRefreshActivity()
            delay(2_000)
        }
    }
    // SSH and Mosh terminals both expose an authenticated SSH feature carrier.
    val openFeatureSessions = sessions.filter {
        it.phase == TerminalSessionPhase.OPEN &&
            it.kind == SessionKind.TERMINAL
    }

    val hostsById = hosts.associateBy { it.id }
    val visibleRules = forwardConfigurations(rules, activeForwards, sessions)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(stringResource(R.string.ui_port_forwarding), style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.ui_local_remote_and_socks5_forwards_attach_to_an_open_ssh_session_and_stop),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item {
            Button(
                onClick = {
                    editingRuleId = null
                    showRuleEditor = true
                },
                enabled = hosts.isNotEmpty(),
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.ui_new_forward))
            }
        }
        if (hosts.isEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(R.string.ui_create_a_host_profile_before_adding_a_port_forward),
                        modifier = Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (visibleRules.isEmpty() && hosts.isNotEmpty()) {
            item {
                Text(
                    stringResource(R.string.ui_no_port_forwarding_rules_yet_a_rule_can_start_automatically_after_connec),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(visibleRules, key = { it.key }) { configuration ->
            val saved = configuration.saved
            val rule = saved ?: configuration.displayed
            val profile = hostsById[rule.profileId]
            val visibleRuntime = configuration.runtime
            val running = configuration.running
            val displayed = configuration.displayed
            val session = configuration.session
            val unconfirmedStop = visibleRuntime?.takeIf { it.awaitingRemoteStop(session) }
            val currentHost = session?.takeIf { configuration.listener != null }
            val savedRoute = profile?.sessionRoute(hosts)
            val pendingEdit = configuration.differsFromSaved(profile, savedRoute)
            val previousListener = visibleRuntime?.previousListener == true
            val eligibleSession = openFeatureSessions.firstOrNull {
                profile != null && savedRoute != null && it.matchesForwardHost(profile, savedRoute)
            }
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    val title = stringResource(
                        R.string.port_forward_title,
                        displayed.type.label(),
                        currentHost?.title ?: hostsById[displayed.profileId]?.label ?: stringResource(R.string.port_forward_deleted_host),
                    )
                    Text(
                        when {
                            previousListener || (pendingEdit && running == null) -> stringResource(R.string.forward_previous, title)
                            pendingEdit -> stringResource(R.string.port_forward_in_use, title)
                            else -> title
                        },
                        fontWeight = FontWeight.SemiBold,
                        color = if (pendingEdit) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    if (currentHost != null) ForwardHostLine(currentHost.endpoint, currentHost.username, currentHost.route)
                    Text(
                        displayed.displayDescription(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (visibleRuntime?.needsCleanup == true) {
                        visibleRuntime.boundAddress?.let { address ->
                            Text(stringResource(R.string.forward_last_binding, address),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (pendingEdit) {
                        val savedTitle = stringResource(
                            R.string.port_forward_title,
                            rule.type.label(),
                            profile?.label ?: stringResource(R.string.port_forward_deleted_host),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.port_forward_saved_next_start, savedTitle),
                            fontWeight = FontWeight.SemiBold)
                        if (profile != null) ForwardHostLine(profile.endpoint, profile.username, savedRoute)
                        Text(rule.displayDescription(), style = MaterialTheme.typography.bodySmall)
                        if (running?.phase == PortForwardRuntimePhase.ACTIVE) Text(
                            stringResource(R.string.port_forward_restart_notice),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                        )
                    } else if (saved == null && running != null) {
                        Text(stringResource(R.string.port_forward_missing_rule),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    if (saved != null && running != null) {
                        val startup = stringResource(if (saved.startOnConnect) R.string.ui_start_on_connection else R.string.forward_manual)
                        val savedSummary = if (pendingEdit) startup else stringResource(R.string.forward_saved_matches, startup)
                        Text(savedSummary, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // A forward without a terminal session runs on a connection
                    // opened only for it, which is worth showing: it explains why
                    // the host is connected while no terminal is open.
                    val carrierText = when (visibleRuntime?.carrier) {
                        PortForwardCarrier.DEDICATED -> stringResource(R.string.ui_own_connection)
                        PortForwardCarrier.MOSH_COMPANION -> stringResource(R.string.port_forward_carrier_mosh)
                        PortForwardCarrier.SSH_SESSION -> stringResource(R.string.port_forward_carrier_ssh)
                        null -> if (running != null && currentHost?.kind == SessionKind.PORT_FORWARD)
                            stringResource(R.string.ui_own_connection) else null
                    }
                    val status = visibleRuntime?.let { runtime ->
                        when (runtime.phase) {
                            PortForwardRuntimePhase.ACTIVE -> stringResource(R.string.ui_running)
                            PortForwardRuntimePhase.STARTING -> stringResource(R.string.ui_starting)
                            PortForwardRuntimePhase.WAITING_FOR_NETWORK -> stringResource(R.string.port_forward_waiting_network)
                            PortForwardRuntimePhase.RECONNECTING -> stringResource(R.string.port_forward_reconnecting)
                            PortForwardRuntimePhase.WAITING_FOR_CLOSE -> stringResource(R.string.forward_waiting_for_close)
                            PortForwardRuntimePhase.WAITING_FOR_OPERATION -> stringResource(R.string.port_forward_waiting_operation)
                            PortForwardRuntimePhase.STOPPING -> stringResource(
                                if (runtime.boundAddress == null) R.string.forward_stopping_open else R.string.port_forward_stopping,
                            )
                            PortForwardRuntimePhase.FAILED -> stringResource(R.string.ui_failed)
                            PortForwardRuntimePhase.STOPPED -> stringResource(R.string.port_forward_status_stop_sent)
                        }
                    } ?: if (rule.startOnConnect) stringResource(R.string.ui_start_on_connection) else stringResource(R.string.ui_not_started)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        listOfNotNull(status, carrierText).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    // Fixed slot, like the failure detail below: address and activity while
                    // running, the stop caveat after an unconfirmed remote stop.
                    val active = running?.takeIf { it.phase == PortForwardRuntimePhase.ACTIVE }
                    ForwardBinding(active, onCopyAddress)
                    val infoText = when {
                        active != null -> listOfNotNull(
                            stringResource(R.string.port_forward_connections, active.activeConnections, active.totalConnections),
                            active.lastActivityEpochMillis?.let { at ->
                                stringResource(R.string.port_forward_last_activity,
                                    android.text.format.DateUtils.getRelativeTimeSpanString(at).toString())
                            },
                        ).joinToString("\n")
                        unconfirmedStop != null -> stringResource(
                            if (saved == null && !previousListener) R.string.port_forward_removed_unconfirmed else R.string.port_forward_stop_unconfirmed,
                        )
                        visibleRuntime?.nextRetryEpochMillis != null -> {
                            val locale = androidx.compose.ui.platform.LocalResources.current.configuration.locales[0]
                            val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.MEDIUM, locale)
                                .format(java.util.Date(visibleRuntime.nextRetryEpochMillis))
                            stringResource(R.string.forward_next_retry, time)
                        }
                        else -> ""
                    }
                    Text(
                        text = infoText,
                        modifier = if (infoText.isEmpty()) Modifier.height(0.dp) else Modifier.padding(top = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // A dedicated connection publishes its session and forward state back-to-back.
                    // Keep these dynamic slots in the lazy item instead of removing several child
                    // groups in one frame, which can corrupt Compose's pending node removals.
                    val failureDetail = visibleRuntime
                        ?.takeIf { it.phase == PortForwardRuntimePhase.FAILED }
                        ?.detail
                        ?.takeIf(String::isNotBlank)
                        .orEmpty()
                    Spacer(Modifier.height(if (failureDetail.isEmpty()) 0.dp else 4.dp))
                    Text(
                        text = failureDetail,
                        modifier = if (failureDetail.isEmpty()) Modifier.height(0.dp) else Modifier,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(12.dp))
                    val canStart = saved != null && profile != null && visibleRuntime?.stopOutcome != PortForwardStopOutcome.FAILED
                    if (saved != null || running != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val startText = stringResource(R.string.common_start)
                        val cancelRetry = running?.recovering == true || running?.phase == PortForwardRuntimePhase.RECONNECTING
                        val stopText = stringResource(if (cancelRetry) R.string.forward_cancel_retry else R.string.common_stop)
                        Button(
                            onClick = {
                                if (running != null) {
                                    onStopRule(running.sessionId, rule.id)
                                } else {
                                    if (eligibleSession != null) {
                                        onStartRule(eligibleSession.id, rule)
                                    } else if (profile != null) {
                                        onStartOnNewConnection(profile, rule)
                                    }
                                }
                            },
                            enabled = running?.phase != PortForwardRuntimePhase.STOPPING && (running != null || canStart),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        ) { Text(if (running == null) startText else stopText) }
                        if (saved != null) {
                            OutlinedButton(
                                onClick = {
                                    editingRuleId = rule.id
                                    showRuleEditor = true
                                },
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            ) { Text(stringResource(R.string.common_edit)) }
                            TextButton(onClick = { onRemoveRule(rule.id) }) { Text(stringResource(R.string.common_remove)) }
                        }
                    }
                    val showDedicatedConnectionHint = running == null && canStart && eligibleSession == null
                    val dedicatedConnectionHint =
                        stringResource(R.string.ui_starting_opens_a_connection_dedicated_to_this_forward_so_no_terminal_is)
                    Spacer(Modifier.height(if (showDedicatedConnectionHint) 8.dp else 0.dp))
                    Text(
                        text = if (showDedicatedConnectionHint) dedicatedConnectionHint else "",
                        modifier = if (showDedicatedConnectionHint) Modifier else Modifier.height(0.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    if (showRuleEditor) {
        val editingRule = editingRuleId?.let { id -> rules.firstOrNull { it.id == id } }
        if (editingRuleId != null && editingRule == null) {
            LaunchedEffect(editingRuleId) {
                showRuleEditor = false
                editingRuleId = null
            }
        } else {
            PortForwardRuleDialog(
                initial = editingRule,
                hosts = hosts,
                onDismiss = {
                    showRuleEditor = false
                    editingRuleId = null
                },
                onSave = onSaveRule,
                listener = activeForwards.firstOrNull {
                    it.runtimeId == editingRule?.id && it.phase == PortForwardRuntimePhase.ACTIVE
                },
                onSaveAndRestart = onSaveAndRestart,
            )
        }
    }
}

/** Keep the row in place across listener transitions, even when there is no binding to show. */
@Composable
private fun ForwardBinding(active: PortForwardRuntimeState?, onCopyAddress: (PortForwardRuntimeState) -> Unit) {
    val address = active?.boundAddress
    Row(
        modifier = if (address == null) Modifier.height(0.dp) else Modifier.padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = address?.let { stringResource(R.string.port_forward_bound, it) }.orEmpty(),
            modifier = Modifier.weight(1f, fill = false),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (active != null && active.localClientAddress() != null) {
            val label = stringResource(R.string.forward_copy_address)
            TooltipBox(
                positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
                tooltip = { PlainTooltip { Text(label) } },
                state = rememberTooltipState(),
                focusable = false,
            ) {
                IconButton(onClick = { onCopyAddress(active) }) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = label, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

/** Show dial-time values separately from the saved host, including the ordered jump path. */
@Composable
private fun ForwardHostLine(endpoint: String, username: String?, route: SessionRoute?) {
    val account = username?.let { "$it@$endpoint" } ?: endpoint
    val jumps = route?.jumps?.takeIf { it.isNotEmpty() }?.joinToString(" → ") { "${it.username}@${it.endpoint}" }
    Text(
        listOfNotNull(account, route?.network?.label(), jumps?.let { stringResource(R.string.port_forward_via_jumps, it) })
            .joinToString(" · "),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Edits forwarding endpoints without overwriting saved or user-entered addresses. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PortForwardRuleDialog(
    initial: PortForwardRule?,
    hosts: List<ConnectionProfile>,
    onDismiss: () -> Unit,
    onSave: (PortForwardRule, EditorSaveOperation) -> Unit,
    listener: PortForwardRuntimeState? = null,
    onSaveAndRestart: ((PortForwardRestart, EditorSaveOperation) -> Unit)? = null,
) {
    val save = retainedEditorSave(onDismiss)
    var approval by remember(initial, listener?.listenerGeneration, hosts) { mutableStateOf<PortForwardRestart?>(null) }
    var profileId by rememberSaveable(initial?.id) { mutableStateOf(initial?.profileId ?: hosts.firstOrNull()?.id.orEmpty()) }
    var type by rememberSaveable(initial?.id) { mutableStateOf(initial?.type ?: PortForwardType.LOCAL) }
    var bindHost by rememberSaveable(initial?.id) { mutableStateOf(initial?.bindHost ?: "127.0.0.1") }
    var bindPort by rememberSaveable(initial?.id) { mutableStateOf(initial?.bindPort?.toString().orEmpty()) }
    var destinationHost by rememberSaveable(initial?.id) { mutableStateOf(if (initial == null) "127.0.0.1" else initial.destinationHost.orEmpty()) }
    var destinationPort by rememberSaveable(initial?.id) { mutableStateOf(initial?.destinationPort?.toString().orEmpty()) }
    var startOnConnect by rememberSaveable(initial?.id) { mutableStateOf(initial?.startOnConnect ?: false) }
    val hostsById = remember(hosts) { hosts.associateBy { it.id } }
    val selectedHost = hostsById[profileId]
    val bindPortValue = bindPort.toIntOrNull()
    val destinationPortValue = destinationPort.toIntOrNull()
    val validDestination = type == PortForwardType.DYNAMIC ||
        (destinationHost.isNotBlank() && destinationPortValue in 1..65535)
    val canSave = selectedHost != null && bindPortValue in 1..65535 && validDestination

    fun editedRule() = PortForwardRule(
        id = initial?.id ?: UUID.randomUUID().toString(),
        profileId = profileId,
        type = type,
        bindHost = bindHost.trim().ifEmpty { "127.0.0.1" },
        bindPort = requireNotNull(bindPortValue),
        destinationHost = destinationHost.trim().takeIf { type != PortForwardType.DYNAMIC && it.isNotEmpty() },
        destinationPort = destinationPortValue.takeIf { type != PortForwardType.DYNAMIC },
        startOnConnect = startOnConnect,
    )

    AlertDialog(
        properties = DialogProperties(decorFitsSystemWindows = false),
        modifier = Modifier.safeDrawingPadding(),
        onDismissRequest = { if (!save.busy) onDismiss() },
        title = { Text(if (initial == null) stringResource(R.string.ui_new_port_forward) else stringResource(R.string.ui_edit_port_forward)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (listener != null) {
                    Text(stringResource(R.string.port_forward_save_hint),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                HostEditorChoice(
                    title = stringResource(R.string.ui_host),
                    summary = selectedHost?.label ?: stringResource(R.string.port_forward_select_host),
                    selected = profileId,
                    options = hosts.map { it.id },
                    optionLabel = { id -> hostsById.getValue(id).let { "${it.label}\n${it.username}@${it.endpoint}" } },
                    onSelect = { profileId = it },
                    tag = "forward_host",
                    searchable = true,
                    error = selectedHost == null,
                )
                Text(stringResource(R.string.ui_type), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PortForwardType.entries.forEach { option ->
                        FilterChip(
                            selected = type == option,
                            onClick = { type = option },
                            label = { Text(option.label()) },
                            modifier = Modifier.testTag("forward_type_${option.name}"),
                        )
                    }
                }
                Text(stringResource(when (type) {
                    PortForwardType.LOCAL -> R.string.port_forward_local_summary
                    PortForwardType.REMOTE -> R.string.port_forward_remote_summary
                    PortForwardType.DYNAMIC -> R.string.port_forward_dynamic_summary
                }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = bindHost,
                    onValueChange = { bindHost = it },
                    label = { Text(stringResource(if (type == PortForwardType.REMOTE) R.string.port_forward_server_bind else R.string.port_forward_phone_bind)) },
                    supportingText = if (type == PortForwardType.DYNAMIC && bindHost.trim().let { it.isNotEmpty() && it.lowercase() !in LOOPBACK_BIND_HOSTS }) {
                        { Text(stringResource(R.string.port_forward_dynamic_public_bind_warning), color = MaterialTheme.colorScheme.error) }
                    } else null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("forward_bind_address"),
                )
                OutlinedTextField(
                    value = bindPort,
                    onValueChange = { bindPort = it.filter(Char::isDigit).take(5) },
                    label = { Text(stringResource(if (type == PortForwardType.REMOTE) R.string.port_forward_server_port else R.string.port_forward_phone_port)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = bindPort.isNotEmpty() && bindPortValue !in 1..65535,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (type != PortForwardType.DYNAMIC) {
                    OutlinedTextField(
                        value = destinationHost,
                        onValueChange = { destinationHost = it },
                        label = { Text(stringResource(if (type == PortForwardType.REMOTE) R.string.port_forward_phone_destination else R.string.port_forward_server_destination)) },
                        supportingText = { Text(stringResource(if (type == PortForwardType.REMOTE) R.string.port_forward_phone_destination_summary else R.string.port_forward_server_destination_summary)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("forward_destination_address"),
                    )
                    OutlinedTextField(
                        value = destinationPort,
                        onValueChange = { destinationPort = it.filter(Char::isDigit).take(5) },
                        label = { Text(stringResource(R.string.ui_destination_port)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        isError = destinationPort.isNotEmpty() && destinationPortValue !in 1..65535,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text(stringResource(R.string.ui_a_socks5_proxy_does_not_need_a_destination_host_or_port), style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = startOnConnect, onCheckedChange = { startOnConnect = it })
                    Text(stringResource(R.string.ui_start_on_connection))
                }
            }
        },
        confirmButton = {
            Column {
                save.error?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
                if (listener != null && initial != null && onSaveAndRestart != null) {
                    TextButton(
                        onClick = {
                            if (selectedHost != null) approval = PortForwardRestart(
                                listener, initial, editedRule(), selectedHost, selectedHost.sessionRoute(hosts),
                            )
                        },
                        enabled = canSave && !save.busy,
                        modifier = Modifier.testTag("forward_save_restart"),
                    ) { Text(stringResource(R.string.forward_save_restart)) }
                }
                TextButton(
                    onClick = { onSave(editedRule(), save) },
                    enabled = canSave && !save.busy,
                ) { Text(stringResource(if (save.busy) R.string.vault_saving else R.string.common_save)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !save.busy) { Text(stringResource(R.string.common_cancel)) } },
    )

    approval?.let { request ->
        AlertDialog(
            onDismissRequest = { approval = null },
            title = { Text(stringResource(R.string.forward_confirm_restart_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.forward_restart_warning), color = MaterialTheme.colorScheme.error)
                    Text(request.target.label, fontWeight = FontWeight.SemiBold)
                    ForwardHostLine(request.target.endpoint, request.target.username, request.route)
                    Text(request.replacement.displayDescription())
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    approval = null
                    onSaveAndRestart?.invoke(request, save)
                }, modifier = Modifier.testTag("forward_confirm_restart")) {
                    Text(stringResource(R.string.forward_save_restart))
                }
            },
            dismissButton = {
                TextButton(onClick = { approval = null }, modifier = Modifier.testTag("forward_cancel_restart")) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

@Composable
private fun PortForwardRule.displayDescription(): String {
    fun endpoint(host: String, port: String) = if (':' in host) "[$host]:$port" else "$host:$port"
    val bind = endpoint(bindHost, bindPort.toString())
    val destination = endpoint(destinationHost.orEmpty(), destinationPort?.toString() ?: "?")
    return when (type) {
        PortForwardType.LOCAL -> stringResource(R.string.port_forward_local_direction, bind, destination)
        PortForwardType.REMOTE -> stringResource(R.string.port_forward_remote_direction, bind, destination)
        PortForwardType.DYNAMIC -> stringResource(R.string.port_forward_dynamic_direction, bind)
    }
}

@Composable
private fun PortForwardType.label(): String = stringResource(
    when (this) {
        PortForwardType.LOCAL -> R.string.port_forward_type_local
        PortForwardType.REMOTE -> R.string.port_forward_type_remote
        PortForwardType.DYNAMIC -> R.string.port_forward_type_dynamic
    },
)
