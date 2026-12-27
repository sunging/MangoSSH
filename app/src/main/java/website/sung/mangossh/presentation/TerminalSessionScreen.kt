package website.sung.mangossh.presentation

import androidx.compose.ui.res.stringResource

import android.content.ClipData
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.KeyboardHide
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.WebAsset
import androidx.compose.material.icons.outlined.WebAssetOff
import androidx.compose.material.icons.outlined.Workspaces
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import org.connectbot.terminal.Terminal
import org.connectbot.terminal.TerminalSearchState
import org.connectbot.terminal.TerminalEmulator
import website.sung.mangossh.R
import website.sung.mangossh.data.vault.CommandSnippet
import website.sung.mangossh.session.TerminalClipboardCopy
import website.sung.mangossh.session.TerminalSessionPhase
import website.sung.mangossh.session.TerminalSessionState
import website.sung.mangossh.session.ServerResourceState
import website.sung.mangossh.domain.HostShortcutPreset
import website.sung.mangossh.domain.TerminalAppearance
import website.sung.mangossh.domain.TerminalBehavior
import website.sung.mangossh.domain.TerminalFont
import website.sung.mangossh.domain.TerminalLocalAction
import website.sung.mangossh.domain.TerminalShortcutAction
import website.sung.mangossh.domain.TerminalShortcutBarVisibility
import website.sung.mangossh.domain.TerminalShortcutConfig
import website.sung.mangossh.domain.TerminalSpecialKey
import website.sung.mangossh.ui.theme.terminalChromeColorScheme

