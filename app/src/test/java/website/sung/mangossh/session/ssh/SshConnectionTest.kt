package website.sung.mangossh.session.ssh

import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.connectbot.sshlib.transport.Transport
import org.connectbot.sshlib.transport.TransportFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SshConnectionTest {
    @Test fun lateFactoryCompletionAfterCancellationClosesTransport() = runBlocking {
        val transport = SilentTransport()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val connection = SshConnection("unused.invalid", 22, customTransport = TransportFactory {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                started.complete(Unit)
                release.await()
                transport
            }
        })
        val attempt = async { connection.connect(30_000) { _, _ -> true } }
        withTimeout(10_000) { started.await() }
        attempt.cancelAndJoin()
        release.complete(Unit)
        withTimeout(10_000) { transport.closed.await() }
        assertTrue(attempt.isCancelled)
    }
    @Test fun cancellationDuringBannerWaitClosesOwnedTransport() = runBlocking {
        val transport = SilentTransport()
        val connection = SshConnection("unused.invalid", 22, customTransport = TransportFactory { transport })
        val attempt = async { connection.connect(30_000) { _, _ -> true } }
        withTimeout(10_000) { transport.reading.await() }
        attempt.cancelAndJoin()
        withTimeout(10_000) { transport.closed.await() }
        assertTrue(attempt.isCancelled)
        connection.close()
    }

    @Test fun callerDeadlineRemainsCancellationInsteadOfConnectionFailure() = runBlocking {
        val connection = SshConnection("unused.invalid", 22, customTransport = TransportFactory { SilentTransport() })
        try {
            val failure = runCatching { withTimeout(100) { connection.connect(30_000) { _, _ -> true } } }.exceptionOrNull()
            assertTrue(failure is kotlinx.coroutines.TimeoutCancellationException)
        } finally { connection.close() }
    }

    @Test fun handshakeDeadlineReachesCbsshIndependentlyOfTransportTimeout() = runBlocking {
        val transport = SilentTransport("SSH-2.0-fixture\r\n")
        val connection = SshConnection("unused.invalid", 22, customTransport = TransportFactory { transport })
        try {
            val failure = withTimeout(3_000) {
                runCatching { connection.connect(transportTimeoutMillis = 10_000, handshakeTimeoutMillis = 100) { _, _ -> true } }
                    .exceptionOrNull()
            }
            assertEquals(SshFailure.Category.CONNECT, (failure as SshFailure).category)
            withTimeout(3_000) { transport.closed.await() }
        } finally { connection.close() }
    }

    @Test fun closedGenerationNeverStartsAnotherTransport() = runBlocking {
        val creates = AtomicInteger()
        val connection = SshConnection("unused.invalid", 22, customTransport = TransportFactory {
            creates.incrementAndGet()
            SilentTransport()
        })
        connection.close()
        val failure = runCatching { connection.connect(1_000) { _, _ -> true } }.exceptionOrNull()
        assertTrue(failure is SshFailure || failure is CancellationException)
        assertEquals(0, creates.get())
    }

    @Test fun peerAddressIsNumericForAHostnameTarget() = runBlocking {
        java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            val connection = SshConnection("localhost", server.localPort)
            val attempt = async { connection.connect(10_000) { _, _ -> true } }
            try {
                withTimeout(10_000) { while (connection.peerAddress == null) kotlinx.coroutines.delay(10) }
                assertEquals("127.0.0.1", connection.peerAddress)
            } finally {
                attempt.cancelAndJoin()
                connection.close()
            }
        }
    }

    @Test fun peerAddressSurvivesTransportCloseUntilConnectionCleanup() = runBlocking {
        val peer = InetSocketAddress("2001:db8::42", 22)
        val transport = SilentTransport(peer = peer)
        val connection = SshConnection("host.example", peer.port, customTransport = TransportFactory { transport })
        val attempt = async { connection.connect(10_000) { _, _ -> true } }
        try {
            withTimeout(10_000) { transport.reading.await() }
            // Ktor clears the live address on EOF, which can race the handoff to mosh-client.
            transport.close()
            assertNull(transport.remoteAddress)
            assertEquals(peer.address.hostAddress, connection.peerAddress)
        } finally {
            attempt.cancelAndJoin()
            connection.close()
        }
        assertNull(connection.peerAddress)
    }

    private class SilentTransport(banner: String = "", private val peer: InetSocketAddress? = null) : Transport {
        private val bannerBytes = banner.encodeToByteArray().iterator()
        val reading = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        override val isConnected get() = !closed.isCompleted
        override val remoteAddress get() = peer?.takeIf { isConnected }
        override suspend fun read(count: Int): ByteArray {
            if (bannerBytes.hasNext()) return ByteArray(count) { bannerBytes.nextByte() }
            reading.complete(Unit)
            awaitCancellation()
        }
        override suspend fun write(data: ByteArray) = Unit
        override suspend fun close() { closed.complete(Unit) }
    }
}
