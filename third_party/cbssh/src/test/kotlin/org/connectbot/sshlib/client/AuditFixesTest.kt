/*
 * ConnectBot SSH Library
 * Copyright 2026 Kenny Root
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

import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.close
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.readFully
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.connectbot.sshlib.AgentIdentity
import org.connectbot.sshlib.AgentProvider
import org.connectbot.sshlib.AgentResult
import org.connectbot.sshlib.AgentSigningContext
import org.connectbot.sshlib.ConnectResult
import org.connectbot.sshlib.HostKeyVerifier
import org.connectbot.sshlib.PublicKey
import org.connectbot.sshlib.crypto.AesGcmCipher
import org.connectbot.sshlib.crypto.PacketCipher
import org.connectbot.sshlib.crypto.PacketMac
import org.connectbot.sshlib.protocol.SshAgentEnums.MessageType
import org.connectbot.sshlib.protocol.SshEnums
import org.connectbot.sshlib.protocol.SshChannelState
import org.connectbot.sshlib.transport.PacketIO
import org.connectbot.sshlib.transport.PipedTransport
import org.connectbot.sshlib.transport.Transport
import org.connectbot.sshlib.transport.TransportException
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs

@OptIn(ExperimentalCoroutinesApi::class)
class AuditFixesTest {
    private val acceptAllHostKeys = object : HostKeyVerifier {
        override suspend fun verify(key: PublicKey): Boolean = true
    }

    @Test
    fun `banner exchange respects handshakeTimeoutMs`() = runTest {
        val stalledTransport = object : Transport {
            override val isConnected: Boolean = true
            override suspend fun read(count: Int): ByteArray = awaitCancellation()
            override suspend fun write(data: ByteArray) = Unit
            override suspend fun close() = Unit
        }
        val connection = SshConnection(
            transport = stalledTransport,
            hostKeyVerifier = acceptAllHostKeys,
            coroutineDispatcher = StandardTestDispatcher(testScheduler),
        ).apply { handshakeTimeoutMs = 5_000 }
        try {
            val deferred = async { connection.connect() }
            runCurrent()
            advanceTimeBy(5_000)
            runCurrent()
            val result = assertIs<ConnectResult.TransportError>(deferred.await())
            assertEquals("Connection timed out", result.cause.message)
        } finally {
            connection.close()
        }
    }

    @Test
    fun `packetIO supports mixed AEAD send and CipherMac receive`() = runTest {
        val pipe = ByteArrayOutputStream()
        val key = ByteArray(16) { it.toByte() }
        val iv = ByteArray(12) { (it + 1).toByte() }
        val macKey = ByteArray(32) { (it + 2).toByte() }

        val sender = PacketIO(object : Transport {
            override val isConnected: Boolean = true
            override suspend fun read(count: Int): ByteArray = ByteArray(0)
            override suspend fun write(data: ByteArray) { pipe.write(data) }
            override suspend fun close() = Unit
        })
        sender.enableSendAead(AesGcmCipher(key, iv))
        val payload = ByteBuffer.allocate(12).putInt(8).put(ByteArray(8) { 0x42 }).array()
        sender.writePacket(SshEnums.MessageType.SSH_MSG_IGNORE.id().toInt(), payload)

        val wire = pipe.toByteArray()
        var offset = 0
        val receiver = PacketIO(object : Transport {
            override val isConnected: Boolean = true
            override suspend fun read(count: Int): ByteArray {
                val slice = wire.copyOfRange(offset, offset + count)
                offset += count
                return slice
            }
            override suspend fun write(data: ByteArray) = Unit
            override suspend fun close() = Unit
        })
        receiver.enableReceiveAead(AesGcmCipher(key, iv))
        receiver.enableSendEncryption(identityCipher(), fixedMac(macKey), etm = false)

        val packet = receiver.readPacket()
        assertEquals(SshEnums.MessageType.SSH_MSG_IGNORE.id().toInt(), packet.messageNumber())
    }

    @Test
    fun `packetIO throws TransportException on MAC mismatch without crashing`() = runTest {
        val pipe = ByteArrayOutputStream()
        val mac = fixedMac(ByteArray(32))
        val sender = PacketIO(object : Transport {
            override val isConnected: Boolean = true
            override suspend fun read(count: Int): ByteArray = ByteArray(0)
            override suspend fun write(data: ByteArray) { pipe.write(data) }
            override suspend fun close() = Unit
        })
        sender.enableSendEncryption(identityCipher(), mac, etm = false)
        val secretBytes = "secret".encodeToByteArray()
        val payload = ByteBuffer.allocate(4 + secretBytes.size).putInt(secretBytes.size).put(secretBytes).array()
        sender.writePacket(SshEnums.MessageType.SSH_MSG_IGNORE.id().toInt(), payload)

        val wire = pipe.toByteArray()
        wire[wire.lastIndex] = (wire.last().toInt() xor 0xFF).toByte()
        var offset = 0
        val receiver = PacketIO(object : Transport {
            override val isConnected: Boolean = true
            override suspend fun read(count: Int): ByteArray {
                val slice = wire.copyOfRange(offset, offset + count)
                offset += count
                return slice
            }
            override suspend fun write(data: ByteArray) = Unit
            override suspend fun close() = Unit
        })
        receiver.enableReceiveEncryption(identityCipher(), mac, etm = false)
        assertFailsWith<TransportException> { receiver.readPacket() }
    }

    @Test
    fun `data forwarder preserves tcp half close until ssh finishes sending`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val (client, peer) = PipedTransport.create()
        val server = FakeSshServer(peer, backgroundScope, dispatcher)
        server.start()
        val connection = SshConnection(
            transport = client,
            hostKeyVerifier = acceptAllHostKeys,
            coroutineDispatcher = dispatcher,
            rekeyIntervalMs = Long.MAX_VALUE,
        )
        try {
            assertIs<ConnectResult.Success>(connection.connect())
            val channel = ForwardingChannel(
                connection = connection,
                connectionScope = backgroundScope,
                localChannelNumber = 0,
                remoteChannelNumber = 0,
                maxPacketSize = 32 * 1024,
                remoteWindowSizeInitial = 64 * 1024,
            )
            connection.registerForwardingChannel(channel)

            val tcpRead = ByteChannel(autoFlush = true)
            val tcpWrite = ByteChannel(autoFlush = true)
            val finished = CompletableDeferred<Unit>()
            val forwarder = DataForwarder(
                scope = backgroundScope,
                sshChannel = channel,
                tcpRead = tcpRead,
                tcpWrite = tcpWrite,
                onFinished = { finished.complete(Unit) },
            )
            forwarder.start()

            // Client writes request and half-closes TCP write end.
            val req = "GET / HTTP/1.0\r\n\r\n".encodeToByteArray()
            tcpRead.writeFully(req, 0, req.size)
            tcpRead.close()
            runCurrent()

            // Server still replies after client's half-close, including a 0-byte chunk.
            channel.onData(ByteArray(0))
            val reply = "HTTP/1.0 200 OK\r\n".encodeToByteArray()
            channel.onData(reply)
            channel.onEof()
            channel.onClose()

            val received = ByteArray(reply.size)
            var total = 0
            while (total < received.size) {
                val n = tcpWrite.readAvailable(received, total, received.size - total)
                if (n <= 0) break
                total += n
            }
            assertEquals(reply.size, total)
            assertContentEquals(reply, received)
            withTimeout(1_000) { finished.await() }
        } finally {
            connection.close()
        }
    }

    @Test
    fun `ssh close drains the tail and ends an open tcp upload`() = runTest {
        for (eofFirst in listOf(false, true)) {
            withForwardingChannel(remoteWindowSize = if (eofFirst) 64L * 1024 else 0L) { channel, server ->
                val tcpRead = ByteChannel(autoFlush = true)
                val tcpWrite = ByteChannel(autoFlush = true)
                val finished = CompletableDeferred<Unit>()
                val forwarder = DataForwarder(backgroundScope, channel, tcpRead, tcpWrite,
                    onFinished = { finished.complete(Unit) })
                try {
                    forwarder.start()
                    val tail = byteArrayOf(1, 2, 3, 4)
                    channel.onData(tail.copyOfRange(0, 2))
                    channel.onData(tail.copyOfRange(2, tail.size))
                    val upload = byteArrayOf(5, 6)
                    suspend fun assertTail() {
                        val received = ByteArray(tail.size)
                        withTimeout(1_000) { tcpWrite.readFully(received, 0, received.size) }
                        assertContentEquals(tail, received)
                        assertEquals(-1, withTimeout(1_000) { tcpWrite.readAvailable(ByteArray(1)) })
                    }

                    if (eofFirst) {
                        channel.onEof()
                        assertTail()
                        assertFalse(finished.isCompleted)
                        tcpRead.writeFully(upload, 0, upload.size)
                        val packet = withTimeout(1_000) { server.awaitChannelData() }
                        assertContentEquals(upload, packet.data().data())
                    } else {
                        // Keep the TCP client open and leave its upload waiting for SSH window credit.
                        tcpRead.writeFully(upload, 0, upload.size)
                        runCurrent()
                    }
                    channel.onClose()
                    if (!eofFirst) assertTail()
                    withTimeout(1_000) { finished.await() }
                } finally {
                    forwarder.stop()
                }
            }
        }
    }

    @Test
    fun `stopping a forward releases both sides without flushing under backpressure`() = runTest {
        withForwardingChannel { channel, _ ->
            val flushEntered = CompletableDeferred<Unit>()
            val tcpBuffer = ByteChannel()
            val tcpWrite = object : ByteWriteChannel by tcpBuffer {
                override suspend fun flush() {
                    flushEntered.complete(Unit)
                    awaitCancellation()
                }

                override suspend fun flushAndClose() = awaitCancellation()
            }
            var released = 0
            var finished = 0
            val forwarder = DataForwarder(backgroundScope, channel, ByteChannel(), tcpWrite,
                releaseSocket = { released++ }, onFinished = { finished++ })
            forwarder.start()
            channel.onData(byteArrayOf(1))
            withTimeout(1_000) { flushEntered.await() }

            withTimeout(1_000) { forwarder.stop() }
            forwarder.abort()
            assertEquals(1, released)
            assertEquals(1, finished)
            assertEquals(true, tcpBuffer.isClosedForWrite)
        }
    }

    private suspend fun TestScope.withForwardingChannel(
        remoteWindowSize: Long = 64L * 1024,
        exercise: suspend (ForwardingChannel, FakeSshServer) -> Unit,
    ) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val (client, peer) = PipedTransport.create()
        val server = FakeSshServer(peer, backgroundScope, dispatcher)
        server.start()
        val connection = SshConnection(client, hostKeyVerifier = acceptAllHostKeys,
            coroutineDispatcher = dispatcher, rekeyIntervalMs = Long.MAX_VALUE)
        try {
            assertIs<ConnectResult.Success>(connection.connect())
            val channel = ForwardingChannel(connection, backgroundScope, 0, 0, 32 * 1024,
                remoteWindowSizeInitial = remoteWindowSize,
                lifecycle = connection.newChannelStateMachine(SshChannelState.OPEN))
            connection.registerForwardingChannel(channel)
            exercise(channel, server)
        } finally {
            connection.close()
        }
    }

    @Test
    fun `agent channel reassembles split and coalesced requests`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val (client, peer) = PipedTransport.create()
        val server = FakeSshServer(peer, backgroundScope, dispatcher)
        server.start()
        val connection = SshConnection(
            transport = client,
            hostKeyVerifier = acceptAllHostKeys,
            coroutineDispatcher = dispatcher,
            rekeyIntervalMs = Long.MAX_VALUE,
        )
        try {
            assertIs<ConnectResult.Success>(connection.connect())
            var identityCalls = 0
            val provider = object : AgentProvider {
                override suspend fun getIdentities(): AgentResult<List<AgentIdentity>> {
                    identityCalls++
                    return AgentResult.Success(emptyList())
                }
                override suspend fun signData(context: AgentSigningContext): AgentResult<ByteArray?> =
                    AgentResult.Failure("unused")
            }
            val handler = AgentProtocolHandler(provider, AgentSessionInfo(ByteArray(0), ByteArray(0)))
            val channel = AgentChannel(
                handler = handler,
                connection = connection,
                scope = backgroundScope,
                localChannelNumber = 1,
                remoteChannelNumber = 1,
                maxPacketSize = 32 * 1024,
                remoteWindowSizeInitial = 64 * 1024,
            )

            val msg = buildAgentMessage(MessageType.REQUEST_IDENTITIES.id().toInt(), ByteArray(0))
            // Split first message across 2 chunks, plus coalesce a second full message.
            channel.handleData(ByteArray(0))
            channel.handleData(msg.copyOfRange(0, 2))
            channel.handleData(msg.copyOfRange(2, msg.size) + msg)
            runCurrent()
            assertEquals(2, identityCalls)
            channel.onClose()
        } finally {
            connection.close()
        }
    }

    private fun identityCipher() = object : PacketCipher {
        override val blockSize: Int = 8
        override fun encrypt(data: ByteArray): ByteArray = data.copyOf()
        override fun decrypt(data: ByteArray): ByteArray = data.copyOf()
        override fun destroy() = Unit
    }

    private fun fixedMac(key: ByteArray) = object : PacketMac {
        override val macLength: Int = 4
        override fun compute(sequenceNumber: Long, packet: ByteArray): ByteArray =
            ByteBuffer.allocate(4).putInt(key.size xor sequenceNumber.toInt() xor packet.size).array()
        override fun computeEtm(sequenceNumber: Long, packetLength: Int, encryptedPayload: ByteArray): ByteArray =
            ByteBuffer.allocate(4).putInt(key.size xor sequenceNumber.toInt() xor packetLength).array()
        override fun destroy() = Unit
    }
}
