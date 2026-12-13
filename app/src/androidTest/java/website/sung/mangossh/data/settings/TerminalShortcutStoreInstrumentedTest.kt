package website.sung.mangossh.data.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import website.sung.mangossh.domain.HostShortcutPreset
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import website.sung.mangossh.domain.TerminalModifier
import website.sung.mangossh.domain.TerminalShortcutAction
import website.sung.mangossh.domain.TerminalShortcutConfig
import website.sung.mangossh.domain.TerminalShortcutItem
import website.sung.mangossh.domain.TerminalShortcutKey

@RunWith(AndroidJUnit4::class)
class TerminalShortcutStoreInstrumentedTest {
    @Test
    fun persistsStructuredConfigurationAndValidEmptyToolbarAcrossRecreation() {
        withTestPreferences { context, _ ->
            val custom = TerminalShortcutConfig(
                listOf(
                    TerminalShortcutItem(
                        "ctrl-alt-t",
                        TerminalShortcutAction.Chord(
                            setOf(TerminalModifier.CTRL, TerminalModifier.ALT),
                            TerminalShortcutKey.Character('T'),
                        ),
                    ),
                    TerminalShortcutItem("text", TerminalShortcutAction.Text("status\n"), "Status", visible = false),
                ),
                rowCount = 1,
            )
            TerminalShortcutStore(context).save(custom)
            assertEquals(custom, TerminalShortcutStore(context).config.value)

            TerminalShortcutStore(context).save(TerminalShortcutConfig(emptyList()))
            assertEquals(TerminalShortcutConfig(emptyList()), TerminalShortcutStore(context).config.value)
        }
    }

    @Test
    fun corruptPayloadFallsBackToDefaultsAndResetRemovesCustomization() {
        withTestPreferences { context, preferences ->
            preferences.edit().putString("config", "not-json").commit()
            assertEquals(TerminalShortcutConfig.defaults(), TerminalShortcutStore(context).config.value)

            val store = TerminalShortcutStore(context)
            store.save(TerminalShortcutConfig(emptyList()))
            store.reset()
            assertEquals(TerminalShortcutConfig.defaults(), TerminalShortcutStore(context).config.value)
        }
    }

    @Test fun opaquePresetOverridesDoNotReplaceGlobalKeysOrResurrectDeletedProfiles() {
        withTestPreferences { context, preferences ->
            runBlocking {
                val a = java.util.UUID.randomUUID().toString()
                val b = java.util.UUID.randomUUID().toString()
                val store = TerminalShortcutStore(context)
                val ids = flowOf(listOf(a, b))
                val custom = TerminalShortcutConfig(emptyList(), autoCompact = true)
                store.save(custom)
                store.setPreset(a, HostShortcutPreset.SHELL)
                store.setPreset(b, HostShortcutPreset.EDITOR)
                assertTrue(preferences.all.keys.none { it.contains(a) || it.contains(b) })
                val reopened = TerminalShortcutStore(context)
                assertEquals(custom, reopened.config.value)
                assertEquals(HostShortcutPreset.SHELL, reopened.presetFor(a))
                assertEquals(mapOf(a to HostShortcutPreset.SHELL, b to HostShortcutPreset.EDITOR), reopened.presetsFor(ids).first())
                assertTrue(reopened.presetsFor(flowOf(emptyList())).first().isEmpty())
                reopened.removeProfile(a)
                reopened.setPreset(a, HostShortcutPreset.EDITOR) { false }
                assertEquals(HostShortcutPreset.GLOBAL, reopened.presetFor(a))
                assertEquals(mapOf(b to HostShortcutPreset.EDITOR), reopened.presetsFor(ids).first())
                reopened.setPreset(b, HostShortcutPreset.GLOBAL)
                assertTrue(reopened.presetsFor(ids).first().isEmpty())
                assertEquals(setOf("config"), preferences.all.keys)
                assertEquals(custom, reopened.config.value)
            }
        }
    }

    @Test fun onlyAConfirmedFullReplacementForgetsMissingHostPresets() {
        withTestPreferences { context, _ ->
            runBlocking {
                val a = java.util.UUID.randomUUID().toString()
                val b = java.util.UUID.randomUUID().toString()
                val store = TerminalShortcutStore(context)
                store.setPreset(a, HostShortcutPreset.EDITOR)
                store.setPreset(b, HostShortcutPreset.SHELL)
                val original = mapOf(a to HostShortcutPreset.EDITOR, b to HostShortcutPreset.SHELL)
                val all = flowOf(listOf(a, b))
                assertTrue(store.presetsFor(flowOf(null)) { error("An unopened vault is not authoritative") }.first().isEmpty())
                assertTrue(store.presetsFor(flowOf(emptyList())) { false }.first().isEmpty())
                assertEquals(original, store.presetsFor(all).first())

                val kept = mapOf(b to HostShortcutPreset.SHELL)
                assertEquals(kept, store.presetsFor(flowOf(listOf(b))) { current -> current == listOf(b) }.first())
                // Importing an old ID again must not restore an override absent from the backup.
                assertEquals(kept, TerminalShortcutStore(context).presetsFor(all).first())
                assertTrue(store.presetsFor(flowOf(emptyList())) { true }.first().isEmpty())
                assertTrue(TerminalShortcutStore(context).presetsFor(all).first().isEmpty())
            }
        }
    }

    private fun withTestPreferences(block: (Context, SharedPreferences) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = base.getSharedPreferences(
            "terminal-shortcuts-test-${System.nanoTime()}",
            Context.MODE_PRIVATE,
        )
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = preferences
        }
        try {
            block(context, preferences)
        } finally {
            preferences.edit().clear().commit()
        }
    }
}
