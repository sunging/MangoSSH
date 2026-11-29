package website.sung.mangossh.security

/** Persisted PIN throttling state; the fifth failure starts a bounded exponential cooldown. */
internal data class PinBackoff(
    val failures: Int = 0,
    val blockedUntilMillis: Long = 0,
    val blockedUntilElapsedMillis: Long = 0,
    val bootCount: Int = -1,
    val lastFailureWallMillis: Long = 0,
) {
    fun remainingMillis(
        wallNow: Long,
        elapsedNow: Long = -1L,
        currentBootCount: Int = -1,
    ): Long {
        if (currentBootCount >= 0 && bootCount == currentBootCount && blockedUntilElapsedMillis > 0L && elapsedNow >= 0L) {
            return (blockedUntilElapsedMillis - elapsedNow).coerceIn(0, MAX_COOLDOWN_MILLIS)
        }
        if (lastFailureWallMillis > 0L && wallNow < lastFailureWallMillis) {
            // Do not freeze the user in a multi-hour lockout when the RTC steps backward.
            return (blockedUntilMillis - lastFailureWallMillis).coerceIn(0, MAX_COOLDOWN_MILLIS)
        }
        return (blockedUntilMillis - wallNow).coerceIn(0, MAX_COOLDOWN_MILLIS)
    }

    fun failed(
        wallNow: Long,
        elapsedNow: Long = -1L,
        currentBootCount: Int = -1,
    ): PinBackoff {
        val count = (failures + 1).coerceAtMost(100)
        val delay = if (count < 5) 0 else (30_000L shl (count - 5).coerceAtMost(5)).coerceAtMost(MAX_COOLDOWN_MILLIS)
        val elapsedDeadline = if (currentBootCount >= 0 && elapsedNow >= 0L && delay > 0L) elapsedNow + delay else 0L
        return PinBackoff(
            failures = count,
            blockedUntilMillis = wallNow + delay,
            blockedUntilElapsedMillis = elapsedDeadline,
            bootCount = if (delay > 0L) currentBootCount else -1,
            lastFailureWallMillis = if (delay > 0L) wallNow else 0L,
        )
    }

    companion object {
        const val MAX_COOLDOWN_MILLIS = 15 * 60_000L
    }
}
