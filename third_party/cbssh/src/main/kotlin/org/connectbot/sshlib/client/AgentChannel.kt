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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.connectbot.sshlib.SshException
import org.connectbot.sshlib.protocol.SshChannelAcceptedTransition
import org.connectbot.sshlib.protocol.SshChannelEffect
import org.connectbot.sshlib.protocol.SshChannelState
import org.connectbot.sshlib.protocol.SshChannelStateMachine
import org.slf4j.LoggerFactory

internal class AgentChannel(
    private val handler: AgentProtocolHandler,
    private val connection: SshConnection,
    scope: CoroutineScope,
    internal val localChannelNumber: Int,
    internal val remoteChannelNumber: Int,
    private val maxPacketSize: Int,
    remoteWindowSizeInitial: Long,
    initialWindowSize: Int = 64 * 1024,
    private val lifecycle: SshChannelStateMachine = SshChannelStateMachine(SshChannelState.OPEN),
) {
    companion object {
        private val logger = LoggerFactory.getLogger(AgentChannel::class.java)
        private const val MAX_AGENT_MESSAGE_BYTES = 256 * 1024
    }

    private val window = LocalChannelWindow(initialWindowSize, remoteInitial = remoteWindowSizeInitial)
    private val windowAvailable = Channel<Unit>(Channel.CONFLATED)
    private val requests = Channel<ByteArray>(Channel.UNLIMITED)
    private val requestWorker: Job = scope.launch {
        val buffer = java.io.ByteArrayOutputStream()
        for (data in requests) {
            if (data.isNotEmpty()) {
                buffer.write(data)
            }
            try {
                if (data.isNotEmpty()) {
                    connection.sendWindowAdjust(remoteChannelNumber, window.releaseLocal(data.size))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Agent responses belong to this channel; a closed transport must not
                // surface as an uncaught failure in the shared connection scope.
                logger.debug("Unable to return agent window credit", failure)
                break
            }

            while (true) {
                val framed = buffer.toByteArray()
                if (framed.size < 4) break
                val payloadLength = ((framed[0].toInt() and 0xFF) shl 24) or
                    ((framed[1].toInt() and 0xFF) shl 16) or
                    ((framed[2].toInt() and 0xFF) shl 8) or
                    (framed[3].toInt() and 0xFF)
                if (payloadLength <= 0 || payloadLength > MAX_AGENT_MESSAGE_BYTES) {
                    logger.warn("Invalid SSH agent frame length: $payloadLength")
                    buffer.reset()
                    return@launch
                }
                val frameSize = 4 + payloadLength
                if (framed.size < frameSize) break

                val request = framed.copyOfRange(0, frameSize)
                buffer.reset()
                if (framed.size > frameSize) {
                    buffer.write(framed, frameSize, framed.size - frameSize)
                }

                val response = handler.handleRequest(request)
                logger.debug("Sending agent response (${response.size} bytes)")
                try {
                    sendData(response)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    logger.debug("Unable to send agent response", failure)
                    return@launch
                }
            }
        }
    }

    val isOpen: Boolean get() = lifecycle.isOpen

    suspend fun handleData(data: ByteArray) {
        if (!lifecycle.receiveData {
                window.consumeLocal(data.size)
                logger.debug("Queueing ${data.size} bytes received on agent channel")
                if (requests.trySend(data).isFailure) {
                    window.releaseLocal(data.size)
                    logger.warn("Discarding data received while agent channel is closing")
                }
            }
        ) {
            logger.warn("Received data on closed agent channel")
            return
        }
    }

    suspend fun onWindowAdjust(bytesToAdd: Long) {
        if (!lifecycle.receiveWindowAdjust {
                window.adjustRemote(bytesToAdd)
                logger.debug("Agent channel window adjust +$bytesToAdd, remote window now ${window.remoteRemaining}")
                if (window.remoteRemaining > 0) windowAvailable.trySend(Unit)
            }
        ) {
            throw SshException("Received window adjustment after CLOSE on agent channel $localChannelNumber")
        }
    }

    suspend fun onEof() {
        if (!lifecycle.receiveEof { logger.debug("Agent channel received EOF") }) {
            throw SshException("Received duplicate EOF or EOF after CLOSE on agent channel $localChannelNumber")
        }
    }

    suspend fun onClose() {
        lifecycle.receiveClose { transition ->
            logger.debug("Agent channel closed")
            if (SshChannelEffect.SEND_CLOSE in transition.effects) {
                try {
                    connection.sendChannelClose(remoteChannelNumber)
                } catch (e: Exception) {
                    logger.debug("Failed to send CHANNEL_CLOSE reply", e)
                }
            }
            requests.close()
            requestWorker.cancel()
            windowAvailable.close()
            if (SshChannelEffect.CLOSE_CHANNEL in transition.effects) {
                connection.notifyChannelClosed(localChannelNumber)
            }
        }
    }

    suspend fun onDisconnected() {
        lifecycle.disconnect { transition ->
            requests.close()
            requestWorker.cancel()
            windowAvailable.close()
            if (SshChannelEffect.CLOSE_CHANNEL in transition.effects) {
                connection.notifyChannelClosed(localChannelNumber)
            }
        }
    }

    suspend fun receiveRequest(wantReply: Boolean, action: suspend (SshChannelAcceptedTransition) -> Unit): Boolean = lifecycle.receiveRequest(wantReply, action)

    private suspend fun sendData(data: ByteArray) {
        var offset = 0
        while (offset < data.size) {
            while (window.remoteRemaining <= 0) {
                windowAvailable.receive()
            }
            var chunkSize = 0
            if (!lifecycle.sendData {
                    chunkSize = window.sendChunkSize(data.size - offset, maxPacketSize)
                    if (chunkSize == 0) return@sendData
                    val chunk = data.copyOfRange(offset, offset + chunkSize)
                    connection.sendChannelData(remoteChannelNumber, chunk)
                    window.consumeRemote(chunkSize)
                }
            ) {
                throw SshException("Cannot send data after EOF or CLOSE on agent channel $localChannelNumber")
            }
            offset += chunkSize
        }
    }
}
