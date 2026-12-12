package website.sung.mangossh.presentation

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import website.sung.mangossh.R
import website.sung.mangossh.domain.ConnectionProfile

/** Exercises the reviewed mappings with a delayed save, without opening the application vault. */
class SshConfigImportDialogInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private fun text(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private fun awaitReviewWindow() {
        val save = compose.onNodeWithText(text(R.string.ssh_config_save))
        compose.awaitDialogWindow(save)
        save.assertIsDisplayed()
    }

    @Test fun fiveHundredHostsKeepOffscreenEditsAndResolveASearchedJumpById() {
        val aliases = List(500) { "h" + it.toString().padStart(3, '0') }
        val changed = UUID.randomUUID().toString()
        val finalUser = UUID.randomUUID().toString()
        val source = "User ${UUID.randomUUID()}\nHost ${aliases.first()}\nProxyJump ${UUID.randomUUID()}\n" +
            "Host " + aliases.drop(1).joinToString(" ")
        var submitted = emptyList<ConnectionProfile>()
        compose.setContent {
            MaterialTheme {
                SshConfigImportDialog(emptyList(), emptyList(), onSave = { profiles, _ -> submitted = profiles }, onDismiss = {})
            }
        }
        compose.onNode(hasSetTextAction()).performTextReplacement(source)
        awaitReviewWindow()
        compose.onNodeWithText(text(R.string.ssh_config_preview)).performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(aliases.first()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(aliases.last()).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextReplacement(changed)
        awaitReviewWindow()
        compose.onNodeWithText(text(R.string.ssh_config_save)).assertIsNotEnabled()
        compose.onNodeWithTag("ssh-jump-0").performScrollTo().performClick()
        val query = compose.onNodeWithTag("ssh-jump-search")
        compose.awaitDialogWindow(query)
        query.performTextReplacement(aliases.last())
        compose.awaitDialogWindow(query)
        // The long alias must leave a full touch target in view before any manual scrolling.
        val match = compose.onNodeWithTag("ssh-jump-option").assertIsDisplayed().assertHasClickAction()
        val visibleHeight = match.fetchSemanticsNode().boundsInRoot.height
        assertTrue("First jump result is clipped: $visibleHeight px", visibleHeight >= with(compose.density) { 48.dp.roundToPx() })
        match.performTouchInput { click() }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("ssh-jump-search").fetchSemanticsNodes().isEmpty() }
        awaitReviewWindow()
        compose.onNodeWithTag("ssh-review").performScrollToIndex(499)
        compose.onNodeWithText(aliases.last()).performClick()
        compose.onNode(hasSetTextAction()).performScrollTo().performTextReplacement(finalUser)
        awaitReviewWindow()
        compose.onNodeWithText(text(R.string.ssh_config_save)).assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(500, submitted.size)
            assertEquals(500, submitted.distinctBy { it.id }.size)
            assertEquals(changed, submitted.first().username)
            assertEquals(finalUser, submitted.last().username)
            assertEquals(listOf(submitted.last().id), submitted.first().jumpProfileIds)
        }
    }

    @Test fun cancellationAndWriteFailureKeepTheReviewedJumpAndUsernameForRetry() {
        val visible = mutableStateOf(true)
        val alias = UUID.randomUUID().toString()
        val user = UUID.randomUUID().toString()
        val jump = ConnectionProfile(
            label = UUID.randomUUID().toString(), hostname = "${UUID.randomUUID()}.invalid", username = UUID.randomUUID().toString(),
        )
        lateinit var pending: EditorSaveOperation
        val attempts = mutableListOf<ConnectionProfile>()
        compose.setContent {
            MaterialTheme {
                if (visible.value) SshConfigImportDialog(emptyList(), listOf(jump), onSave = { profiles, operation ->
                    assertTrue(operation.begin())
                    attempts += profiles.single()
                    pending = operation
                }, onDismiss = { visible.value = false })
            }
        }
        compose.onNode(hasSetTextAction()).performTextReplacement("Host $alias\nProxyJump ${UUID.randomUUID()}")
        awaitReviewWindow()
        compose.onNodeWithText(text(R.string.ssh_config_preview)).performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(alias).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextReplacement(user)
        awaitReviewWindow()
        compose.onNodeWithText(jump.label).performScrollTo().performClick()
        for (failure in listOf(R.string.editor_save_cancelled, R.string.vault_write_failed)) {
            compose.onNodeWithText(text(R.string.ssh_config_save)).performClick()
            compose.onNodeWithText(text(R.string.vault_saving)).assertIsNotEnabled()
            compose.onNodeWithText(text(R.string.common_cancel)).assertIsNotEnabled()
            compose.runOnIdle { pending.finish(uiText(failure)) }
            compose.onNodeWithText(text(failure)).assertIsDisplayed()
            compose.onNodeWithText(user).assertExists()
            compose.onNodeWithText(jump.label).assertIsSelected()
        }
        compose.onNodeWithText(text(R.string.ssh_config_save)).performClick()
        compose.runOnIdle {
            assertEquals(3, attempts.size)
            assertTrue(attempts.all { it == attempts.first() && it.username == user && it.jumpProfileIds == listOf(jump.id) })
            pending.finish(null)
        }
        compose.onNode(isDialog()).assertDoesNotExist()
    }
}
