package website.sung.mangossh.presentation

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.StringRes
import java.util.UUID
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.connectbot.terminal.TerminalEmulator
import website.sung.mangossh.MangoSshApplication
import website.sung.mangossh.R
import website.sung.mangossh.core.MangoLog
import website.sung.mangossh.core.MangoLogEvent
import website.sung.mangossh.data.keys.IncorrectKeyPassphraseException
import website.sung.mangossh.data.keys.KeyEditRequest
import website.sung.mangossh.data.keys.KeyPassphraseRequiredException
import website.sung.mangossh.data.keys.SshKeyGenerationType
import website.sung.mangossh.data.sync.WebDavClient
import website.sung.mangossh.data.vault.BackupFailure
import website.sung.mangossh.data.vault.WebDavConfig
import website.sung.mangossh.data.vault.PortForwardRule
import website.sung.mangossh.session.PortForwardRestart
import website.sung.mangossh.session.PortForwardRuntimeState
import website.sung.mangossh.session.localClientAddress
import website.sung.mangossh.session.ownsListener
import website.sung.mangossh.data.vault.CommandSnippet
import website.sung.mangossh.domain.AppThemeMode
import website.sung.mangossh.domain.ConnectionProfile
import website.sung.mangossh.domain.ConnectionProfileDraft
import website.sung.mangossh.domain.HostSortMode
import website.sung.mangossh.domain.HostShortcutPreset
import website.sung.mangossh.domain.canReorder
import website.sung.mangossh.domain.visibleInHostList
import website.sung.mangossh.domain.TerminalAppearance
import website.sung.mangossh.domain.TerminalCustomColors
import website.sung.mangossh.domain.TerminalDelKeyMode
import website.sung.mangossh.domain.TerminalFont
import website.sung.mangossh.domain.TerminalPasteConfirmationMode
import website.sung.mangossh.domain.TerminalRightAltMode
import website.sung.mangossh.domain.SshTerminalType
import website.sung.mangossh.domain.TerminalLocalAction
import website.sung.mangossh.domain.TerminalShortcutBarVisibility
import website.sung.mangossh.domain.TerminalShortcutConfig
import website.sung.mangossh.domain.TerminalThemeId
import website.sung.mangossh.domain.AppLockDelay
import website.sung.mangossh.security.AppLockConfiguration
import website.sung.mangossh.security.AppLockStore
import website.sung.mangossh.session.RemoteFileEntry
import website.sung.mangossh.session.RemoteFileKind
import website.sung.mangossh.session.RemoteFilePaths
import website.sung.mangossh.session.ScpTransferState
import website.sung.mangossh.session.SessionEndedEvent
import website.sung.mangossh.session.SessionKind
import website.sung.mangossh.session.SessionPrompt
import website.sung.mangossh.session.SessionEndReason
import website.sung.mangossh.session.SessionEndMessageKind
import website.sung.mangossh.session.TerminalSessionPhase
import website.sung.mangossh.session.SessionAttention
import website.sung.mangossh.session.sessionAttention
import website.sung.mangossh.session.tsnet.TsnetSessionsActiveException
import website.sung.mangossh.presentation.settings.parent
import website.sung.mangossh.presentation.settings.SettingsDestination
import website.sung.mangossh.presentation.update.DistributionUpdateManager

/** Top-level areas exposed by the Compose navigation bar. */
enum class AppSection {
    HOSTS,
    KEYS,
    FORWARDS,
    SETTINGS,
}

/** One pending foreground-notification destination, retained across app unlock. */
sealed interface SessionNavigationRequest {
    data object OpenSessions : SessionNavigationRequest

    data class OpenSession(val sessionId: String) : SessionNavigationRequest
}

/** Resolves user-visible failure text while keeping orderly session exits silent. */
internal fun resolveSessionEndMessage(
    event: SessionEndedEvent,
): UiText? = event.messageKind?.toUiText() ?: when (event.reason) {
    SessionEndReason.USER_REQUEST,
    SessionEndReason.REMOTE_EXIT -> null

    SessionEndReason.CONNECTION_LOST -> uiText(R.string.session_ended_connection_lost)
    SessionEndReason.CONNECTION_FAILED -> uiText(R.string.session_ended_connection_failed)
}

/** Keeps the sanitized failure explanation available when an ended terminal is reopened. */
internal fun resolveSessionEndMessage(record: website.sung.mangossh.session.EndedTerminalRecord): UiText? =
    resolveSessionEndMessage(SessionEndedEvent(record.session.id, record.reason, record.messageKind))

/** Orderly ends leave the terminal; failures stay so their output and Reconnect remain reachable. */
internal fun SessionEndedEvent.leavesTerminal(): Boolean = resolveSessionEndMessage(this) == null

/** Resolves only the fixed failure category, never remote exception text. */
internal fun SessionEndMessageKind.toUiText(): UiText = uiText(
    when (this) {
        SessionEndMessageKind.AUTHENTICATION_FAILED -> R.string.session_ended_authentication_failed
        SessionEndMessageKind.AUTHENTICATION_METHOD_UNAVAILABLE -> R.string.session_ended_authentication_method_unavailable
        SessionEndMessageKind.AUTHENTICATION_KEY_FAILED -> R.string.session_ended_authentication_key_failed
        SessionEndMessageKind.AUTHENTICATION_PROTOCOL_FAILED -> R.string.session_ended_authentication_protocol_failed
        SessionEndMessageKind.DSA_KEY_UNSUPPORTED -> R.string.ssh_dsa_unsupported
        SessionEndMessageKind.KEY_ENCRYPTION_UNSUPPORTED -> R.string.ssh_key_encryption_unsupported
        SessionEndMessageKind.MOSH_BOOTSTRAP_FAILED -> R.string.mosh_bootstrap_failed
        SessionEndMessageKind.MOSH_RUNTIME_MISSING -> R.string.mosh_runtime_missing
        SessionEndMessageKind.TSNET_APPROVAL_PENDING -> R.string.tsnet_approval_pending
        SessionEndMessageKind.TSNET_START_TIMEOUT -> R.string.tsnet_start_timeout
        SessionEndMessageKind.TSNET_ENROLLMENT_REQUIRED -> R.string.embedded_tsnet_enrollment_required
        SessionEndMessageKind.INPUT_OVERFLOW -> R.string.session_input_overflow
        SessionEndMessageKind.FOREGROUND_SERVICE_UNAVAILABLE -> R.string.session_foreground_service_unavailable
        SessionEndMessageKind.LOCAL_NETWORK_PERMISSION_DENIED -> R.string.local_network_permission_denied
    },
)

/**
 * Bridges encrypted vault state and live session state to Compose.
 *
 * Secret-bearing input is passed directly to the vault/session layer and is
 * never copied into UI state beyond the lifetime required for the operation.
 */