/**
 * Renders an already-running terminal emulator.
 *
 * The emulator belongs to the application session runtime rather than this
 * composable, so leaving this screen keeps the remote session and scrollback
 * intact while foreground-service ownership continues in the background.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun TerminalSessionScreen(
    session: TerminalSessionState,
    terminalEmulator: TerminalEmulator,
    appearance: TerminalAppearance,
    behavior: TerminalBehavior,
    shortcutConfig: TerminalShortcutConfig,
    clipboardCopies: SharedFlow<TerminalClipboardCopy>,
    pasteGeneration: () -> Long?,
    resourceState: ServerResourceState,
    onRequestResources: () -> Unit,
    onResourceMonitoringChange: (Boolean) -> Unit,
    onOpenFileBrowser: () -> Unit,
    onRequestLeave: () -> Unit,
    sessionFontSizeSp: Int?,
    onSessionFontSizeChange: (Int) -> Unit,
    onReconnect: () -> Unit = {},
    onWorkspaces: () -> Unit = {},
    onDiagnostics: () -> Unit = {},
    attention: website.sung.mangossh.session.SessionAttention = website.sung.mangossh.session.SessionAttention.NONE,
    recentSessions: List<TerminalSessionState> = emptyList(),
    onSwitchSession: (String) -> Unit = {},
    expandedRows: Boolean = false,
    onExpandedRowsChange: (Boolean) -> Unit = {},
    hardwareKeyboardAttached: Boolean = LocalConfiguration.current.hasHardwareKeyboardAttached(),
    hostPreset: HostShortcutPreset? = null,
    sessionPreset: HostShortcutPreset? = null,
    onSessionPresetChange: ((HostShortcutPreset?) -> Unit)? = null,
    snippets: List<CommandSnippet> = emptyList(),
) {
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    // Configuration/theme contexts can wrap the Activity. Window effects must still reach
    // that host after rotation so resize mode and IME insets stay enabled.
    val activity = LocalActivity.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val screenFocusRequester = remember(session.id) { FocusRequester() }
    val terminalFocusRequester = remember(session.id) { FocusRequester() }
    val terminalModifierState = remember(session.id, terminalEmulator) { TerminalModifierState() }
    val isOpen = session.phase == TerminalSessionPhase.OPEN
    val isImeVisible = WindowInsets.isImeVisible
    val colorScheme = appearance.colorScheme
    val terminalTypeface = remember(appearance.font) {
        ResourcesCompat.getFont(context, appearance.font.fontResourceId()) ?: Typeface.MONOSPACE
    }
    var showSoftKeyboard by remember(session.id) { mutableStateOf(isOpen) }
    var keyboardShowRequest by remember(session.id) { mutableIntStateOf(0) }
    var showResourceReport by remember(session.id) { mutableStateOf(false) }
    // An OSC 8 destination can differ from its label. Freeze the actual target for this terminal only.
    var linkTarget by remember(session.id, terminalEmulator) { mutableStateOf<String?>(null) }

    // Immersive hides both bars. Independent toggles are also available in the text-selection
    // menu, which remains reachable even after the title bar has been hidden.
    var immersive by rememberSaveable(session.id) { mutableStateOf(behavior.startInImmersiveMode) }
    var topBarVisible by rememberSaveable(session.id) { mutableStateOf(true) }
    var shortcutBarVisible by rememberSaveable(session.id) {
        mutableStateOf(behavior.shortcutBarVisibility.initiallyVisible(hardwareKeyboardAttached))
    }
    var lastHardwareKeyboardAttached by rememberSaveable(session.id) {
        mutableStateOf(hardwareKeyboardAttached)
    }
    LaunchedEffect(hardwareKeyboardAttached, behavior.shortcutBarVisibility) {
        if (hardwareKeyboardAttached != lastHardwareKeyboardAttached) {
            lastHardwareKeyboardAttached = hardwareKeyboardAttached
            if (behavior.shortcutBarVisibility == TerminalShortcutBarVisibility.HIDE_WITH_PHYSICAL_KEYBOARD) {
                shortcutBarVisible = !hardwareKeyboardAttached
            }
        }
    }
    LaunchedEffect(session.id, isImeVisible, behavior.shortcutBarVisibility) {
        if (behavior.shortcutBarVisibility == TerminalShortcutBarVisibility.SHOW_WITH_SOFT_KEYBOARD) {
            // A hidden one-shot modifier would still affect the next hardware key or IME commit.
            if (!isImeVisible) terminalModifierState.clearTransients()
            shortcutBarVisible = isImeVisible
        }
    }
    // Never save terminal output or search text to a Bundle. A different emulator has its own frame.
    var search by remember(session.id, terminalEmulator) { mutableStateOf<TerminalSearchState?>(null) }
    var bottomRequest by remember(session.id, terminalEmulator) { mutableIntStateOf(0) }
    var showRecent by remember(session.id) { mutableStateOf(false) }
    val searching = search != null
    val openSearch: () -> Unit = {
        terminalModifierState.clearTransients()
        if (isOpen) showSoftKeyboard = isImeVisible
        search = TerminalSearchState()
    }
    val returnToBottom: () -> Unit = {
        search = null
        bottomRequest++
    }
    BackHandler(enabled = searching) { search = null }
    LaunchedEffect(recentSessions.isEmpty()) {
        if (recentSessions.isEmpty()) showRecent = false
    }
    val preset = sessionPreset ?: hostPreset ?: HostShortcutPreset.GLOBAL
    val sessionShortcuts = remember(shortcutConfig, preset) { preset.applyTo(shortcutConfig) }
    var showPresets by rememberSaveable(session.id) { mutableStateOf(false) }
    var chromeMenuExpanded by remember(session.id) { mutableStateOf(false) }
    // A short window above the opening keyboard hides the title bar and merges shortcut
    // rows until the keyboard starts to close. Fixed layouts also fold in landscape.
    // Auto mode uses actual remaining height in both orientations.
    val density = LocalDensity.current
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val keyboardHeight = with(density) { WindowInsets.imeAnimationTarget.getBottom(density).toDp() }
    val compactForKeyboard = keyboardHeight > 0.dp &&
        LocalWindowInfo.current.containerDpSize.height - keyboardHeight < COMPACT_KEYBOARD_MIN_HEIGHT
    val showTopBar = topBarVisible && !immersive && !compactForKeyboard && !searching
    val showShortcutBar = shortcutBarVisible && !immersive && !searching
    var contentHeightPx by remember { mutableIntStateOf(0) }
    var titleHeightPx by remember { mutableIntStateOf(0) }
    var cellHeightPx by remember(terminalEmulator) { mutableIntStateOf(0) }
    val singleRow = compactTerminalRows(
        autoCompact = shortcutConfig.autoCompact,
        expanded = expandedRows,
        legacyCompact = isLandscape || compactForKeyboard,
        availablePx = contentHeightPx - if (showTopBar) titleHeightPx else 0,
        twoRowBarPx = density.twoRowShortcutHeightPx(),
        cellHeightPx = cellHeightPx,
    )

    // The floating exit-immersive button fades to a low alpha after a few idle seconds so
    // it doesn't linger over live terminal output, but stays tappable at any alpha.
    var immersiveExitFaded by remember(session.id) { mutableStateOf(false) }
    LaunchedEffect(immersive) {
        immersiveExitFaded = false
        if (immersive) {
            delay(IMMERSIVE_EXIT_FADE_DELAY_MS)
            immersiveExitFaded = true
        }
    }

    val currentPasteGeneration by rememberUpdatedState(pasteGeneration)
    val pasteTarget = remember(session.id, terminalEmulator, isOpen) {
        TerminalPasteTarget(isOpen) { currentPasteGeneration() }
    }
    DisposableEffect(pasteTarget) {
        onDispose(pasteTarget::invalidate)
    }
    var pendingPaste by remember(pasteTarget) { mutableStateOf<PendingTerminalPaste?>(null) }
    var blockedPasteGeneration by remember(pasteTarget) { mutableStateOf<Long?>(null) }
    var snippetGeneration by remember(pasteTarget) { mutableStateOf<Long?>(null) }
    var readingClipboard by remember(pasteTarget) { mutableStateOf(false) }
    val openSnippets: () -> Unit = {
        if (!readingClipboard && pendingPaste == null && blockedPasteGeneration == null) {
            snippetGeneration = pasteTarget.currentGeneration()
        }
    }
    val pasteFromClipboard: () -> Unit = paste@{
        val generation = pasteTarget.currentGeneration() ?: return@paste
        if (pendingPaste?.generation != generation) pendingPaste = null
        if (blockedPasteGeneration != generation) blockedPasteGeneration = null
        if (readingClipboard || pendingPaste != null || blockedPasteGeneration != null || snippetGeneration != null) return@paste
        val confirmationMode = behavior.pasteConfirmationMode
        readingClipboard = true
        scope.launch {
            try {
                // An explicit terminal paste accepts clipboard text. Reading a URI could
                // fetch unrelated content from another app and block the UI.
                val clip = clipboard.getClipEntry()?.clipData
                val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                if (text.isNullOrEmpty() || !pasteTarget.isCurrent(generation)) return@launch
                val snapshot = TerminalPasteSnapshot.fromText(text)
                when {
                    snapshot == null -> blockedPasteGeneration = generation
                    snapshot.requiresConfirmation(confirmationMode) -> {
                        pendingPaste = PendingTerminalPaste(generation, snapshot)
                    }
                    else -> terminalEmulator.pasteText(snapshot.text) { pasteTarget.isCurrent(generation) }
                }
            } finally {
                readingClipboard = false
            }
        }
    }
    // The ViewModel clears the override on disconnect. Send the resolved size to termlib
    // explicitly, since a null override leaves its last committed pinch size in place.
    val effectiveFontSizeSp = sessionFontSizeSp ?: appearance.fontSizeSp
    // Repeated key and wheel events can arrive before the host echoes the new size.
    var latestFontSizeSp by remember(session.id, effectiveFontSizeSp) {
        mutableIntStateOf(effectiveFontSizeSp)
    }
    fun commitZoom(next: Int) {
        if (next != latestFontSizeSp) {
            latestFontSizeSp = next
            onSessionFontSizeChange(next)
        }
    }
    val applyZoomSteps by rememberUpdatedState<(Int) -> Unit> { steps ->
        commitZoom(stepSessionFontSize(latestFontSizeSp, steps))
    }
    val wheelZoomAccumulator = remember(session.id) { TerminalWheelZoomAccumulator() }

    val handleHostKey: (KeyEvent) -> Boolean = hostKey@{ event ->
        val nativeEvent = event.nativeKeyEvent
        if (searching) return@hostKey false
        val local = terminalLocalAction(behavior.localShortcuts, nativeEvent.keyCode, nativeEvent.metaState) {
            nativeEvent.getUnicodeChar(0)
        }
        if (local != null) {
            if (event.type == KeyEventType.KeyDown && nativeEvent.repeatCount == 0 && !nativeEvent.isCanceled) {
                when (local) {
                    TerminalLocalAction.SEARCH -> openSearch()
                    TerminalLocalAction.BOTTOM -> returnToBottom()
                    TerminalLocalAction.RECENT -> recentSessions.firstOrNull()?.let { onSwitchSession(it.id) }
                }
            }
            return@hostKey true
        }
        // Zoom inspects physical KeyEvent modifiers only (ignoring shortcut-bar sticky modifiers)
        // and works regardless of session phase. Consuming both KeyDown and KeyUp keeps volume
        // keys from triggering the system volume overlay when enabled.
        val zoomAction = terminalZoomActionForKey(
            event = nativeEvent,
            volumeKeysZoom = behavior.volumeKeysAdjustFontSize,
            rightAltMode = behavior.rightAltMode,
        )
        if (zoomAction != null) {
            if (
                event.type == KeyEventType.KeyDown &&
                (nativeEvent.flags and android.view.KeyEvent.FLAG_CANCELED) == 0
            ) {
                commitZoom(nextSessionFontSize(latestFontSizeSp, appearance.fontSizeSp, zoomAction))
            }
            return@hostKey true
        }
        val handled = isOpen && isTerminalPasteShortcut(
            nativeKeyCode = nativeEvent.keyCode,
            ctrl = event.isCtrlPressed,
            shift = event.isShiftPressed,
            alt = event.isAltPressed,
        )
        if (handled && event.type == KeyEventType.KeyDown && nativeEvent.repeatCount == 0) {
            pasteFromClipboard()
            terminalModifierState.clearTransients()
        }
        handled
    }

    LaunchedEffect(clipboardCopies, session.id) {
        clipboardCopies
            .filter { it.sessionId == session.id }
            .collect { copy ->
                clipboard.setClipEntry(
                    ClipEntry(ClipData.newPlainText("Terminal copy", copy.text)),
                )
            }
    }

    LaunchedEffect(isOpen) {
        showSoftKeyboard = isOpen
        if (!isOpen) terminalModifierState.clearTransients()
    }

    // While the session is not open, Terminal mounts no focus target of its own.
    // Keep focus on the screen root so keyboard and opt-in volume-key zoom still work
    // while connecting or reviewing output after disconnect.
    LaunchedEffect(session.id, isOpen, searching) {
        if (!isOpen && !searching) {
            runCatching { screenFocusRequester.requestFocus() }
        }
    }

    DisposableEffect(terminalModifierState) {
        onDispose(terminalModifierState::clearTransients)
    }

    // Leaving the terminal must release the wake lock even if the preference changes mid-session.
    DisposableEffect(view, behavior.keepScreenOn) {
        view.keepScreenOn = behavior.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }

    // Immersive mode hides the system status/navigation bars themselves, on top of this
    // screen's own title and shortcut bars. Bars remain swipe-revealable (transient), and
    // are unconditionally restored on dispose so leaving this screen never leaves the rest
    // of the app with hidden system bars.
    DisposableEffect(activity, view, immersive) {
        val controller = activity?.window?.let { WindowInsetsControllerCompat(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (immersive) {
            controller?.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }

    // The window's default soft-input mode resolves to pan: the system shifts the whole
    // window to keep the focused view above the keyboard. This screen already pads itself
    // for the IME, so a pan on top of that misplaces the chrome once the system bars
    // change under an open keyboard (leaving immersive mode, rotating). Resize mode stops
    // the pan; with edge-to-edge it only dispatches insets. Restored for the other screens,
    // which still rely on the pan to keep their text fields visible.
    DisposableEffect(activity, isOpen) {
        val window = activity?.window
        val previousMode = window?.attributes?.softInputMode
        if (window != null && previousMode != null) {
            // A newly focused, unspecified window may hide the previous IME during rotation.
            // Let the terminal editor own visibility while respecting an explicit window policy.
            val mode = if (isOpen && (previousMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE) ==
                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
            ) previousMode or WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED else previousMode
            @Suppress("DEPRECATION")
            window.setSoftInputMode(
                (mode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()) or
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
            )
        }
        onDispose {
            if (window != null && previousMode != null) window.setSoftInputMode(previousMode)
        }
    }

    // Let immersive mode draw all the way under the display cutout too; restore whatever
    // cutout mode this window had before immersive mode changed it.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        DisposableEffect(activity, immersive) {
            val window = activity?.window
            val previousCutoutMode = window?.attributes?.layoutInDisplayCutoutMode
            if (window != null && immersive) {
                window.attributes = window.attributes.apply {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            onDispose {
                if (window != null && previousCutoutMode != null) {
                    window.attributes = window.attributes.apply {
                        layoutInDisplayCutoutMode = previousCutoutMode
                    }
                }
            }
        }
    }

    LaunchedEffect(terminalEmulator, colorScheme) {
        terminalEmulator.applyColorScheme(
            ansiColors = colorScheme.ansiColors.toIntArray(),
            defaultForeground = colorScheme.defaultForegroundArgb,
            defaultBackground = colorScheme.defaultBackgroundArgb,
        )
    }

    LaunchedEffect(keyboardShowRequest, isOpen) {
        if (keyboardShowRequest == 0 || !isOpen) return@LaunchedEffect

        // The terminal library only calls its forceful ImeInputView.showIme() when this
        // flag changes. Keep the false state through a composition before raising it again.
        showSoftKeyboard = false
        delay(IME_REOPEN_RESET_DELAY_MS)
        showSoftKeyboard = true
    }

    // The whole session screen follows the terminal palette so the bars framing
    // emulator output never fall back to the device light/dark theme.
    MaterialTheme(colorScheme = remember(colorScheme) { terminalChromeColorScheme(colorScheme) }) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("terminal_session_screen")
                    // ime and navigationBars overlap at the bottom of the window; padding
                    // for both separately would double-count that overlap whenever the
                    // keyboard is open. union() takes the larger of the two instead.
                    .windowInsetsPadding(
                        WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom),
                    )
                    // The title bar below draws into the status bar itself and consumes this
                    // inset when shown. Hidden (by the user, or by immersive mode already
                    // zeroing the inset), the terminal needs it back so its first row isn't
                    // drawn under the status bar / notch.
                    .let { base ->
                        if (showTopBar) {
                            base
                        } else {
                            base.windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top))
                        }
                    }
                    .onSizeChanged { contentHeightPx = it.height }
                    .onPreviewKeyEvent { event ->
                        if (!searching || event.key != Key.Escape) return@onPreviewKeyEvent false
                        if (event.type == KeyEventType.KeyDown) search = null
                        true
                    }
                    // Catch an Esc that bubbled up unconsumed because focus was on the top bar
                    // or the shortcut chips rather than the terminal, before the platform can
                    // turn it into Back/Menu/Home. Down dispatches the key; both edges are
                    // consumed so no fallback is synthesized.
                    .onKeyEvent { event ->
                        if (consumesUnhandledEscape(event.nativeKeyEvent.keyCode, isOpen && !searching)) {
                            if (event.type == KeyEventType.KeyDown) {
                                dispatchTerminalShortcut(
                                    action = TerminalShortcutAction.SpecialKey(TerminalSpecialKey.ESCAPE),
                                    modifierState = terminalModifierState,
                                    terminalEmulator = terminalEmulator,
                                    behavior = behavior,
                                    target = pasteTarget,
                                    onPaste = pasteFromClipboard,
                                )
                            }
                            true
                        } else handleHostKey(event)
                    }
                    .focusRequester(screenFocusRequester)
                    .focusable(),
            ) {
                search?.let { active ->
                    TerminalFindBar(search = active, onBottom = returnToBottom, onClose = { search = null })
                }
                if (showTopBar) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onSizeChanged { titleHeightPx = it.height }
                            .testTag("terminal_title_bar")
                            // The background is drawn outside the inset padding so it extends
                            // into the status bar, making the bar read as one continuous
                            // surface instead of a blank strip sitting above a separate one.
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .windowInsetsPadding(
                                WindowInsets.statusBars.union(WindowInsets.displayCutout)
                                    .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                            )
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(start = 4.dp)) {
                            Text(
                                text = "${session.title} · ${session.endpoint} · ${session.phase.label()}",
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            // Says why things may stall (no network, Mosh SSH features
                            // offline) instead of leaving a silent disconnect to guess at.
                            attention.label()?.let { text ->
                                Text(
                                    text = text,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        IconButton(
                            modifier = Modifier.size(40.dp),
                            onClick = onRequestLeave,
                        ) {
                            Icon(
                                Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = stringResource(R.string.ui_back_to_hosts),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            modifier = Modifier.size(40.dp),
                            onClick = onOpenFileBrowser,
                            enabled = isOpen,
                        ) {
                            Icon(
                                Icons.Outlined.FolderOpen,
                                contentDescription = stringResource(R.string.ui_remote_files),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            modifier = Modifier.size(40.dp),
                            onClick = {
                                showResourceReport = true
                            },
                            enabled = isOpen,
                        ) {
                            Icon(
                                Icons.Outlined.Storage,
                                contentDescription = stringResource(R.string.ui_server_resources),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        // Keep long-press for users who already know it. The adjacent menu also
                        // exposes search, session switching and layout choices with a single tap.
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .testTag("terminal_immersive_toggle")
                                .clip(CircleShape)
                                .combinedClickable(
                                    onClick = { immersive = !immersive },
                                    onLongClick = { chromeMenuExpanded = true },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (immersive) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen,
                                contentDescription = stringResource(
                                    if (immersive) R.string.terminal_exit_immersive_mode else R.string.terminal_enter_immersive_mode,
                                ),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Box {
                            IconButton(
                                onClick = { chromeMenuExpanded = true },
                                modifier = Modifier.size(40.dp).testTag("terminal_actions"),
                            ) {
                                Icon(Icons.Outlined.MoreVert, stringResource(R.string.terminal_actions), Modifier.size(20.dp))
                            }
                            TerminalChromeMenu(
                                expanded = chromeMenuExpanded,
                                availableHeightPx = contentHeightPx - titleHeightPx,
                                onDismissRequest = { chromeMenuExpanded = false },
                            ) {
                                if (isOpen) {
                                    TerminalSnippetMenuItem("terminal_menu") {
                                        chromeMenuExpanded = false
                                        openSnippets()
                                    }
                                    DropdownMenuItem(
                                        modifier = Modifier.testTag("terminal_menu_workspaces"),
                                        text = { Text(stringResource(R.string.host_policy_workspace)) },
                                        leadingIcon = { Icon(Icons.Outlined.Workspaces, contentDescription = null) },
                                        onClick = { chromeMenuExpanded = false; onWorkspaces() },
                                    )
                                }
                                DropdownMenuItem(
                                    modifier = Modifier.testTag("terminal_menu_diagnostics"),
                                    text = { Text(stringResource(R.string.connection_diagnostics)) },
                                    leadingIcon = { Icon(Icons.Outlined.MonitorHeart, contentDescription = null) },
                                    onClick = { chromeMenuExpanded = false; onDiagnostics() },
                                )
                                if (session.phase == TerminalSessionPhase.CLOSED) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.terminal_reconnect)) },
                                        leadingIcon = { Icon(Icons.Outlined.Refresh, contentDescription = null) },
                                        onClick = { chromeMenuExpanded = false; onReconnect() },
                                    )
                                }
                                HorizontalDivider(
                                    modifier = Modifier.padding(vertical = 4.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                )
                                ChromeVisibilityMenuItems(
                                    titleBarShown = showTopBar,
                                    shortcutBarShown = showShortcutBar,
                                    tagPrefix = "terminal_menu",
                                    onSetTitleBarShown = { shown ->
                                        topBarVisible = shown
                                        chromeMenuExpanded = false
                                    },
                                    onSetShortcutBarShown = { shown ->
                                        shortcutBarVisible = shown
                                        chromeMenuExpanded = false
                                    },
                                )
                                if (onSessionPresetChange != null && session.canSwitchToTerminal()) {
                                    DropdownMenuItem(
                                        modifier = Modifier.testTag("terminal_menu_shortcut_preset"),
                                        text = { Text(stringResource(R.string.host_shortcut_preset)) },
                                        leadingIcon = { Icon(Icons.Outlined.Keyboard, contentDescription = null) },
                                        onClick = { chromeMenuExpanded = false; showPresets = true },
                                    )
                                }
                                DropdownMenuItem(
                                    modifier = Modifier.testTag("terminal_menu_reset_zoom"),
                                    text = { Text(stringResource(R.string.terminal_reset_zoom)) },
                                    leadingIcon = { Icon(Icons.Outlined.FormatSize, contentDescription = null) },
                                    onClick = {
                                        onSessionFontSizeChange(appearance.fontSizeSp)
                                        chromeMenuExpanded = false
                                    },
                                )
                                TerminalWorkflowMenuItems(
                                    prefix = "terminal_menu",
                                    hasOtherSessions = recentSessions.isNotEmpty(),
                                    autoCompact = shortcutConfig.autoCompact && showShortcutBar,
                                    expanded = expandedRows,
                                    onSearch = openSearch,
                                    onBottom = returnToBottom,
                                    onRecent = { showRecent = true },
                                    onToggleRows = { onExpandedRowsChange(!expandedRows) },
                                    dismiss = { chromeMenuExpanded = false },
                                )
                            }
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        // In landscape a side notch/cutout sits inside the terminal area
                        // itself (there is no title bar there to absorb it); keep text off it.
                        .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                        // Keyed on session.id alone so zoom commits never restart pointer tracking mid-scroll.
                        .pointerInput(session.id) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    if (event.type == PointerEventType.Scroll) {
                                        val ctrlOnly = event.keyboardModifiers.isCtrlPressed &&
                                            !event.keyboardModifiers.isAltPressed &&
                                            !event.keyboardModifiers.isMetaPressed
                                        if (ctrlOnly) {
                                            val deltaY = event.changes.fold(0f) { acc, change -> acc + change.scrollDelta.y }
                                            val steps = wheelZoomAccumulator.consume(deltaY)
                                            if (steps != 0) applyZoomSteps(steps)
                                            event.changes.forEach { it.consume() }
                                        } else {
                                            wheelZoomAccumulator.reset()
                                        }
                                    }
                                }
                            }
                        },
                ) {
                    key(appearance.font, appearance.fontSizeSp) {
                        Terminal(
                            terminalEmulator = terminalEmulator,
                            modifier = Modifier.fillMaxSize().testTag("terminal_surface"),
                            typeface = terminalTypeface,
                            initialFontSize = appearance.fontSizeSp.sp,
                            minFontSize = TERMINAL_SESSION_MIN_FONT_SIZE_SP.sp,
                            maxFontSize = TERMINAL_SESSION_MAX_FONT_SIZE_SP.sp,
                            backgroundColor = Color(colorScheme.defaultBackgroundArgb),
                            // termlib uses this rendering argument for its cursor; text colors
                            // continue to come from the emulator's configured default palette.
                            foregroundColor = Color(colorScheme.cursorArgb),
                            selectionBackgroundColor = Color(colorScheme.selectionBackgroundArgb),
                            selectionForegroundColor = Color(colorScheme.selectionForegroundArgb),
                            keyboardEnabled = isOpen && !searching,
                            searchState = search,
                            scrollToBottomRequest = bottomRequest,
                            onCellHeightChanged = { cellHeightPx = it },
                            showSoftKeyboard = showSoftKeyboard,
                            focusRequester = terminalFocusRequester,
                            modifierManager = terminalModifierState,
                            onTerminalTap = {
                                if (isOpen && !searching && !isImeVisible) {
                                    terminalFocusRequester.requestFocus()
                                    keyboardShowRequest += 1
                                }
                            },
                            onHyperlinkClick = { linkTarget = it },
                            onPasteRequest = pasteFromClipboard.takeUnless { searching },
                            onInterceptKey = handleHostKey,
                            rightAltMode = behavior.rightAltMode.toTermlib(),
                            delKeyMode = behavior.delKeyMode.toTermlib(),
                            ctrlEnterSendsLineFeed = behavior.ctrlEnterSendsLineFeed,
                            maxZoomScale = behavior.maxPinchZoomScale,
                            fontSizeOverride = effectiveFontSizeSp.sp,
                            onFontSizeCommit = { onSessionFontSizeChange(it.value.roundToInt()) },
                            // A reachable way back once the title bar is hidden: this menu
                            // does not depend on any chrome being visible.
                            selectionMenuExtras = { dismiss ->
                                if (isOpen && !searching) {
                                    TerminalSnippetMenuItem("terminal_selection_menu") {
                                        dismiss()
                                        openSnippets()
                                    }
                                }
                                ChromeVisibilityMenuItems(
                                    titleBarShown = showTopBar,
                                    shortcutBarShown = showShortcutBar,
                                    tagPrefix = "terminal_selection_menu",
                                    onSetTitleBarShown = { shown ->
                                        if (shown) immersive = false
                                        topBarVisible = shown
                                        dismiss()
                                    },
                                    onSetShortcutBarShown = { shown ->
                                        if (shown) immersive = false
                                        shortcutBarVisible = shown
                                        dismiss()
                                    },
                                )
                                TerminalWorkflowMenuItems(
                                    prefix = "terminal_selection_menu",
                                    hasOtherSessions = recentSessions.isNotEmpty(),
                                    autoCompact = shortcutConfig.autoCompact && showShortcutBar,
                                    expanded = expandedRows,
                                    onSearch = openSearch,
                                    onBottom = returnToBottom,
                                    onRecent = { showRecent = true },
                                    onToggleRows = { onExpandedRowsChange(!expandedRows) },
                                    dismiss = dismiss,
                                )
                            },
                        )
                    }

                    // Immersive mode hides the button that opened it along with the rest of
                    // the chrome; this is the way back. It fades to a low, still-tappable
                    // alpha after a few seconds so it does not linger over live output.
                    if (immersive) {
                        val exitAlpha by animateFloatAsState(
                            targetValue = if (immersiveExitFaded) IMMERSIVE_EXIT_FADED_ALPHA else 1f,
                            label = "immersiveExitAlpha",
                        )
                        IconButton(
                            onClick = { immersive = false },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .testTag("terminal_immersive_exit")
                                .padding(8.dp)
                                .alpha(exitAlpha)
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f)),
                        ) {
                            Icon(
                                Icons.Outlined.FullscreenExit,
                                contentDescription = stringResource(R.string.terminal_exit_immersive_mode),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                if (showShortcutBar) {
                    key(session.id, terminalEmulator, preset) {
                        TerminalShortcutBar(
                            enabled = isOpen,
                            config = sessionShortcuts,
                            activeModifiers = terminalModifierState.activeModifiers,
                            singleRow = singleRow,
                            onAction = { item ->
                                dispatchTerminalShortcut(item.action, terminalModifierState, terminalEmulator, behavior, pasteTarget, pasteFromClipboard)
                            },
                            onStartRepeat = { item ->
                                val repeatedAction = captureTerminalShortcutRepeat(item.action, terminalModifierState)
                                val dispatch: () -> Unit = {
                                    dispatchTerminalShortcut(repeatedAction, terminalModifierState, terminalEmulator, behavior, pasteTarget, pasteFromClipboard)
                                }
                                dispatch
                            },
                        )
                    }
                }
            }
        }

        if (showPresets && onSessionPresetChange != null && session.canSwitchToTerminal()) {
            SessionPresetDialog(
                host = session.title,
                hostDefault = hostPreset,
                override = sessionPreset,
                onChoose = {
                    showPresets = false
                    terminalModifierState.clearTransients()
                    onSessionPresetChange(it)
                },
                onDismiss = { showPresets = false },
            )
        }
        if (showRecent && recentSessions.isNotEmpty()) {
            RecentTerminalsDialog(
                sessions = recentSessions,
                onSelect = { id ->
                    showRecent = false
                    onSwitchSession(id)
                },
                onDismiss = { showRecent = false },
            )
        }
        linkTarget?.let { target ->
            TerminalHyperlinkDialog(
                target = target,
                onDismiss = { linkTarget = null },
                onCopy = {
                    linkTarget = null
                    scope.launch {
                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, target)))
                    }
                },
            )
        }

        val pending = pendingPaste
        val blocked = blockedPasteGeneration
        val picking = snippetGeneration
        val currentGeneration = if (pending != null || blocked != null || picking != null) pasteTarget.currentGeneration() else null
        SideEffect {
            if (pendingPaste === pending && pending?.generation != currentGeneration) pendingPaste = null
            if (blockedPasteGeneration == blocked && blocked != currentGeneration) blockedPasteGeneration = null
            if (snippetGeneration == picking && picking != currentGeneration) snippetGeneration = null
        }
        if (picking != null && picking == currentGeneration) {
            TerminalSnippetDialog(
                session = session,
                snippets = snippets,
                onDismiss = { snippetGeneration = null },
                onInsert = { snapshot ->
                    if (snippetGeneration == picking) {
                        snippetGeneration = null
                        if (pasteTarget.isCurrent(picking)) {
                            terminalModifierState.clearTransients()
                            terminalEmulator.pasteText(snapshot.text) { pasteTarget.isCurrent(picking) }
                        }
                    }
                },
            )
        }
        pending?.takeIf { it.generation == currentGeneration }?.let { request ->
            TerminalPasteConfirmation(
                session = session,
                snapshot = request.snapshot,
                onDismiss = { pendingPaste = null },
                onConfirm = {
                    if (pendingPaste === request) {
                        pendingPaste = null
                        if (pasteTarget.isCurrent(request.generation)) {
                            terminalEmulator.pasteText(request.snapshot.text) { pasteTarget.isCurrent(request.generation) }
                        }
                    }
                },
            )
        }
        if (blocked != null && blocked == currentGeneration) {
            AlertDialog(
                modifier = Modifier.testTag("terminal_paste_blocked"),
                onDismissRequest = { blockedPasteGeneration = null },
                title = { Text(stringResource(R.string.terminal_paste_blocked_title)) },
                text = { Text(stringResource(R.string.terminal_paste_blocked_message)) },
                confirmButton = {
                    TextButton(onClick = { blockedPasteGeneration = null }) {
                        Text(stringResource(R.string.common_ok))
                    }
                },
            )
        }
        if (showResourceReport) {
            ServerResourceDialog(
                state = resourceState,
                sessionId = session.id,
                connected = isOpen,
                onMonitoringChange = onResourceMonitoringChange,
                onRefresh = onRequestResources,
                onDismiss = { showResourceReport = false },
            )
        }
    }
}

private class PendingTerminalPaste(val generation: Long, val snapshot: TerminalPasteSnapshot)

@Composable
internal fun terminalPasteDestination(session: TerminalSessionState): String {
    val endpoint = session.username?.let { "$it@${session.endpoint}" } ?: session.endpoint
    return stringResource(
        R.string.terminal_paste_target,
        session.protocol.label,
        plainTerminalPreview(endpoint, singleLine = true),
        plainTerminalPreview(session.title, singleLine = true),
    )
}

@Composable
private fun TerminalPasteConfirmation(
    session: TerminalSessionState,
    snapshot: TerminalPasteSnapshot,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val preview = remember(snapshot) { snapshot.preview() }
    AlertDialog(
        modifier = Modifier.testTag("terminal_paste_confirmation"),
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.terminal_paste_confirm_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    terminalPasteDestination(session),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(stringResource(R.string.terminal_paste_size, snapshot.utf8Bytes))
                Text(
                    text = preview,
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(max = 240.dp)
                        .verticalScroll(rememberScrollState())
                        .testTag("terminal_paste_preview"),
                    fontFamily = FontFamily.Monospace,
                )
                if (snapshot.previewWasShortened) Text(stringResource(R.string.terminal_paste_preview_shortened))
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("terminal_paste_submit")) {
                Text(stringResource(R.string.terminal_shortcut_paste))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("terminal_paste_cancel")) {
                Text(stringResource(R.string.terminal_cancel))
            }
        },
    )
}

/**
 * Styled dropdown menu for terminal chrome actions.
 *
 * Mirrors the shape, surface container, border, and elevation of `termlib`'s
 * selection overflow menu so both terminal long-press menus share the same
 * visual appearance under the terminal-derived theme.
 */
