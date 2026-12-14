package website.sung.mangossh.session

import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal const val TERMINAL_INPUT_BUFFER_BYTES = 1024 * 1024

/** One FIFO writer; admission is synchronous and the budget includes the in-flight write. */
internal class TerminalTransport(
    scope: CoroutineScope,
    private val output: OutputStream,
    private val onFailure: (Throwable) -> Unit,
    private val onOverflow: () -> Unit,
    private val maxBytes: Int = TERMINAL_INPUT_BUFFER_BYTES,
) {
    private val lock = Any()
    private val queue = ArrayDeque<ByteArray>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var closed = false
    private var outstandingBytes = 0
    private val writer: Job = scope.launch {
        try {
            for (ignored in wake) {
                while (true) {
                    val bytes = synchronized(lock) { queue.removeFirstOrNull() } ?: break
                    try { output.write(bytes); output.flush() }
                    finally {
                        synchronized(lock) { outstandingBytes -= bytes.size }
                        bytes.fill(0)
                    }
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (synchronized(lock) { !closed }) onFailure(failure)
        } finally { discardQueued() }
    }

    /** Copies before returning so later caller mutations cannot change accepted input. */
    fun send(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return true
        var overflow = false
        val accepted = synchronized(lock) {
            when {
                closed -> false
                bytes.size > maxBytes - outstandingBytes -> { closed = true; overflow = true; false }
                else -> {
                    queue.addLast(bytes.copyOf())
                    outstandingBytes += bytes.size
                    wake.trySend(Unit)
                    true
                }
            }
        }
        if (overflow) { close(); onOverflow() }
        return accepted
    }

    /** Stops admission immediately. The lifecycle owner closes the underlying blocking stream. */
    fun close() {
        synchronized(lock) { closed = true }
        discardQueued()
        wake.close()
        writer.cancel()
    }

    /** Queues a bounded shutdown sequence behind the in-flight write, discarding unsent user input. */
    fun finish(sequence: ByteArray): Boolean = synchronized(lock) {
        if (closed) return false
        closed = true
        discardQueued()
        val accepted = sequence.size <= maxBytes - outstandingBytes
        if (accepted) {
            queue.addLast(sequence.copyOf())
            outstandingBytes += sequence.size
            wake.trySend(Unit)
        }
        wake.close()
        accepted
    }

    private fun discardQueued() = synchronized(lock) {
        queue.forEach { outstandingBytes -= it.size; it.fill(0) }
        queue.clear()
    }
}

/**
 * Coalesces size requests and sends only a size the layout has settled on.
 *
 * The emulator follows every layout pass (each frame of the soft-keyboard animation),
 * but the remote needs only the final size. A remote that repaints its whole viewport
 * line by line on every window change, as Windows ConPTY does, would otherwise answer an
 * intermediate taller size after the emulator has already shrunk; that repaint scrolls
 * its top lines into scrollback and the next repaint draws them a second time.
 */
internal class TerminalResizeQueue(
    scope: CoroutineScope,
    private val settleMillis: Long = RESIZE_SETTLE_MILLIS,
    private val resize: suspend (Int, Int) -> Unit,
) {
    private val sizes = Channel<Pair<Int, Int>>(Channel.CONFLATED)
    private val job = scope.launch {
        for (first in sizes) {
            var latest = first
            while (true) {
                val newer = withTimeoutOrNull(settleMillis) { sizes.receiveCatching() } ?: break
                latest = newer.getOrNull() ?: return@launch
            }
            try {
                resize(latest.first, latest.second)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
        }
    }
    fun offer(columns: Int, rows: Int) { if (columns > 0 && rows > 0) sizes.trySend(columns to rows) }
    fun close() { sizes.close(); job.cancel() }
}

/** Longer than the gap between soft-keyboard animation frames, short enough to feel immediate. */
private const val RESIZE_SETTLE_MILLIS = 150L
