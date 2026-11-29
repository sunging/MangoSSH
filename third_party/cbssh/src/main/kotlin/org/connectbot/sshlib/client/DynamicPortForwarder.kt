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
import org.connectbot.sshlib.Socks5Authenticator
import org.slf4j.LoggerFactory
import java.net.InetSocketAddress

internal class DynamicPortForwarder(
    private val scope: CoroutineScope,
    private val connection: SshConnection,
    private val socks5Handler: Socks5Handler,
    private val serverSocket: ServerSocket,
    private val selectorManager: SelectorManager,
    override val boundHost: String,
    override val boundPort: Int,
) : PortForwarder {
    companion object {
        private val logger = LoggerFactory.getLogger(DynamicPortForwarder::class.java)

        suspend fun create(
            scope: CoroutineScope,
            connection: SshConnection,
            bindAddress: InetSocketAddress,
            authenticator: Socks5Authenticator? = null,
        ): DynamicPortForwarder {
            val selectorManager = SelectorManager(Dispatchers.IO)
            val serverSocket = try { aSocket(selectorManager).tcp().bind(bindAddress.hostString, bindAddress.port) }
            catch (error: Exception) { selectorManager.close(); throw error }
            val actualAddress = serverSocket.localAddress.toJavaAddress() as InetSocketAddress

            val handler = Socks5Handler(authenticator)
            val forwarder = DynamicPortForwarder(
                scope,
                connection,
                handler,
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
        try {
        val readChannel = socket.openReadChannel()
        val writeChannel = socket.openWriteChannel(autoFlush = false)

        val request = try {
            socks5Handler.handleHandshake(readChannel, writeChannel)
        } catch (e: Exception) {
            logger.debug("SOCKS5 handshake failed: ${e.message}")
            socket.close()
            return
        }

        if (request == null) {
            logger.debug("SOCKS5 handshake returned no connect request")
            socket.close()
            return
        }

        val remoteAddr = socket.remoteAddress.toJavaAddress() as? InetSocketAddress
        val originAddr = remoteAddr?.hostString ?: "127.0.0.1"
        val originPort = remoteAddr?.port ?: 0

        logger.debug("SOCKS5 CONNECT to ${request.host}:${request.port}")

        val sshChannel = try {
            connection.openDirectTcpipChannel(request.host, request.port, originAddr, originPort)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }

        if (sshChannel == null) {
            logger.warn("Failed to open direct-tcpip channel for ${request.host}:${request.port}")
            socks5Handler.replyToConnect(writeChannel, connected = false)
            return
        }

        val forwarder = DataForwarder(scope, sshChannel, readChannel, writeChannel, { socket.close() },
            onActivity = connections::touch, onFinished = connections::remove)
        if (!connections.add(forwarder) { _isActive }) { forwarder.abort(); return }
        try {
            socks5Handler.replyToConnect(writeChannel, connected = true)
            forwarder.start()
            transferred = true
        } finally {
            // A failed SOCKS reply still owns a live SSH channel until the forwarder aborts it.
            if (!transferred) forwarder.abort()
        }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Do not let one failed CONNECT escape as an uncaught application exception.
        } finally { openingFinished(); if (!transferred) socket.close() }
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
