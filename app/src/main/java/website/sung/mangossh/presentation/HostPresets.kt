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

/** Device-only override. Describe built-ins without rendering the user's global macro contents. */
@Composable
internal fun HostPresetDialog(
    host: String,
    preset: HostShortcutPreset,
    onChoose: (HostShortcutPreset) -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by remember(preset) { mutableStateOf(preset) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.host_shortcut_preset)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(host, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.host_presets_hint), style = MaterialTheme.typography.bodySmall)
                Column(Modifier.selectableGroup()) {
                    for (choice in HostShortcutPreset.entries) {
                        val (title, description) = when (choice) {
                            HostShortcutPreset.GLOBAL -> R.string.host_preset_global to R.string.host_preset_global_hint
                            HostShortcutPreset.TERMINAL -> R.string.host_preset_terminal to R.string.host_preset_terminal_hint
                            HostShortcutPreset.EDITOR -> R.string.host_preset_editor to R.string.host_preset_editor_hint
                            HostShortcutPreset.SHELL -> R.string.host_preset_shell to R.string.host_preset_shell_hint
                        }
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("host-preset-" + choice.name)
                            .selectable(selected == choice, role = Role.RadioButton) { selected = choice }
                            .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = selected == choice, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
                                Text(stringResource(description), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onChoose(selected) }, enabled = selected != preset) {
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
