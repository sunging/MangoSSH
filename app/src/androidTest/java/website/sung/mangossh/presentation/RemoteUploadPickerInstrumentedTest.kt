package website.sung.mangossh.presentation

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.provider.DocumentsContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import website.sung.mangossh.R
import website.sung.mangossh.security.AppAccessState
import website.sung.mangossh.security.DocumentPickerRequests

/** Uses a synthetic picker and resolver with no writes, network connections, or stored profiles. */
@SdkSuppress(minSdkVersion = 29)
class RemoteUploadPickerInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val document = DocumentsContract.buildDocumentUri("mangossh.upload.test", "opaque-file")
    private val tree = DocumentsContract.buildTreeDocumentUri("mangossh.upload.test", "opaque-folder")
    private val treeRoot = DocumentsContract.buildDocumentUriUsingTree(tree, "opaque-folder")
    private val browser = mutableStateOf(RemoteBrowserUiState("original-session", "Synthetic", "/original", isLoading = false))
    private val openSessions = mutableSetOf("original-session")
    private val access = AppAccessState(initiallyLocked = false)
    private val requests = DocumentPickerRequests(access)
    private val viewModelScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queryStarted = CountDownLatch(1)
    private val releaseQuery = CountDownLatch(1)
    private val queryUri = AtomicReference<Uri>()
    private val queryThread = AtomicReference<Thread>()
    private val picker = PickerRegistry()
    private val uploads = mutableListOf<Upload>()
    private var lookup: Job? = null

    private data class Upload(val session: String, val path: String, val source: Uri, val name: String)

    private inner class PickerRegistry : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry get() = this
        var intent: Intent? = null
        private var pendingCode: Int? = null

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            check(pendingCode == null)
            pendingCode = requestCode
            intent = contract.createIntent(context, input)
        }

        fun reply(uri: Uri) {
            val code = checkNotNull(pendingCode)
            pendingCode = null
            dispatchResult(code, Activity.RESULT_OK, Intent().setData(uri))
        }
    }

    private inner class NameProvider(private val displayName: String?) : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri) = "application/octet-stream"
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): MatrixCursor {
            queryUri.set(uri)
            queryThread.set(Thread.currentThread())
            queryStarted.countDown()
            check(releaseQuery.await(10, TimeUnit.SECONDS))
            return MatrixCursor(requireNotNull(projection)).apply {
                displayName?.let { addRow(arrayOf(it)) }
            }
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = error("Unexpected write")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("Unexpected write")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
            error("Unexpected write")
    }

    private fun render(displayName: String? = "selected.txt"): StateRestorationTester {
        val provider = NameProvider(displayName).apply {
            attachInfo(context, ProviderInfo().apply { authority = document.authority })
        }
        val resolver = ContentResolver.wrap(provider)
        return StateRestorationTester(compose).apply {
            setContent {
                CompositionLocalProvider(
                    LocalActivityResultRegistryOwner provides picker,
                    LocalDocumentPickerRequests provides requests,
                ) {
                    MaterialTheme {
                        fun handOff(session: String, path: String, uri: Uri, isDirectory: Boolean) {
                            lookup = launchRemoteBrowserUpload(
                                viewModelScope, access, resolver, session, uri, isDirectory, openSessions::contains,
                            ) { uploads += Upload(session, path, uri, it) }
                        }
                        RemoteFileBrowserScreen(
                            state = browser.value,
                            onNavigate = {},
                            onHome = {},
                            onUp = {},
                            onRefresh = {},
                            onOpenEntry = {},
                            onDownload = { _, _, _ -> },
                            onDownloadDirectory = { _, _, _ -> },
                            onUpload = { session, path, uri -> handOff(session, path, uri, false) },
                            onUploadDirectory = { session, path, uri -> handOff(session, path, uri, true) },
                            onDismissPreview = {},
                            onClose = {},
                        )
                    }
                }
            }
        }
    }

    private fun replyWithSelection(isDirectory: Boolean) {
        val upload = context.getString(R.string.ui_upload_to_this_directory)
        val button = if (compose.onAllNodesWithContentDescription(upload).fetchSemanticsNodes().isNotEmpty()) {
            upload
        } else {
            context.getString(R.string.fm_more)
        }
        compose.onNodeWithContentDescription(button).performClick()
        val item = if (isDirectory) R.string.ui_upload_folder else R.string.ui_upload_file
        compose.onNodeWithText(context.getString(item)).performClick()
        compose.runOnIdle {
            assertEquals(if (isDirectory) Intent.ACTION_OPEN_DOCUMENT_TREE else Intent.ACTION_OPEN_DOCUMENT, picker.intent?.action)
            assertTrue(requests.active)
            picker.reply(if (isDirectory) tree else document)
            assertNotNull(lookup)
        }
        assertTrue(queryStarted.await(5, TimeUnit.SECONDS))
        assertEquals(if (isDirectory) treeRoot else document, queryUri.get())
        assertNotEquals(Looper.getMainLooper().thread, queryThread.get())
    }

    private fun completeLookup(): List<Upload> {
        val job = compose.runOnIdle { checkNotNull(lookup) }
        releaseQuery.countDown()
        runBlocking { withTimeout(5_000) { job.join() } }
        return compose.runOnIdle { uploads.toList() }
    }

    @After fun closeFixture() {
        releaseQuery.countDown()
        viewModelScope.cancel()
    }

    @Test fun deliveredFileSurvivesRecreationWithItsOriginalSessionAndDirectory() {
        val restoration = render()
        replyWithSelection(isDirectory = false)
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle {
            browser.value = browser.value.copy(sessionId = "new-session", path = "/new")
            openSessions += "new-session"
        }
        assertEquals(listOf(Upload("original-session", "/original", document, "selected.txt")), completeLookup())
    }

    @Test fun folderPickerLooksUpItsRootAndKeepsTheMissingNameFallback() {
        render(displayName = null)
        replyWithSelection(isDirectory = true)
        assertEquals(listOf(Upload("original-session", "/original", tree, "")), completeLookup())
    }

    @Test fun lockingAndUnlockingAfterDeliveryRevokesTheAcceptedSelection() {
        render()
        replyWithSelection(isDirectory = false)
        compose.runOnIdle {
            access.setLocked(true)
            access.setLocked(false)
        }
        assertTrue(completeLookup().isEmpty())
    }

    @Test fun endingTheOriginalSessionAfterDeliveryDoesNotRetargetTheUpload() {
        render()
        replyWithSelection(isDirectory = true)
        compose.runOnIdle {
            openSessions.remove("original-session")
            openSessions += "new-session"
            browser.value = browser.value.copy(sessionId = "new-session", path = "/new")
        }
        assertTrue(completeLookup().isEmpty())
    }
}
