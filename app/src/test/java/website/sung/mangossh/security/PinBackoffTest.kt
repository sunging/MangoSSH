package website.sung.mangossh.security

import org.junit.Assert.*
import org.junit.Test

class PinBackoffTest {
    @Test fun fifthAttemptStartsCooldownWhichDoublesAndCaps() {
        var state = PinBackoff()
        repeat(4) { state = state.failed(1_000); assertEquals(0L, state.remainingMillis(1_000)) }
        state = state.failed(1_000)
        assertEquals(30_000L, state.remainingMillis(1_000))
        state = state.failed(31_000)
        assertEquals(60_000L, state.remainingMillis(31_000))
        repeat(30) { state = state.failed(state.blockedUntilMillis) }
        assertEquals(900_000L, state.remainingMillis(state.blockedUntilMillis - 900_000))
        assertEquals(0L, state.remainingMillis(state.blockedUntilMillis))
    }

    @Test fun sameBootMonotonicDeadlineIgnoresWallClockChangesAndBackwardJumpsNeverFreeze() {
        var state = PinBackoff()
        repeat(5) { state = state.failed(wallNow = 100_000L, elapsedNow = 5_000L, currentBootCount = 7) }
        // Advancing wall clock by an hour on the same boot does not clear the 30s monotonic cooldown.
        assertEquals(30_000L, state.remainingMillis(wallNow = 4_000_000L, elapsedNow = 5_000L, currentBootCount = 7))
        assertEquals(10_000L, state.remainingMillis(wallNow = 4_000_000L, elapsedNow = 25_000L, currentBootCount = 7))
        assertEquals(0L, state.remainingMillis(wallNow = 4_000_000L, elapsedNow = 35_000L, currentBootCount = 7))

        // Across a reboot when the RTC stepped backward 2 hours, cooldown stays bounded to 30s, not 15m.
        assertEquals(30_000L, state.remainingMillis(wallNow = 1_000L, elapsedNow = 500L, currentBootCount = 8))
    }
}
