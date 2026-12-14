@file:OptIn(ExperimentalMaterial3Api::class)

package website.sung.mangossh.presentation

import androidx.compose.runtime.DisposableEffect

import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.net.toUri
import androidx.core.view.SoftwareKeyboardControllerCompat
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import website.sung.mangossh.data.vault.VaultStatus
import website.sung.mangossh.data.vault.VaultFailureReason
import website.sung.mangossh.R
import website.sung.mangossh.data.keys.KeyEditRequest
import website.sung.mangossh.data.keys.SshKeyGenerationType
import website.sung.mangossh.data.vault.CommandSnippet
import website.sung.mangossh.data.vault.PortForwardRule
import website.sung.mangossh.data.vault.PortForwardType
import website.sung.mangossh.data.vault.SshKeySummary
import website.sung.mangossh.domain.AuthenticationMethod
import website.sung.mangossh.domain.ConnectionProfile
import website.sung.mangossh.domain.ConnectionProtocol
import website.sung.mangossh.domain.ConnectionRoute
import website.sung.mangossh.domain.HostShortcutPreset
import website.sung.mangossh.session.QuickConnectIdentity
import website.sung.mangossh.session.ScpTransferState
import website.sung.mangossh.session.SessionEndMessageKind
import website.sung.mangossh.session.AuthenticationField
import website.sung.mangossh.session.HostKeyPromptKind
import website.sung.mangossh.session.SessionKind
import website.sung.mangossh.session.SessionPrompt
import website.sung.mangossh.session.SessionPromptText
import website.sung.mangossh.session.SessionPromptTextKind
import website.sung.mangossh.session.PortForwardCarrier
import website.sung.mangossh.session.PortForwardRuntimePhase
import website.sung.mangossh.session.isRunning
import website.sung.mangossh.session.PortForwardRuntimeState
import website.sung.mangossh.session.PortForwardStopOutcome
import website.sung.mangossh.session.SessionAttention
import website.sung.mangossh.session.TerminalSessionPhase
import website.sung.mangossh.session.tsnet.EmbeddedTsnetControlServer
import org.connectbot.terminal.VTermKey
import website.sung.mangossh.presentation.settings.AboutSettingsState
import website.sung.mangossh.presentation.settings.AppearanceSettingsState
import website.sung.mangossh.presentation.settings.BackupSettingsState
import website.sung.mangossh.presentation.settings.ConnectionSettingsState
import website.sung.mangossh.presentation.settings.SecuritySettingsState
import website.sung.mangossh.presentation.settings.SETTINGS_TWO_PANE_MIN_WIDTH
import website.sung.mangossh.presentation.settings.SettingsScreen
import website.sung.mangossh.presentation.settings.SettingsScreenState
import website.sung.mangossh.presentation.settings.showsBack
import website.sung.mangossh.presentation.settings.title
import website.sung.mangossh.presentation.settings.ShortcutSettingsState
import website.sung.mangossh.presentation.settings.SnippetSettingsState
import website.sung.mangossh.presentation.settings.TerminalSettingsState
import website.sung.mangossh.presentation.settings.TsnetDeviceActions
import website.sung.mangossh.presentation.settings.TsnetSettingsState
import website.sung.mangossh.presentation.settings.rememberSettingsCallbacks
import website.sung.mangossh.presentation.update.distributionUpdateBadgeDescription

