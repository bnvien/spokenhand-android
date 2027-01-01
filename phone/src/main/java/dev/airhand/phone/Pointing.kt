package dev.airhand.phone

/** A control that answers a question, with Airhand's own words for it. [item] is where it was last seen. */
internal data class Pointed(val item: ScreenItem, val label: String)

/** Marks for "Where is it?" and "How do I do it?". Nothing here touches the screen. */
internal object Pointing {
    const val MOST = 3
    /** Shown while a pointing answer is chosen and checked. The model's words for a mark are never shown. */
    const val STATUS = "Finding the control"

    /** The marks of one answer and the answer itself. Without a Finish, the labels are the answer. */
    fun answer(batch: Decision): Pair<List<Act.Point>, Act.Finish> {
        val steps = listOf(batch) + batch.following
        val points = steps.mapNotNull { it.act as? Act.Point }
        return points to (steps.last().act as? Act.Finish ?: Act.Finish(points.joinToString(". ") { it.label }, "The marked control"))
    }

    /** Airhand's own name for the mark at [index]. The answer says what it is. */
    fun label(index: Int) = "$APP_NAME ${index + 1}"

    private fun name(item: ScreenItem) = item.text.ifBlank { item.hint }

    /** What sets a control apart on its page: the heading above it and the nearest other labels before and after it. */
    fun surroundings(item: ScreenItem, view: ScreenView): Map<String, String> {
        val rows = view.items.filterNot { it.secret || it.truncated }
        val at = rows.indexOfFirst { it.ref == item.ref }
        if (at < 0) return emptyMap()
        val own = name(item)
        fun other(it: ScreenItem) = name(it).isNotBlank() && name(it) != own
        val before = rows.subList(0, at).asReversed()
        return buildMap {
            before.firstOrNull { it.role == "heading" && other(it) }?.let { put("section", name(it).take(100)) }
            before.firstOrNull(::other)?.let { put("previous", name(it).take(100)) }
            rows.drop(at + 1).firstOrNull(::other)?.let { put("next", name(it).take(100)) }
        }
    }

    /** Why the check could not tell this control from another, or null. Then the model asks or looks again. */
    fun problem(item: ScreenItem, view: ScreenView): String? {
        val (l, t, r, b) = item.area.takeIf { it.size == 4 } ?: return CUT
        if (item.ref in view.cut || item.truncated || r <= l || b <= t) return CUT
        if (item.passing || view.otherInFront && item.overlay) return OTHER_APP
        fun same(other: ScreenItem) = other.ref != item.ref && other.role == item.role && other.text == item.text &&
            other.hint == item.hint && other.id == item.id && other.checked == item.checked && other.enabled == item.enabled
        val near = surroundings(item, view)
        return TWINS.takeIf { view.items.any { same(it) && surroundings(it, view) == near } }
    }

    private const val CUT = "That control is cut off. Bring it fully into view first."
    private const val OTHER_APP = "That control is in another app's window. Point only at this app's own controls."
    private const val TWINS = "Two controls here look the same. Ask which one the person means."

    /** The same control after the page scrolled or was laid out again. Never a guess between two that look the same. */
    fun find(old: ScreenItem, view: ScreenView): ScreenItem? {
        val same = view.items.filter { it.deviceLabel == old.deviceLabel && it.role == old.role && it.text == old.text && it.hint == old.hint && it.id == old.id &&
            !it.secret && it.area.size == 4 }
        return if (old.text.isBlank() && old.hint.isBlank() && old.id.isBlank()) null else same.singleOrNull()
            ?: same.singleOrNull { it.area.zip(old.area).all { (a, b) -> kotlin.math.abs(a - b) <= 3 } }
    }

    /** In screen pixels. Each mark carries Airhand's own label, so no words of the model or the page are drawn. */
    fun marks(points: List<Pointed>, width: Int, height: Int) = points.mapIndexed { i, (item, _) ->
        val (l, t, r, b) = item.area
        Mark(Box(l * width / 1000, t * height / 1000, r * width / 1000, b * height / 1000), label(i),
            circle = r - l < 300, id = "point-$i")
    }
}

