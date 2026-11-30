package website.sung.mangossh.session

import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream

/** Accounts only for unwritten reservations and throttles filesystem space polls on hot write paths. */
internal class StagingBudget(private val availableBytes: () -> Long, private val reserveBytes: Long = 64L * 1024 * 1024) {
    private val remaining = mutableMapOf<File, Long>()
    private var cachedAvailableBytes: Long = Long.MIN_VALUE
    private var writtenSinceQuery: Long = 0L

    @Synchronized fun reserve(file: File, total: Long?) {
        val wanted = total?.let { (it - file.length()).coerceAtLeast(0) } ?: CHUNK
        checkSpace(file, wanted, requestedLength = 0L, forceRefresh = true)
        remaining[file] = wanted
    }

    private fun checkSpace(file: File, wanted: Long, requestedLength: Long, forceRefresh: Boolean) {
        val other = remaining.filterKeys { it != file }.values.fold(0L) { a, b -> (a + b).coerceAtLeast(a) }
        val estimatedSlack = if (cachedAvailableBytes == Long.MIN_VALUE) -1L
        else cachedAvailableBytes - reserveBytes - other - writtenSinceQuery
        val available = if (forceRefresh ||
            cachedAvailableBytes == Long.MIN_VALUE ||
            writtenSinceQuery + requestedLength >= STAT_REFRESH_BYTES ||
            estimatedSlack < maxOf(wanted, STAT_REFRESH_BYTES)
        ) {
            availableBytes().also {
                cachedAvailableBytes = it
                writtenSinceQuery = 0L
            }
        } else {
            (cachedAvailableBytes - writtenSinceQuery).coerceAtLeast(0L)
        }
        val usable = (available - reserveBytes - other).coerceAtLeast(0)
        if (wanted > usable) throw StagingSpaceException(wanted - usable)
    }

    /** Checks before each write, reusing cached space while slack stays well above the refresh interval. */
    fun output(file: File, delegate: OutputStream): OutputStream = object : FilterOutputStream(delegate) {
        override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)
        override fun write(bytes: ByteArray, offset: Int, length: Int) = synchronized(this@StagingBudget) {
            val reserved = remaining[file] ?: 0
            val wanted = if (reserved < length) maxOf(CHUNK, length.toLong()) else reserved
            checkSpace(file, wanted, requestedLength = length.toLong(), forceRefresh = false)
            out.write(bytes, offset, length)
            remaining[file] = wanted - length
            writtenSinceQuery += length
        }
    }

    @Synchronized fun release(file: File) { remaining.remove(file) }

    private companion object {
        const val CHUNK = 8L * 1024 * 1024
        const val STAT_REFRESH_BYTES = 512L * 1024
    }
}

/** Carries only a byte count, never a selected path. */
internal class StagingSpaceException(val requiredBytes: Long) : java.io.IOException()
