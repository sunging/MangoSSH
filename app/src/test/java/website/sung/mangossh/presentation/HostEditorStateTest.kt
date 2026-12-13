package website.sung.mangossh.presentation

import org.junit.Assert.*
import org.junit.Test
import website.sung.mangossh.domain.*

/** Pure draft checks prevent hidden invalid fields and metadata loss during the UI restructure. */
class HostEditorStateTest {
    private fun host() = ConnectionProfile(id = "test", label = "test", hostname = "synthetic.invalid", username = "test",
        authentication = AuthenticationMethod.AUTOMATIC, favorite = true, position = 8, connectionCount = 12, lastConnectedAtEpochMillis = 123)

    @Test fun editingRetainsEveryExistingProfileField() {
        val source = host().copy(legacySshAlgorithms = true, agentForwarding = true, agentPolicy = HostAgentPolicy(listOf("key"), true, 60),
            authenticationId = "password",
            requireReauthentication = true, overrides = HostConnectionOverrides(20, 60, 8, SshTerminalType.VT100),
            workspace = TmuxWorkspace(WorkspaceMode.CREATE_OR_ATTACH, "work"), jumpProfileIds = listOf("jump"))
        assertEquals(source.copy(label = "changed"), HostEditorDraft.from(source).copy(label = "changed").toProfileDraft().toProfile())
    }

    @Test fun devicePresetAffectsDiscardChecksWithoutChangingTheVaultProfile() {
        val source = host()
        val controller = HostEditorController(HostEditorDraft.from(source))
        assertEquals(HostShortcutPreset.GLOBAL, controller.draft.shortcutPreset)
        controller.draft = controller.draft.copy(shortcutPreset = HostShortcutPreset.EDITOR)
        assertEquals(source, controller.draft.toProfileDraft().toProfile())
        controller.back { fail("A preset change must offer to discard") }
        assertTrue(controller.confirmDiscard)

        controller.confirmDiscard = false
        controller.draft = controller.draft.copy(shortcutPreset = HostShortcutPreset.GLOBAL)
        var dismissed = false
        controller.back { dismissed = true }
        assertTrue(dismissed)
        assertFalse(controller.confirmDiscard)
    }

    @Test fun hiddenMissingReferencesIdentifyTheirOwnPages() {
        val draft = HostEditorDraft.from(host()).copy(authentication = AuthenticationMethod.AUTOMATIC, authenticationId = "missing",
            jumpIds = listOf("missing"), startupSnippetId = "missing", agentPolicy = HostAgentPolicy(listOf("missing")), overrides = HostConnectionOverrides(1))
        assertEquals(setOf(HostEditorPage.CONNECTION, HostEditorPage.JUMPS, HostEditorPage.STARTUP, HostEditorPage.SECURITY, HostEditorPage.ADVANCED),
            draft.invalidPages(emptySet(), emptySet(), emptyList()))
    }

    @Test fun passwordReferencesAreOptionalButMissingSelectionsBlockTheConnectionPage() {
        val draft = HostEditorDraft.from(host())
        assertTrue(draft.invalidPages(emptySet(), emptySet(), emptyList()).isEmpty())
        val selected = draft.copy(authenticationId = "password")
        assertEquals(setOf(HostEditorPage.CONNECTION), selected.invalidPages(emptySet(), emptySet(), emptyList()))
        assertTrue(selected.invalidPages(emptySet(), emptySet(), emptyList(), setOf("password")).isEmpty())
        assertEquals("password", selected.toProfileDraft().toProfile().authenticationId)
    }

    @Test fun tailnetDoesNotRequireAnUnusedLoginKeyAndDefaultsRemainInherited() {
        val draft = HostEditorDraft.from(host()).copy(route = ConnectionRoute.TAILNET, authentication = AuthenticationMethod.AUTOMATIC)
        assertTrue(draft.invalidPages(emptySet(), emptySet(), emptyList()).isEmpty())
        assertEquals(HostConnectionOverrides(), draft.toProfileDraft().overrides)
        assertEquals(AuthenticationMethod.TAILSCALE_SSH, draft.toProfileDraft().toProfile().authentication)
    }

    @Test fun moshAndStartupConflictsCannotBeSaved() {
        val draft = HostEditorDraft.from(host()).copy(protocol = ConnectionProtocol.MOSH, jumpIds = listOf("jump"),
            workspace = TmuxWorkspace(WorkspaceMode.CREATE_OR_ATTACH, "work"), startupSnippetId = "snippet")
        assertEquals(setOf(HostEditorPage.JUMPS, HostEditorPage.STARTUP), draft.invalidPages(emptySet(), setOf("snippet"), listOf(host().copy(id = "jump"))))
    }

    @Test fun moshCommandKeepsExactTextAndIsSavedOnlyForMosh() {
        val command = "  authbind mosh-server new -p 123 -s -l LANG=en_US.UTF-8  "
        val source = host().copy(protocol = ConnectionProtocol.MOSH, moshServerCommand = command)
        val draft = HostEditorDraft.from(source)

        assertEquals(source, draft.toProfileDraft().toProfile())
        val inherited = source.copy(moshServerCommand = null)
        assertEquals(inherited, HostEditorDraft.from(inherited).toProfileDraft().toProfile())
        assertNull(draft.copy(moshServerCommand = "  ").toProfileDraft().toProfile().moshServerCommand)
        val sshDraft = draft.copy(protocol = ConnectionProtocol.SSH)
        assertEquals(command, sshDraft.moshServerCommand)
        assertNull(sshDraft.toProfileDraft().toProfile().moshServerCommand)
    }

    @Test fun invalidMoshCommandBlocksTheConnectionPage() {
        val draft = HostEditorDraft.from(host()).copy(protocol = ConnectionProtocol.MOSH)
        for (invalid in listOf("line\n", "line\r", "line\u0000")) {
            val candidate = draft.copy(moshServerCommand = invalid)
            assertEquals(setOf(HostEditorPage.CONNECTION), candidate.invalidPages(emptySet(), emptySet(), emptyList()))
            assertFalse(candidate.toProfileDraft().isValid())
        }
    }

    @Test fun backFromDetailsRetainsDraftAndOnlyLeavingRequestsDiscard() {
        val controller = HostEditorController(HostEditorDraft.from(host()))
        controller.draft = controller.draft.copy(label = "changed")
        controller.page = HostEditorPage.SECURITY
        controller.back { fail("A detail must not close the editor") }
        assertEquals(HostEditorPage.MAIN, controller.page)
        assertFalse(controller.confirmDiscard)
        controller.back { fail("Unsaved changes must not close the editor") }
        assertTrue(controller.confirmDiscard)
        assertEquals("changed", controller.draft.label)
    }
}
