package website.sung.mangossh.presentation.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import website.sung.mangossh.data.settings.TerminalBehaviorStore
import website.sung.mangossh.domain.TerminalAppearance
import website.sung.mangossh.domain.TerminalPasteConfirmationMode

/** Exercises the setting with a private preference file, separate from the installed app's settings. */
class TerminalPasteSettingsInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun thePickerDefaultsToMultilineOrLargeAndPersistsEverySelection() {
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
                            onSetPasteConfirmationMode = store::setPasteConfirmationMode,
                        ),
                        modifier = Modifier.testTag("terminal_settings_page"),
                    )
                }
            }

            val controlTag = "settings_paste_confirmation_control"
            compose.onNodeWithTag("terminal_settings_page").performScrollToNode(hasTestTag(controlTag))
            var selected = TerminalPasteConfirmationMode.MULTILINE_OR_LARGE
            listOf(
                TerminalPasteConfirmationMode.ALWAYS,
                TerminalPasteConfirmationMode.NEVER,
                TerminalPasteConfirmationMode.MULTILINE_OR_LARGE,
            ).forEach { mode ->
                compose.onNodeWithTag(controlTag).performClick()
                compose.onNodeWithTag(optionTag(selected)).assertIsSelected()
                compose.onNodeWithTag(optionTag(mode)).performClick()
                compose.runOnIdle { assertEquals(mode, TerminalBehaviorStore(context).current().pasteConfirmationMode) }
                selected = mode
            }
        }
    }

    @Test fun missingOrUnreadablePreferenceUsesTheExistingPolicy() {
        withTestPreferences { context, preferences ->
            val expected = TerminalPasteConfirmationMode.MULTILINE_OR_LARGE
            assertEquals(expected, TerminalBehaviorStore(context).current().pasteConfirmationMode)
            preferences.edit().putString("paste_confirmation_mode", "unknown_mode").apply()
            assertEquals(expected, TerminalBehaviorStore(context).current().pasteConfirmationMode)
            preferences.edit().putInt("paste_confirmation_mode", 1).apply()
            assertEquals(expected, TerminalBehaviorStore(context).current().pasteConfirmationMode)
        }
    }

    private fun optionTag(mode: TerminalPasteConfirmationMode) = "settings_paste_confirmation_${mode.preferenceValue}"

    private fun withTestPreferences(block: (Context, SharedPreferences) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "terminal-paste-test-${System.nanoTime()}"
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
