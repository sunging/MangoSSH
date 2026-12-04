package website.sung.mangossh.session

import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** A waiting sibling consumes no global slot; idle session entries are evicted on completion. */
internal class TransferSupervisor(maximumActive: Int = 2) {
    private class SessionSlot {
        val semaphore = Semaphore(1)
        var waiters = 0
    }

    private val global = Semaphore(maximumActive)
    private val lock = Any()
    private val sessions = mutableMapOf<String, SessionSlot>()

    internal val activeSessionCount: Int
        get() = synchronized(lock) { sessions.size }

    suspend fun <T> run(sessionId: String, action: suspend () -> T): T {
        val slot = synchronized(lock) {
            sessions.getOrPut(sessionId) { SessionSlot() }.also { it.waiters++ }
        }
        return try {
            slot.semaphore.withPermit { global.withPermit { action() } }
        } finally {
            synchronized(lock) {
                slot.waiters--
                if (slot.waiters == 0) sessions.remove(sessionId, slot)
            }
        }
    }
}
