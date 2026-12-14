package website.sung.mangossh.presentation

import android.content.ActivityNotFoundException
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import java.net.URI
import java.net.URISyntaxException
import website.sung.mangossh.R

private val hiddenLinkCharacters = Regex("""[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]""")

/** Terminal output is untrusted. Never infer a scheme or launch an ambiguous authority or hidden target. */
internal fun canOpenTerminalLink(target: String): Boolean {
    if (hiddenLinkCharacters.containsMatchIn(target) || '\\' in target) return false
    val uri = try {
        URI(target)
    } catch (_: URISyntaxException) {
        return false
    }
    val authority = uri.rawAuthority ?: return false
    return (uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("http", ignoreCase = true)) &&
        !uri.host.isNullOrBlank() && uri.rawUserInfo == null && '%' !in authority && !authority.endsWith(':') &&
        (uri.port == -1 || uri.port in 1..65535)
}

/** Show the actual destination, including invisible formatting controls, before any external action. */
@Composable
internal fun TerminalHyperlinkDialog(target: String, onDismiss: () -> Unit, onCopy: () -> Unit) {
    val handler = LocalUriHandler.current
    val canOpen = remember(target) { canOpenTerminalLink(target) }
    val display = remember(target) {
        hiddenLinkCharacters.replace(target) { "\\u" + it.value.first().code.toString(16).padStart(4, '0') }
    }
    var openFailed by remember(target) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.terminal_link_target)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = display,
                    modifier = Modifier.testTag("terminal_link_target"),
                    style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr),
                )
                if (openFailed) {
                    Text(stringResource(R.string.terminal_link_open_failed), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onCopy, modifier = Modifier.testTag("terminal_link_copy")) {
                Text(stringResource(R.string.terminal_link_copy))
            }
            if (canOpen) {
                TextButton(
                    modifier = Modifier.testTag("terminal_link_open"),
                    onClick = {
                        try {
                            handler.openUri(target)
                            onDismiss()
                        } catch (_: ActivityNotFoundException) {
                            openFailed = true
                        } catch (_: IllegalArgumentException) {
                            openFailed = true
                        } catch (_: SecurityException) {
                            openFailed = true
                        }
                    },
                ) {
                    Text(stringResource(R.string.common_open))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("terminal_link_cancel")) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}
