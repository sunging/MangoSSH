package website.sung.mangossh.presentation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import website.sung.mangossh.R
import website.sung.mangossh.domain.HostShortcutPreset

/** Remains visible and removable even during search or when the last host loses its star. */
@Composable
internal fun ActiveFavoritesFilter(clear: () -> Unit) {
    InputChip(
        selected = true,
        onClick = clear,
        label = { Text(stringResource(R.string.host_favorites_only)) },
        leadingIcon = { Icon(Icons.Filled.Star, null, Modifier.size(18.dp)) },
        trailingIcon = { Icon(Icons.Outlined.Close, stringResource(R.string.host_show_all), Modifier.size(18.dp)) },
        modifier = Modifier.padding(horizontal = 16.dp).testTag("host-clear-favorites-filter"),
    )
}

@Composable
internal fun HostShortcutPreset.title(): String = stringResource(when (this) {
    HostShortcutPreset.GLOBAL -> R.string.host_preset_global
    HostShortcutPreset.TERMINAL -> R.string.host_preset_terminal
    HostShortcutPreset.EDITOR -> R.string.host_preset_editor
    HostShortcutPreset.SHELL -> R.string.host_preset_shell
})

/** Only the enclosing host editor commits the new default. */
@Composable
internal fun HostPresetDialog(
    host: String,
    preset: HostShortcutPreset,
    onChoose: (HostShortcutPreset) -> Unit,
    onDismiss: () -> Unit,
) = PresetDialog(host, preset, sessionOnly = false, hostDefault = null,
    onChoose = { onChoose(requireNotNull(it)) }, onDismiss = onDismiss)

/** A null choice follows a saved host. A quick connection has only global and built-in choices. */
@Composable
internal fun SessionPresetDialog(
    host: String,
    hostDefault: HostShortcutPreset?,
    override: HostShortcutPreset?,
    onChoose: (HostShortcutPreset?) -> Unit,
    onDismiss: () -> Unit,
) = PresetDialog(host, override ?: HostShortcutPreset.GLOBAL.takeIf { hostDefault == null },
    sessionOnly = true, hostDefault = hostDefault, onChoose = onChoose, onDismiss = onDismiss)

@Composable
private fun PresetDialog(
    host: String,
    preset: HostShortcutPreset?,
    sessionOnly: Boolean,
    hostDefault: HostShortcutPreset?,
    onChoose: (HostShortcutPreset?) -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by rememberSaveable(preset) { mutableStateOf(preset) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.host_shortcut_preset)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(host, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(if (sessionOnly) R.string.session_preset_hint else R.string.host_presets_hint),
                    style = MaterialTheme.typography.bodySmall)
                Column(Modifier.selectableGroup()) {
                    if (hostDefault != null) {
                        PresetOption("HOST", stringResource(R.string.session_preset_host),
                            stringResource(R.string.session_preset_current, hostDefault.title()), selected == null) {
                            selected = null
                        }
                    }
                    for (choice in HostShortcutPreset.entries) {
                        val hint = when (choice) {
                            HostShortcutPreset.GLOBAL -> R.string.host_preset_global_hint
                            HostShortcutPreset.TERMINAL -> R.string.host_preset_terminal_hint
                            HostShortcutPreset.EDITOR -> R.string.host_preset_editor_hint
                            HostShortcutPreset.SHELL -> R.string.host_preset_shell_hint
                        }
                        PresetOption(choice.name, choice.title(), stringResource(hint), selected == choice) { selected = choice }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onChoose(selected) }, enabled = selected != preset) {
                Text(stringResource(if (sessionOnly) R.string.session_preset_apply else R.string.common_ok))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
private fun PresetOption(tag: String, title: String, hint: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("host-preset-" + tag)
        .selectable(selected, role = Role.RadioButton, onClick = onClick)
        .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
