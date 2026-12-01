/*
 * ConnectBot SSH Library
 * Copyright 2025-2026 Kenny Root
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.connectbot.sshlib.client

import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.cancel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/**
 * Bidirectional data forwarder between a TCP connection (Ktor channels) and an SSH
 * forwarding channel.
 *
 * Preserves half-closes and drains admitted inbound data after a peer CHANNEL_CLOSE.
 */
internal class DataForwarder(
    private val scope: CoroutineScope,
    private val sshChannel: ForwardingChannel,
    private val tcpRead: ByteReadChannel,
    private val tcpWrite: ByteWriteChannel,
    private val releaseSocket: () -> Unit = {},
    /** Called whenever a chunk moves in either direction. */
    private val onActivity: () -> Unit = {},
    /** Called once after the TCP resources are released. */
    private val onFinished: (DataForwarder) -> Unit = {},
    /** Waits for admitted TCP writes before releasing an exclusively owned socket selector. */
    private val drainSocket: suspend () -> Unit = {},
) {
    companion object {
        private val logger = LoggerFactory.getLogger(DataForwarder::class.java)
        private const val BUFFER_SIZE = 32 * 1024
    }

    @Volatile private var job: Job? = null
    private val finished = AtomicBoolean()
    private val sshCloseStarted = AtomicBoolean()

    fun start() {
        if (finished.get()) return
        val worker = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var drained = false
            try {
                ensureActive()
                coroutineScope {
                    val tcpToSsh = launch {
                        try {
                            forwardTcpToSsh()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            // Peer CLOSE can reject a pending send before the watcher cancels it.
                            if (!sshChannel.receivedClose) throw failure
                        }
                    }
                    val sshToTcp = launch { forwardSshToTcp() }
                    val channelShutdown = launch {
                        when (sshChannel.awaitTermination()) {
                            ForwardingChannel.Termination.PEER_CLOSE -> tcpToSsh.cancel()
                            ForwardingChannel.Termination.DISCONNECTED -> this@coroutineScope.cancel()
                        }
                    }

                    tcpToSsh.join()
                    sshToTcp.join()
                    channelShutdown.cancel()
                }
                drainSocket()
                drained = true
            } catch (_: CancellationException) {
                // Normal shutdown
            } catch (e: Exception) {
                logger.debug("DataForwarder ended: ${e.message}")
            } finally {
                try {
                    finishSocket(drained)
                } finally {
                    withContext(NonCancellable) { closeSshChannel() }
                }
            }
        }
        job = worker
        if (finished.get()) worker.cancel()
    }

    private suspend fun forwardTcpToSsh() {
        val buffer = ByteArray(BUFFER_SIZE)
        while (!tcpRead.isClosedForRead) {
            val bytesRead = tcpRead.readAvailable(buffer)
            if (bytesRead == -1) break
            if (bytesRead > 0) {
                sshChannel.sendData(buffer.copyOf(bytesRead))
                onActivity()
            }
        }
        try {
            sshChannel.sendEof()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Channel may already be closed when local EOF arrives after remote CLOSE.
        }
    }

    private suspend fun forwardSshToTcp() {
        for (data in sshChannel.incomingData) {
            tcpWrite.writeFully(data, 0, data.size)
            tcpWrite.flush()
            onActivity()
        }
        tcpWrite.flushAndClose()
    }

    private fun finishSocket(drained: Boolean) {
        if (!finished.compareAndSet(false, true)) return
        if (!drained) {
            try {
                tcpWrite.cancel(CancellationException("Forwarding ended"))
            } catch (_: Exception) {}
        }
        try {
            tcpRead.cancel()
        } catch (_: Exception) {}
        try {
            releaseSocket()
        } catch (_: Exception) {}
        onFinished(this)
    }

    private suspend fun closeSshChannel() {
        if (!sshCloseStarted.compareAndSet(false, true)) return
        // Retain CLOSE_SENT until the peer acknowledges it. Connection teardown owns any residue.
        try {
            withTimeoutOrNull(1_000) { sshChannel.close() }
        } catch (_: Exception) {}
    }

    suspend fun stop() {
        abort()
        job?.join()
    }

    /** Cancels ownership immediately even when the stopping caller is already cancelled. */
    fun abort() {
        val running = job
        running?.cancel()
        try {
            finishSocket(drained = false)
        } finally {
            if (running == null) scope.launch { closeSshChannel() }
        }
    }
}