@Composable
fun MangoSshApp(
    viewModel: MangoSshViewModel,
    onRequestBiometricUnlock: (() -> Unit)? = null,
    onRequestNotificationPermission: ((() -> Unit) -> Unit)? = null,
    selectedAppLanguage: AppLanguage,
    onSetAppLanguage: (AppLanguage) -> Unit,
) {
    val endedTerminals by viewModel.endedTerminals.collectAsStateWithLifecycle()
    val appLocked by viewModel.appLocked.collectAsState()
    val appLockConfiguration by viewModel.appLockConfiguration.collectAsStateWithLifecycle()
    val userMessage by viewModel.userMessage.collectAsStateWithLifecycle()
    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    val sessionAttention by viewModel.sessionAttention.collectAsStateWithLifecycle()
    val sessionNavigationRequest by viewModel.sessionNavigationRequest.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var activeSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    var leaveSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(activeSessionId, appLocked) { viewModel.setVisibleTerminal(activeSessionId.takeUnless { appLocked }) }
    val currentActiveSessionId by rememberUpdatedState(activeSessionId)
    LaunchedEffect(viewModel) {
        viewModel.embeddedTsnetAuthorizationUrls.collect { value ->
            // Only the identity's own control server may open a sign-in page.
            val uri = runCatching { value.toUri() }.getOrNull()
            if (
                uri == null ||
                !EmbeddedTsnetControlServer.isAllowedAuthorizationUrl(value, viewModel.embeddedTsnetControlUrl.value)
            ) {
                viewModel.reportUserMessage(R.string.embedded_tsnet_invalid_authorization_url)
                return@collect
            }
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri))
            }.onFailure {
                viewModel.reportUserMessage(R.string.embedded_tsnet_browser_start_failed)
            }
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.sessionEndedEvents.collect { event ->
            if (event.sessionId == currentActiveSessionId) {
                leaveSessionId = null
                if (event.leavesTerminal()) activeSessionId = null
                // A retained terminal presents its failure together with Reconnect. Owners
                // without retained output still need the standalone operation message.
                if (viewModel.endedTerminals.value.none { it.session.id == event.sessionId }) {
                    viewModel.sessionEndMessage(event)?.let(viewModel::reportUserMessage)
                }
            }
        }
    }
    LaunchedEffect(sessionNavigationRequest, appLocked, sessions) {
        val request = sessionNavigationRequest ?: return@LaunchedEffect
        if (appLocked) return@LaunchedEffect

        when (request) {
            SessionNavigationRequest.OpenSessions -> {
                viewModel.selectSection(AppSection.HOSTS)
                activeSessionId = null
                leaveSessionId = null
            }

            is SessionNavigationRequest.OpenSession -> {
                val session = sessions.firstOrNull { it.id == request.sessionId }
                when {
                    session == null -> viewModel.reportUserMessage(R.string.session_notification_target_unavailable)
                    session.kind == SessionKind.TERMINAL -> {
                        activeSessionId = request.sessionId
                        leaveSessionId = null
                    }
                    // A shell-less connection has no terminal to open, so its
                    // notification leads to the page that owns it instead.
                    else -> {
                        activeSessionId = null
                        leaveSessionId = null
                        viewModel.selectSection(
                            if (session.kind == SessionKind.PORT_FORWARD) {
                                AppSection.FORWARDS
                            } else {
                                AppSection.HOSTS
                            },
                        )
                    }
                }
            }
        }
        viewModel.consumeSessionNavigationRequest(request)
    }
    if (appLocked) {
        val verification by viewModel.pinVerification.collectAsStateWithLifecycle()
        AppLockScreen(
            state = verification,
            configuration = appLockConfiguration,
            message = userMessage.takeIf { it == uiText(R.string.biometric_unavailable) },
            onUnlockWithPin = viewModel::unlockWithPin,
            onRequestBiometric = onRequestBiometricUnlock,
            onDismissMessage = viewModel::dismissUserMessage,
            onEdit = viewModel::dismissPinError,
        )
        return
    }

    val reauthenticationPending by viewModel.reauthenticationPending.collectAsStateWithLifecycle()
    if (reauthenticationPending) {
        val verification by viewModel.pinVerification.collectAsStateWithLifecycle()
        SensitivePinDialog(
            state = verification,
            onSubmit = viewModel::verifySensitiveAction,
            onDismiss = viewModel::cancelReauthentication,
            onEdit = viewModel::dismissPinError,
        )
    }
    val transferConflicts by viewModel.transferConflicts.collectAsStateWithLifecycle()
    val remoteOperations by viewModel.remoteOperations.collectAsStateWithLifecycle()
    val remoteOperationPrompts by viewModel.remoteOperationPrompts.collectAsStateWithLifecycle()
    remoteOperationPrompts.firstOrNull()?.let { prompt ->
        RemoteOperationConfirmation(prompt) { viewModel.decideRemoteOperation(prompt.id, it) }
    }
    transferConflicts.firstOrNull()?.let { conflict ->
        androidx.compose.runtime.key(conflict.id) { TransferConflictDialog(conflict) { viewModel.resolveTransferConflict(conflict.id, it) } }
    }
    val sessionPrompts by viewModel.sessionPrompts.collectAsStateWithLifecycle()
    val remoteEditor by viewModel.remoteEditor.collectAsStateWithLifecycle()
    remoteEditor?.let {
        androidx.compose.runtime.key(it.identity) {
            RemoteTextEditorScreen(it, viewModel::changeRemoteDraft, viewModel::saveRemoteEditor, viewModel::reloadRemoteEditor,
                viewModel::closeRemoteEditor, onReview = viewModel::reviewRemoteSave, onDismissReview = viewModel::dismissRemoteReview,
                onRestoreDraft = viewModel::restoreRemoteDraft, onDiscardDraft = viewModel::discardRemoteDraft,
                onRetryDraft = viewModel::flushRemoteDraft, onKeepAndClose = viewModel::keepDraftAndCloseRemoteEditor,
                onConfirmLegacy = viewModel::confirmLegacyDraft, onDismissLegacy = viewModel::dismissLegacyDraft,
                onDeleteDamaged = viewModel::deleteDamagedDraft,
                onDiscardAndClose = viewModel::discardAndCloseRemoteEditor)
        }
        sessionPrompts.firstOrNull()?.let { prompt ->
            SessionPromptDialog(prompt) { values -> viewModel.respondToSessionPrompt(prompt, values) }
        }
        userMessage?.let { UserMessageDialog(it, viewModel::dismissUserMessage) }
        return
    }
    val hosts by viewModel.hosts.collectAsStateWithLifecycle()
    val draftInbox by viewModel.draftInbox.state.collectAsStateWithLifecycle()
    draftInbox?.let {
        DraftInboxScreen(it, hosts, viewModel.draftInbox)
        sessionPrompts.firstOrNull()?.let { prompt ->
            SessionPromptDialog(prompt) { values -> viewModel.respondToSessionPrompt(prompt, values) }
        }
        userMessage?.let { UserMessageDialog(it, viewModel::dismissUserMessage) }
        return
    }
    val visibleHosts by viewModel.visibleHosts.collectAsStateWithLifecycle()
    val hostQuery by viewModel.hostQuery.collectAsStateWithLifecycle()
    val hostSortMode by viewModel.hostSortMode.collectAsStateWithLifecycle()
    val favoritesOnly by viewModel.favoritesOnly.collectAsStateWithLifecycle()
    val hostsReorderable by viewModel.hostsReorderable.collectAsStateWithLifecycle()
    val keys by viewModel.keys.collectAsStateWithLifecycle()
    val authentications by viewModel.authentications.collectAsStateWithLifecycle()
    val snippets by viewModel.snippets.collectAsStateWithLifecycle()
    val selectedSection by viewModel.selectedSection.collectAsStateWithLifecycle()
    val settingsDestination by viewModel.settingsDestination.collectAsStateWithLifecycle()
    val vaultStatus by viewModel.vaultStatus.collectAsStateWithLifecycle()
    val scpTransfers by viewModel.scpTransfers.collectAsStateWithLifecycle()
    var editingHostId by rememberSaveable { mutableStateOf<String?>(null) }
    // Saveable: the dialog owns an open file picker whose result arrives after recreation.
    var showSshConfigImport by rememberSaveable { mutableStateOf(false) }
    var showHostEditor by rememberSaveable { mutableStateOf(false) }
    // Seeds a new host from an Embedded Tailscale device. Only the first
    // composition reads it; the editor's own saved draft survives recreation.
    var hostEditorPrefill by remember { mutableStateOf<ConnectionProfile?>(null) }
    var showTransfers by rememberSaveable { mutableStateOf(false) }
    var pendingRemoval by remember { mutableStateOf<PendingRemovalRequest?>(null) }
    var hostSearchActive by rememberSaveable { mutableStateOf(false) }
    val hostSearchFocusRequester = remember { FocusRequester() }
    var hostSearchFocusRequested by remember { mutableStateOf(false) }

    fun reconnectTransfer(transfer: ScpTransferState) {
        showTransfers = false
        if (QuickConnectIdentity.isTemporary(transfer.profileId)) {
            // An unsaved device has no vault record to dial. Never substitute a same-named saved host.
            viewModel.closeRemoteBrowser()
            activeSessionId = null
            leaveSessionId = null
            viewModel.openTsnetRecovery()
            viewModel.reportUserMessage(R.string.quick_connect_recovery)
        } else viewModel.reconnectForTransfer(transfer)
    }

    fun closeHostSearch() {
        hostSearchActive = false
        hostSearchFocusRequested = false
        viewModel.clearHostQuery()
    }

    // Leaving the host list mid-search should not leave a stale filter behind
    // for the next visit, since the search field itself is HOSTS-only chrome.
    LaunchedEffect(selectedSection) {
        if (selectedSection != AppSection.HOSTS && hostSearchActive) closeHostSearch()
    }

    fun openHostEditor(host: ConnectionProfile? = null, prefill: ConnectionProfile? = null) {
        editingHostId = host?.id
        hostEditorPrefill = prefill
        showHostEditor = true
    }

    // The remote browser is layered in front of the terminal so leaving it
    // returns to whichever screen opened it. A browser-owned connection has no
    // shell, so its host-key and authentication prompts are rendered here.
    val remoteBrowserState by viewModel.remoteBrowser.collectAsStateWithLifecycle()
    remoteBrowserState?.let { browserState ->
        val browserPrompt = sessionPrompts.firstOrNull { it.sessionId == browserState.sessionId }
        val visiblePrompt = browserPrompt ?: sessionPrompts.firstOrNull { it.sessionId != browserState.sessionId }
        RemoteFileBrowserScreen(
            onEditText = viewModel::editRemoteText,
            state = browserState,
            onNavigate = viewModel::navigateRemoteBrowser,
            onHome = viewModel::remoteBrowserHome,
            onUp = viewModel::remoteBrowserUp,
            onRefresh = viewModel::refreshRemoteBrowser,
            onOpenEntry = viewModel::openRemoteEntry,
            onDownload = viewModel::downloadRemoteFileToCreatedDocument,
            onDownloadDirectory = viewModel::downloadRemoteDirectory,
            onUpload = viewModel::uploadToRemoteBrowser,
            onUploadDirectory = viewModel::uploadDirectoryToRemoteBrowser,
            onDismissPreview = viewModel::dismissRemotePreview,
            onClose = viewModel::closeRemoteBrowser,
            onOpenWithApp = viewModel::openRemoteWithApp,
            onStream = viewModel::streamRemoteFile,
            onCancelOpen = viewModel::cancelRemoteOpen,
            onLaunchConsumed = viewModel::consumeRemoteLaunch,
            onOperation = viewModel::startRemoteOperation,
            onListingChange = { viewModel.changeRemoteListing(browserState, it) },
            onToggleSelection = { viewModel.selectRemotePath(browserState, it) },
            onSelectAll = { viewModel.selectAllRemotePaths(browserState) },
            onClearSelection = viewModel::clearRemoteSelection,
            onCopy = viewModel::copyRemoteSelection,
            onClearClipboard = viewModel::clearRemoteClipboard,
            onPlatform = viewModel::changeRemotePlatform,
            onTasks = { showTransfers = true },
            operationBusy = remoteOperations.any { it.request.sessionId == browserState.sessionId && it.active },
        )
        if (showTransfers && (scpTransfers.isNotEmpty() || remoteOperations.isNotEmpty())) {
            FileTransfersSheet(
                transfers = scpTransfers,
                operations = remoteOperations,
                onCancelOperation = viewModel::cancelRemoteOperation,
                onPause = viewModel::pauseTransfer,
                onResume = viewModel::resumeTransfer,
                onCancel = viewModel::cancelTransfer,
                onRetry = viewModel::retryTransfer,
                onOpenRemoteDirectory = { transfer ->
                    showTransfers = false
                    viewModel.openRemoteDirectoryFromTransfer(transfer)
                },
                onClearFinished = viewModel::clearFinishedTransfers,
                onDismiss = { showTransfers = false },
                onReconnect = ::reconnectTransfer,
            )
        }
        visiblePrompt?.let { prompt ->
            SessionPromptDialog(
                prompt = prompt,
                onRespond = { values -> viewModel.respondToSessionPrompt(prompt, values) },
            )
        }
        userMessage?.let { UserMessageDialog(it, viewModel::dismissUserMessage) }
        return
    }

    // The session and its emulator are resolved together, and the terminal
    // branch is entered only when both are present. `terminalEmulator` is a plain
    // map read that Compose does not track, so treating it as an independent
    // condition would let a recomposition find the session still listed while its
    // emulator had already been released, and the screen would then have to
    // abandon the terminal, its prompt dialog, and its emulator view without
    // emitting anything in their place.
    val terminalTarget = activeSessionId
        ?.let { id ->
            sessions.firstOrNull { it.id == id && it.kind == SessionKind.TERMINAL }
                ?: endedTerminals.firstOrNull { it.session.id == id && it.session.kind == SessionKind.TERMINAL }?.session
        }
        ?.let { session -> viewModel.terminalEmulator(session.id)?.let { session to it } }
    HideTerminalImeOnHostListReturn(
        terminalVisible = terminalTarget != null,
        hostListVisible = terminalTarget == null && selectedSection == AppSection.HOSTS,
    )
    if (terminalTarget == null && activeSessionId != null) {
        LaunchedEffect(activeSessionId) { activeSessionId = null }
    }
    if (terminalTarget != null) {
        ActiveTerminalContent(
            viewModel = viewModel,
            terminalSessions = sessions,
            activeSession = terminalTarget.first,
            terminalEmulator = terminalTarget.second,
            hosts = hosts,
            snippets = snippets,
            sessionAttention = sessionAttention,
            endedTerminals = endedTerminals,
            sessionPrompts = sessionPrompts,
            userMessage = userMessage,
            currentSessionId = { activeSessionId },
            leaveSessionId = leaveSessionId,
            onChangeActiveSessionId = { activeSessionId = it },
            onChangeLeaveSessionId = { leaveSessionId = it },
        )
        return
    }

    // Neither a terminal nor the file browser is showing, so nothing else can
    // render a prompt: a forwarding-only connection has no screen of its own,
    // and a backgrounded Mosh terminal re-authenticating its companion SSH for
    // a forward or a transfer would otherwise wait out its timeout unanswered.
    // Whichever tab is showing hosts the dialog.
    val backgroundPrompt = sessionPrompts.firstOrNull()

    BackHandler(enabled = hostSearchActive) { closeHostSearch() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .focusProperties {
                canFocus = !showHostEditor &&
                    pendingRemoval == null &&
                    userMessage == null &&
                    backgroundPrompt == null
            },
    ) {
        Scaffold(
            topBar = {
                if (selectedSection == AppSection.HOSTS && hostSearchActive) {
                    HostSearchTopBar(
                        query = hostQuery,
                        onQueryChange = viewModel::setHostQuery,
                        onClose = ::closeHostSearch,
                        focusRequester = hostSearchFocusRequester,
                        focusRequested = hostSearchFocusRequested,
                        onFocusRequestConsumed = { hostSearchFocusRequested = false },
                    )
                } else {
                    // Only Settings has a detail level below its tab: hosts, keys, and
                    // forwards are each already a single screen.
                    val twoPaneSettings = LocalWindowInfo.current.containerDpSize.width >=
                        website.sung.mangossh.presentation.settings.SETTINGS_TWO_PANE_MIN_WIDTH
                    val selectedSettingsDetail = if (selectedSection == AppSection.SETTINGS) {
                        settingsDestination
                            ?: website.sung.mangossh.presentation.settings.SettingsDestination.APPEARANCE.takeIf { twoPaneSettings }
                    } else {
                        null
                    }
                    val showSettingsBack = settingsDestination?.takeIf {
                        selectedSection == AppSection.SETTINGS
                    }?.showsBack(twoPaneSettings) == true
                    CenterAlignedTopAppBar(
                        navigationIcon = {
                            if (showSettingsBack) {
                                IconButton(onClick = viewModel::closeSettingsDestination) {
                                    Icon(
                                        Icons.AutoMirrored.Outlined.ArrowBack,
                                        contentDescription = stringResource(R.string.settings_back),
                                    )
                                }
                            }
                        },
                        title = {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    "MangoSSH",
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (selectedSettingsDetail != null) {
                                        selectedSettingsDetail.title()
                                    } else {
                                        sectionSubtitle(selectedSection)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        actions = {
                            // Transfers are started from the host list, so their
                            // status lives here rather than on a tab of its own.
                            if (selectedSection == AppSection.HOSTS && (scpTransfers.isNotEmpty() || remoteOperations.isNotEmpty())) {
                                FileTransferStatusAction(
                                    transfers = scpTransfers,
                                    remoteActiveCount = remoteOperations.count { it.active },
                                    onClick = { showTransfers = true },
                                )
                            }
                            if (selectedSection == AppSection.HOSTS) {
                                HostFileActions(wide = LocalWindowInfo.current.containerDpSize.width >= 600.dp,
                                    onImport = { showSshConfigImport = true }, onDrafts = viewModel.draftInbox::show)
                                IconButton(onClick = {
                                    hostSearchFocusRequested = true
                                    hostSearchActive = true
                                }) {
                                    Icon(Icons.Outlined.Search, contentDescription = stringResource(R.string.common_search))
                                }
                                HostSortMenu(sortMode = hostSortMode, onSelect = viewModel::setHostSortMode,
                                    favoritesOnly = favoritesOnly, onFavorites = viewModel::setFavoritesOnly)
                            }
                        },
                    )
                }
            },
            floatingActionButton = {
                if (selectedSection == AppSection.HOSTS && vaultStatus !is VaultStatus.Failed) {
                    ExtendedFloatingActionButton(
                        modifier = Modifier.testTag("home-add-host-action"),
                        onClick = { openHostEditor() },
                        icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                        text = { Text(stringResource(R.string.ui_new_host_profile)) },
                    )
                }
            },
            bottomBar = {
                val updateState by viewModel.updateState.collectAsStateWithLifecycle()
                MangoNavigationBar(
                    selectedSection = selectedSection,
                    onSelectSection = viewModel::selectSection,
                    showUpdateBadge = updateState.hasPendingUpdate,
                )
            },
        ) { contentPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    when (selectedSection) {
                        AppSection.HOSTS -> Column(Modifier.fillMaxSize()) {
                            if (favoritesOnly) ActiveFavoritesFilter { viewModel.setFavoritesOnly(false) }
                            HostsScreen(
                                onBrowseHostFiles = viewModel::openRemoteBrowserForProfile,
                                hosts = visibleHosts,
                                favoritesOnly = favoritesOnly,
                                onSetFavorite = viewModel::setHostFavorite,
                                hasAnyHost = hosts.isNotEmpty(),
                                reorderable = hostsReorderable,
                                sessions = sessions,
                                sessionAttention = sessionAttention,
                                endedTerminals = endedTerminals,
                                onClearEnded = viewModel::clearEndedTerminals,
                                vaultStatus = vaultStatus,
                                onEditHost = { openHostEditor(it) },
                                onRemoveHost = { pendingRemoval = PendingRemovalRequest.Host(it) },
                                onConnectHost = { host ->
                                    val connect = { activeSessionId = viewModel.connect(host) }
                                    onRequestNotificationPermission?.invoke(connect) ?: connect()
                                },
                                onOpenSession = { sessionId -> activeSessionId = sessionId },
                                onDisconnectSession = viewModel::disconnect,
                                onReorderHosts = viewModel::reorderHosts,
                                onMoveHost = viewModel::moveHost,
                                onMoveHostToTop = viewModel::moveHostToTop,
                            )
                        }

                        AppSection.KEYS -> AuthenticationScreen(
                            vaultStatus = vaultStatus,
                            keys = keys,
                            authentications = authentications,
                            hosts = hosts,
                            actions = remember(viewModel) { AuthenticationEditorActions(viewModel::beginAuthenticationEdit,
                                viewModel::discardAuthenticationEdit, viewModel::prepareAuthenticationKey, viewModel::saveAuthentication) },
                            onRemove = { pendingRemoval = PendingRemovalRequest.Authentication(it) },
                            onExport = viewModel::exportKey,
                            busy = viewModel.authenticationOperationBusy.collectAsStateWithLifecycle().value ||
                                viewModel.keyOperationBusy.collectAsStateWithLifecycle().value,
                        )
                        AppSection.FORWARDS -> PortForwardsRoute(
                            viewModel = viewModel,
                            hosts = hosts,
                            sessions = sessions,
                            onRemoveRule = { pendingRemoval = PendingRemovalRequest.PortForward(it) },
                        )
                        AppSection.SETTINGS -> SettingsRoute(
                            viewModel = viewModel,
                            vaultStatus = vaultStatus,
                            appLockConfiguration = appLockConfiguration,
                            hosts = hosts,
                            keys = keys,
                            authentications = authentications,
                            snippets = snippets,
                            selectedAppLanguage = selectedAppLanguage,
                            onSetAppLanguage = onSetAppLanguage,
                            onRequestNotificationPermission = onRequestNotificationPermission,
                            onOpenSession = { activeSessionId = it },
                            onOpenHostEditor = { profile -> openHostEditor(prefill = profile) },
                            onRemoveSnippet = { pendingRemoval = PendingRemovalRequest.Snippet(it) },
                        )
                    }
                }
            }
        }
    }

    backgroundPrompt?.let { prompt ->
        SessionPromptDialog(
            prompt = prompt,
            onRespond = { values -> viewModel.respondToSessionPrompt(prompt, values) },
        )
    }

    // Clearing the last record closes the sheet with the top bar action.
    if (showTransfers && (scpTransfers.isNotEmpty() || remoteOperations.isNotEmpty())) {
        FileTransfersSheet(
            transfers = scpTransfers,
            operations = remoteOperations,
            onCancelOperation = viewModel::cancelRemoteOperation,
            onPause = viewModel::pauseTransfer,
            onResume = viewModel::resumeTransfer,
            onCancel = viewModel::cancelTransfer,
            onRetry = viewModel::retryTransfer,
            onOpenRemoteDirectory = { transfer ->
                showTransfers = false
                viewModel.openRemoteDirectoryFromTransfer(transfer)
            },
            onClearFinished = viewModel::clearFinishedTransfers,
            onDismiss = { showTransfers = false },
            onReconnect = ::reconnectTransfer,
        )
    }

    if (showSshConfigImport) SshConfigImportDialog(authentications, hosts,
        onSave = viewModel::importSshProfiles,
        onDismiss = { showSshConfigImport = false })

    if (showHostEditor && (editingHostId == null || hosts.any { it.id == editingHostId })) {
        val connectionPreferences by viewModel.connectionPreferences.collectAsStateWithLifecycle()
        val id = editingHostId
        val initialPreset = produceState<HostShortcutPreset?>(null, id) {
            value = id?.let { viewModel.hostPresetForEditor(it) } ?: HostShortcutPreset.GLOBAL
        }.value
        if (initialPreset != null) HostEditorDialog(
            initialPreset = initialPreset,
            hosts = hosts,
            defaults = connectionPreferences,
            initialHost = hosts.firstOrNull { it.id == editingHostId },
            prefill = hostEditorPrefill,
            keys = keys,
            snippets = snippets,
            authentications = authentications,
            onDismiss = {
                showHostEditor = false
                editingHostId = null
                hostEditorPrefill = null
            },
            onSave = viewModel::saveHost,
        )
    }

    pendingRemoval?.let { request ->
        RemovalConfirmationDialog(
            request = request,
            hosts = hosts,
            authentications = authentications,
            onDismiss = { pendingRemoval = null },
            onConfirm = {
                when (request) {
                    is PendingRemovalRequest.Host -> viewModel.removeHost(request.id)
                    is PendingRemovalRequest.Authentication -> viewModel.removeAuthentication(request.id)
                    is PendingRemovalRequest.PortForward -> viewModel.removePortForward(request.id)
                    is PendingRemovalRequest.Snippet -> viewModel.removeSnippet(request.id)
                }
                pendingRemoval = null
            },
        )
    }

    userMessage?.let { UserMessageDialog(it, viewModel::dismissUserMessage) }
}

