package website.sung.mangossh.presentation

import android.net.Uri
import website.sung.mangossh.presentation.rememberAppDocumentLauncher
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import website.sung.mangossh.R
import website.sung.mangossh.session.RemoteFileMessage
import website.sung.mangossh.session.ScpTransferDirection
import website.sung.mangossh.session.ScpTransferKind
import website.sung.mangossh.session.ScpTransferPhase
import website.sung.mangossh.session.ScpTransferState
import website.sung.mangossh.session.TransferRate
import website.sung.mangossh.session.requiresRestart
import website.sung.mangossh.session.canCancel
import website.sung.mangossh.session.canOpenLocally
import website.sung.mangossh.session.canOpenRemote
import website.sung.mangossh.session.canPause
import website.sung.mangossh.session.canResume
import website.sung.mangossh.session.canRetry
import website.sung.mangossh.session.isActive
import website.sung.mangossh.session.isFinished

/**
 * Combined progress of the transfers still moving bytes, or null when none of
 * them reported a total size.
 *
 * Only unfinished transfers count: a finished record would otherwise keep the
 * host list indicator pinned at whatever fraction it ended on.
 */
internal fun aggregateTransferProgress(transfers: List<ScpTransferState>): Float? {
    val measurable = transfers.filter { transfer ->
        transfer.isActive && (transfer.totalBytes ?: 0L) > 0L
    }
    if (measurable.isEmpty()) return null
    val total = measurable.sumOf { it.totalBytes ?: 0L }
    if (total <= 0L) return null
    val transferred = measurable.sumOf { it.transferredBytes }
    return (transferred.toFloat() / total.toFloat()).coerceIn(0f, 1f)
}

/**
 * Host-list top bar entry point for file transfers.
 *
 * The ring around the icon carries aggregate progress while transfers run and
 * disappears once only history is left, so the action stays reachable without
 * suggesting work is still happening.
 */
