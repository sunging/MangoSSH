package website.sung.mangossh.session.ssh

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import org.connectbot.sshlib.PortForwarder
import org.junit.Assert.*
import org.junit.Test

/** Connection cleanup and the listener owner can close the same handle concurrently. */
class SshForwardTest {
    @Test fun concurrentCloseWaitsForTheListenerToStop() = checkClose(null)

    @Test fun concurrentCloseCannotMistakeAFailedStopForSuccess() = checkClose(IOException())

    private fun checkClose(failure: IOException?) {
        val stopping = CountDownLatch(1)
        val allowStop = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val stops = AtomicInteger()
        val releases = AtomicInteger()
        val forward = SshForward(object : PortForwarder {
            override val boundHost = "127.0.0.1"
            override val boundPort = 12345
            override val isActive = true
            override suspend fun stop() {
                stops.incrementAndGet()
                stopping.countDown()
                check(allowStop.await(3, TimeUnit.SECONDS))
                if (failure != null) throw failure
            }
        }) { releases.incrementAndGet() }

        val workers = Executors.newFixedThreadPool(2)
        try {
            val first = workers.submit<Throwable?> { runCatching { forward.close() }.exceptionOrNull() }
            assertTrue(stopping.await(3, TimeUnit.SECONDS))
            assertFalse(forward.isActive)
            val second = workers.submit<Throwable?> {
                secondStarted.countDown()
                runCatching { forward.close() }.exceptionOrNull()
            }
            assertTrue(secondStarted.await(3, TimeUnit.SECONDS))
            assertThrows(TimeoutException::class.java) { second.get(100, TimeUnit.MILLISECONDS) }
            allowStop.countDown()
            // Coroutine stack recovery may copy the exception thrown by the delegate.
            val observed = first.get(3, TimeUnit.SECONDS)
            assertEquals(failure?.javaClass, observed?.javaClass)
            assertSame(observed, second.get(3, TimeUnit.SECONDS))
            assertEquals(1, stops.get())
            assertEquals(1, releases.get())
        } finally {
            allowStop.countDown()
            workers.shutdownNow()
        }
    }
}
