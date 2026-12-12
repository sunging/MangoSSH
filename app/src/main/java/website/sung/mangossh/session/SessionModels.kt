package website.sung.mangossh.session

import androidx.compose.runtime.Immutable
import website.sung.mangossh.data.vault.PortForwardRule
import website.sung.mangossh.domain.ConnectionProtocol
import website.sung.mangossh.domain.ConnectionRoute

/** Lifecycle visible to Compose for either an SSH shell or a native Mosh PTY. */
enum class TerminalSessionPhase {
    CONNECTING,
    VERIFYING_HOST_KEY,
    AUTHENTICATING,
    OPEN,
    FAILED,
    CLOSED,
}

/**
 * Why a live transport exists.
 *
 * A [FILE_TRANSFER] connection is authenticated exactly like a terminal one but
 * never opens a shell channel, so it has no emulator and must not be presented
 * as something the user can type into.
 */
enum class SessionKind {
    TERMINAL,
    FILE_TRANSFER,

    /** Carries port forwards only; it has no shell and is never shown as a terminal. */
    PORT_FORWARD,
}

/** SSH jump identity at dial time. Later edits to a saved jump must not relabel the live path. */
@Immutable
data class SessionJump(val profileId: String, val endpoint: String, val username: String)

/** The first hop supplies the network route for the entire chain. */
@Immutable
data class SessionRoute(val network: ConnectionRoute, val jumps: List<SessionJump> = emptyList())

/** Immutable terminal summary; it intentionally excludes credentials and command contents. */
@Immutable
data class TerminalSessionState(
    val id: String,
    val profileId: String,
    val title: String,
    val endpoint: String,
    val protocol: ConnectionProtocol,
    val phase: TerminalSessionPhase,
    val detail: String? = null,
    val kind: SessionKind = SessionKind.TERMINAL,
    val username: String? = null,
    val route: SessionRoute? = null,
)

/** A transient terminal-originated clipboard request handled only by visible UI. */
@Immutable
data class TerminalClipboardCopy(
    val sessionId: String,
    val text: String,
)

/** Sanitized reason why a live transport was removed from the session runtime. */
enum class SessionEndReason {
    USER_REQUEST,
    REMOTE_EXIT,
    CONNECTION_LOST,
    CONNECTION_FAILED,
}

/**
 * One-shot lifecycle event for returning a visible terminal to the host list.
 *
 * [messageKind] is an optional fixed, application-owned category for failures
 * that need a more specific explanation than [reason].
 */
@Immutable
data class SessionEndedEvent(
    val sessionId: String,
    val reason: SessionEndReason,
    val messageKind: SessionEndMessageKind? = null,
)

/** In-memory history only; this record owns no transport, lease, forwarding, or service demand. */
data class EndedTerminalRecord(
    val session: TerminalSessionState,
    val reason: SessionEndReason,
    val messageKind: SessionEndMessageKind?,
    val endedAtEpochMillis: Long = System.currentTimeMillis(),
    val diagnostics: ConnectionDiagnostics? = null,
    /** The tmux workspace a reconnect should reattach, including one chosen after connecting. */
    val workspace: website.sung.mangossh.domain.TmuxWorkspace? = null,
)

/** Specific sanitized failure wording selected after a connection attempt ends. */
enum class SessionEndMessageKind {
    INPUT_OVERFLOW,
    AUTHENTICATION_FAILED,
    AUTHENTICATION_METHOD_UNAVAILABLE,
    AUTHENTICATION_KEY_FAILED,
    AUTHENTICATION_PROTOCOL_FAILED,
    DSA_KEY_UNSUPPORTED,
    KEY_ENCRYPTION_UNSUPPORTED,
    MOSH_BOOTSTRAP_FAILED,
    MOSH_RUNTIME_MISSING,
    TSNET_ENROLLMENT_REQUIRED,
    TSNET_APPROVAL_PENDING,
    TSNET_START_TIMEOUT,
    /** Android 17 denied access to the local network before opening a transport. */
    LOCAL_NETWORK_PERMISSION_DENIED,

