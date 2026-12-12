package website.sung.mangossh.presentation

import android.content.ContentResolver
import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import website.sung.mangossh.R
import website.sung.mangossh.domain.ConnectionProfile
import website.sung.mangossh.security.AppAccessState
import website.sung.mangossh.session.BlockingOperation
import website.sung.mangossh.session.LocalDocumentTree
import website.sung.mangossh.session.RemoteClipboard
import website.sung.mangossh.session.RemoteFileEntry
import website.sung.mangossh.session.RemoteFileKind
import website.sung.mangossh.session.RemoteFilePaths
import website.sung.mangossh.session.RemoteItemOutcome
import website.sung.mangossh.session.RemoteLaunchRequest
import website.sung.mangossh.session.RemoteOperationKind
import website.sung.mangossh.session.RemoteOperationPhase
import website.sung.mangossh.session.RemoteOperationRequest
import website.sung.mangossh.session.RemoteOperationState
import website.sung.mangossh.session.RemoteOpenNames
import website.sung.mangossh.session.RemotePlatform
import website.sung.mangossh.session.ScpTransferState
import website.sung.mangossh.session.SessionEndedEvent
import website.sung.mangossh.session.SessionKind
import website.sung.mangossh.session.SshSessionController
import website.sung.mangossh.session.TerminalSessionPhase
import website.sung.mangossh.session.TerminalSessionState
import website.sung.mangossh.session.remoteMimeType

/**
 * Coordinates SFTP remote browsing, previews, transfers, and clipboard operations
 * for [MangoSshViewModel].
 */
