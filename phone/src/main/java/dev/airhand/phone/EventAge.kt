package dev.airhand.phone

/**
 * When each window first appeared in the window list, in uptime milliseconds, from window-added events.
 * A window that was already there when Airhand started listening has no time.
 */
internal class WindowAges {
    private val seen = LinkedHashMap<Int, Long>()

    @Synchronized fun added(id: Int, at: Long) {
        if (at <= 0L) return
        seen.putIfAbsent(id, at)
        while (seen.size > LIMIT) seen.remove(seen.keys.first())
    }

    @Synchronized fun removed(id: Int) { seen.remove(id) }

    @Synchronized fun at(id: Int): Long? = seen[id]

    private companion object { const val LIMIT = 256 }
}

/** Whether the last activity event can name a window that does not name itself. */
internal object EventAge {
    /** An activity's window and its state event arrive close together, in either order. */
    const val MARGIN_MS = 300L

    /** True only when both times are known and the event came well before the window: it is about an earlier window. */
    fun stale(eventAt: Long?, windowAt: Long?): Boolean =
        eventAt != null && eventAt > 0L && windowAt != null && eventAt < windowAt - MARGIN_MS

    /**
     * Beyond this, the event is about an earlier screen, such as the activity a dialog opened over (2.5 s in the Lab2
     * Clock picker). Between [MARGIN_MS] and this, it could also be a new activity whose window was listed late, which
     * never happened in the lab: its name is then unknown.
     */
    const val EARLIER_MS = 1_000L

    fun earlier(eventAt: Long?, windowAt: Long?): Boolean =
        stale(eventAt, windowAt) && eventAt!! < windowAt!! - EARLIER_MS
}
