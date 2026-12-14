package website.sung.mangossh.session

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import website.sung.mangossh.session.ssh.SshConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asExecutor
import android.provider.DocumentsContract
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import website.sung.mangossh.R
import website.sung.mangossh.core.MangoLog
import website.sung.mangossh.core.MangoLogEvent
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs and supervises SFTP file and directory transfers.
 *
 * The engine is deliberately separate from the session controller: a transfer
 * outlives the browser screen that started it, can be paused and resumed, and
 * owns bookkeeping (resume offsets, tree walks, local document creation) that
 * has nothing to do with terminal session lifetime.
 *
 * SFTP has no pause or abort verb, so both stop cleanly at a chunk boundary
 * through [TransferControl]. A pause keeps the byte offset and closes the SFTP
 * channel; resuming reopens it and continues from that offset, so no IO thread
 * or channel is held while a transfer sits paused.
 *
 * Resuming and retrying go back to the session the transfer was started on
 * rather than opening one of their own. That session decides whether its
 * carrier is still usable, so a Mosh companion lost underneath a paused
 * transfer is re-authenticated on resume, and any prompt it raises is rendered
 * over whichever screen is showing. A session that has ended has nothing to go
 * back to; [onSessionEnded] pauses its transfers until the user reconnects to
 * the same verified server, and [onSessionOpened] hands them to that session.
 *
 * Local documents are addressed through Storage Access Framework grants held by
 * the activity task. They are not taken persistably: a transfer does not
 * survive process death, so a grant that outlives the process would have
 * nothing to serve.
 *
 * Remote paths, local names, and selected documents are user data. They are
 * rendered verbatim and never logged.
 */
