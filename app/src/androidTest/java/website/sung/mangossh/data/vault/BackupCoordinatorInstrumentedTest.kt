package website.sung.mangossh.data.vault

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import website.sung.mangossh.data.sync.BackupRemoteTransport
import website.sung.mangossh.data.sync.RemoteBackup
import java.io.File
import java.security.KeyStore
import java.util.UUID

/** Exercises the confirmation protocol using real local encryption and a deterministic remote. */
class BackupCoordinatorInstrumentedTest {
    private class Remote : BackupRemoteTransport {
        var head: RemoteBackup? = null
        var old: RemoteBackup? = null
        var archiveFails = false
        var cleanupFails = false
        var onListForCleanup: () -> Unit = {}
        val listedAtWrite = mutableListOf<Int>()
        val prunedAtWrite = mutableListOf<Int>()
        var timeoutAfterWrite = false
        var failBeforeWrite = false
        var writes = 0
        var archives = 0
        var protectedId: String? = null
        var reads = 0
        var probes = 0
        override fun download(config: WebDavConfig): RemoteBackup? {
            reads++
            return head?.let { RemoteBackup(it.bytes.copyOf(), it.etag) }
        }
        override fun history(config: WebDavConfig) = emptyList<BackupHistoryEntry>()
        override fun readHistory(config: WebDavConfig, id: String) = requireNotNull(old).let { RemoteBackup(it.bytes.copyOf(), it.etag) }
        override fun archive(config: WebDavConfig, backup: RemoteBackup): String {
            if (archiveFails) throw BackupException(BackupFailure.STORAGE)
            archives++
            return "archive-$archives"
        }
        override fun publish(config: WebDavConfig, bytes: ByteArray, etag: String?) {
            if (failBeforeWrite) throw java.net.SocketTimeoutException()
            if (etag != head?.etag) throw BackupException(BackupFailure.CHANGED)
            writes++
            head = RemoteBackup(bytes.copyOf(), "\"$writes\"")
            if (timeoutAfterWrite) throw java.net.SocketTimeoutException()
        }
        override fun verifyConditionalWrites(config: WebDavConfig) { probes++ }
        override fun preparePrune(config: WebDavConfig, protectedId: String?): () -> Unit {
            listedAtWrite += writes
            onListForCleanup()
            return {
                prunedAtWrite += writes
                this.protectedId = protectedId
                if (cleanupFails) throw BackupException(BackupFailure.PARTIAL)
            }
        }
    }

    private class Authorization : BackupReauthentication {
        var hold = false
        var epoch = 0L
        var now = 0L
        var approved: (() -> Unit)? = null
        var cancelled: (() -> Unit)? = null

        override fun request(onCancelled: () -> Unit, onApproved: () -> Unit): () -> Unit {
            if (!hold) onApproved()
            else { approved = onApproved; cancelled = onCancelled }
            return onCancelled
        }
    }

    private class Fixture(
        val context: Context,
        val repository: VaultRepository,
        val local: BackupLocalStore,
        val remote: Remote,
        val coordinator: BackupCoordinator,
        val authorization: Authorization,
    ) {
        suspend fun idle() {
            withTimeout(15_000) { coordinator.state.first { !it.authorizing && it.phase == BackupPhase.IDLE } }
        }
        fun assertRemembered(target: String, expected: String) {
            val actual = requireNotNull(local.password(target))
            val wanted = expected.toCharArray()
            try { assertTrue(actual.contentEquals(wanted)) } finally {
                actual.fill('\u0000')
                wanted.fill('\u0000')
            }
        }
        val state get() = coordinator.state.value
        val password = UUID.randomUUID().toString()
    }