@Composable
internal fun FileTransferStatusAction(
    transfers: List<ScpTransferState>,
    onClick: () -> Unit,
    remoteActiveCount: Int = 0,
) {
    val activeCount = transfers.count { it.isActive } + remoteActiveCount
    val progress = aggregateTransferProgress(transfers)
    BadgedBox(
        badge = {
            if (activeCount > 0) {
                Badge { Text(activeCount.toString()) }
            }
        },
    ) {
        IconButton(onClick = onClick, modifier = Modifier.testTag("home-transfers-action")) {
            Box(contentAlignment = Alignment.Center) {
                if (activeCount > 0) {
                    if (progress != null) {
                        CircularProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.size(36.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier = Modifier.size(36.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                }
                Icon(
                    Icons.Outlined.SwapVert,
                    contentDescription = stringResource(R.string.ui_file_transfers),
                )
            }
        }
    }
}

/**
 * Detail view for every transfer this process still remembers.
 *
 * Names, remote paths, and the entry a directory transfer is on are user or
 * server data and are rendered verbatim; only the fixed chrome is localized.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileTransfersSheet(
    transfers: List<ScpTransferState>,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onCancel: (String) -> Unit,
    onRetry: (String) -> Unit,
    onOpenRemoteDirectory: (ScpTransferState) -> Unit,
    onClearFinished: () -> Unit,
    onDismiss: () -> Unit,
    onReconnect: (ScpTransferState) -> Unit = {},
    operations: List<website.sung.mangossh.session.RemoteOperationState> = emptyList(),
    onCancelOperation: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val directoryBrowser = rememberAppDocumentLauncher(BrowseDownloadedDirectoryContract()) { document ->
        if (document != null) scope.launch { launchDocumentViewIntent(context, document) }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.ui_file_transfers),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onClearFinished,
                enabled = transfers.any { it.isFinished } || operations.any { !it.active },
            ) {
                Text(stringResource(R.string.ui_clear_finished))
            }
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(operations.reversed(), key = { "operation-${it.id}" }) { operation ->
                RemoteOperationCard(operation) { onCancelOperation(operation.id) }
            }
            items(transfers.reversed(), key = { it.id }) { transfer ->
                TransferCard(
                    transfer = transfer,
                    onPause = { onPause(transfer.id) },
                    onResume = { onResume(transfer.id) },
                    onCancel = { onCancel(transfer.id) },
                    onRetry = { onRetry(transfer.id) },
                    onReconnect = { onReconnect(transfer) },
                    onOpen = {
                        if (transfer.canOpenLocally) {
                            scope.launch {
                                val uri = transfer.localUri?.let(Uri::parse) ?: return@launch
                                if (transfer.kind == ScpTransferKind.DIRECTORY) {
                                    launchDirectoryViewIntent(context, uri) { directoryBrowser.launch(it) }
                                } else {
                                    launchDocumentViewIntent(context, uri)
                                }
                            }
                        } else {
                            onOpenRemoteDirectory(transfer)
                        }
                    },
                )
            }
        }
    }
}

@Composable
internal fun TransferCard(
    transfer: ScpTransferState,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onReconnect: () -> Unit,
    onOpen: () -> Unit,
) {
    val context = LocalContext.current
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            val upload = transfer.direction == ScpTransferDirection.UPLOAD
            val directory = transfer.kind == ScpTransferKind.DIRECTORY
            val label = when {
                upload && directory -> stringResource(R.string.ui_upload_folder)
                upload -> stringResource(R.string.ui_upload_file)
                directory -> stringResource(R.string.ui_download_folder)
                else -> stringResource(R.string.ui_download_file)
            }
            Text(
                text = "$label · ${transfer.displayName}",
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = transfer.remotePath,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
            // A skipped single file finishes the task without publishing a new file to open.
            if (!directory && transfer.phase == ScpTransferPhase.COMPLETED && transfer.skippedItems > 0) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.transfer_file_skipped),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return@Column
            }
            // Byte counters are only reported by SFTP transfers started from
            // the remote file browser.
            val totalBytes = transfer.totalBytes
            if (totalBytes != null && totalBytes > 0L) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = {
                        (transfer.transferredBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${formatByteSize(context, transfer.transferredBytes)} / ${formatByteSize(context, totalBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (totalBytes == null && transfer.transferredBytes > 0) {
                Text(formatByteSize(context, transfer.transferredBytes), style = MaterialTheme.typography.labelSmall)
            }
            if (transfer.phase == ScpTransferPhase.RUNNING) {
                transfer.rate?.let { TransferSpeedLine(it, transfer) }
            }
            val totalItems = transfer.totalItems
            if (transfer.kind == ScpTransferKind.DIRECTORY && totalItems != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.transfer_counts, transfer.completedItems, totalItems, transfer.skippedItems, transfer.failedItems),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            transfer.currentItem?.let { item ->
                Text(
                    text = item,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
            }
            Spacer(Modifier.height(4.dp))
            val failed = transfer.phase == ScpTransferPhase.FAILED
            val waitingForReconnect = transfer.awaitingReconnect && !transfer.controllable &&
                transfer.phase != ScpTransferPhase.COMPLETED
            val detachedLine = waitingForReconnect || !transfer.controllable && !transfer.isFinished
            // The line below the status already says what to do about the closed
            // connection; repeating "session closed" here would contradict it.
            val detail = transfer.detail
                ?.takeUnless { detachedLine && it == RemoteFileMessage.TransferSessionClosed }
            Text(
                text = listOfNotNull(transfer.phase.label(upload), detail?.toUiText()?.asString())
                    .joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
            transfer.recoveryHint()?.let { hint ->
                Text(
                    text = stringResource(hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (waitingForReconnect && transfer.profileId != null) {
                    TransferAction(Icons.Outlined.Refresh, stringResource(R.string.terminal_reconnect), onReconnect)
                }
                if (transfer.canPause) {
                    TransferAction(Icons.Outlined.Pause, stringResource(R.string.ui_pause), onPause)
                }
                if (transfer.phase == ScpTransferPhase.PAUSED && !transfer.requiresRestart) {
                    TransferAction(Icons.Outlined.PlayArrow, stringResource(R.string.transfer_resume), onResume, enabled = transfer.canResume)
                }
                if (transfer.canCancel) {
                    TransferAction(Icons.Outlined.Cancel, stringResource(R.string.ui_cancel_transfer), onCancel)
                }
                if (transfer.phase == ScpTransferPhase.FAILED || transfer.phase == ScpTransferPhase.CANCELLED ||
                    transfer.phase == ScpTransferPhase.PAUSED && transfer.requiresRestart) {
                    val retryLabel = if (transfer.phase == ScpTransferPhase.PAUSED) R.string.transfer_restart else R.string.common_retry
                    TransferAction(Icons.Outlined.Refresh, stringResource(retryLabel), onRetry, enabled = transfer.canRetry)
                }
                if (transfer.canOpenLocally || transfer.canOpenRemote) {
                    TransferAction(Icons.AutoMirrored.Outlined.OpenInNew, stringResource(R.string.common_open), onOpen)
                }
            }
        }
    }
}

@Composable
private fun TransferAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(icon, contentDescription = label)
    }
}

@Composable
private fun ScpTransferPhase.label(upload: Boolean): String = when (this) {
    ScpTransferPhase.QUEUED -> stringResource(R.string.ui_queued)
    ScpTransferPhase.PREPARING -> stringResource(R.string.transfer_preparing)
    ScpTransferPhase.SCANNING -> stringResource(R.string.transfer_scanning)
    ScpTransferPhase.AWAITING_CONFIRMATION -> stringResource(R.string.transfer_awaiting_confirmation)
    ScpTransferPhase.RUNNING -> stringResource(if (upload) R.string.transfer_uploading else R.string.transfer_downloading)
    ScpTransferPhase.VERIFYING -> stringResource(R.string.transfer_verifying)
    ScpTransferPhase.COMMITTING -> stringResource(R.string.transfer_committing)
    ScpTransferPhase.PAUSED -> stringResource(R.string.ui_paused)
    ScpTransferPhase.COMPLETED -> stringResource(R.string.ui_completed)
    ScpTransferPhase.FAILED -> stringResource(R.string.ui_failed)
    ScpTransferPhase.CANCELLED -> stringResource(R.string.ui_cancelled)
}

/** Keep the action explanation consistent with the same rules used by the manager. */
internal fun ScpTransferState.recoveryHint(): Int? = when {
    isActive || phase == ScpTransferPhase.COMPLETED -> null
    localUri == null -> R.string.transfer_missing_document
    !controllable && awaitingReconnect && (phase != ScpTransferPhase.PAUSED || requiresRestart) ->
        R.string.transfer_reconnect_restart
    !controllable && awaitingReconnect -> R.string.transfer_awaiting_reconnect
    !controllable -> R.string.remote_file_transfer_session_closed
    phase == ScpTransferPhase.PAUSED && requiresRestart -> R.string.transfer_incomplete_source
    phase == ScpTransferPhase.PAUSED && kind == ScpTransferKind.DIRECTORY -> R.string.transfer_resume_directory
    phase == ScpTransferPhase.PAUSED && transferredBytes > 0L -> R.string.transfer_resume_file
    phase == ScpTransferPhase.PAUSED -> R.string.transfer_resume_queued
    detail == RemoteFileMessage.CommitFailure -> R.string.transfer_check_before_retry
    canRetry -> R.string.transfer_retry_from_start
    else -> null
}

/** Expire the last throughput sample even if a stalled transport never posts a new chunk. */
@Composable
private fun TransferSpeedLine(rate: TransferRate, transfer: ScpTransferState) {
    val deadline = rate.elapsedMillis + TransferRate.STALE_MILLIS
    var fresh by remember(rate) { mutableStateOf(android.os.SystemClock.elapsedRealtime() < deadline) }
    LaunchedEffect(rate) {
        delay((deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
        fresh = false
    }
    if (!fresh) return
    val speed = formatByteSize(LocalContext.current, rate.bytesPerSecond)
    val seconds = rate.remainingSeconds(transfer.transferredBytes, transfer.totalBytes)
        ?.takeIf { transfer.skippedItems == 0 }
    val label = if (seconds == null) stringResource(R.string.transfer_speed, speed)
    else stringResource(R.string.transfer_speed_eta, speed, android.text.format.DateUtils.formatElapsedTime(seconds))
    Text(label, modifier = Modifier.testTag("transfer-rate"), style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}
