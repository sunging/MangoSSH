package website.sung.mangossh.presentation

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import website.sung.mangossh.data.drafts.RemoteDraft
import website.sung.mangossh.data.drafts.RemoteDraftStore
import website.sung.mangossh.domain.ConnectionRoute
import website.sung.mangossh.session.QuickConnectIdentity
import website.sung.mangossh.session.TransferHostIdentity
import website.sung.mangossh.session.EditableRemoteText
import website.sung.mangossh.session.MAX_REMOTE_PREVIEW_BYTES
import website.sung.mangossh.session.RemoteTarget
import website.sung.mangossh.session.SourceIdentity

/** Uses an isolated cache directory and an in-memory key, with no app data or session changes. */
class RemoteEditorCoordinatorInstrumentedTest {
    private fun source(path: String, text: String = "fixture"): EditableRemoteText {
        val identity = SourceIdentity(path, text.length.toLong(), 1000)
        return EditableRemoteText(path, text, false, "\n", identity,
            RemoteTarget(identity, 0x8180, true), ByteArray(32))
    }

    private fun fixture(block: suspend CoroutineScope.(File, RemoteDraftStore, AtomicBoolean) -> Unit) = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val directory = File(base, "draft-editor-test-${UUID.randomUUID()}").apply { check(mkdir()) }
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val fail = AtomicBoolean()
        val store = RemoteDraftStore(directory) { if (fail.get()) throw IOException() else key }
        try {
            withTimeout(10_000) { block(directory, store, fail) }
        } finally { directory.deleteRecursively() }
    }

    private fun CoroutineScope.editor(store: RemoteDraftStore, read: suspend (String, String) -> EditableRemoteText) =
        RemoteEditorCoordinator(this, store, read, { _, _, _, _, _ -> error("Unexpected save") },
            canOpen = { true }, onOpenFailed = { error("Unexpected open failure") }, onSaved = {})

    @Test fun transientReadFailureNeverReplacesOrDeletesTheExistingSlot() = fixture { directory, store, failKey ->
        val path = "/sample"
        store.save(RemoteDraft("profile", path, "preserve", ByteArray(32), 1234))
        val encrypted = directory.listFiles()!!.single()
        val bytes = encrypted.readBytes()
        failKey.set(true)
        val editor = editor(store) { _, file -> source(file) }
        editor.open("session", path, "profile")
        val failed = editor.state.first { it?.draftReadFailed == true }!!
        assertFalse(failed.canSave)
        editor.change("do not write")
        editor.save(null, false)
        editor.flushDraft()
        editor.onLocked()
        assertEquals(failed, editor.state.value)
        assertArrayEquals(bytes, encrypted.readBytes())
        editor.reload()
        editor.state.first { it?.busy == false }
        assertTrue(editor.state.value!!.draftReadFailed)
        failKey.set(false)
        editor.reload()
        val checked = editor.state.first { it?.recovered != null }!!
        assertFalse(checked.draftReadFailed)
        assertEquals("preserve", checked.recovered!!.text)
        assertArrayEquals(bytes, encrypted.readBytes())
        editor.restore()
        assertTrue(editor.state.value!!.canSave)
    }

    @Test fun cancelledWritePreservesTheTextAndAllowsARetry() = fixture { _, store, _ ->
        var attempts = 0
        var saved = false
        val editor = RemoteEditorCoordinator(this, store, { _, file -> source(file) },
            { _, _, _, _, _ -> if (++attempts == 1) throw CancellationException() },
            { true }, { error("Unexpected open failure") }, { saved = true })
        editor.open("session", "/sample", "profile")
        editor.state.first { it != null }
        editor.change("pending")
        editor.save(null, false)
        val retry = editor.state.first { it?.busy == false && it.draftPersistence == DraftPersistence.STORED }!!
        assertEquals("pending", retry.draft)
        assertTrue(retry.canSave)
        assertFalse(saved)
        assertEquals("pending", store.load("profile", "/sample")!!.text)
        editor.change("newer")
        editor.save(null, false)
        editor.state.first { it == null }
        assertTrue(saved)
        assertEquals(2, attempts)
        assertEquals(0, store.count())
    }

    @Test fun cancelledReloadLeavesTheOriginalRevisionEditable() = fixture { _, store, _ ->
        var opened = false
        val editor = editor(store) { _, file ->
            if (opened) throw CancellationException()
            opened = true
            source(file)
        }
        editor.open("session", "/sample", "profile")
        editor.state.first { it != null }
        editor.change("pending")
        editor.flushDraft()
        val saved = editor.state.first { it?.draftPersistence == DraftPersistence.STORED }!!
        editor.reload()
        val retry = editor.state.first { it?.busy == false }!!
        assertEquals(saved, retry)
        assertEquals("pending", store.load("profile", "/sample")!!.text)
        editor.close(false, true)
        assertNull(editor.state.value)
    }

    @Test fun lateFailureOfACancelledReloadCannotUnlockTheNextSave() = fixture { _, store, _ ->
        val oldRead = CompletableDeferred<Job>()
        val failRead = CompletableDeferred<Unit>()
        val writing = CompletableDeferred<Unit>()
        val finishWrite = CompletableDeferred<Unit>()
        var reads = 0
        val editor = RemoteEditorCoordinator(this, store, { _, path ->
            if (++reads == 1) source(path) else {
                oldRead.complete(checkNotNull(currentCoroutineContext()[Job]))
                withContext(NonCancellable) {
                    failRead.await()
                    throw IOException()
                }
            }
        }, { _, _, _, _, _ ->
            writing.complete(Unit)
            finishWrite.await()
            throw CancellationException()
        }, { true }, { error("Unexpected open failure") }, { error("Unexpected save") })
        editor.open("session", "/file", "profile")
        editor.state.first { it != null }
        editor.change("pending")
        editor.flushDraft()
        editor.state.first { it?.draftPersistence == DraftPersistence.STORED }
        try {
            editor.reload()
            val cancelled = oldRead.await()
            editor.onLocked()
            assertFalse(editor.state.value!!.busy)
            editor.save(null, false)
            writing.await()
            failRead.complete(Unit)
            cancelled.join()
            val saving = editor.state.value!!
            assertTrue(saving.busy)
            assertFalse(saving.failed)
            assertFalse(saving.canSave)
            editor.change("blocked")
            assertEquals("pending", editor.state.value!!.draft)
            finishWrite.complete(Unit)
            editor.state.first { it?.canSave == true }
            assertEquals("pending", store.load("profile", "/file")!!.text)
        } finally {
            failRead.complete(Unit)
            finishWrite.complete(Unit)
        }
    }

    @Test fun onlyTheSameVerifiedQuickConnectionOffersTheDraftAgain() = fixture { _, store, _ ->
        val profile = QuickConnectIdentity.profile("", "node", "example.invalid", "test")
        val first = TransferHostIdentity(profile, "example.invalid", 22, "test", ConnectionRoute.TSNET,
            emptyList(), UUID.randomUUID().toString())
        var verified = first
        val editor = RemoteEditorCoordinator(this, store, { _, file -> source(file) },
            { _, _, _, _, _ -> error("Unexpected save") }, { true }, { error("Unexpected open failure") }, {},
            verifiedIdentity = { verified })
        editor.open("one", "/sample", profile)
        editor.state.first { it != null }
        editor.change("saved")
        editor.flushDraft()
        editor.state.first { it?.draftPersistence == DraftPersistence.STORED }
        editor.close(false, true)
        verified = first.copy(hostKey = UUID.randomUUID().toString())
        editor.open("different", "/sample", profile)
        assertNull(editor.state.first { it != null }!!.recovered)
        editor.close(false, false)
        verified = first.copy()
        editor.open("same", "/sample", QuickConnectIdentity.profile("", "node", "example.invalid", "test"))
        assertEquals("saved", editor.state.first { it != null }!!.recovered?.text)
        assertEquals(1, store.count())
    }

    @Test fun lateReadCannotReplaceTheNewSessionAndPath() = fixture { _, store, _ ->
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        val editor = editor(store) { _, path ->
            if (path == "/old") withContext(NonCancellable) {
                started.complete(Unit)
                finish.await()
                returned.complete(Unit)
            }
            source(path)
        }
        editor.open("old", "/old", "profile")
        try {
            started.await()
            editor.open("new", "/new", "profile")
            val opened = editor.state.first { it?.source?.path == "/new" }!!
            finish.complete(Unit)
            returned.await()
            assertEquals("new", opened.identity.sessionId)
            assertEquals(opened.identity, editor.state.value?.identity)
        } finally { finish.complete(Unit) }
    }

    @Test fun failedReloadLeavesCurrentTextAndCiphertextUntilSuccessfulReload() = fixture { _, store, _ ->
        val reloading = CompletableDeferred<Unit>()
        val failRead = CompletableDeferred<Unit>()
        var reads = 0
        val editor = editor(store) { _, path ->
            when (reads++) {
                0 -> source(path)
                1 -> { reloading.complete(Unit); failRead.await(); throw IOException() }
                else -> source(path, "new remote")
            }
        }
        editor.open("session", "/file", "profile")
        val initial = editor.state.first { it != null }!!
        editor.change("pending content")
        editor.flushDraft()
        editor.state.first { it?.draftPersistence == DraftPersistence.STORED }
        editor.reload()
        reloading.await()
        assertTrue(editor.state.value!!.busy)
        assertEquals("pending content", editor.state.value!!.draft)
        assertEquals("pending content", store.load("profile", "/file")!!.text)
        failRead.complete(Unit)
        val failed = editor.state.first { it?.failed == true }!!
        assertEquals(initial.identity, failed.identity)
        assertEquals("pending content", failed.draft)
        editor.reload()
        val refreshed = editor.state.first { it?.source?.text == "new remote" }!!
        assertNotEquals(initial.identity, refreshed.identity)
        assertEquals("new remote", refreshed.draft)
        assertNull(store.load("profile", "/file"))
    }

    @Test fun failedDraftWriteKeepsPriorTimestampAndCiphertextUntilRetry() = fixture { directory, store, failKey ->
        val editor = editor(store) { _, path -> source(path) }
        editor.open("session", "/file", "profile")
        editor.state.first { it != null }
        editor.change("first draft")
        editor.flushDraft()
        val saved = editor.state.first { it?.draftPersistence == DraftPersistence.STORED }!!
        val ciphertext = directory.listFiles()!!.single()
        val previous = ciphertext.readBytes()
        failKey.set(true)
        editor.change("second draft")
        assertEquals(DraftPersistence.PENDING, editor.state.value!!.draftPersistence)
        editor.onLocked()
        val failed = editor.state.first { it?.draftPersistence == DraftPersistence.FAILED }!!
        assertEquals("second draft", failed.draft)
        assertEquals(saved.lastDraftSavedAt, failed.lastDraftSavedAt)
        assertArrayEquals(previous, ciphertext.readBytes())
        editor.close(discardConfirmed = false, keepSavedDraft = true)
        assertEquals(failed, editor.state.value)
        failKey.set(false)
        editor.flushDraft()
        editor.state.first { it?.draftPersistence == DraftPersistence.STORED }
        assertEquals("second draft", store.load("profile", "/file")!!.text)
        editor.close(discardConfirmed = false, keepSavedDraft = true)
        assertNull(editor.state.value)
    }

    @Test fun oversizeLegacyDraftCanBeRecoveredAndShortenedWithoutTruncation() = fixture { _, store, _ ->
        val legacy = "a".repeat(256 * 1024)
        store.save(RemoteDraft("profile", "/file", legacy, ByteArray(32), 1_000))
        val editor = editor(store) { _, path -> source(path) }
        editor.open("session", "/file", "profile")
        editor.state.first { it?.recovered != null }
        editor.restore()
        assertEquals(legacy, editor.state.value!!.draft)
        assertFalse(editor.state.value!!.canSave)
        editor.change(legacy + "b")
        assertTrue(editor.state.value!!.inputRejected)
        assertEquals(legacy, editor.state.value!!.draft)
        editor.change(legacy.dropLast(1))
        assertFalse(editor.state.value!!.inputRejected)
        assertEquals(legacy.length - 1, editor.state.value!!.draft.length)
        assertFalse(editor.state.value!!.canSave)
        editor.change(legacy.take(MAX_REMOTE_PREVIEW_BYTES))
        assertTrue(editor.state.value!!.canSave)
        editor.onDisconnect("session")
        val stored = editor.state.first { it?.draftPersistence == DraftPersistence.STORED }!!
        assertTrue(stored.disconnected)
        assertEquals(MAX_REMOTE_PREVIEW_BYTES, store.load("profile", "/file")!!.text.length)
    }
}