/**
 * Keeps marks on their controls until the person touches the screen or speaks, or the control is gone. A touch that
 * scrolls is not an answer, so the marks follow the list. All calls are on one thread. [read] looks again and
 * answers later on that thread, with the size of the screen. What it reads stays on the phone.
 * Marks belong to the window they were found in. Nothing is drawn before a fresh look finds them there, and another
 * window, a private page or an unreadable one ends them at once. Only the same window gets a second look.
 */
internal class MarkKeeper(
    found: List<Pointed>, private val start: ScreenView,
    private val read: ((ScreenView?, Pair<Int, Int>) -> Unit) -> Unit,
    private val later: (Long, () -> Unit) -> Unit,
    private val show: (LiveEvent) -> Unit, private val gone: () -> Unit
) {
    enum class Ended { CLEARED, TOUCH, CLICK, SPOKE, NEW_REQUEST, SESSION_END, TIME, NO_LOOK, UNREADABLE, OTHER_APP, OTHER_WINDOW, DIALOG, NOT_FOUND, NOT_FOUND_PARTIAL }

    private var points = found
    private var reading = false
    private var again = false
    private var scrolls = 0
    private var missed = false
    /** Why the marks ended, for the log. Never anything from the screen. */
    var why = Ended.CLEARED
        private set
    val active get() = points.isNotEmpty()

    init { if (active) look() }

    /** Something on the screen changed. The overlay lets the marks fade unless new places arrive in time. */
    fun moved(scrolled: Boolean = false) {
        if (!active) return
        if (scrolled) scrolls++
        if (reading) { again = true; return }
        show(LiveEvent.ScreenChanged)
        look()
    }

    private fun look() {
        reading = true
        read { view, size -> placed(view, size) }
    }

    private fun placed(view: ScreenView?, size: Pair<Int, Int>) {
        reading = false
        if (!active) return
        val elsewhere = when {
            view == null -> Ended.NO_LOOK
            view.unreadable -> Ended.UNREADABLE
            view.app != start.app -> Ended.OTHER_APP
            view.window != start.window -> Ended.OTHER_WINDOW
            else -> null
        }
        if (elsewhere != null) return clear(elsewhere)
        // The dialog flag is not compared: a window still sliding in counts as a dialog, so the look that found the
        // control can differ from every later one. A real dialog in front hides the control, and then it is not found.
        val found = points.mapNotNull { point -> Pointing.find(point.item, view!!)?.let { point.copy(item = it) } }
        if (found.isEmpty() && !missed) {
            // The same window can be empty for a moment while it is laid out again. Look once more before the marks fade.
            missed = true
            again = false
            return later(AGAIN_MS) { moved() }
        }
        missed = false
        points = found
        if (!active) return end(when {
            view!!.dialog != start.dialog -> Ended.DIALOG
            view.partial -> Ended.NOT_FOUND_PARTIAL
            else -> Ended.NOT_FOUND
        })
        show(LiveEvent.Marks(Pointing.marks(points, size.first, size.second)))
        if (again) later(BETWEEN_MS) { if (again) { again = false; moved() } }
    }

    /** A finger landed. Wait a moment to see whether it scrolls. */
    fun touched() {
        val before = scrolls
        later(TOUCH_MS) { if (scrolls == before) clear(Ended.TOUCH) }
    }

    fun clear(reason: Ended = Ended.CLEARED) {
        if (!active) return
        points = emptyList()
        end(reason)
    }

    private fun end(reason: Ended) {
        why = reason
        show(LiveEvent.Marks(emptyList()))
        gone()
    }

    companion object {
        const val TOUCH_MS = 400L
        const val BETWEEN_MS = 120L
        /** With the second look still inside the overlay's half second. */
        const val AGAIN_MS = 250L
    }
}
