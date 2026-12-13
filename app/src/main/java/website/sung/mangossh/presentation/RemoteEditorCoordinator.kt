package website.sung.mangossh.presentation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import website.sung.mangossh.core.MangoLog
import website.sung.mangossh.core.MangoLogEvent
import website.sung.mangossh.data.drafts.DamagedDraftException
import website.sung.mangossh.data.drafts.DamagedDraftRevision
import website.sung.mangossh.data.drafts.DraftEntry
import website.sung.mangossh.data.drafts.DraftSlotChangedException
import website.sung.mangossh.data.drafts.RemoteDraft
import website.sung.mangossh.data.drafts.RemoteDraftCodec
import website.sung.mangossh.data.drafts.RemoteDraftStore
import website.sung.mangossh.session.AtomicReplaceUnavailableException
import website.sung.mangossh.session.EditableRemoteText
import website.sung.mangossh.session.MAX_REMOTE_PREVIEW_BYTES
import website.sung.mangossh.session.MetadataPreservationException
import website.sung.mangossh.session.QuickConnectIdentity
import website.sung.mangossh.session.RemoteOperationException
import website.sung.mangossh.session.RemoteOperationFailure
import website.sung.mangossh.session.SourceChangedException
import website.sung.mangossh.session.TransferHostIdentity
import website.sung.mangossh.session.TextDiff

/** Identifies one editing instance even across successive opens of the same path and session. */
internal data class RemoteEditorIdentity(val sessionId: String, val path: String, val instance: Long)

internal enum class DraftPersistence { NONE, PENDING, WRITING, STORED, FAILED }

private const val DRAFT_SAVE_DELAY_MILLIS = 1_500L

