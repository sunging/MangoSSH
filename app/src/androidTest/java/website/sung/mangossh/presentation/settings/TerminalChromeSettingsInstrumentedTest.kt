package website.sung.mangossh.presentation.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import website.sung.mangossh.data.settings.TerminalBehaviorStore
import website.sung.mangossh.domain.TerminalAppearance
import website.sung.mangossh.domain.TerminalLocalAction
import website.sung.mangossh.domain.TerminalShortcutBarVisibility
import website.sung.mangossh.domain.TerminalShortcutConfig

/** Exercises startup chrome settings with a private preference file, separate from user data. */
class TerminalChromeSettingsInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun startInImmersiveSwitchDefaultsOffAndPersistsToggle() {
        withTestPreferences { context, _ ->
            val store = TerminalBehaviorStore(context)
            compose.setContent {
                val behavior by store.behavior.collectAsState()
                MaterialTheme {
                    TerminalSettingsPage(
                        state = TerminalSettingsState(appearance = TerminalAppearance(), behavior = behavior),
                        callbacks = TerminalSettingsCallbacks(
                            onSetFont = {},
                            onSetFontSize = {},
                            onSetTheme = {},
                            onSetCustomColors = {},
                            onResetAppearance = {},
                            onSetScrollbackLines = {},
                            onSetBoldAsBright = {},
                            onSetAutoDetectUrls = {},
                            onSetKeepScreenOn = {},
                            onSetMaxPinchZoomScale = {},
                            onSetPasteConfirmationMode = {},
                            onSetStartInImmersiveMode = store::setStartInImmersiveMode,
                        ),
                        modifier = Modifier.testTag("terminal_settings_page"),
                    )
                }
            }

            val switchRowTag = "settings_start_in_immersive_switch"
            compose.onNodeWithTag("terminal_settings_page").performScrollToNode(hasTestTag(switchRowTag))
            val toggle = compose.onNode(isToggleable() and hasAnyAncestor(hasTestTag(switchRowTag)))

            toggle.assertIsOff()
            toggle.performClick()
            compose.runOnIdle { assertTrue(TerminalBehaviorStore(context).current().startInImmersiveMode) }
            toggle.assertIsOn()

            toggle.performClick()
            compose.runOnIdle { assertFalse(TerminalBehaviorStore(context).current().startInImmersiveMode) }
            toggle.assertIsOff()
        }
    }

    @Test fun shortcutBarVisibilityDefaultsToShowAndPersistsEverySelection() {
        withTestPreferences { context, _ ->
            val store = TerminalBehaviorStore(context)
            compose.setContent {
                val behavior by store.behavior.collectAsState()
                MaterialTheme {
                    ShortcutSettingsPage(
                        state = ShortcutSettingsState(
                            config = TerminalShortcutConfig.defaults(),
                            behavior = behavior,
                        ),
                        callbacks = ShortcutSettingsCallbacks(
                            onSaveShortcuts = {},
                            onSetRightAltMode = {},
                            onSetDelKeyMode = {},
                            onSetCtrlEnterSendsLineFeed = {},
                            onSetShortcutBarVisibility = store::setShortcutBarVisibility,
                        ),
                        modifier = Modifier.testTag("shortcut_settings_page"),
                    )
                }
            }

            val controlTag = "settings_shortcut_bar_visibility_control"
            compose.onNodeWithTag("shortcut_settings_page").performScrollToNode(hasTestTag(controlTag))
            var selected = TerminalShortcutBarVisibility.SHOW
            listOf(
                TerminalShortcutBarVisibility.HIDE_WITH_PHYSICAL_KEYBOARD,
                TerminalShortcutBarVisibility.SHOW_WITH_SOFT_KEYBOARD,
                TerminalShortcutBarVisibility.HIDE,
                TerminalShortcutBarVisibility.SHOW,
            ).forEach { visibility ->
                compose.onNodeWithTag(controlTag).performClick()
                compose.onNodeWithTag(optionTag(selected)).assertIsSelected()
                compose.onNodeWithTag(optionTag(visibility)).performClick()
                compose.runOnIdle {
                    assertEquals(visibility, TerminalBehaviorStore(context).current().shortcutBarVisibility)
                }
                selected = visibility
            }
        }
    }

    @Test fun missingOrUnreadablePreferencesFallBackToDefaults() {
        withTestPreferences { context, preferences ->
            val initial = TerminalBehaviorStore(context).current()
            assertFalse(initial.startInImmersiveMode)
            assertEquals(TerminalShortcutBarVisibility.SHOW, initial.shortcutBarVisibility)

            preferences.edit()
                .putString("start_in_immersive_mode", "not_a_boolean")
                .putString("shortcut_bar_visibility", "unknown_visibility")
                .apply()

            val afterBadString = TerminalBehaviorStore(context).current()
            assertFalse(afterBadString.startInImmersiveMode)
            assertEquals(TerminalShortcutBarVisibility.SHOW, afterBadString.shortcutBarVisibility)

            preferences.edit().putInt("shortcut_bar_visibility", 42).apply()
            assertEquals(
                TerminalShortcutBarVisibility.SHOW,
                TerminalBehaviorStore(context).current().shortcutBarVisibility,
            )

            assertFalse(initial.volumeKeysAdjustFontSize)
            preferences.edit().putString("volume_keys_font_size", "not_a_boolean").apply()
            assertFalse(TerminalBehaviorStore(context).current().volumeKeysAdjustFontSize)
        }
    }

    @Test fun localShortcutRestoresRemoteHandlingAndExcludesConflicts() {
        withTestPreferences { context, _ ->
            val store = TerminalBehaviorStore(context)
            assertTrue(store.current().localShortcuts.isEmpty())
            compose.setContent {
                val behavior by store.behavior.collectAsState()
                MaterialTheme {
                    ShortcutSettingsPage(
                        state = ShortcutSettingsState(config = TerminalShortcutConfig.defaults(), behavior = behavior),
                        callbacks = ShortcutSettingsCallbacks(
                            onSaveShortcuts = {},
                            onSetRightAltMode = {},
                            onSetDelKeyMode = {},
                            onSetCtrlEnterSendsLineFeed = {},
                            onSetLocalShortcut = store::setLocalShortcut,
                        ),
                        modifier = Modifier.testTag("shortcut_settings_page"),
                    )
                }
            }
            val page = compose.onNodeWithTag("shortcut_settings_page")
            val find = "settings_terminal_local_search"
            val recent = "settings_terminal_local_recent"
            page.performScrollToNode(hasTestTag(find))
            compose.onNodeWithTag(find).performClick()
            compose.onNodeWithTag("${find}_off").assertIsSelected()
            compose.onNodeWithTag("${find}_V").assertDoesNotExist()
            compose.onNodeWithTag("${find}_F").performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals(mapOf(TerminalLocalAction.SEARCH to 'F'), TerminalBehaviorStore(context).current().localShortcuts)
            }
            page.performScrollToNode(hasTestTag(recent))
            compose.onNodeWithTag(recent).performClick()
            compose.onNodeWithTag("${recent}_F").assertDoesNotExist()
            compose.onNodeWithTag("${recent}_off").performClick()
            page.performScrollToNode(hasTestTag(find))
            compose.onNodeWithTag(find).performClick()
            compose.onNodeWithTag("${find}_off").performClick()
            compose.runOnIdle { assertTrue(TerminalBehaviorStore(context).current().localShortcuts.isEmpty()) }
        }
    }

    @Test fun volumeKeysZoomSwitchDefaultsOffAndPersistsToggle() {
        withTestPreferences { context, _ ->
            val store = TerminalBehaviorStore(context)
            compose.setContent {
                val behavior by store.behavior.collectAsState()
                MaterialTheme {
                    ShortcutSettingsPage(
                        state = ShortcutSettingsState(
                            config = TerminalShortcutConfig.defaults(),
                            behavior = behavior,
                        ),
                        callbacks = ShortcutSettingsCallbacks(
                            onSaveShortcuts = {},
                            onSetRightAltMode = {},
                            onSetDelKeyMode = {},
                            onSetCtrlEnterSendsLineFeed = {},
                            onSetVolumeKeysAdjustFontSize = store::setVolumeKeysAdjustFontSize,
                        ),
                        modifier = Modifier.testTag("shortcut_settings_page"),
                    )
                }
            }

            val switchRowTag = "settings_volume_keys_font_size_switch"
            compose.onNodeWithTag("shortcut_settings_page").performScrollToNode(hasTestTag(switchRowTag))
            val toggle = compose.onNode(isToggleable() and hasAnyAncestor(hasTestTag(switchRowTag)))

            toggle.assertIsOff()
            toggle.performClick()
            compose.runOnIdle { assertTrue(TerminalBehaviorStore(context).current().volumeKeysAdjustFontSize) }
            toggle.assertIsOn()

            toggle.performClick()
            compose.runOnIdle { assertFalse(TerminalBehaviorStore(context).current().volumeKeysAdjustFontSize) }
            toggle.assertIsOff()
        }
    }

    private fun optionTag(visibility: TerminalShortcutBarVisibility) =
        "settings_shortcut_bar_visibility_${visibility.preferenceValue}"

    private fun withTestPreferences(block: (Context, SharedPreferences) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "terminal-chrome-test-${System.nanoTime()}"
        val preferences = base.getSharedPreferences(name, Context.MODE_PRIVATE)
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = preferences
        }
        try {
            block(context, preferences)
        } finally {
            base.deleteSharedPreferences(name)
        }
    }
}
