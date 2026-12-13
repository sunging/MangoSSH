package website.sung.mangossh.presentation

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
import website.sung.mangossh.R
import website.sung.mangossh.data.drafts.DraftEntry
import website.sung.mangossh.security.AppAccessState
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
    private val host = TransferHostIdentity("profile", "${UUID.randomUUID()}.invalid", 22, UUID.randomUUID().toString(),
        ConnectionRoute.DIRECT, emptyList(), UUID.randomUUID().toString())
    private val owner = requireNotNull(QuickConnectIdentity.draftOwner(host.profileId, host))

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
            canOpen = { true }, onOpenFailed = { error("Unexpected open failure") }, onSaved = {},
            verifiedIdentity = { host }, legacyProfileMatches = { it == host })

    private suspend fun DraftInboxCoordinator.select(): DraftEntry {
        show()
        val entry = state.first { it?.inventory != null && !it.busy }!!.inventory!!.entries.single()
        preview(entry)
        state.first { it != null && it.preview?.entry === entry && !it.busy }
        return entry
    }

    @Test fun orphanedDraftSupportsCancelRetryExportAndConfirmedDeletion() = fixture { _, store, _ ->
        val text = "\u2603\n" + "e".repeat(20_000)
        store.save(RemoteDraft(owner, "/sample", text, ByteArray(32), 1_000, host.profileId, "Offline"))
        val output = ByteArrayOutputStream()
        val access = AppAccessState(true)
        var approved: (() -> Unit)? = null
        val inbox = DraftInboxCoordinator(this, store, access, { emptyList() }, { _, _, _ -> error("Unexpected session") },
            { output }, { _, accept -> approved = accept })
        val document = Uri.parse("content://test.invalid/local")
        inbox.show()
        assertNull(inbox.state.value)
        access.setLocked(false)
        val original = inbox.select()
        assertTrue(inbox.state.value!!.preview!!.truncated)
        val cancelled = inbox.beginExport(original)!!
        inbox.finishExport(cancelled, null)
        assertFalse(inbox.state.value!!.busy)
        val pending = inbox.beginExport(original)!!
        inbox.finishExport(pending, document)
        val late = checkNotNull(approved)
        access.setLocked(true)
        inbox.close()
        assertNull(inbox.state.value)
        access.setLocked(false)
        val selected = inbox.select()
        val retry = inbox.beginExport(selected)!!
        inbox.finishExport(cancelled, document)
        late()
        assertTrue(inbox.state.value!!.busy)
        assertEquals(0, output.size())
        inbox.finishExport(retry, document)
        checkNotNull(approved).invoke()
        inbox.state.first { it?.message == R.string.draft_exported }
        assertArrayEquals(text.encodeToByteArray(), output.toByteArray())
        assertEquals(text, store.load(selected).text)
        inbox.deleteConfirmed(selected)
        inbox.state.first { it?.inventory?.count == 0 }
        assertNull(inbox.state.value!!.preview)
        assertEquals(0, store.count())
    }

    @Test fun cancellingTheOwningScopeWhileTheProviderIsBlockedPreventsPlaintextWrite() =
        blockedProvider(cancelScope = true)

    @Test fun lockingWhileADocumentProviderIsOpeningPreventsPlaintextWrite() =
        blockedProvider(cancelScope = false)

    private fun blockedProvider(cancelScope: Boolean) = fixture { _, store, _ ->
        store.save(RemoteDraft("legacy", "/file", "text", ByteArray(32), 1_000))
        val opened = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val closed = CompletableDeferred<Unit>()
        val output = object : ByteArrayOutputStream() {
            override fun close() { closed.complete(Unit) }
        }
        val access = AppAccessState(false)
        val ownerJob = Job(coroutineContext[Job])
        val inbox = DraftInboxCoordinator(CoroutineScope(coroutineContext + ownerJob), store, access,
            { emptyList() }, { _, _, _ -> error("Unexpected session") }, {
                opened.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
                output
            }, { _, approve -> approve() })
        val selected = inbox.select()
        try {
            inbox.finishExport(inbox.beginExport(selected)!!, Uri.parse("content://test.invalid/local"))
            opened.await()
            if (cancelScope) ownerJob.cancel() else {
                access.setLocked(true)
                inbox.close()
                access.setLocked(false)
            }
            release.countDown()
            closed.await()
            if (!cancelScope) assertNull(inbox.state.value)
            assertEquals(0, output.size())
            assertEquals("text", store.load(selected).text)
        } finally {
            release.countDown()
            ownerJob.cancel()
            ownerJob.join()
        }
    }

    @Test fun inboxRecoveryRequiresTheSameVerifiedTargetAndAnExplicitRemoteSave() = fixture { _, store, _ ->
        store.save(RemoteDraft(owner, "/sample", "local", ByteArray(32) { 1 }, 1_000, host.profileId, "Original"))
        val access = AppAccessState(false)
        var target = host.copy(hostKey = UUID.randomUUID().toString())
        var writes = 0
        var reads = 0
        val editor = RemoteEditorCoordinator(this, store, { _, path -> reads++; source(path, "changed") },
            { _, _, _, _, _ -> writes++ }, { false }, { error("Unexpected open failure") }, {}, { target })
        val inbox = DraftInboxCoordinator(this, store, access, { listOf("session" to target) }, editor::openFromInbox,
            { error("Unexpected export") }, { _, approve -> approve() })
        val selected = inbox.select()
        inbox.restore(selected)
        inbox.state.first { it?.message == R.string.draft_no_session }
        assertEquals(0, reads)
        assertEquals(0, writes)
        assertNull(editor.state.value)
        target = host
        inbox.restore(selected)
        inbox.state.first { it == null }
        val review = editor.state.value!!
        assertTrue(review.recovered!!.remoteChanged)
        assertFalse(review.canSave)
        editor.save(null, false)
        assertEquals(0, writes)
        editor.restore()
        assertEquals("local", editor.state.value!!.draft)
        editor.review()
        editor.state.first { it?.review != null }
        assertEquals(0, writes)
        assertEquals("local", store.load(selected).text)
        editor.save(null, false)
        editor.state.first { it == null }
        assertEquals(1, reads)
        assertEquals(1, writes)
        assertEquals(0, store.count())
    }

    @Test fun replacedSlotInvalidatesDelayedRestoreDeleteAndExport() = fixture { _, store, _ ->
        val prior = store.save(RemoteDraft(owner, "/file", "first", ByteArray(32), 1_000))
        val started = CompletableDeferred<Unit>()
        val resumed = CompletableDeferred<Unit>()
        val editor = editor(store) { _, path -> started.complete(Unit); resumed.await(); source(path) }
        val providerOpened = AtomicBoolean()
        val inbox = DraftInboxCoordinator(this, store, AppAccessState(false),
            { listOf("session" to host) }, editor::openFromInbox,
            { providerOpened.set(true); null }, { _, approve -> approve() })
        val entry = inbox.select()
        try {
            inbox.restore(entry)
            started.await()
            val newer = store.save(RemoteDraft(owner, "/file", "newer", ByteArray(32), 1_000), prior)
            resumed.complete(Unit)
            inbox.state.first { it?.message == R.string.draft_action_failed }
            assertNull(editor.state.value)
            inbox.deleteConfirmed(entry)
            inbox.state.first { it?.message == R.string.draft_action_failed }
            val request = inbox.beginExport(entry)!!
            inbox.finishExport(request, Uri.parse("content://test.invalid/local"))
            inbox.state.first { it?.message == R.string.draft_action_failed }
            assertFalse(providerOpened.get())
            assertEquals("newer", store.load(newer).text)
            assertEquals(1, store.count())
        } finally { resumed.complete(Unit) }
    }

    @Test fun warningPrecedesTheFirstEditAndClosingAStaleEditorPreservesTheNewerSlot() = fixture { _, store, _ ->
        repeat(RemoteDraftStore.WARN_AT) { store.save(RemoteDraft(owner, "/item-$it", "copy", ByteArray(32), 1_000)) }
        val editor = editor(store) { _, path -> source(path) }
        editor.open("session", "/another", host.profileId)
        assertEquals(RemoteDraftStore.WARN_AT, editor.state.first { it != null }!!.localDraftCount)
        editor.change("initial")
        editor.flushDraft()
        editor.state.first { it?.draftPersistence == DraftPersistence.STORED }
        val prior = store.snapshot(owner, "/another")!!.entry
        val newer = store.save(RemoteDraft(owner, "/another", "updated", ByteArray(32), 2_000), prior)
        editor.change("stale")
        editor.flushDraft()
        editor.state.first { it?.draftPersistence == DraftPersistence.FAILED }
        assertEquals("stale", editor.state.value!!.draft)
        editor.close(discardConfirmed = true, keepSavedDraft = false)
        editor.state.first { it == null }
        assertEquals("updated", store.load(newer).text)
    }

    @Test fun reloadAndDiscardShowNineteenRemainingDraftsAfterRemovingOneOfTwenty() = fixture { _, store, _ ->
        repeat(19) { store.save(RemoteDraft(owner, "/other-$it", "copy", ByteArray(32), 1_000)) }
        val editor = editor(store) { _, path -> source(path) }
        for (reload in listOf(true, false)) {
            store.save(RemoteDraft(owner, "/file", "edit", ByteArray(32), 2_000))
            editor.open("session", "/file", host.profileId)
            assertEquals(20, editor.state.first { it?.recovered != null }!!.localDraftCount)
            if (reload) {
                editor.restore()
                editor.reload()
            } else editor.discardRecovered()
            val after = editor.state.first { it != null && !it.busy && it.recovered == null }!!
            assertEquals(19, after.localDraftCount)
            assertEquals(19, store.count())
            editor.close(false, false)
        }
    }

    @Test fun mismatchedLegacyBaseStaysAvailableOnlyLocally() = fixture { _, store, _ ->
        val legacy = store.save(RemoteDraft(host.profileId, "/file", "legacy", ByteArray(32) { 1 }, 1_000))
        val editor = editor(store) { _, path -> source(path) }
        editor.open("session", "/file", host.profileId)
        assertNull(editor.state.first { it != null }!!.recovered)
        editor.change("new")
        editor.flushDraft()
        editor.state.first { it?.draftPersistence == DraftPersistence.STORED }
        assertEquals("new", store.load(owner, "/file")!!.text)
        assertEquals("legacy", store.load(legacy).text)
        assertEquals(2, store.count())
    }

    @Test fun changedDestinationWithSameIdAndEmptyFileRequiresItsOwnLegacyConfirmation() = fixture { _, store, _ ->
        val legacy = store.save(RemoteDraft(host.profileId, "/empty", "edit", ByteArray(32), 1_000))
        var current = host.copy(hostname = "${UUID.randomUUID()}.invalid", port = 2222, route = ConnectionRoute.TAILNET)
        var writes = 0
        val editor = RemoteEditorCoordinator(this, store, { _, path -> source(path, "") },
            { _, _, _, _, _ -> writes++ }, { true }, { error("Unexpected open failure") }, {},
            verifiedIdentity = { current }, legacyProfileMatches = { it == current })
        editor.open("session", "/empty", host.profileId)
        editor.state.first { it?.recovered?.legacy == true }
        editor.restore()
        val first = checkNotNull(editor.state.value!!.legacyConfirmation)
        assertEquals(current.hostname, first.hostname)
        assertEquals(current.username, first.username)
        assertEquals(current.port, first.port)
        assertEquals(current.route, first.route)
        assertFalse(editor.state.value!!.canSave)
        assertEquals("", editor.state.value!!.draft)
        editor.dismissLegacy()
        editor.restore()
        val second = checkNotNull(editor.state.value!!.legacyConfirmation)
        editor.confirmLegacy(first)
        assertSame(second, editor.state.value!!.legacyConfirmation)
        editor.onLocked()
        editor.confirmLegacy(second)
        assertNull(editor.state.value!!.legacyConfirmation)
        assertFalse(editor.state.value!!.canSave)
        editor.restore()
        val third = checkNotNull(editor.state.value!!.legacyConfirmation)
        current = host
        editor.confirmLegacy(third)
        val disconnected = editor.state.first { it?.disconnected == true }!!
        assertEquals("", disconnected.draft)
        assertFalse(disconnected.canSave)
        assertEquals(0, writes)
        assertEquals("edit", store.load(legacy).text)
    }

    @Test fun damagedSlotNeedsRetryAndFreshConsentAndOnlyRemovesTheBlockedFile() = fixture { directory, store, _ ->
        store.save(RemoteDraft(owner, "/file", "corrupt", ByteArray(32), 1_000))
        val broken = directory.listFiles()!!.single()
        broken.writeBytes(ByteArray(64))
        val other = store.save(RemoteDraft(owner, "/other", "preserve", ByteArray(32), 2_000))
        val editor = editor(store) { _, path -> source(path) }
        editor.open("session", "/file", host.profileId)
        val failed = editor.state.first { it?.draftReadFailed == true }!!
        assertFalse(failed.repeatedDamage)
        editor.deleteDamaged(checkNotNull(failed.damagedSlot))
        assertTrue(broken.exists())
        editor.reload()
        val beforeLock = editor.state.first { it?.repeatedDamage == true }!!
        editor.onLocked()
        editor.deleteDamaged(checkNotNull(beforeLock.damagedSlot))
        assertFalse(editor.state.value!!.canSave)
        assertTrue(broken.exists())
        editor.reload()
        editor.state.first { it?.damagedSlot != null && !it.busy }
        editor.reload()
        val confirmation = editor.state.first { it?.repeatedDamage == true }!!
        editor.deleteDamaged(checkNotNull(confirmation.damagedSlot))
        val ready = editor.state.first { it?.canSave == true }!!
        assertEquals(1, ready.localDraftCount)
        assertFalse(broken.exists())
        assertEquals("preserve", store.load(other).text)
    }

    @Test fun transientReadFailureNeverReplacesOrDeletesTheExistingSlot() = fixture { directory, store, failKey ->
        val path = "/sample"
        store.save(RemoteDraft("profile", path, "preserve", ByteArray(32), 1234))
        val encrypted = directory.listFiles()!!.single()
        val bytes = encrypted.readBytes()
        failKey.set(true)
        val editor = editor(store) { _, file -> source(file) }
        editor.open("session", path, "profile")
        val failed = editor.state.first { it?.draftReadFailed == true }!!
        assertNull(failed.damagedSlot)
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
        editor.confirmLegacy(checkNotNull(editor.state.value!!.legacyConfirmation))
        editor.state.first { it?.canSave == true }
    }

    @Test fun cancelledWritePreservesTheTextAndAllowsARetry() = fixture { _, store, _ ->
        var attempts = 0
        var saved = false
        val editor = RemoteEditorCoordinator(this, store, { _, file -> source(file) },
            { _, _, _, _, _ -> if (++attempts == 1) throw CancellationException() },
            { true }, { error("Unexpected open failure") }, { saved = true }, verifiedIdentity = { host })
        editor.open("session", "/sample", "profile")
        editor.state.first { it != null }
        editor.change("pending")
        editor.save(null, false)
        val retry = editor.state.first { it?.busy == false && it.draftPersistence == DraftPersistence.STORED }!!
        assertEquals("pending", retry.draft)
        assertTrue(retry.canSave)
        assertFalse(saved)
        assertEquals("pending", store.load(owner, "/sample")!!.text)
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
        assertEquals("pending", store.load(owner, "/sample")!!.text)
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
        }, { true }, { error("Unexpected open failure") }, { error("Unexpected save") }, verifiedIdentity = { host })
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
            assertEquals("pending", store.load(owner, "/file")!!.text)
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
        assertEquals("pending content", store.load(owner, "/file")!!.text)
        failRead.complete(Unit)
        val failed = editor.state.first { it?.failed == true }!!
        assertEquals(initial.identity, failed.identity)
        assertEquals("pending content", failed.draft)
        editor.reload()
        val refreshed = editor.state.first { it?.source?.text == "new remote" }!!
        assertNotEquals(initial.identity, refreshed.identity)
        assertEquals("new remote", refreshed.draft)
        assertNull(store.load(owner, "/file"))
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
        assertEquals("second draft", store.load(owner, "/file")!!.text)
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
        editor.confirmLegacy(checkNotNull(editor.state.value!!.legacyConfirmation))
        editor.state.first { it != null && !it.busy && it.recovered == null }
        assertFalse(editor.state.value!!.disconnected)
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
        assertNull(store.load("profile", "/file"))
        assertEquals(MAX_REMOTE_PREVIEW_BYTES, store.load(owner, "/file")!!.text.length)
    }
}