/** Terminal branch that collects high-frequency terminal & resource flows only while a terminal is visible. */
@Composable
private fun ActiveTerminalContent(
    viewModel: MangoSshViewModel,
    terminalSessions: List<website.sung.mangossh.session.TerminalSessionState>,
    activeSession: website.sung.mangossh.session.TerminalSessionState,
    terminalEmulator: org.connectbot.terminal.TerminalEmulator,
    hosts: List<ConnectionProfile>,
    snippets: List<CommandSnippet>,
    sessionAttention: Map<String, SessionAttention>,
    endedTerminals: List<website.sung.mangossh.session.EndedTerminalRecord>,
    sessionPrompts: List<SessionPrompt>,
    userMessage: UiText?,
    currentSessionId: () -> String?,
    leaveSessionId: String?,
    onChangeActiveSessionId: (String?) -> Unit,
    onChangeLeaveSessionId: (String?) -> Unit,
) {
    val resourceStates by viewModel.resourceStates.collectAsStateWithLifecycle()
    val visits by viewModel.terminalVisits.collectAsStateWithLifecycle()
    val recent = remember(visits.recent, terminalSessions, activeSession.id) {
        visits.alternatives(activeSession.id, terminalSessions)
    }
    val sessionFontSizeOverrides by viewModel.sessionFontSizeOverrides.collectAsStateWithLifecycle()
    val terminalAppearance by viewModel.terminalAppearance.collectAsStateWithLifecycle()
    val terminalBehavior by viewModel.terminalBehavior.collectAsStateWithLifecycle()
    val terminalShortcutConfig by viewModel.terminalShortcuts.collectAsStateWithLifecycle()
    val presets by viewModel.hostPresets.collectAsStateWithLifecycle()
    val hostPreset = if (QuickConnectIdentity.isTemporary(activeSession.profileId)) null
        else presets[activeSession.profileId] ?: HostShortcutPreset.GLOBAL
    var showDiagnostics by remember(activeSession.id) { mutableStateOf(false) }
    var showWorkspaces by remember(activeSession.id) { mutableStateOf(false) }
    if (showDiagnostics) ConnectionDiagnosticsDialog({ viewModel.diagnostics(activeSession.id) }) { showDiagnostics = false }
    if (showWorkspaces) WorkspaceDialog(
        load = { viewModel.listWorkspaces(activeSession.id) },
        onOpen = { workspace -> viewModel.openWorkspace(activeSession.id, workspace)?.let(onChangeActiveSessionId); showWorkspaces = false },
        onDismiss = { showWorkspaces = false },
    )
    var showReconnect by rememberTerminalReconnectRequest(activeSession.id, activeSession.phase)
    val endedTerminal = endedTerminals.firstOrNull { it.session.id == activeSession.id }
    if (showReconnect && userMessage == null) {
        val temporary = QuickConnectIdentity.isTemporary(activeSession.profileId)
        val showTsnet = temporary || when (endedTerminal?.messageKind) {
            SessionEndMessageKind.TSNET_APPROVAL_PENDING, SessionEndMessageKind.TSNET_START_TIMEOUT,
            SessionEndMessageKind.TSNET_ENROLLMENT_REQUIRED -> true
            else -> false
        }
        TerminalReconnectDialog(
            hasWorkspace = endedTerminal?.workspace != null,
            hasStartupSnippet = hosts.firstOrNull { it.id == activeSession.profileId }?.startupSnippetId
                ?.let { id -> snippets.any { it.id == id } } == true,
            terminalColors = terminalAppearance.colorScheme,
            temporary = temporary,
            onOpenTsnet = if (showTsnet) ({
                showReconnect = false
                onChangeActiveSessionId(null)
                onChangeLeaveSessionId(null)
                viewModel.openTsnetRecovery()
            }) else null,
            failure = endedTerminal?.let { resolveSessionEndMessage(it) },
            onConfirm = { allowStartupSnippet ->
                viewModel.reconnectEnded(activeSession.id, allowStartupSnippet)?.let(onChangeActiveSessionId)
                showReconnect = false
            },
            onDismiss = { showReconnect = false },
        )
    }
    val activePrompt = sessionPrompts.firstOrNull { it.sessionId == activeSession.id }
    val visiblePrompt = activePrompt ?: sessionPrompts.firstOrNull { it.sessionId != activeSession.id }
    val configuration = LocalConfiguration.current
    val hardwareKeyboardAttached = remember(configuration.keyboard, configuration.hardKeyboardHidden) {
        configuration.hasHardwareKeyboardAttached()
    }
    // Check the live navigation state even before Compose has disposed the previous screen.
    val inputGeneration: () -> Long? = {
        if (currentSessionId() == activeSession.id) {
            viewModel.terminalPasteGeneration(activeSession.id, terminalEmulator)
        } else null
    }
    val backSendsEscape = hardwareKeyboardAttached && activeSession.phase == TerminalSessionPhase.OPEN
    BackHandler(enabled = visiblePrompt == null) {
        if (backSendsEscape) {
            val generation = inputGeneration()
            if (generation != null) {
                terminalEmulator.enqueueKeyBatch(
                    canSend = { inputGeneration() == generation },
                ) { it.dispatchKey(0, VTermKey.ESCAPE) }
            }
        } else {
            if (activeSession.phase == TerminalSessionPhase.CLOSED) onChangeActiveSessionId(null) else onChangeLeaveSessionId(activeSession.id)
        }
    }
    androidx.compose.runtime.key(activeSession.id) {
        TerminalSessionScreen(
            session = activeSession,
            snippets = snippets,
            recentSessions = recent,
            onSwitchSession = { id ->
                // Recheck immediately: a session can end while the picker is open.
                if (viewModel.sessions.value.any { it.id == id && it.canSwitchToTerminal() } &&
                    viewModel.terminalEmulator(id) != null
                ) {
                    onChangeLeaveSessionId(null)
                    onChangeActiveSessionId(id)
                }
            },
            expandedRows = activeSession.id in visits.expanded,
            onExpandedRowsChange = { viewModel.expandTerminalRows(activeSession.id, it) },
            attention = sessionAttention[activeSession.id] ?: SessionAttention.NONE,
            terminalEmulator = terminalEmulator,
            appearance = terminalAppearance,
            behavior = terminalBehavior,
            shortcutConfig = terminalShortcutConfig,
            hostPreset = hostPreset,
            sessionPreset = visits.presetOverrides[activeSession.id],
            onSessionPresetChange = { viewModel.setSessionPreset(activeSession.id, it) },
            clipboardCopies = viewModel.terminalClipboardCopies,
            pasteGeneration = inputGeneration,
            resourceState = resourceStates[activeSession.id] ?: website.sung.mangossh.session.ServerResourceState(),
            onRequestResources = { viewModel.requestServerResources(activeSession.id) },
            onResourceMonitoringChange = { viewModel.setServerResourceMonitoring(activeSession.id, it) },
            onOpenFileBrowser = { viewModel.openRemoteBrowser(activeSession.id) },
            onRequestLeave = {
                if (activeSession.phase == TerminalSessionPhase.CLOSED) onChangeActiveSessionId(null) else onChangeLeaveSessionId(activeSession.id)
            },
            onReconnect = { showReconnect = true },
            onWorkspaces = { showWorkspaces = true },
            onDiagnostics = { showDiagnostics = true },
            sessionFontSizeSp = sessionFontSizeOverrides[activeSession.id],
            onSessionFontSizeChange = { fontSizeSp ->
                viewModel.setSessionTerminalFontSize(activeSession.id, fontSizeSp)
            },
            hardwareKeyboardAttached = hardwareKeyboardAttached,
        )
    }
    visiblePrompt?.let { prompt ->
        SessionPromptDialog(
            prompt = prompt,
            onRespond = { values -> viewModel.respondToSessionPrompt(prompt, values) },
        )
    }
    if (leaveSessionId == activeSession.id) {
        AlertDialog(
            onDismissRequest = { onChangeLeaveSessionId(null) },
            title = { Text(stringResource(R.string.session_leave_title)) },
            text = { Text(stringResource(R.string.session_leave_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.disconnect(activeSession.id)
                        onChangeActiveSessionId(null)
                        onChangeLeaveSessionId(null)
                    },
                ) {
                    Text(stringResource(R.string.session_leave_disconnect))
                }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            onChangeActiveSessionId(null)
                            onChangeLeaveSessionId(null)
                        },
                    ) {
                        Text(stringResource(R.string.session_leave_background))
                    }
                    TextButton(onClick = { onChangeLeaveSessionId(null) }) {
                        Text(stringResource(R.string.session_leave_cancel))
                    }
                }
            },
        )
    }
    userMessage?.let { UserMessageDialog(it, viewModel::dismissUserMessage) }
}

