package dev.airhand.phone

/** One choice per install. A new choice never authorizes writes queued under an earlier one. */
internal class DiagnosticCopies(
    private val clock: () -> Long,
    savedUntil: Long? = null,
    /** How long the files already made stay. Null on the first start after an update from a version without it. */
    savedKeep: Keep? = null,
    private val saveKeep: (Keep) -> Unit = {},
    private val save: (Long) -> Unit = {}
) {
    class Window(val until: Long)
    private var window: Window?

    /**
     * Copies made from [since] on are deleted at [until], the end of the owner's latest choice. Those of each choice before it, in [past],
     * the oldest first, go at that choice's own end, and any still older ones at [earlier]. Turning copies off early changes no time.
     */
    data class Keep(val since: Long, val until: Long, val earlier: Long, val past: List<Period> = emptyList())
    data class Period(val since: Long, val until: Long)
    private var keep: Keep

    init {
        val now = clock()
        window = savedUntil?.takeIf { it > now }?.let(::Window)
        // Persist zero too: copies are off until the owner chooses a time.
        if (savedUntil == null || savedUntil != 0L && window == null) save(0L)
        // Copies from before this was kept belong to the choice that is still running. With none running, their time is over.
        keep = savedKeep ?: (window?.until ?: 0L).let { Keep(0L, it, it) }.also(saveKeep)
    }

    /** The period the owner chose for a copy made at [addedMillis] is over. */
    @Synchronized fun expired(addedMillis: Long) = clock() >= if (addedMillis >= keep.since) keep.until
        else keep.past.lastOrNull { addedMillis >= it.since }?.until ?: keep.earlier

    @Synchronized fun active(): Window? {
        val current = window ?: return null
        if (clock() < current.until) return current
        disable()
        return null
    }

    @Synchronized fun enable(days: Int) {
        require(days in periods)
        val now = clock()
        val until = now + days * DAY
        val past = keep.past + Period(keep.since, keep.until)
        // Copies of a choice that is over can lie there until the next cleanup, so it is forgotten only with everything before it.
        keep = Keep(now, until, keep.earlier, if (keep.earlier > now) past else past.dropWhile { it.until <= now }).also(saveKeep)
        save(until)
        window = Window(until)
    }

    @Synchronized fun disable() {
        window = null
        save(0L)
    }

    companion object {
        const val DAY = 86_400_000L
        val periods = listOf(1, 7, 30)
        /** [Keep.past] as it is stored. */
        fun write(past: List<Period>) = past.joinToString(" ") { "${it.since}-${it.until}" }
        fun read(past: String) = past.split(' ').filter { it.isNotEmpty() }.map { one -> one.split('-').let { Period(it[0].toLong(), it[1].toLong()) } }
    }
}
