package dev.airhand.phone

/**
 * A selected option can change before its price, date or stock does. For example, a blue lamp may briefly show the red lamp's delivery date.
 * Check what changed on the page regardless of the wording.
 */
internal object LateValues {
    const val LIMIT_MS = 2_500L
    const val STEP_MS = 150L
    /** For the planner, when the wait ended without another change. */
    const val SAME = "Only the chosen option changed on the page. Other values are as they were: check that they belong to it."

    private fun texts(view: ScreenView) = view.items.filter { !it.editable }.map { it.text }

    /** How many texts of [now] were not in [old]. */
    private fun fresh(old: ScreenView, now: ScreenView): Int {
        val left = texts(old).toMutableList()
        return texts(now).count { !left.remove(it) }
    }

    private fun samePage(a: ScreenView, b: ScreenView) = a.app == b.app && a.window == b.window && a.dialog == b.dialog

    /** A tap that changed one or two texts of the same page, and no switch: the rest may still come. */
    fun partial(before: ScreenView, after: ScreenView, act: Act): Boolean {
        val item = before.items.singleOrNull { it.ref == (act as? Act.Tap)?.ref } ?: return false
        return samePage(before, after) && !item.editable && item.role != "switch" && item.role != "tab" &&
            texts(before).size == texts(after).size && fresh(before, after) in 0..2 &&
            (fresh(before, after) > 0 || before.items.map { it.selected to it.checked } != after.items.map { it.selected to it.checked })
    }

    /** Reads until something beyond [after] has changed and two reads agree. Null: nothing more changed in time. */
    fun await(after: ScreenView, read: () -> ScreenView?, clock: () -> Long, sleep: (Long) -> Unit): ScreenView? {
        val until = clock() + LIMIT_MS
        var last: ScreenView? = null
        while (clock() < until) {
            sleep(STEP_MS)
            val now = read() ?: return null
            if (!samePage(after, now)) return now
            if (fresh(after, now) > 0 || texts(now).size != texts(after).size) {
                if (last != null && texts(last) == texts(now)) return now
                last = now
            }
        }
        return last
    }
}
