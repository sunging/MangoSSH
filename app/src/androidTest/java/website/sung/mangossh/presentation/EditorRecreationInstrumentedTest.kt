package website.sung.mangossh.presentation

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import website.sung.mangossh.R

/** Recreates the real Activity between submission and a successful or cancelled approval. */
internal class EditorRecreationInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<EditorRegressionActivity>()
    private fun text(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private fun recreateWithPendingSave(): EditorSaveOperation {
        val pending = compose.runOnIdle { requireNotNull(compose.activity.pending) }
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText(text(R.string.vault_saving)).assertIsNotEnabled()
        compose.runOnIdle { assertTrue(pending.pending) }
        return pending
    }

    @Test fun pendingImportKeepsReviewedUserAndAcceptsExactlyOneCompletion() {
        val alias = UUID.randomUUID().toString()
        val user = UUID.randomUUID().toString()
        compose.onNode(hasSetTextAction()).performTextReplacement("Host $alias")
        compose.onNodeWithText(text(R.string.ssh_config_preview)).performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(alias).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextReplacement(user)
        compose.onNodeWithText(text(R.string.ssh_config_save)).performClick()
        val pending = recreateWithPendingSave()
        compose.runOnIdle { pending.finish(uiText(R.string.editor_save_cancelled)) }
        compose.onNodeWithText(user).assertExists()
        compose.onNodeWithText(text(R.string.ssh_config_save)).assertIsEnabled().performClick()
        val retry = recreateWithPendingSave()
        compose.runOnIdle { retry.finish(null) }
        compose.onNode(isDialog()).assertDoesNotExist()
    }

    @Test fun pendingWebDavSaveCompletesInTheRecreatedDialog() {
        compose.onNodeWithText(text(R.string.common_cancel)).performClick()
        compose.onNodeWithText(text(R.string.ui_configure_webdav)).performScrollTo().performClick()
        val destination = "https://" + UUID.randomUUID().toString() + ".invalid"
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement(destination)
        compose.onAllNodes(hasSetTextAction())[1].performTextReplacement(UUID.randomUUID().toString())
        compose.onNodeWithText(text(R.string.common_save)).performClick()
        val pending = recreateWithPendingSave()
        compose.onNodeWithText(destination).assertExists()
        compose.runOnIdle { pending.finish(null) }
        compose.onNode(isDialog()).assertDoesNotExist()
    }
}
