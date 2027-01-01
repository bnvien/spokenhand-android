package dev.airhand.phone

import kotlin.math.abs

/** Screen coordinates in thousandths, like ScreenItem.area. Positive error needs an upward drag. */
internal object PreciseScroll {
    private val screen = listOf(0, 0, 1000, 1000)

    fun pane(view: ScreenView) = view.panes.firstOrNull { it.active }?.area ?: screen

    fun samePage(before: ScreenView, now: ScreenView) =
        before.app == now.app && before.window == now.window && before.dialog == now.dialog &&
            before.keyboard == now.keyboard && !now.unreadable && pane(before) == pane(now) &&
            (before.frame?.size == null || now.frame?.size == null || before.frame.size == now.frame.size)

    /** Refs are frame-local and list views recycle their Android IDs. Never follow a bare ID or
     * choose the closest of several identical labels. A newly visible duplicate also ends tracking. */
    fun follow(item: ScreenItem, before: ScreenView, now: ScreenView): ScreenItem? {
        if (!samePage(before, now) || item.secret || item.truncated ||
            item.text.isBlank() && item.hint.isBlank()) return null
        fun unique(view: ScreenView) = view.items.singleOrNull {
            !it.secret && !it.truncated && it.role == item.role && it.id == item.id &&
                it.text == item.text && it.hint == item.hint && it.overlay == item.overlay &&
                it.rowInfo == item.rowInfo
        }
        if (unique(before) != item) return null
        return unique(now)
    }

    data class Position(val viewport: List<Int>, val actual: Int, val goal: Int) {
        val error get() = actual - goal
    }

    fun position(view: ScreenView, item: ScreenItem, alignment: Alignment): Position? {
        val a = item.area
        if (a.size != 4 || a[0] >= a[2] || a[1] >= a[3]) return null
        val pane = pane(view)
        val x = (a[0] + a[2]) / 2
        val y = (a[1] + a[3]) / 2
        // Prefer the innermost visible vertical list enclosing this item, including a nested pane.
        val list = view.items.filter { parent ->
            val b = parent.area
            parent.ref != item.ref && parent.scrollable && parent.enabled && parent.axis != "horizontal" &&
                parent.overlay == item.overlay && b.size == 4 && x in b[0] until b[2] && y in b[1] until b[3] &&
                b[0] <= a[0] + 3 && b[2] >= a[2] - 3
        }.minByOrNull { it.area[3] - it.area[1] }?.area ?: pane
        val left = maxOf(pane[0], list[0])
        val right = minOf(pane[2], list[2])
        val top = maxOf(pane[1], list[1], 60)
        val bottom = minOf(pane[3], list[3], 920)
        if (left >= right || top >= bottom || x !in left until right || a[3] <= top || a[1] >= bottom) return null
        val viewport = listOf(left, top, right, bottom)
        return when (alignment) {
            Alignment.TOP -> Position(viewport, a[1], top)
            Alignment.CENTER -> Position(viewport, y, ((pane[1] + pane[3]) / 2).coerceIn(top, bottom))
            Alignment.BOTTOM -> Position(viewport, a[3], bottom)
        }
    }

    /** Give the planner overlap evidence for counting. Ignore fixed headers and clipped edges.
     * Report motion only where two or more distinct labels agree to within 1% of the screen. */
    fun report(act: Act.ScrollBy, before: ScreenView, after: ScreenView): String {
        val pane = pane(before)
        val movement = before.items.mapNotNull { old ->
            if (old.scrollable || old.editable || old.area.size != 4) return@mapNotNull null
            val now = follow(old, before, after) ?: return@mapNotNull null
            val a = old.area
            val b = now.area
            if (b.size != 4 || abs(a[0] - b[0]) > 10 || abs((a[3] - a[1]) - (b[3] - b[1])) > 10)
                return@mapNotNull null
            val delta = a[1] - b[1]
            if (abs(delta) < 5) null else now.text.ifBlank { now.hint } to (delta to now.ref)
        }.groupBy({ it.first }, { it.second }).values.mapNotNull { it.singleOrNull() }
        // All rows must move the same way and be within 1% of one another. A row halfway
        // between two conflicting groups must not combine them into a false majority.
        val groups = movement.map { it.first }.distinct().map { low ->
            movement.filter { (dy, _) -> (dy > 0) == (low > 0) && dy in low..(low + 10) }
        }
        val largest = groups.maxOfOrNull { it.size }
        val cluster = groups.singleOrNull { it.size == largest }.orEmpty()
        val observed = if (cluster.size >= 2 && cluster.size * 2 > movement.size && pane[3] > pane[1]) {
            val dy = cluster.sumOf { it.first } / cluster.size
            val direction = if (dy > 0) Direction.DOWN else Direction.UP
            "Estimated $direction ${abs(dy) * 100 / (pane[3] - pane[1])}% from overlapping refs ${cluster.take(4).map { it.second }}."
        } else "Distance unverified. Check overlap."
        return "Requested ${act.direction} ${act.percent}%. $observed Do not repeat a single amount request."
    }

    fun report(act: Act.Place, before: ScreenView, after: ScreenView): String {
        val original = before.items.singleOrNull { it.ref == act.ref }
        val now = original?.let { follow(it, before, after) }
        val pos = now?.let { position(after, it, act.alignment) }
            ?: return "Position unverified. Item missing, ambiguous or screen changed. Check the current screen."
        return "Current ref ${now.ref}, bounds ${now.area}. ${act.alignment} at ${pos.actual}, requested ${pos.goal} " +
            "(screen thousandths, error ${abs(pos.error)}). Check placement. Do not repeat if blocked."
    }
}