    /**
     * Android refused foreground-service ownership for the current process
     * state, so the connection was never allowed to start.
     */
    FOREGROUND_SERVICE_UNAVAILABLE,
}

enum class PortForwardRuntimePhase {
    STARTING,
    WAITING_FOR_NETWORK,
    RECONNECTING,
    /** A previous bind on this rule still owns its wire reply and any resulting listener. */
    WAITING_FOR_CLOSE,
    WAITING_FOR_OPERATION,
    STOPPING,
    ACTIVE,
    FAILED,
    STOPPED,
}

/** Which SSH connection carries a forward. */
enum class PortForwardCarrier {
    /** The terminal session's own SSH connection. */
    SSH_SESSION,
    /** The SSH connection kept beside a Mosh session for file and forwarding features. */
    MOSH_COMPANION,
    /** A connection opened only for forwards, closed when the last one stops. */
    DEDICATED,
}

/** What is known about a stopped forward's listener. */
enum class PortForwardStopOutcome {
    /** The listener this app owned is closed. */
    STOPPED,
    /**
     * A remote listener's cancellation was sent, but SSH servers send no reply to it,
     * so the app cannot prove the server has already closed the listener.
     */
    UNCONFIRMED,
    /** Shutdown failed before the listener could be accounted for. */
    FAILED,
}

/** Why an intent ended, independent of whether its listener acknowledged shutdown. */
enum class PortForwardExitReason {
    USER_REQUEST,
    RESTART,
    OWNER_REMOVED,
    CONFIGURATION_CHANGED,
    CANCELLED,
    FAILURE,
    SHUTDOWN,
}

/** The listener's own rule and binding, independent of subsequent edits to the vault. */
@Immutable
data class PortForwardRuntimeState(
    val runtimeId: String,
    val sessionId: String,
    val rule: PortForwardRule,
    val phase: PortForwardRuntimePhase,
    val detail: String? = null,
    /** `host:port` the listener actually bound, which differs from the rule for port 0 or a wildcard. */
    val boundAddress: String? = null,
    val carrier: PortForwardCarrier? = null,
    val activeConnections: Int = 0,
    /** Clients still negotiating SOCKS or opening an SSH data channel. */
    val pendingConnections: Int = 0,
    val totalConnections: Long = 0,
    val lastActivityEpochMillis: Long? = null,
    val stopOutcome: PortForwardStopOutcome? = null,
    /** Distinguishes consecutive listeners even when the same SSH session and rule are reused. */
    val listenerGeneration: Long = 0L,
    val recovering: Boolean = false,
    /** Estimated wall time for a scheduled attempt. Network and approval waits have no deadline. */
    val nextRetryEpochMillis: Long? = null,
    val exitReason: PortForwardExitReason? = null,
    /** A previous listener with an outstanding stop, retained across a subsequent start. */
    val previousListener: Boolean = false,
)

/** States in which stopping must also cancel a possible future listener. */
internal val PortForwardRuntimePhase.isRunning: Boolean
    get() = this != PortForwardRuntimePhase.FAILED && this != PortForwardRuntimePhase.STOPPED

/** Disconnected intents retain service ownership without retaining a CPU lease. */
internal data class ForwardingWork(val pending: Boolean = false, val awake: Boolean = false)

/** UI authorization request containing identifiers only, never credentials. */
internal data class ForwardAuthorizationRequest(val id: String, val profileId: String)

/** Marks only live forwards on [sessionId] failed when their SSH carrier disappears. */
internal fun failPortForwardsForSession(
    states: List<PortForwardRuntimeState>,
    sessionId: String,
    detail: String,
): List<PortForwardRuntimeState> = states.map { state ->
    if (
        state.sessionId == sessionId &&
        (state.phase == PortForwardRuntimePhase.STARTING || state.phase == PortForwardRuntimePhase.ACTIVE || state.phase == PortForwardRuntimePhase.STOPPING)
    ) {
        state.copy(phase = PortForwardRuntimePhase.FAILED, detail = detail)
    } else {
        state
    }
}