/** Collects port-forward state flows only while the Forwards tab is active. */
@Composable
private fun PortForwardsRoute(
    viewModel: MangoSshViewModel,
    hosts: List<ConnectionProfile>,
    sessions: List<website.sung.mangossh.session.TerminalSessionState>,
    onRemoveRule: (String) -> Unit,
) {
    val portForwardRules by viewModel.portForwardRules.collectAsStateWithLifecycle()
    val activePortForwards by viewModel.activePortForwards.collectAsStateWithLifecycle()
    PortForwardsScreen(
        hosts = hosts,
        rules = portForwardRules,
        activeForwards = activePortForwards,
        sessions = sessions,
        onSaveRule = viewModel::savePortForward,
        onSaveAndRestart = viewModel::saveAndRestartPortForward,
        onCopyAddress = viewModel::copyForwardAddress,
        onRemoveRule = onRemoveRule,
        onStartRule = viewModel::startPortForward,
        onStartOnNewConnection = viewModel::startPortForwardOnNewConnection,
        onStopRule = viewModel::stopPortForward,
        onRefreshActivity = viewModel::refreshPortForwardActivity,
    )
}

/** Collects Settings state flows inside the Settings route and memoizes its callback bundles. */
@Composable
private fun SettingsRoute(
    viewModel: MangoSshViewModel,
    vaultStatus: VaultStatus,
    appLockConfiguration: website.sung.mangossh.security.AppLockConfiguration,
    hosts: List<ConnectionProfile>,
    keys: List<SshKeySummary>,
    authentications: List<website.sung.mangossh.data.vault.AuthenticationSummary>,
    snippets: List<CommandSnippet>,
    selectedAppLanguage: AppLanguage,
    onSetAppLanguage: (AppLanguage) -> Unit,
    onRequestNotificationPermission: ((() -> Unit) -> Unit)?,
    onOpenSession: (String?) -> Unit,
    onOpenHostEditor: (ConnectionProfile) -> Unit,
    onRemoveSnippet: (String) -> Unit,
) {
    val appLockBusy by viewModel.appLockBusy.collectAsStateWithLifecycle()
    val embeddedTsnetStatus by viewModel.embeddedTsnetStatus.collectAsStateWithLifecycle()
    val embeddedTsnetNetwork by viewModel.embeddedTsnetNetwork.collectAsStateWithLifecycle()
    val embeddedTsnetNodeName by viewModel.embeddedTsnetNodeName.collectAsStateWithLifecycle()
    val embeddedTsnetControlUrl by viewModel.embeddedTsnetControlUrl.collectAsStateWithLifecycle()
    val terminalAppearance by viewModel.terminalAppearance.collectAsStateWithLifecycle()
    val terminalBehavior by viewModel.terminalBehavior.collectAsStateWithLifecycle()
    val terminalShortcutConfig by viewModel.terminalShortcuts.collectAsStateWithLifecycle()
    val appThemePreferences by viewModel.appTheme.collectAsStateWithLifecycle()
    val connectionPreferences by viewModel.connectionPreferences.collectAsStateWithLifecycle()
    val streamingCacheLimitMebibytes by viewModel.streamingCacheLimitMebibytes.collectAsStateWithLifecycle()
    val streamingCacheUsage by viewModel.streamingCacheUsage.collectAsStateWithLifecycle()
    val webDavSummary by viewModel.webDavSummary.collectAsStateWithLifecycle()
    val blockScreenshots by viewModel.blockScreenshots.collectAsStateWithLifecycle()
    val backupOperation by viewModel.backupOperation.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()

    val currentOnRequestNotificationPermission by androidx.compose.runtime.rememberUpdatedState(onRequestNotificationPermission)
    val currentOnOpenSession by androidx.compose.runtime.rememberUpdatedState(onOpenSession)
    val currentOnOpenHostEditor by androidx.compose.runtime.rememberUpdatedState(onOpenHostEditor)
    val currentOnRemoveSnippet by androidx.compose.runtime.rememberUpdatedState(onRemoveSnippet)
    val stableRemoveSnippet = remember { { id: String -> currentOnRemoveSnippet(id) } }
    val tsnetDeviceActions = remember(viewModel) {
        TsnetDeviceActions(
            onConnectSavedHost = { host ->
                val connect = { currentOnOpenSession(viewModel.connect(host)) }
                currentOnRequestNotificationPermission?.invoke(connect) ?: connect()
            },
            onQuickConnect = { profile ->
                val connect = { currentOnOpenSession(viewModel.quickConnectTsnetDevice(profile)) }
                currentOnRequestNotificationPermission?.invoke(connect) ?: connect()
            },
            onSaveAsHost = { profile -> currentOnOpenHostEditor(profile) },
        )
    }
    val settingsCallbacks = rememberSettingsCallbacks(
        viewModel = viewModel,
        onSetAppLanguage = onSetAppLanguage,
        onRemoveSnippet = stableRemoveSnippet,
        tsnetDeviceActions = tsnetDeviceActions,
    )
    SettingsScreen(
        viewModel = viewModel,
        state = SettingsScreenState(
            vaultStatus = vaultStatus,
            appearance = AppearanceSettingsState(
                language = selectedAppLanguage,
                themePreferences = appThemePreferences,
                dynamicColorSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
            ),
            terminal = TerminalSettingsState(appearance = terminalAppearance, behavior = terminalBehavior),
            shortcuts = ShortcutSettingsState(config = terminalShortcutConfig, behavior = terminalBehavior),
            connection = ConnectionSettingsState(
                preferences = connectionPreferences,
                streamingCacheLimitMebibytes = streamingCacheLimitMebibytes,
                streamingCacheUsage = streamingCacheUsage,
            ),
            security = SecuritySettingsState(lock = appLockConfiguration, lockBusy = appLockBusy, blockScreenshots = blockScreenshots),
            backup = BackupSettingsState(vaultStatus = vaultStatus, webDavSummary = webDavSummary, operation = backupOperation),
            snippets = SnippetSettingsState(snippets = snippets),
            tsnet = TsnetSettingsState(
                status = embeddedTsnetStatus,
                controlUrl = embeddedTsnetControlUrl,
                nodeName = embeddedTsnetNodeName,
                network = embeddedTsnetNetwork,
                hosts = hosts,
                keys = keys,
                authentications = authentications,
            ),
            update = updateState,
            about = AboutSettingsState(
                versionName = viewModel.installedVersionName,
                versionCode = viewModel.installedVersionCode,
                buildRevision = viewModel.buildRevision,
                distribution = viewModel.buildDistribution,
            ),
        ),
        callbacks = settingsCallbacks,
    )
}

