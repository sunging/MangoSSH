package website.sung.mangossh.security

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.edit
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import website.sung.mangossh.domain.AppLockDelay

/** Stores a salted PBKDF2 verifier and its input length; the app PIN is never persisted. */
class AppLockStore private constructor(
    context: Context,
    private val clockMillis: () -> Long,
    private val elapsedMillis: (() -> Long)?,
    private val bootCount: () -> Int,
) {
    /** Keeps default and 2-argument clock injection unambiguous for callers and tests. */
    constructor(context: Context, clockMillis: () -> Long = DEFAULT_WALL_CLOCK) : this(
        context = context,
        clockMillis = clockMillis,
        elapsedMillis = null,
        bootCount = if (clockMillis !== DEFAULT_WALL_CLOCK) { { -1 } } else { { readBootCount(context.applicationContext) } },
    )

    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val monotonicClock: () -> Long = elapsedMillis ?: if (clockMillis === DEFAULT_WALL_CLOCK) {
        SystemClock::elapsedRealtime
    } else {
        clockMillis
    }

    fun configuration(): AppLockConfiguration {
        val salt = readString(KEY_PIN_SALT)
        val pinConfigured = preferences.contains(KEY_PIN_HASH) && preferences.contains(KEY_PIN_SALT)
        return AppLockConfiguration(
            pinConfigured = pinConfigured,
            biometricEnabled = runCatching { preferences.getBoolean(KEY_BIOMETRIC_ENABLED, false) }.getOrDefault(false),
            autoLockDelay = AppLockDelay.fromPreference(readString(KEY_AUTO_LOCK_DELAY)) ?: AppLockDelay.DEFAULT,
            reauthentication = runCatching { ReauthenticationMode.valueOf(readString("reauthentication") ?: "DISABLED") }.getOrDefault(ReauthenticationMode.DISABLED),
            pinLength = if (pinConfigured) salt?.let(::readPinLength) else null,
        )
    }

    @Synchronized
    fun setPin(pin: CharArray) {
        require(pin.size in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all(Char::isDigit)) {
            "PIN is outside the supported length or contains a non-digit character."
        }
        val salt = ByteArray(SALT_BYTES).also(SecureRandom()::nextBytes)
        val verifier = derive(pin, salt)
        try {
            val encodedSalt = Base64.getEncoder().encodeToString(salt)
            preferences.edit {
                putString(KEY_PIN_SALT, encodedSalt)
                putString(KEY_PIN_HASH, Base64.getEncoder().encodeToString(verifier))
                putString(KEY_PIN_LENGTH, "$encodedSalt:${pin.size}")
                remove(KEY_PIN_FAILURES)
                remove(KEY_PIN_BLOCKED_UNTIL)
                remove(KEY_PIN_BLOCKED_UNTIL_ELAPSED)
                remove(KEY_PIN_BOOT_COUNT)
                remove(KEY_PIN_LAST_FAILURE_WALL)
            }
        } finally {
            verifier.fill(0)
            salt.fill(0)
        }
    }

    @Synchronized
    fun verifyPin(pin: CharArray): Boolean {
        if (cooldownRemainingMillis() > 0) return false
        val encodedSalt = readString(KEY_PIN_SALT) ?: return false
        val encodedHash = readString(KEY_PIN_HASH) ?: return false
        val salt = runCatching { Base64.getDecoder().decode(encodedSalt) }.getOrNull() ?: return false
        val expected = runCatching { Base64.getDecoder().decode(encodedHash) }.getOrNull() ?: run {
            salt.fill(0)
            return false
        }
        val actual = derive(pin, salt)
        return try {
            val accepted = MessageDigest.isEqual(expected, actual)
            val next = if (accepted) PinBackoff() else backoff().failed(clockMillis(), monotonicClock(), bootCount())
            // Synchronous persistence completes before another attempt can begin.
            preferences.edit(commit = true) {
                putInt(KEY_PIN_FAILURES, next.failures)
                putLong(KEY_PIN_BLOCKED_UNTIL, next.blockedUntilMillis)
                putLong(KEY_PIN_BLOCKED_UNTIL_ELAPSED, next.blockedUntilElapsedMillis)
                putInt(KEY_PIN_BOOT_COUNT, next.bootCount)
                putLong(KEY_PIN_LAST_FAILURE_WALL, next.lastFailureWallMillis)
                if (accepted && readPinLength(encodedSalt) != pin.size) {
                    putString(KEY_PIN_LENGTH, "$encodedSalt:${pin.size}")
                }
            }
            accepted
        } finally {
            salt.fill(0)
            expected.fill(0)
            actual.fill(0)
        }
    }

    /** Remaining persistent cooldown; reading it never derives the PIN. */
    fun cooldownRemainingMillis(): Long = backoff().remainingMillis(clockMillis(), monotonicClock(), bootCount())

    private fun backoff() = PinBackoff(
        failures = readInt(KEY_PIN_FAILURES, 0),
        blockedUntilMillis = readLong(KEY_PIN_BLOCKED_UNTIL, 0L),
        blockedUntilElapsedMillis = readLong(KEY_PIN_BLOCKED_UNTIL_ELAPSED, 0L),
        bootCount = readInt(KEY_PIN_BOOT_COUNT, -1),
        lastFailureWallMillis = readLong(KEY_PIN_LAST_FAILURE_WALL, 0L),
    )

    /** Reauthentication is opt-in and requires an existing verifier. */
    @Synchronized
    fun setReauthentication(mode: ReauthenticationMode) {
        require(mode == ReauthenticationMode.DISABLED || configuration().pinConfigured)
        preferences.edit { putString("reauthentication", mode.name) }
    }

    @Synchronized
    fun setBiometricEnabled(enabled: Boolean) {
        require(configuration().pinConfigured) { "An app PIN must be configured first." }
        preferences.edit { putBoolean(KEY_BIOMETRIC_ENABLED, enabled) }
    }

    /** Requires a PIN first, matching [setBiometricEnabled]: there is nothing to delay-guard otherwise. */
    @Synchronized
    fun setAutoLockDelay(delay: AppLockDelay) {
        require(configuration().pinConfigured) { "An app PIN must be configured first." }
        preferences.edit { putString(KEY_AUTO_LOCK_DELAY, delay.preferenceValue) }
    }

    /** Also resets the auto-lock delay to [AppLockDelay.DEFAULT], since it clears the whole preference file. */
    @Synchronized
    fun clear() {
        preferences.edit { clear() }
    }

    /** Treats type-mismatched or otherwise damaged preference values as absent. */
    private fun readString(key: String): String? = runCatching {
        preferences.getString(key, null)
    }.getOrNull()

    private fun readInt(key: String, default: Int): Int = runCatching {
        preferences.getInt(key, default)
    }.getOrDefault(default)

    private fun readLong(key: String, default: Long): Long = runCatching {
        preferences.getLong(key, default)
    }.getOrDefault(default)

    /** Older builds may replace the verifier without updating its length hint. */
    private fun readPinLength(salt: String): Int? =
        readString(KEY_PIN_LENGTH)?.takeIf { it.startsWith("$salt:") }?.substringAfter(':')?.toIntOrNull()
            ?.takeIf { it in MIN_PIN_LENGTH..MAX_PIN_LENGTH }

    private fun derive(pin: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin, salt, PBKDF2_ITERATIONS, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    companion object {
        /** Shortest PIN accepted by the local app-lock verifier. */
        const val MIN_PIN_LENGTH = 4

        /** Longest PIN accepted by the local app-lock verifier. */
        const val MAX_PIN_LENGTH = 12

        private val DEFAULT_WALL_CLOCK: () -> Long = System::currentTimeMillis
        private const val PREFERENCES_NAME = "mangossh-app-lock"
        private const val KEY_PIN_SALT = "pin_salt"
        private const val KEY_PIN_HASH = "pin_hash"
        private const val KEY_PIN_LENGTH = "pin_length"
        private const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
        private const val KEY_AUTO_LOCK_DELAY = "auto_lock_delay"
        private const val KEY_PIN_FAILURES = "pin_failures"
        private const val KEY_PIN_BLOCKED_UNTIL = "pin_blocked_until"
        private const val KEY_PIN_BLOCKED_UNTIL_ELAPSED = "pin_blocked_until_elapsed"
        private const val KEY_PIN_BOOT_COUNT = "pin_boot_count"
        private const val KEY_PIN_LAST_FAILURE_WALL = "pin_last_failure_wall"
        private const val SALT_BYTES = 16
        private const val KEY_BITS = 256
        private const val PBKDF2_ITERATIONS = 310_000

        private fun readBootCount(context: Context): Int = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
    }
}

data class AppLockConfiguration(
    val pinConfigured: Boolean,
    val biometricEnabled: Boolean,
    val autoLockDelay: AppLockDelay = AppLockDelay.DEFAULT,
    val reauthentication: ReauthenticationMode = ReauthenticationMode.DISABLED,
    val pinLength: Int? = null,
)