enum class ScpTransferDirection {
    UPLOAD,
    DOWNLOAD,
}

/** Work that still owns the transfer, including preflight and the final destination write. */
enum class ScpTransferPhase {
    QUEUED,
    PREPARING,
    SCANNING,
    AWAITING_CONFIRMATION,
    RUNNING,
    VERIFYING,
    COMMITTING,

    /** Stopped at a chunk boundary by the user; [ScpTransferState.transferredBytes] is the resume offset. */
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED,
}

/** Whether a transfer moves a single file or a whole directory tree. */
enum class ScpTransferKind {
    FILE,
    DIRECTORY,
}

/**
 * Progress of one file transfer.
 *
 * All transfers run over SFTP (the `Scp` prefix is historical). [totalBytes]
 * stays null until the transfer learns the size of what it moves.
 *
 * [displayName], [remotePath], and [currentItem] are user or server data: they
 * are rendered verbatim, never translated, and never logged.
 */
@Immutable
data class ScpTransferState(
    val id: String,
    val sessionId: String,
    val direction: ScpTransferDirection,
    val displayName: String,
    val remotePath: String,
    val phase: ScpTransferPhase,
    val kind: ScpTransferKind = ScpTransferKind.FILE,
    val detail: RemoteFileMessage? = null,
    val transferredBytes: Long = 0L,
    val totalBytes: Long? = null,
    /**
     * Download destination or upload source document, as a string so this model
     * stays free of Android types. A folder download initially holds the picked
     * tree and switches to its actual download directory once created or found.
     * Null when there is no local document, which
     * means the transfer cannot be resumed, retried, or opened.
     */
    val localUri: String? = null,
    /** Relative path of the entry a directory transfer is currently moving. */
    val currentItem: String? = null,
    val completedItems: Int = 0,
    val skippedItems: Int = 0,
    val failedItems: Int = 0,
    val totalItems: Int? = null,
    /**
     * False once the connection that owns this transfer is gone. Resuming and
     * retrying need a connection to the same server; the transfer list itself
     * never opens one, it only asks the user to reconnect.
     */
    val controllable: Boolean = true,
    /** Host profile the transfer was started for, used to offer a reconnect. */
    val profileId: String? = null,
    /**
     * True while the transfer waits for a new session to the same verified server.
     * Reconnecting rebinds it and makes it controllable again; see [TransferRebinding].
     */
    val awaitingReconnect: Boolean = false,
    /** False if the source cannot be revalidated after a partial copy or a directory scan. */
    val resumeMetadataComplete: Boolean = true,
    /** A sample from this run only. Never reuse the rate after a pause or reconnect. */
    val rate: TransferRate? = null,
)

/** True during preparation, data movement, verification and publication, including prompts. */
val ScpTransferState.isActive: Boolean
    get() = !isFinished && phase != ScpTransferPhase.PAUSED

/** True once the transfer reached a terminal phase and holds no connection. */
val ScpTransferState.isFinished: Boolean
    get() = phase == ScpTransferPhase.COMPLETED ||
        phase == ScpTransferPhase.FAILED ||
        phase == ScpTransferPhase.CANCELLED

val ScpTransferState.canPause: Boolean
    get() = isActive && phase != ScpTransferPhase.COMMITTING && controllable

/**
 * A single file can still start at offset zero. Directory continuation checks every source
 * identity in the cached manifest, even when no destination has yet been committed.
 */
val ScpTransferState.requiresRestart: Boolean
    get() = !resumeMetadataComplete && (kind == ScpTransferKind.DIRECTORY || transferredBytes > 0L)

val ScpTransferState.canResume: Boolean
    get() = phase == ScpTransferPhase.PAUSED && controllable && localUri != null && !requiresRestart

val ScpTransferState.canCancel: Boolean
    get() = (isActive && phase != ScpTransferPhase.COMMITTING) || phase == ScpTransferPhase.PAUSED

