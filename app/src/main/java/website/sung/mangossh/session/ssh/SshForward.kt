package website.sung.mangossh.session.ssh

import java.io.Closeable
import java.io.IOException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.connectbot.sshlib.PortForwarder

/** Forward shutdown is bounded and is called by the controller's cleanup I/O worker. */
internal class SshForward(private val delegate: PortForwarder,
    private val released: (SshForward) -> Unit = {}) : Closeable {
    @Volatile private var closing = false
    private var stopFailure: Exception? = null
    val boundHost: String get() = delegate.boundHost
    val boundPort: Int get() = delegate.boundPort
    /** False once stopped, or once a local listener stopped accepting on its own. */
    val isActive: Boolean get() = !closing && delegate.isActive
    val activity: org.connectbot.sshlib.PortForwardActivity get() = delegate.activity
    val status: kotlinx.coroutines.flow.StateFlow<org.connectbot.sshlib.PortForwardStatus>? get() = delegate.status

    /** Session cleanup and listener loss must both await the same stop before publishing STOPPED. */
    @Synchronized
    override fun close() {
        if (closing) {
            stopFailure?.let { throw it }
            return
        }
        closing = true
        try {
            runBlocking { withTimeout(1_000) { delegate.stop() } }
        } catch (error: Exception) {
            val failure = if (error is TimeoutCancellationException) {
                IOException("Timed out stopping port forward", error)
            } else error
            stopFailure = failure
            throw failure
        } finally {
            released(this)
        }
    }
}