    private fun isolated(
        openExport: ((Uri) -> java.io.OutputStream?)? = null,
        block: suspend Fixture.() -> Unit,
    ) = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "coordinator-test-${UUID.randomUUID()}").apply { mkdirs() }
        val namespace = "coordinator-test-${UUID.randomUUID()}"
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(directory, "files").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(directory, "private").apply { mkdirs() }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val local = BackupLocalStore(context, namespace)
        val remote = Remote()
        val repository = VaultRepository(context, AndroidKeystoreVault(context, "$namespace.vault.v1"))
        repository.open()
        repository.changeWebDavConfig(repository.backupSnapshot().first,
            WebDavConfig("https://${UUID.randomUUID()}.invalid", UUID.randomUUID().toString(), UUID.randomUUID().toString())) { true }
        val authorization = Authorization()
        val coordinator = BackupCoordinator(context, repository, scope, { true }, { authorization.epoch }, authorization,
            { "test" }, remote, { local }, { authorization.now },
            openExport ?: { context.contentResolver.openOutputStream(it, "wt") })
        try { Fixture(context, repository, local, remote, coordinator, authorization).block() } finally {
            coordinator.cancel()
            scope.coroutineContext[Job]!!.cancelAndJoin()
            directory.deleteRecursively()
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            listOf("history", "passwords", "revisions", "vault").forEach { store.deleteEntry("$namespace.$it.v1") }
        }
    }

    @Test fun cancellingOrExpiringAnOverwriteKeepsThePasswordForTheCurrentHead() = isolated {
        val target = BackupLocalStore.target(repository.snapshot.value.webDavConfig)
        val original = PortableVaultCodec.encrypt(VaultSnapshot(), password.toCharArray())
        remote.head = RemoteBackup(original, "\"original\"")
        local.remember(target, password.toCharArray())
        val replacement = UUID.randomUUID().toString()
        coordinator.upload(replacement, true); idle()
        assertTrue(state.remoteConflict)
        assertRemembered(target, password)
        coordinator.cancel()
        assertRemembered(target, password)
        coordinator.download(null, false); idle()
        assertNotNull(state.preview)
        coordinator.cancel()

        coordinator.upload(replacement, true); idle()
        authorization.now += 5 * 60_000L
        coordinator.confirmUpload(requireNotNull(state.remoteConflictId)); idle()
        assertEquals(BackupFailure.LOCKED, state.failure)
        assertFalse(state.remoteConflict)
        assertRemembered(target, password)
        assertEquals(0, remote.writes)
        assertTrue(original.contentEquals(remote.head!!.bytes))
    }

    @Test fun failedArchiveOrUnverifiedWritePreservesPasswordUntilSuccessfulReadBack() = isolated {
        val target = BackupLocalStore.target(repository.snapshot.value.webDavConfig)
        val original = PortableVaultCodec.encrypt(VaultSnapshot(), password.toCharArray())
        remote.head = RemoteBackup(original, "\"original\"")
        local.revision(target, BackupLocalStore.digest(original))
        local.remember(target, password.toCharArray())
        val replacement = UUID.randomUUID().toString()
        remote.archiveFails = true
        coordinator.upload(replacement, true); idle()
        assertEquals(BackupFailure.STORAGE, state.failure)
        assertRemembered(target, password)

        remote.archiveFails = false
        remote.failBeforeWrite = true
        coordinator.upload(replacement, true); idle()
        assertEquals(BackupFailure.NETWORK, state.failure)
        assertEquals(0, remote.writes)
        assertEquals(listOf(0), remote.listedAtWrite)
        assertTrue(remote.prunedAtWrite.isEmpty())
        assertRemembered(target, password)

        remote.failBeforeWrite = false
        remote.timeoutAfterWrite = true
        coordinator.upload(replacement, true); idle()
        assertTrue(state.completed)
        assertNull(state.failure)
        assertEquals("archive-2", remote.protectedId)
        assertEquals(listOf(0, 0), remote.listedAtWrite)
        assertEquals(listOf(1), remote.prunedAtWrite)
        assertRemembered(target, replacement)
        coordinator.download(null, false); idle()
        assertNotNull(state.preview)
    }

    @Test fun cancelledAndExpiredPickersKeepTheExistingManualPassword() = isolated {
        val replacement = UUID.randomUUID().toString()
        local.remember("manual", password.toCharArray())
        coordinator.prepareExport(replacement, true, false); idle()
        assertTrue(state.exportReady)
        assertRemembered("manual", password)
        coordinator.writeExport(null)
        assertFalse(state.exportReady)
        assertRemembered("manual", password)

        coordinator.prepareExport(replacement, true, false); idle()
        authorization.now += 5 * 60_000L
        val file = File(context.filesDir, "expired.mssh")
        coordinator.writeExport(Uri.fromFile(file)); idle()
        assertFalse(file.exists())
        assertEquals(BackupFailure.LOCKED, state.failure)
        assertRemembered("manual", password)
    }

    @Test fun recreatedPageRefreshCannotConsumeThePickerResultOrClearItsCompletion() = isolated {
        val output = File(context.filesDir, "selected.mssh")
        coordinator.prepareExport(password, true, false); idle()
        val pending = state
        assertTrue(pending.exportReady)
        coordinator.refreshPasswords()
        assertSame(pending, state)
        coordinator.writeExport(Uri.fromFile(output)); idle()
        assertTrue(state.completed)
        assertFalse(state.exportReady)
        assertRemembered("manual", password)
        assertNull(PortableVaultCodec.decrypt(output.readBytes(), password.toCharArray()).webDavConfig)
        coordinator.refreshPasswords(); idle()
        assertTrue(state.completed)
    }

    @Test fun failedCloseRetainsPasswordAndSuccessfulCloseReplacesIt() {
        var failClose = true
        val stream = object : java.io.ByteArrayOutputStream() {
            override fun close() {
                if (failClose) throw java.io.IOException()
                super.close()
            }
        }
        isolated(openExport = { stream }) {
            val replacement = UUID.randomUUID().toString()
            local.remember("manual", password.toCharArray())
            coordinator.prepareExport(replacement, true, false); idle()
            coordinator.writeExport(Uri.EMPTY); idle()
            assertTrue(stream.size() > 0)
            assertEquals(BackupFailure.STORAGE, state.failure)
            assertFalse(state.completed)
            assertRemembered("manual", password)

            stream.reset()
            failClose = false
            coordinator.prepareExport(replacement, true, false); idle()
            coordinator.writeExport(Uri.EMPTY); idle()
            assertTrue(state.completed)
            assertNull(state.failure)
            assertRemembered("manual", replacement)
            assertNull(PortableVaultCodec.decrypt(stream.toByteArray(), replacement.toCharArray()).webDavConfig)
        }
    }

    @Test fun failedPasswordStorageReportsPartialSuccessAndStillRecordsThePublishedRevision() = isolated {
        val target = BackupLocalStore.target(repository.snapshot.value.webDavConfig)
        val passwords = File(context.noBackupFilesDir, "backup-state/passwords")
        passwords.parentFile!!.mkdirs()
        assertTrue(passwords.createNewFile())
        coordinator.upload(password, true); idle()
        assertTrue(state.completed)
        assertTrue(state.passwordNotSaved)
        assertEquals(BackupFailure.PARTIAL, state.failure)
        assertFalse(local.hasPassword(target))
        assertEquals(BackupLocalStore.digest(remote.head!!.bytes), local.revision(target))
        coordinator.download(password, false); idle()
        assertNotNull(state.preview)
        assertFalse(state.passwordNotSaved)
    }

    @Test fun uncommittedPasswordFileCannotReportSuccessEvenIfTheStagingFileWasWritable() = isolated {
        val target = BackupLocalStore.target(repository.snapshot.value.webDavConfig)
        // AtomicFile may create the adjacent .new file but cannot replace a non-empty directory.
        val destination = File(context.noBackupFilesDir, "backup-state/passwords/$target")
        assertTrue(destination.mkdirs())
        assertTrue(File(destination, "occupied").createNewFile())
        coordinator.upload(password, true); idle()
        assertTrue(state.completed)
        assertFalse(state.rememberedRemote)
        assertTrue(state.passwordNotSaved)
        assertEquals(BackupFailure.PARTIAL, state.failure)
        assertEquals(BackupLocalStore.digest(remote.head!!.bytes), local.revision(target))
        coordinator.refreshPasswords(); idle()
        assertTrue(state.passwordNotSaved)
        assertEquals(BackupFailure.PARTIAL, state.failure)
    }

    @Test fun missingStagedPasswordCannotBeMistakenForTheAlreadySavedPassword() = isolated {
        local.remember("manual", password.toCharArray())
        val staged = File(context.noBackupFilesDir, "backup-state/passwords/manual.new")
        val candidate = local.preparePassword("manual", UUID.randomUUID().toString().toCharArray())
        try {
            local.remember(candidate) {
                org.junit.Assume.assumeTrue("Requires AtomicFile staging with .new", staged.isFile)
                assertTrue(staged.delete())
                true
            }
            fail("A failed rename must not acknowledge the old ciphertext as the new one")
        } catch (failure: BackupException) {
            assertEquals(BackupFailure.STORAGE, failure.reason)
        } finally {
            candidate.clear()
        }
        assertRemembered("manual", password)
    }

    @Test fun revokedPasswordWriteLeavesThePriorAtomicFileIntact() = isolated {
        local.remember("manual", password.toCharArray())
        val candidate = local.preparePassword("manual", UUID.randomUUID().toString().toCharArray())
        try {
            val failure = runCatching { local.remember(candidate) { false } }.exceptionOrNull()
            assertEquals(BackupFailure.LOCKED, (failure as? BackupException)?.reason)
            assertRemembered("manual", password)
        } finally { candidate.clear() }
    }

    @Test fun unknownRemoteRequiresConfirmationAndArchiveFailurePreservesHead() = isolated {
        val original = PortableVaultCodec.encrypt(VaultSnapshot(), password.toCharArray())
        remote.head = RemoteBackup(original, "\"original\"")
        coordinator.upload(password, false); idle()
        assertTrue(state.remoteConflict)
        assertEquals(0, remote.writes)
        remote.archiveFails = true
        coordinator.confirmUpload(requireNotNull(state.remoteConflictId)); idle()
        assertEquals(0, remote.writes)
        assertArrayEquals(original, remote.head!!.bytes)
        assertEquals(BackupFailure.STORAGE, state.failure)
    }

    @Test fun changedRemoteValidatorIsNotOverwrittenEvenWhenTheCiphertextMatches() = isolated {
        val original = PortableVaultCodec.encrypt(VaultSnapshot(), password.toCharArray())
        remote.head = RemoteBackup(original, "\"a\"")
        coordinator.upload(password, false); idle()
        remote.head = RemoteBackup(original, "\"b\"")
        coordinator.confirmUpload(requireNotNull(state.remoteConflictId)); idle()
        assertEquals(BackupFailure.CHANGED, state.failure)
        assertEquals(0, remote.writes)
        assertEquals(0, remote.archives)
    }

    @Test fun listingFailureStillPublishesAndRemembersButReportsIncompleteCleanup() = isolated {
        remote.onListForCleanup = { throw website.sung.mangossh.data.sync.WebDavTransportException() }
        coordinator.upload(password, true); idle()
        assertEquals(listOf(0), remote.listedAtWrite)
        assertEquals(1, remote.writes)
        assertTrue(remote.prunedAtWrite.isEmpty())
        assertTrue(state.completed)
        assertEquals(BackupFailure.PARTIAL, state.failure)
        val target = BackupLocalStore.target(repository.snapshot.value.webDavConfig)
        assertRemembered(target, password)
        assertEquals(BackupLocalStore.digest(remote.head!!.bytes), local.revision(target))
    }

    @Test fun approvalExpiryDuringListingPreventsBothPublishAndCleanup() = isolated {
        remote.onListForCleanup = { authorization.now += 5 * 60_000L }
        coordinator.upload(password, true); idle()
        assertEquals(BackupFailure.LOCKED, state.failure)
        assertEquals(0, remote.writes)
        assertTrue(remote.prunedAtWrite.isEmpty())
        assertFalse(state.rememberedRemote)
    }

    @Test fun acceptedTimedOutWriteIsVerifiedAndCleanupFailureIsPartialSuccess() = isolated {
        remote.timeoutAfterWrite = true
        remote.cleanupFails = true
        coordinator.upload(password, false); idle()
        assertTrue(state.completed)
        assertEquals(BackupFailure.PARTIAL, state.failure)
        assertEquals(1, remote.writes)
        assertEquals(BackupLocalStore.digest(remote.head!!.bytes), local.revision(BackupLocalStore.target(repository.snapshot.value.webDavConfig)))
    }

    @Test fun oldHistoryPasswordDoesNotReplaceSavedCurrentPassword() = isolated {
        val target = BackupLocalStore.target(repository.snapshot.value.webDavConfig)
        val current = UUID.randomUUID().toString().toCharArray()
        local.remember(target, current)
        remote.old = RemoteBackup(PortableVaultCodec.encrypt(VaultSnapshot(), password.toCharArray()), null)
        coordinator.restore(BackupHistoryEntry(UUID.randomUUID().toString(), 0, true), password); idle()
        assertNotNull(state.preview)
        assertArrayEquals(current, local.password(target))
        assertNull(local.revision(target))
        current.fill('\u0000')
    }

    @Test fun fileExportOnlySucceedsAfterWritingAndDefaultOmitsWebDavCredentials() = isolated {
        coordinator.prepareExport(password, false, false); idle()
        assertTrue(state.exportReady)
        assertFalse(state.completed)
        val file = File(context.filesDir, "backup-test.mssh")
        coordinator.writeExport(Uri.fromFile(file)); idle()
        assertTrue(state.completed)
        assertFalse(state.exportReady)
        assertNull(PortableVaultCodec.decrypt(file.readBytes(), password.toCharArray()).webDavConfig)
        coordinator.prepareExport(password, false, false); idle()
        coordinator.writeExport(Uri.fromFile(context.filesDir)); idle()
        assertEquals(BackupFailure.STORAGE, state.failure)
        assertFalse(state.completed)
        assertFalse(state.exportReady)
    }

    @Test fun staleImportRefreshesPreviewAndCancellationCreatesNoCheckpoint() = isolated {
        val file = File(context.filesDir, "backup-test.mssh").apply { writeBytes(PortableVaultCodec.encrypt(VaultSnapshot(), password.toCharArray())) }
        coordinator.importFile(Uri.fromFile(file), password, false); idle()
        val oldPreview = state.preview!!
        repository.upsertSnippet(CommandSnippet("new", "new", ""))
        coordinator.commit(ImportDecision(operationId = oldPreview.operationId)); idle()
        assertNotEquals(oldPreview.operationId, state.preview!!.operationId)
        assertEquals(BackupFailure.CHANGED, state.failure)
        assertTrue(local.list().isEmpty())
        val refreshed = state.preview!!.operationId
        coordinator.commit(ImportDecision(operationId = oldPreview.operationId)); idle()
        assertEquals(refreshed, state.preview!!.operationId)
        assertTrue(local.list().isEmpty())
        coordinator.cancel()
        assertNull(state.preview)
        assertTrue(local.list().isEmpty())
    }

    @Test fun missingWebDavTargetCannotExposeOrForgetManualPassword() = isolated {
        repository.changeWebDavConfig(repository.backupSnapshot().first, null) { true }
        local.remember("manual", password.toCharArray())
        coordinator.refreshPasswords(); idle()
        assertTrue(state.rememberedManual)
        assertFalse(state.rememberedRemote)
        coordinator.forget(true); idle()
        assertEquals(BackupFailure.INVALID, state.failure)
        assertTrue(local.hasPassword("manual"))
    }

    @Test fun eachWebDavEditWaitsForItsOwnDecisionAndPersistence() = isolated {
        val original = requireNotNull(repository.snapshot.value.webDavConfig)
        val edited = original.copy(remoteFileName = "reviewed.mssh")
        authorization.hold = true
        val first = coordinator.changeWebDavConfig(edited)
        assertFalse(first.isCompleted)
        assertEquals(BackupFailure.BUSY, coordinator.changeWebDavConfig(null).await())
        val lateApproval = requireNotNull(authorization.approved)
        requireNotNull(authorization.cancelled)()
        assertEquals(BackupFailure.CANCELLED, first.await())

        val changed = coordinator.changeWebDavConfig(edited)
        lateApproval()
        assertFalse(changed.isCompleted)
        repository.upsertSnippet(CommandSnippet("revision", "revision", ""))
        requireNotNull(authorization.approved)()
        assertEquals(BackupFailure.CHANGED, withTimeout(10_000) { changed.await() })
        assertTrue(repository.snapshot.value.webDavConfig == original)

        val retry = coordinator.changeWebDavConfig(edited)
        assertFalse(retry.isCompleted)
        requireNotNull(authorization.approved)()
        assertNull(withTimeout(10_000) { retry.await() })
        assertTrue(repository.snapshot.value.webDavConfig == edited)
        assertTrue(state.completed)
    }

    @Test fun failedVaultWriteIsReportedToTheEditingRequestAndCanBeRetried() = isolated {
        val original = requireNotNull(repository.snapshot.value.webDavConfig)
        val storage = context.filesDir
        val saved = File(storage.parentFile, "saved-test-files")
        assertTrue(storage.renameTo(saved))
        assertTrue(storage.createNewFile())
        try {
            val result = coordinator.changeWebDavConfig(null)
            assertEquals(BackupFailure.STORAGE, withTimeout(10_000) { result.await() })
            assertTrue(repository.snapshot.value.webDavConfig == original)
        } finally {
            assertTrue(storage.delete())
            assertTrue(saved.renameTo(storage))
        }
        assertNull(withTimeout(10_000) { coordinator.changeWebDavConfig(null).await() })
        assertNull(repository.snapshot.value.webDavConfig)
    }

    @Test fun profileImportRejectsRevokedOrDuplicateSubmissions() = isolated {
        val profile = website.sung.mangossh.domain.ConnectionProfile(
            label = UUID.randomUUID().toString(), hostname = "${UUID.randomUUID()}.invalid", username = UUID.randomUUID().toString(),
        )
        assertEquals(VaultMutationResult.Invalid, repository.importProfiles(listOf(profile)) { false })
        assertTrue(repository.snapshot.value.profiles.isEmpty())
        assertEquals(VaultMutationResult.Success, repository.importProfiles(listOf(profile)))
        assertEquals(VaultMutationResult.Invalid, repository.importProfiles(listOf(profile)))
        assertEquals(1, repository.snapshot.value.profiles.size)
    }

    @Test fun webDavPasswordEditsUseOnlyTheApprovedAccount() = isolated {
        val saved = requireNotNull(repository.snapshot.value.webDavConfig)
        suspend fun edit(draft: WebDavConfig, keep: Boolean): WebDavConfig {
            coordinator.changeWebDavConfig(draft, keepMatchingPassword = keep)
            val settled = withTimeout(10_000) { coordinator.state.first { !it.authorizing && it.phase == BackupPhase.IDLE } }
            assertNull(settled.failure)
            assertTrue(settled.completed)
            val stored = requireNotNull(repository.snapshot.value.webDavConfig)
            assertTrue("The approved destination should be persisted before returning to idle",
                stored.endpoint == draft.endpoint && stored.remoteFileName == draft.remoteFileName && stored.username == draft.username)
            return stored
        }
        val moved = saved.copy(endpoint = saved.endpoint + ":443/archive", remoteFileName = "moved.mssh", password = "")
        assertTrue(edit(moved, keep = true).password == saved.password)
        assertTrue(edit(moved.copy(remoteFileName = "cleared.mssh"), keep = false).password.isEmpty())
        val newPassword = UUID.randomUUID().toString()
        assertTrue(edit(moved.copy(remoteFileName = "replaced.mssh", password = newPassword), keep = false).password == newPassword)
        assertTrue(edit(moved.copy(username = UUID.randomUUID().toString()), keep = true).password.isEmpty())
        edit(saved, keep = false)
        assertTrue(edit(moved.copy(endpoint = "https://${UUID.randomUUID()}.invalid"), keep = true).password.isEmpty())
    }

    @Test fun uploadDoesNotReadRememberOrPublishUntilApprovedAndCannotReplay() = isolated {
        val target = BackupLocalStore.target(repository.snapshot.value.webDavConfig)
        authorization.hold = true
        coordinator.upload(password, true)
        val approve = requireNotNull(authorization.approved)
        assertEquals(0, remote.reads)
        assertFalse(local.hasPassword(target))
        approve(); idle()
        assertEquals(1, remote.writes)
        assertTrue(local.hasPassword(target))
        approve(); idle()
        assertEquals(1, remote.writes)
    }

    @Test fun cancelledOrExpiredApprovalCannotChangeDestination() = isolated {
        val original = repository.snapshot.value.webDavConfig
        authorization.hold = true
        coordinator.changeWebDavConfig(null)
        val old = requireNotNull(authorization.approved)
        coordinator.cancel()
        old(); idle()
        assertEquals(original, repository.snapshot.value.webDavConfig)

        coordinator.changeWebDavConfig(null)
        authorization.now += 5 * 60_000L
        requireNotNull(authorization.approved)(); idle()
        assertEquals(BackupFailure.LOCKED, state.failure)
        assertEquals(original, repository.snapshot.value.webDavConfig)
    }

    @Test fun unlockEpochChangeRejectsUploadEvenWhenCurrentlyUnlocked() = isolated {
        authorization.hold = true
        coordinator.upload(password, false)
        authorization.epoch++
        requireNotNull(authorization.approved)(); idle()
        assertEquals(BackupFailure.LOCKED, state.failure)
        assertEquals(0, remote.reads)
        assertEquals(0, remote.probes)
    }

    @Test fun changedVaultInvalidatesApprovedOverwriteAndDiscardsConflict() = isolated {
        remote.head = RemoteBackup(PortableVaultCodec.encrypt(VaultSnapshot(), password.toCharArray()), "\"initial\"")
        coordinator.upload(password, false); idle()
        val conflict = requireNotNull(state.remoteConflictId)
        authorization.hold = true
        coordinator.confirmUpload(conflict)
        repository.upsertSnippet(CommandSnippet("revision", "revision", ""))
        requireNotNull(authorization.approved)(); idle()
        assertEquals(BackupFailure.CHANGED, state.failure)
        assertFalse(state.remoteConflict)
        assertEquals(0, remote.probes)
        assertEquals(0, remote.writes)
    }

    @Test fun restoringDestinationRequiresApprovalBeforeCheckpointOrVaultMutation() = isolated {
        val original = requireNotNull(repository.snapshot.value.webDavConfig)
        val incoming = original.copy(endpoint = "https://${UUID.randomUUID()}.invalid")
        val file = File(context.filesDir, "backup-test.mssh").apply {
            writeBytes(PortableVaultCodec.encrypt(VaultSnapshot(webDavConfig = incoming), password.toCharArray()))
        }
        coordinator.importFile(Uri.fromFile(file), password, false); idle()
        authorization.hold = true
        coordinator.commit(ImportDecision(restoreWebDav = true, operationId = requireNotNull(state.preview).operationId))
        assertTrue(local.list().isEmpty())
        assertEquals(original, repository.snapshot.value.webDavConfig)
        requireNotNull(authorization.approved)(); idle()
        assertEquals(incoming, repository.snapshot.value.webDavConfig)
    }
}
