package website.sung.mangossh.presentation.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import website.sung.mangossh.R
import website.sung.mangossh.domain.TerminalBehavior
import website.sung.mangossh.domain.TerminalDelKeyMode
import website.sung.mangossh.domain.TerminalRightAltMode
import website.sung.mangossh.domain.TerminalLocalAction
import website.sung.mangossh.domain.TerminalShortcutBarVisibility
import website.sung.mangossh.presentation.TerminalShortcutSettingsCard
import website.sung.mangossh.ui.components.MangoPreferenceGroup
import website.sung.mangossh.ui.components.MangoSectionHeader
import website.sung.mangossh.ui.components.SettingsChoiceRow
import website.sung.mangossh.ui.components.SettingsSwitchRow

/**
 * Keys & shortcuts detail page: the shortcut bar editor and visibility policy, plus right-Alt,
 * backspace-key, Ctrl+Enter, and volume-key text zoom input modes.
 */
@Composable
internal fun ShortcutSettingsPage(
    state: ShortcutSettingsState,
    callbacks: ShortcutSettingsCallbacks,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            MangoSectionHeader(
                text = stringResource(R.string.terminal_shortcuts_title),
                modifier = Modifier.padding(start = 16.dp),
            )
        }
        item {
            TerminalShortcutSettingsCard(
                config = state.config,
                onSave = callbacks.onSaveShortcuts,
            )
        }
        item {
            MangoPreferenceGroup(modifier = Modifier.testTag("terminal_shortcut_bar_visibility_card")) {
                SettingsChoiceRow(
                    label = stringResource(R.string.settings_shortcuts_bar_visibility_title),
                    options = TerminalShortcutBarVisibility.entries,
                    selected = state.behavior.shortcutBarVisibility,
                    optionLabel = { it.label() },
                    onSelect = callbacks.onSetShortcutBarVisibility,
                    supportingText = stringResource(
                        if (state.behavior.shortcutBarVisibility == TerminalShortcutBarVisibility.SHOW_WITH_SOFT_KEYBOARD) {
                            R.string.settings_shortcuts_bar_visibility_soft_keyboard_summary
                        } else {
                            R.string.settings_shortcuts_bar_visibility_summary
                        },
                    ),
                    optionTestTag = { "settings_shortcut_bar_visibility_${it.preferenceValue}" },
                    modifier = Modifier.testTag("settings_shortcut_bar_visibility_control"),
                )
            }
        }
        item {
            MangoSectionHeader(
                text = stringResource(R.string.settings_shortcuts_input_modes_title),
                modifier = Modifier.padding(start = 16.dp),
            )
        }
        item {
            TerminalInputModesCard(behavior = state.behavior, callbacks = callbacks)
        }
        item {
            MangoSectionHeader(
                text = stringResource(R.string.terminal_local_shortcuts),
                modifier = Modifier.padding(start = 16.dp),
            )
        }
        item {
            MangoPreferenceGroup {
                val bindings = state.behavior.localShortcuts
                TerminalLocalAction.entries.forEach { action ->
                    val current = bindings[action]
                    val tag = "settings_terminal_local_" + action.preferenceValue
                    SettingsChoiceRow(
                        label = stringResource(
                            when (action) {
                                TerminalLocalAction.SEARCH -> R.string.terminal_find
                                TerminalLocalAction.BOTTOM -> R.string.terminal_live_bottom
                                TerminalLocalAction.RECENT -> R.string.terminal_switch_recent
                            },
                        ),
                        options = listOf<Char?>(null) + TerminalLocalAction.letters.filter {
                            it == current || it !in bindings.values
                        },
                        selected = current,
                        optionLabel = { letter ->
                            if (letter == null) stringResource(R.string.terminal_local_unbound)
                            else stringResource(R.string.terminal_local_chord, letter.toString())
                        },
                        onSelect = { letter -> callbacks.onSetLocalShortcut(action, letter) },
                        optionTestTag = { tag + "_" + (it ?: "off") },
                        modifier = Modifier.testTag(tag),
                    )
                }
            }
        }
    }
}

@Composable
private fun TerminalInputModesCard(
    behavior: TerminalBehavior,
    callbacks: ShortcutSettingsCallbacks,
) {
    MangoPreferenceGroup(modifier = Modifier.testTag("terminal_input_modes_card")) {
        SettingsChoiceRow(
            label = stringResource(R.string.settings_shortcuts_right_alt_title),
            options = TerminalRightAltMode.entries,
            selected = behavior.rightAltMode,
            optionLabel = { it.label() },
            onSelect = callbacks.onSetRightAltMode,
            supportingText = stringResource(R.string.settings_shortcuts_right_alt_summary),
            optionTestTag = { "settings_right_alt_${it.preferenceValue}" },
            modifier = Modifier.testTag("settings_right_alt_control"),
        )
        SettingsChoiceRow(
            label = stringResource(R.string.settings_shortcuts_del_key_title),
            options = TerminalDelKeyMode.entries,
            selected = behavior.delKeyMode,
            optionLabel = { it.label() },
            onSelect = callbacks.onSetDelKeyMode,
            supportingText = stringResource(R.string.settings_shortcuts_del_key_summary),
            optionTestTag = { "settings_del_key_${it.preferenceValue}" },
            modifier = Modifier.testTag("settings_del_key_control"),
        )
        SettingsSwitchRow(
            title = stringResource(R.string.settings_shortcuts_ctrl_enter_line_feed_title),
            summary = stringResource(R.string.settings_shortcuts_ctrl_enter_line_feed_summary),
            checked = behavior.ctrlEnterSendsLineFeed,
            onCheckedChange = callbacks.onSetCtrlEnterSendsLineFeed,
            modifier = Modifier.testTag("settings_ctrl_enter_line_feed_switch"),
        )
        SettingsSwitchRow(
            title = stringResource(R.string.settings_shortcuts_volume_zoom_title),
            summary = stringResource(R.string.settings_shortcuts_volume_zoom_summary),
            checked = behavior.volumeKeysAdjustFontSize,
            onCheckedChange = callbacks.onSetVolumeKeysAdjustFontSize,
            modifier = Modifier.testTag("settings_volume_keys_font_size_switch"),
        )
    }
}

@Composable
private fun TerminalRightAltMode.label(): String = stringResource(
    when (this) {
        TerminalRightAltMode.CHARACTER_MODIFIER -> R.string.settings_shortcuts_right_alt_character_modifier
        TerminalRightAltMode.META -> R.string.settings_shortcuts_right_alt_meta
    },
)

@Composable
private fun TerminalDelKeyMode.label(): String = stringResource(
    when (this) {
        TerminalDelKeyMode.DELETE -> R.string.settings_shortcuts_del_key_delete
        TerminalDelKeyMode.BACKSPACE -> R.string.settings_shortcuts_del_key_backspace
    },
)

@Composable
private fun TerminalShortcutBarVisibility.label(): String = stringResource(
    when (this) {
        TerminalShortcutBarVisibility.SHOW -> R.string.settings_shortcuts_bar_visibility_show
        TerminalShortcutBarVisibility.HIDE_WITH_PHYSICAL_KEYBOARD ->
            R.string.settings_shortcuts_bar_visibility_hide_with_physical_keyboard
        TerminalShortcutBarVisibility.SHOW_WITH_SOFT_KEYBOARD ->
            R.string.settings_shortcuts_bar_visibility_show_with_soft_keyboard
        TerminalShortcutBarVisibility.HIDE -> R.string.settings_shortcuts_bar_visibility_hide
    },
)
