package website.sung.mangossh.presentation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.view.View
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import website.sung.mangossh.R
import website.sung.mangossh.data.vault.CommandSnippet
import website.sung.mangossh.data.vault.SshKeySummary
import website.sung.mangossh.data.vault.AuthenticationSummary
import website.sung.mangossh.domain.*

/** Synthetic profiles and empty key material only; captures use one test-owned cache directory. */
class HostEditorInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int) = context.getString(id)
    private fun host(id: String = "test") = ConnectionProfile(id = id, label = "Example", hostname = "synthetic.invalid",
        username = "test", authentication = AuthenticationMethod.AUTOMATIC)
    private val keys = listOf(SshKeySummary("key", "Example key", "", ""), SshKeySummary("second", "Second key", "", ""))
    private val snippets = listOf(CommandSnippet("snippet", "Example snippet", ""))

    private fun show(controller: HostEditorController, width: Int = 400, height: Int = 780, font: Float = 1f,
        onDismiss: () -> Unit = {}, onSave: (ConnectionProfileDraft) -> Unit = {}, saveOperation: EditorSaveOperation? = null,
        authentications: List<AuthenticationSummary> = listOf(AuthenticationSummary("key", "Example authentication", keyId = "key"))) {
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, font)) { MaterialTheme {
            Surface(Modifier.width(width.dp).height(height.dp)) {
                HostEditorScreen(controller, listOf(host("jump")), ConnectionPreferences(), keys, snippets, onDismiss, onSave, saveOperation = saveOperation, authentications = authentications)
            }
        } } }
    }
    private fun open(page: HostEditorPage) = compose.onNodeWithTag("host_editor_open_${page.name}").performScrollTo().performClick()
    private fun back() = compose.onNodeWithTag("host_editor_back").performClick()
    private fun capture(name: String) {
        val directory = File(context.cacheDir, "test-host-editor-captures").apply { mkdirs() }
        val node = compose.onNodeWithTag("host_editor")
        val view = (node.fetchSemanticsNode().root as ViewRootForTest).view
        val dialog = generateSequence<Any>(view) { (it as? View)?.parent }.any { it is DialogWindowProvider }
        // Compose's PixelCopy helper cannot capture pre-28 dialogs. Draw only this synthetic view instead.
        val bitmap = if (Build.VERSION.SDK_INT < 28 && dialog) compose.runOnIdle {
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        } else node.captureToImage().asAndroidBitmap()
        File(directory, "$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    @Test fun passwordChoiceIsSearchableAndPersistsOnlyItsReference() {
        val controller = HostEditorController(HostEditorDraft.from(host()))
        var saved: ConnectionProfileDraft? = null
        show(controller, onSave = { saved = it }, authentications = listOf(AuthenticationSummary("password", "Example password")))
        open(HostEditorPage.CONNECTION)
        compose.onNodeWithTag("host_editor_credential").performScrollTo().performClick()
        compose.onNodeWithTag("host_editor_credential_option_0").assertIsSelected()
        compose.onNodeWithTag("host_editor_credential_search").performTextInput("Example")
        compose.onNodeWithTag("host_editor_credential_option_1").performClick()
        back()
        compose.onNodeWithTag("host_editor_save").performClick()
        compose.runOnIdle { assertEquals("password", saved!!.authenticationId) }
    }

    @Test fun homeIsCompactAndDetailChangesOnlySaveFromHome() {
        val controller = HostEditorController(HostEditorDraft.from(host()))
        var saved: ConnectionProfileDraft? = null
        show(controller, onSave = { saved = it })
        compose.onNodeWithTag("host_editor_save").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("Example key").assertDoesNotExist()
        compose.onNodeWithText("Example snippet").assertDoesNotExist()
        compose.onNodeWithTag("host_editor_timeout").assertDoesNotExist()
        capture("phone")
        open(HostEditorPage.ADVANCED)
        compose.onNodeWithTag("host_editor_save").assertDoesNotExist()
        compose.onNodeWithTag("host_editor_timeout").performClick()
        compose.onNodeWithTag("host_editor_timeout_option_3").performClick()
        back()
        compose.runOnIdle { assertNull(saved); assertEquals(20, controller.draft.overrides.connectTimeoutSeconds) }
        compose.onNodeWithTag("host_editor_save").performClick()
        compose.runOnIdle { assertEquals(20, saved?.overrides?.connectTimeoutSeconds) }
    }

    @Test fun existingHostPresetCanBeCancelledOrDiscardedWithoutSaving() {
        var dismissed = false
        compose.setContent { MaterialTheme {
            HostEditorDialog(emptyList(), ConnectionPreferences(), host(), keys, snippets,
                onDismiss = { dismissed = true },
                onSave = { _, _, _ -> fail("Discard must not save the preset") },
                initialPreset = HostShortcutPreset.EDITOR)
        } }
        val row = compose.onNodeWithTag("host_editor_shortcut_preset")
        row.performScrollTo().assertTextContains(text(R.string.host_preset_editor)).performClick()
        compose.onNodeWithTag("host-preset-EDITOR").assertIsSelected()
        compose.onNodeWithTag("host-preset-GLOBAL").performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.common_cancel)).performClick()
        row.assertTextContains(text(R.string.host_preset_editor)).performClick()
        compose.onNodeWithTag("host-preset-GLOBAL").performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.common_ok)).performClick()
        row.assertTextContains(text(R.string.host_preset_global))
        back()
        compose.runOnIdle { assertFalse(dismissed) }
        compose.onNodeWithTag("host_editor_discard").performClick()
        compose.runOnIdle { assertTrue(dismissed) }
    }

    @Test fun newHostStartsWithGlobalAndSavesPresetOnlyWithTheProfile() {
        var saved: HostShortcutPreset? = null
        compose.setContent { MaterialTheme {
            HostEditorDialog(emptyList(), ConnectionPreferences(), null, keys, snippets,
                onDismiss = {}, prefill = host(),
                onSave = { draft, preset, _ -> assertNull(draft.id); saved = preset })
        } }
        val row = compose.onNodeWithTag("host_editor_shortcut_preset")
        row.performScrollTo().assertTextContains(text(R.string.host_preset_global)).performClick()
        compose.onNodeWithTag("host-preset-EDITOR").performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.common_ok)).performClick()
        row.assertTextContains(text(R.string.host_preset_editor))
        compose.runOnIdle { assertNull(saved) }
        compose.onNodeWithTag("host_editor_save").performClick()
        compose.runOnIdle { assertEquals(HostShortcutPreset.EDITOR, saved) }
    }

    @Test fun simpleChoicesStayInlineWhileLongListsRemainSearchable() {
        val controller = HostEditorController(HostEditorDraft.from(host()).copy(authentication = AuthenticationMethod.AUTOMATIC, authenticationId = "key"))
        show(controller)
        open(HostEditorPage.CONNECTION)
        compose.onNodeWithTag("host_editor_protocol_option_0").performScrollTo().assertIsSelected()
        compose.onAllNodes(isDialog()).assertCountEquals(0)
        compose.onNodeWithTag("host_editor_protocol").performScrollTo()
        capture("connection-inline")
        compose.onNodeWithTag("host_editor_credential").performScrollTo().performClick()
        compose.onAllNodes(isDialog()).assertCountEquals(1)
        compose.onNodeWithTag("host_editor_credential_search").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.common_cancel)).performClick()
        back()
        open(HostEditorPage.STARTUP)
        compose.onNodeWithTag("host_editor_workspace_option_3").performScrollTo().performClick()
        compose.onNodeWithTag("host_editor_workspace_option_3").assertIsSelected()
        compose.onAllNodes(isDialog()).assertCountEquals(0)
        capture("startup-inline")
        back()
        open(HostEditorPage.SECURITY)
        compose.onNodeWithTag("host_editor_reauthenticate_option_2").performScrollTo().performClick()
        compose.onAllNodes(isDialog()).assertCountEquals(0)
        compose.runOnIdle { assertEquals(true, controller.draft.reauthenticate) }
    }

    @Test fun restoredEditorKeepsDraftDestinationAndMainScroll() {
        val restoration = StateRestorationTester(compose)
        lateinit var controller: HostEditorController
        restoration.setContent { CompositionLocalProvider(LocalDensity provides Density(1f)) { MaterialTheme {
            controller = rememberHostEditorController(host())
            Box(Modifier.width(360.dp).height(500.dp)) {
                HostEditorScreen(controller, emptyList(), ConnectionPreferences(), keys, snippets, {}, {})
            }
        } } }
        // Seed the unsaved draft without requesting text-input focus. IME-driven
        // bring-into-view can otherwise move the scroll after it has been recorded.
        compose.runOnIdle { controller.draft = controller.draft.copy(label = "Updated", shortcutPreset = HostShortcutPreset.EDITOR) }
        compose.onNodeWithTag("host_editor_open_ADVANCED").performScrollTo()
        val scroll = compose.onNodeWithTag("host_editor_scroll_MAIN").fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        // Exercise saved navigation state independently of a moving IME's
        // pointer coordinates; the other editor cases retain touch coverage.
        compose.onNodeWithTag("host_editor_open_ADVANCED").performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
        compose.runOnIdle { assertEquals(HostEditorPage.ADVANCED, controller.page) }
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertEquals(HostEditorPage.ADVANCED, controller.page) }
        compose.onNodeWithTag("host_editor_timeout").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals("Updated", controller.draft.label) }
        back()
        compose.onNodeWithTag("host_editor_shortcut_preset").assertTextContains(text(R.string.host_preset_editor))
        val restoredScroll = compose.onNodeWithTag("host_editor_scroll_MAIN").fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertEquals(scroll, restoredScroll, 1f)
        back()
        compose.onNodeWithText(text(R.string.editor_unsaved)).assertIsDisplayed()
    }

    @Test fun switchingToMoshCanCancelOrConfirmClearingJumps() {
        val controller = HostEditorController(HostEditorDraft.from(host()).copy(jumpIds = listOf("jump")))
        show(controller)
        open(HostEditorPage.CONNECTION)
        fun chooseMosh() {

            compose.onNodeWithTag("host_editor_protocol_option_1").performScrollTo().performClick()
        }
        chooseMosh()
        compose.onNodeWithText(text(R.string.common_cancel)).performClick()
        compose.runOnIdle { assertEquals(ConnectionProtocol.SSH, controller.draft.protocol); assertEquals(listOf("jump"), controller.draft.jumpIds) }
        chooseMosh()
        compose.onNodeWithTag("host_editor_confirm_change").performClick()
        compose.runOnIdle { assertEquals(ConnectionProtocol.MOSH, controller.draft.protocol); assertTrue(controller.draft.jumpIds.isEmpty()) }
        back()
        open(HostEditorPage.JUMPS)
        compose.onNodeWithText(text(R.string.jump_add)).assertDoesNotExist()
    }

    @Test fun moshCommandCanBeEditedClearedAndRetainedWhenSwitchingProtocols() {
        val controller = HostEditorController(HostEditorDraft.from(host()))
        val arguments = "-p 123 -s -l LANG=en_US.UTF-8"
        var saved: ConnectionProfile? = null
        show(controller, onSave = { saved = it.toProfile() })

        open(HostEditorPage.CONNECTION)
        val commandField = compose.onNodeWithTag("host_editor_mosh_server_command")
        fun selectProtocol(protocol: ConnectionProtocol) =
            compose.onNodeWithTag("host_editor_protocol_option_${protocol.ordinal}").performScrollTo().performClick()

        commandField.assertDoesNotExist()
        selectProtocol(ConnectionProtocol.MOSH)
        commandField.assertTextContains(DEFAULT_MOSH_SERVER_ARGUMENTS)
        val reset = compose.onNodeWithTag("host_editor_mosh_reset")
        reset.assertIsNotEnabled()
        val field = commandField.getUnclippedBoundsInRoot()
        val help = compose.onNodeWithText(text(R.string.host_editor_mosh_server_command_help)).getUnclippedBoundsInRoot()
        val moshNotes = compose.onNodeWithTag("host_editor_mosh_notes").getUnclippedBoundsInRoot()
        compose.onNodeWithText(text(R.string.host_editor_mosh_requirements)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.host_editor_mosh_details)).assertIsDisplayed()
        val editor = compose.onNodeWithTag("host_editor").getUnclippedBoundsInRoot()
        assertEquals(field.left, help.left)
        assertEquals(field.right, help.right)
        assertTrue(help.top - field.bottom >= 8.dp)
        assertEquals(field.left, moshNotes.left)
        assertEquals(field.right, moshNotes.right)
        assertEquals(editor.bottom - 16.dp, moshNotes.bottom)
        capture("mosh-connection")

        commandField.performScrollTo().performTextReplacement(arguments)
        selectProtocol(ConnectionProtocol.SSH)
        commandField.assertDoesNotExist()
        selectProtocol(ConnectionProtocol.MOSH)
        commandField.performScrollTo().assertTextContains(arguments)
        back()
        compose.onNodeWithTag("host_editor_save").performClick()
        compose.runOnIdle { assertEquals("$MOSH_SERVER_COMMAND_PREFIX $arguments", saved?.moshServerCommand) }

        open(HostEditorPage.CONNECTION)
        commandField.performScrollTo().assertTextContains(arguments)
        reset.performScrollTo().assertIsEnabled().performClick()
        commandField.performScrollTo().assertTextContains(DEFAULT_MOSH_SERVER_ARGUMENTS)
        reset.assertIsNotEnabled()
        back()
        compose.onNodeWithTag("host_editor_save").performClick()
        compose.runOnIdle { assertNull(requireNotNull(saved).moshServerCommand) }
    }

    @Test fun moshFullCommandCanKeepAndEditAnExistingWrapper() {
        val original = "authbind mosh-server new -p 123 -s -l LANG=en_US.UTF-8"
        val edited = original.replace("-p 123", "-p 124")
        val controller = HostEditorController(HostEditorDraft.from(
            host().copy(protocol = ConnectionProtocol.MOSH, moshServerCommand = original),
        ))
        var saved: ConnectionProfile? = null
        show(controller, onSave = { saved = it.toProfile() })

        open(HostEditorPage.CONNECTION)
        val command = compose.onNodeWithTag("host_editor_mosh_server_command")
        command.performScrollTo().assertTextContains(original)
        compose.onNodeWithTag("host_editor_mosh_edit_full").performScrollTo().performClick()
        compose.onNodeWithTag("host_editor_mosh_full_command").assertTextContains(original).performTextReplacement(edited)
        compose.onNodeWithTag("host_editor_mosh_save_full").performClick()
        command.performScrollTo().assertTextContains(edited)
        back()
        compose.onNodeWithTag("host_editor_save").performClick()
        compose.runOnIdle { assertEquals(edited, saved?.moshServerCommand) }
    }

    @Test fun snippetAndCreateOrAttachRequireConfirmationInBothDirections() {
        val controller = HostEditorController(HostEditorDraft.from(host()).copy(startupSnippetId = "snippet", workspace = TmuxWorkspace(name = "work")))
        show(controller)
        open(HostEditorPage.STARTUP)

        compose.onNodeWithTag("host_editor_workspace_option_3").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("snippet", controller.draft.startupSnippetId) }
        compose.onNodeWithTag("host_editor_confirm_change").performClick()
        compose.onNodeWithTag("host_editor_workspace_name").assertTextContains("work")
        compose.runOnIdle { assertNull(controller.draft.startupSnippetId); assertEquals(WorkspaceMode.CREATE_OR_ATTACH, controller.draft.workspace.mode) }
        compose.onNodeWithTag("host_editor_snippet").performClick()
        compose.onNodeWithTag("host_editor_snippet_option_1").performClick()
        compose.onNodeWithText(text(R.string.common_cancel)).performClick()
        compose.runOnIdle { assertEquals(WorkspaceMode.CREATE_OR_ATTACH, controller.draft.workspace.mode) }
        compose.onNodeWithTag("host_editor_snippet").performClick()
        compose.onNodeWithTag("host_editor_snippet_option_1").performClick()
        compose.onNodeWithTag("host_editor_confirm_change").performClick()
        compose.runOnIdle { assertEquals(WorkspaceMode.DISABLED, controller.draft.workspace.mode); assertEquals("snippet", controller.draft.startupSnippetId) }
    }

    @Test fun disablingAgentHidesDetailsAndPreservesAllowlist() {
        val controller = HostEditorController(HostEditorDraft.from(host()).copy(agentPolicy = HostAgentPolicy(listOf("key"))))
        show(controller)
        open(HostEditorPage.SECURITY)
        compose.onNodeWithTag("host_editor_agent_keys").assertDoesNotExist()
        compose.onNode(isToggleable() and hasAnyAncestor(hasTestTag("host_editor_agent_enabled"))).performClick()
        compose.onNodeWithTag("host_editor_agent_keys").performClick()
        compose.onNodeWithText(text(R.string.host_policy_selected_key)).performClick()
        compose.onNodeWithText(text(R.string.common_cancel)).performClick()
        compose.runOnIdle { assertEquals(listOf("key"), controller.draft.agentPolicy.allowedKeyIds) }
        compose.onNode(isToggleable() and hasAnyAncestor(hasTestTag("host_editor_agent_enabled"))).performClick()
        compose.onNodeWithTag("host_editor_agent_keys").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("key"), controller.draft.agentPolicy.allowedKeyIds) }
    }

    @Test fun largeFontAllowlistPickerCanScrollToAndApplyKeys() {
        val controller = HostEditorController(HostEditorDraft.from(host()).copy(agentForwarding = true))
        show(controller, width = 320, height = 420, font = 1.6f)
        open(HostEditorPage.SECURITY)
        compose.onNodeWithTag("host_editor_agent_keys").performScrollTo().performClick()
        compose.onNodeWithTag("host_editor_agent_key_options").performScrollToNode(hasTestTag("host_editor_agent_custom"))
        compose.onNodeWithTag("host_editor_agent_custom").performClick()
        compose.onNodeWithTag("host_editor_agent_key_options").performScrollToNode(hasText("Second key"))
        compose.onNodeWithText("Second key").performClick()
        compose.onNodeWithTag("host_editor_agent_keys_apply").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("second"), controller.draft.agentPolicy.allowedKeyIds) }
    }

    @Test fun missingLoginKeyIsVisibleFromHomeAndTailnetResolvesIt() {
        val controller = HostEditorController(HostEditorDraft.from(host()).copy(authentication = AuthenticationMethod.AUTOMATIC, authenticationId = "missing"))
        show(controller)
        compose.onNodeWithTag("host_editor_save").assertIsNotEnabled()
        compose.onNodeWithTag("host_editor_open_CONNECTION").assertTextContains(text(R.string.host_editor_needs_attention))
        open(HostEditorPage.CONNECTION)

        compose.onNodeWithTag("host_editor_route_option_1").performScrollTo().performClick()
        compose.onNodeWithTag("host_editor_credential").assertDoesNotExist()
        back()
        compose.onNodeWithTag("host_editor_save").assertIsEnabled()
    }

    @Test fun shortLargeFontLayoutKeepsSaveVisibleAndAllCategoriesReachable() {
        val controller = HostEditorController(HostEditorDraft.from(host()))
        show(controller, width = 320, height = 420, font = 1.6f)
        compose.onNodeWithTag("host_editor_save").assertIsDisplayed()
        capture("short-large")
        HostEditorPage.entries.filter { it != HostEditorPage.MAIN }.forEach { page -> open(page); back() }
        compose.onNodeWithTag("host_editor_save").assertIsDisplayed()
        compose.onNodeWithTag("host_editor_username").performScrollTo()
        val username = compose.onNodeWithTag("host_editor_username").getUnclippedBoundsInRoot()
        val port = compose.onNodeWithTag("host_editor_port").getUnclippedBoundsInRoot()
        assertTrue(port.top >= username.bottom)
    }

    @Test fun wideLayoutUsesSharedNavigationAndRetainsAllHostFields() {
        val original = host().copy(favorite = true, position = 4, connectionCount = 7, lastConnectedAtEpochMillis = 123)
        val controller = HostEditorController(HostEditorDraft.from(original))
        var saved: ConnectionProfileDraft? = null
        show(controller, width = 720, height = 900, onSave = { saved = it })
        capture("tablet")
        compose.onNodeWithTag("host_editor_save").performClick()
        compose.runOnIdle { assertEquals(original, saved?.toProfile()) }
    }

    @Test fun closeCancelsWithoutSaving() {
        val controller = HostEditorController(HostEditorDraft.from(host()))
        var dismissed = false
        show(controller, onDismiss = { dismissed = true }, onSave = { fail("Cancel must not save") })
        compose.onNodeWithTag("host_editor_label").performTextReplacement("Changed")
        back()
        compose.onNodeWithText(text(R.string.common_cancel)).performClick()
        compose.runOnIdle { assertFalse(dismissed) }
        back()
        compose.onNodeWithTag("host_editor_discard").performClick()
        compose.runOnIdle { assertTrue(dismissed) }
    }

    @Test fun phoneDialogDoesNotAutofocusAndKeepsSaveAccessibleAfterTyping() {
        compose.setContent { MaterialTheme {
            HostEditorDialog(emptyList(), ConnectionPreferences(), host(), keys, snippets, {}, { _, _, _ -> })
        } }
        compose.onNodeWithTag("host_editor_label").assertIsNotFocused()
        compose.onNodeWithTag("host_editor_label").performClick().performTextInput(" updated")
        val label = compose.onNodeWithTag("host_editor_label").assertIsFocused()
        assertEquals("Example updated", label.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        compose.onNodeWithTag("host_editor_save").assertIsDisplayed()
        capture("phone-after-typing")
    }

    @Test fun dialogBackDispatcherReturnsToMain() {
        var dismissed = false
        compose.setContent { MaterialTheme {
            HostEditorDialog(emptyList(), ConnectionPreferences(), host(), keys, snippets, { dismissed = true }, { _, _, _ -> })
        } }
        open(HostEditorPage.ADVANCED)
        // Dispatch through the Dialog window's Back owner. API 33+ does not route system Back as KEYCODE_BACK.
        // Reach the Dialog through its Compose root rather than an Espresso root matcher, which also
        // waits for window focus and flakes when the window manager hands focus over late.
        val dialogView = (compose.onNodeWithTag("host_editor").fetchSemanticsNode().root as ViewRootForTest).view
        assertTrue(generateSequence<Any>(dialogView) { (it as? View)?.parent }.any { it is DialogWindowProvider })
        val backDispatcher = compose.runOnIdle {
            checkNotNull(dialogView.findViewTreeOnBackPressedDispatcherOwner()).onBackPressedDispatcher
        }
        compose.runOnIdle { backDispatcher.onBackPressed() }
        compose.onNodeWithTag("host_editor_scroll_MAIN").assertExists()
        compose.runOnIdle { assertFalse(dismissed) }
    }

    @Test fun savingDisablesRepeatAndFailureRetainsDraftForRetry() {
        val controller = HostEditorController(HostEditorDraft.from(host()).copy(label = "Retained draft"))
        val save = EditorSaveOperation()
        show(controller, saveOperation = save, onSave = { save.begin() })
        compose.onNodeWithTag("host_editor_save").performClick().assertIsNotEnabled()
        compose.runOnIdle { save.finish(uiText(R.string.vault_write_failed)) }
        compose.onNodeWithTag("host_editor_save").assertIsEnabled()
        compose.onNodeWithText(text(R.string.vault_write_failed)).assertIsDisplayed()
        compose.runOnIdle { assertEquals("Retained draft", controller.draft.label) }
    }
}
