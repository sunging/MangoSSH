package website.sung.mangossh.session

/** Shares one background wakeup; a firing serves all currently waiting SSH connections. */
internal class CoalescingKeepaliveAlarm(private val delegate: KeepaliveAlarm,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 }) : KeepaliveAlarm {
    private val lock = Any()
    private val callbacks = linkedMapOf<Any, () -> Unit>()
    private var cancel: (() -> Unit)? = null
    private var deadline = Long.MAX_VALUE
    private var generation = 0L

    override fun schedule(delayMillis: Long, onFire: () -> Unit): (() -> Unit)? {
        val token = Any()
        var previousWaiters: List<() -> Unit> = emptyList()
        var scheduled = true
        synchronized(lock) {
            callbacks[token] = onFire
            val requested = now() + delayMillis
            if (requested < deadline) {
                cancel?.invoke()
                cancel = null
                deadline = requested
                val current = ++generation
                val handle = delegate.schedule(delayMillis) { fire(current) }
                if (handle == null) {
                    scheduled = false
                    callbacks.remove(token)
                    previousWaiters = callbacks.values.toList()
                    callbacks.clear()
                    deadline = Long.MAX_VALUE
                    ++generation
                } else if (generation == current) {
                    cancel = handle
                }
            }
        }
        if (!scheduled) {
            previousWaiters.forEach { it() }
            return null
        }
        return {
            synchronized(lock) {
                callbacks.remove(token)
                if (callbacks.isEmpty()) {
                    ++generation
                    cancel?.invoke()
                    cancel = null
                    deadline = Long.MAX_VALUE
                }
            }
        }
    }

    private fun fire(expected: Long) {
        val pending = synchronized(lock) {
            if (expected != generation) return
            callbacks.values.toList().also {
                callbacks.clear()
                cancel = null
                deadline = Long.MAX_VALUE
                ++generation
            }
        }
        pending.forEach { it() }
    }
}
