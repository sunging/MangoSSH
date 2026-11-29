package website.sung.mangossh.security

import java.util.UUID

/**
 * Process-local grants for document activities launched by the unlocked app. Only opaque tokens
 * cross configuration changes; a restored token has no authority after process death or locking.
 * Main-thread ownership keeps launching and lifecycle callbacks in one ordering domain.
 */
internal class DocumentPickerRequests(
    private val access: AppAccessState,
    private val elapsedClock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val onBegin: () -> Unit = {},
) {
    private class Entry(val generation: Long, val startedAtElapsedMillis: Long)

    private val requests = mutableMapOf<String, Entry>()
    val active: Boolean get() = !access.locked.value && requests.values.any { it.generation == access.generation }

    /** Must run before launching the external activity, including launches with synchronous results. */
    fun begin(): String? {
        if (access.locked.value) return null
        onBegin()
        val entry = Entry(access.generation, elapsedClock())
        return UUID.randomUUID().toString().also { requests[it] = entry }
    }

    /** Consumes the grant exactly once. Invalid or late results must be delivered as cancellation. */
    fun finish(token: String?): Boolean {
        val entry = requests.remove(token) ?: return false
        return !access.locked.value && entry.generation == access.generation
    }

    /**
     * Expires grants whose external picker has stayed open beyond [maxAgeMillis] so switching
     * away from a system picker without turning the screen off cannot bypass auto-lock forever.
     */
    fun expireIfOlderThan(maxAgeMillis: Long): Boolean {
        val now = elapsedClock()
        val hadActive = active
        requests.entries.removeIf { (_, entry) ->
            entry.generation != access.generation || now - entry.startedAtElapsedMillis >= maxAgeMillis
        }
        return hadActive && !active
    }

    /** Launch failure or removal of the owning screen cannot leave a permanent lock exemption. */
    fun abandon(token: String?) { requests.remove(token) }

    /** A lock revokes every outstanding request even if its external activity is still running. */
    fun invalidate() { requests.clear() }
}
