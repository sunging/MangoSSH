package website.sung.mangossh.presentation.settings

import androidx.compose.runtime.Immutable
import website.sung.mangossh.data.settings.StreamingPreferencesStore
import website.sung.mangossh.data.vault.CommandSnippet
import website.sung.mangossh.data.vault.SshKeySummary
import website.sung.mangossh.data.vault.AuthenticationSummary
import website.sung.mangossh.data.vault.VaultStatus
import website.sung.mangossh.data.vault.WebDavSummary
import website.sung.mangossh.domain.AppLockDelay
import website.sung.mangossh.domain.AppThemeMode
import website.sung.mangossh.domain.AppThemePreferences
import website.sung.mangossh.domain.ConnectionPreferences
import website.sung.mangossh.domain.ConnectionProfile
import website.sung.mangossh.domain.SshTerminalType
import website.sung.mangossh.domain.TerminalAppearance
import website.sung.mangossh.domain.TerminalBehavior
import website.sung.mangossh.domain.TerminalCustomColors
import website.sung.mangossh.domain.TerminalDelKeyMode
import website.sung.mangossh.domain.TerminalFont
import website.sung.mangossh.domain.TerminalPasteConfirmationMode
import website.sung.mangossh.domain.TerminalRightAltMode
import website.sung.mangossh.domain.TerminalLocalAction
import website.sung.mangossh.domain.TerminalShortcutBarVisibility
import website.sung.mangossh.domain.TerminalShortcutConfig
import website.sung.mangossh.domain.TerminalThemeId
import website.sung.mangossh.presentation.AppLanguage
import website.sung.mangossh.presentation.UpdateCardCallbacks
import website.sung.mangossh.presentation.UpdateUiState
import website.sung.mangossh.security.AppLockConfiguration
import website.sung.mangossh.session.RemoteStreamCacheBudget
import website.sung.mangossh.session.tsnet.EmbeddedTsnetStatus
import website.sung.mangossh.session.tsnet.TsnetNetworkSnapshot

/** State shown on the Appearance detail page. */
@Immutable
internal data class AppearanceSettingsState(
    val language: AppLanguage,
    val themePreferences: AppThemePreferences,
    /** False below API 31, where Material You dynamic color does not exist. */
    val dynamicColorSupported: Boolean,
)

/**
 * State shown on the Embedded Tailscale detail page. [hosts] and [keys] let
 * quick connect reuse saved hosts and offer key authentication.
 */
@Immutable
internal data class TsnetSettingsState(
    val status: EmbeddedTsnetStatus,
    /** Coordination server of the identity or pending enrollment; "" is Tailscale's default. */
    val controlUrl: String = "",
    val nodeName: String? = null,
    val network: TsnetNetworkSnapshot? = null,
    val hosts: List<ConnectionProfile> = emptyList(),
    val keys: List<SshKeySummary> = emptyList(),
    val authentications: List<AuthenticationSummary> = emptyList(),
)

/** State shown on the Terminal detail page. */
@Immutable
internal data class TerminalSettingsState(
    val appearance: TerminalAppearance,
    val behavior: TerminalBehavior,
)

/** State shown on the Keys & shortcuts detail page. */
@Immutable
internal data class ShortcutSettingsState(
    val config: TerminalShortcutConfig,
    val behavior: TerminalBehavior,
)

/** State shown on the Connection detail page. */
@Immutable
internal data class ConnectionSettingsState(
    val preferences: ConnectionPreferences,
    /** Configured memory limit for streamed remote files, in MiB. */
    val streamingCacheLimitMebibytes: Int = StreamingPreferencesStore.DEFAULT_CACHE_LIMIT_MIB,
    /** Memory streamed files hold now and the limit this device applies; null when unknown. */
    val streamingCacheUsage: RemoteStreamCacheBudget.Usage? = null,
)

