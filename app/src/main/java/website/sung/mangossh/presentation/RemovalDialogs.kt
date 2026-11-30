package website.sung.mangossh.presentation

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import website.sung.mangossh.R
import website.sung.mangossh.data.vault.AuthenticationSummary
import website.sung.mangossh.domain.ConnectionProfile

internal sealed interface PendingRemovalRequest {
    val id: String

    data class Host(override val id: String) : PendingRemovalRequest
    data class Authentication(override val id: String) : PendingRemovalRequest
    data class PortForward(override val id: String) : PendingRemovalRequest
    data class Snippet(override val id: String) : PendingRemovalRequest
}

@Composable
internal fun RemovalConfirmationDialog(
    request: PendingRemovalRequest,
    hosts: List<ConnectionProfile>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    authentications: List<AuthenticationSummary> = emptyList(),
) {
    val (title, message) = when (request) {
        is PendingRemovalRequest.Host -> stringResource(R.string.ui_remove_host) to
            stringResource(R.string.ui_the_host_and_its_port_forwarding_rules_will_be_permanently_removed_this)

        is PendingRemovalRequest.Authentication -> stringResource(R.string.authentication_remove) to
            stringResource(R.string.authentication_remove_message)

        is PendingRemovalRequest.PortForward -> stringResource(R.string.ui_remove_port_forward) to
            stringResource(R.string.ui_this_port_forwarding_rule_will_be_permanently_removed_this_cannot_be_und)

        is PendingRemovalRequest.Snippet -> stringResource(R.string.ui_remove_snippet) to
            stringResource(R.string.ui_this_snippet_will_be_permanently_removed_and_linked_host_profiles_will_s)
    }
    val dependencies = hosts.filter { host ->
        when (request) {
            is PendingRemovalRequest.Host -> request.id in host.jumpProfileIds
            is PendingRemovalRequest.Authentication -> host.authenticationId == request.id ||
                authentications.firstOrNull { it.id == request.id }?.keyId?.let { key ->
                    authentications.none { it.id != request.id && it.keyId == key } &&
                        key in host.agentPolicy.allowedKeyIds.orEmpty()
                } == true
            else -> false
        }
    }.joinToString("\n") { it.label }
    if (request is PendingRemovalRequest.Host && dependencies.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(title) },
            text = { Text(stringResource(R.string.host_dependencies_blocked, dependencies)) },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_ok)) } },
        )
        return
    }
    DestructiveConfirmationDialog(
        title = title,
        message = message + if (dependencies.isNotEmpty()) "\n\n" + stringResource(R.string.host_dependencies, dependencies) else "",
        onDismiss = onDismiss,
        onConfirm = onConfirm,
    )
}

/**
 * Shared confirmation boundary for irreversible vault mutations.
 *
 * Keeping the final callback behind an explicit confirmation prevents an
 * accidental tap from deleting encrypted profiles, keys, or dependent data.
 */
@Composable
internal fun DestructiveConfirmationDialog(
    title: String,
    message: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        modifier = Modifier.testTag("removal-confirmation-dialog"),
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(
                modifier = Modifier.testTag("confirm-removal"),
                onClick = onConfirm,
            ) {
                Text(stringResource(R.string.ui_remove_permanently))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.ui_keep))
            }
        },
    )
}
