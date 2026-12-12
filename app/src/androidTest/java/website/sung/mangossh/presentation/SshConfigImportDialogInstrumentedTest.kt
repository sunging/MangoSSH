package website.sung.mangossh.presentation

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
        compose.onNodeWithText(text(R.string.ssh_config_preview)).performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(alias).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextReplacement(user)
        compose.onNodeWithText(jump.label).performScrollTo().performClick()
        for (failure in listOf(R.string.editor_save_cancelled, R.string.vault_write_failed)) {
            compose.onNodeWithText(text(R.string.ssh_config_save)).performClick()
            compose.onNodeWithText(text(R.string.vault_saving)).assertIsNotEnabled()
            compose.onNodeWithText(text(R.string.common_cancel)).assertIsNotEnabled()
            compose.runOnIdle { pending.finish(uiText(failure)) }
            compose.onNodeWithText(text(failure)).performScrollTo().assertIsDisplayed()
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