/**
 * A remote exit can remove the terminal editor before its focus-scoped cleanup can hide the IME.
 * Use the surviving Compose host view after navigating to the host list instead.
 * Initial host-list composition and terminal-to-terminal switches are not exits to this
 * destination and must not hide a newly requested keyboard.
 */
@Composable
internal fun HideTerminalImeOnHostListReturn(terminalVisible: Boolean, hostListVisible: Boolean) {
    val view = LocalView.current
    val wasTerminalVisible = remember(view) { mutableStateOf(false) }
    SideEffect {
        if (wasTerminalVisible.value && hostListVisible) {
            SoftwareKeyboardControllerCompat(view).hide()
        }
        wasTerminalVisible.value = terminalVisible
    }
}

/**
 * The app-wide message dialog. Every full-screen branch of [MangoSshApp] that
 * returns early renders it too, so a failure is shown where it happens instead
 * of waiting behind the terminal or browser until the user leaves it.
 */
@Composable
internal fun UserMessageDialog(message: UiText, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("MangoSSH") },
        text = { Text(message.asString()) },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_ok)) }
        },
    )
}

@Composable
private fun MangoNavigationBar(
    selectedSection: AppSection,
    onSelectSection: (AppSection) -> Unit,
    showUpdateBadge: Boolean,
) {
    val updateBadgeDescription = distributionUpdateBadgeDescription()
    NavigationBar {
        AppSection.entries.forEach { section ->
            NavigationBarItem(
                selected = section == selectedSection,
                onClick = { onSelectSection(section) },
                icon = {
                    val badged = showUpdateBadge && section == AppSection.SETTINGS
                    BadgedBox(
                        badge = {
                            if (badged) {
                                Badge(modifier = Modifier.semantics { contentDescription = updateBadgeDescription })
                            }
                        },
                    ) {
                        Icon(
                            imageVector = section.icon(),
                            contentDescription = section.label(),
                        )
                    }
                },
                label = { Text(section.label()) },
            )
        }
    }
}

