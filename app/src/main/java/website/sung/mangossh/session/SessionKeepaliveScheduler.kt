package website.sung.mangossh.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Decides how a keepalive loop waits between sends, trading battery for
 * connection liveness based on whether the app is in the foreground.
 *
 * - **Foreground:** a plain coroutine [delay]. The device is not dozing and the
 *   session wake lock (when held) keeps the CPU alive, so the user-configured
 *   interval is honoured exactly.
 * - **Background:** an [KeepaliveAlarm] (a `setAndAllowWhileIdle` alarm). Once
 *   the session wake lock is released for background power saving, a `delay`
 *   would silently stall for the whole Doze window and the connection would
 *   drop from a NAT or server timeout before the loop ever resumed. The alarm
 *   fires through Doze, at a deliberately longer interval, and the loop returns
 *   early if the app comes back to the foreground.
 *
 * Deep Doze throttles `setAndAllowWhileIdle` to roughly one alarm per app every
 * nine minutes. A long stationary background session can therefore still be
 * dropped by the far end; that surfaces through the loop's normal failure path.
 */
internal class SessionKeepaliveScheduler(
    private val appForeground: StateFlow<Boolean>,
    private val alarm: KeepaliveAlarm,
    /**
     * Supplies the current background interval multiple of the foreground
     * interval. Read on every background wait so a settings change takes effect
     * without reconnecting.
     */
    private val backgroundMultiplier: () -> Int = { DEFAULT_BACKGROUND_MULTIPLIER },
    private val foregroundWait: suspend (Long) -> Unit = { delay(it) },
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /** Matches `runSshKeepaliveLoop`'s `waitForNextKeepalive` seam. */
    suspend fun waitForNextKeepalive(foregroundIntervalMillis: Long, multiplier: Int = backgroundMultiplier(),
        forwardWork: StateFlow<Boolean>? = null, forwarding: Boolean = false) {
        val started = now()
        val work = forwardWork ?: MutableStateFlow(false)
        val awake = combine(appForeground, work) { foreground, busy -> foreground || busy }
        if (appForeground.value || work.value) {
            val elapsed = CompletableDeferred<Boolean>()
            coroutineScope {
                val timer = launch { foregroundWait(foregroundIntervalMillis); elapsed.complete(true) }
                val background = launch { awake.first { !it }; elapsed.complete(false) }
                try { elapsed.await() } finally { timer.cancel(); background.cancel() }
            }
            if (elapsed.await()) return
        }

        val backgroundDelayMillis = ((if (forwarding) forwardBackgroundInterval(foregroundIntervalMillis, multiplier)
            else backgroundInterval(foregroundIntervalMillis, multiplier)) - (now() - started)).coerceAtLeast(0)
        val fired = CompletableDeferred<Unit>()
        val cancelAlarm = alarm.schedule(backgroundDelayMillis) {
            fired.complete(Unit)
        }
        try {
            coroutineScope {
                val fallbackTimer = if (cancelAlarm == null) {
                    launch {
                        foregroundWait(backgroundDelayMillis)
                        fired.complete(Unit)
                    }
                } else null
                val resumeOnForeground = launch {
                    awake.first { it }
                    fired.complete(Unit)
                }
                fired.await()
                fallbackTimer?.cancel()
                resumeOnForeground.cancel()
            }
        } finally {
            cancelAlarm?.invoke()
        }
    }

    companion object {
        const val DEFAULT_BACKGROUND_MULTIPLIER = 4
        const val MIN_BACKGROUND_INTERVAL_MILLIS = 60_000L
        const val MAX_BACKGROUND_INTERVAL_MILLIS = 300_000L

        /**
         * Background wait for a [foregroundIntervalMillis] keepalive, stretched by
         * [multiplier] and clamped to the [MIN_BACKGROUND_INTERVAL_MILLIS]–
         * [MAX_BACKGROUND_INTERVAL_MILLIS] window. The floor keeps the app from
         * waking the radio more than once a minute in the background; the ceiling
         * keeps a NAT binding alive even at a long foreground interval.
         */
        fun backgroundInterval(foregroundIntervalMillis: Long, multiplier: Int): Long =
            (foregroundIntervalMillis * multiplier.coerceAtLeast(1))
                .coerceIn(MIN_BACKGROUND_INTERVAL_MILLIS, MAX_BACKGROUND_INTERVAL_MILLIS)

        /** Idle tunnels normally wake once a minute, without shortening a longer user base interval. */
        fun forwardBackgroundInterval(foregroundIntervalMillis: Long, multiplier: Int): Long =
            backgroundInterval(foregroundIntervalMillis, multiplier).coerceAtMost(60_000L)
                .coerceAtLeast(foregroundIntervalMillis)
    }
}

/**
 * A one-shot wake-up that survives Doze, used to pace background keepalives.
 *
 * The platform implementation is [createKeepaliveAlarm]; tests substitute a fake.
 */
internal fun interface KeepaliveAlarm {
    /**
     * Arranges for [onFire] to run after about [delayMillis], waking the CPU if
     * the device is idle. [onFire] may run on any thread. Returns an idempotent
     * action that cancels the pending wake-up if it has not fired yet, or null if
     * no platform alarm could be scheduled.
     */
    fun schedule(delayMillis: Long, onFire: () -> Unit): (() -> Unit)?
}
