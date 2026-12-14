package website.sung.mangossh.presentation

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import website.sung.mangossh.R
import website.sung.mangossh.data.drafts.DamagedDraftRevision
import website.sung.mangossh.data.drafts.RemoteDraft
import website.sung.mangossh.data.drafts.RemoteDraftStore
import website.sung.mangossh.domain.ConnectionRoute
import website.sung.mangossh.session.EditableRemoteText
import website.sung.mangossh.session.RemoteTarget
import website.sung.mangossh.session.SourceIdentity
import website.sung.mangossh.session.TransferHostIdentity
import website.sung.mangossh.security.AppAccessState

/** Isolated in-memory keys and cache files exercise the inbox without launching a real document picker. */
class DraftInboxInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int) = context.getString(id)

    private fun editorState(): RemoteEditorUiState {
        val identity = SourceIdentity("/sample", 0, 1)
        val source = EditableRemoteText("/sample", "", false, "\n", identity, RemoteTarget(identity, 384, true), ByteArray(32))
        return RemoteEditorUiState("session", source)
    }

    @Test fun legacyPromptShowsAccountDestinationAndRouteBeforeAnyApproval() {
        val host = TransferHostIdentity(UUID.randomUUID().toString(), "${UUID.randomUUID()}.invalid", 2222,
            UUID.randomUUID().toString(), ConnectionRoute.DIRECT, emptyList(), UUID.randomUUID().toString())
        val request = LegacyDraftConfirmation(host, 0)
        val state = mutableStateOf(editorState().copy(legacyConfirmation = request))
        var approved: LegacyDraftConfirmation? = null
        compose.setContent {
            MaterialTheme {
                RemoteTextEditorScreen(state.value, {}, { _, _ -> error("Unexpected save") }, {}, {},
                    onConfirmLegacy = { approved = it },
                    onDismissLegacy = { state.value = state.value.copy(legacyConfirmation = null) })
            }
        }
        compose.onNodeWithText(text(R.string.draft_unverified_origin)).assertExists()
        compose.onNodeWithText(context.getString(R.string.draft_current_destination, host.username, host.hostname, host.port,
            text(R.string.connection_route_direct), "/sample")).assertExists()
        compose.onNode(hasText(text(R.string.common_cancel)) and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithText(text(R.string.draft_restore_here)).assertDoesNotExist()
        compose.runOnIdle { assertNull(approved); state.value = state.value.copy(legacyConfirmation = request) }
        compose.onNodeWithText(text(R.string.draft_restore_here)).performClick()
        compose.runOnIdle { assertSame(request, approved) }
    }

    @Test fun damagedDraftConfirmationCannotFollowADifferentEditor() {
        val slot = DamagedDraftRevision("a".repeat(64) + ".draft", ByteArray(32))
        val state = mutableStateOf(editorState().copy(draftReadFailed = true, damagedSlot = slot))
        var removed: DamagedDraftRevision? = null
        compose.setContent {
            MaterialTheme {
                RemoteTextEditorScreen(state.value, {}, { _, _ -> error("Unexpected save") }, {}, {},
                    onDeleteDamaged = { removed = it })
            }
        }
        compose.onNodeWithText(text(R.string.draft_remove_damaged)).assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(repeatedDamage = true) }
        compose.onNodeWithText(text(R.string.draft_remove_damaged)).performClick()
        compose.onNodeWithTag("confirm-removal").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(instance = 2) }
        compose.onNodeWithTag("confirm-removal").assertDoesNotExist()
        compose.runOnIdle { assertNull(removed) }
        compose.onNodeWithText(text(R.string.draft_remove_damaged)).performClick()
        compose.onNodeWithTag("confirm-removal").performClick()
        compose.runOnIdle { assertSame(slot, removed) }
    }

    @Test fun bothHostBarWidthsReachImportAndDrafts() {
        val wide = mutableStateOf(false)
        var imports = 0
        var drafts = 0
        compose.setContent {
            MaterialTheme {
                Row { HostFileActions(wide.value, { imports++ }, { drafts++ }) }
            }
        }
        compose.onNodeWithTag("host-file-actions").performClick()
        compose.onNodeWithText(text(R.string.ssh_config_import)).performClick()
        compose.onNodeWithTag("host-file-actions").performClick()
        compose.onNodeWithText(text(R.string.draft_title)).performClick()
        compose.runOnIdle { wide.value = true }
        compose.onNodeWithText(text(R.string.ssh_config_import_short)).performClick()
        compose.onNodeWithContentDescription(text(R.string.draft_title)).performClick()
        compose.runOnIdle {
            assertEquals(2, imports)
            assertEquals(2, drafts)
        }
    }

    @Test fun orphanPreviewShowsCapacityAndRequiresExportAndDeletionConfirmation() {
        val directory = File(context.cacheDir, "draft-inbox-test-${UUID.randomUUID()}").apply { check(mkdir()) }
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = RemoteDraftStore(directory) { key }
        val access = AppAccessState(false)
        val label = UUID.randomUUID().toString()
        val content = UUID.randomUUID().toString()
        val count = RemoteDraftStore.WARN_AT
        try {
            repeat(count - 1) { store.save(RemoteDraft("legacy", "/item-$it", "sample", ByteArray(32), it.toLong())) }
            val latest = store.save(RemoteDraft("saved-draft:${UUID.randomUUID()}", "/latest", content,
                ByteArray(32), 2000L, UUID.randomUUID().toString(), label))
            lateinit var inbox: DraftInboxCoordinator
            compose.setContent {
                MaterialTheme {
                    val scope = rememberCoroutineScope()
                    inbox = remember {
                        DraftInboxCoordinator(scope, store, access, { emptyList() }, { _, _, _ -> error("Unexpected session") },
                            { error("Unexpected export") }, { _, approve -> approve() })
                    }
                    inbox.state.collectAsState().value?.let { DraftInboxScreen(it, emptyList(), inbox) }
                }
            }
            compose.runOnIdle { inbox.show() }
            compose.waitUntil(5_000) { inbox.state.value?.inventory != null }
            compose.onNodeWithText(context.getString(R.string.draft_capacity, count, RemoteDraftStore.MAX_DRAFTS)).assertIsDisplayed()
            compose.onNodeWithText(label, substring = true).assertIsDisplayed()
            compose.onNodeWithText(content).assertDoesNotExist()
            compose.onNodeWithText(latest.path).performClick()
            compose.waitUntil(5_000) { inbox.state.value?.preview != null }
            compose.onNodeWithText(content).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(text(R.string.draft_open)).assertDoesNotExist()
            compose.onNodeWithText(text(R.string.draft_export)).performScrollTo().performClick()
            compose.onNodeWithText(text(R.string.draft_export_confirm)).assertIsDisplayed()
            compose.onNodeWithText(text(R.string.common_cancel)).performClick()
            compose.onNodeWithText(text(R.string.editor_discard)).performScrollTo().performClick()
            compose.onNodeWithText(text(R.string.ui_keep)).performClick()
            assertEquals(content, store.load(latest).text)
            compose.onNodeWithText(text(R.string.editor_discard)).performClick()
            compose.onNodeWithTag("confirm-removal").performClick()
            compose.waitUntil(5_000) { inbox.state.value?.inventory?.count == count - 1 }
            compose.onNodeWithText(latest.path).assertDoesNotExist()
            assertEquals(count - 1, store.count())
            compose.runOnIdle { access.setLocked(true); inbox.close() }
            compose.onNodeWithText(text(R.string.draft_title)).assertDoesNotExist()
        } finally { directory.deleteRecursively() }
    }
}