/** Retrying re-runs the original request from the start, so it needs the local document. */
val ScpTransferState.canRetry: Boolean
    get() = (phase == ScpTransferPhase.FAILED || phase == ScpTransferPhase.CANCELLED ||
        phase == ScpTransferPhase.PAUSED && requiresRestart) &&
        controllable &&
        localUri != null

/** A finished download can be handed to another app through its destination document. */
val ScpTransferState.canOpenLocally: Boolean
    get() = phase == ScpTransferPhase.COMPLETED &&
        direction == ScpTransferDirection.DOWNLOAD &&
        localUri != null

/** A finished upload can be revisited by browsing the directory it landed in. */
val ScpTransferState.canOpenRemote: Boolean
    get() = phase == ScpTransferPhase.COMPLETED &&
        direction == ScpTransferDirection.UPLOAD &&
        controllable

/** Why a presented host key needs the user's decision. */
enum class HostKeyPromptKind {
    /** Nothing is trusted for this endpoint yet. */
    FIRST_USE,

    /** A different key of the same type is trusted for this endpoint. */
    CHANGED,

    /** Only keys of other types are trusted for this endpoint. */
    NEW_KEY_TYPE,
}

sealed interface SessionPrompt {
    val requestId: String
    val sessionId: String

    /** Requests an Android runtime grant without publishing the target address. */
    @Immutable
    data class LocalNetworkPermission(
        override val requestId: String,
        override val sessionId: String,
    ) : SessionPrompt

    /**
     * Asks whether to trust a host key. [previousFingerprint] is set for
     * [HostKeyPromptKind.CHANGED]; [trustedKeys] lists the "type fingerprint"
     * pairs already trusted for [HostKeyPromptKind.NEW_KEY_TYPE].
     */
    @Immutable
    data class HostKeyVerification(
        override val requestId: String,
        override val sessionId: String,
        val hostname: String,
        val port: Int,
        val algorithm: String,
        val fingerprint: String,
        val kind: HostKeyPromptKind,
        val previousFingerprint: String? = null,
        val trustedKeys: List<String> = emptyList(),
    ) : SessionPrompt

    @Immutable
    data class Authentication(
        override val requestId: String,
        override val sessionId: String,
        val title: SessionPromptText,
        val instruction: SessionPromptText?,
        val fields: List<AuthenticationField>,
    ) : SessionPrompt
}

/**
 * One answer in an authentication prompt. A [toggle] field renders as a checkbox, starts at
 * [initiallyChecked], and answers [TOGGLE_ON] when checked or an empty string otherwise.
 */
@Immutable
data class AuthenticationField(
    val label: SessionPromptText,
    val echo: Boolean,
    val toggle: Boolean = false,
    val initiallyChecked: Boolean = false,
) {
    companion object {
        /** The answer of a checked [toggle] field. */
        const val TOGGLE_ON = "true"
    }
}

/** Distinguishes fixed application prompts from SSH server-provided wording. */
@Immutable
sealed interface SessionPromptText {
    data class App(
        val kind: SessionPromptTextKind,
        val argument: String? = null,
    ) : SessionPromptText

    data class Verbatim(val value: String) : SessionPromptText

    /** Adds application context while retaining each server-provided part verbatim. */
    data class Joined(val parts: List<SessionPromptText>) : SessionPromptText
}

/** Resource-independent identifiers for authentication wording owned by MangoSSH. */
enum class SessionPromptTextKind {
    WORKSPACE_UNAVAILABLE,
    WORKSPACE_FALLBACK,
    AGENT_TITLE,
    AGENT_INSTRUCTION,
    PASSWORD_TITLE,
    PASSWORD_INSTRUCTION,
    PASSWORD_FIELD,
    KEY_PASSWORD_FALLBACK_INSTRUCTION,
    INTERACTIVE_FALLBACK_INSTRUCTION,
    REMEMBER_PASSWORD,
    UNLOCK_KEY_TITLE,
    KEY_PASSPHRASE_INSTRUCTION,
    KEY_PASSPHRASE_FIELD,
    REMEMBER_KEY_PASSPHRASE,
    TAILSCALE_LOGIN_TITLE,
    INTERACTIVE_LOGIN_TITLE,
}