/** State shown on the Security & lock detail page. */
@Immutable
internal data class SecuritySettingsState(
    val lock: AppLockConfiguration,
    val lockBusy: Boolean = false,
    val blockScreenshots: Boolean = false,
)

/** State shown on the Backup & sync detail page. */
@Immutable
internal data class BackupSettingsState(
    val vaultStatus: VaultStatus,
    val webDavSummary: WebDavSummary?,
    val operation: website.sung.mangossh.data.vault.BackupOperationState = website.sung.mangossh.data.vault.BackupOperationState(),
)

/** State shown on the Snippets detail page. */
@Immutable
internal data class SnippetSettingsState(
    val snippets: List<CommandSnippet>,
)

/** State shown on the About detail page. */
@Immutable
internal data class AboutSettingsState(
    val versionName: String,
    val versionCode: Long,
    val buildRevision: String,
    val distribution: String,
)

/**
 * Everything the Settings hub and its detail pages need to render.
 *
 * A decrypted portable export is deliberately not a member here: it is a
 * one-shot payload consumed by a `LaunchedEffect`-driven SAF launcher on the
 * Backup page, and a raw `ByteArray` field would give this otherwise-stable
 * state class identity-based equality, defeating Compose's skipping. It stays
 * a separate parameter on [SettingsScreen] instead.
 */
@Immutable
internal data class SettingsScreenState(
    val vaultStatus: VaultStatus,
    val appearance: AppearanceSettingsState,
    val terminal: TerminalSettingsState,
    val shortcuts: ShortcutSettingsState,
    val connection: ConnectionSettingsState,
    val security: SecuritySettingsState,
    val backup: BackupSettingsState,
    val snippets: SnippetSettingsState,
    val tsnet: TsnetSettingsState,
    val update: UpdateUiState,
    val about: AboutSettingsState,
)

@Immutable
internal data class AppearanceSettingsCallbacks(
    val onSetLanguage: (AppLanguage) -> Unit,
    val onSetThemeMode: (AppThemeMode) -> Unit,
    val onSetDynamicColorEnabled: (Boolean) -> Unit,
)

@Immutable
internal data class TerminalSettingsCallbacks(
    val onSetFont: (TerminalFont) -> Unit,
    val onSetFontSize: (Int) -> Unit,
    val onSetTheme: (TerminalThemeId) -> Unit,
    val onSetCustomColors: (TerminalCustomColors) -> Unit,
    val onResetAppearance: () -> Unit,
    val onSetScrollbackLines: (Int) -> Unit,
    val onSetBoldAsBright: (Boolean) -> Unit,
    val onSetAutoDetectUrls: (Boolean) -> Unit,
    val onSetKeepScreenOn: (Boolean) -> Unit,
    val onSetMaxPinchZoomScale: (Float) -> Unit,
    val onSetPasteConfirmationMode: (TerminalPasteConfirmationMode) -> Unit,
    val onSetStartInImmersiveMode: (Boolean) -> Unit = {},
)

@Immutable
internal data class ShortcutSettingsCallbacks(
    val onSaveShortcuts: (TerminalShortcutConfig) -> Unit,
    val onSetRightAltMode: (TerminalRightAltMode) -> Unit,
    val onSetDelKeyMode: (TerminalDelKeyMode) -> Unit,
    val onSetCtrlEnterSendsLineFeed: (Boolean) -> Unit,
    val onSetShortcutBarVisibility: (TerminalShortcutBarVisibility) -> Unit = {},
    val onSetVolumeKeysAdjustFontSize: (Boolean) -> Unit = {},
    val onSetLocalShortcut: (TerminalLocalAction, Char?) -> Unit = { _, _ -> },
)

@Immutable
internal data class ConnectionSettingsCallbacks(
    val onSetKeepaliveSeconds: (Int) -> Unit,
    val onSetBackgroundKeepaliveMultiplier: (Int) -> Unit,
    val onSetConnectTimeoutSeconds: (Int) -> Unit,
    val onSetSshTerminalType: (SshTerminalType) -> Unit,
    val onSetStreamingCacheLimitMebibytes: (Int) -> Unit = {},
)