@Composable
private fun TerminalChromeMenu(
    expanded: Boolean,
    availableHeightPx: Int,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    // Leave room for the menu's bottom margin above the IME. Otherwise a tall popup
    // can be pinned to the top of the display, underneath the status bar on older phones.
    val maxHeight = with(LocalDensity.current) { availableHeightPx.toDp() - 48.dp }
    DropdownMenu(
        expanded = expanded,
        modifier = Modifier.heightIn(max = maxHeight.coerceAtLeast(48.dp)),
        onDismissRequest = onDismissRequest,
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 6.dp,
        content = content,
    )
}

/**
 * The two bar-visibility toggles shared between the title bar's long-press menu and the
 * terminal's text-selection overflow menu. [tagPrefix] keeps each caller's testTags distinct
 * (`"${tagPrefix}_toggle_title_bar"` / `"${tagPrefix}_toggle_shortcut_bar"`). Labels reflect
 * the bar's current actual visibility, not the underlying preference alone, so a caller in
 * immersive mode still sees an accurate "show" label rather than an inert "hide" one.
 */
@Composable
private fun ColumnScope.ChromeVisibilityMenuItems(
    titleBarShown: Boolean,
    shortcutBarShown: Boolean,
    tagPrefix: String,
    onSetTitleBarShown: (Boolean) -> Unit,
    onSetShortcutBarShown: (Boolean) -> Unit,
) {
    DropdownMenuItem(
        modifier = Modifier.testTag("${tagPrefix}_toggle_title_bar"),
        text = {
            Text(
                stringResource(
                    if (titleBarShown) R.string.terminal_hide_title_bar else R.string.terminal_show_title_bar,
                ),
            )
        },
        leadingIcon = {
            Icon(
                imageVector = if (titleBarShown) Icons.Outlined.WebAssetOff else Icons.Outlined.WebAsset,
                contentDescription = null,
            )
        },
        onClick = { onSetTitleBarShown(!titleBarShown) },
    )
    DropdownMenuItem(
        modifier = Modifier.testTag("${tagPrefix}_toggle_shortcut_bar"),
        text = {
            Text(
                stringResource(
                    if (shortcutBarShown) R.string.terminal_hide_shortcut_bar else R.string.terminal_show_shortcut_bar,
                ),
            )
        },
        leadingIcon = {
            Icon(
                imageVector = if (shortcutBarShown) Icons.Outlined.KeyboardHide else Icons.Outlined.Keyboard,
                contentDescription = null,
            )
        },
        onClick = { onSetShortcutBarShown(!shortcutBarShown) },
    )
}

