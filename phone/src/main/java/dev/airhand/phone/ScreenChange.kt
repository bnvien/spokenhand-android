package dev.airhand.phone

/**
 * Folding or unfolding during a task swaps the screen under it: the task stops
 * as with Stop, with no final action after the change, and Airhand says why. An open call goes on.
 * Turning the same screen keeps its two sides and is not a change.
 */
internal object ScreenChange {
    const val NOTE = "I stopped because the screen changed."

    /** True when [now] is another screen than [before]: its sides differ by more than 2%, in either orientation. */
    fun switched(before: Pair<Int, Int>?, now: Pair<Int, Int>?): Boolean {
        if (before == null || now == null || before.first <= 0 || before.second <= 0 || now.first <= 0 || now.second <= 0) return false
        val a = listOf(before.first, before.second).sorted()
        val b = listOf(now.first, now.second).sorted()
        return a.zip(b).any { (x, y) -> Math.abs(x - y) * 50 > maxOf(x, y) }
    }

    /**
     * True when an action must not go out: the screen switched, or, for a final action only, either size could not be
     * read, so a change cannot be ruled out. An ordinary step may go on with a size it cannot read.
     */
    fun stops(before: Pair<Int, Int>?, now: Pair<Int, Int>?, final: Boolean): Boolean =
        switched(before, now) || final && (before == null || now == null || before.first <= 0 || before.second <= 0 ||
            now.first <= 0 || now.second <= 0)
}
