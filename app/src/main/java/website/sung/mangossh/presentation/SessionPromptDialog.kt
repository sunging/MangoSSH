package website.sung.mangossh.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import website.sung.mangossh.R
import website.sung.mangossh.session.AuthenticationField
import website.sung.mangossh.session.HostKeyPromptKind
import website.sung.mangossh.session.SessionPrompt
import website.sung.mangossh.session.SessionPromptText
import website.sung.mangossh.session.SessionPromptTextKind

@Composable
internal fun SessionPromptDialog(
    prompt: SessionPrompt,
    onRespond: (List<String>?) -> Unit,
) {
    val promptDensity = LocalDensity.current
    when (prompt) {
        is SessionPrompt.LocalNetworkPermission -> key(prompt.requestId) {
            LocalNetworkPermissionPrompt(onRespond)
        }

        is SessionPrompt.HostKeyVerification -> {
            AlertDialog(
                onDismissRequest = { onRespond(null) },
                title = {
                    Text(
                        stringResource(
                            when (prompt.kind) {
                                HostKeyPromptKind.FIRST_USE -> R.string.ui_verify_server_fingerprint
                                HostKeyPromptKind.CHANGED -> R.string.ui_server_fingerprint_changed
                                HostKeyPromptKind.NEW_KEY_TYPE -> R.string.ui_server_key_type_new
                            },
                        ),
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            stringResource(
                                when (prompt.kind) {
                                    HostKeyPromptKind.FIRST_USE ->
                                        R.string.ui_this_is_the_first_connection_to_this_server_verify_the_fingerprint_with
                                    HostKeyPromptKind.CHANGED ->
                                        R.string.ui_the_saved_server_key_differs_from_this_connection_continue_only_after_co
                                    HostKeyPromptKind.NEW_KEY_TYPE -> R.string.ui_server_key_type_new_message
                                },
                            ),
                        )
                        Text("${prompt.hostname}:${prompt.port} · ${prompt.algorithm}")
                        SelectionContainer {
                            Text(prompt.fingerprint, style = MaterialTheme.typography.bodySmall)
                        }
                        prompt.previousFingerprint?.let { previous ->
                            Text(
                                stringResource(R.string.ui_previous_fingerprint) + previous,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (prompt.trustedKeys.isNotEmpty()) {
                            Text(
                                stringResource(R.string.ui_already_trusted_keys) +
                                    prompt.trustedKeys.joinToString(separator = "\n", prefix = "\n"),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { onRespond(listOf("trust")) }) {
                        Text(
                            stringResource(
                                when (prompt.kind) {
                                    HostKeyPromptKind.FIRST_USE -> R.string.ui_trust_and_connect
                                    HostKeyPromptKind.CHANGED -> R.string.ui_replace_and_trust
                                    HostKeyPromptKind.NEW_KEY_TYPE -> R.string.ui_trust_additional_key
                                },
                            ),
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { onRespond(null) }) { Text(stringResource(R.string.common_cancel)) }
                },
            )
        }

        is SessionPrompt.Authentication -> {
            val answers = remember(prompt.requestId) {
                mutableStateListOf<String>().apply {
                    prompt.fields.forEach { add(if (it.toggle && it.initiallyChecked) AuthenticationField.TOGGLE_ON else "") }
                }
            }
            AlertDialog(
                onDismissRequest = { onRespond(null) },
                title = { Text(prompt.title.asString()) },
                text = {
                    CompositionLocalProvider(LocalDensity provides promptDensity) {
                        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            prompt.instruction?.let { instruction ->
                                SelectionContainer { Text(instruction.asString()) }
                            }
                            prompt.fields.forEachIndexed { index, field ->
                                if (field.toggle) {
                                    val checked = answers[index] == AuthenticationField.TOGGLE_ON
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                            .testTag("authentication_prompt_toggle_$index")
                                            .toggleable(value = checked, role = Role.Checkbox) {
                                                answers[index] = if (it) AuthenticationField.TOGGLE_ON else ""
                                            },
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(checked = checked, onCheckedChange = null)
                                        Text(field.label.asString(), Modifier.padding(start = 8.dp))
                                    }
                                    return@forEachIndexed
                                }
                                OutlinedTextField(
                                    modifier = Modifier.fillMaxWidth().testTag("authentication_prompt_field_$index"),
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = if (field.echo) KeyboardType.Text else KeyboardType.Password,
                                        autoCorrectEnabled = false,
                                    ),
                                    value = answers[index],
                                    onValueChange = { answers[index] = it },
                                    label = {
                                        Text(
                                            field.label.asString().ifBlank {
                                                stringResource(R.string.ui_enter_value)
                                            },
                                        )
                                    },
                                    singleLine = true,
                                    visualTransformation = if (field.echo) {
                                        VisualTransformation.None
                                    } else {
                                        PasswordVisualTransformation()
                                    },
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { onRespond(answers.toList()) }, modifier = Modifier.testTag("authentication_prompt_submit")) {
                        Text(if (prompt.fields.isEmpty()) stringResource(R.string.common_continue) else stringResource(R.string.common_submit))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { onRespond(null) }, modifier = Modifier.testTag("authentication_prompt_cancel")) {
                        Text(stringResource(R.string.common_cancel))
                    }
                },
            )
        }
    }
}

@Composable
private fun SessionPromptText.asString(): String = when (this) {
    is SessionPromptText.Verbatim -> value
    is SessionPromptText.Joined -> parts.map { it.asString() }.joinToString("\n\n")
    is SessionPromptText.App -> when (kind) {
        SessionPromptTextKind.WORKSPACE_UNAVAILABLE -> stringResource(R.string.workspace_unavailable)
        SessionPromptTextKind.WORKSPACE_FALLBACK -> stringResource(R.string.workspace_fallback)
        SessionPromptTextKind.AGENT_TITLE -> stringResource(R.string.agent_signature_title, requireNotNull(argument))
        SessionPromptTextKind.AGENT_INSTRUCTION -> stringResource(R.string.agent_signature_instruction)
        SessionPromptTextKind.PASSWORD_TITLE ->
            stringResource(R.string.authentication_password_title, requireNotNull(argument))
        SessionPromptTextKind.PASSWORD_INSTRUCTION ->
            stringResource(R.string.authentication_password_instruction)
        SessionPromptTextKind.PASSWORD_FIELD ->
            stringResource(R.string.authentication_password_field)
        SessionPromptTextKind.KEY_PASSWORD_FALLBACK_INSTRUCTION -> stringResource(R.string.authentication_key_password_fallback)
        SessionPromptTextKind.INTERACTIVE_FALLBACK_INSTRUCTION -> stringResource(R.string.authentication_interactive_fallback)
        SessionPromptTextKind.REMEMBER_PASSWORD -> stringResource(R.string.authentication_remember_password)
        SessionPromptTextKind.UNLOCK_KEY_TITLE ->
            stringResource(R.string.authentication_unlock_key_title, requireNotNull(argument))
        SessionPromptTextKind.KEY_PASSPHRASE_INSTRUCTION ->
            stringResource(R.string.authentication_key_passphrase_instruction)
        SessionPromptTextKind.KEY_PASSPHRASE_FIELD ->
            stringResource(R.string.authentication_key_passphrase_field)
        SessionPromptTextKind.REMEMBER_KEY_PASSPHRASE ->
            stringResource(R.string.ui_remember_passphrase)
        SessionPromptTextKind.TAILSCALE_LOGIN_TITLE ->
            stringResource(R.string.authentication_tailscale_login_title)
        SessionPromptTextKind.INTERACTIVE_LOGIN_TITLE ->
            stringResource(R.string.authentication_interactive_login_title)
    }
}
