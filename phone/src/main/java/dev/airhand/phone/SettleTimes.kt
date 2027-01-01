package dev.airhand.phone

/** Scripted lab runs only. Milliseconds from the start of the action, including events during dispatch.
 * Neither observations nor their signatures cross this boundary. */
internal class SettleTimes(private val start: Long) {
    enum class Mark {
        // BEGIN is actedAt. REACTION_END is the end of polling, even on timeout.
        FINAL, LIGHT, BEGIN, REACTION_END, FALLBACK,
        FINAL_READ_US, FINAL_GAP_US,
        WINDOW, STATE, CLICK, SCROLL, CONTENT, OTHER,
        // READ and END are paired. The following subsets of END describe the comparison.
        // MOVED includes a change to the number or order of rectangles.
        READ, END, EMPTY, ORIGINAL, REPEAT, MOVED, SWITCH, ACTIONABLE, WINDOW_GUARD,
        // The read that ended settling, or the first dropped sample on overflow.
        STABLE, QUIET, STILL, DEADLINE, TRUNCATED
    }

    private val marks = mutableMapOf<Mark, MutableList<Long>>()

    // Events arrive from the service thread while another thread reads the screen.
    @Synchronized fun at(mark: Mark, time: Long) {
        if (time < start) return
        val list = marks.getOrPut(mark) { mutableListOf() }
        if (list.size < 96) list.add(time - start)
        else marks.getOrPut(Mark.TRUNCATED) { mutableListOf(time - start) }
    }

    /** Durations in microseconds. Recorded only after the dispatch to keep the gap small. */
    @Synchronized fun finalClick(startNs: Long, endNs: Long, clickNs: Long) {
        marks[Mark.FINAL_READ_US] = mutableListOf((endNs - startNs) / 1_000)
        marks[Mark.FINAL_GAP_US] = mutableListOf((clickNs - endNs) / 1_000)
    }

    @Synchronized fun snapshot(): Map<String, List<Long>> =
        marks.entries.associate { (mark, times) -> mark.name.lowercase() to times.toList() }
}
