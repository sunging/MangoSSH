package website.sung.mangossh.security

import website.sung.mangossh.domain.HostAgentPolicy

/** A connection-scoped grant is invalidated by any lock, even if the app was already unlocked again. */
internal class AgentGrant(
    private val policy: HostAgentPolicy,
    private val access: AppAccessState,
    private val clockNanos: () -> Long = System::nanoTime,
) {
    private var generation = access.generation
    private var grantedAt = clockNanos()
    private val mutex = kotlinx.coroutines.sync.Mutex()

    @Synchronized fun authorize(confirm: () -> Boolean): Boolean {
        if (access.locked.value) return false
        val currentGeneration = access.generation
        val expired = policy.authorizationSeconds > 0 && clockNanos() - grantedAt >= policy.authorizationSeconds * 1_000_000_000L
        if (policy.confirmEachSignature || expired || generation != currentGeneration) {
            if (!confirm() || access.locked.value || currentGeneration != access.generation) return false
            generation = currentGeneration
            grantedAt = clockNanos()
        }
        return !access.locked.value && generation == access.generation
    }

    /** Coroutine-friendly authorization check that suspends without holding the object monitor during confirmation. */
    suspend fun authorizeSuspending(confirm: suspend () -> Boolean): Boolean {
        mutex.lock()
        try {
            val (currentGeneration, needsConfirm) = synchronized(this) {
                if (access.locked.value) return false
                val gen = access.generation
                val expired = policy.authorizationSeconds > 0 && clockNanos() - grantedAt >= policy.authorizationSeconds * 1_000_000_000L
                gen to (policy.confirmEachSignature || expired || generation != gen)
            }
            if (needsConfirm && !confirm()) return false
            return synchronized(this) {
                if (needsConfirm) {
                    if (access.locked.value || currentGeneration != access.generation) return false
                    generation = currentGeneration
                    grantedAt = clockNanos()
                }
                !access.locked.value && generation == access.generation
            }
        } finally {
            mutex.unlock()
        }
    }
}