internal class RemoteBrowserCoordinator(
    private val scope: CoroutineScope,
    private val resolver: ContentResolver,
    private val access: AppAccessState,
    private val sessionController: SshSessionController,
    private val sessions: StateFlow<List<TerminalSessionState>>,
    private val profiles: () -> List<ConnectionProfile>,
    private val authorizeSensitive: (Boolean?, () -> Unit) -> Boolean,
    private val reportMessage: (UiText) -> Unit,
    private val onSessionEndMessage: (SessionEndedEvent) -> UiText?,
    private val hasActiveOperations: (String) -> Boolean,
    private val cancelEditorOpen: () -> Unit,
    private val cancelEditorReads: () -> Unit,
    private val flushEditorDraft: () -> Unit,
) {
    private val _state = MutableStateFlow<RemoteBrowserUiState?>(null)
    val state: StateFlow<RemoteBrowserUiState?> = _state.asStateFlow()

    private val platformChoices = mutableMapOf<String, RemotePlatform>()
    private var browserJob: Job? = null
    private var previewJob: Job? = null
    private var symlinkJob: Job? = null
    private var openJob: Job? = null
    @Volatile private var openOperation: BlockingOperation? = null

    fun openForSession(sessionId: String) {
        val existing = _state.value
        if (existing != null && existing.sessionId == sessionId) return
        val session = sessions.value.firstOrNull { it.id == sessionId } ?: return
        close()
        _state.value = RemoteBrowserUiState(
            sessionId = sessionId,
            title = session.title,
            path = RemoteFilePaths.ROOT,
            platform = platformChoices[sessionId] ?: RemotePlatform.AUTO,
        )
        browserJob = scope.launch { openHomeDirectory(sessionId) }
    }

    fun openForProfile(profile: ConnectionProfile) {
        if (!authorizeSensitive(profile.requireReauthentication) { openForProfile(profile) }) return
        val existing = _state.value
        if (existing != null && existing.ownsSession && existing.profileId == profile.id) return
        close()
        val sessionId = runCatching { sessionController.connectForFileTransfer(profile) }
            .getOrElse { error ->
                reportMessage(sessionController.remoteFileMessage(error).toUiText())
                return
            }
        _state.value = RemoteBrowserUiState(
            sessionId = sessionId,
            title = profile.label,
            path = RemoteFilePaths.ROOT,
            isConnecting = true,
            ownsSession = true,
            profileId = profile.id,
        )
        browserJob = scope.launch {
            if (!awaitSessionOpen(sessionId)) return@launch
            _state.update { state ->
                if (state?.sessionId == sessionId) state.copy(isConnecting = false) else state
            }
            openHomeDirectory(sessionId)
        }
    }

    private suspend fun awaitSessionOpen(sessionId: String): Boolean = sessions
        .map { list -> list.firstOrNull { it.id == sessionId } }
        .first { it == null || it.phase == TerminalSessionPhase.OPEN }
        ?.phase == TerminalSessionPhase.OPEN

    private suspend fun openHomeDirectory(sessionId: String, requestedPath: String? = null) {
        val home = runCatching { sessionController.resolveRemoteHome(sessionId) }
            .forCurrentBrowserRead { cancelledDirectory(sessionId) }.getOrDefault(RemoteFilePaths.ROOT)
        _state.update { state ->
            if (state?.sessionId == sessionId) state.copy(homePath = home) else state
        }
        loadDirectory(sessionId, requestedPath ?: home)
    }

    private fun cancelledDirectory(sessionId: String) {
        _state.update { state ->
            if (state?.sessionId == sessionId && state.isLoading) {
                state.copy(isLoading = false, errorMessage = uiText(R.string.ui_cancelled))
            } else state
        }
    }

    fun home() {
        val current = _state.value ?: return
        val home = current.homePath ?: return
        if (home == current.path) return
        navigate(home)
    }

    fun navigate(path: String) {
        val current = _state.value ?: return
        if (path != current.path) cancelEditorOpen()
        symlinkJob?.cancel()
        symlinkJob = null
        browserJob?.cancel()
        browserJob = scope.launch { loadDirectory(current.sessionId, path) }
    }

    fun up() {
        val current = _state.value ?: return
        if (current.path == RemoteFilePaths.ROOT) return
        navigate(RemoteFilePaths.parentOf(current.path))
    }

    fun refresh() {
        val current = _state.value ?: return
        if (current.homePath == null && !current.isConnecting && !current.isLoading) {
            browserJob?.cancel()
            browserJob = scope.launch {
                _state.update { it?.copy(isLoading = true, errorMessage = null) }
                openHomeDirectory(current.sessionId, current.path.takeUnless { it == RemoteFilePaths.ROOT })
            }
        } else navigate(current.path)
    }

    fun close() {
        val current = _state.value
        cancelEditorReads()
        flushEditorDraft()
        symlinkJob?.cancel()
        symlinkJob = null
        browserJob?.cancel()
        browserJob = null
        previewJob?.cancel()
        previewJob = null
        cancelOpen()
        _state.value = null
        if (current?.ownsSession == true) {
            sessionController.releaseFileTransferSession(current.sessionId)
        }
    }

    fun openEntry(entry: RemoteFileEntry) {
        val current = _state.value ?: return
        when (entry.kind) {
            RemoteFileKind.DIRECTORY -> navigate(entry.path)
            RemoteFileKind.SYMLINK -> {
                symlinkJob?.cancel()
                symlinkJob = scope.launch {
                    val kind = runCatching { sessionController.resolveRemoteKind(current.sessionId, entry.path) }
                        .forCurrentBrowserRead {}.getOrDefault(RemoteFileKind.FILE)
                    if (_state.value?.sessionId != current.sessionId) return@launch
                    if (kind == RemoteFileKind.DIRECTORY) {
                        navigate(entry.path)
                    } else {
                        openFile(entry.path)
                    }
                }
            }

            RemoteFileKind.FILE, RemoteFileKind.OTHER -> openFile(entry.path)
        }
    }

    private fun openFile(path: String) {
        val mimeType = remoteMimeType(RemoteFilePaths.nameOf(path))
        if (RemoteOpenNames.isStreamable(mimeType)) stream(path) else preview(path)
    }

    fun openWithApp(path: String) {
        val current = _state.value ?: return
        cancelOpen()
        val sessionId = current.sessionId
        val operation = BlockingOperation()
        openOperation = operation
        _state.update { it?.copy(opening = RemoteOpenUiState(path = path)) }
        openJob = scope.launch {
            var lastProgressAt = 0L
            val result = runCatching {
                sessionController.downloadForOpening(sessionId, path, operation) { transferred, total ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastProgressAt < PROGRESS_INTERVAL_MILLIS && transferred != total) return@downloadForOpening
                    lastProgressAt = now
                    _state.update { state ->
                        val opening = state?.opening?.takeIf {
                            openOperation === operation && it.path == path && state.sessionId == sessionId
                        }
                        if (opening == null) state else state.copy(opening = opening.copy(transferredBytes = transferred, totalBytes = total))
                    }
                }
            }
            operation.close()
            finishOpen(sessionId, path, result)
        }
    }

    fun stream(path: String) {
        val current = _state.value ?: return
        cancelOpen()
        val sessionId = current.sessionId
        _state.update { it?.copy(opening = RemoteOpenUiState(path = path, streaming = true)) }
        openJob = scope.launch {
            finishOpen(sessionId, path, runCatching { sessionController.prepareRemoteStream(sessionId, path) })
        }
    }

    private suspend fun finishOpen(sessionId: String, path: String, result: Result<RemoteLaunchRequest>) {
        result.forCurrentBrowserRead {
            _state.update { state ->
                if (state?.sessionId == sessionId && state.opening?.path == path) state.copy(opening = null) else state
            }
        }
        val stillWanted = _state.value?.let { it.sessionId == sessionId && it.opening?.path == path } == true
        if (!stillWanted) return
        _state.update { state ->
            state?.copy(opening = null, pendingLaunch = result.getOrNull() ?: state.pendingLaunch)
        }
        result.exceptionOrNull()?.let { error ->
            if (error !is java.io.InterruptedIOException) reportMessage(sessionController.remoteFileMessage(error).toUiText())
        }
    }

    fun cancelOpen() {
        openOperation?.close()
        openOperation = null
        openJob?.cancel()
        openJob = null
        _state.update { state -> state?.copy(opening = null) }
    }

    fun consumeLaunch() {
        _state.update { state -> state?.copy(pendingLaunch = null) }
    }

    fun preview(path: String) {
        val current = _state.value ?: return
        if (current.preview?.path != path) cancelEditorOpen()
        _state.value = current.copy(preview = RemotePreviewUiState(path = path))
        previewJob?.cancel()
        previewJob = scope.launch {
            val result = runCatching { sessionController.readRemoteTextPreview(current.sessionId, path) }
                .forCurrentBrowserRead {
                    _state.update { state ->
                        if (state?.sessionId == current.sessionId && state.preview?.path == path) state.copy(preview = null)
                        else state
                    }
                }
            val preview = result.fold(
                onSuccess = { content ->
                    RemotePreviewUiState(path = path, isLoading = false, content = content, isBinary = content == null)
                },
                onFailure = { error ->
                    RemotePreviewUiState(path = path, isLoading = false, errorMessage = sessionController.remoteFileMessage(error).toUiText())
                },
            )
            _state.update { state ->
                if (state?.sessionId == current.sessionId && state.preview?.path == path) state.copy(preview = preview) else state
            }
        }
    }

    fun dismissPreview() {
        cancelEditorOpen()
        previewJob?.cancel()
        previewJob = null
        _state.update { state -> state?.copy(preview = null) }
    }

    fun downloadFile(sessionId: String, remotePath: String, destination: Uri) {
        if (!pickerSessionStillOpen(sessionId)) return
        runCatching { sessionController.downloadRemoteFileToCreatedDocument(sessionId, remotePath, destination) }
            .onFailure { error -> reportMessage(sessionController.remoteFileMessage(error).toUiText()) }
    }

    fun downloadDirectory(sessionId: String, remotePath: String, destinationTree: Uri) {
        if (!pickerSessionStillOpen(sessionId)) return
        runCatching { sessionController.downloadRemoteDirectory(sessionId, remotePath, destinationTree) }
            .onFailure { error -> reportMessage(sessionController.remoteFileMessage(error).toUiText()) }
    }

    fun uploadFile(sessionId: String, remoteDirectory: String, source: Uri) {
        enqueueUpload(sessionId, source, isDirectory = false) { displayName ->
            sessionController.uploadRemoteFile(sessionId, source, displayName, remoteDirectory)
        }
    }

    fun uploadDirectory(sessionId: String, remoteDirectory: String, sourceTree: Uri) {
        enqueueUpload(sessionId, sourceTree, isDirectory = true) { displayName ->
            sessionController.uploadRemoteDirectory(sessionId, sourceTree, displayName, remoteDirectory)
        }
    }

    private fun enqueueUpload(sessionId: String, source: Uri, isDirectory: Boolean, upload: (String) -> Unit) {
        launchRemoteBrowserUpload(scope, access, resolver, sessionId, source, isDirectory, ::pickerSessionStillOpen) { displayName ->
            runCatching { upload(displayName) }
                .onFailure { error -> reportMessage(sessionController.remoteFileMessage(error).toUiText()) }
        }
    }

    private fun pickerSessionStillOpen(sessionId: String): Boolean {
        val open = sessionController.sessions.value.any { it.id == sessionId && it.phase == TerminalSessionPhase.OPEN }
        if (!open) reportMessage(uiText(R.string.remote_file_transfer_session_closed))
        return open
    }

    fun reconnectForTransfer(transfer: ScpTransferState) {
        val profile = profiles().firstOrNull { it.id == transfer.profileId }
        if (profile == null) {
            reportMessage(uiText(R.string.remote_file_transfer_session_closed))
            return
        }
        openForProfile(profile)
    }

    fun openDirectoryFromTransfer(transfer: ScpTransferState) {
        val session = sessions.value.firstOrNull { it.id == transfer.sessionId }
        if (session == null || session.phase != TerminalSessionPhase.OPEN) {
            reportMessage(uiText(R.string.remote_file_transfer_session_closed))
            return
        }
        if (_state.value?.sessionId == transfer.sessionId) {
            navigate(transfer.remotePath)
            return
        }
        close()
        _state.value = RemoteBrowserUiState(
            sessionId = transfer.sessionId,
            title = session.title,
            path = transfer.remotePath,
            ownsSession = session.kind == SessionKind.FILE_TRANSFER,
            profileId = session.profileId.takeIf { session.kind == SessionKind.FILE_TRANSFER },
        )
        browserJob = scope.launch { openHomeDirectory(transfer.sessionId, transfer.remotePath) }
    }

    /** Filtering never re-lists the directory and is cancelled by the next navigation or refresh. */
    fun changeListing(source: RemoteBrowserUiState, options: RemoteListingOptions) {
        if (access.locked.value || _state.value?.isCurrentListing(source) != true) return
        val generation = access.generation
        browserJob?.cancel()
        browserJob = scope.launch {
            val view = withContext(Dispatchers.Default) {
                options.project(source.entries, System.currentTimeMillis() / 1000)
            }
            if (access.locked.value || access.generation != generation) return@launch
            _state.update { current ->
                if (current?.isCurrentListing(source) == true) current.withListingView(view) else current
            }
        }
    }

    fun selectPath(source: RemoteBrowserUiState, path: String) {
        _state.update { state ->
            if (state?.isCurrentListing(source) != true || state.visibleEntries.none { it.path == path }) state
            else state.copy(selectedPaths = if (path in state.selectedPaths) state.selectedPaths - path else state.selectedPaths + path)
        }
    }

    fun selectAllPaths(source: RemoteBrowserUiState) {
        _state.update { it?.selectVisiblePaths(source) }
    }

    fun clearSelection() {
        _state.update { it?.copy(selectedPaths = emptySet()) }
    }

    fun copySelection(paths: List<String>, move: Boolean) {
        _state.update { state ->
            state?.copy(selectedPaths = emptySet(), clipboard = RemoteClipboard(state.sessionId, paths.toList(), move))
        }
    }

    fun clearClipboard() {
        _state.update { it?.copy(clipboard = null) }
    }

    fun changePlatform(platform: RemotePlatform) {
        val current = _state.value ?: return
        if (hasActiveOperations(current.sessionId)) return
        scope.launch {
            runCatching { sessionController.setRemotePlatform(current.sessionId, platform.resolve(current.path)) }
                .onSuccess {
                    platformChoices[current.sessionId] = platform
                    _state.update { if (it?.sessionId == current.sessionId) it.copy(platform = platform) else it }
                }
                .onFailure { if (it is CancellationException) throw it else reportMessage(sessionController.remoteFileMessage(it).toUiText()) }
        }
    }

    fun startOperation(request: RemoteOperationRequest) {
        val current = _state.value ?: return
        if (request.sessionId != current.sessionId || current.isConnecting) return
        sessionController.startRemoteOperation(request.copy(platform = current.platform.resolve(current.path)))
        clearSelection()
    }

    fun handleOperationsUpdate(operations: List<RemoteOperationState>, refreshed: MutableSet<String>, appliedMoves: MutableSet<String>) {
        val movedItems = operations.filter { it.request.kind == RemoteOperationKind.MOVE }
            .flatMap { task ->
                task.items.filter { it.outcome == RemoteItemOutcome.COMPLETED && appliedMoves.add("${task.id}:${it.path}") }
                    .map { task.request.sessionId to it.path }
            }
        val newlyFinished = operations.filter { !it.active && refreshed.add(it.id) }
        val current = _state.value ?: return
        val moved = movedItems.filter { it.first == current.sessionId }.map { it.second }.toSet()
        _state.update { state ->
            if (state?.sessionId == current.sessionId && state.clipboard?.move == true) {
                val clipboard = state.clipboard.copy(paths = state.clipboard.paths.filterNot { it in moved })
                state.copy(clipboard = clipboard.takeIf { it.paths.isNotEmpty() })
            } else state
        }
        val finished = newlyFinished.filter { it.request.sessionId == current.sessionId }
        if (finished.isNotEmpty()) {
            finished.firstOrNull { it.phase == RemoteOperationPhase.FAILED }?.let { failed ->
                reportMessage(failed.detail?.toUiText() ?: uiText(R.string.fm_failed))
            }
            refresh()
        }
    }

    fun handleSessionEnded(event: SessionEndedEvent) {
        if (_state.value?.sessionId == event.sessionId) {
            browserJob?.cancel()
            symlinkJob?.cancel()
            if (_state.value?.preview?.isLoading == true) dismissPreview()
            cancelOpen()
        }
        platformChoices.remove(event.sessionId)
        _state.update { state ->
            if (state?.sessionId != event.sessionId) {
                state
            } else {
                state.copy(
                    isConnecting = false,
                    isLoading = false,
                    clipboard = null,
                    selectedPaths = emptySet(),
                    errorMessage = onSessionEndMessage(event) ?: uiText(R.string.session_ended_connection_failed),
                )
            }
        }
    }

    private suspend fun loadDirectory(sessionId: String, path: String) {
        _state.update { state ->
            if (state?.sessionId != sessionId) state else state.copy(
                path = path, isLoading = true, errorMessage = null, selectedPaths = emptySet(),
                entries = if (state.path == path) state.entries else emptyList(),
                listingView = state.listingView.takeIf { state.path == path },
                truncated = state.path == path && state.truncated,
            )
        }
        runCatching { sessionController.listRemoteDirectory(sessionId, path) }
            .forCurrentBrowserRead { cancelledDirectory(sessionId) }
            .onSuccess { listing ->
                val options = _state.value?.takeIf { it.sessionId == sessionId && it.path == listing.path }
                    ?.listingView?.options
                val view = if (options == null) null else withContext(Dispatchers.Default) {
                    options.project(listing.entries, System.currentTimeMillis() / 1000)
                }
                _state.update { state ->
                    if (state?.sessionId != sessionId || state.path != path) state
                    else state.withLoadedListing(listing, view)
                }
            }
            .onFailure { error ->
                _state.update { state ->
                    if (state?.sessionId != sessionId) state else state.copy(
                        isLoading = false,
                        errorMessage = sessionController.remoteFileMessage(error).toUiText(),
                    )
                }
            }
    }

    private companion object {
        const val PROGRESS_INTERVAL_MILLIS = 200L
    }
}

