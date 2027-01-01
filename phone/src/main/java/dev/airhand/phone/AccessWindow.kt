package dev.airhand.phone

/** One visible request. No bearer token is retained between calls or across a lock. */
internal class AccessWindow private constructor(
    private val now: () -> Long, private val unlocked: () -> Boolean, val agent: Boolean,
    private val start: Long = now(),
    /** Only a child call has one. A task has no fixed end while it makes progress. */
    private val deadline: Long = Long.MAX_VALUE,
    private val parent: AccessWindow? = null
) {
    constructor(now: () -> Long, unlocked: () -> Boolean) : this(now, unlocked, false)

    private var renewed = now()
    private var waiting = false
    val elapsedMs get() = (now() - start).coerceAtLeast(0)
    val remainingMs get() = (deadline - elapsedMs).coerceAtLeast(0L)
    private var closed = false
    private var cancel: (() -> Unit)? = null

    @Synchronized
    fun active(): Boolean {
        val time = now()
        if (!closed && !visibleWithinDeadline(time)) closed = true
        return !closed
    }

    private fun visibleWithinDeadline(time: Long) = (waiting || time - renewed in 0L until LIFETIME) &&
        (!agent || time - start in 0L until deadline) && unlocked()

    /** A closed agent permit can still report a Stop. This never reopens it. */
    @Synchronized
    fun canReportStop() = closed && agent && visibleWithinDeadline(now())

    /** Only an active, visible agent may renew. No revival after lock, Stop or expiry. */
    @Synchronized
    fun renewAgent(): Boolean {
        if (!agent || !active()) return false
        waiting = false
        renewed = now()
        return active()
    }

    /** Renews the whole task from within a child call that goes on for longer, under the same conditions. */
    fun renewTask(): Boolean = parent?.renewTask() != false && renewAgent()

    /** The task asked the owner something. Their time does not count; a lock and Stop still end it. */
    @Synchronized
    fun waitForOwner() { if (agent && active()) waiting = true }

    /** A speculative call can be cancelled without ending its parent.
     * It can never outlive a lock, Stop or the parent permission. */
    fun child(maxMs: Long? = null): AccessWindow {
        check(agent)
        return AccessWindow(now, ::active, true, start, if (maxMs == null) deadline else minOf(deadline, elapsedMs + maxMs), this)
    }

    @Synchronized
    fun bind(abort: () -> Unit) {
        check(active() && cancel == null)
        cancel = abort
    }

    @Synchronized
    fun unbind() { cancel = null }

    fun close() {
        val callback = synchronized(this) {
            closed = true
            cancel.also { cancel = null }
        }
        callback?.invoke()
    }

    companion object {
        const val LIFETIME = 120_000L
        fun agent(now: () -> Long, visibleAndUnlocked: () -> Boolean) =
            AccessWindow(now, visibleAndUnlocked, true)
    }
}
