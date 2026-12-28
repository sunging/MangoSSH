package website.sung.mangossh.presentation

import android.content.res.Configuration
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import website.sung.mangossh.domain.AppRelease
import website.sung.mangossh.domain.AppReleaseAsset
import website.sung.mangossh.domain.AppVersion

class UpdateSettingsCardInstrumentedTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val release = AppRelease(
        version = AppVersion(0, 2, 0),
        tag = "v0.2.0",
        title = "MangoSSH 0.2.0",
        notes = "## What's new\n- Search history\n\n## 更新要点\n- 搜索历史\n\n---\n\n* internal change",
        htmlUrl = "https://github.com/sunging/MangoSSH/releases/tag/v0.2.0",
        publishedAtEpochMillis = null,
        apkAsset = AppReleaseAsset("MangoSSH-v0.2.0.apk", "https://example/apk", 100L),
        checksumAsset = AppReleaseAsset("SHA256SUMS", "https://example/sums", 10L),
    )

    private fun noopCallbacks() = UpdateCardCallbacks(
        onCheckNow = {},
        onDownload = {},
        onCancelDownload = {},
        onInstall = {},
        onDismissNotice = {},
        onSetAutomaticCheck = {},
        onOpenReleasePage = {},
    )

    @Test
    fun checkNowClickInvokesTheCallback() {
        var invoked = false
        composeRule.setContent {
            MaterialTheme {
                UpdateSettingsCard(
                    state = UpdateUiState(supported = true, phase = UpdatePhase.Idle),
                    callbacks = noopCallbacks().copy(onCheckNow = { invoked = true }),
                )
            }
        }

        composeRule.onNodeWithTag("app_update_check_now").performClick()
        composeRule.runOnIdle { assertTrue(invoked) }
    }

    @Test
    fun availablePhaseShowsDownloadAndDismissNotInstall() {
        composeRule.setContent {
            MaterialTheme {
                UpdateSettingsCard(
                    state = UpdateUiState(supported = true, phase = UpdatePhase.Available(release)),
                    callbacks = noopCallbacks(),
                )
            }
        }

        composeRule.onNodeWithTag("app_update_download").assertExists()
        composeRule.onNodeWithTag("app_update_dismiss").assertExists()
        composeRule.onNodeWithTag("app_update_install").assertDoesNotExist()
    }

    @Test
    fun downloadingPhaseShowsProgressAndCancelNotInstall() {
        composeRule.setContent {
            MaterialTheme {
                UpdateSettingsCard(
                    state = UpdateUiState(
                        supported = true,
                        phase = UpdatePhase.Downloading(release, downloadedBytes = 50L, totalBytes = 100L),
                    ),
                    callbacks = noopCallbacks(),
                )
            }
        }

        composeRule.onNodeWithTag("app_update_progress").assertExists()
        composeRule.onNodeWithTag("app_update_cancel_download").assertExists()
        composeRule.onNodeWithTag("app_update_install").assertDoesNotExist()
        composeRule.onNodeWithTag("app_update_download").assertDoesNotExist()
    }

    @Test
    fun readyToInstallPhaseShowsInstall() {
        composeRule.setContent {
            MaterialTheme {
                UpdateSettingsCard(
                    state = UpdateUiState(supported = true, phase = UpdatePhase.ReadyToInstall(release)),
                    callbacks = noopCallbacks(),
                )
            }
        }

        composeRule.onNodeWithTag("app_update_install").assertExists()
    }

    @Test
    fun automaticChecksStartOffAndTheUserCanExplicitlyEnableThem() {
        var choice: Boolean? = null
        composeRule.setContent {
            MaterialTheme {
                UpdateSettingsCard(
                    state = UpdateUiState(supported = true),
                    callbacks = noopCallbacks().copy(onSetAutomaticCheck = { choice = it }),
                )
            }
        }
        composeRule.onNodeWithTag("app_update_auto_check_switch").assertIsOff().performClick()
        composeRule.runOnIdle { assertEquals(true, choice) }
    }

    @Test
    fun togglingAutomaticCheckSwitchInvokesCallbackWithFalse() {
        var lastValue: Boolean? = null
        composeRule.setContent {
            MaterialTheme {
                UpdateSettingsCard(
                    state = UpdateUiState(supported = true, automaticCheckEnabled = true, phase = UpdatePhase.Idle),
                    callbacks = noopCallbacks().copy(onSetAutomaticCheck = { lastValue = it }),
                )
            }
        }

        composeRule.onNodeWithTag("app_update_auto_check_switch").assertIsOn()
        composeRule.onNodeWithTag("app_update_auto_check_switch").performClick()
        composeRule.runOnIdle { assertEquals(false, lastValue) }
    }

    @Test
    fun availableShowsEnglishHighlightsAndOpensTheReleasePage() {
        var opened = false
        showNotes(UpdatePhase.Available(release), Locale.US) { opened = true }
        composeRule.onNodeWithText("MangoSSH 0.2.0").assertIsDisplayed()
        composeRule.onNodeWithText("Search history").assertIsDisplayed()
        composeRule.onNodeWithText("搜索历史", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("internal change", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag("app_update_release_notes_open_release_page").performClick()
        composeRule.runOnIdle { assertTrue(opened) }
    }

    @Test
    fun readyToInstallShowsChineseHighlightsAndScrollsWithLargeText() {
        val notes = release.notes.replace("搜索历史", (1..20).joinToString("\n- ") { "搜索历史 $it" })
        showNotes(UpdatePhase.ReadyToInstall(release.copy(notes = notes)), Locale.CHINA, fontScale = 1.5f)
        composeRule.onNodeWithText("Search history", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("搜索历史 20").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("app_update_release_notes_open_release_page").assertIsDisplayed()
    }

    @Test
    fun emptyBodyAndNoTrustedUrlShowPlaceholderWithoutExternalAction() {
        showNotes(UpdatePhase.Available(release.copy(notes = "", htmlUrl = null)), Locale.US)
        composeRule.onNodeWithTag("app_update_release_notes_open_release_page").assertDoesNotExist()
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val empty = context.getString(website.sung.mangossh.R.string.app_update_notes_empty)
        composeRule.onNodeWithText(empty).assertIsDisplayed()
    }

    private fun showNotes(
        phase: UpdatePhase,
        locale: Locale,
        fontScale: Float = 1f,
        onOpen: () -> Unit = {},
    ) {
        composeRule.setContent {
            val config = Configuration(LocalConfiguration.current).apply { setLocale(locale) }
            CompositionLocalProvider(
                LocalConfiguration provides config,
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
            ) {
                MaterialTheme {
                    UpdateSettingsCard(
                        state = UpdateUiState(supported = true, phase = phase),
                        callbacks = noopCallbacks().copy(onOpenReleasePage = onOpen),
                    )
                }
            }
        }

        composeRule.onNodeWithTag("app_update_release_notes").performClick()
        composeRule.onNodeWithTag("app_update_release_notes_dialog").assertExists()
    }
}
