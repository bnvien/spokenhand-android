package dev.airhand.phone

/**
 * A small panel of the system over the app, such as the one after a volume key or a handle that is always at the edge of the
 * screen. The app underneath stays the screen, and the panel's controls join it. Decided by what the window is and does, never by a name or a title:
 * a system window in front, that does not take the input focus, covers a small part of the screen, was read whole, and
 * neither shows words nor has a field. A question needs words to ask it, so a window with words is not passing: it is the
 * screen or a dialog in front, as before. Anything uncertain counts as in front.
 */
internal object PassingPanel {
    /** The longest wait for a panel to close when a finger has to touch what lies under it. */
    const val WAIT = 4_000L
    const val STEP = 100L
    /** How long a missing control may take to come back, as for a named step ([AgentLoop]). */
    const val LATE = 1_500L
    const val IN_WAY = "A small system panel covers that spot and did not close. Nothing was touched."

    /** [input]: the window has the input focus, so it waits for the person. */
    fun passing(system: Boolean, input: Boolean, bounds: List<Int>, root: RawNode?, width: Int, height: Int): Boolean {
        if (!system || input || root == null || root.mayHoldSecret || bounds.size != 4) return false
        val area = (bounds[2] - bounds[0]).toLong() * (bounds[3] - bounds[1])
        if (area <= 0 || area * 10 >= width.toLong() * height * 3) return false
        val nodes = ScreenReader.walk(root).filter { it.visible }.toList()
        // Nothing to see yet, or a window that shows words: an icon's name is a description, not shown text.
        return nodes.any { it.clickable || it.desc.isNotBlank() } && nodes.none { it.field || it.text.any(Char::isLetter) }
    }

    private fun meets(a: List<Int>, b: List<Int>) = a.size == 4 && b.size == 4 &&
        a[0] <= b[2] && b[0] <= a[2] && a[1] <= b[3] && b[1] <= a[3]

    /** A panel lies over some of [area] (thousandths). */
    fun covers(view: ScreenView, area: List<Int>) = view.panels.any { meets(it, area) }

    /** One panel lies over all of [area]. Only then can Android have stopped listing the control there because of it. */
    private fun hides(view: ScreenView, area: List<Int>) = area.size == 4 && view.panels.any {
        it.size == 4 && it[0] <= area[0] && it[1] <= area[1] && it[2] >= area[2] && it[3] >= area[3] }

    /** A place that must be free. [whole]: a control was hidden there, so only a panel over all of it is in the way. */
    class Spot(val area: List<Int>, val whole: Boolean = false)
    fun covers(view: ScreenView, spot: Spot) = if (spot.whole) hides(view, spot.area) else covers(view, spot.area)

    fun centre(area: List<Int>) = if (area.size != 4) area else
        ((area[0] + area[2]) / 2).let { x -> ((area[1] + area[3]) / 2).let { y -> listOf(x, y, x, y) } }

    /**
     * The place in the app that must be free of a panel before [act], planned on [view], may go on. Null when the step is
     * meant for the panel the planner saw, or chooses a free place itself. A control's own action works under a panel, so
     * the others wait only when Android stopped listing the control on the [fresh] screen because the panel hides all of it.
     */
    fun spot(act: Act, view: ScreenView, fresh: ScreenView): Spot? = when (act) {
        is Act.TapAt -> listOf(act.x, act.y, act.x, act.y).takeUnless { covers(view, it) }?.let { Spot(it) }
        is Act.Swipe -> listOf(act.from.x, act.from.y, act.from.x, act.from.y).takeUnless { covers(view, it) }?.let { Spot(it) }
        // Only the place the finger will touch counts, where the control is now.
        is Act.LongPress -> meant(act, view)?.let { ScreenReader.shifted(it, fresh) ?: it }?.area?.let { Spot(centre(it)) }
        is Act.Zoom -> listOf(200, 200, 800, 800).takeUnless { covers(view, it) }?.let { Spot(it) }
        else -> meant(act, view)?.takeIf { ScreenReader.shifted(it, fresh) == null && hides(fresh, it.area) }?.let { Spot(it.area, whole = true) }
    }

    /** The app's control that [act] names on [view]. */
    private fun meant(act: Act, view: ScreenView): ScreenItem? {
        val ref = when (act) {
            is Act.Tap -> act.ref
            is Act.LongPress -> act.ref
            is Act.Type -> act.ref
            is Act.Copy -> act.ref
            is Act.Paste -> act.ref
            is Act.Place -> act.ref
            is Act.Scroll -> act.ref
            else -> null
        } ?: return null
        return view.items.firstOrNull { it.ref == ref && !it.passing }
    }

    /**
     * The control [act] is meant for is not on the same page now, and nothing else of its kind stands at its place, as while
     * a page is still opening. It is worth another look. On another page or with a changed control it is not.
     */
    fun missing(act: Act, view: ScreenView, fresh: ScreenView): Boolean {
        val old = meant(act, view) ?: return false
        return fresh.app == view.app && fresh.window == view.window && fresh.dialog == view.dialog &&
            ScreenReader.shifted(old, fresh) == null && fresh.items.none { it.role == old.role && it.area == old.area }
    }

    /** Looks again until nothing is [covered], at most [limit]. Null when a look fails, [active] ends or time is up. */
    fun <T : Any> await(first: T, covered: (T) -> Boolean, look: () -> T?, active: () -> Boolean,
                        now: () -> Long, sleep: (Long) -> Unit, limit: Long = WAIT): T? {
        val until = now() + limit
        var seen = first
        while (covered(seen)) {
            if (!active() || now() >= until) return null
            sleep(STEP)
            if (!active()) return null
            seen = look() ?: return null
        }
        return seen
    }
}