/** Route changes preserve the established Tailnet authentication semantics. */
internal fun authenticationAfterRouteSelection(
    route: ConnectionRoute,
    current: AuthenticationMethod,
): AuthenticationMethod = when {
    route == ConnectionRoute.TAILNET || route == ConnectionRoute.TSNET ->
        AuthenticationMethod.TAILSCALE_SSH
    current == AuthenticationMethod.TAILSCALE_SSH ->
        AuthenticationMethod.AUTOMATIC
    else -> current
}

private fun AppSection.icon(): ImageVector = when (this) {
    AppSection.HOSTS -> Icons.Outlined.Dns
    AppSection.KEYS -> Icons.Outlined.Key
    AppSection.FORWARDS -> Icons.Outlined.SwapHoriz
    AppSection.SETTINGS -> Icons.Outlined.Settings
}

@Composable
private fun sectionSubtitle(section: AppSection): String = when (section) {
    AppSection.HOSTS -> stringResource(R.string.ui_connection_workspace)
    AppSection.KEYS -> stringResource(R.string.ui_shared_keys_and_agent)
    AppSection.FORWARDS -> stringResource(R.string.ui_ssh_port_forwarding)
    AppSection.SETTINGS -> stringResource(R.string.ui_app_lock_sync_and_tailnet)
}

