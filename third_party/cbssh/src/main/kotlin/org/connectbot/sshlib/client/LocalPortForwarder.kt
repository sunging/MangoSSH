/*
 * ConnectBot SSH Library
 * Copyright 2025 Kenny Root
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

import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.ServerSocket
import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.network.sockets.toJavaAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.connectbot.sshlib.PortForwarder
import org.slf4j.LoggerFactory
import java.net.InetSocketAddress

internal class LocalPortForwarder(
    private val scope: CoroutineScope,
    private val connection: SshConnection,
    private val remoteHost: String,
    private val remotePort: Int,
    private val serverSocket: ServerSocket,
    private val selectorManager: SelectorManager,
    override val boundHost: String,
    override val boundPort: Int,
) : PortForwarder {
    companion object {
        private val logger = LoggerFactory.getLogger(LocalPortForwarder::class.java)

        suspend fun create(
            scope: CoroutineScope,
            connection: SshConnection,
            bindAddress: InetSocketAddress,
            remoteHost: String,
            remotePort: Int,
        ): LocalPortForwarder {
            val selectorManager = SelectorManager(Dispatchers.IO)
            val serverSocket = try { aSocket(selectorManager).tcp().bind(bindAddress.hostString, bindAddress.port) }
            catch (error: Exception) { selectorManager.close(); throw error }
            val actualAddress = serverSocket.localAddress.toJavaAddress() as InetSocketAddress

            val forwarder = LocalPortForwarder(
                scope,
                connection,
                remoteHost,
                remotePort,
                serverSocket,
                selectorManager,
                actualAddress.hostString,
                actualAddress.port,
            )
            forwarder.startAcceptLoop()
            return forwarder
        }
    }

    private var acceptJob: Job? = null
    private val connections = ForwardConnections<DataForwarder>()

    @Volatile
    private var _isActive = true

    /** False once the accept loop ended on its own; the forward then serves nobody. */
    @Volatile
    private var listening = true

    override val isActive: Boolean get() = _isActive && listening

    override val activity get() = connections.activity()
    override val status get() = connections.status

    private fun startAcceptLoop() {
        acceptJob = scope.launch {
            try {
                while (isActive) {
                    val socket = serverSocket.accept()
                    launch { handleConnection(socket) }
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                // Normal shutdown
            } catch (e: Exception) {
                logger.debug("Accept loop ended: ${e.message}")
            } finally {
                listening = false
                connections.stopped()
                try { serverSocket.close() } catch (_: Exception) {}
                try { selectorManager.close() } catch (_: Exception) {}
            }
        }
    }

    private suspend fun handleConnection(socket: Socket) {
        val openingFinished = connections.opening()
        var transferred = false
        var sshChannel: ForwardingChannel? = null
        try {
        val remoteAddr = socket.remoteAddress.toJavaAddress() as? InetSocketAddress
        val originAddr = remoteAddr?.hostString ?: "127.0.0.1"
        val originPort = remoteAddr?.port ?: 0

        logger.debug("Accepted connection from $originAddr:$originPort, forwarding to $remoteHost:$remotePort")

        val openedChannel = connection.openDirectTcpipChannel(
            remoteHost,
            remotePort,
            originAddr,
            originPort,
        )

        if (openedChannel == null) {
            logger.warn("Failed to open direct-tcpip channel for $remoteHost:$remotePort")
            socket.close()
            return
        }
        sshChannel = openedChannel

        val readChannel = socket.openReadChannel()
        val writeChannel = socket.openWriteChannel(autoFlush = false)

        val forwarder = DataForwarder(scope, openedChannel, readChannel, writeChannel, { socket.close() },
            onActivity = connections::touch, onFinished = connections::remove)
        if (!connections.add(forwarder) { _isActive }) { forwarder.abort(); transferred = true; return }
        forwarder.start()
        transferred = true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A refused or concurrently closed channel belongs to this socket only.
        } finally {
            openingFinished()
            if (!transferred) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    try { sshChannel?.close() } catch (_: Exception) {}
                }
                try { socket.close() } catch (_: Exception) {}
            }
        }
    }

    override suspend fun stop() {
        if (!_isActive) return
        _isActive = false
        connections.stopped()

        acceptJob?.cancel()
        try { serverSocket.close() } catch (_: Exception) {}
        try { selectorManager.close() } catch (_: Exception) {}
        connections.snapshot().forEach { it.abort() }
    }
}
