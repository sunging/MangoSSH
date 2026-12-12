package website.sung.mangossh.session

import org.junit.Assert.*
import org.junit.Test

/** Deterministic transfer samples exercise real offsets without a clock or sleeps. */
class TransferRateTest {
    @Test fun aResumeOffsetIsNotCountedAsAThroughputBurst() {
        val meter = TransferRateEstimator()
        assertNull(meter.observe(1_000_000, 20))
        assertNull(meter.observe(1_000_100, 120))
        assertEquals(1_000L, meter.observe(1_001_000, 1_020)?.bytesPerSecond)
        val next = checkNotNull(meter.observe(1_003_000, 2_020))
        assertEquals(1_500L, next.bytesPerSecond)
        assertEquals(2L, next.remainingSeconds(1_003_000, 1_004_501))
        assertEquals(1L, next.remainingSeconds(1_003_000, 1_004_500))
        assertNull(next.remainingSeconds(1_003_000, null))
        assertNull(next.remainingSeconds(1_003_000, 1_003_000))
        assertEquals(Long.MAX_VALUE, TransferRate(1, 0).remainingSeconds(0, Long.MAX_VALUE))
    }

    @Test fun staleDuplicatePausedOrRewoundSamplesNeverProduceAnOldEta() {
        val meter = TransferRateEstimator()
        meter.observe(0, 0)
        val first = checkNotNull(meter.observe(1_000, 500))
        assertEquals(first, meter.observe(1_000, 2_000))
        assertNull(meter.observe(1_000, 5_500))
        assertEquals(500L, meter.observe(1_500, 6_500)?.bytesPerSecond)
        assertNull(meter.observe(0, 7_000))
        assertEquals(1_000L, meter.observe(500, 7_500)?.bytesPerSecond)
        meter.reset()
        assertNull(meter.observe(4_000, 8_000))
        assertNull(meter.observe(4_200, 7_900))
    }

    @Test fun interruptedScansAndApprovalsKeepTheirOwnerButNotTheirSpeed() {
        for (phase in listOf(ScpTransferPhase.PREPARING, ScpTransferPhase.SCANNING,
            ScpTransferPhase.AWAITING_CONFIRMATION, ScpTransferPhase.RUNNING)) {
            val running = ScpTransferState("id", "old", ScpTransferDirection.DOWNLOAD, "file", "/", phase,
                localUri = "content://test", rate = TransferRate(1_000, 900))
            assertTrue(running.canPause && running.canCancel && running.isActive)
            val paused = TransferRebinding.detach(running, 256, true)
            assertFalse(paused.canResume)
            assertNull(paused.rate)
            assertTrue(TransferRebinding.reattach(paused, "new").canResume)
        }
    }

    @Test fun partialSourcesWithoutMetadataOfferOnlyAnExplicitNewCopy() {
        val pending = ScpTransferState("id", "s", ScpTransferDirection.UPLOAD, "file", "/", ScpTransferPhase.PAUSED,
            localUri = "content://test", resumeMetadataComplete = false)
        assertTrue(pending.canResume)
        assertFalse(pending.canRetry)
        for (partial in listOf(pending.copy(kind = ScpTransferKind.DIRECTORY), pending.copy(transferredBytes = 1))) {
            assertFalse(partial.canResume)
            assertTrue(partial.canRetry)
            assertTrue(partial.canCancel)
            assertFalse(partial.copy(localUri = null).canRetry)
            assertFalse(partial.copy(controllable = false).canRetry)
        }
    }
}
