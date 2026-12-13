package website.sung.mangossh.presentation.settings

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import website.sung.mangossh.domain.ConnectionProfile
import website.sung.mangossh.presentation.AppLanguage
import website.sung.mangossh.presentation.MangoSshViewModel
import website.sung.mangossh.presentation.UpdateCardCallbacks

/**
 * Builds every Settings callback bundle from the shared [MangoSshViewModel].
 *
 * Kept in one place so `SettingsScreen` takes a single [SettingsCallbacks]
 * argument instead of the individually-wired callbacks each card used to
 * receive directly from `MangoSshApp`. [onRemoveSnippet] is the one callback
 * that cannot be wired straight to the view model: snippet removal shares
 * `MangoSshApp`'s destructive-confirmation dialog with hosts, keys, and port
 * forwards, so that lambda is still supplied by the caller.
 */
@Composable
internal fun rememberSettingsCallbacks(
    viewModel: MangoSshViewModel,
    onSetAppLanguage: (AppLanguage) -> Unit,
    onRemoveSnippet: (String) -> Unit,
    tsnetDeviceActions: TsnetDeviceActions,
): SettingsCallbacks {
    val context = LocalContext.current
    return remember(viewModel, context, onSetAppLanguage, onRemoveSnippet, tsnetDeviceActions) {
        SettingsCallbacks(
            appearance = AppearanceSettingsCallbacks(
                onSetLanguage = onSetAppLanguage,
                onSetThemeMode = viewModel::setAppThemeMode,
                onSetDynamicColorEnabled = viewModel::setDynamicColorEnabled,
            ),
            terminal = TerminalSettingsCallbacks(
                onSetFont = viewModel::setTerminalFont,
                onSetFontSize = viewModel::setTerminalFontSize,
                onSetTheme = viewModel::setTerminalTheme,
                onSetCustomColors = viewModel::setTerminalCustomColors,
                onResetAppearance = viewModel::resetTerminalAppearance,
                onSetScrollbackLines = viewModel::setTerminalScrollbackLines,
                onSetBoldAsBright = viewModel::setTerminalBoldAsBright,
                onSetAutoDetectUrls = viewModel::setTerminalAutoDetectUrls,
                onSetKeepScreenOn = viewModel::setTerminalKeepScreenOn,
                onSetMaxPinchZoomScale = viewModel::setTerminalMaxPinchZoomScale,
                onSetPasteConfirmationMode = viewModel::setTerminalPasteConfirmationMode,
                onSetStartInImmersiveMode = viewModel::setTerminalStartInImmersiveMode,
            ),
            shortcuts = ShortcutSettingsCallbacks(
                onSaveShortcuts = viewModel::saveTerminalShortcuts,
                onSetRightAltMode = viewModel::setTerminalRightAltMode,
                onSetDelKeyMode = viewModel::setTerminalDelKeyMode,
                onSetCtrlEnterSendsLineFeed = viewModel::setTerminalCtrlEnterSendsLineFeed,
                onSetShortcutBarVisibility = viewModel::setTerminalShortcutBarVisibility,
                onSetLocalShortcut = viewModel::setTerminalLocalShortcut,
                onSetVolumeKeysAdjustFontSize = viewModel::setTerminalVolumeKeysAdjustFontSize,
            ),
            connection = ConnectionSettingsCallbacks(
                onSetKeepaliveSeconds = viewModel::setConnectionKeepaliveSeconds,
                onSetBackgroundKeepaliveMultiplier = viewModel::setConnectionBackgroundKeepaliveMultiplier,
                onSetConnectTimeoutSeconds = viewModel::setConnectionTimeoutSeconds,
                onSetSshTerminalType = viewModel::setSshTerminalType,
                onSetStreamingCacheLimitMebibytes = viewModel::setStreamingCacheLimitMebibytes,
            ),
            security = SecuritySettingsCallbacks(
                onConfigurePin = viewModel::configureAppPin,
                onClearAppLock = viewModel::clearAppLock,
                onSetBiometricEnabled = viewModel::setBiometricUnlockEnabled,
                onLockNow = viewModel::lockForBackground,
                onSetAutoLockDelay = viewModel::setAutoLockDelay,
                onSetReauthentication = viewModel::setReauthentication,
                onClearEditorDrafts = viewModel::clearEditorDrafts,
                onSetBlockScreenshots = viewModel::setBlockScreenshots,
            ),
            backup = BackupSettingsCallbacks(
                onSaveWebDav = viewModel::saveWebDavConfig,
                onClearWebDav = viewModel::clearWebDavConfig,
                onPrepareExport = viewModel.backupCoordinator::prepareExport,
                onCommit = viewModel.backupCoordinator::commit,
                onCancel = viewModel.backupCoordinator::cancel,
                onConfirmUpload = viewModel.backupCoordinator::confirmUpload,
                onHistory = viewModel.backupCoordinator::listHistory,
                onRestore = viewModel.backupCoordinator::restore,
                onForget = viewModel.backupCoordinator::forget,
                onRefresh = viewModel.backupCoordinator::refreshPasswords,
                onWriteExport = viewModel.backupCoordinator::writeExport,
                onImport = viewModel.backupCoordinator::importFile,
                onUpload = viewModel.backupCoordinator::upload,
                onDownloadAndImport = viewModel.backupCoordinator::download,
            ),
            snippets = SnippetSettingsCallbacks(
                onSaveSnippet = viewModel::saveSnippet,
                onRemoveSnippet = onRemoveSnippet,
            ),
            tsnet = TsnetSettingsCallbacks(
                onBeginBrowserEnrollment = viewModel::beginEmbeddedTsnetBrowserEnrollment,
                onBeginAuthKeyEnrollment = viewModel::beginEmbeddedTsnetAuthKeyEnrollment,
                onLogout = viewModel::logoutEmbeddedTsnet,
                onBrowsingChanged = viewModel::setTsnetDeviceBrowsing,
                onConnectSavedHost = tsnetDeviceActions.onConnectSavedHost,
                onQuickConnect = tsnetDeviceActions.onQuickConnect,
                onSaveAsHost = tsnetDeviceActions.onSaveAsHost,
            ),
            update = UpdateCardCallbacks(
                onCheckNow = viewModel::checkForUpdates,
                onDownload = viewModel::downloadUpdate,
                onCancelDownload = viewModel::cancelUpdateDownload,
                onInstall = { viewModel.installReadyUpdate(context) },
                onDismissNotice = viewModel::dismissUpdateNotice,
                onSetAutomaticCheck = viewModel::setAutomaticUpdateCheckEnabled,
                onOpenReleasePage = { openGithubUrl(context, viewModel, viewModel.releasePageUrl()) },
            ),
            about = AboutSettingsCallbacks(
                onOpenReleasePage = { openGithubUrl(context, viewModel, projectRepositoryUrl()) },
                onOpenLicenses = { viewModel.openSettingsDestination(SettingsDestination.LICENSES) },
            ),
        )
    }
}

/**
 * Embedded Tailscale device actions that open a terminal or the host editor.
 * Both live in `MangoSshApp`'s state, so, like [rememberSettingsCallbacks]'s
 * `onRemoveSnippet`, the caller supplies them.
 */
internal data class TsnetDeviceActions(
    val onConnectSavedHost: (ConnectionProfile) -> Unit,
    val onQuickConnect: (ConnectionProfile) -> Unit,
    val onSaveAsHost: (ConnectionProfile) -> Unit,
)

/**
 * Opens a URL in the browser, refusing anything but an `https://github.com` link.
 *
 * Shared by the update card's release-notes link and the About page's
 * repository link, both of which only ever point at this project's own GitHub
 * repository.
 */
private fun openGithubUrl(context: Context, viewModel: MangoSshViewModel, url: String?) {
    val uri = runCatching { url?.toUri() }.getOrNull()
    if (uri?.scheme != "https" || uri.host != "github.com") {
        viewModel.reportReleasePageOpenFailed()
    } else {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
        }.onFailure { viewModel.reportReleasePageOpenFailed() }
    }
}