/** Reports whether a physical QWERTY keyboard is currently attached and exposed. */
internal fun Configuration.hasHardwareKeyboardAttached(): Boolean =
    keyboard == Configuration.KEYBOARD_QWERTY &&
        hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO

/** Maps a bundled appearance option to its packaged Android font resource. */
internal fun TerminalFont.fontResourceId(): Int = when (this) {
    TerminalFont.CASCADIA_MONO_PL -> R.font.cascadia_mono_pl_regular
    TerminalFont.JETBRAINS_MONO_NL -> R.font.jetbrains_mono_nl_regular
    TerminalFont.FIRA_CODE -> R.font.fira_code_regular
}

private const val IME_REOPEN_RESET_DELAY_MS = 50L
private const val IMMERSIVE_EXIT_FADE_DELAY_MS = 3_000L
private const val IMMERSIVE_EXIT_FADED_ALPHA = 0.18f

/** Height left above the keyboard below which the terminal chrome compacts. */
private val COMPACT_KEYBOARD_MIN_HEIGHT = 280.dp

/** Returns the localized, application-owned label for a live session phase. */
@Composable
internal fun TerminalSessionPhase.label(): String = when (this) {
    TerminalSessionPhase.CONNECTING -> stringResource(R.string.ui_connecting_2)
    TerminalSessionPhase.VERIFYING_HOST_KEY -> stringResource(R.string.ui_verifying_fingerprint)
    TerminalSessionPhase.AUTHENTICATING -> stringResource(R.string.ui_authenticating)
    TerminalSessionPhase.OPEN -> stringResource(R.string.ui_connected)
    TerminalSessionPhase.FAILED -> stringResource(R.string.ui_failed)
    TerminalSessionPhase.CLOSED -> stringResource(R.string.ui_closed)
}
