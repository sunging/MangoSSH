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
    private val closed = java.util.concurrent.atomic.AtomicBoolean()
    val boundHost: String get() = delegate.boundHost
    val boundPort: Int get() = delegate.boundPort
    /** False once stopped, or once a local listener stopped accepting on its own. */
    val isActive: Boolean get() = !closed.get() && delegate.isActive
    val activity: org.connectbot.sshlib.PortForwardActivity get() = delegate.activity
    val status: kotlinx.coroutines.flow.StateFlow<org.connectbot.sshlib.PortForwardStatus>? get() = delegate.status
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            runBlocking { withTimeout(1_000) { delegate.stop() } }
        } catch (timeout: TimeoutCancellationException) {
            throw IOException("Timed out stopping port forward", timeout)
        } finally {
            released(this)
        }
    }
}