/** Owns editor jobs on the UI dispatcher and serializes device draft I/O in submission order. */
internal class RemoteEditorCoordinator(
    private val scope: CoroutineScope,
    private val drafts: RemoteDraftStore,
    private val readRemote: suspend (String, String) -> EditableRemoteText,
    private val writeRemote: suspend (String, EditableRemoteText, String, String?, Boolean) -> Unit,
    private val canOpen: (String) -> Boolean,
    private val onOpenFailed: () -> Unit,
    private val onSaved: () -> Unit,
    private val verifiedIdentity: (String) -> TransferHostIdentity?,
    private val sessionLabel: (String) -> String? = { null },
    private val legacyProfileMatches: (TransferHostIdentity) -> Boolean = { false },
    private val accessGeneration: () -> Long? = { 0L },
) {
    /** The editor owns one verified session. Only serialized store operations update its revision. */
    private class DraftSession(
        val host: TransferHostIdentity,
        val label: String?,
        var entry: DraftEntry? = null,
    )
    private var activeDraft: DraftSession? = null
    private val mutableState = MutableStateFlow<RemoteEditorUiState?>(null)
    val state = mutableState.asStateFlow()
    private val storeMutex = Mutex()
    private var nextInstance = 0L
    private var opening: RemoteEditorIdentity? = null
    private var openJob: Job? = null
    private var reloadJob: Job? = null
    private var actionJob: Job? = null
    private var reviewJob: Job? = null
    private var debounce: Job? = null
    private var busyOperation = 0L
    private var deletingSlot = false

    fun open(sessionId: String, path: String, profileId: String?) {
        val generation = accessGeneration() ?: return
        if (state.value != null || !canOpen(sessionId)) return
        cancelOpen()
        val request = RemoteEditorIdentity(sessionId, path, ++nextInstance)
        opening = request
        openJob = scope.launch {
            try {
                val host = requireNotNull(verifiedIdentity(sessionId))
                val owner = withContext(Dispatchers.Default) { requireNotNull(QuickConnectIdentity.draftOwner(profileId, host)) }
                val session = DraftSession(host, sessionLabel(sessionId))
                val source = readRemote(sessionId, path)
                val opened = checkDraft(RemoteEditorUiState(sessionId, source, profileId = owner, instance = request.instance), session)
                ensureActive()
                if (opening != request || !canOpen(sessionId) || accessGeneration() != generation) return@launch
                check(verifiedIdentity(sessionId) == host)
                activeDraft = session
                publish(opened)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (opening == request && canOpen(sessionId) && accessGeneration() == generation) onOpenFailed()
            } finally {
                if (opening == request) opening = null
            }
        }
    }

    /**
     * The inbox handoff is read-only. Recheck the reviewed revision around the remote read,
     * then offer the existing restore/diff prompt even if the two texts happen to be identical.
     * Any lost ownership, cancellation or replacement leaves the inbox in control.
     */
    suspend fun openFromInbox(entry: DraftEntry, sessionId: String, allowed: () -> Boolean) {
        val generation = checkNotNull(accessGeneration())
        val host = checkNotNull(verifiedIdentity(sessionId))
        fun valid() = allowed() && generation == accessGeneration() && state.value == null && opening == null &&
            verifiedIdentity(sessionId) == host
        val owner = withContext(Dispatchers.Default) { QuickConnectIdentity.draftOwner(host.profileId, host) }
        check(valid() && owner == entry.owner)
        store { requireCurrent(entry) }.getOrThrow()
        check(valid())
        val source = readRemote(sessionId, entry.path)
        check(valid() && source.path == entry.path)
        val (stored, count) = store { load(entry) to count() }.getOrThrow()
        val recovered = recovered(source, stored)
        store { requireCurrent(entry) }.getOrThrow()
        check(valid())
        activeDraft = DraftSession(host, sessionLabel(sessionId), entry)
        publish(RemoteEditorUiState(sessionId, source, profileId = owner, instance = ++nextInstance,
            recovered = recovered, localDraftCount = count))
    }

    /** A matching saved ID and matching bytes can locate an older draft but cannot establish
     * its original server. Legacy recovery always requires reviewing the current destination. */
    private suspend fun checkDraft(editor: RemoteEditorUiState, session: DraftSession): RemoteEditorUiState {
        val id = requireNotNull(editor.profileId)
        val legacy = QuickConnectIdentity.permitsLegacyLookup(session.host.profileId) && legacyProfileMatches(session.host)
        val result = store {
            val stored = snapshot(id, editor.source.path) ?: if (legacy) {
                snapshot(session.host.profileId, editor.source.path)?.takeIf {
                    it.draft.originalProfileId == null && it.draft.baseDigest.contentEquals(editor.source.digest) &&
                        it.draft.text != editor.source.text
                }
            } else null
            stored to count()
        }
        if (result.isFailure) {
            val damage = (result.exceptionOrNull() as? DamagedDraftException)?.revision
            return editor.copy(busy = false, draftReadFailed = true, damagedSlot = damage,
                repeatedDamage = damage?.matches(editor.damagedSlot) == true)
        }
        val (stored, count) = result.getOrThrow()
        session.entry = stored?.entry
        val recovered = stored?.draft?.takeIf { it.text != editor.source.text }?.let {
            recovered(editor.source, it, legacy = it.profileId != id)
        }
        val redundant = stored != null && recovered == null
        return editor.copy(busy = false, draftReadFailed = false, damagedSlot = null, repeatedDamage = false,
            recovered = recovered, localDraftCount = count,
            draftPersistence = if (redundant) DraftPersistence.PENDING else DraftPersistence.NONE)
    }

    private suspend fun recovered(source: EditableRemoteText, stored: RemoteDraft, legacy: Boolean = false) =
        RecoveredDraft(stored.text, stored.savedAtEpochMillis, !stored.baseDigest.contentEquals(source.digest),
            changes(source.text, stored.text), legacy)

    private fun publish(editor: RemoteEditorUiState) {
        mutableState.value = editor
        if (editor.draftPersistence == DraftPersistence.PENDING) persist(editor)
    }

    fun cancelOpen() {
        opening = null
        openJob?.cancel()
        openJob = null
    }

    fun cancelReads() {
        cancelOpen()
        if (!deletingSlot && reloadJob?.isActive == true) {
            busyOperation++
            reloadJob?.cancel()
            mutableState.value = state.value?.copy(busy = false)
        }
    }

    fun change(text: String) {
        val current = state.value ?: return
        if (current.busy || current.draftReadFailed || current.recovered != null || text == current.draft) return
        val size = if (text.length <= RemoteDraftCodec.MAX_TEXT_BYTES) current.source.encodedSize(text) else Int.MAX_VALUE
        val reducingLegacyDraft = current.encodedBytes > MAX_REMOTE_PREVIEW_BYTES && size < current.encodedBytes &&
            text.encodeToByteArray().size <= RemoteDraftCodec.MAX_TEXT_BYTES
        if (size > MAX_REMOTE_PREVIEW_BYTES && !reducingLegacyDraft) {
            mutableState.value = current.copy(inputRejected = true)
            return
        }
        reviewJob?.cancel()
        val next = current.copy(draft = text, revision = current.revision + 1, encodedBytes = size,
            inputRejected = false, review = null, draftPersistence = DraftPersistence.PENDING)
        mutableState.value = next
        debounce?.cancel()
        debounce = scope.launch {
            delay(DRAFT_SAVE_DELAY_MILLIS)
            persist(next)
        }
    }

    /** Publishes the newest revision immediately on backgrounding and connection loss. */
    fun flushDraft() {
        debounce?.cancel()
        val current = state.value ?: return
        if (deletingSlot) return
        if (current.draftPersistence == DraftPersistence.PENDING || current.draftPersistence == DraftPersistence.FAILED)
            persist(current)
    }

    fun onLocked() {
        cancelReads()
        reviewJob?.cancel()
        // The lock screen hides the editor immediately. Keep the accepted text in memory,
        // including when the device store cannot save it at the time of locking.
        mutableState.value = state.value?.copy(review = null, legacyConfirmation = null,
            damagedSlot = null, repeatedDamage = false)
        flushDraft()
    }

    fun onDisconnect(sessionId: String) {
        if (opening?.sessionId == sessionId) cancelOpen()
        val current = state.value?.takeIf { it.sessionId == sessionId } ?: return
        if (!deletingSlot) {
            busyOperation++
            actionJob?.cancel()
            reloadJob?.cancel()
        }
        reviewJob?.cancel()
        mutableState.value = current.copy(busy = current.busy && deletingSlot, disconnected = true, review = null, legacyConfirmation = null)
        flushDraft()
    }

    fun restore() {
        val current = state.value ?: return
        val recovered = current.recovered ?: return
        val generation = accessGeneration() ?: return
        if (current.busy) return
        if (recovered.legacy) {
            val host = activeDraft?.host ?: return
            if (current.disconnected || verifiedIdentity(current.sessionId) != host || !legacyProfileMatches(host)) return
            mutableState.value = current.copy(legacyConfirmation = LegacyDraftConfirmation(host, generation))
        } else restoreText(current, recovered)
    }

    fun dismissLegacy() {
        mutableState.value = state.value?.copy(legacyConfirmation = null)
    }

    /** Pin the confirmation to this prompt, ciphertext and authenticated session across suspension. */
    fun confirmLegacy(request: LegacyDraftConfirmation) {
        val current = state.value ?: return
        val session = activeDraft ?: return
        val entry = session.entry ?: return
        val recovered = current.recovered ?: return
        if (current.busy || !recovered.legacy || current.legacyConfirmation !== request) return
        val reviewed = current.copy(legacyConfirmation = null)
        mutableState.value = reviewed.copy(busy = true)
        reloadJob = runBusy(current) {
            val unchanged = store { requireCurrent(entry) }.isSuccess
            ensureActive()
            if (!isCurrent(current) || request.generation != accessGeneration()) return@runBusy
            if (verifiedIdentity(current.sessionId) != session.host || !legacyProfileMatches(session.host)) {
                mutableState.value = reviewed.copy(disconnected = true)
            } else if (!unchanged) {
                mutableState.value = reviewed.copy(recovered = null, draftReadFailed = true)
            } else restoreText(reviewed, recovered)
        }
    }

    private fun restoreText(current: RemoteEditorUiState, recovered: RecoveredDraft) {
        mutableState.value = current.copy(draft = recovered.text, recovered = null, revision = current.revision + 1,
            encodedBytes = current.source.encodedSize(recovered.text), draftPersistence = DraftPersistence.STORED,
            lastDraftSavedAt = recovered.savedAtEpochMillis)
    }

    /** Require a second matching corruption check and explicit consent for this editor only. */
    fun deleteDamaged(revision: DamagedDraftRevision) {
        val current = state.value ?: return
        val session = activeDraft ?: return
        val generation = accessGeneration() ?: return
        if (current.busy || current.disconnected || !current.draftReadFailed ||
            !current.repeatedDamage || current.damagedSlot !== revision || verifiedIdentity(current.sessionId) != session.host) return
        val blocked = current.copy(damagedSlot = null, repeatedDamage = false)
        mutableState.value = blocked.copy(busy = true)
        reloadJob = runBusy(current) {
            val operation = currentCoroutineContext()
            store { deleteDamaged(revision) { operation.isActive && generation == accessGeneration() } }
            ensureActive()
            if (!isCurrent(current) || generation != accessGeneration()) return@runBusy
            // After deletion or any failed check, prove the slot's current state before enabling edits.
            val checked = checkDraft(blocked, session)
            ensureActive()
            if (isCurrent(current) && generation == accessGeneration()) publish(checked)
        }
    }

    fun discardRecovered() {
        val current = state.value ?: return
        if (current.recovered == null || current.busy) return
        discard(current) { it.copy(recovered = null, busy = false, draftPersistence = DraftPersistence.NONE, lastDraftSavedAt = null) }
    }

    fun close(discardConfirmed: Boolean, keepSavedDraft: Boolean) {
        val current = state.value ?: return
        if (current.busy) return
        if (keepSavedDraft && current.draftPersistence == DraftPersistence.STORED ||
            current.draft == current.source.text && (current.draftPersistence == DraftPersistence.NONE || current.recovered != null)) {
            hide()
        } else if (discardConfirmed) {
            discard(current, closing = true) { null }
        }
    }

    /**
     * Authentication can be cancelled while the parent session stays alive. Release only the
     * busy flag this operation owns, retaining any text and newer local persistence result.
     */
    private fun runBusy(current: RemoteEditorUiState, action: suspend CoroutineScope.() -> Unit): Job {
        val owner = ++busyOperation
        return scope.launch {
            try {
                action()
            } finally {
                if (busyOperation == owner && isCurrent(current) && state.value?.busy == true) {
                    mutableState.value = state.value?.copy(busy = false)
                }
            }
        }
    }

    fun reload() {
        val current = state.value ?: return
        if (current.busy || current.disconnected || accessGeneration() == null) return
        val session = activeDraft ?: return
        if (verifiedIdentity(current.sessionId) != session.host) return onDisconnect(current.sessionId)
        mutableState.value = current.copy(busy = true, review = null, failed = false)
        reloadJob = runBusy(current) {
            try {
                if (current.draftReadFailed) {
                    // Only check the local slot. A normal reload would delete it.
                    val checked = checkDraft(current, session)
                    ensureActive()
                    if (isCurrent(current)) publish(checked)
                    return@runBusy
                }
                val source = readRemote(current.sessionId, current.source.path)
                ensureActive()
                if (!isCurrent(current)) return@runBusy
                debounce?.cancel()
                val remaining = deleteSlot(current)
                ensureActive()
                if (!isCurrent(current)) return@runBusy
                mutableState.value = if (remaining != null) RemoteEditorUiState(current.sessionId, source, profileId = current.profileId,
                    instance = ++nextInstance, disconnected = state.value?.disconnected == true, localDraftCount = remaining)
                else state.value?.copy(busy = false, draftPersistence = DraftPersistence.FAILED)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A cancelled read may finish with an I/O error after another operation took over.
                ensureActive()
                if (isCurrent(current)) mutableState.value = state.value?.copy(busy = false, failed = true)
            }
        }
    }

    fun review() {
        val current = state.value ?: return
        if (!current.canSave || current.review != null) return
        reviewJob?.cancel()
        reviewJob = scope.launch {
            val diff = changes(current.source.text, current.draft)
            ensureActive()
            if (isCurrent(current) && state.value?.canSave == true)
                mutableState.value = state.value?.copy(review = EditorReview(diff))
        }
    }

    fun dismissReview() {
        reviewJob?.cancel()
        mutableState.value = state.value?.copy(review = null)
    }

    fun save(alternateName: String?, allowDirect: Boolean) {
        val current = state.value ?: return
        if (!current.canSave || accessGeneration() == null) return
        val session = activeDraft ?: return
        if (verifiedIdentity(current.sessionId) != session.host) return onDisconnect(current.sessionId)
        dismissReview()
        mutableState.value = current.copy(busy = true, review = null, conflict = false, needsDirectApproval = false,
            failed = false, metadataFailure = false, invalidName = false)
        flushDraft()
        actionJob = runBusy(current) {
            val error = try {
                writeRemote(current.sessionId, current.source, current.draft, alternateName, allowDirect)
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) { error }
            ensureActive()
            if (!isCurrent(current)) return@runBusy
            if (error == null) {
                val remaining = deleteSlot(current)
                ensureActive()
                if (!isCurrent(current)) return@runBusy
                if (remaining != null) hide() else mutableState.value = state.value?.copy(busy = false, draftPersistence = DraftPersistence.FAILED)
                onSaved()
            } else {
                mutableState.value = state.value?.copy(busy = false, conflict = error is SourceChangedException,
                    needsDirectApproval = error is AtomicReplaceUnavailableException,
                    metadataFailure = error is MetadataPreservationException,
                    invalidName = (error as? RemoteOperationException)?.reason == RemoteOperationFailure.INVALID_NAME,
                    failed = error !is SourceChangedException && error !is AtomicReplaceUnavailableException &&
                        error !is MetadataPreservationException && error !is RemoteOperationException)
            }
        }
    }

    fun clearDrafts(done: (Boolean) -> Unit) {
        val generation = accessGeneration() ?: return
        if (state.value != null) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val operation = currentCoroutineContext()
            val result = store { clear { operation.isActive && generation == accessGeneration() } }
            if (generation == accessGeneration()) done(result.isSuccess)
        }
    }

    private fun discard(current: RemoteEditorUiState, closing: Boolean = false,
        after: (RemoteEditorUiState) -> RemoteEditorUiState?) {
        debounce?.cancel()
        mutableState.value = current.copy(busy = true)
        busyOperation++
        actionJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val remaining = deleteSlot(current, closing)
            if (!isCurrent(current)) return@launch
            val latest = state.value ?: return@launch
            if (remaining != null) {
                mutableState.value = after(latest.copy(localDraftCount = remaining))
                if (state.value == null) hide()
            } else mutableState.value = latest.copy(busy = false, draftPersistence = DraftPersistence.FAILED)
        }
    }

    private fun hide() {
        debounce?.cancel()
        reviewJob?.cancel()
        activeDraft = null
        mutableState.value = null
    }

    private fun persist(current: RemoteEditorUiState) {
        if (!isCurrent(current) || current.draftReadFailed || current.recovered != null) return
        val session = activeDraft ?: return
        mutableState.value = state.value?.copy(draftPersistence = DraftPersistence.WRITING)
        val dirty = current.draft != current.source.text
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val result = store {
                if (!dirty) {
                    session.entry?.let { delete(it) }
                    session.entry = null
                } else {
                    val draft = RemoteDraft(requireNotNull(current.profileId), current.source.path, current.draft,
                        current.source.digest, System.currentTimeMillis(), session.host.profileId, session.label)
                    session.entry = save(draft, session.entry)
                }
                session.entry?.savedAtEpochMillis to count()
            }
            val latest = state.value?.takeIf { it.identity == current.identity } ?: return@launch
            val lastSavedAt = if (result.isSuccess) result.getOrNull()?.first else latest.lastDraftSavedAt
            val persistence = when {
                latest.revision != current.revision -> latest.draftPersistence
                result.isFailure -> DraftPersistence.FAILED
                dirty -> DraftPersistence.STORED
                else -> DraftPersistence.NONE
            }
            mutableState.value = latest.copy(draftPersistence = persistence, lastDraftSavedAt = lastSavedAt,
                localDraftCount = result.getOrNull()?.second ?: latest.localDraftCount)
        }
    }

    private fun isCurrent(snapshot: RemoteEditorUiState): Boolean =
        state.value?.let { it.identity == snapshot.identity && it.revision == snapshot.revision } == true

    /** Return the count after removal. A confirmed close may drop just the in-memory edits
     * when a different revision has already replaced the editor's slot. */
    private suspend fun deleteSlot(current: RemoteEditorUiState, closing: Boolean = false): Int? {
        if (!isCurrent(current)) return null
        val session = activeDraft ?: return null
        val operation = currentCoroutineContext()
        val generation = accessGeneration() ?: return null
        deletingSlot = true
        try {
            val result = store {
                session.entry?.let { delete(it) { operation.isActive && generation == accessGeneration() } }
                session.entry = null
                count()
            }
            if (closing && result.exceptionOrNull() is DraftSlotChangedException) return current.localDraftCount
            return result.getOrNull()
        } finally {
            deletingSlot = false
        }
    }

    private suspend fun changes(before: String, after: String) =
        withContext(Dispatchers.Default) { TextDiff.lines(before, after)?.let(TextDiff::condense) }

    private suspend fun <T> store(block: RemoteDraftStore.() -> T): Result<T> = storeMutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                Result.success(drafts.block())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                MangoLog.warn(MangoLogEvent.EDITOR_DRAFT_STORE_FAILED, error)
                Result.failure(error)
            }
        }
    }
}