internal class FileTransferManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val remoteFiles: RemoteFileClient,
    private val connectionOf: suspend (String) -> SshConnection,
    private val onSessionIdle: (String) -> Unit,
    /** The verified server behind a session, or null when it cannot be proven. */
    private val identityOf: (String) -> TransferHostIdentity? = { null },
    /** Injectable only to exercise the same idle-deadline behavior without thirty-second tests. */
    private val idleMillis: Long = 30_000L,
    private val supervisor: TransferSupervisor = TransferSupervisor(),
    /** Tests can lower the limit to exercise real streaming failures with small documents. */
    private val maxUploadBytes: Long = MAX_UPLOAD_BYTES,
    /** Diagnostic observers must redact user data; observer failures cannot replace task failure. */
    private val onTaskFailure: (Throwable) -> Unit = {},
) {
    init { require(maxUploadBytes in 1L..MAX_UPLOAD_BYTES) }

    private val stagingBudget = StagingBudget(availableBytes = { android.os.StatFs(context.cacheDir.absolutePath).availableBytes })
    private val stagingReady = scope.launch(Dispatchers.IO) {
        // Transfers are process-local. These exact app-generated names cannot belong to a resumable run after restart.
        context.cacheDir.listFiles()?.filter { it.isFile && it.name.matches(Regex("mangossh-transfer-[0-9]+\\.part")) }
            ?.forEach { it.delete() }
    }
    private val _transfers = MutableStateFlow<List<ScpTransferState>>(emptyList())
    val transfers: StateFlow<List<ScpTransferState>> = _transfers.asStateFlow()

    private val _conflicts = MutableStateFlow<List<TransferConflict>>(emptyList())
    val conflicts = _conflicts.asStateFlow()
    private val decisions = ConcurrentHashMap<String, CompletableDeferred<TransferConflictDecision>>()

    fun resolveConflict(id: String, decision: TransferConflictDecision) { decisions[id]?.complete(decision) }

    private suspend fun decision(transferId: String, handle: TransferHandle, name: String, direction: ScpTransferDirection,
        exists: Boolean, atomic: Boolean, forcePrompt: Boolean = false,
        directoryPreview: DirectoryPreview? = null, destinationDirectory: String? = null,
        remotePlatform: RemotePlatform = RemotePlatform.AUTO): TransferConflictDecision {
        if (exists && !forcePrompt) handle.progress.taskDecision?.let { saved ->
            if (saved.action != TransferConflictAction.REPLACE || atomic) return saved
        }
        if (!exists && handle.progress.optionsChosen && !forcePrompt) return TransferConflictDecision(TransferConflictAction.REPLACE, verifySha256 = handle.progress.verifySha256)
        val id = UUID.randomUUID().toString()
        val pending = CompletableDeferred<TransferConflictDecision>()
        decisions[id] = pending
        handle.speed.reset()
        update(transferId) { it.copy(phase = ScpTransferPhase.AWAITING_CONFIRMATION, rate = null) }
        handle.operation?.awaitDecision(true)
        val directoryTask = handle.request is TransferRequest.DirectoryUpload || handle.request is TransferRequest.DirectoryDownload
        _conflicts.update { it + TransferConflict(id, name, direction, exists, atomic,
            taskId = checkNotNull(resolveRun(transferId)),
            taskKind = if (directoryTask) ScpTransferKind.DIRECTORY else ScpTransferKind.FILE,
            promptKind = when {
                directoryPreview != null -> TransferPromptKind.DIRECTORY_PREVIEW
                directoryTask -> TransferPromptKind.FILE_CONFLICT
                else -> TransferPromptKind.FILE_PREVIEW
            }, destinationDirectory = destinationDirectory, totalFiles = directoryPreview?.totalFiles,
            totalBytes = directoryPreview?.totalBytes, verifySha256 = handle.progress.verifySha256,
            totalDirectories = directoryPreview?.totalDirectories, remotePlatform = remotePlatform) }
        return try {
            val result = pending.await()
            check(resolveRun(transferId) != null)
            if (result.action == TransferConflictAction.CANCEL) {
                handle.stop = StopReason.CANCEL
                throw CancellationException("Transfer cancelled")
            }
            require((result.action == TransferConflictAction.PROCEED) == (directoryPreview != null))
            require(result.action != TransferConflictAction.REPLACE || !exists || atomic)
            handle.progress.optionsChosen = true
            handle.progress.verifySha256 = result.verifySha256
            if (directoryTask && directoryPreview == null && result.applyToTask && result.action != TransferConflictAction.SAVE_AS) handle.progress.taskDecision = result
            markPreparing(transferId)
            result
        } finally {
            decisions.remove(id)
            _conflicts.update { it.filterNot { conflict -> conflict.id == id } }
            handle.operation?.awaitDecision(false)
        }
    }

    private val handles = ConcurrentHashMap<String, TransferHandle>()
    private val runs = ConcurrentHashMap<String, Pair<String, TransferHandle>>()
    private val sessionTransition = Any()

    /** Downloads one remote file into a document the user selected. */
    fun downloadFile(sessionId: String, remotePath: String, destination: Uri) =
        enqueueDownload(sessionId, remotePath, destination, createdDocument = false)

    /** Only CreateDocument results carry creation provenance; an arbitrary empty URI does not. */
    fun downloadCreatedDocument(sessionId: String, remotePath: String, destination: Uri) =
        enqueueDownload(sessionId, remotePath, destination, createdDocument = true)

    private fun enqueueDownload(sessionId: String, remotePath: String, destination: Uri, createdDocument: Boolean) {
        enqueue(
            request = TransferRequest.FileDownload(sessionId, remotePath, destination, createdDocument),
            direction = ScpTransferDirection.DOWNLOAD,
            kind = ScpTransferKind.FILE,
            displayName = RemoteFilePaths.nameOf(remotePath),
            remotePath = remotePath,
            localUri = destination.toString(),
        )
    }

    /** Downloads a remote directory tree into a folder the user selected. */
    fun downloadDirectory(sessionId: String, remotePath: String, destinationTree: Uri) {
        enqueue(
            request = TransferRequest.DirectoryDownload(sessionId, remotePath, destinationTree),
            direction = ScpTransferDirection.DOWNLOAD,
            kind = ScpTransferKind.DIRECTORY,
            displayName = RemoteFilePaths.nameOf(remotePath),
            remotePath = remotePath,
            localUri = destinationTree.toString(),
        )
    }

    /** Uploads one selected document into a remote directory. */
    fun uploadFile(sessionId: String, source: Uri, displayName: String, remoteDirectory: String) {
        enqueue(
            request = TransferRequest.FileUpload(sessionId, source, displayName, remoteDirectory),
            direction = ScpTransferDirection.UPLOAD,
            kind = ScpTransferKind.FILE,
            displayName = displayName,
            remotePath = remoteDirectory,
            localUri = source.toString(),
        )
    }

    /** Uploads a selected local folder into a remote directory. */
    fun uploadDirectory(sessionId: String, sourceTree: Uri, remoteDirectory: String, displayName: String) {
        enqueue(
            request = TransferRequest.DirectoryUpload(sessionId, sourceTree, remoteDirectory),
            direction = ScpTransferDirection.UPLOAD,
            kind = ScpTransferKind.DIRECTORY,
            displayName = displayName,
            remotePath = remoteDirectory,
            localUri = sourceTree.toString(),
        )
    }

    /** Stops a running transfer at the next chunk boundary, keeping its offset. */
    fun pause(transferId: String) {
        val handle = synchronized(sessionTransition) {
            val active = handles[transferId] ?: return
            val current = _transfers.value.firstOrNull { it.id == transferId } ?: return
            if (!current.canPause) return
            if (active.committing || active.stop == StopReason.CANCEL) return
            active.stop = StopReason.PAUSE
            if (active.job == null) settleStop(transferId, ScpTransferPhase.PAUSED)
            active
        }
        handle.operation?.close()
        handle.job?.cancel()
    }

    /** Continues a paused transfer from the offset it stopped at. */
    fun resume(transferId: String) {
        val current = _transfers.value.firstOrNull { it.id == transferId } ?: return
        if (!current.canResume) return
        start(transferId, resume = true)
    }

    /** Stops a queued, running, or paused transfer for good. */
    fun cancel(transferId: String) {
        val (handle, current) = synchronized(sessionTransition) {
            val active = handles[transferId] ?: return
            val state = _transfers.value.firstOrNull { it.id == transferId } ?: return
            if (!state.canCancel) return
            if (active.committing) return
            active.stop = StopReason.CANCEL
            if (state.phase == ScpTransferPhase.PAUSED || active.job == null) {
                // No successor may resume these staging files once cleanup has been claimed.
                settleStop(transferId, ScpTransferPhase.CANCELLED)
            }
            active to state
        }
        handle.operation?.close()
        if (current.phase == ScpTransferPhase.PAUSED || handle.job == null) {
            cleanupTemporary(handle)
            if (current.controllable) onSessionIdle(current.sessionId)
        } else {
            // A queued transfer has not reached a chunk boundary yet, so the
            // job has to be cancelled for the stop to take effect promptly.
            handle.job?.cancel()
        }
    }

    /** Publishes a stop that has no runnable owner to settle it while holding [sessionTransition]. */
    private fun settleStop(transferId: String, phase: ScpTransferPhase) {
        _transfers.update { transfers ->
            transfers.map { state ->
                if (state.id == transferId) state.copy(phase = phase, currentItem = null, awaitingReconnect = false, rate = null)
                else state
            }
        }
    }

    /** Re-runs a failed or cancelled transfer from the beginning. */
    fun retry(transferId: String) {
        val current = _transfers.value.firstOrNull { it.id == transferId } ?: return
        if (!current.canRetry) return
        start(transferId)
    }

    /** Drops finished records; queued, running, and paused transfers are kept. */
    fun clearFinished() {
        val removed = synchronized(sessionTransition) {
            val finished = _transfers.value.filter { it.isFinished }.mapTo(hashSetOf()) { it.id }
            if (finished.isEmpty()) return
            finished.mapNotNull(handles::remove).also {
                _transfers.update { current -> current.filterNot { it.id in finished } }
            }
        }
        removed.forEach(::cleanupTemporary)
    }

    /**
     * True while [sessionId] still carries transfers that need its connection.
     *
     * Paused transfers count: closing the browser must not throw away the
     * connection a user explicitly intends to resume on.
     */
    fun hasBusyTransfers(sessionId: String): Boolean = _transfers.value.any { transfer ->
        transfer.sessionId == sessionId && (transfer.isActive || transfer.phase == ScpTransferPhase.PAUSED)
    }

    /**
     * Reacts to the connection behind [sessionId] going away.
     *
     * Every transfer on it becomes uncontrollable, because resuming and retrying
     * need a connection and the transfer list never opens one itself. Transfers
     * whose server identity is known wait for a reconnect instead of failing; see
     * [TransferRebinding.detach].
     */
    fun onSessionEnded(sessionId: String) {
        val ended = synchronized(sessionTransition) {
            val affected = handles.filterValues { it.request.sessionId == sessionId }
            // The cancelled runs may still be unwinding; they must not settle the state
            // written here, nor a later run started after a reconnect.
            runs.entries.removeIf { affected[it.value.first] === it.value.second }
            _transfers.update { current ->
                current.map { transfer ->
                    val handle = affected[transfer.id] ?: return@map transfer
                    val stopped = if (!transfer.isFinished && handle.stop == StopReason.CANCEL) {
                        transfer.copy(phase = ScpTransferPhase.CANCELLED,
                            transferredBytes = handle.progress.exactBytes, currentItem = null)
                    } else transfer
                    TransferRebinding.detach(stopped.copy(completedItems = handle.progress.completedItems),
                        handle.progress.exactBytes, rebindable = handle.identity != null,
                        failedOnConnection = handle.failedOnConnection)
                }
            }
            affected
        }
        ended.values.forEach {
            it.operation?.close()
            it.job?.cancel()
        }
    }

    /**
     * Hands transfers waiting for a reconnect to [sessionId] when it reaches the same
     * server they were started on. They stay paused until the user resumes them.
     * [connection] becomes the carrier used to clean up their staged remote files.
     */
    fun onSessionOpened(sessionId: String, identity: TransferHostIdentity?, connection: SshConnection?) {
        if (identity == null) return
        synchronized(sessionTransition) {
            val waiting = _transfers.value.filter { it.awaitingReconnect }.mapNotNull { transfer ->
                handles[transfer.id]?.takeIf { it.identity == identity }?.let { transfer.id to it }
            }.toMap()
            if (waiting.isEmpty()) return
            waiting.values.forEach { handle ->
                handle.request = handle.request.onSession(sessionId)
                handle.connection = connection
            }
            _transfers.update { current ->
                current.map { if (it.id in waiting) TransferRebinding.reattach(it, sessionId) else it }
            }
        }
        MangoLog.info(MangoLogEvent.TRANSFER_REBOUND)
    }

    private fun enqueue(
        request: TransferRequest,
        direction: ScpTransferDirection,
        kind: ScpTransferKind,
        displayName: String,
        remotePath: String,
        localUri: String,
    ) {
        val transferId = UUID.randomUUID().toString()
        val identity = identityOf(request.sessionId)
        synchronized(sessionTransition) {
            handles[transferId] = TransferHandle(request, identity)
            _transfers.update { current ->
                current + ScpTransferState(
                    id = transferId,
                    sessionId = request.sessionId,
                    direction = direction,
                    displayName = displayName,
                    remotePath = remotePath,
                    phase = ScpTransferPhase.QUEUED,
                    kind = kind,
                    localUri = localUri,
                    profileId = identity?.profileId,
                )
            }
        }
        start(transferId)
    }

    private fun start(transferId: String, resume: Boolean = false) {
        val previous = handles[transferId] ?: return
        val handle = TransferHandle(previous.request, previous.identity, previous.createdTargets,
            progress = if (resume) previous.progress else TransferProgress(), drained = CompletableDeferred())
        val runId = UUID.randomUUID().toString()
        lateinit var predecessor: Job
        lateinit var boundRequest: TransferRequest
        var executionFailure: Exception? = null
        var canReleaseReservation = false
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                stagingReady.join()
                predecessor.join()
                if (resolveRun(runId) == null) throw CancellationException()
                canReleaseReservation = true
                val progress = handle.progress
                val offset = progress.exactBytes
                val completedItems = progress.completedItems
                update(runId) { it.copy(transferredBytes = offset, completedItems = completedItems,
                    skippedItems = progress.skipped.size) }
                supervisor.run(boundRequest.sessionId) {
                    withContext(Dispatchers.IO) {
                        handle.operation = BlockingOperation(idleMillis)
                        if (handle.stop != null) {
                            handle.operation?.close()
                            throw CancellationException()
                        }
                        try {
                            when (val request = boundRequest) {
                                is TransferRequest.FileDownload -> runFileDownload(runId, handle, request, offset)
                                is TransferRequest.DirectoryDownload -> runDirectoryDownload(runId, handle, request, offset, completedItems)
                                is TransferRequest.FileUpload -> runFileUpload(runId, handle, request, offset)
                                is TransferRequest.DirectoryUpload -> runDirectoryUpload(runId, handle, request, offset, completedItems)
                            }
                        } catch (error: RemoteFileException) {
                            // An oversized upload cannot resume. Its private part may already contain
                            // a full limit of data, and publishing failure can release the last carrier.
                            if (error.failure == RemoteFileFailure.TOO_LARGE) removeUploadParts(handle)
                            throw error
                        } finally {
                            handle.operation?.close()
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Transfer failures are task state, never unhandled application coroutine failures.
                executionFailure = failure
            }
        }
        handle.job = job
        synchronized(sessionTransition) {
            val current = _transfers.value.firstOrNull { it.id == transferId }
            val allowed = current != null && current.controllable && when {
                resume -> current.canResume && previous.stop != StopReason.CANCEL
                previous.job == null -> current.phase == ScpTransferPhase.QUEUED
                else -> current.canRetry
            }
            if (!allowed || handles[transferId] !== previous) {
                job.cancel()
                return
            }
            boundRequest = previous.request
            handle.request = boundRequest
            handle.connection = previous.connection
            // Even a run cancelled in the queue drains only after its predecessor does.
            predecessor = if (resume) previous.drained else cleanupTemporary(previous)
            handles[transferId] = handle
            runs[runId] = transferId to handle
            update(runId) { it.copy(phase = ScpTransferPhase.QUEUED, detail = null,
                totalBytes = if (resume) it.totalBytes else null, totalItems = if (resume) it.totalItems else null,
                resumeMetadataComplete = !resume || it.resumeMetadataComplete, rate = null,
                transferredBytes = if (resume) it.transferredBytes else 0,
                completedItems = if (resume) it.completedItems else 0, skippedItems = if (resume) it.skippedItems else 0,
                failedItems = 0, currentItem = null) }
        }
        job.invokeOnCompletion { completionFailure ->
            try {
                val error = completionFailure ?: executionFailure
                if (error != null && resolveRun(runId) != null) {
                    val phase = when (handle.stop) {
                        StopReason.PAUSE -> ScpTransferPhase.PAUSED
                        StopReason.CANCEL -> ScpTransferPhase.CANCELLED
                        null -> ScpTransferPhase.FAILED
                    }
                    val message = if (handle.stop == null) {
                        when {
                            error is RemoteFileException && error.failure == RemoteFileFailure.TOO_LARGE &&
                                (boundRequest is TransferRequest.FileUpload || boundRequest is TransferRequest.DirectoryUpload) ->
                                RemoteFileMessage.UploadTooLarge
                            handle.committing && error !is MetadataPreservationException && error !is SourceChangedException &&
                                error !is LocalDocumentWriteException -> RemoteFileMessage.CommitFailure
                            else -> error.toRemoteFileMessage()
                        }
                    } else null
                    // If the session ends next, this was the network going away; see onSessionEnded.
                    handle.failedOnConnection = message != null && TransferRebinding.mayBeConnectionLoss(message, handle.committing)
                    if (phase == ScpTransferPhase.FAILED) {
                        runCatching { onTaskFailure(error) }
                        // Failed transfers restart from scratch and no longer reserve unwritten bytes.
                        if (canReleaseReservation) handle.progress.localTemps.values.forEach(stagingBudget::release)
                    }
                    settle(runId, phase, handle.progress.exactBytes, handle.progress.completedItems, message)
                }
                if (handle.stop == StopReason.CANCEL) cleanupTemporary(handle)
            } finally {
                runs.remove(runId)
                predecessor.invokeOnCompletion { handle.drained.complete(Unit) }
            }
        }
        job.start()
    }

    /** Scans have a total sixty-second budget; byte transfers resume the thirty-second idle budget. */
    private suspend fun <T> scan(transferId: String, handle: TransferHandle, action: suspend () -> T): T {
        update(transferId) { it.copy(phase = ScpTransferPhase.SCANNING, rate = null) }
        handle.operation?.close()
        val scan = BlockingOperation(60_000)
        handle.operation = scan
        if (handle.stop != null) scan.close()
        try {
            if (!scan.shouldContinue()) throw CancellationException()
            return action()
        } finally {
            scan.close()
            handle.operation = BlockingOperation(idleMillis).also { if (handle.stop != null) it.close() }
        }
    }

    private suspend fun runFileDownload(
        transferId: String,
        handle: TransferHandle,
        request: TransferRequest.FileDownload,
        startOffset: Long,
    ) {
        val connection = connectionOf(request.sessionId).also { handle.connection = it }
        markPreparing(transferId)
        val observed = remoteFiles.identity(connection, request.remotePath, handle.control())
        val identity = handle.progress.sourceIdentity ?: observed.also { handle.progress.sourceIdentity = it }
        identity.requireMatches(observed, requireComplete = startOffset > 0)
        update(transferId) { it.copy(resumeMetadataComplete = identity.resumable, totalBytes = identity.size) }
        val throttle = ProgressThrottle()
        val reached = stagedDownload(transferId, handle, connection, request.remotePath, identity,
            request.destination, startOffset, createdDocument = request.createdDocument) { transferred, total ->
            handle.progress.exactBytes = transferred
            if (throttle.shouldEmit(transferred, total)) updateProgress(transferId, transferred, total)
        }
        settleAfterRun(transferId, handle, reached, completedItems = 0)
    }

    /** Approval survives pause; the final document is not created or opened for writing until commit. */
    private suspend fun stagedDownload(runId: String, handle: TransferHandle, connection: SshConnection,
        path: String, identity: SourceIdentity, destination: Uri?, offset: Long,
        createDestination: (() -> Uri)? = null, lookupDestination: (() -> Uri?)? = null,
        createdDocument: Boolean = false,
        progress: (Long, Long?) -> Unit): Long {
        markPreparing(runId)
        val saved = handle.progress.localApprovals[path]
        val initialUri = saved?.uri ?: destination
        fun observed(uri: Uri?): SourceIdentity? = uri?.let { documentIdentityOrAbsent(it, handle.control()) }
        val current = observed(initialUri)
        if (createdDocument && saved == null && current == null) throw SourceChangedException()
        val firstCreationObservation = !handle.createdTargets.containsKey(path)
        val createdTarget = if (createdDocument && current != null) handle.createdTargets.getOrPut(path) { current } else null
        val newTarget = saved == null && createdDocument && current != null && createdTarget == current &&
            (firstCreationObservation || current.resumable) && initialUri != null &&
            createdDocumentIsEmpty(initialUri, current, handle)
        val unchanged = saved != null && saved.confirmed && saved.target == current &&
            (current == null || current.resumable) && (saved.digest == null ||
                initialUri != null && java.security.MessageDigest.isEqual(saved.digest, streamDigest(openSource(initialUri, handle.control()), handle)))
        val choice = if (unchanged) saved.choice else decision(runId, handle, RemoteFilePaths.nameOf(path),
            ScpTransferDirection.DOWNLOAD, current != null && !newTarget, false, forcePrompt = saved != null)
        if (choice.action == TransferConflictAction.SKIP) { markSkipped(runId, handle, path); return 0 }
        var finalUri = if (choice.action == TransferConflictAction.SAVE_AS) requireNotNull(choice.localUri).toUri() else initialUri
        // A pause during provider lookup or hashing must not erase the fact that this file was confirmed.
        val newDocument = if (choice.action == TransferConflictAction.SAVE_AS) choice.localDocumentCreated else newTarget
        if (!unchanged) handle.progress.localApprovals[path] = LocalApproval(finalUri, current, choice, null, confirmed = false)
        val target = if (unchanged || newTarget && choice.action != TransferConflictAction.SAVE_AS) current else observed(finalUri)
        if (!unchanged && newDocument && (finalUri == null || target == null || !createdDocumentIsEmpty(finalUri, target, handle)))
            throw SourceChangedException()
        val approval = if (unchanged) saved else LocalApproval(finalUri, target, choice,
            if (choice.verifySha256 && finalUri != null && target != null) streamDigest(openSource(finalUri, handle.control()), handle) else null,
            newDocument = newDocument)
        handle.progress.localApprovals[path] = approval
        val temporary = handle.progress.localTemps[path] ?: File.createTempFile("mangossh-transfer-", ".part", context.cacheDir)
            .also { handle.progress.localTemps[path] = it }
        if (offset > 0 && temporary.length() != offset) throw SourceChangedException()
        identity.requireMatches(remoteFiles.identity(connection, path, handle.control()), offset > 0)
        if (offset == 0L) java.io.FileOutputStream(temporary).use { }
        stagingBudget.reserve(temporary, identity.size)
        val output = stagingBudget.output(temporary, java.io.FileOutputStream(temporary, offset > 0))
        handle.operation?.ownLocal(output)
        val bytes = try {
            markRunning(runId)
            remoteFiles.download(connection, path, output, offset, identity, handle.control(), progress)
        } finally { handle.operation?.releaseLocal(output) }
        if (!handle.control().shouldContinue()) return bytes
        update(runId) { it.copy(phase = ScpTransferPhase.VERIFYING, rate = null) }
        if (temporary.length() != bytes) throw SourceChangedException()
        val expected = temporary.inputStream().use { streamDigest(it, handle) }
        if (choice.verifySha256 && !java.security.MessageDigest.isEqual(expected, remoteFiles.sha256(connection, path, handle.control())))
            throw SourceChangedException()
        if (approval.target != observed(finalUri)) throw SourceChangedException()
        // Even a provider with unknown/coarse metadata must not let an external
        // writer turn our new placeholder into an implicitly approved overwrite.
        if (approval.newDocument && (finalUri == null || approval.target == null ||
                !createdDocumentIsEmpty(finalUri, approval.target, handle))) throw SourceChangedException()
        if (approval.digest != null && finalUri != null && !java.security.MessageDigest.isEqual(approval.digest,
                streamDigest(openSource(finalUri, handle.control()), handle))) throw SourceChangedException()
        if (lookupDestination != null && choice.action != TransferConflictAction.SAVE_AS &&
            lookupDestination() != finalUri) throw SourceChangedException()
        beginCommit(runId, handle)
        var created: Uri? = null
        try {
            if (finalUri == null) {
                finalUri = createDownloadDestination(handle.control(), requireNotNull(createDestination))
                created = finalUri
                // Some providers auto-rename a create if the name was taken after the last lookup.
                if (lookupDestination != null && lookupDestination() != finalUri) throw SourceChangedException()
            }
            val committedUri = requireNotNull(finalUri)
            if (handle.request is TransferRequest.FileDownload) update(runId) { it.copy(localUri = committedUri.toString()) }
            val target = handle.control().localIo {
                openDownloadTarget(runId, committedUri, 0, allowWriteFallback = approval.newDocument || created != null)
                    .stream
                    .also { handle.control().ownLocal(it) }
            }
            try {
                temporary.inputStream().use { input ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        if (!handle.control().shouldContinue()) throw java.io.InterruptedIOException()
                        val count = input.read(buffer)
                        if (count < 0) break
                        handle.control().localIo { target.write(buffer, 0, count) }
                        handle.control().progressed()
                    }
                }
            } finally { handle.control().releaseLocal(target) }
            val actual = streamDigest(openSource(committedUri, handle.control()), handle)
            if (!java.security.MessageDigest.isEqual(expected, actual)) throw java.io.IOException()
            temporary.delete(); stagingBudget.release(temporary); handle.progress.localTemps.remove(path)
            synchronized(handle) { handle.committing = false }
            return bytes
        } catch (failure: Exception) {
            created?.let(::deleteCreatedDownload)
            throw failure
        }
    }

    /** Keeps a newly created URI recoverable even if localIo stops waiting for the provider. */
    private fun createDownloadDestination(control: TransferControl, create: () -> Uri): Uri {
        val lock = Any()
        var abandoned = false
        var created: Uri? = null
        return try {
            control.localIo {
                if (!control.shouldContinue()) throw java.io.InterruptedIOException()
                val uri = create()
                val discard = synchronized(lock) {
                    if (abandoned) true else {
                        created = uri
                        false
                    }
                }
                if (discard) deleteCreatedDownload(uri)
                uri
            }
        } catch (failure: Throwable) {
            val rejected = synchronized(lock) {
                abandoned = true
                created
            }
            // The provider cleanup must still run if the whole transfer scope was cancelled.
            if (rejected != null) Dispatchers.IO.asExecutor().execute { deleteCreatedDownload(rejected) }
            throw failure
        }
    }

    private fun deleteCreatedDownload(uri: Uri) {
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
    }

    private fun documentIdentityOrAbsent(uri: Uri, control: TransferControl): SourceIdentity? = try {
        documentIdentity(uri, control)
    } catch (_: SourceChangedException) { null }

    /** Creation provenance plus a bounded content read; size == 0 alone never grants permission. */
    private fun createdDocumentIsEmpty(uri: Uri, expected: SourceIdentity, handle: TransferHandle): Boolean {
        if (expected.size != null && expected.size != 0L) return false
        val control = handle.control()
        val input = openSource(uri, control)
        val empty = try { control.localIo { input.read() } == -1 } finally { control.releaseLocal(input) }
        expected.requireMatches(documentIdentity(uri, control))
        return empty
    }

    private fun beginCommit(runId: String, handle: TransferHandle) = synchronized(sessionTransition) {
        if (resolveRun(runId) == null || handle.stop != null || !handle.control().shouldContinue()) throw CancellationException()
        handle.committing = true
        update(runId) { it.copy(phase = ScpTransferPhase.COMMITTING, rate = null) }
    }

    private suspend fun markSkipped(runId: String, handle: TransferHandle, path: String) {
        handle.progress.localTemps[path]?.let { temporary ->
            if (temporary.delete()) handle.progress.localTemps.remove(path)
            stagingBudget.release(temporary)
        }
        handle.progress.remoteTemps[path]?.let { (temporary, token) ->
            handle.connection?.let { connection ->
                if (runCatching { remoteFiles.removeTemporary(connection, temporary, token) }.isSuccess) handle.progress.remoteTemps.remove(path)
            }
        }
        handle.progress.skipped += path
        update(runId) { it.copy(skippedItems = handle.progress.skipped.size) }
    }

    private fun streamDigest(input: InputStream, handle: TransferHandle): ByteArray {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32 * 1024)
        handle.control().ownLocal(input)
        try {
            while (true) {
                if (!handle.control().shouldContinue()) throw java.io.InterruptedIOException()
                val count = handle.control().localIo { input.read(buffer) }
                if (count < 0) break
                if (count == 0) continue
                digest.update(buffer, 0, count)
                handle.control().progressed()
            }
            return digest.digest()
        } finally { handle.control().releaseLocal(input) }
    }

    private suspend fun runFileUpload(
        transferId: String,
        handle: TransferHandle,
        request: TransferRequest.FileUpload,
        startOffset: Long,
    ) {
        val connection = connectionOf(request.sessionId).also { handle.connection = it }
        markPreparing(transferId)
        val observed = documentIdentity(request.source, handle.control())
        requireUploadSize(observed.size, maxUploadBytes)
        val identity = handle.progress.sourceIdentity ?: observed.also { handle.progress.sourceIdentity = it }
        identity.requireMatches(observed, requireComplete = startOffset > 0)
        update(transferId) { it.copy(resumeMetadataComplete = identity.resumable, totalBytes = identity.size) }
        val throttle = ProgressThrottle()
        val transferred = stagedUpload(transferId, handle, connection, request.source, identity,
            request.remoteDirectory, request.fileName, startOffset) { bytes, total ->
            handle.progress.exactBytes = bytes
            if (throttle.shouldEmit(bytes, total)) updateProgress(transferId, bytes, total)
        }
        settleAfterRun(transferId, handle, transferred, completedItems = 0)
    }

    /** Each resumed file keeps the exact target the user approved, separately from task-wide policy. */
    private suspend fun stagedUpload(runId: String, handle: TransferHandle, connection: SshConnection,
        source: Uri, identity: SourceIdentity, directory: String, name: String, offset: Long, promptName: String = name,
        progress: (Long, Long?) -> Unit): Long {
        markPreparing(runId)
        val platform = remoteFiles.platform(connection, directory)
        val original = RemoteFilePaths.join(directory, RemoteWriteNames.requireName(name, platform))
        val saved = handle.progress.remoteApprovals[original]
        var destination = saved?.destination ?: original
        RemoteWriteNames.requireName(RemoteFilePaths.nameOf(destination), platform)
        var target = remoteFiles.inspectTarget(connection, destination, handle.control())
        val unchanged = saved != null && saved.confirmed && saved.target.matches(target) &&
            (saved.choice.action != TransferConflictAction.REPLACE || target.identity == null || target.atomicReplace) &&
            (target.identity == null || target.identity.resumable) && (saved.digest == null ||
                java.security.MessageDigest.isEqual(saved.digest, remoteFiles.sha256(connection, destination, handle.control())))
        val choice = if (unchanged) saved.choice else decision(runId, handle, promptName, ScpTransferDirection.UPLOAD,
            target.identity != null, target.atomicReplace, forcePrompt = saved != null, remotePlatform = platform)
        if (choice.action == TransferConflictAction.SKIP) { markSkipped(runId, handle, original); return 0 }
        if (!unchanged) {
            if (choice.action == TransferConflictAction.SAVE_AS)
                destination = RemoteFilePaths.join(directory, RemoteWriteNames.requireName(choice.alternateName.orEmpty(), platform))
            handle.progress.remoteApprovals[original] = RemoteApproval(destination, target, choice, null, confirmed = false)
            if (choice.action == TransferConflictAction.SAVE_AS) {
                target = remoteFiles.inspectTarget(connection, destination, handle.control())
                if (target.identity != null) throw SourceChangedException()
            }
        }
        val approval = if (unchanged) saved else RemoteApproval(destination, target, choice,
            if (choice.verifySha256 && target.identity != null) remoteFiles.sha256(connection, destination, handle.control()) else null)
        handle.progress.remoteApprovals[original] = approval
        identity.requireMatches(documentIdentity(source, handle.control()), offset > 0)
        val control = handle.control()
        val input = openSource(source, control)
        val result = try {
            val owned = handle.progress.remoteTemps[original] ?: UUID.randomUUID().toString().let { token ->
                (remoteFiles.reserveTemporary(connection, directory, token, control) to token)
                    .also { handle.progress.remoteTemps[original] = it }
            }
            markRunning(runId)
            remoteFiles.upload(connection, input, directory, RemoteFilePaths.nameOf(owned.first), offset,
                identity.size, maxUploadBytes, control, progress)
        } finally { control.releaseLocal(input) }
        val owned = handle.progress.remoteTemps.getValue(original)
        if (!handle.control().shouldContinue()) return result.transferredBytes
        update(runId) { it.copy(phase = ScpTransferPhase.VERIFYING, rate = null) }
        identity.requireMatches(documentIdentity(source, handle.control()))
        if (choice.verifySha256) {
            val digest = streamDigest(openSource(source, handle.control()), handle)
            identity.requireMatches(documentIdentity(source, handle.control()))
            if (!java.security.MessageDigest.isEqual(digest, remoteFiles.sha256(connection, owned.first, handle.control())))
                throw SourceChangedException()
        }
        beginCommit(runId, handle)
        remoteFiles.commitTemporary(connection, owned.first, destination, approval.target,
            choice.action == TransferConflictAction.DIRECT_OVERWRITE, handle.control(), approval.digest)
        handle.progress.remoteTemps.remove(original)
        synchronized(handle) { handle.committing = false }
        return result.transferredBytes
    }

    /**
     * Downloads a remote tree, one file at a time.
     *
     * Resuming is file-grained: files already finished are skipped and the file
     * that was interrupted is transferred again from its start, which avoids
     * tracking a separate offset for every entry of the tree.
     */
    private suspend fun runDirectoryDownload(
        transferId: String,
        handle: TransferHandle,
        request: TransferRequest.DirectoryDownload,
        startOffset: Long,
        completedItems: Int,
    ) {
        val connection = connectionOf(request.sessionId).also { handle.connection = it }
        markPreparing(transferId)
        val resuming = handle.progress.remoteWalk != null
        val walk = handle.progress.remoteWalk ?: scan(transferId, handle) { remoteFiles.walk(
            connection = connection,
            root = request.remotePath,
            maxEntries = MAX_TRANSFER_TREE_ENTRIES,
            maxDepth = MAX_TRANSFER_TREE_DEPTH,
            control = handle.control(),
        ) }.also { handle.progress.remoteWalk = it }
        if (walk.truncated) throw TransferTreeTooLargeException()
        val total = walk.totalBytes.takeIf { it >= 0 && walk.files.all { file -> file.sizeBytes != null && file.sizeBytes >= 0 } }
        val complete = total != null && walk.files.all { it.modifiedEpochMillis != null }
        update(transferId) { state ->
            state.copy(
                phase = ScpTransferPhase.PREPARING,
                resumeMetadataComplete = complete,
                totalItems = walk.files.size,
                totalBytes = total,
                detail = skippedDetail(walk.skippedEntries),
            )
        }

        if (resuming) {
            remoteFiles.verifyIdentities(
                connection,
                walk.files.map { entry -> SourceIdentity(entry.absolutePath, entry.sizeBytes, entry.modifiedEpochMillis) },
                handle.control(),
            )
        }
        val resolver = context.contentResolver
        val treeUri = request.destinationTree
        val rootName = RemoteFilePaths.nameOf(request.remotePath).takeIf { it != RemoteFilePaths.ROOT }
            ?: FALLBACK_DIRECTORY_NAME
        val destinationRoot = LocalDocumentTree.rootOf(treeUri)
        if (!handle.progress.directoryApproved) {
            val destinationName = LocalDocumentTree.queryDocument(resolver, destinationRoot,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), handle.control()) { cursor ->
                if (!cursor.moveToFirst()) throw LocalDocumentException()
                cursor.getString(0).orEmpty().ifBlank { DocumentsContract.getTreeDocumentId(treeUri) }
            }
            // Approve the complete manifest before creating even an empty destination folder.
            // This selects verification for new files; existing targets still need file-level approval.
            decision(transferId, handle, rootName, ScpTransferDirection.DOWNLOAD, false, false,
                forcePrompt = true,
                directoryPreview = DirectoryPreview(walk.files.size, walk.directories.size, total),
                destinationDirectory = "$destinationName/$rootName")
            handle.progress.directoryApproved = true
        }
        val targets = LocalDocumentTree.Targets(resolver, treeUri, handle.control())
        val localRoot = targets.directory(destinationRoot, rootName)
        // Providers may rename a created directory or use opaque document IDs.
        // Keep the actual result for Open; retries still use request.destinationTree.
        update(transferId) { it.copy(localUri = localRoot.toString()) }
        val directories = mutableMapOf("" to localRoot)
        walk.directories.forEach { relative ->
            val parent = directories.getValue(parentRelativePath(relative))
            directories[relative] = targets.directory(parent, relative.substringAfterLast('/'))
            handle.control().progressed()
        }

        var transferred = startOffset
        var completed = completedItems
        walk.files.filterNot { it.relativePath in handle.progress.completed }.forEach { entry ->
            if (handle.stop != null) {
                settleAfterRun(transferId, handle, transferred, completed)
                return
            }
            update(transferId) { state -> state.copy(currentItem = entry.relativePath, phase = ScpTransferPhase.PREPARING, rate = null) }
            val parent = directories[parentRelativePath(entry.relativePath)] ?: localRoot
            val name = entry.relativePath.substringAfterLast('/')
            val document = targets.findFile(parent, name)
            val throttle = ProgressThrottle()
            val base = transferred
            val fileBytes = stagedDownload(transferId, handle, connection, entry.absolutePath,
                SourceIdentity(entry.absolutePath, entry.sizeBytes, entry.modifiedEpochMillis), document, 0L,
                createDestination = { targets.createFile(parent, name, downloadDocumentMimeType(name)) },
                lookupDestination = { targets.findFile(parent, name) }) { fileTransferred, _ ->
                if (throttle.shouldEmit(base + fileTransferred, total))
                    updateProgress(transferId, base + fileTransferred, total)
            }
            if (handle.stop != null) {
                // The interrupted file restarts on resume, so only whole files count.
                settleAfterRun(transferId, handle, base, completed)
                return
            }
            transferred = base + fileBytes
            handle.progress.exactBytes = transferred
            handle.progress.completed += entry.relativePath
            completed += if (entry.absolutePath in handle.progress.skipped) 0 else 1
            handle.progress.completedItems = completed
            handle.control().progressed()
            updateProgress(transferId, transferred, total)
            update(transferId) { state -> state.copy(completedItems = completed) }
        }
        settleAfterRun(transferId, handle, transferred, completed)
    }

    /** Uploads a picked local folder, mirroring [runDirectoryDownload]. */
    private suspend fun runDirectoryUpload(
        transferId: String,
        handle: TransferHandle,
        request: TransferRequest.DirectoryUpload,
        startOffset: Long,
        completedItems: Int,
    ) {
        val connection = connectionOf(request.sessionId).also { handle.connection = it }
        markPreparing(transferId)
        val resolver = context.contentResolver
        val resuming = handle.progress.localWalk != null
        val walk = handle.progress.localWalk ?: scan(transferId, handle) { LocalDocumentTree.walk(
            resolver = resolver,
            treeUri = request.sourceTree,
            maxEntries = MAX_TRANSFER_TREE_ENTRIES,
            maxDepth = MAX_TRANSFER_TREE_DEPTH,
            parentControl = handle.control(),
        ) }.also { handle.progress.localWalk = it }
        if (walk.truncated) throw TransferTreeTooLargeException()
        // Refuse the entire tree before any directory is created or an earlier file is committed.
        walk.files.forEach { requireUploadSize(it.sizeBytes, maxUploadBytes) }
        // Computing knownTotalBytes walks the manifest. Do it once, never for each chunk.
        val total = walk.knownTotalBytes?.takeIf { it >= 0 }
        val complete = total != null && walk.files.all { it.modifiedEpochMillis != null }
        update(transferId) { state ->
            state.copy(phase = ScpTransferPhase.PREPARING, resumeMetadataComplete = complete,
                totalItems = walk.files.size, totalBytes = total)
        }

        if (resuming) walk.files.forEach { entry ->
            SourceIdentity(entry.documentUri.toString() + "#" + entry.relativePath.substringAfterLast('/'), entry.sizeBytes, entry.modifiedEpochMillis)
                .requireMatches(documentIdentity(entry.documentUri, handle.control()), true)
            handle.control().progressed()
        }
        val rootName = walk.name
        val platform = remoteFiles.platform(connection, request.remoteDirectory)
        RemoteWriteNames.requireTree(rootName, walk.directories, walk.files.asSequence().map { it.relativePath }, platform)
        handle.progress.remoteApprovals.values.forEach { approval ->
            RemoteWriteNames.requireName(RemoteFilePaths.nameOf(approval.destination), platform)
        }
        val remoteRoot = RemoteFilePaths.join(request.remoteDirectory, rootName)
        if (!handle.progress.directoryApproved) {
            decision(transferId, handle, rootName, ScpTransferDirection.UPLOAD, false, false,
                forcePrompt = true,
                directoryPreview = DirectoryPreview(walk.files.size, walk.directories.size, total),
                destinationDirectory = remoteRoot)
            handle.progress.directoryApproved = true
        }
        remoteFiles.mkdirsIfMissing(
            connection,
            listOf(remoteRoot) + walk.directories.map { relative -> RemoteFilePaths.resolve(remoteRoot, relative) },
            handle.control(),
        )

        var transferred = startOffset
        var completed = completedItems
        walk.files.filterNot { it.relativePath in handle.progress.completed }.forEach { entry ->
            if (handle.stop != null) {
                settleAfterRun(transferId, handle, transferred, completed)
                return
            }
            update(transferId) { state -> state.copy(currentItem = entry.relativePath, phase = ScpTransferPhase.PREPARING, rate = null) }
            val remoteDirectory = RemoteFilePaths.resolve(
                remoteRoot,
                parentRelativePath(entry.relativePath),
            )
            val throttle = ProgressThrottle()
            val base = transferred
            val identity = SourceIdentity(entry.documentUri.toString() + "#" + entry.relativePath.substringAfterLast('/'), entry.sizeBytes, entry.modifiedEpochMillis)
            identity.requireMatches(documentIdentity(entry.documentUri, handle.control()))
            val fileBytes = stagedUpload(transferId, handle, connection, entry.documentUri, identity,
                remoteDirectory, entry.relativePath.substringAfterLast('/'), 0L, promptName = entry.relativePath) { fileTransferred, _ ->
                if (throttle.shouldEmit(base + fileTransferred, total))
                    updateProgress(transferId, base + fileTransferred, total)
            }
            if (handle.stop != null) {
                settleAfterRun(transferId, handle, base, completed)
                return
            }
            identity.requireMatches(documentIdentity(entry.documentUri, handle.control()))
            transferred = base + fileBytes
            handle.progress.exactBytes = transferred
            handle.progress.completed += entry.relativePath
            completed += if (RemoteFilePaths.join(remoteDirectory, entry.relativePath.substringAfterLast('/')) in handle.progress.skipped) 0 else 1
            handle.progress.completedItems = completed
            handle.control().progressed()
            updateProgress(transferId, transferred, total)
            update(transferId) { state -> state.copy(completedItems = completed) }
        }
        settleAfterRun(transferId, handle, transferred, completed)
    }

    /** Removes only registered, token-matched parts. Keep failed entries for a later cleanup attempt. */
    private suspend fun removeUploadParts(handle: TransferHandle) {
        val connection = handle.connection
        val parts = handle.progress.remoteTemps
        for ((destination, owned) in parts) {
            if (connection != null && runCatching { remoteFiles.removeTemporary(connection, owned.first, owned.second) }.isSuccess) {
                parts.remove(destination, owned)
            } else {
                MangoLog.warn(MangoLogEvent.TRANSFER_REMOTE_TEMP_CLEANUP_FAILED)
            }
        }
    }

    /** Cleanup never resolves a new connection or deletes the destination chosen by the user. */
    private fun cleanupTemporary(handle: TransferHandle): Job = synchronized(handle.progress) {
        val progress = handle.progress
        progress.cleanup ?: scope.launch(Dispatchers.IO) {
            handle.drained.join()
            progress.localTemps.values.forEach { it.delete(); stagingBudget.release(it) }
            progress.localTemps.clear()
            removeUploadParts(handle)
        }.also { progress.cleanup = it }
    }

    private fun settleAfterRun(
        transferId: String,
        handle: TransferHandle,
        transferredBytes: Long,
        completedItems: Int,
    ) {
        val phase = when (handle.stop) {
            StopReason.PAUSE -> ScpTransferPhase.PAUSED
            StopReason.CANCEL -> ScpTransferPhase.CANCELLED
            null -> ScpTransferPhase.COMPLETED
        }
        settle(transferId, phase, transferredBytes, completedItems)
    }

    private fun settle(
        transferId: String,
        phase: ScpTransferPhase,
        transferredBytes: Long,
        completedItems: Int,
        detail: RemoteFileMessage? = null,
    ) {
        val resolved = resolveRun(transferId) ?: return
        var sessionId: String? = null
        _transfers.update { current ->
            current.map { state ->
                if (state.id == resolved && state.controllable && resolveRun(transferId) != null) {
                    sessionId = state.sessionId
                    state.copy(
                        phase = phase,
                        rate = null,
                        transferredBytes = transferredBytes,
                        completedItems = completedItems,
                        failedItems = if (phase == ScpTransferPhase.FAILED) 1 else state.failedItems,
                        currentItem = null,
                        detail = detail ?: state.detail,
                    )
                } else {
                    state
                }
            }
        }
        // A transfer-only connection stays open until the queue that kept it
        // alive after the browser closed has drained.
        sessionId?.let(onSessionIdle)
    }

    private fun markPreparing(transferId: String) {
        update(transferId) { it.copy(phase = ScpTransferPhase.PREPARING, rate = null) }
    }

    private fun markRunning(transferId: String) {
        update(transferId) { state -> state.copy(phase = ScpTransferPhase.RUNNING) }
    }

    private fun resolveRun(id: String): String? {
        val run = runs[id] ?: return id.takeIf { handles.containsKey(it) }
        return run.first.takeIf { handles[it] === run.second }
    }

    private fun update(transferId: String, transform: (ScpTransferState) -> ScpTransferState) {
        val resolved = resolveRun(transferId) ?: return
        _transfers.update { current ->
            current.map { state -> if (state.id == resolved && state.controllable && resolveRun(transferId) != null) transform(state) else state }
        }
    }

    private fun updateProgress(transferId: String, transferred: Long, total: Long?) {
        // Compute once, outside the retryable StateFlow transform, on this run's worker.
        val rate = runs[transferId]?.second?.speed?.observe(transferred, android.os.SystemClock.elapsedRealtime())
        update(transferId) { state ->
            state.copy(transferredBytes = transferred, totalBytes = total ?: state.totalBytes,
                rate = rate.takeIf { state.phase == ScpTransferPhase.RUNNING })
        }
    }

    /**
     * Opens a download destination, appending when the transfer is resuming.
     *
     * Not every document provider supports append mode, and the partial file may
     * have been touched between the pause and the resume, so the local length is
     * verified first and a mismatch restarts the transfer from the beginning.
     */
    private fun openDownloadTarget(
        transferId: String,
        destination: Uri,
        startOffset: Long,
        allowWriteFallback: Boolean = false,
    ): DownloadTarget {
        val resolver = context.contentResolver
        if (startOffset > 0L) {
            if (documentLength(destination) != startOffset) throw SourceChangedException()
            val appended = resolver.openOutputStream(destination, "wa") ?: throw LocalDocumentException()
            return DownloadTarget(appended, startOffset)
        }
        val stream = try {
            try {
                resolver.openOutputStream(destination, "wt")
            } catch (unsupported: Exception) {
                if (!allowWriteFallback || (unsupported !is UnsupportedOperationException && unsupported !is IllegalArgumentException)) {
                    throw unsupported
                }
                resolver.openOutputStream(destination, "w")
            } ?: throw LocalDocumentWriteException()
        } catch (error: Exception) {
            MangoLog.warn(MangoLogEvent.TRANSFER_LOCAL_TARGET_OPEN_FAILED, error)
            throw LocalDocumentWriteException(error)
        }
        return DownloadTarget(stream, 0L)
    }

    private fun openSource(source: Uri, control: TransferControl): InputStream = try {
        control.localIo {
            (context.contentResolver.openInputStream(source) ?: throw LocalDocumentException()).also(control::ownLocal)
        }
    } catch (error: LocalDocumentException) {
        throw error
    } catch (error: Exception) {
        throw LocalDocumentException(error)
    }

    private fun documentIdentity(uri: Uri, control: TransferControl): SourceIdentity {
        val columns = arrayOf(DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        return LocalDocumentTree.queryDocument(context.contentResolver, uri, columns, control) { cursor ->
            if (!cursor.moveToFirst()) throw SourceChangedException()
            SourceIdentity(uri.toString() + "#" + cursor.getString(2), if (cursor.isNull(0)) null else cursor.getLong(0).takeIf { it >= 0 },
                if (cursor.isNull(1)) null else cursor.getLong(1).takeIf { it > 0 })
        }
    }

    /** Reads the byte length of a selected document, or null when unavailable. */
    private fun documentLength(uri: Uri): Long? = runCatching {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
            descriptor.length.takeIf { it >= 0 }
        }
    }.getOrNull()

    private fun skippedDetail(skippedEntries: Int): RemoteFileMessage? = skippedEntries
        .takeIf { it > 0 }
        ?.let(RemoteFileMessage::LinksSkipped)

    /** Returns the `/`-separated parent of a relative path, or `""` at the top. */
    private fun parentRelativePath(relativePath: String): String =
        if (relativePath.contains('/')) relativePath.substringBeforeLast('/') else ""

    /** A complete manifest summary shared by local uploads and remote downloads. */
    private data class DirectoryPreview(val totalFiles: Int, val totalDirectories: Int, val totalBytes: Long?)

    private data class RemoteApproval(val destination: String, val target: RemoteTarget,
        val choice: TransferConflictDecision, val digest: ByteArray?, val confirmed: Boolean = true)
    private data class LocalApproval(val uri: Uri?, val target: SourceIdentity?,
        val choice: TransferConflictDecision, val digest: ByteArray?, val confirmed: Boolean = true,
        val newDocument: Boolean = false)

    private class DownloadTarget(val stream: OutputStream, val offset: Long)

    private enum class StopReason { PAUSE, CANCEL }

    /** Retained across resumes. Mutable collections are accessed after the preceding run drains. */
    private class TransferProgress {
        @Volatile var exactBytes = 0L
        @Volatile var completedItems = 0
        var sourceIdentity: SourceIdentity? = null
        var remoteWalk: RemoteTreeWalk? = null
        var localWalk: LocalTreeWalk? = null
        var directoryApproved = false
        val completed = mutableSetOf<String>()
        val localTemps = ConcurrentHashMap<String, File>()
        val remoteTemps = ConcurrentHashMap<String, Pair<String, String>>()
        var optionsChosen = false
        var verifySha256 = false
        var taskDecision: TransferConflictDecision? = null
        val skipped = mutableSetOf<String>()
        val remoteApprovals = mutableMapOf<String, RemoteApproval>()
        val localApprovals = mutableMapOf<String, LocalApproval>()
        var cleanup: Job? = null
    }

    private class TransferHandle(@Volatile var request: TransferRequest, val identity: TransferHostIdentity?,
        creationObservations: ConcurrentHashMap<String, SourceIdentity> = ConcurrentHashMap(),
        val progress: TransferProgress = TransferProgress(),
        val drained: CompletableDeferred<Unit> = CompletableDeferred(Unit),
    ) {
        val speed = TransferRateEstimator()
        @Volatile var job: Job? = null
        @Volatile var stop: StopReason? = null
        @Volatile var operation: BlockingOperation? = null
        @Volatile var connection: SshConnection? = null
        @Volatile var committing = false
        /** The last run failed with a generic I/O error, as a dropped connection does. */
        @Volatile var failedOnConnection = false
        /** Request-owned: even cancelling a queued resume must not lose the original observation. */
        val createdTargets = creationObservations

        fun control(): TransferControl = checkNotNull(operation)
    }

    /** Everything needed to run one transfer again from the start. */
    private sealed interface TransferRequest {
        val sessionId: String

        /** The same request carried by another session to the same server. */
        fun onSession(sessionId: String): TransferRequest = when (this) {
            is FileDownload -> copy(sessionId = sessionId)
            is DirectoryDownload -> copy(sessionId = sessionId)
            is FileUpload -> copy(sessionId = sessionId)
            is DirectoryUpload -> copy(sessionId = sessionId)
        }

        data class FileDownload(
            override val sessionId: String,
            val remotePath: String,
            val destination: Uri,
            val createdDocument: Boolean = false,
        ) : TransferRequest

        data class DirectoryDownload(
            override val sessionId: String,
            val remotePath: String,
            val destinationTree: Uri,
        ) : TransferRequest

        data class FileUpload(
            override val sessionId: String,
            val source: Uri,
            val fileName: String,
            val remoteDirectory: String,
        ) : TransferRequest

        data class DirectoryUpload(
            override val sessionId: String,
            val sourceTree: Uri,
            val remoteDirectory: String,
        ) : TransferRequest
    }

    /**
     * Rate limiter for transfer progress.
     *
     * A 32 KiB SFTP chunk arrives many times per second on a fast link, and
     * every update recomposes the transfer list, so intermediate progress is
     * only published on a time step. Completion always passes through.
     */
    private class ProgressThrottle {
        private var lastEmittedAtMillis = 0L

        fun shouldEmit(transferred: Long, total: Long?): Boolean {
            val now = System.nanoTime() / 1_000_000L
            val finished = total != null && transferred >= total
            val steppedTime = now - lastEmittedAtMillis >= PROGRESS_MIN_INTERVAL_MILLIS
            if (!finished && !steppedTime) return false
            lastEmittedAtMillis = now
            return true
        }
    }

    private companion object {
        const val PROGRESS_MIN_INTERVAL_MILLIS = 200L

        /** Used when a picked folder reports no name, or the remote root is transferred. */
        const val FALLBACK_DIRECTORY_NAME = "download"
    }
}
