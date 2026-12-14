package website.sung.mangossh.presentation

import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionDiagnosticsAgeTest {
    @Test
    fun missingAndSkewedTimestampsResolveToUnknownOrZeroSeconds() {
        val now = 5_000_000_000L
        assertEquals(DiagnosticsAge.Unknown, diagnosticsAge(null, now))
        assertEquals(DiagnosticsAge.Seconds(0), diagnosticsAge(now + 2_000_000_000L, now))
        assertEquals(DiagnosticsAge.Seconds(0), diagnosticsAge(now - 999_999_999L, now))
    }

    @Test
    fun elapsedDurationsBucketIntoSecondsMinutesAndHoursAtExactBoundaries() {
        val base = 1_000_000_000_000L
        fun ageAtSeconds(seconds: Long) = diagnosticsAge(base, base + seconds * 1_000_000_000L)

        assertEquals(DiagnosticsAge.Seconds(1), ageAtSeconds(1))
        assertEquals(DiagnosticsAge.Seconds(59), ageAtSeconds(59))
        assertEquals(DiagnosticsAge.MinutesSeconds(1, 0), ageAtSeconds(60))
        assertEquals(DiagnosticsAge.MinutesSeconds(3, 5), ageAtSeconds(185))
        assertEquals(DiagnosticsAge.MinutesSeconds(59, 59), ageAtSeconds(3_599))
        assertEquals(DiagnosticsAge.HoursMinutes(1L, 0), ageAtSeconds(3_600))
        assertEquals(DiagnosticsAge.HoursMinutes(1L, 12), ageAtSeconds(4_320))
        assertEquals(DiagnosticsAge.HoursMinutes(100L, 0), ageAtSeconds(360_000))
    }
}
