package website.sung.mangossh.presentation

import android.net.Uri
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import website.sung.mangossh.R
import website.sung.mangossh.data.drafts.DraftEntry
import website.sung.mangossh.data.drafts.DraftInventory
import website.sung.mangossh.data.drafts.RemoteDraftStore
import website.sung.mangossh.security.AppAccessState
import website.sung.mangossh.session.QuickConnectIdentity
import website.sung.mangossh.session.TransferHostIdentity

/** Only the selected draft has any text in UI memory. Nothing here enters saved instance state. */
internal class DraftPreview(val entry: DraftEntry, val text: String, val truncated: Boolean)
internal data class DraftInboxState(
    val generation: Long,
    val inventory: DraftInventory? = null,
    val preview: DraftPreview? = null,
    val busy: Boolean = false,
    val message: Int? = null,
)

/** A picker result can only finish the exact user confirmation that opened it. */
internal class DraftExportRequest(val state: DraftInboxState, val entry: DraftEntry)

/**
 * Owns the inbox on the main dispatcher. A lock invalidates the whole screen, including
 * pending picker results, PIN callbacks, slow decryptions and delayed remote reads.
 * Store operations additionally check ciphertext revisions before acting on a selection.
 */
internal class DraftInboxCoordinator(
    private val scope: CoroutineScope,
    private val store: RemoteDraftStore,
    private val access: AppAccessState,
    private val sessions: () -> List<Pair<String, TransferHostIdentity>>,
    private val openEditor: suspend (DraftEntry, String, () -> Boolean) -> Unit,
    private val openOutput: (Uri) -> OutputStream?,
    private val authorizeExport: (cancelled: () -> Unit, approved: () -> Unit) -> Unit,
) {
    private val mutable = MutableStateFlow<DraftInboxState?>(null)
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var pending: DraftExportRequest? = null

    fun show() {
        if (!scope.isActive || access.locked.value || state.value != null) return
        mutable.value = DraftInboxState(access.generation)
        refresh()
    }

    fun close() {
        mutable.value = null
        pending = null
        job?.cancel()
        job = null
    }

    private fun current(snapshot: DraftInboxState) = scope.isActive && state.value === snapshot &&
        !access.locked.value && access.generation == snapshot.generation

    private fun begin(entry: DraftEntry? = null): DraftInboxState? {
        val before = state.value ?: return null
        if (!current(before) || before.busy || (entry != null && before.preview?.entry !== entry)) return null
        return before.copy(busy = true, message = null).also { mutable.value = it }
    }

    private fun perform(owner: DraftInboxState, action: suspend () -> DraftInboxState?) {
        job = scope.launch {
            val next = try {
                if (!current(owner)) return@launch
                action()
            } catch (cancelled: CancellationException) {
                if (current(owner)) mutable.value = owner.copy(busy = false)
                throw cancelled
            } catch (_: Exception) {
                owner.copy(message = R.string.draft_action_failed)
            }
            if (current(owner)) mutable.value = next?.copy(busy = false)
        }
    }

    fun refresh() {
        val owner = begin() ?: return
        perform(owner) { owner.copy(inventory = withContext(Dispatchers.IO) { store.inventory() }, preview = null) }
    }

    fun preview(entry: DraftEntry) {
        if (state.value?.inventory?.entries?.contains(entry) != true) return
        val owner = begin() ?: return
        perform(owner) {
            val preview = withContext(Dispatchers.IO) {
                val text = store.load(entry).text
                val end = minOf(text.length, PREVIEW_LIMIT)
                val cut = if (end > 0 && text[end - 1].isHighSurrogate()) end - 1 else end
                DraftPreview(entry, text.take(cut), cut < text.length)
            }
            owner.copy(preview = preview)
        }
    }

    fun back() {
        val before = state.value ?: return
        if (before.preview == null || before.busy) close()
        else mutable.value = before.copy(preview = null, message = null)
    }

    /** Never initiate a connection or substitute a saved address, account or similarly named host. */
    fun restore(entry: DraftEntry) {
        val owner = begin(entry) ?: return
        perform(owner) {
            val targets = sessions()
            val session = withContext(Dispatchers.Default) {
                targets.firstOrNull { (_, host) ->
                    QuickConnectIdentity.draftOwner(host.profileId, host) == entry.owner
                }?.first
            }
            if (session == null) owner.copy(message = R.string.draft_no_session)
            else {
                openEditor(entry, session) { current(owner) }
                null
            }
        }
    }

    fun deleteConfirmed(entry: DraftEntry) {
        val owner = begin(entry) ?: return
        perform(owner) {
            withContext(Dispatchers.IO) {
                val operation = currentCoroutineContext()
                store.delete(entry) { operation.isActive && current(owner) }
            }
            owner.copy(preview = null, inventory = withContext(Dispatchers.IO) { store.inventory() })
        }
    }

    fun beginExport(entry: DraftEntry): DraftExportRequest? {
        val owner = begin(entry) ?: return null
        return DraftExportRequest(owner, entry).also { pending = it }
    }

    /** An approved export writes exactly the selected UTF-8 plaintext, leaving the draft intact. */
    fun finishExport(request: DraftExportRequest, destination: Uri?, launchFailed: Boolean = false) {
        val owner = request.state
        if (request !== pending || !current(owner)) return
        pending = null
        fun cancel() {
            if (current(owner)) mutable.value = owner.copy(busy = false,
                message = if (launchFailed) R.string.draft_action_failed else null)
        }
        if (destination == null) return cancel()
        authorizeExport(::cancel) approved@{
            if (!current(owner)) return@approved
            perform(owner) {
                withContext(Dispatchers.IO) {
                    require(destination.scheme == "content")
                    val bytes = store.load(request.entry).text.encodeToByteArray()
                    try {
                        ensureActive()
                        check(current(owner))
                        checkNotNull(openOutput(destination)).use { output ->
                            // A document provider may have blocked while the app locked or the slot changed.
                            ensureActive()
                            check(current(owner))
                            store.requireCurrent(request.entry)
                            var offset = 0
                            while (offset < bytes.size) {
                                ensureActive()
                                check(current(owner))
                                val length = minOf(bytes.size - offset, 16 * 1024)
                                output.write(bytes, offset, length)
                                offset += length
                            }
                        }
                    } finally {
                        bytes.fill(0)
                    }
                }
                owner.copy(message = R.string.draft_exported)
            }
        }
    }

    private companion object {
        const val PREVIEW_LIMIT = 8 * 1024
    }
}
