package website.sung.mangossh.session

import android.content.*
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.core.os.BundleCompat
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import website.sung.mangossh.session.ssh.SshConnection
import website.sung.mangossh.session.ssh.SshCredentials
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Deterministic SAF provider exposes only a UUID-named cache directory owned by this test. */
@SdkSuppress(minSdkVersion = 29)
@android.annotation.TargetApi(29)
class TransferSafetyInstrumentedTest {
    private class ProviderGate {
        private val entered = CountDownLatch(1)
        private val release = CountDownLatch(1)

        fun block() {
            entered.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (true) {
                try {
                    check(release.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS))
                    return
                } catch (_: InterruptedException) {
                    // Emulate a provider that does not stop an in-flight write or query.
                }
            }
        }

        suspend fun awaitEntry() = withContext(Dispatchers.IO) { check(entered.await(5, TimeUnit.SECONDS)) }

        fun open() { release.countDown() }
    }

    private class Documents(val root: File) : ContentProvider() {
        var reverse = false
        var corruptReadback = false
        var committed = false
        var rejectWrites = false
        var blockReads = false
        var reportedSize: Long? = null
        var unknownSizes = false
        var stallReadContent = false
        var renameCreatedDirectories = false
        var renameExistingFiles = false
        var opaqueDirectoryIds = false
        var largeTarget: File? = null
        var honorNameSelection = false
        var ambiguousName: String? = null
        var loadingChildren = false
        @Volatile var afterList: ((File, String?) -> Unit)? = null
        @Volatile var beforeCreateFile: (() -> Unit)? = null
        @Volatile var afterDelete: (() -> Unit)? = null
        private val directoryIds = mutableMapOf<File, String>()
        val stalledWriters = java.util.concurrent.CopyOnWriteArrayList<ParcelFileDescriptor>()
        val openedRead = java.util.concurrent.CountDownLatch(1)
        val allowRead = java.util.concurrent.CountDownLatch(1)
        val modes = java.util.concurrent.CopyOnWriteArrayList<String>()
        val tree: Uri = Uri.parse("content://mangossh.test.documents/tree/root")
        fun uri(name: String) = DocumentsContract.buildDocumentUriUsingTree(tree, documentId(File(root, name)))
        private fun documentId(file: File): String = when {
            file == root -> "root"
            opaqueDirectoryIds && file.isDirectory -> directoryIds.getOrPut(file) { UUID.randomUUID().toString() }
            else -> "root/" + file.relativeTo(root).invariantSeparatorsPath
        }
        private fun file(uri: Uri): File {
            val id = DocumentsContract.getDocumentId(uri)
            val result = directoryIds.entries.firstOrNull { it.value == id }?.key
                ?: if (id == "root") root else File(root, id.removePrefix("root/"))
            require(result.canonicalFile == root.canonicalFile || result.canonicalPath.startsWith(root.canonicalPath + File.separator))
            return result
        }
        override fun onCreate() = true
        override fun getType(uri: Uri) = if (file(uri).isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else "application/octet-stream"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): android.database.Cursor {
            val parent = file(uri)
            val listing = uri.lastPathSegment == "children"
            val selected = args?.singleOrNull()
            val entries = if (listing) parent.listFiles()!!.sortedBy { it.name }.let { if (reverse) it.reversed() else it } else listOf(parent)
            val columns = requireNotNull(projection)
            return MatrixCursor(columns).apply {
                if (listing && loadingChildren) extras = android.os.Bundle().apply {
                    putBoolean(DocumentsContract.EXTRA_LOADING, true)
                }
                if (listing && selected != null && selected == ambiguousName) {
                    addRow(columns.map { column -> when (column) {
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID -> "root/another-document"
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME -> selected
                        else -> null
                    } }.toTypedArray<Any?>())
                }
                if (listing && parent == largeTarget && (!honorNameSelection || selected == null)) {
                    repeat(MAX_TRANSFER_TREE_ENTRIES + 20) { index ->
                        val name = "synthetic-$index"
                        addRow(columns.map { column -> when (column) {
                            DocumentsContract.Document.COLUMN_DOCUMENT_ID -> "root/$name"
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME -> name
                            DocumentsContract.Document.COLUMN_MIME_TYPE -> "application/octet-stream"
                            else -> null
                        } }.toTypedArray<Any?>())
                    }
                }
                entries.filter { it.exists() && (!honorNameSelection || selected == null || it.name == selected) }
                    .forEach { entry -> addRow(columns.map { column -> when (column) {
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID -> documentId(entry)
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME -> entry.name
                    DocumentsContract.Document.COLUMN_MIME_TYPE -> if (entry.isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else "application/octet-stream"
                    DocumentsContract.Document.COLUMN_SIZE -> if (unknownSizes) null else reportedSize ?: entry.length()
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED -> entry.lastModified()
                    else -> null
                } }.toTypedArray<Any?>()) }
                if (listing) afterList?.invoke(parent, selected)
            }
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            modes += mode
            if (rejectWrites && mode != "r") throw java.io.FileNotFoundException("Synthetic write-mode rejection")
            if (mode == "wt") committed = true
            if (mode == "r" && blockReads) { openedRead.countDown(); check(allowRead.await(10, java.util.concurrent.TimeUnit.SECONDS)) }
            if (mode == "r" && stallReadContent) {
                val pipe = ParcelFileDescriptor.createPipe()
                stalledWriters += pipe[1]
                openedRead.countDown()
                return pipe[0]
            }
            if (mode == "r" && committed && corruptReadback) file(uri).writeText("corrupt readback")
            // Deliberately emulate a provider whose plain "w" does not truncate.
            val flags = when (mode) {
                "r" -> ParcelFileDescriptor.MODE_READ_ONLY
                "wt" -> ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE
                "wa" -> ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_APPEND
                else -> ParcelFileDescriptor.MODE_WRITE_ONLY
            }
            return ParcelFileDescriptor.open(file(uri), flags)
        }
        override fun call(method: String, arg: String?, extras: android.os.Bundle?): android.os.Bundle? {
            val document = extras?.let { BundleCompat.getParcelable(it, "uri", Uri::class.java) } ?: return super.call(method, arg, extras)
            return when (method) {
                "android:createDocument" -> {
                    val parent = file(document)
                    val name = requireNotNull(extras.getString(DocumentsContract.Document.COLUMN_DISPLAY_NAME))
                    val directory = extras.getString(DocumentsContract.Document.COLUMN_MIME_TYPE) == DocumentsContract.Document.MIME_TYPE_DIR
                    if (!directory) beforeCreateFile?.invoke()
                    val original = File(parent, name)
                    val created = when {
                        directory && renameCreatedDirectories -> File(parent, "$name-provider")
                        !directory && renameExistingFiles && original.exists() -> File(parent, "$name-provider")
                        else -> original
                    }
                    check(!created.exists())
                    if (directory) check(created.mkdir()) else check(created.createNewFile())
                    android.os.Bundle().apply { putParcelable("uri", uri(created.relativeTo(root).invariantSeparatorsPath)) }
                }
                "android:deleteDocument" -> {
                    check(file(document).delete())
                    afterDelete?.invoke()
                    android.os.Bundle()
                }
                else -> super.call(method, arg, extras)
            }
        }
        override fun insert(uri: Uri, values: ContentValues?): Uri? = error("Unexpected insert")
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = error("Unexpected delete")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = error("Unexpected update")
    }

    private lateinit var testContext: Context
    private lateinit var testScope: CoroutineScope

    private fun fixture(
        idleMillis: Long = 30_000L,
        maxUploadBytes: Long = MAX_UPLOAD_BYTES,
        block: suspend (SshConnection, Documents, FileTransferManager) -> Unit,
    ) = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val port = args.getString("fixturePort")?.toIntOrNull()
        if (args.getString("requireFixtures") == "true") assertNotNull("Required SSH fixture port", port)
        assumeTrue(port != null)
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "transfer-test-${UUID.randomUUID()}").apply { mkdirs() }
        val staging = File(base.cacheDir, "staging-test-${UUID.randomUUID()}").apply { mkdirs() }
        val provider = Documents(root).apply { attachInfo(base, ProviderInfo().apply { authority = "mangossh.test.documents" }) }
        val resolver = ContentResolver.wrap(provider)
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getContentResolver() = resolver
            override fun getCacheDir() = staging
        }
        val connection = SshConnection(args.getString("fixtureHost") ?: "127.0.0.1", port!!)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            connection.connect(10_000) { _, _ -> true }
            assertTrue(connection.authenticate("fixture", object : SshCredentials {}))
            val manager = FileTransferManager(context, scope, RemoteFileClient(), { connection }, {},
                idleMillis = idleMillis, maxUploadBytes = maxUploadBytes)
            testContext = context
            testScope = scope
            withTimeout(20_000) { block(connection, provider, manager) }
        } finally {
            provider.blockReads = false
            provider.allowRead.countDown()
            provider.stalledWriters.forEach { it.close() }
            scope.coroutineContext[Job]!!.cancelAndJoin()
            connection.close()
            root.deleteRecursively()
            staging.deleteRecursively()
        }
    }

    @Test fun createdDocumentHasNoOverwriteConflict() = createdDocumentDownload(false)
    @Test fun createdDocumentWithUnknownSizeIsCheckedByContent() = createdDocumentDownload(true)

    @Test fun rejectedTargetOpenKeepsTheOriginalAndOffersALocationError() = fixture { connection, provider, manager ->
        val name = UUID.randomUUID().toString()
        BlockingOperation().use { RemoteFileClient().upload(connection, "new".byteInputStream(), "/", name, 0, 3, 1024, it) { _, _ -> } }
        val target = File(provider.root, "target").apply { writeText("original") }
        provider.rejectWrites = true
        manager.downloadFile("fixture", "/$name", provider.uri("target"))
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.DIRECT_OVERWRITE))
        val state = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.FAILED, state.phase)
        assertEquals(RemoteFileMessage.LocalDocumentWriteFailure, state.detail)
        assertTrue(state.canRetry)
        assertFalse(state.canResume)
        assertEquals("original", target.readText())
        assertEquals(listOf("wt"), provider.modes.filter { it != "r" })
    }

    @Test fun missingCreatedDocumentFailsWithoutOpeningForWrite() = fixture { connection, provider, manager ->
        val name = UUID.randomUUID().toString()
        BlockingOperation().use { RemoteFileClient().upload(connection, "new".byteInputStream(), "/", name, 0, 3, 1024, it) { _, _ -> } }
        manager.downloadCreatedDocument("fixture", "/$name", provider.uri("missing"))
        assertEquals(ScpTransferPhase.FAILED, manager.transfers.first { it.single().isFinished }.single().phase)
        assertTrue(manager.conflicts.value.isEmpty())
        assertFalse(provider.committed)
    }

    private fun createdDocumentDownload(unknownSize: Boolean) = fixture { connection, provider, manager ->
        val name = UUID.randomUUID().toString()
        BlockingOperation().use { RemoteFileClient().upload(connection, "new".byteInputStream(), "/", name, 0, 3, 1024, it) { _, _ -> } }
        val target = File(provider.root, "target").apply { createNewFile() }
        provider.unknownSizes = unknownSize
        manager.downloadCreatedDocument("fixture", "/$name", provider.uri("target"))
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        assertFalse(preview.targetExists)
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.REPLACE))
        assertEquals(ScpTransferPhase.COMPLETED, manager.transfers.first { it.single().isFinished }.single().phase)
        assertEquals("new", target.readText())
    }

    @Test fun existingEmptyDocumentStillRequiresOverwriteApproval() = fixture { connection, provider, manager ->
        val name = UUID.randomUUID().toString()
        BlockingOperation().use { RemoteFileClient().upload(connection, "new".byteInputStream(), "/", name, 0, 3, 1024, it) { _, _ -> } }
        val target = File(provider.root, "target").apply { createNewFile() }
        manager.downloadFile("fixture", "/$name", provider.uri("target"))
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        assertTrue(preview.targetExists)
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.SKIP))
        manager.transfers.first { it.single().isFinished }
        assertEquals(0L, target.length())
        assertFalse(provider.committed)
    }

    @Test fun createdDocumentWrittenBeforePreviewRequiresOverwriteApproval() = fixture { connection, provider, manager ->
        val name = UUID.randomUUID().toString()
        BlockingOperation().use { RemoteFileClient().upload(connection, "new".byteInputStream(), "/", name, 0, 3, 1024, it) { _, _ -> } }
        val target = File(provider.root, "target").apply { writeText("external") }
        provider.unknownSizes = true
        manager.downloadCreatedDocument("fixture", "/$name", provider.uri("target"))
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        assertTrue(preview.targetExists)
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.SKIP))
        manager.transfers.first { it.single().isFinished }
        assertEquals("external", target.readText())
    }

    @Test fun createdDocumentChangedDuringPreviewCannotBeOverwrittenEvenWithUnknownSize() = fixture { connection, provider, manager ->
        val name = UUID.randomUUID().toString()
        BlockingOperation().use { RemoteFileClient().upload(connection, "new".byteInputStream(), "/", name, 0, 3, 1024, it) { _, _ -> } }
        val target = File(provider.root, "target").apply { createNewFile() }
        val modified = target.lastModified()
        provider.unknownSizes = true
        manager.downloadCreatedDocument("fixture", "/$name", provider.uri("target"))
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        assertFalse(preview.targetExists)
        target.writeText("external")
        assertTrue(target.setLastModified(modified))
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.REPLACE))
        assertEquals(ScpTransferPhase.FAILED, manager.transfers.first { it.single().isFinished }.single().phase)
        assertEquals("external", target.readText())
        assertFalse(provider.committed)
    }

    @Test fun pausedInitialProbeDoesNotReuseIncompleteCreationIdentity() = fixture { connection, provider, manager ->
        val name = UUID.randomUUID().toString()
        BlockingOperation().use { RemoteFileClient().upload(connection, "new".byteInputStream(), "/", name, 0, 3, 1024, it) { _, _ -> } }
        File(provider.root, "target").createNewFile()
        provider.unknownSizes = true
        provider.blockReads = true
        manager.downloadCreatedDocument("fixture", "/$name", provider.uri("target"))
        withContext(Dispatchers.IO) { check(provider.openedRead.await(5, java.util.concurrent.TimeUnit.SECONDS)) }
        val id = manager.transfers.value.single().id
        manager.pause(id)
        provider.blockReads = false
        provider.allowRead.countDown()
        manager.transfers.first { it.single().phase == ScpTransferPhase.PAUSED }
        manager.resume(id)
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        assertTrue(preview.targetExists)
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.SKIP))
        manager.transfers.first { it.single().isFinished }
        assertFalse(provider.committed)
    }

    @Test fun cancellingCreatedDocumentPreviewDoesNotWriteThePlaceholder() = fixture { connection, provider, manager ->
        val name = UUID.randomUUID().toString()
        BlockingOperation().use { RemoteFileClient().upload(connection, "new".byteInputStream(), "/", name, 0, 3, 1024, it) { _, _ -> } }
        val target = File(provider.root, "target").apply { createNewFile() }
        manager.downloadCreatedDocument("fixture", "/$name", provider.uri("target"))
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.CANCEL))
        assertEquals(ScpTransferPhase.CANCELLED, manager.transfers.first { it.single().isFinished }.single().phase)
        assertTrue(target.exists())
        assertEquals(0L, target.length())
        assertFalse(provider.committed)
    }

    @Test fun retryAfterCancelRetainsOriginalCreatedDocumentIdentity() = fixture { connection, provider, manager ->
        val name = UUID.randomUUID().toString()
        BlockingOperation().use { RemoteFileClient().upload(connection, "new".byteInputStream(), "/", name, 0, 3, 1024, it) { _, _ -> } }
        val target = File(provider.root, "target").apply { createNewFile() }
        manager.downloadCreatedDocument("fixture", "/$name", provider.uri("target"))
        val first = manager.conflicts.first { it.isNotEmpty() }.single()
        assertFalse(first.targetExists)
        manager.resolveConflict(first.id, TransferConflictDecision(TransferConflictAction.CANCEL))
        val cancelled = manager.transfers.first { it.single().isFinished }.single()
        assertTrue(target.setLastModified(target.lastModified() + 60_000))
        manager.retry(cancelled.id)
        val repeated = manager.conflicts.first { it.any { question -> question.id != first.id } }.single()
        assertTrue(repeated.targetExists)
        manager.resolveConflict(repeated.id, TransferConflictDecision(TransferConflictAction.SKIP))
        manager.transfers.first { it.single().isFinished }
        assertFalse(provider.committed)
    }

    @Test fun saveAsCreatedDocumentPreservesExistingTarget() = fixture { connection, provider, manager ->
        val name = UUID.randomUUID().toString()
        BlockingOperation().use { RemoteFileClient().upload(connection, "new".byteInputStream(), "/", name, 0, 3, 1024, it) { _, _ -> } }
        val original = File(provider.root, "original").apply { writeText("original") }
        val alternate = File(provider.root, "alternate").apply { createNewFile() }
        manager.downloadFile("fixture", "/$name", provider.uri("original"))
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.SAVE_AS,
            localUri = provider.uri("alternate").toString(), localDocumentCreated = true))
        assertEquals(ScpTransferPhase.COMPLETED, manager.transfers.first { it.single().isFinished }.single().phase)
        assertEquals("original", original.readText())
        assertEquals("new", alternate.readText())
    }

    @Test fun shortDownloadExplicitlyTruncatesProviderTarget() = fixture { connection, provider, manager ->
        val name = UUID.randomUUID().toString()
        BlockingOperation().use { control ->
            RemoteFileClient().upload(connection, "new".byteInputStream(), "/", name, 0, 3, 1024, control) { _, _ -> }
        }
        val target = File(provider.root, "target").apply { writeText("old trailing content") }
        manager.downloadFile("fixture", "/$name", provider.uri("target"))
        val conflict = manager.conflicts.first { it.isNotEmpty() }.single()
        manager.resolveConflict(conflict.id, TransferConflictDecision(TransferConflictAction.DIRECT_OVERWRITE, verifySha256 = true))
        val state = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.COMPLETED, state.phase)
        assertEquals("new", target.readText())
        assertTrue("wt" in provider.modes)
        assertFalse("w" in provider.modes)
    }

    @Test fun cancellingWhileSourceOpenIsBlockedEndsTheTask() = fixture { connection, provider, manager ->
        val directory = "/" + UUID.randomUUID().toString()
        val files = RemoteFileClient()
        files.mkdirIfMissing(connection, directory)
        File(provider.root, "source").writeText("small upload")
        provider.blockReads = true
        manager.uploadFile("fixture", provider.uri("source"), "target", directory)
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.REPLACE))
        withContext(Dispatchers.IO) { check(provider.openedRead.await(5, java.util.concurrent.TimeUnit.SECONDS)) }
        try {
            manager.cancel(manager.transfers.value.single().id)
            val state = withTimeout(2_000) { manager.transfers.first { it.single().isFinished }.single() }
            assertEquals(ScpTransferPhase.CANCELLED, state.phase)
            assertEquals(0, state.skippedItems)
            withTimeout(5_000) {
                while (files.list(connection, "fixture", directory, 20).entries.isNotEmpty()) delay(50)
            }
        } finally { provider.blockReads = false; provider.allowRead.countDown() }
    }

    @Test fun blockedSourceOpenTimesOutWithoutLeavingATemporaryFile() = fixture(idleMillis = 1_000) { connection, provider, manager ->
        val directory = "/" + UUID.randomUUID().toString()
        val files = RemoteFileClient()
        files.mkdirIfMissing(connection, directory)
        File(provider.root, "source").writeText("small upload")
        provider.blockReads = true
        manager.uploadFile("fixture", provider.uri("source"), "target", directory)
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.REPLACE))
        try {
            val state = withTimeout(5_000) { manager.transfers.first { it.single().isFinished }.single() }
            assertEquals(ScpTransferPhase.FAILED, state.phase)
            assertNotNull(state.detail)
            assertTrue(files.list(connection, "fixture", directory, 20).entries.isEmpty())
        } finally { provider.blockReads = false; provider.allowRead.countDown() }
    }

    @Test fun blockedSourceReadTimesOutAndPreservesTheOriginalTarget() = blockedSourceRead(false)
    @Test fun cancelledSftpOpenDoesNotPoisonTheSharedConnection() = fixture { connection, _, _ ->
        coroutineScope {
            repeat(20) { index ->
                val opening = launch(Dispatchers.IO) { connection.openFiles().close() }
                delay((index % 5).toLong())
                opening.cancelAndJoin()
                withTimeout(5_000) { connection.openFiles().close() }
            }
        }
    }

    @Test fun blockedSourceReadCanBeCancelledAndCleansItsTemporary() = blockedSourceRead(true)

    private fun blockedSourceRead(cancel: Boolean) = fixture(idleMillis = 1_500) { connection, provider, manager ->
        var stage = "create-directory"
        try {
            val directory = "/" + UUID.randomUUID().toString()
            val files = RemoteFileClient()
            files.mkdirIfMissing(connection, directory)
            stage = "seed-original"
            BlockingOperation().use { files.upload(connection, "original".byteInputStream(), directory, "target", 0, 8, 1024, it) { _, _ -> } }
            File(provider.root, "source").writeText("new contents")
            provider.stallReadContent = true
            stage = "start-upload"
            manager.uploadFile("fixture", provider.uri("source"), "target", directory)
            val preview = manager.conflicts.first { it.isNotEmpty() }.single()
            manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.REPLACE))
            withContext(Dispatchers.IO) { check(provider.openedRead.await(5, java.util.concurrent.TimeUnit.SECONDS)) }
            if (cancel) manager.cancel(manager.transfers.value.single().id)
            val state = withTimeout(5_000) { manager.transfers.first { it.single().isFinished }.single() }
            assertEquals(if (cancel) ScpTransferPhase.CANCELLED else ScpTransferPhase.FAILED, state.phase)
            stage = "verify-original-after-stop"
            BlockingOperation().use { assertEquals("original", files.readEditable(connection, "$directory/target", it).text) }
            stage = "verify-temporary-cleanup"
            if (cancel) withTimeout(5_000) {
                while (files.list(connection, "fixture", directory, 20).entries.any { it.name.endsWith(".part") }) delay(50)
            }
        } catch (error: RemoteFileException) {
            throw AssertionError("Blocked source regression failed at $stage", error)
        }
    }

    @Test fun knownOversizeFileIsRejectedBeforeOpeningTheSourceOrReservingATarget() =
        knownOversizeUpload(directory = false)

    @Test fun knownOversizeTreeIsRejectedBeforeCreatingAnyRemoteDirectory() =
        knownOversizeUpload(directory = true)

    private fun knownOversizeUpload(directory: Boolean) = fixture { connection, provider, manager ->
        val destination = "/" + UUID.randomUUID()
        val files = RemoteFileClient()
        files.mkdirIfMissing(connection, destination)
        File(provider.root, "source").writeText("small fixture with synthetic size")
        provider.reportedSize = MAX_UPLOAD_BYTES + 1
        if (directory) manager.uploadDirectory("fixture", provider.tree, destination, provider.root.name)
        else manager.uploadFile("fixture", provider.uri("source"), "target", destination)
        val state = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.FAILED, state.phase)
        assertEquals(RemoteFileMessage.UploadTooLarge, state.detail)
        assertTrue(provider.modes.isEmpty())
        assertTrue(manager.conflicts.value.isEmpty())
        assertTrue(files.list(connection, "fixture", destination, 20).entries.isEmpty())
    }

    @Test fun unknownSizeOverflowRemovesOnlyTheOwnedPartBeforeReportingFailure() =
        streamedOversizeUpload(directory = false)

    @Test fun understatedDirectoryEntryOverflowPreservesTheOriginalAndOtherParts() =
        streamedOversizeUpload(directory = true)

    private fun streamedOversizeUpload(directory: Boolean) =
        fixture(maxUploadBytes = 512 * 1024L) { connection, provider, manager ->
            val files = RemoteFileClient()
            val destination = "/" + UUID.randomUUID()
            files.mkdirIfMissing(connection, destination)
            val parent = if (directory) "$destination/${provider.root.name}" else destination
            if (directory) files.mkdirIfMissing(connection, parent)
            val original = "original".encodeToByteArray()
            val unrelatedToken = UUID.randomUUID().toString()
            val unrelated = BlockingOperation().use { control ->
                files.upload(connection, original.inputStream(), parent, "target", 0, original.size.toLong(),
                    1024, control) { _, _ -> }
                files.reserveTemporary(connection, parent, unrelatedToken, control)
            }
            try {
                // Exceed a full SFTP pipeline before crossing the limit so the part contains data.
                File(provider.root, "target").writeBytes(ByteArray(512 * 1024 + 1))
                if (directory) {
                    provider.reportedSize = 128
                    manager.uploadDirectory("fixture", provider.tree, destination, provider.root.name)
                    val preview = manager.conflicts.first { it.isNotEmpty() }.single()
                    manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.PROCEED))
                } else {
                    provider.unknownSizes = true
                    manager.uploadFile("fixture", provider.uri("target"), "target", destination)
                }
                val conflict = manager.conflicts.first { list ->
                    list.any { it.promptKind != TransferPromptKind.DIRECTORY_PREVIEW }
                }.single()
                manager.resolveConflict(conflict.id, TransferConflictDecision(TransferConflictAction.DIRECT_OVERWRITE))
                val failed = manager.transfers.first { it.single().isFinished }.single()
                assertEquals(ScpTransferPhase.FAILED, failed.phase)
                assertEquals(RemoteFileMessage.UploadTooLarge, failed.detail)
                assertTrue("Must have opened the source", provider.modes.contains("r"))
                if (!directory) assertTrue(failed.transferredBytes > 0)
                assertEquals(setOf("target", RemoteFilePaths.nameOf(unrelated)),
                    files.list(connection, "fixture", parent, 20).entries.map { it.name }.toSet())
                val output = java.io.ByteArrayOutputStream()
                BlockingOperation().use { control ->
                    files.download(connection, "$parent/target", output, 0, null, control) { _, _ -> }
                }
                assertArrayEquals(original, output.toByteArray())
            } finally {
                files.removeTemporary(connection, unrelated, unrelatedToken)
            }
        }

    @Test fun uploadChecksTheAnnouncedSizeAndStillEnforcesTheActualSize() = fixture { connection, _, _ ->
        val files = RemoteFileClient()
        val control = TransferControl { true }
        val input = ByteArray(1025).inputStream()
        val name = UUID.randomUUID().toString()
        suspend fun rejected(known: Long?) {
            val failure = runCatching {
                files.upload(connection, input, "/", name, 0, known, 1024, control) { _, _ -> }
            }.exceptionOrNull()
            assertEquals(RemoteFileFailure.TOO_LARGE, (failure as? RemoteFileException)?.failure)
        }
        rejected(1025)
        assertEquals(1025, input.available())
        rejected(null)
        assertEquals(0, input.available())
    }

    @Test fun singleUploadPreviewCancelIsNotASkippedSuccess() = fixture { connection, provider, manager ->
        val directory = "/" + UUID.randomUUID().toString()
        val files = RemoteFileClient()
        files.mkdirIfMissing(connection, directory)
        File(provider.root, "source").writeText("small upload")
        manager.uploadFile("fixture", provider.uri("source"), "target", directory)
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        assertEquals(manager.transfers.value.single().id, preview.taskId)
        assertEquals(ScpTransferKind.FILE, preview.taskKind)
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.CANCEL))
        val state = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.CANCELLED, state.phase)
        assertEquals(0, state.skippedItems)
        assertTrue(files.list(connection, "fixture", directory, 20).entries.isEmpty())
    }

    @Test fun smallMultiChunkAndEmptyUploadsCommitExactContents() = fixture { connection, provider, manager ->
        val directory = "/" + UUID.randomUUID().toString()
        val files = RemoteFileClient()
        files.mkdirIfMissing(connection, directory)
        for (length in listOf(13, 300_000, 0)) {
            val name = "file-$length"
            val bytes = ByteArray(length) { (it % 251).toByte() }
            File(provider.root, name).writeBytes(bytes)
            manager.uploadFile("fixture", provider.uri(name), name, directory)
            val preview = manager.conflicts.first { it.isNotEmpty() }.single()
            manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.REPLACE, verifySha256 = true))
            val state = manager.transfers.first { it.last().isFinished }.last()
            assertEquals(ScpTransferPhase.COMPLETED, state.phase)
            assertEquals(length.toLong(), state.transferredBytes)
            BlockingOperation().use { control ->
                val output = java.io.ByteArrayOutputStream()
                files.download(connection, "$directory/$name", output, 0, null, control) { _, _ -> }
                assertArrayEquals(bytes, output.toByteArray())
            }
        }
        assertFalse(files.list(connection, "fixture", directory, 20).entries.any { it.name.endsWith(".part") })
    }

    @Test fun changingAPreparedSourceAfterPreviewIsStillRejected() = fixture { connection, provider, manager ->
        val source = File(provider.root, "changing-source").apply { writeBytes(ByteArray(0)) }
        awaitDocumentWritePublication(0, { DocumentWriteMetadata(source.length(), source.lastModified()) }) {
            assertTrue(it())
        }
        val files = RemoteFileClient()
        val destination = "/" + UUID.randomUUID().toString()
        files.mkdirIfMissing(connection, destination)
        manager.uploadFile("fixture", provider.uri(source.name), "target", destination)
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        // Readiness is preparation, not permission to accept later changes during approval.
        source.writeBytes(ByteArray(17))
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.REPLACE, verifySha256 = true))
        val state = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.FAILED, state.phase)
        assertEquals(RemoteFileMessage.SourceChanged, state.detail)
        assertEquals(0L, state.transferredBytes)
        assertTrue("Changed input must not create a target or a staging file",
            files.list(connection, "fixture", destination, 20).entries.isEmpty())
    }

    @Test fun directoryPreviewPrecedesAllRemoteChangesAndNonconflictingFilesNeedNoMorePrompts() = fixture { connection, provider, manager ->
        File(provider.root, "small").writeText("small contents")
        File(provider.root, "nested").mkdir()
        File(provider.root, "nested/large").writeBytes(ByteArray(80_000) { (it % 251).toByte() })
        File(provider.root, "empty-folder").mkdir()
        val files = RemoteFileClient()
        val destination = "/" + UUID.randomUUID().toString()
        files.mkdirIfMissing(connection, destination)
        manager.uploadDirectory("fixture", provider.tree, destination, provider.root.name)
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        assertEquals(TransferPromptKind.DIRECTORY_PREVIEW, preview.promptKind)
        assertEquals(provider.root.name, preview.name)
        assertEquals(2, preview.totalFiles)
        assertEquals(2, preview.totalDirectories)
        assertEquals(80_014L, preview.totalBytes)
        assertTrue(files.list(connection, "fixture", destination, 20).entries.isEmpty())
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.PROCEED, verifySha256 = true))
        val state = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.COMPLETED, state.phase)
        assertEquals(2, state.completedItems)
        assertTrue(manager.conflicts.value.isEmpty())
        assertEquals(RemoteFileKind.DIRECTORY, files.statKind(connection, "$destination/${provider.root.name}/empty-folder"))
        assertEquals(80_000L, files.identity(connection, "$destination/${provider.root.name}/nested/large").size)
    }

    @Test fun emptyDirectoryCancelAndRestartRequireApprovalBeforeCreation() = fixture { connection, provider, manager ->
        val files = RemoteFileClient()
        val destination = "/" + UUID.randomUUID().toString()
        files.mkdirIfMissing(connection, destination)
        manager.uploadDirectory("fixture", provider.tree, destination, provider.root.name)
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        assertEquals(0, preview.totalFiles)
        assertEquals(0L, preview.totalBytes)
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.CANCEL))
        val cancelled = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.CANCELLED, cancelled.phase)
        assertTrue(files.list(connection, "fixture", destination, 20).entries.isEmpty())
        manager.retry(cancelled.id)
        val retry = manager.conflicts.first { it.isNotEmpty() }.single()
        manager.resolveConflict(retry.id, TransferConflictDecision(TransferConflictAction.PROCEED))
        assertEquals(ScpTransferPhase.COMPLETED, manager.transfers.first { it.single().isFinished }.single().phase)
        assertEquals(RemoteFileKind.DIRECTORY, files.statKind(connection, "$destination/${provider.root.name}"))
    }

    @Test fun incompleteManifestNeedsExplicitRetryAndFreshApprovalAfterPause() = fixture { _, provider, manager ->
        File(provider.root, "source").writeText("partial")
        provider.unknownSizes = true
        manager.uploadDirectory("fixture", provider.tree, "/", provider.root.name)
        val first = manager.conflicts.first { it.isNotEmpty() }.single()
        val waiting = manager.transfers.value.single()
        assertEquals(ScpTransferPhase.AWAITING_CONFIRMATION, waiting.phase)
        assertNull(waiting.totalBytes)
        manager.pause(waiting.id)
        val paused = manager.transfers.first { it.single().phase == ScpTransferPhase.PAUSED }.single()
        assertFalse(paused.canResume)
        assertTrue(paused.canRetry)
        manager.resume(waiting.id)
        assertEquals(paused, manager.transfers.value.single())
        provider.unknownSizes = false
        manager.retry(waiting.id)
        val next = manager.conflicts.first { tasks -> tasks.any { it.id != first.id } }.single()
        assertEquals(7L, next.totalBytes)
        manager.resolveConflict(first.id, TransferConflictDecision(TransferConflictAction.PROCEED))
        assertEquals(next.id, manager.conflicts.value.single().id)
        manager.resolveConflict(next.id, TransferConflictDecision(TransferConflictAction.CANCEL))
        val cancelled = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.CANCELLED, cancelled.phase)
        assertNull(cancelled.rate)
        assertEquals(0L, cancelled.transferredBytes)
    }

    @Test fun unknownDirectorySizesAreNotReportedAsZero() = fixture { _, provider, manager ->
        File(provider.root, "source").writeText("unknown size")
        provider.unknownSizes = true
        manager.uploadDirectory("fixture", provider.tree, "/", provider.root.name)
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        assertEquals(1, preview.totalFiles)
        assertNull(preview.totalBytes)
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.CANCEL))
        assertEquals(ScpTransferPhase.CANCELLED, manager.transfers.first { it.single().isFinished }.single().phase)
    }

    @Test fun directoryConflictUsesRelativePathAndSkipAppliesOnlyToExistingFiles() = fixture { connection, provider, manager ->
        File(provider.root, "new").writeText("new file")
        File(provider.root, "nested").mkdir()
        File(provider.root, "nested/b").writeText("replacement b")
        File(provider.root, "nested/c").writeText("replacement c")
        val files = RemoteFileClient()
        val destination = "/" + UUID.randomUUID().toString()
        val remoteRoot = "$destination/${provider.root.name}"
        files.mkdirIfMissing(connection, destination)
        files.mkdirIfMissing(connection, remoteRoot)
        files.mkdirIfMissing(connection, "$remoteRoot/nested")
        BlockingOperation().use { control ->
            for (name in listOf("b", "c")) files.upload(connection, "original".byteInputStream(), "$remoteRoot/nested", name, 0, 8, 1024, control) { _, _ -> }
        }
        manager.uploadDirectory("fixture", provider.tree, destination, provider.root.name)
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.PROCEED, verifySha256 = true))
        val conflict = manager.conflicts.first { it.any { prompt -> prompt.id != preview.id } }.single()
        assertEquals("nested/b", conflict.name)
        assertEquals(TransferPromptKind.FILE_CONFLICT, conflict.promptKind)
        assertTrue(conflict.verifySha256)
        manager.resolveConflict(conflict.id, TransferConflictDecision(TransferConflictAction.SKIP, applyToTask = true, verifySha256 = true))
        val state = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.COMPLETED, state.phase)
        assertEquals(2, state.skippedItems)
        assertEquals(1, state.completedItems)
        BlockingOperation().use { control ->
            assertEquals("new file", files.readEditable(connection, "$remoteRoot/new", control).text)
            for (name in listOf("b", "c")) assertEquals("original", files.readEditable(connection, "$remoteRoot/nested/$name", control).text)
        }
    }

    @Test fun invalidNestedWindowsNameFailsBeforeCreatingAnyDestination() = fixture { connection, provider, _ ->
        File(provider.root, "nested").mkdir()
        File(provider.root, "nested/NUL.txt").writeText("fixture")
        val files = RemoteFileClient().apply { setPlatform(connection, RemotePlatform.WINDOWS) }
        val manager = FileTransferManager(testContext, testScope, files, { connection }, {})
        manager.uploadDirectory("fixture", provider.tree, "/", provider.root.name)
        val failed = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.FAILED, failed.phase)
        assertEquals(RemoteFileMessage.OperationFailure(RemoteOperationFailure.INVALID_NAME), failed.detail)
        assertTrue(manager.conflicts.value.isEmpty())
        assertFalse(files.list(connection, "fixture", "/", 1000).entries.any { it.name == provider.root.name })
    }

    @Test fun posixUploadUsesAnUntrimmedNameAndWindowsSaveAsRejectsReservedNames() = fixture { connection, provider, manager ->
        val name = " spaced fixture "
        File(provider.root, name).writeText("sample")
        val files = RemoteFileClient()
        val directory = "/" + UUID.randomUUID()
        files.mkdirIfMissing(connection, directory)
        manager.uploadFile("fixture", provider.uri(name), name, directory)
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.REPLACE))
        assertEquals(ScpTransferPhase.COMPLETED, manager.transfers.first { it.single().isFinished }.single().phase)
        assertEquals(listOf(name), files.list(connection, "fixture", directory, 20).entries.map { it.name })

        files.setPlatform(connection, RemotePlatform.WINDOWS)
        val windows = FileTransferManager(testContext, testScope, files, { connection }, {})
        File(provider.root, "valid").writeText("sample")
        windows.uploadFile("fixture", provider.uri("valid"), "valid", directory)
        val conflict = windows.conflicts.first { it.isNotEmpty() }.single()
        windows.resolveConflict(conflict.id, TransferConflictDecision(TransferConflictAction.SAVE_AS, alternateName = "NUL.txt"))
        val failed = windows.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.FAILED, failed.phase)
        assertEquals(RemoteFileMessage.OperationFailure(RemoteOperationFailure.INVALID_NAME), failed.detail)
        assertEquals(listOf(name), files.list(connection, "fixture", directory, 20).entries.map { it.name })
    }

    @Test fun uploadSaveAsPreservesTheOriginalAndCommitsTheAlternate() = fixture { connection, provider, manager ->
        val directory = "/" + UUID.randomUUID().toString()
        val files = RemoteFileClient()
        files.mkdirIfMissing(connection, directory)
        BlockingOperation().use { files.upload(connection, "original".byteInputStream(), directory, "target", 0, 8, 1024, it) { _, _ -> } }
        File(provider.root, "source").writeText("new contents")
        manager.uploadFile("fixture", provider.uri("source"), "target", directory)
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        assertTrue(preview.targetExists)
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.SAVE_AS, alternateName = "alternate", verifySha256 = true))
        assertEquals(ScpTransferPhase.COMPLETED, manager.transfers.first { it.single().isFinished }.single().phase)
        BlockingOperation().use { control ->
            assertEquals("original", files.readEditable(connection, "$directory/target", control).text)
            assertEquals("new contents", files.readEditable(connection, "$directory/alternate", control).text)
        }
    }

    @Test fun resumedDirectoryUsesOriginalManifestDespiteOrderAndNewFiles() = fixture { connection, provider, manager ->
        File(provider.root, "a").writeText("first")
        File(provider.root, "b").writeText("second")
        val files = RemoteFileClient()
        val remote = "/" + provider.root.name
        files.mkdirIfMissing(connection, remote)
        BlockingOperation().use { control -> files.upload(connection, "old".byteInputStream(), remote, "b", 0, 3, 1024, control) { _, _ -> } }
        manager.uploadDirectory("fixture", provider.tree, "/", provider.root.name)
        val first = manager.conflicts.first { it.isNotEmpty() }.single()
        assertEquals(TransferPromptKind.DIRECTORY_PREVIEW, first.promptKind)
        manager.resolveConflict(first.id, TransferConflictDecision(TransferConflictAction.PROCEED))
        val second = manager.conflicts.first { it.any { conflict -> conflict.id != first.id } }.single()
        val id = manager.transfers.value.single().id
        assertEquals(1, manager.transfers.value.single().completedItems)
        manager.pause(id)
        manager.transfers.first { it.single().phase == ScpTransferPhase.PAUSED }
        provider.reverse = true
        File(provider.root, "c").writeText("not in original manifest")
        manager.resume(id)
        val resumed = manager.conflicts.first { it.any { conflict -> conflict.id != second.id } }.single()
        manager.resolveConflict(resumed.id, TransferConflictDecision(TransferConflictAction.REPLACE))
        val final = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.COMPLETED, final.phase)
        assertEquals(setOf("a", "b"), files.list(connection, "fixture", remote, 20).entries.map { it.name }.toSet())
        BlockingOperation().use { control ->
            assertEquals("first", files.readEditable(connection, "$remote/a", control).text)
            assertEquals("second", files.readEditable(connection, "$remote/b", control).text)
        }
    }
    @Test fun changedSourceStopsResumeAndExplicitRetryUsesFreshManifest() = fixture { connection, provider, manager ->
        File(provider.root, "a").writeText("first")
        val source = File(provider.root, "b").apply { writeText("second") }
        val files = RemoteFileClient()
        val remote = "/" + provider.root.name
        files.mkdirIfMissing(connection, remote)
        BlockingOperation().use { control -> files.upload(connection, "old".byteInputStream(), remote, "b", 0, 3, 1024, control) { _, _ -> } }
        manager.uploadDirectory("fixture", provider.tree, "/", provider.root.name)
        val first = manager.conflicts.first { it.isNotEmpty() }.single()
        manager.resolveConflict(first.id, TransferConflictDecision(TransferConflictAction.PROCEED))
        manager.conflicts.first { it.any { question -> question.id != first.id } }
        val id = manager.transfers.value.single().id
        manager.pause(id)
        manager.transfers.first { it.single().phase == ScpTransferPhase.PAUSED }
        source.writeText("modified source with different length")
        manager.resume(id)
        val failed = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.FAILED, failed.phase)
        assertEquals(RemoteFileMessage.SourceChanged, failed.detail)
        BlockingOperation().use { assertEquals("old", files.readEditable(connection, "$remote/b", it).text) }
        manager.retry(id)
        val retry = manager.conflicts.first { it.isNotEmpty() }.single()
        manager.resolveConflict(retry.id, TransferConflictDecision(TransferConflictAction.PROCEED))
        val retryConflict = manager.conflicts.first { it.any { prompt -> prompt.id != retry.id } }.single()
        manager.resolveConflict(retryConflict.id, TransferConflictDecision(TransferConflictAction.REPLACE, applyToTask = true))
        assertEquals(ScpTransferPhase.COMPLETED, manager.transfers.first { it.single().isFinished }.single().phase)
        BlockingOperation().use { assertEquals(source.readText(), files.readEditable(connection, "$remote/b", it).text) }
    }


    @Test fun directoryDownloadPreviewPrecedesLocalChangesAndCoversNestedFiles() = fixture { connection, provider, manager ->
        val files = RemoteFileClient()
        val directory = "/" + UUID.randomUUID().toString()
        files.mkdirIfMissing(connection, directory)
        files.mkdirIfMissing(connection, "$directory/nested")
        files.mkdirIfMissing(connection, "$directory/empty-folder")
        val large = ByteArray(80_000) { (it % 251).toByte() }
        BlockingOperation().use { control ->
            files.upload(connection, "small contents".byteInputStream(), directory, "small", 0, 14, 1024, control) { _, _ -> }
            files.upload(connection, large.inputStream(), "$directory/nested", "large", 0, large.size.toLong(),
                maxBytes = large.size.toLong(), control = control) { _, _ -> }
        }
        manager.downloadDirectory("fixture", directory, provider.tree)
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        assertEquals(TransferPromptKind.DIRECTORY_PREVIEW, preview.promptKind)
        assertEquals(ScpTransferDirection.DOWNLOAD, preview.direction)
        assertEquals(ScpTransferKind.DIRECTORY, preview.taskKind)
        assertEquals(directory.substringAfterLast('/'), preview.name)
        assertEquals("${provider.root.name}/${preview.name}", preview.destinationDirectory)
        assertEquals(2, preview.totalFiles)
        assertEquals(2, preview.totalDirectories)
        assertEquals(80_014L, preview.totalBytes)
        assertTrue(provider.root.listFiles()!!.isEmpty())
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.PROCEED, verifySha256 = true))
        val state = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.COMPLETED, state.phase)
        assertEquals(2, state.completedItems)
        assertTrue(manager.conflicts.value.isEmpty())
        val downloaded = File(provider.root, preview.name)
        assertEquals(provider.uri(downloaded.name).toString(), state.localUri)
        assertEquals("small contents", File(downloaded, "small").readText())
        assertArrayEquals(large, File(downloaded, "nested/large").readBytes())
        assertTrue(File(downloaded, "empty-folder").isDirectory)
    }

    @Test fun emptyDirectoryDownloadCancelAndRetryRequireApprovalBeforeCreation() = fixture { connection, provider, manager ->
        val directory = "/" + UUID.randomUUID().toString()
        RemoteFileClient().mkdirIfMissing(connection, directory)
        manager.downloadDirectory("fixture", directory, provider.tree)
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        assertEquals(TransferPromptKind.DIRECTORY_PREVIEW, preview.promptKind)
        assertEquals(0, preview.totalFiles)
        assertEquals(0, preview.totalDirectories)
        assertEquals(0L, preview.totalBytes)
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.CANCEL))
        val cancelled = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.CANCELLED, cancelled.phase)
        assertTrue(provider.root.listFiles()!!.isEmpty())
        assertEquals(provider.tree.toString(), cancelled.localUri)
        manager.retry(cancelled.id)
        val retry = manager.conflicts.first { it.isNotEmpty() }.single()
        assertEquals(TransferPromptKind.DIRECTORY_PREVIEW, retry.promptKind)
        assertTrue(provider.root.listFiles()!!.isEmpty())
        manager.resolveConflict(retry.id, TransferConflictDecision(TransferConflictAction.PROCEED))
        val finished = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.COMPLETED, finished.phase)
        assertEquals(provider.uri(directory.substringAfterLast('/')).toString(), finished.localUri)
        assertTrue(File(provider.root, directory.substringAfterLast('/')).isDirectory)
    }

    @Test fun directoryDownloadOpensTheProviderReturnedRenamedOpaqueDirectory() = fixture { connection, provider, manager ->
        provider.renameCreatedDirectories = true
        provider.opaqueDirectoryIds = true
        val directory = "/" + UUID.randomUUID().toString()
        RemoteFileClient().mkdirIfMissing(connection, directory)
        manager.downloadDirectory("fixture", directory, provider.tree)
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        assertTrue(provider.root.listFiles()!!.isEmpty())
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.PROCEED))
        val finished = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.COMPLETED, finished.phase)
        val downloaded = provider.root.listFiles()!!.single()
        assertEquals("${preview.name}-provider", downloaded.name)
        val actual = provider.uri(downloaded.name)
        assertEquals(actual.toString(), finished.localUri)
        assertFalse(DocumentsContract.getDocumentId(actual).contains(downloaded.name))
    }

    @Test fun directoryDownloadRejectsAFileCreatedAfterTheInitialLookup() = fixture { connection, provider, manager ->
        val directory = downloadFixture(connection, "file" to "remote")
        val downloaded = File(provider.root, directory.substringAfterLast('/')).apply { mkdir() }
        val target = File(downloaded, "file")
        provider.renameExistingFiles = true
        provider.afterList = { parent, _ ->
            if (parent == downloaded && !target.exists()) target.writeText("external")
        }

        startDirectoryDownload(manager, directory, provider.tree)
        val finished = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.FAILED, finished.phase)
        assertEquals(RemoteFileMessage.SourceChanged, finished.detail)
        assertEquals("external", target.readText())
        assertEquals(listOf("file"), downloaded.list()!!.toList())
    }

    @Test fun largeTargetDirectoryUsesNameFilteringWhenSupported() = largeTargetDirectory(honorSelection = true)

    @Test fun ambiguousOrPartialListingCannotAuthorizeFileCreation() = fixture { _, provider, _ ->
        val root = LocalDocumentTree.rootOf(provider.tree)
        val targets = LocalDocumentTree.Targets(testContext.contentResolver, provider.tree)
        File(provider.root, "existing").writeText("original")
        provider.ambiguousName = "existing"
        assertThrows(SourceChangedException::class.java) { targets.findFile(root, "existing") }
        provider.loadingChildren = true
        assertThrows(LocalDocumentException::class.java) { targets.createFile(root, "new", "application/octet-stream") }
        assertEquals(listOf("existing"), provider.root.list()!!.toList())
    }

    @Test fun directoryDownloadDiscardsAutoRenamedFileWhenNameIsTakenDuringCreate() = fixture { connection, provider, manager ->
        val directory = downloadFixture(connection, "file" to "remote")
        val folder = File(provider.root, directory.substringAfterLast('/')).apply { mkdir() }
        val other = File(folder, "file")
        provider.renameExistingFiles = true
        provider.beforeCreateFile = { other.writeText("external") }
        startDirectoryDownload(manager, directory, provider.tree)
        val finished = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(RemoteFileMessage.SourceChanged, finished.detail)
        assertEquals("external", other.readText())
        assertEquals(listOf("file"), folder.list()!!.toList())
    }

    @Test fun largeTargetDirectoryFindsNamesBeyondTheSourceTreeLimit() = largeTargetDirectory(honorSelection = false)

    private fun largeTargetDirectory(honorSelection: Boolean) = fixture { connection, provider, manager ->
        val directory = downloadFixture(connection, "existing" to "remote", "new" to "new content")
        val downloaded = File(provider.root, directory.substringAfterLast('/')).apply { mkdir() }
        val existing = File(downloaded, "existing").apply { writeText("external") }
        provider.largeTarget = downloaded
        provider.honorNameSelection = honorSelection
        val requestedNames = java.util.concurrent.CopyOnWriteArrayList<String>()
        provider.afterList = { parent, name ->
            if (parent == downloaded && name != null) requestedNames += name
        }

        val previewId = startDirectoryDownload(manager, directory, provider.tree)
        val conflict = manager.conflicts.first { prompts -> prompts.any { it.id != previewId } }.last()
        assertTrue(conflict.targetExists)
        manager.resolveConflict(conflict.id, TransferConflictDecision(TransferConflictAction.SKIP))
        val finished = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.COMPLETED, finished.phase)
        assertEquals("external", existing.readText())
        assertEquals("new content", File(downloaded, "new").readText())
        assertTrue(requestedNames.containsAll(listOf("existing", "new")))
    }

    @Test fun delayedProviderCreationIsDeletedAfterTheTransferTimesOut() = fixture(idleMillis = 1_500) { connection, provider, manager ->
        val directory = downloadFixture(connection, "file" to "remote")
        val downloaded = File(provider.root, directory.substringAfterLast('/')).apply { mkdir() }
        val unrelated = File(downloaded, "unrelated").apply { writeText("keep") }
        val creation = ProviderGate()
        val deleted = CountDownLatch(1)
        provider.beforeCreateFile = creation::block
        provider.afterDelete = { deleted.countDown() }

        try {
            startDirectoryDownload(manager, directory, provider.tree)
            creation.awaitEntry()
            val finished = manager.transfers.first { it.single().isFinished }.single()
            assertEquals(ScpTransferPhase.FAILED, finished.phase)
            assertFalse(File(downloaded, "file").exists())
            creation.open()
            withContext(Dispatchers.IO) { assertTrue(deleted.await(5, TimeUnit.SECONDS)) }
            assertFalse(File(downloaded, "file").exists())
            assertEquals("keep", unrelated.readText())
        } finally {
            creation.open()
        }
    }

    @Test fun directoryDownloadResumesAfterTwoInterruptionsWhileTheOriginalRunDrains() = queuedDirectoryResume(cancel = false)

    @Test fun cancellingAQueuedResumeWaitsForTheOriginalRunAndCleansStaging() = queuedDirectoryResume(cancel = true)

    private fun queuedDirectoryResume(cancel: Boolean) = fixture { connection, provider, _ ->
        val directory = downloadFixture(connection, "first" to "second on wire", "last" to "first on wire")
        val downloaded = File(provider.root, directory.substringAfterLast('/')).apply { mkdir() }
        val stalledQuery = ProviderGate()
        val firstLookups = AtomicInteger()
        provider.afterList = { parent, name ->
            if (parent == downloaded && name == "first" && firstLookups.incrementAndGet() == 2) stalledQuery.block()
        }
        val identity = TransferHostIdentity("profile", connection.hostname, connection.port, "fixture",
            website.sung.mangossh.domain.ConnectionRoute.DIRECT, emptyList(), "fixture-key")
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val queuedCompletion = ProviderGate()
        val manager = FileTransferManager(testContext, CoroutineScope(testScope.coroutineContext + dispatcher),
            RemoteFileClient(), { connection }, {}, identityOf = { identity })

        try {
            startDirectoryDownload(manager, directory, provider.tree, sessionId = "s1")
            stalledQuery.awaitEntry()
            val active = manager.transfers.value.single()
            assertEquals(1, active.completedItems)
            assertEquals("first on wire", File(downloaded, "last").readText())
            val part = testContext.cacheDir.listFiles()!!.single { it.name.endsWith(".part") }

            manager.onSessionEnded("s1")
            manager.onSessionOpened("s2", identity, connection)
            manager.resume(active.id)
            assertEquals(ScpTransferPhase.QUEUED, manager.transfers.value.single().phase)
            manager.pause(active.id)
            manager.transfers.first { it.single().phase == ScpTransferPhase.PAUSED }
            manager.resume(active.id)
            manager.onSessionEnded("s2")
            manager.onSessionOpened("s3", identity, connection)
            manager.resume(active.id)
            assertEquals(ScpTransferPhase.QUEUED, manager.transfers.value.single().phase)

            if (cancel) {
                // Leave the queued run's cancellation callback pending while the controller
                // handles a connection drop and attaches the transfer to the next connection.
                executor.execute(queuedCompletion::block)
                queuedCompletion.awaitEntry()
                manager.cancel(active.id)
                manager.pause(active.id)
                manager.onSessionEnded("s3")
                manager.onSessionOpened("s4", identity, connection)
                manager.resume(active.id)
                val cancelled = manager.transfers.value.single()
                assertEquals(ScpTransferPhase.CANCELLED, cancelled.phase)
                assertEquals("s4", cancelled.sessionId)
                assertTrue(part.exists())
                manager.clearFinished()
                queuedCompletion.open()
                stalledQuery.open()
                withTimeout(5_000) { while (part.exists()) delay(20) }
                assertFalse(File(downloaded, "first").exists())
                assertTrue(manager.transfers.value.isEmpty())
            } else {
                stalledQuery.open()
                val finished = manager.transfers.first { it.single().isFinished }.single()
                assertEquals(ScpTransferPhase.COMPLETED, finished.phase)
                assertEquals(2, finished.completedItems)
                assertEquals("second on wire", File(downloaded, "first").readText())
                assertEquals("first on wire", File(downloaded, "last").readText())
                assertFalse(part.exists())
            }
        } finally {
            queuedCompletion.open()
            stalledQuery.open()
            dispatcher.close()
        }
    }

    private suspend fun downloadFixture(connection: SshConnection, vararg content: Pair<String, String>): String {
        val directory = "/" + UUID.randomUUID().toString()
        val files = RemoteFileClient()
        files.mkdirIfMissing(connection, directory)
        BlockingOperation().use { control ->
            for ((name, text) in content) {
                val bytes = text.encodeToByteArray()
                files.upload(connection, bytes.inputStream(), directory, name, 0, bytes.size.toLong(), 1024, control) { _, _ -> }
            }
        }
        return directory
    }

    private suspend fun startDirectoryDownload(manager: FileTransferManager, path: String, tree: Uri,
        sessionId: String = "fixture"): String {
        manager.downloadDirectory(sessionId, path, tree)
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.PROCEED))
        return preview.id
    }

    @Test fun resumedDirectoryDownloadKeepsApprovalAndOriginalManifest() = fixture { connection, provider, manager ->
        val files = RemoteFileClient()
        val directory = "/" + UUID.randomUUID().toString()
        files.mkdirIfMissing(connection, directory)
        BlockingOperation().use { control ->
            files.upload(connection, "first".byteInputStream(), directory, "a", 0, 5, 1024, control) { _, _ -> }
            files.upload(connection, "second".byteInputStream(), directory, "b", 0, 6, 1024, control) { _, _ -> }
        }
        val downloaded = File(provider.root, directory.substringAfterLast('/')).apply { mkdir() }
        // The fixture lists in reverse order: new b completes before existing a asks for approval.
        File(downloaded, "a").writeText("original")
        manager.downloadDirectory("fixture", directory, provider.tree)
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        assertEquals(TransferPromptKind.DIRECTORY_PREVIEW, preview.promptKind)
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.PROCEED))
        val conflict = manager.conflicts.first { it.any { prompt -> prompt.id != preview.id } }.single()
        assertEquals(TransferPromptKind.FILE_CONFLICT, conflict.promptKind)
        val id = manager.transfers.value.single().id
        assertEquals(1, manager.transfers.value.single().completedItems)
        manager.pause(id)
        manager.transfers.first { it.single().phase == ScpTransferPhase.PAUSED }
        BlockingOperation().use { files.upload(connection, "new".byteInputStream(), directory, "c", 0, 3, 1024, it) { _, _ -> } }
        manager.resume(id)
        val resumed = manager.conflicts.first { it.any { prompt -> prompt.id != conflict.id } }.single()
        assertEquals(TransferPromptKind.FILE_CONFLICT, resumed.promptKind)
        manager.resolveConflict(resumed.id, TransferConflictDecision(TransferConflictAction.DIRECT_OVERWRITE))
        val finished = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.COMPLETED, finished.phase)
        assertEquals(provider.uri(downloaded.name).toString(), finished.localUri)
        assertEquals("first", File(downloaded, "a").readText())
        assertEquals("second", File(downloaded, "b").readText())
        assertFalse(File(downloaded, "c").exists())
    }

    @Test fun directorySkipKeepsExistingFileAndCountsSeparately() = fixture { connection, provider, manager ->
        val files = RemoteFileClient()
        val directory = "/" + UUID.randomUUID().toString()
        files.mkdirIfMissing(connection, directory)
        BlockingOperation().use { files.upload(connection, "new".byteInputStream(), directory, "child", 0, 3, 1024, it) { _, _ -> } }
        val downloaded = File(provider.root, directory.substringAfterLast('/')).apply { mkdir() }
        val original = File(downloaded, "child").apply { writeText("original") }
        manager.downloadDirectory("fixture", directory, provider.tree)
        val preview = manager.conflicts.first { it.isNotEmpty() }.single()
        assertEquals(TransferPromptKind.DIRECTORY_PREVIEW, preview.promptKind)
        manager.resolveConflict(preview.id, TransferConflictDecision(TransferConflictAction.PROCEED))
        val conflict = manager.conflicts.first { it.any { prompt -> prompt.id != preview.id } }.single()
        assertEquals(TransferPromptKind.FILE_CONFLICT, conflict.promptKind)
        assertTrue(conflict.targetExists)
        manager.resolveConflict(conflict.id, TransferConflictDecision(TransferConflictAction.SKIP))
        val state = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.COMPLETED, state.phase)
        assertEquals(1, state.skippedItems); assertEquals(0, state.completedItems)
        assertEquals(provider.uri(downloaded.name).toString(), state.localUri)
        assertEquals("original", original.readText())
    }

    @Test fun readbackFailureIsNotCompletionAndCannotResumePartialDestination() = fixture { connection, provider, manager ->
        val name = UUID.randomUUID().toString()
        BlockingOperation().use { RemoteFileClient().upload(connection, "new".byteInputStream(), "/", name, 0, 3, 1024, it) { _, _ -> } }
        File(provider.root, "target").writeText("old")
        provider.corruptReadback = true
        manager.downloadFile("fixture", "/$name", provider.uri("target"))
        val conflict = manager.conflicts.first { it.isNotEmpty() }.single()
        manager.resolveConflict(conflict.id, TransferConflictDecision(TransferConflictAction.DIRECT_OVERWRITE))
        val state = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(ScpTransferPhase.FAILED, state.phase)
        assertEquals(RemoteFileMessage.CommitFailure, state.detail)
        assertFalse(state.canResume)
    }

    @Test fun pausedUploadDoesNotAcceptChangedTargetThroughApplyToAll() = pausedTargetConflict(true, false)
    @Test fun targetCreatedWhilePausedRequiresNewApproval() = pausedTargetConflict(false, false)
    @Test fun targetDeletedWhilePausedRequiresNewApproval() = pausedTargetConflict(true, true)
    @Test fun saveAsUploadReconfirmsAnExternallyCreatedAlternateTarget() = pausedTargetConflict(true, false, saveAs = true)

    private fun pausedTargetConflict(initiallyExists: Boolean, remove: Boolean, saveAs: Boolean = false) = fixture { connection, provider, manager ->
        val files = RemoteFileClient()
        val name = UUID.randomUUID().toString()
        val targetName = if (saveAs) "$name-alternate" else name
        File(provider.root, name).writeText("new contents")
        if (initiallyExists) BlockingOperation().use { files.upload(connection, "old".byteInputStream(), "/", name, 0, 3, 1024, it) { _, _ -> } }
        provider.blockReads = true
        manager.uploadFile("fixture", provider.uri(name), name, "/")
        val first = manager.conflicts.first { it.isNotEmpty() }.single()
        manager.resolveConflict(first.id, TransferConflictDecision(
            if (saveAs) TransferConflictAction.SAVE_AS else TransferConflictAction.REPLACE,
            alternateName = targetName.takeIf { saveAs }, applyToTask = true))
        withContext(Dispatchers.IO) { check(provider.openedRead.await(5, java.util.concurrent.TimeUnit.SECONDS)) }
        val id = manager.transfers.value.single().id
        manager.pause(id); provider.blockReads = false; provider.allowRead.countDown()
        manager.transfers.first { it.single().phase == ScpTransferPhase.PAUSED }
        if (remove) {
            val client = connection.openFiles()
            try { client.remove("/$targetName") } finally { client.close() }
        } else BlockingOperation().use { files.upload(connection, "external change".byteInputStream(), "/", targetName, 0, 15, 1024, it) { _, _ -> } }
        manager.resume(id)
        val repeated = manager.conflicts.first { it.any { question -> question.id != first.id } }.single()
        assertEquals(!remove, repeated.targetExists)
        manager.resolveConflict(repeated.id, TransferConflictDecision(TransferConflictAction.SKIP))
        val state = manager.transfers.first { it.single().isFinished }.single()
        assertEquals(1, state.skippedItems)
        BlockingOperation().use {
            if (remove) assertNull(files.inspectTarget(connection, "/$targetName", it).identity)
            else assertEquals("external change", files.readEditable(connection, "/$targetName", it).text)
            if (saveAs) assertEquals("old", files.readEditable(connection, "/$name", it).text)
        }
    }

    @Test fun pausingDuringDownloadApprovalDigestForcesNewConfirmation() = pausedDownloadApproval(false)
    @Test fun saveAsDownloadKeepsAlternateTargetWhenApprovalDigestIsInterrupted() = pausedDownloadApproval(true)

    private fun pausedDownloadApproval(saveAs: Boolean) = fixture { connection, provider, manager ->
        val name = UUID.randomUUID().toString()
        BlockingOperation().use { RemoteFileClient().upload(connection, "new".byteInputStream(), "/", name, 0, 3, 1024, it) { _, _ -> } }
        val original = File(provider.root, "target").apply { writeText("original") }
        val target = if (saveAs) File(provider.root, "alternate").apply { writeText("alternate") } else original
        provider.blockReads = true
        manager.downloadFile("fixture", "/$name", provider.uri(original.name))
        val first = manager.conflicts.first { it.isNotEmpty() }.single()
        manager.resolveConflict(first.id, TransferConflictDecision(
            if (saveAs) TransferConflictAction.SAVE_AS else TransferConflictAction.DIRECT_OVERWRITE,
            localUri = provider.uri(target.name).toString().takeIf { saveAs }, applyToTask = true, verifySha256 = true))
        withContext(Dispatchers.IO) { check(provider.openedRead.await(5, java.util.concurrent.TimeUnit.SECONDS)) }
        val id = manager.transfers.value.single().id
        manager.pause(id); provider.blockReads = false; provider.allowRead.countDown()
        manager.transfers.first { it.single().phase == ScpTransferPhase.PAUSED }
        target.writeText("external replacement")
        manager.resume(id)
        val repeated = manager.conflicts.first { it.any { question -> question.id != first.id } }.single()
        assertTrue(repeated.targetExists)
        manager.resolveConflict(repeated.id, TransferConflictDecision(TransferConflictAction.SKIP))
        assertEquals(1, manager.transfers.first { it.single().isFinished }.single().skippedItems)
        assertEquals("external replacement", target.readText())
        if (saveAs) assertEquals("original", original.readText())
    }

    @Test fun anInterruptedUploadContinuesAfterReconnectingToTheSameServer() = interruptedUpload(temporary = false)

    @Test fun quickConnectRequiresTheSameVerifiedPeerThenExplicitResume() = interruptedUpload(temporary = true)

    private fun interruptedUpload(temporary: Boolean) = fixture { first, provider, _ ->
        val second = SshConnection(first.hostname, first.port)
        try {
            second.connect(10_000) { _, _ -> true }
            assertTrue(second.authenticate("fixture", object : SshCredentials {}))
            val peer = UUID.randomUUID().toString()
            val verifiedKey = UUID.randomUUID().toString()
            fun hostIdentity(node: String = peer) = TransferHostIdentity(
                if (temporary) QuickConnectIdentity.profile("", node, first.hostname, "fixture") else "profile",
                first.hostname, first.port, "fixture",
                if (temporary) website.sung.mangossh.domain.ConnectionRoute.TSNET
                else website.sung.mangossh.domain.ConnectionRoute.DIRECT, emptyList(), verifiedKey,
            )
            val identity = hostIdentity()
            val manager = FileTransferManager(testContext, testScope, RemoteFileClient(),
                connectionOf = { sessionId -> if (sessionId == "s1") first else second }, onSessionIdle = {},
                identityOf = { sessionId -> identity.takeIf { sessionId == "s1" } })
            val name = UUID.randomUUID().toString()
            File(provider.root, "source").writeBytes(ByteArray(100_000) { it.toByte() })
            provider.blockReads = true
            manager.uploadFile("s1", provider.uri("source"), name, "/")
            val conflict = manager.conflicts.first { it.isNotEmpty() }.single()
            manager.resolveConflict(conflict.id, TransferConflictDecision(TransferConflictAction.REPLACE))
            withContext(Dispatchers.IO) { check(provider.openedRead.await(5, java.util.concurrent.TimeUnit.SECONDS)) }

            // The session drops while the source is being opened.
            manager.onSessionEnded("s1")
            val waiting = manager.transfers.value.single()
            assertEquals(ScpTransferPhase.PAUSED, waiting.phase)
            assertTrue(waiting.awaitingReconnect)
            assertFalse(waiting.canResume)

            // A session to another server is ignored; the same server takes the transfer over.
            manager.onSessionOpened("other", identity.copy(hostKey = "different-key"), second)
            assertTrue(manager.transfers.value.single().awaitingReconnect)
            if (temporary) {
                manager.onSessionOpened("different", hostIdentity(UUID.randomUUID().toString()), second)
                assertTrue(manager.transfers.value.single().awaitingReconnect)
                manager.onSessionOpened("different-account", identity.copy(username = "other"), second)
                assertTrue(manager.transfers.value.single().awaitingReconnect)
            }
            manager.onSessionOpened("s2", hostIdentity(), second)
            val rebound = manager.transfers.value.single()
            assertEquals("s2", rebound.sessionId)
            assertTrue(rebound.canResume)
            assertEquals(ScpTransferPhase.PAUSED, rebound.phase)

            provider.blockReads = false; provider.allowRead.countDown()
            manager.resume(rebound.id)
            assertEquals(ScpTransferPhase.COMPLETED, manager.transfers.first { it.single().isFinished }.single().phase)
            val files = second.openFiles()
            try {
                assertEquals(100_000L, files.stat("/$name").size)
                files.remove("/$name")
            } finally { files.close() }
        } finally { provider.blockReads = false; provider.allowRead.countDown(); second.close() }
    }

    @Test fun committingCannotBePausedOrCancelled() = fixture { connection, provider, manager ->
        val name = UUID.randomUUID().toString()
        BlockingOperation().use { RemoteFileClient().upload(connection, "new".byteInputStream(), "/", name, 0, 3, 1024, it) { _, _ -> } }
        File(provider.root, "target").writeText("old")
        provider.blockReads = true
        manager.downloadFile("fixture", "/$name", provider.uri("target"))
        val conflict = manager.conflicts.first { it.isNotEmpty() }.single()
        manager.resolveConflict(conflict.id, TransferConflictDecision(TransferConflictAction.DIRECT_OVERWRITE))
        withContext(Dispatchers.IO) { check(provider.openedRead.await(5, java.util.concurrent.TimeUnit.SECONDS)) }
        val state = manager.transfers.value.single()
        try {
            assertEquals(ScpTransferPhase.COMMITTING, state.phase)
            assertFalse(state.canPause); assertFalse(state.canCancel)
            manager.pause(state.id); manager.cancel(state.id)
            assertEquals(ScpTransferPhase.COMMITTING, manager.transfers.value.single().phase)
        } finally { provider.blockReads = false; provider.allowRead.countDown() }
        assertEquals(ScpTransferPhase.COMPLETED, manager.transfers.first { it.single().isFinished }.single().phase)
    }
}