class MangoSshViewModel @JvmOverloads constructor(
    application: Application,
    private val cryptoDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default,
) : AndroidViewModel(application) {
    private val runtime = (application as MangoSshApplication).sessionRuntime
    private val vault = runtime.vault
    private val keyManager = runtime.keyManager
    private val authenticationEditors = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val authenticationKeyPreparations = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val stagedAuthenticationKeys = java.util.concurrent.ConcurrentHashMap<String, website.sung.mangossh.data.vault.StagedKeyChange>()
    private val sessionController = runtime.sessionController
    private val embeddedTsnetManager = runtime.embeddedTsnetManager
    private val terminalAppearanceStore = runtime.terminalAppearance
    private val terminalBehaviorStore = runtime.terminalBehavior
    private val terminalShortcutStore = runtime.terminalShortcuts
    private val appThemeStore = runtime.appTheme
    private val screenSecurityStore = runtime.screenSecurity
    private val connectionPreferencesStore = runtime.connectionPreferences
    internal val backupCoordinator: website.sung.mangossh.data.vault.BackupCoordinator = website.sung.mangossh.data.vault.BackupCoordinator(
        application, vault, viewModelScope,
        unlocked = { !runtime.accessState.locked.value },
        accessGeneration = { runtime.accessState.generation },
        reauthentication = { cancelled, approved -> appLockCoordinator.requestSensitiveApproval(cancelled, approved) },
        appVersion = { installedVersionName },
    )
    val backupOperation = backupCoordinator.state
    private val appLockStore = AppLockStore(application)
    private val updatePreferencesStore = runtime.updatePreferences
    private val updateManager = DistributionUpdateManager(
        application = application,
        installedAppInfo = runtime.installedAppInfo,
        preferencesStore = updatePreferencesStore,
        scope = viewModelScope,
    )
    private val hostListPreferencesStore = runtime.hostListPreferences

    private val _favoritesOnly = MutableStateFlow(false)
    internal val favoritesOnly = _favoritesOnly.asStateFlow()
    internal val hostPresets = terminalShortcutStore.presetsFor(
        ids = combine(vault.snapshot, vault.status) { snapshot, status ->
            if (status is website.sung.mangossh.data.vault.VaultStatus.Ready) snapshot.profiles.map { it.id } else null
        },
        canForgetMissing = { ids ->
            vault.status.value is website.sung.mangossh.data.vault.VaultStatus.Ready &&
                vault.snapshot.value.profiles.map { it.id } == ids
        },
    ).stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    private val _hostQuery = MutableStateFlow("")

    /** Free-text filter applied only to the host list screen, never to other pickers of it. */
    val hostQuery = _hostQuery.asStateFlow()

    /** Device-local host list sort preference, shared with the top bar sort menu. */
    val hostSortMode = hostListPreferencesStore.sortMode

    /**
     * Every profile in the selected sort order, unfiltered by search. Other screens such as the
     * port-forward host picker read this list and must keep seeing every host regardless of what
     * is typed into the host list's search field.
     */
    val hosts = combine(vault.snapshot, hostSortMode) { snapshot, mode ->
        snapshot.profiles.sortedWith(mode.comparator())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Hosts shown on the host list screen after the search filter is applied. */
    val visibleHosts = combine(hosts, _hostQuery, _favoritesOnly) { list, query, favorites ->
        list.visibleInHostList(query, favorites)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Drag-to-reorder and the move/move-to-top menu items only make sense in manual, unfiltered order. */
    val hostsReorderable = combine(hostSortMode, _hostQuery, _favoritesOnly) { mode, query, favorites ->
        mode.canReorder(query, favorites)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    val vaultStatus = vault.status

    val keys = vault.snapshot
        .map { it.keys.map { key -> key.summary() }.sortedBy { key -> key.label.lowercase() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Credential UI receives metadata only; plaintext remains inside the vault/session boundary. */
    val authentications = vault.snapshot
        .map { snapshot -> snapshot.authentications.map { it.summary() }.sortedBy { it.label.lowercase() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val snippets = vault.snapshot
        .map { it.snippets.sortedBy { snippet -> snippet.label.lowercase() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val webDavSummary = vault.snapshot
        .map { it.webDavConfig?.toSummary() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val portForwardRules = vault.snapshot
        .map { snapshot -> snapshot.portForwards.sortedBy { rule -> rule.bindPort } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val endedTerminals = sessionController.endedTerminals
    fun diagnostics(sessionId: String) = sessionController.diagnostics(sessionId)

    /** What, if anything, explains trouble on each open session; see [sessionAttention]. */
    val sessionAttention: StateFlow<Map<String, SessionAttention>> = combine(
        sessionController.sessions, sessionController.sessionHealth, sessionController.network,
    ) { sessions, health, network ->
        sessions.associate { it.id to sessionAttention(it.phase, health[it.id], network) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    fun openWorkspace(sessionId: String, workspace: website.sung.mangossh.domain.TmuxWorkspace): String? {
        val profileId = sessions.value.firstOrNull { it.id == sessionId }?.profileId
        val required = vault.snapshot.value.profiles.firstOrNull { it.id == profileId }?.requireReauthentication
        if (!authorizeSensitive(required) { openWorkspace(sessionId, workspace)?.let { _sessionNavigationRequest.value = SessionNavigationRequest.OpenSession(it) } }) return null
        return sessionController.openWorkspace(sessionId, workspace)
    }
    suspend fun listWorkspaces(sessionId: String) = sessionController.listWorkspaces(sessionId)
    fun clearEndedTerminals() = sessionController.clearEndedTerminals()
    /** Reconnects only from a retained terminal and a current profile, after normal access checks. */
    fun reconnectEnded(sessionId: String, allowStartupSnippet: Boolean): String? {
        val ended = endedTerminals.value.firstOrNull { it.session.id == sessionId } ?: return null
        val profile = vault.snapshot.value.profiles.firstOrNull { it.id == ended.session.profileId }
        if (profile == null) {
            reportUserMessage(R.string.terminal_reconnect_profile_missing)
            return null
        }
        // Return to the same tmux workspace, even one picked after connecting. Workspaces and
        // startup snippets are exclusive, so no snippet is replayed into a reattached session.
        val preset = _terminalVisits.value.presetOverrides[sessionId]
            .takeUnless { ended.reason == SessionEndReason.USER_REQUEST }
        return connect(when {
            ended.workspace != null -> profile.copy(workspace = ended.workspace, startupSnippetId = null)
            allowStartupSnippet -> profile
            else -> profile.copy(startupSnippetId = null)
        }, preset)
    }
    private val _terminalVisits = MutableStateFlow(TerminalVisits())
    internal val terminalVisits = _terminalVisits.asStateFlow()

    /** A temporary two-row override lives across screen changes until this session ends. */
    internal fun expandTerminalRows(id: String, expanded: Boolean) {
        if (sessions.value.any { it.id == id && it.canSwitchToTerminal() }) {
            _terminalVisits.update { it.expand(id, expanded) }
        }
    }

    /** A null override resumes tracking this host's device-local default. */
    internal fun setSessionPreset(id: String, preset: HostShortcutPreset?) {
        if (sessions.value.any { it.id == id && it.canSwitchToTerminal() }) {
            _terminalVisits.update { it.withPreset(id, preset) }
        }
    }

    val sessions = sessionController.sessions
    val activePortForwards = sessionController.portForwards
    val scpTransfers = sessionController.scpTransfers
    val transferConflicts = sessionController.transferConflicts
    val remoteOperations = sessionController.remoteOperationStates
    val remoteOperationPrompts = sessionController.remoteOperationPrompts
    /** Cancels a task only when its session owner permits cancellation. */
    fun cancelRemoteOperation(id: String) = sessionController.cancelRemoteOperation(id)
    /** Responds to a one-use preview; the manager rejects stale task identities. */
    fun decideRemoteOperation(id: String, decision: website.sung.mangossh.session.RemoteOperationDecision) = sessionController.decideRemoteOperation(id, decision)

    /** Applies local sorting and filters to the listing the user inspected. */
    internal fun changeRemoteListing(source: RemoteBrowserUiState, options: RemoteListingOptions) =
        remoteBrowserCoordinator.changeListing(source, options)

    internal fun selectRemotePath(source: RemoteBrowserUiState, path: String) =
        remoteBrowserCoordinator.selectPath(source, path)

    internal fun selectAllRemotePaths(source: RemoteBrowserUiState) = remoteBrowserCoordinator.selectAllPaths(source)
    /** Leaves selection mode without touching the connection-local clipboard. */
    fun clearRemoteSelection() = remoteBrowserCoordinator.clearSelection()
    /** Copies intent and paths, never file contents, into the current browser clipboard. */
    fun copyRemoteSelection(paths: List<String>, move: Boolean) = remoteBrowserCoordinator.copySelection(paths, move)
    /** Discards an unexecuted copy/cut intent without remote side effects. */
    fun clearRemoteClipboard() = remoteBrowserCoordinator.clearClipboard()
    /** Keeps platform policy stable while a management task owns its captured request. */
    fun changeRemotePlatform(platform: website.sung.mangossh.session.RemotePlatform) = remoteBrowserCoordinator.changePlatform(platform)
    /** UI intents carry paths only; scanning, validation and writes belong to the session layer. */
    fun startRemoteOperation(request: website.sung.mangossh.session.RemoteOperationRequest) = remoteBrowserCoordinator.startOperation(request)
    fun resolveTransferConflict(id: String, decision: website.sung.mangossh.session.TransferConflictDecision) = sessionController.resolveTransferConflict(id, decision)
    val resourceStates = sessionController.resourceStates
    val sessionPrompts = sessionController.prompts
    val sessionEndedEvents = sessionController.sessionEndedEvents
    val terminalClipboardCopies = sessionController.clipboardCopies
    internal val embeddedTsnetStatus = embeddedTsnetManager.status
    val embeddedTsnetAuthorizationUrls = embeddedTsnetManager.authorizationUrls
    internal val embeddedTsnetControlUrl = embeddedTsnetManager.controlUrl
    internal val embeddedTsnetNetwork = embeddedTsnetManager.network
    private val _embeddedTsnetNodeName = MutableStateFlow<String?>(null)

    /** Hostname this installation registers with, shown before the node reports its MagicDNS name. */
    internal val embeddedTsnetNodeName = _embeddedTsnetNodeName.asStateFlow()
    val terminalAppearance = terminalAppearanceStore.appearance
    val terminalBehavior = terminalBehaviorStore.behavior
    val terminalShortcuts = terminalShortcutStore.config
    val appTheme = appThemeStore.preferences
    val blockScreenshots = screenSecurityStore.blockScreenshots
    val connectionPreferences = connectionPreferencesStore.preferences

    /** Installed package version name, read from the platform rather than BuildConfig, for the About page. */
    val installedVersionName: String get() = runtime.installedAppInfo?.versionName.orEmpty()

    /** Installed package version code, read from the platform rather than BuildConfig, for the About page. */
    val installedVersionCode: Long get() = runtime.installedAppInfo?.versionCode ?: 0L

    /** Resource-backed commit identity avoids recompiling Kotlin for a revision-only build. */
    internal val buildRevision: String get() = getApplication<Application>().getString(R.string.app_build_revision)

    /** Gradle distribution flavor embedded in this APK, independent of its install source. */
    internal val buildDistribution: String get() = getApplication<Application>().getString(R.string.app_build_distribution)

    /** Immutable self-update state for the settings card and the settings navigation badge. */
    val updateState: StateFlow<UpdateUiState> = updateManager.state

    private val _userMessage = MutableStateFlow<UiText?>(null)
    val userMessage = _userMessage.asStateFlow()

    /**
     * Per-session font size committed by a pinch-to-zoom gesture on the terminal, keyed by
     * session id. Device-local UI state only: never persisted across process death and
     * cleared whenever the global [terminalAppearance] font size changes or the session ends.
     */
    private val _sessionFontSizeOverrides = MutableStateFlow<Map<String, Int>>(emptyMap())
    val sessionFontSizeOverrides = _sessionFontSizeOverrides.asStateFlow()


    internal val appLockCoordinator = AppLockCoordinator(appLockStore, runtime.accessState, viewModelScope,
        onLocked = ::onAppLocked, message = { _userMessage.value = it }, cryptoDispatcher = cryptoDispatcher)
    val appLockConfiguration = appLockCoordinator.configuration
    private val _appLocked = runtime.accessState.locked
    val reauthenticationPending = appLockCoordinator.reauthenticationPending
    internal val pinVerification = appLockCoordinator.pinVerification

    /** Clears inline PIN feedback as the user edits the entry. */
    internal fun dismissPinError() = appLockCoordinator.dismissPinError()

    private fun authorizeSensitive(override: Boolean? = null, onCancelled: (() -> Unit)? = null, action: () -> Unit): Boolean =
        appLockCoordinator.authorizeSensitive(override, onCancelled, action)

    /** Cancels the pending action without retaining its PIN or its completion callback. */
    fun cancelReauthentication() = appLockCoordinator.cancelReauthentication()

    /** Only a current PIN verification may approve the pending sensitive operation. */
    fun verifySensitiveAction(pin: String) = appLockCoordinator.verifySensitiveAction(pin)

    fun setReauthentication(mode: website.sung.mangossh.security.ReauthenticationMode) = appLockCoordinator.setReauthentication(mode)

    val appLockBusy = appLockCoordinator.busy
    val appLocked = appLockCoordinator.locked

    private val _selectedSection = kotlinx.coroutines.flow.MutableStateFlow(AppSection.HOSTS)
    val selectedSection = _selectedSection.asStateFlow()

    private val _settingsDestination = MutableStateFlow<SettingsDestination?>(null)

    /**
     * Open Settings detail page, or `null` for the category hub.
     *
     * Held here rather than in Compose state because the shared top app bar
     * in `MangoSshApp` renders the detail title and back affordance from
     * outside `SettingsScreen`'s own composition, and because leaving the
     * Settings tab must return to the hub. This view model has no
     * `SavedStateHandle`, so a process death restores Settings to the hub —
     * acceptable, and safer than resuming into a security-sensitive page.
     */
    internal val settingsDestination = _settingsDestination.asStateFlow()

    internal fun openSettingsDestination(destination: SettingsDestination) {
        _settingsDestination.value = destination
    }

    /** Keeps node selection and approval explicit for unsaved or not-yet-approved peers. */
    internal fun openTsnetRecovery() {
        selectSection(AppSection.SETTINGS)
        openSettingsDestination(SettingsDestination.TSNET)
    }

    /** Returns child pages to their category before returning a category to the hub. */
    internal fun closeSettingsDestination() {
        _settingsDestination.value = _settingsDestination.value?.parent
    }

    private val remoteEditorCoordinator: RemoteEditorCoordinator by lazy {
        RemoteEditorCoordinator(
            viewModelScope, runtime.remoteDrafts, sessionController::readEditableText, sessionController::saveEditableText,
            canOpen = { sessionId -> !_appLocked.value && remoteBrowser.value?.sessionId == sessionId },
            onOpenFailed = { _userMessage.value = uiText(R.string.editor_failure) },
            sessionLabel = { id -> sessions.value.firstOrNull { it.id == id }?.title },
            accessGeneration = { runtime.accessState.generation.takeUnless { _appLocked.value } },
            legacyProfileMatches = { host ->
                vault.snapshot.value.profiles.any {
                    it.id == host.profileId && it.hostname == host.hostname && it.port == host.port &&
                        it.username == host.username && it.route == host.route && it.jumpProfileIds == host.jumpProfileIds
                }
            },
            verifiedIdentity = sessionController::verifiedDraftIdentity,
            onSaved = ::remoteEditorSaved,
        )
    }
    internal val remoteEditor get() = remoteEditorCoordinator.state

    /** Only already-open, verified sessions may receive an explicit inbox handoff. */
    internal val draftInbox by lazy {
        DraftInboxCoordinator(viewModelScope, runtime.remoteDrafts, runtime.accessState,
            sessions = {
                sessions.value.filter {
                    it.phase == website.sung.mangossh.session.TerminalSessionPhase.OPEN &&
                        it.kind != website.sung.mangossh.session.SessionKind.PORT_FORWARD
                }.mapNotNull { session ->
                    sessionController.verifiedDraftIdentity(session.id)?.let { session.id to it }
                }
            },
            openEditor = remoteEditorCoordinator::openFromInbox,
            openOutput = { uri -> getApplication<Application>().contentResolver.openOutputStream(uri, "wt") },
            authorizeExport = { cancelled, approved ->
                if (authorizeSensitive(onCancelled = cancelled, action = approved)) approved()
            })
    }

    fun editRemoteText(path: String) {
        val browser = remoteBrowser.value ?: return
        val profileId = browser.profileId ?: sessions.value.firstOrNull { it.id == browser.sessionId }?.profileId
        remoteEditorCoordinator.open(browser.sessionId, path, profileId)
    }

    fun changeRemoteDraft(text: String) = remoteEditorCoordinator.change(text)
    fun closeRemoteEditor() = remoteEditorCoordinator.close(discardConfirmed = false, keepSavedDraft = false)
    internal fun discardAndCloseRemoteEditor() = remoteEditorCoordinator.close(discardConfirmed = true, keepSavedDraft = false)
    internal fun keepDraftAndCloseRemoteEditor() = remoteEditorCoordinator.close(discardConfirmed = false, keepSavedDraft = true)
    fun reloadRemoteEditor() = remoteEditorCoordinator.reload()
    internal fun confirmLegacyDraft(request: LegacyDraftConfirmation) = remoteEditorCoordinator.confirmLegacy(request)
    internal fun dismissLegacyDraft() = remoteEditorCoordinator.dismissLegacy()
    fun restoreRemoteDraft() = remoteEditorCoordinator.restore()
    internal fun deleteDamagedDraft(revision: website.sung.mangossh.data.drafts.DamagedDraftRevision) =
        remoteEditorCoordinator.deleteDamaged(revision)
    fun discardRemoteDraft() = remoteEditorCoordinator.discardRecovered()
    fun reviewRemoteSave() = remoteEditorCoordinator.review()
    fun dismissRemoteReview() = remoteEditorCoordinator.dismissReview()
    fun saveRemoteEditor(alternateName: String?, allowDirect: Boolean) = remoteEditorCoordinator.save(alternateName, allowDirect)
    internal fun flushRemoteDraft() = remoteEditorCoordinator.flushDraft()

    private fun remoteEditorSaved() {
        dismissRemotePreview()
        if (!_appLocked.value) refreshRemoteBrowser()
        _userMessage.value = uiText(R.string.editor_saved)
    }

    private fun onAppLocked() {
        draftInbox.close()
        remoteEditorCoordinator.onLocked()
        backupCoordinator.cancel()
    }

    /** Removes every stored editor draft on this device. */
    fun clearEditorDrafts() = remoteEditorCoordinator.clearDrafts {
        _userMessage.value = uiText(if (it) R.string.editor_drafts_cleared else R.string.draft_action_failed)
    }

    private val remoteBrowserCoordinator = RemoteBrowserCoordinator(
        scope = viewModelScope,
        resolver = application.contentResolver,
        access = runtime.accessState,
        sessionController = sessionController,
        sessions = sessions,
        profiles = { vault.snapshot.value.profiles },
        authorizeSensitive = { override, action -> authorizeSensitive(override, action = action) },
        reportMessage = { _userMessage.value = it },
        onSessionEndMessage = ::sessionEndMessage,
        hasActiveOperations = { sessionId -> remoteOperations.value.any { it.request.sessionId == sessionId && it.active } },
        cancelEditorOpen = { remoteEditorCoordinator.cancelOpen() },
        cancelEditorReads = { remoteEditorCoordinator.cancelReads() },
        flushEditorDraft = { remoteEditorCoordinator.flushDraft() },
    )

    /** Null whenever the remote file browser is closed. */
    val remoteBrowser = remoteBrowserCoordinator.state

    private val _sessionNavigationRequest = MutableStateFlow<SessionNavigationRequest?>(null)
    /** Foreground-notification destination retained until the app lock is cleared. */
    val sessionNavigationRequest = _sessionNavigationRequest.asStateFlow()

    init {
        viewModelScope.launch {
            runtime.accessState.locked.collect { locked ->
                if (locked) { authenticationEditors.clear(); authenticationKeyPreparations.clear(); stagedAuthenticationKeys.clear() }
            }
        }
        viewModelScope.launch { vault.open() }
        viewModelScope.launch {
            sessionController.passwordSaveFailures.collect { _userMessage.value = uiText(R.string.authentication_password_save_failed) }
        }
        viewModelScope.launch {
            var handled: String? = null
            combine(sessionController.forwardAuthorization, runtime.accessState.locked) { requests, locked ->
                if (locked) null else requests.firstOrNull()
            }.collect { request ->
                if (request != null && request.id != handled) {
                    handled = request.id
                    authorizeForwardRequest(request)
                }
            }
        }
        // A browsed connection can fail while authenticating or drop mid-listing;
        viewModelScope.launch {
            val refreshed = mutableSetOf<String>()
            val appliedMoves = mutableSetOf<String>()
            remoteOperations.collect { operations ->
                remoteBrowserCoordinator.handleOperationsUpdate(operations, refreshed, appliedMoves)
            }
        }
        // surface that in the browser instead of leaving a spinner running.
        viewModelScope.launch {
            sessionEndedEvents.collect { event ->
                remoteBrowserCoordinator.handleSessionEnded(event)
                remoteEditorCoordinator.onDisconnect(event.sessionId)
                _terminalVisits.update { it.forget(event.sessionId) }
                clearSessionTerminalFontSize(event.sessionId)
            }
        }
        viewModelScope.launch {
            // Read both current snapshots together. A disconnect enters history before leaving the live list.
            combine(sessions, endedTerminals) { _, _ -> Unit }.collect {
                _terminalVisits.update { it.retainPresets(sessions.value, endedTerminals.value) }
            }
        }
        viewModelScope.launch { updateManager.initializeAfterUnlock(appLocked) }
    }

    fun selectSection(section: AppSection) {
        _selectedSection.value = section
        // Re-entering Settings from another tab should always land on the hub.
        _settingsDestination.value = null
    }

    /** The originating editor owns completion, including delayed reauthentication. */
    internal fun saveHost(draft: ConnectionProfileDraft, preset: HostShortcutPreset, operation: EditorSaveOperation) {
        if (!operation.begin()) return
        fun persist() {
            if (!operation.pending) return
            if (!draft.isValid()) { operation.finish(uiText(R.string.vault_invalid)); return }
            val access = runtime.accessState
            val generation = access.generation
            viewModelScope.launch {
                val profile = draft.toProfile()
                val result = vault.upsertProfile(profile)
                if (result.isSuccess) {
                    terminalShortcutStore.setPreset(profile.id, preset) {
                        !access.locked.value && access.generation == generation &&
                            vault.snapshot.value.profiles.any { it.id == profile.id }
                    }
                }
                operation.finish(mutationError(result))
            }
        }
        if (authorizeSensitive(vault.snapshot.value.profiles.firstOrNull { it.id == draft.id }?.requireReauthentication,
                onCancelled = operation::cancel) { persist() }) persist()
    }

    private fun mutationError(result: website.sung.mangossh.data.vault.VaultMutationResult): UiText? = when (result) {
        website.sung.mangossh.data.vault.VaultMutationResult.Success -> null
        is website.sung.mangossh.data.vault.VaultMutationResult.ReferencedBy -> uiText(R.string.vault_referenced,
            result.profileIds.mapNotNull { id -> vault.snapshot.value.profiles.firstOrNull { it.id == id }?.label }.joinToString(", "))
        website.sung.mangossh.data.vault.VaultMutationResult.Invalid -> uiText(R.string.vault_invalid)
        website.sung.mangossh.data.vault.VaultMutationResult.NotReady -> uiText(R.string.vault_not_ready)
        website.sung.mangossh.data.vault.VaultMutationResult.StorageFailure -> uiText(R.string.vault_write_failed)
    }

    /** Only a committed import may dismiss the preview and its reviewed mappings. */
    fun importSshProfiles(profiles: List<ConnectionProfile>, operation: EditorSaveOperation) {
        if (!operation.begin()) return
        val generation = runtime.accessState.generation
        fun allowed() = operation.pending && !runtime.accessState.locked.value && generation == runtime.accessState.generation
        fun persist() {
            if (!allowed()) {
                operation.finish(uiText(R.string.editor_save_cancelled))
                return
            }
            viewModelScope.launch {
                val result = vault.importProfiles(profiles, ::allowed)
                if (!operation.pending) return@launch
                operation.finish(mutationError(result))
                if (result.isSuccess) _userMessage.value = uiText(R.string.ssh_config_saved)
            }
        }
        if (authorizeSensitive(onCancelled = {
            operation.finish(uiText(if (reauthenticationPending.value) R.string.editor_save_busy else R.string.editor_save_cancelled))
        }) { persist() }) persist()
    }

    fun removeHost(id: String) {
        viewModelScope.launch {
            val removed = sessionController.removeProfile(id)
            if (removed == website.sung.mangossh.data.vault.VaultMutationResult.Success) terminalShortcutStore.removeProfile(id)
            _userMessage.value = mutationError(removed)
        }
    }

    fun retryVault() {
        viewModelScope.launch { vault.open() }
    }

    fun setHostQuery(query: String) {
        _hostQuery.value = query
    }

    fun clearHostQuery() {
        _hostQuery.value = ""
    }

    /** Changing the home filter does not affect the selected sort order or any profile picker. */
    internal fun setFavoritesOnly(value: Boolean) { _favoritesOnly.value = value }

    internal fun setHostFavorite(id: String, favorite: Boolean) {
        val access = runtime.accessState
        if (access.locked.value) return
        val generation = access.generation
        viewModelScope.launch {
            val result = vault.setFavorite(id, favorite) { !access.locked.value && access.generation == generation }
            if (access.generation == generation) mutationError(result)?.let { _userMessage.value = it }
        }
    }

    /** Seed the editor from the store even if its observable map is still loading. */
    internal suspend fun hostPresetForEditor(id: String) = terminalShortcutStore.presetFor(id)

    fun setHostSortMode(mode: HostSortMode) {
        hostListPreferencesStore.setSortMode(mode)
    }

    /** Accept only a complete manual order. Stale or filtered lists cannot reorder the vault. */
    fun reorderHosts(orderedIds: List<String>) {
        if (!hostSortMode.value.canReorder(_hostQuery.value, _favoritesOnly.value)) return
        if (orderedIds.size != hosts.value.size || orderedIds.toSet() != hosts.value.mapTo(hashSetOf()) { it.id }) return
        viewModelScope.launch { vault.reorderProfiles(orderedIds) }
    }

    /** Moves one host [delta] places within the current manual order; a no-op past either end. */
    fun moveHost(id: String, delta: Int) {
        val currentOrder = hosts.value.map { it.id }
        val from = currentOrder.indexOf(id)
        if (from < 0) return
        val to = (from + delta).coerceIn(0, currentOrder.lastIndex)
        if (to == from) return
        reorderHosts(currentOrder.toMutableList().apply { add(to, removeAt(from)) })
    }

    fun moveHostToTop(id: String) {
        val currentOrder = hosts.value.map { it.id }
        val from = currentOrder.indexOf(id)
        if (from <= 0) return
        reorderHosts(currentOrder.toMutableList().apply { add(0, removeAt(from)) })
    }

    /** Starts the selected SSH or Mosh profile and returns its ephemeral session identifier. */
    fun connect(profile: ConnectionProfile): String? = connect(profile, null)

    private fun connect(profile: ConnectionProfile, preset: HostShortcutPreset?): String? {
        if (!authorizeSensitive(profile.requireReauthentication) {
                connect(profile, preset)?.let { _sessionNavigationRequest.value = SessionNavigationRequest.OpenSession(it) }
            }) return null
        viewModelScope.launch { vault.recordProfileConnection(profile.id, System.currentTimeMillis()) }
        val id = sessionController.connect(profile)
        if (preset != null) _terminalVisits.update { it.withPreset(id, preset) }
        return id
    }

    fun disconnect(sessionId: String) {
        remoteEditorCoordinator.onDisconnect(sessionId)
        sessionController.close(sessionId)
    }

    /** Links an explicit paste to the running terminal and app-lock generation. */
    internal fun terminalPasteGeneration(sessionId: String, emulator: TerminalEmulator): Long? =
        sessionController.terminalPasteGeneration(sessionId, emulator)

    fun resizeTerminal(sessionId: String, columns: Int, rows: Int) {
        sessionController.resize(sessionId, columns, rows)
    }

    /** Persists the app-wide theme mode; the whole Compose tree recomposes with the new scheme. */
    fun setAppThemeMode(mode: AppThemeMode) {
        appThemeStore.setMode(mode)
    }

    /** Persists whether Material You dynamic color is used on API 31+. */
    fun setDynamicColorEnabled(enabled: Boolean) {
        appThemeStore.setDynamicColorEnabled(enabled)
    }

    /** Persists a bundled terminal font; composed terminals update without reconnecting. */
    fun setTerminalFont(font: TerminalFont) {
        terminalAppearanceStore.setFont(font)
    }

    /** Persists a global base font size used whenever a terminal display is composed. */
    fun setTerminalFontSize(fontSizeSp: Int) {
        terminalAppearanceStore.setFontSize(fontSizeSp)
        // A new global base size supersedes any session's pinch-to-zoom result.
        _sessionFontSizeOverrides.value = emptyMap()
    }

    /** Remembers a session's pinch-to-zoom result; does not touch the global [terminalAppearance]. */
    fun setSessionTerminalFontSize(sessionId: String, fontSizeSp: Int) {
        _sessionFontSizeOverrides.update { it + (sessionId to fontSizeSp) }
    }

    /** Drops a session's pinch-to-zoom override, returning it to the global base font size. */
    fun clearSessionTerminalFontSize(sessionId: String) {
        _sessionFontSizeOverrides.update { it - sessionId }
    }

    /** Applies a bundled terminal palette to existing and future sessions. */
    fun setTerminalTheme(theme: TerminalThemeId) {
        terminalAppearanceStore.setTheme(theme)
        sessionController.applyTerminalAppearance(terminalAppearanceStore.current())
    }

    /** Validated custom display colors layered over a bundled ANSI palette. */
    fun setTerminalCustomColors(colors: TerminalCustomColors) {
        terminalAppearanceStore.setCustomColors(colors)
        sessionController.applyTerminalAppearance(terminalAppearanceStore.current())
    }

    /** Restores the default bundled font, size, and Mango Dark palette. */
    fun resetTerminalAppearance() {
        terminalAppearanceStore.reset()
        sessionController.applyTerminalAppearance(terminalAppearanceStore.current())
        _sessionFontSizeOverrides.value = emptyMap()
    }

    /** Persists the complete ordered floating shortcut layout for this device. */
    fun saveTerminalShortcuts(config: TerminalShortcutConfig) {
        terminalShortcutStore.save(config)
    }

    /** Off-screen line budget applied to sessions created after this call; live sessions are unaffected. */
    fun setTerminalScrollbackLines(lines: Int) {
        terminalBehaviorStore.setScrollbackLines(lines)
    }

    /** Applied to sessions created after this call; live sessions are unaffected. */
    fun setTerminalBoldAsBright(enabled: Boolean) {
        terminalBehaviorStore.setBoldAsBright(enabled)
    }

    /** Applied to sessions created after this call; live sessions are unaffected. */
    fun setTerminalAutoDetectUrls(enabled: Boolean) {
        terminalBehaviorStore.setAutoDetectUrls(enabled)
    }

    /** Applies immediately to the terminal currently on screen. */
    fun setTerminalKeepScreenOn(enabled: Boolean) {
        terminalBehaviorStore.setKeepScreenOn(enabled)
    }

    /** Applies immediately to the terminal currently on screen. */
    fun setTerminalRightAltMode(mode: TerminalRightAltMode) {
        terminalBehaviorStore.setRightAltMode(mode)
    }

    /** Applies immediately to the terminal currently on screen. */
    fun setTerminalDelKeyMode(mode: TerminalDelKeyMode) {
        terminalBehaviorStore.setDelKeyMode(mode)
    }

    /** Applies immediately to the terminal currently on screen. */
    fun setTerminalCtrlEnterSendsLineFeed(enabled: Boolean) {
        terminalBehaviorStore.setCtrlEnterSendsLineFeed(enabled)
    }

    /** Applies immediately to the terminal currently on screen. */
    fun setTerminalMaxPinchZoomScale(scale: Float) {
        terminalBehaviorStore.setMaxPinchZoomScale(scale)
    }

    /** Applies the selected confirmation mode to subsequent terminal paste requests. */
    fun setTerminalPasteConfirmationMode(mode: TerminalPasteConfirmationMode) {
        terminalBehaviorStore.setPasteConfirmationMode(mode)
    }

    /** Persists whether newly opened terminal sessions start in immersive mode. */
    fun setTerminalStartInImmersiveMode(enabled: Boolean) {
        terminalBehaviorStore.setStartInImmersiveMode(enabled)
    }

    /** Persists the default shortcut bar visibility policy for newly opened sessions. */
    fun setTerminalShortcutBarVisibility(visibility: TerminalShortcutBarVisibility) {
        terminalBehaviorStore.setShortcutBarVisibility(visibility)
    }

    /** Updates the optional local shortcut without touching toolbar macros or remote input. */
    fun setTerminalLocalShortcut(action: TerminalLocalAction, letter: Char?) {
        terminalBehaviorStore.setLocalShortcut(action, letter)
    }

    /** Applies immediately to the terminal currently on screen. */
    fun setTerminalVolumeKeysAdjustFontSize(enabled: Boolean) {
        terminalBehaviorStore.setVolumeKeysAdjustFontSize(enabled)
    }

    /** Applied to connections opened after this call; zero disables SSH transport keepalives. */
    fun setConnectionKeepaliveSeconds(seconds: Int) {
        connectionPreferencesStore.setKeepaliveSeconds(seconds)
    }

    /**
     * Takes effect on the next background wait of every running session, no reconnect
     * needed. Hosts with their own multiplier keep using it.
     */
    fun setConnectionBackgroundKeepaliveMultiplier(multiplier: Int) {
        connectionPreferencesStore.setBackgroundKeepaliveMultiplier(multiplier)
    }

    /** Applied to connections opened after this call. */
    fun setConnectionTimeoutSeconds(seconds: Int) {
        connectionPreferencesStore.setConnectTimeoutSeconds(seconds)
    }

    /** Applied to connections opened after this call; Mosh always requests xterm-256color regardless. */
    fun setSshTerminalType(type: SshTerminalType) {
        connectionPreferencesStore.setSshTerminalType(type)
    }

    /** Configured memory limit for streamed remote files, in MiB. */
    val streamingCacheLimitMebibytes: StateFlow<Int> = runtime.streamingPreferences.cacheLimitMebibytes

    /** Memory streamed files hold now, against the limit this device applies. */
    internal val streamingCacheUsage = runtime.remoteStreamBudget.usage

    /** Takes effect at once; lowering the limit evicts cached blocks immediately. */
    fun setStreamingCacheLimitMebibytes(value: Int) {
        runtime.setStreamingCacheLimitMebibytes(value)
    }

    /** Restores the bundled shortcut layout, including all three transient modifiers. */
    fun resetTerminalShortcuts() {
        terminalShortcutStore.reset()
    }

    /** Returns the retained terminal state for a live session screen. */
    fun terminalEmulator(sessionId: String): TerminalEmulator? = sessionController.terminalEmulator(sessionId)

    /** Records a notification destination without bypassing the app lock. */
    fun requestOpenSession(sessionId: String) {
        _sessionNavigationRequest.value = SessionNavigationRequest.OpenSession(sessionId)
    }

    /** Records a request to show the host screen containing all live sessions. */
    fun requestOpenSessions() {
        _sessionNavigationRequest.value = SessionNavigationRequest.OpenSessions
    }

    /** Marks a notification destination as handled after navigation completes. */
    fun consumeSessionNavigationRequest(request: SessionNavigationRequest) {
        if (_sessionNavigationRequest.value == request) _sessionNavigationRequest.value = null
    }

    /** Maps a lifecycle event to resource-backed wording, keeping orderly exits silent. */
    fun sessionEndMessage(event: SessionEndedEvent): UiText? = resolveSessionEndMessage(event)

    private fun beginForwardSave(rule: PortForwardRule, operation: EditorSaveOperation): Boolean {
        if (!operation.begin()) return false
        val isDestinationValid = rule.type == website.sung.mangossh.data.vault.PortForwardType.DYNAMIC ||
            (!rule.destinationHost.isNullOrBlank() && rule.destinationPort in 1..65535)
        if (rule.bindPort !in 1..65535 || !isDestinationValid) {
            operation.finish(uiText(R.string.message_port_forward_incomplete))
            return false
        }
        return true
    }

    /** A normal save preserves the current listener and its clients. */
    fun savePortForward(rule: PortForwardRule, operation: EditorSaveOperation = EditorSaveOperation()) {
        if (!beginForwardSave(rule, operation)) return
        viewModelScope.launch {
            operation.finish(mutationError(vault.upsertPortForward(rule)))
        }
    }

    /** Authorize the selected destination before either writing or interrupting the old listener. */
    internal fun saveAndRestartPortForward(request: PortForwardRestart, operation: EditorSaveOperation) {
        if (!beginForwardSave(request.replacement, operation)) return
        val generation = runtime.accessState.generation
        fun allowed() = operation.pending && !runtime.accessState.locked.value && generation == runtime.accessState.generation
        fun persist() {
            if (!allowed()) {
                operation.finish(uiText(R.string.editor_save_cancelled))
                return
            }
            viewModelScope.launch {
                val result = sessionController.saveAndRestartPortForward(request, ::allowed)
                if (!operation.pending) return@launch
                operation.finish(mutationError(result.mutation))
                if (result.mutation.isSuccess && !result.restartRequested) {
                    _userMessage.value = uiText(R.string.forward_saved_without_restart)
                }
            }
        }
        if (authorizeSensitive(request.target.requireReauthentication, onCancelled = operation::cancel) { persist() }) persist()
    }

    /** Copy only the phone endpoint of the listener that is still active when the user taps. */
    internal fun copyForwardAddress(listener: PortForwardRuntimeState) {
        if (runtime.accessState.locked.value) return
        val address = activePortForwards.value.firstOrNull { it.ownsListener(listener) }?.localClientAddress() ?: return
        val context = getApplication<Application>()
        val clip = ClipData.newPlainText(context.getString(R.string.forward_copy_address), address)
        clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        try {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            if (android.os.Build.VERSION.SDK_INT < 33) _userMessage.value = uiText(R.string.forward_address_copied)
        } catch (_: RuntimeException) {
            _userMessage.value = uiText(R.string.forward_copy_failed)
        }
    }

    fun removePortForward(ruleId: String) {
        viewModelScope.launch { _userMessage.value = mutationError(sessionController.removePortForward(ruleId)) }
    }

    fun saveSnippet(id: String?, label: String, script: String, appendNewline: Boolean, operation: EditorSaveOperation = EditorSaveOperation()) {
        if (!operation.begin()) return
        if (label.isBlank() || script.isBlank()) {
            operation.finish(uiText(R.string.message_snippet_required))
            return
        }
        viewModelScope.launch {
            val result = vault.upsertSnippet(
                CommandSnippet(
                    id = id ?: UUID.randomUUID().toString(),
                    label = label.trim(),
                    script = script,
                    appendNewline = appendNewline,
                ),
            )
            operation.finish(mutationError(result))
        }
    }

    fun removeSnippet(id: String) {
        viewModelScope.launch { _userMessage.value = mutationError(vault.removeSnippet(id)) }
    }

    fun startPortForward(sessionId: String, rule: PortForwardRule) {
        val profile = vault.snapshot.value.profiles.firstOrNull { it.id == rule.profileId } ?: return
        if (!authorizeSensitive(profile.requireReauthentication) { startPortForward(sessionId, rule) }) return
        sessionController.startPortForward(sessionId, rule)
    }

    /** Recovery uses the existing PIN/biometric grant and cancels cleanly when declined. */
    private fun authorizeForwardRequest(request: website.sung.mangossh.session.ForwardAuthorizationRequest) {
        if (sessionController.forwardAuthorization.value.none { it.id == request.id }) return
        val profile = vault.snapshot.value.profiles.firstOrNull { it.id == request.profileId }
        if (profile == null) { sessionController.respondToForwardAuthorization(request.id, false); return }
        if (authorizeSensitive(profile.requireReauthentication,
                onCancelled = { sessionController.respondToForwardAuthorization(request.id, false) }) {
                authorizeForwardRequest(request)
            }) sessionController.respondToForwardAuthorization(request.id, true)
    }

    /**
     * Starts [rule] on a connection opened just for it, so a tunnel does not
     * require a terminal session for the same host.
     */
    fun startPortForwardOnNewConnection(profile: ConnectionProfile, rule: PortForwardRule) {
        if (!authorizeSensitive(profile.requireReauthentication) { startPortForwardOnNewConnection(profile, rule) }) return
        runCatching { sessionController.startPortForwardOnNewConnection(profile, rule) }
            .onFailure {
                _userMessage.value = uiText(R.string.session_ended_connection_failed)
            }
    }

    fun stopPortForward(sessionId: String, ruleId: String) {
        sessionController.stopPortForward(sessionId, ruleId)
    }

    /** Refreshes connection counts shown for running forwards; see the forwards screen. */
    fun refreshPortForwardActivity() = sessionController.refreshPortForwardActivity()

    /** Explicit retries may restore a disconnected SSH companion. */
    fun requestServerResources(sessionId: String) {
        sessionController.requestServerResources(sessionId)
    }

    /** Mirrors resource-panel foreground visibility without changing the terminal lifecycle. */
    fun setServerResourceMonitoring(sessionId: String, active: Boolean) =
        sessionController.setServerResourceMonitoring(sessionId, active)

    /**
     * Opens the remote file browser on a terminal session that is already
     * connected, reusing its authenticated transport.
     *
     * A repeated call for the session already being browsed is ignored so a
     * recomposition cannot throw the user back to their home directory.
     */
    fun openRemoteBrowser(sessionId: String) = remoteBrowserCoordinator.openForSession(sessionId)

    /**
     * Opens the remote file browser on a host that has no session yet.
     *
     * This authenticates a connection dedicated to file transfer, so browsing
     * files does not require starting a shell first. The connection is released
     * when the browser closes, once any transfer it started has finished.
     */
    fun openRemoteBrowserForProfile(profile: ConnectionProfile) = remoteBrowserCoordinator.openForProfile(profile)

    /** Returns to the directory the session's account starts in. */
    fun remoteBrowserHome() = remoteBrowserCoordinator.home()

    /** Lists [path] in the already-open browser. */
    fun navigateRemoteBrowser(path: String) = remoteBrowserCoordinator.navigate(path)

    /** Navigates to the parent of the current directory. */
    fun remoteBrowserUp() = remoteBrowserCoordinator.up()

    /** Re-lists the current directory, for example after an upload. */
    fun refreshRemoteBrowser() = remoteBrowserCoordinator.refresh()

    fun closeRemoteBrowser() = remoteBrowserCoordinator.close()

    /**
     * Opens [entry]: directories are listed, audio and video are streamed to a
     * player, other files are previewed, and a symlink is resolved on the server
     * first because a listing only reports the link itself, not what it points at.
     */
    fun openRemoteEntry(entry: RemoteFileEntry) = remoteBrowserCoordinator.openEntry(entry)

    /**
     * Downloads [path] whole into the private cache, then asks the screen to
     * hand it to another app. Suits documents and images that need every byte.
     */
    fun openRemoteWithApp(path: String) = remoteBrowserCoordinator.openWithApp(path)

    /**
     * Offers [path] to a player or viewer as a seekable stream: bytes are read
     * over SFTP only as the other app asks for them and cached in memory.
     */
    fun streamRemoteFile(path: String) = remoteBrowserCoordinator.stream(path)

    /** Stops preparing a file for another app; a partial download is deleted. */
    fun cancelRemoteOpen() = remoteBrowserCoordinator.cancelOpen()

    /** Called once the screen has handed [RemoteBrowserUiState.pendingLaunch] to another app. */
    fun consumeRemoteLaunch() = remoteBrowserCoordinator.consumeLaunch()

    /** Loads a read-only text preview of a remote file. */
    fun previewRemoteFile(path: String) = remoteBrowserCoordinator.preview(path)

    fun dismissRemotePreview() = remoteBrowserCoordinator.dismissPreview()

    /** Downloads into the new URI returned by the browser’s CreateDocument contract. */
    fun downloadRemoteFileToCreatedDocument(sessionId: String, remotePath: String, destination: Uri) =
        remoteBrowserCoordinator.downloadFile(sessionId, remotePath, destination)

    /** Downloads a browsed remote directory into a folder the user selected. */
    fun downloadRemoteDirectory(sessionId: String, remotePath: String, destinationTree: Uri) =
        remoteBrowserCoordinator.downloadDirectory(sessionId, remotePath, destinationTree)

    /** Uploads a selected document into the session and directory that launched the picker. */
    fun uploadToRemoteBrowser(sessionId: String, remoteDirectory: String, source: Uri) =
        remoteBrowserCoordinator.uploadFile(sessionId, remoteDirectory, source)

    /** Uploads a selected local folder into the session and directory that launched the picker. */
    fun uploadDirectoryToRemoteBrowser(sessionId: String, remoteDirectory: String, sourceTree: Uri) =
        remoteBrowserCoordinator.uploadDirectory(sessionId, remoteDirectory, sourceTree)

    fun pauseTransfer(transferId: String) = sessionController.pauseTransfer(transferId)

    fun resumeTransfer(transferId: String) = sessionController.resumeTransfer(transferId)

    fun cancelTransfer(transferId: String) = sessionController.cancelTransfer(transferId)

    fun retryTransfer(transferId: String) = sessionController.retryTransfer(transferId)

    fun clearFinishedTransfers() = sessionController.clearFinishedTransfers()

    /**
     * Reopens the remote browser on the directory a finished upload landed in.
     *
     * Only the connection the upload ran on is reused; a closed session cannot
     * be reopened from here because its prompts would have nowhere to render.
     */
    /**
     * Opens a file browser on the host an interrupted transfer belongs to. Once that
     * connection verifies the same server, the transfer is handed to it and can resume.
     */
    fun reconnectForTransfer(transfer: ScpTransferState) = remoteBrowserCoordinator.reconnectForTransfer(transfer)

    fun openRemoteDirectoryFromTransfer(transfer: ScpTransferState) = remoteBrowserCoordinator.openDirectoryFromTransfer(transfer)

    fun respondToSessionPrompt(prompt: SessionPrompt, values: List<String>?) {
        sessionController.respondToPrompt(prompt.requestId, values)
    }

    private val _keyOperationBusy = MutableStateFlow(false)
    val keyOperationBusy = _keyOperationBusy.asStateFlow()

    /**
     * Copies, saves or shares one half of a stored key pair. Private-key exports run only after
     * the configured access check and only while that authorization is still current; the
     * public key is not secret and is exported without one.
     */
    fun exportKey(id: String, part: KeyExportPart, target: KeyExportTarget) {
        val private = part == KeyExportPart.PRIVATE
        if (_keyOperationBusy.value || (private && !authorizeSensitive { exportKey(id, part, target) })) return
        val key = vault.snapshot.value.keys.firstOrNull { it.id == id } ?: return
        val authorizationGeneration = runtime.accessState.generation
        fun stillAuthorized() = !private ||
            (!runtime.accessState.locked.value && authorizationGeneration == runtime.accessState.generation)
        val application = getApplication<Application>()
        _keyOperationBusy.value = true
        viewModelScope.launch {
            try {
                val text = if (private) key.privateKeyPem else key.publicKey.trim() + "\n"
                when (target) {
                    is KeyExportTarget.File -> withContext(cryptoDispatcher) {
                        check(stillAuthorized())
                        val bytes = text.encodeToByteArray()
                        try {
                            application.contentResolver.openOutputStream(target.uri, "wt")?.use { it.write(bytes) }
                                ?: throw java.io.IOException()
                        } finally { bytes.fill(0) }
                    }
                    KeyExportTarget.Clipboard -> {
                        check(stillAuthorized())
                        copyKeyToClipboard(application, text, private)
                        // Android 13 and later confirm a copy with their own clipboard preview.
                        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) {
                            _userMessage.value = uiText(if (private) R.string.message_private_key_copied else R.string.message_public_key_copied)
                        }
                    }
                    KeyExportTarget.Share -> {
                        check(stillAuthorized())
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, text)
                            .putExtra(Intent.EXTRA_TITLE, key.label)
                        try {
                            application.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } catch (_: android.content.ActivityNotFoundException) {
                            _userMessage.value = uiText(R.string.message_key_share_unavailable)
                        }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (_: Exception) { _userMessage.value = uiText(R.string.message_key_export_failed)
            } finally { _keyOperationBusy.value = false }
        }
    }

    /** A private key is flagged sensitive so the system clipboard preview and keyboards hide it. */
    private fun copyKeyToClipboard(context: Context, text: String, private: Boolean) {
        val clip = ClipData.newPlainText(if (private) "SSH private key" else "SSH public key", text)
        if (private) {
            // ClipDescription.EXTRA_IS_SENSITIVE (API 33); older releases honor the same key.
            clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    }

    private val _authenticationOperationBusy = MutableStateFlow(false)
    /** Serializes encrypted credential writes; generated keys remain staged until a successful save. */
    val authenticationOperationBusy = _authenticationOperationBusy.asStateFlow()

    /** Registers the lifetime of an editor without retaining any secret in saved instance state. */
    fun beginAuthenticationEdit(token: String) { authenticationEditors.add(token) }

    /** Releases staged key material and makes late crypto/authorization results ineligible to save. */
    fun discardAuthenticationEdit(token: String) {
        authenticationEditors.remove(token)
        authenticationKeyPreparations.remove(token)
        stagedAuthenticationKeys.remove(token)
    }

    /** Generates, imports or re-encodes a key off the main dispatcher, returning metadata only. */
    internal fun prepareAuthenticationKey(token: String, request: AuthenticationKeyRequest, done: (website.sung.mangossh.data.vault.SshKeySummary?, UiText?) -> Unit) {
        if (token !in authenticationEditors || !authenticationKeyPreparations.add(token)) return
        fun prepare() {
            val generation = runtime.accessState.generation
            fun allowed() = token in authenticationEditors && !runtime.accessState.locked.value && generation == runtime.accessState.generation
            viewModelScope.launch {
                try {
                    val previous = stagedAuthenticationKeys[token]
                    val source = (request as? AuthenticationKeyRequest.Edit)?.let { edit ->
                        previous?.key?.takeIf { it.id == edit.id } ?: vault.snapshot.value.keys.firstOrNull { it.id == edit.id }
                    }
                    val key = withContext(cryptoDispatcher) {
                        check(allowed())
                        when (request) {
                            is AuthenticationKeyRequest.Generate -> keyManager.generateKey(request.type, request.label, request.passphrase, request.remember)
                            is AuthenticationKeyRequest.Import -> keyManager.importPrivateKey(request.label, request.contents, request.passphrase, request.remember)
                            is AuthenticationKeyRequest.Edit -> keyManager.editKey(requireNotNull(source), request.request)
                        }
                    }
                    if (!allowed()) {
                        if (token in authenticationEditors) done(null, uiText(R.string.vault_invalid))
                        return@launch
                    }
                    val original = if (request is AuthenticationKeyRequest.Edit) {
                        if (previous?.key?.id == request.id) previous.original else source
                    } else null
                    stagedAuthenticationKeys[token] = website.sung.mangossh.data.vault.StagedKeyChange(key, original)
                    done(key.summary(), null)
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (error: Exception) {
                    if (token in authenticationEditors) done(null, uiText(when (error) {
                        is IncorrectKeyPassphraseException -> R.string.message_key_passphrase_incorrect
                        is KeyPassphraseRequiredException -> R.string.message_key_passphrase_required
                        is website.sung.mangossh.data.keys.UnsupportedDsaKeyException -> R.string.ssh_dsa_unsupported
                        is website.sung.mangossh.data.keys.UnsupportedKeyEncryptionException -> R.string.ssh_key_encryption_unsupported
                        else -> R.string.message_key_update_failed
                    }))
                } finally { authenticationKeyPreparations.remove(token) }
            }
        }
        if (authorizeSensitive(onCancelled = {
            authenticationKeyPreparations.remove(token)
            if (token in authenticationEditors) done(null, uiText(R.string.vault_invalid))
        }) { prepare() }) prepare()
    }

    /** Commits a credential and its staged key in one authorized vault mutation. */
    internal fun saveAuthentication(request: AuthenticationEditRequest, operation: EditorSaveOperation) {
        if (_authenticationOperationBusy.value || !operation.begin()) return
        fun persist() {
            if (!operation.pending) return
            if (request.label.isBlank() || request.token !in authenticationEditors) {
                operation.finish(uiText(R.string.vault_invalid)); return
            }
            val generation = runtime.accessState.generation
            fun allowed() = operation.pending && request.token in authenticationEditors && !runtime.accessState.locked.value && generation == runtime.accessState.generation
            val staged = stagedAuthenticationKeys[request.token]?.takeIf { it.key.id == request.keyId }
            _authenticationOperationBusy.value = true
            viewModelScope.launch {
                try {
                    val result = if (request.id == null) vault.addAuthentication(website.sung.mangossh.data.vault.StoredAuthentication(
                        UUID.randomUUID().toString(), request.label.trim(), request.password, request.keyId), staged, ::allowed)
                    else vault.editAuthentication(request.id, request.label.trim(), request.password, request.clearPassword, request.keyId, staged, ::allowed)
                    if (result.isSuccess) stagedAuthenticationKeys.remove(request.token)
                    operation.finish(mutationError(result))
                } finally { _authenticationOperationBusy.value = false }
            }
        }
        if (authorizeSensitive(onCancelled = operation::cancel) { persist() }) persist()
    }

    /** Deletes the reviewed credential and all host/agent references under the access guard. */
    fun removeAuthentication(id: String) {
        if (_authenticationOperationBusy.value || !authorizeSensitive { removeAuthentication(id) }) return
        val generation = runtime.accessState.generation
        _authenticationOperationBusy.value = true
        viewModelScope.launch {
            try {
                _userMessage.value = mutationError(vault.removeAuthentication(id) {
                    !runtime.accessState.locked.value && generation == runtime.accessState.generation
                })
            } finally { _authenticationOperationBusy.value = false }
        }
    }

    fun dismissUserMessage() {
        _userMessage.value = null
    }

    /** [controlUrl] is a normalized server URL; "" signs in to Tailscale's own control plane. */
    fun beginEmbeddedTsnetBrowserEnrollment(controlUrl: String = "") {
        viewModelScope.launch {
            try {
                embeddedTsnetManager.beginBrowserEnrollment(controlUrl)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _userMessage.value = uiText(R.string.embedded_tsnet_browser_start_failed)
            }
        }
    }

    /** Hands a one-shot mutable key directly to the runtime and clears it on every path. */
    fun beginEmbeddedTsnetAuthKeyEnrollment(authKey: CharArray, controlUrl: String = "") {
        viewModelScope.launch {
            try {
                embeddedTsnetManager.beginAuthKeyEnrollment(authKey, controlUrl)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _userMessage.value = uiText(R.string.embedded_tsnet_auth_key_failed)
            } finally {
                authKey.fill('\u0000')
            }
        }
    }

    /** Starts or stops keeping the embedded node up for the visible device list. */
    fun setTsnetDeviceBrowsing(visible: Boolean) {
        embeddedTsnetManager.setDeviceBrowsing(visible)
        if (visible && _embeddedTsnetNodeName.value == null) {
            viewModelScope.launch {
                _embeddedTsnetNodeName.value = runCatching { embeddedTsnetManager.nodeName() }.getOrNull()
            }
        }
    }

    /**
     * Connects to a tailnet device through a profile that is not in the vault,
     * so unlike [connect] it records no usage statistics.
     */
    fun quickConnectTsnetDevice(profile: ConnectionProfile): String? {
        if (!authorizeSensitive(profile.requireReauthentication) {
                quickConnectTsnetDevice(profile)?.let { _sessionNavigationRequest.value = SessionNavigationRequest.OpenSession(it) }
            }
        ) {
            return null
        }
        return sessionController.connect(profile)
    }

    fun logoutEmbeddedTsnet() {
        viewModelScope.launch {
            runCatching { embeddedTsnetManager.logout() }
                .onSuccess {
                    _userMessage.value = uiText(R.string.embedded_tsnet_logout_complete)
                }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    _userMessage.value = uiText(
                        if (error is TsnetSessionsActiveException) {
                            R.string.embedded_tsnet_logout_sessions_active
                        } else {
                            R.string.embedded_tsnet_logout_failed
                        },
                    )
                }
        }
    }

    fun reportUserMessage(message: UiText) {
        _userMessage.value = message
    }

    /** Reports fixed application wording without resolving it before a locale change. */
    fun reportUserMessage(@StringRes resourceId: Int, vararg arguments: Any) {
        _userMessage.value = uiText(resourceId, *arguments)
    }

    /** A null password requests reuse for the same account. An empty password explicitly clears it. */
    fun saveWebDavConfig(
        endpoint: String,
        username: String,
        password: String?,
        remoteFileName: String,
        operation: EditorSaveOperation = EditorSaveOperation(),
    ) {
        if (!operation.begin()) return
        val normalizedEndpoint = endpoint.trim().trimEnd('/')
        val normalizedFileName = remoteFileName.trim().trimStart('/')
        if (normalizedEndpoint.isBlank() || username.isBlank() || normalizedFileName.isBlank()) {
            operation.finish(uiText(R.string.message_webdav_fields_required))
            return
        }
        val config = WebDavConfig(normalizedEndpoint, username.trim(), password.orEmpty(), normalizedFileName)
        if (runCatching { WebDavClient.validateConfig(config) }.isFailure) {
            operation.finish(uiText(R.string.message_webdav_invalid_configuration))
            return
        }
        val result = backupCoordinator.changeWebDavConfig(config, keepMatchingPassword = password == null) { operation.pending }
        viewModelScope.launch {
            operation.finish(when (result.await()) {
                null -> null
                BackupFailure.BUSY -> uiText(R.string.editor_save_busy)
                BackupFailure.CANCELLED -> uiText(R.string.editor_save_cancelled)
                BackupFailure.LOCKED -> uiText(R.string.backup_error_locked)
                BackupFailure.CHANGED -> uiText(R.string.webdav_edit_changed)
                BackupFailure.INVALID -> uiText(R.string.message_webdav_invalid_configuration)
                else -> uiText(R.string.vault_write_failed)
            })
        }
    }

    /** Removes the destination through the same approval path as a destination edit. */
    fun clearWebDavConfig() { backupCoordinator.changeWebDavConfig(null) }

    /** Toggles device-local screenshot and recents-thumbnail blocking. */
    fun setBlockScreenshots(enabled: Boolean) = screenSecurityStore.setBlockScreenshots(enabled)

    /** PIN derivation and grant ownership are shared with isolated security regression fixtures. */
    fun configureAppPin(pin: String) = appLockCoordinator.configurePin(pin)
    /** Disables protection after any required sensitive-action confirmation. */
    fun clearAppLock() = appLockCoordinator.clear()
    /** Changes biometric availability without granting an unlock or a sensitive-action approval. */
    fun setBiometricUnlockEnabled(enabled: Boolean) = appLockCoordinator.setBiometricEnabled(enabled)
    /** Changes the grace period without unlocking the app. */
    fun setAutoLockDelay(delay: AppLockDelay) = appLockCoordinator.setAutoLockDelay(delay)

    /** Explicit locking revokes outstanding document and biometric requests. */
    fun lockForBackground() = appLockCoordinator.lock()

    /** Records ordinary backgrounding, excluding app-owned document activities. */
    fun noteBackgrounded(nowElapsedMillis: Long = SystemClock.elapsedRealtime()) = appLockCoordinator.noteBackgrounded(nowElapsedMillis)

    /** Evaluates the monotonic grace period after ordinary backgrounding. */
    fun evaluateAutoLock(nowElapsedMillis: Long = SystemClock.elapsedRealtime()) = appLockCoordinator.evaluateAutoLock(nowElapsedMillis)

    /** Mirrors actual screen visibility without pausing protocol processing. */
    fun setVisibleTerminal(sessionId: String?) {
        sessionController.setVisibleTerminal(sessionId)
        if (sessionId != null && sessions.value.any { it.id == sessionId && it.canSwitchToTerminal() }) {
            _terminalVisits.update { it.visit(sessionId) }
        }
    }
    fun unlockWithPin(pin: String) = appLockCoordinator.unlockWithPin(pin)

    fun checkForUpdates() = updateManager.checkNow()

    fun downloadUpdate() = updateManager.download()

    fun cancelUpdateDownload() = updateManager.cancelDownload()

    /** Delegates installation to the distribution-specific implementation. */
    fun installReadyUpdate(context: Context) {
        updateManager.installReadyUpdate(context)?.let { _userMessage.value = it }
    }

    /** Surfaces a failure to open a validated project or release URL in a browser. */
    fun reportReleasePageOpenFailed() {
        _userMessage.value = uiText(R.string.github_page_unavailable)
    }

    fun setAutomaticUpdateCheckEnabled(enabled: Boolean) {
        updateManager.setAutomaticCheckEnabled(enabled)
    }

    fun dismissUpdateNotice() = updateManager.dismissNotice()

    /** The validated release page for the release currently offered or in flight, if any. */
    fun releasePageUrl(): String? = updateManager.releasePageUrl()

    override fun onCleared() {
        draftInbox.close()
        backupCoordinator.cancel()
        updateManager.close()
    }
}
