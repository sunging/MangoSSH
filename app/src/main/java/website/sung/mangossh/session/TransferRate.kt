package website.sung.mangossh.session

import androidx.compose.runtime.Immutable
import kotlin.math.roundToLong

/** A byte rate tied to monotonic time. ETA covers data movement only, never the final write. */
@Immutable
data class TransferRate(val bytesPerSecond: Long, val elapsedMillis: Long) {
    /** No estimate is safer than a stale value, a partial total or a promise about verification. */
    internal fun remainingSeconds(transferred: Long, total: Long?): Long? {
        if (total == null || bytesPerSecond <= 0 || transferred < 0 || transferred >= total) return null
        return 1L + (total - transferred - 1L) / bytesPerSecond
    }

    internal companion object {
        const val STALE_MILLIS = 5_000L
    }
}

/**
 * One estimator per run. Feed cumulative published offsets on the single transfer worker.
 * The first observation establishes the resume offset. A prompt, long gap or rollback starts
 * a new window, so user think time and previous runs never become throughput.
 */
internal class TransferRateEstimator {
    private var previousBytes = -1L
    private var previousMillis = 0L
    private var smoothed = 0.0
    private var last: TransferRate? = null

    fun reset() {
        previousBytes = -1L
        smoothed = 0.0
        last = null
    }

    fun observe(bytes: Long, elapsedMillis: Long): TransferRate? {
        val interval = elapsedMillis - previousMillis
        if (previousBytes < 0 || bytes < previousBytes || interval < 0 || interval >= TransferRate.STALE_MILLIS) {
            reset()
        } else {
            if (interval < 200L || previousBytes == bytes) return last
            val instantaneous = (bytes - previousBytes) * 1000.0 / interval
            val weight = interval / (1_000.0 + interval)
            smoothed = if (last == null) instantaneous else smoothed + weight * (instantaneous - smoothed)
            last = TransferRate(smoothed.roundToLong().coerceAtLeast(1L), elapsedMillis)
        }
        previousBytes = bytes
        previousMillis = elapsedMillis
        return last
    }
}
