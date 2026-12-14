package website.sung.mangossh.session

import android.content.Context
import website.sung.mangossh.R
import website.sung.mangossh.data.keys.KeyPassphraseRequiredException
import website.sung.mangossh.data.keys.UnsupportedDsaKeyException
import website.sung.mangossh.data.keys.UnsupportedKeyEncryptionException
import website.sung.mangossh.session.ssh.SshAuthenticationFailure
import website.sung.mangossh.session.ssh.SshFailure
import website.sung.mangossh.session.ssh.SshForward

/** Active SSH port forward handle paired with its remote-stop confirmation semantics. */
internal sealed interface ManagedPortForward {
    val handle: SshForward

    fun close() = handle.close()

    /**
     * What closing proves: a local listener is closed by this app, while a remote
     * listener's cancellation gets no reply from the server.
     */
    val stopOutcome: PortForwardStopOutcome get() = PortForwardStopOutcome.STOPPED

    class Local(override val handle: SshForward) : ManagedPortForward

    class Dynamic(override val handle: SshForward) : ManagedPortForward

    /** Owns the exact listener it created; stopping never looks it up by port. */
    class Remote(override val handle: SshForward) : ManagedPortForward {
        override val stopOutcome get() = PortForwardStopOutcome.UNCONFIRMED
    }
}

/** Signals that the remote command did not return a valid Mosh bootstrap record. */
internal class MoshBootstrapException(cause: Throwable? = null) : Exception(cause)

/** Hides native/asset exception details from terminal UI while preserving them for safe logging. */
internal class MoshRuntimeException(cause: Throwable) : Exception(cause)

private const val MAX_REMOTE_BANNER_CHARS = 2_048

/** Maps internal transport or auth exceptions to fixed localized error messages without raw peer details. */
internal fun Throwable.toSafeSessionMessage(context: Context): String = when (this) {
    is website.sung.mangossh.session.tsnet.TsnetReadinessTimeoutException ->
        context.appString(if (awaitingApproval) R.string.tsnet_approval_pending else R.string.tsnet_start_timeout)
    is LocalNetworkPermissionDeniedException -> context.appString(R.string.local_network_permission_denied)
    is java.net.BindException -> context.appString(R.string.port_forward_bind_failed)
    is SshFailure -> context.appString(
        when (category) {
            SshFailure.Category.CHANNEL -> R.string.port_forward_bind_failed
            SshFailure.Category.HOST_KEY -> R.string.session_ended_connection_failed
            else -> R.string.session_ended_connection_lost
        },
    )
    is SshAuthenticationFailure -> context.appString(
        when (category) {
            SshAuthenticationFailure.Category.REJECTED -> R.string.session_ended_authentication_failed
            SshAuthenticationFailure.Category.NO_MATCHING_METHOD -> R.string.session_ended_authentication_method_unavailable
            SshAuthenticationFailure.Category.LOCAL_KEY -> R.string.session_ended_authentication_key_failed
            SshAuthenticationFailure.Category.PROTOCOL -> R.string.session_ended_authentication_protocol_failed
        },
    )
    is SshAuthenticationException -> context.appString(R.string.session_ended_authentication_failed)
    is KeyPassphraseRequiredException -> context.appString(R.string.message_key_passphrase_required)
    is UnsupportedDsaKeyException -> context.appString(R.string.ssh_dsa_unsupported)
    is UnsupportedKeyEncryptionException -> context.appString(R.string.ssh_key_encryption_unsupported)
    else -> context.appString(R.string.session_ended_connection_lost)
}

/** Strips unsafe ISO control characters from an SSH banner and bounds its length. */
internal fun String.sanitizeRemoteBanner(context: Context): String =
    buildString {
        this@sanitizeRemoteBanner.forEach { character ->
            if (character == '\n' || character == '\r' || character == '\t' || !character.isISOControl()) {
                append(character)
            }
        }
    }.trim().take(MAX_REMOTE_BANNER_CHARS).ifBlank {
        context.appString(R.string.authentication_banner_received)
    }
