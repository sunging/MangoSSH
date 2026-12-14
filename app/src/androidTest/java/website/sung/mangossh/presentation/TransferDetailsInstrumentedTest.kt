package website.sung.mangossh.presentation

import android.os.SystemClock
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import website.sung.mangossh.R
import website.sung.mangossh.session.*

/** Exercises the same card used in the task list, without local or remote file access. */
class TransferDetailsInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int) = context.getString(id)

    @Test fun skippedFileHasNoProgressOrOpenActionButCompletedFoldersKeepBoth() {
        val skipped = ScpTransferState("id", "session", ScpTransferDirection.DOWNLOAD, "item", "/item",
            ScpTransferPhase.COMPLETED, totalBytes = 1_000, skippedItems = 1, localUri = "content://test")
        var state by mutableStateOf(skipped)
        var opens = 0
        compose.setContent { MaterialTheme { TransferCard(state, {}, {}, {}, {}, {}, { opens++ }) } }
        val progress = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        for (direction in ScpTransferDirection.entries) {
            compose.runOnIdle { state = skipped.copy(direction = direction) }
            compose.onNodeWithText(text(R.string.transfer_file_skipped)).assertIsDisplayed()
            compose.onNodeWithText(text(R.string.ui_completed)).assertDoesNotExist()
            compose.onNode(progress).assertDoesNotExist()
            compose.onNodeWithText("${formatByteSize(context, 0)} / ${formatByteSize(context, 1_000)}").assertDoesNotExist()
            compose.onNodeWithContentDescription(text(R.string.common_open)).assertDoesNotExist()
        }
        compose.runOnIdle {
            state = skipped.copy(kind = ScpTransferKind.DIRECTORY, totalItems = 2, completedItems = 1, transferredBytes = 500)
        }
        compose.onNodeWithText(text(R.string.transfer_file_skipped)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.transfer_counts, 1, 2, 1, 0)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.ui_completed)).assertIsDisplayed()
        compose.onNode(progress).assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.common_open)).performClick()
        compose.runOnIdle { state = skipped.copy(skippedItems = 0, transferredBytes = 1_000) }
        compose.onNodeWithText(text(R.string.ui_completed)).assertIsDisplayed()
        compose.onNode(progress).assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.common_open)).performClick()
        compose.runOnIdle { assertEquals(2, opens) }
    }

    @Test fun transferSpeedAndActionsFollowOnlyTheCurrentPhase() {
        val initial = ScpTransferState("id", "session", ScpTransferDirection.UPLOAD, "item", "/item",
            ScpTransferPhase.SCANNING, localUri = "content://test")
        var state by mutableStateOf(initial)
        var restarts = 0
        compose.setContent { MaterialTheme { TransferCard(state, {}, {}, {}, { restarts++ }, {}, {}) } }
        compose.onNodeWithText(text(R.string.transfer_scanning)).assertIsDisplayed()
        compose.runOnIdle {
            state = initial.copy(phase = ScpTransferPhase.RUNNING, totalBytes = 1_000, transferredBytes = 500,
                rate = TransferRate(100, SystemClock.elapsedRealtime()))
        }
        compose.onNodeWithText(text(R.string.transfer_uploading)).assertIsDisplayed()
        compose.onNodeWithTag("transfer-rate").assertIsDisplayed()
        compose.runOnIdle { state = initial.copy(phase = ScpTransferPhase.COMMITTING, transferredBytes = 1_000) }
        compose.onNodeWithTag("transfer-rate").assertDoesNotExist()
        compose.onNodeWithContentDescription(text(R.string.ui_pause)).assertDoesNotExist()
        compose.onNodeWithContentDescription(text(R.string.ui_cancel_transfer)).assertDoesNotExist()
        compose.runOnIdle {
            state = initial.copy(phase = ScpTransferPhase.PAUSED, transferredBytes = 300, resumeMetadataComplete = false)
        }
        compose.onNodeWithText(text(R.string.transfer_incomplete_source)).assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.transfer_resume)).assertDoesNotExist()
        compose.onNodeWithContentDescription(text(R.string.transfer_restart)).performClick()
        compose.runOnIdle { assertEquals(1, restarts) }
    }
}