@Composable
private fun VaultStatus.summary(): String = when (this) {
    VaultStatus.Loading -> stringResource(R.string.ui_secure_vault_opening)
    VaultStatus.Ready -> stringResource(R.string.ui_secure_vault_encrypted_by_android_keystore)
    is VaultStatus.Failed -> stringResource(R.string.ui_secure_vault_unavailable)
}

@Composable
internal fun VaultStatus.description(): String = when (this) {
    VaultStatus.Loading -> stringResource(R.string.ui_opening_the_local_encrypted_vault_server_fingerprints_are_still_verified)
    VaultStatus.Ready -> stringResource(R.string.ui_local_configuration_is_encrypted_with_android_keystore_and_aes_gcm_serve)
    is VaultStatus.Failed -> failureMessage()
}

@Composable
internal fun VaultStatus.Failed.failureMessage(): String = stringResource(
    when (reason) {
        VaultFailureReason.OPEN -> R.string.message_vault_open_failed
        VaultFailureReason.WRITE -> R.string.message_vault_save_failed
    },
)

@Composable
private fun AppSection.label(): String = stringResource(
    when (this) {
        AppSection.HOSTS -> R.string.nav_hosts
        AppSection.KEYS -> R.string.nav_keys
        AppSection.FORWARDS -> R.string.nav_forwards
        AppSection.SETTINGS -> R.string.nav_settings
    },
)

@Composable
internal fun ConnectionRoute.label(): String = stringResource(
    when (this) {
        ConnectionRoute.DIRECT -> R.string.connection_route_direct
        ConnectionRoute.TAILNET -> R.string.connection_route_system_tailscale
        ConnectionRoute.TSNET -> R.string.connection_route_embedded_tailscale
    },
)

@Composable
internal fun AuthenticationMethod.label(): String = stringResource(
    when (this) {
        AuthenticationMethod.AUTOMATIC -> R.string.authentication_automatic
        AuthenticationMethod.TAILSCALE_SSH -> R.string.authentication_tailscale_ssh
    },
)