@Immutable
internal data class SecuritySettingsCallbacks(
    val onConfigurePin: (String) -> Unit,
    val onClearAppLock: () -> Unit,
    val onSetBiometricEnabled: (Boolean) -> Unit,
    val onLockNow: () -> Unit,
    val onSetAutoLockDelay: (AppLockDelay) -> Unit,
    val onSetReauthentication: (website.sung.mangossh.security.ReauthenticationMode) -> Unit = {},
    val onClearEditorDrafts: () -> Unit = {},
    val onSetBlockScreenshots: (Boolean) -> Unit = {},
)

@Immutable
internal data class BackupSettingsCallbacks(
    val onSaveWebDav: (endpoint: String, username: String, password: String?, remoteFileName: String, operation: website.sung.mangossh.presentation.EditorSaveOperation) -> Unit,
    val onClearWebDav: () -> Unit,
    val onPrepareExport: (String?, Boolean, Boolean) -> Unit,
    val onWriteExport: (android.net.Uri?) -> Unit,
    val onImport: (android.net.Uri, String?, Boolean) -> Unit,
    val onUpload: (String?, Boolean) -> Unit,
    val onDownloadAndImport: (String?, Boolean) -> Unit,
    val onCommit: (website.sung.mangossh.data.vault.ImportDecision) -> Unit,
    val onCancel: () -> Unit,
    val onConfirmUpload: (String) -> Unit,
    val onHistory: (Boolean) -> Unit,
    val onRestore: (website.sung.mangossh.data.vault.BackupHistoryEntry, String?) -> Unit,
    val onForget: (Boolean) -> Unit,
    val onRefresh: () -> Unit,
)

@Immutable
internal data class SnippetSettingsCallbacks(
    val onSaveSnippet: (id: String?, label: String, script: String, appendNewline: Boolean, operation: website.sung.mangossh.presentation.EditorSaveOperation) -> Unit,
    val onRemoveSnippet: (String) -> Unit,
)

@Immutable
internal data class TsnetSettingsCallbacks(
    /** Receives the normalized control server URL ("" for Tailscale's default). */
    val onBeginBrowserEnrollment: (controlUrl: String) -> Unit,
    val onBeginAuthKeyEnrollment: (authKey: CharArray, controlUrl: String) -> Unit,
    val onLogout: () -> Unit,
    /** Holds (true) or releases (false) the embedded node for the visible device list. */
    val onBrowsingChanged: (Boolean) -> Unit = {},
    val onConnectSavedHost: (ConnectionProfile) -> Unit = {},
    /** Connects through an unsaved Embedded Tailscale profile built by quick connect. */
    val onQuickConnect: (ConnectionProfile) -> Unit = {},
    /** Opens the host editor prefilled with a quick-connect profile, as a new host. */
    val onSaveAsHost: (ConnectionProfile) -> Unit = {},
)

@Immutable
internal data class AboutSettingsCallbacks(
    val onOpenReleasePage: () -> Unit,
    val onOpenLicenses: () -> Unit,
)

/**
 * Bundles every Settings callback into one parameter.
 *
 * `SettingsScreen` used to receive these as individual lambdas alongside its
 * state — thirty-four parameters in total before this package existed. Each
 * nested bundle is handed only to the detail page that needs it.
 */
@Immutable
internal data class SettingsCallbacks(
    val appearance: AppearanceSettingsCallbacks,
    val terminal: TerminalSettingsCallbacks,
    val shortcuts: ShortcutSettingsCallbacks,
    val connection: ConnectionSettingsCallbacks,
    val security: SecuritySettingsCallbacks,
    val backup: BackupSettingsCallbacks,
    val snippets: SnippetSettingsCallbacks,
    val tsnet: TsnetSettingsCallbacks,
    val update: UpdateCardCallbacks,
    val about: AboutSettingsCallbacks,
)