/**
 * A cancelled authentication prompt can leave the terminal and the caller alive. End the current
 * loading indicator in that case. A superseded read, even one that returns an ordinary result
 * late, must never touch the next request for the same session and path.
 */
internal suspend fun <T> Result<T>.forCurrentBrowserRead(onPromptCancelled: () -> Unit): Result<T> {
    currentCoroutineContext().ensureActive()
    val error = exceptionOrNull()
    if (error is CancellationException) {
        onPromptCancelled()
        throw error
    }
    return this
}

/**
 * Accepts a consumed picker result into the view model's scope and keeps permission
 * tied to that result's lock generation and original open session during the query.
 */
internal fun launchRemoteBrowserUpload(
    scope: CoroutineScope,
    access: AppAccessState,
    resolver: ContentResolver,
    sessionId: String,
    source: Uri,
    isDirectory: Boolean,
    isSessionOpen: (String) -> Boolean,
    submit: (String) -> Unit,
): Job? {
    val generation = synchronized(access) { access.generation.takeUnless { access.locked.value } } ?: return null
    if (!isSessionOpen(sessionId)) return null
    return scope.launch {
        val displayName = withContext(Dispatchers.IO) {
            val document = if (isDirectory) runCatching { LocalDocumentTree.rootOf(source) }.getOrNull() else source
            document?.let { LocalDocumentTree.displayName(resolver, it) }.orEmpty()
        }
        synchronized(access) {
            if (!access.locked.value && access.generation == generation && isSessionOpen(sessionId)) {
                submit(displayName)
            }
        }
    }
}
