package dev.airhand.phone

/**
 * A quick finger from one spot of the screen to another. The planner takes it when the owner, or a sentence they saved, says
 * where to swipe. What it starts from may be too faint to be listed or seen, so neither a control nor a picture is asked for. Nothing
 * here knows a phone, an app or a panel.
 */
internal object Swiping {
    const val PRIVATE = "This page is private or protected, so nothing is swiped on it. If the swipe is not about this page, go Home first."
    const val RETRY = "Try Scroll target null. Back only if clearly meant to close what the last swipe opened."
    const val HELD = "Blocked on a row, slider, switch or final button or in another app. $RETRY"
    const val COVERED = "Another window lies over the page, so no final swipe is made there. Nothing was touched. Use a button of the page."
    const val OWN = "$APP_NAME’s own icon or window is at that spot. Nothing was touched."
    const val ICON = "$APP_NAME’s own icon or window is at that spot. $RETRY"
    const val SHORT = "Too short for a swipe. Nothing was touched."
    const val CUT = "The swipe was cut short by a touch or by Android. Look at the screen."

    fun Act.Swipe.describe() = "from ${from.x},${from.y} to ${to.x},${to.y}"

    /** Start and end in pixels. 0 and 1000 are the first and the last pixel, so a swipe can begin at the very edge. */
    fun pixels(act: Act.Swipe, width: Int, height: Int): List<Int> {
        fun at(part: Int, size: Int) = (part * size / 1000).coerceIn(0, size - 1)
        return listOf(at(act.from.x, width), at(act.from.y, height), at(act.to.x, width), at(act.to.y, height))
    }

    /** Why [act] is not made on [view], or null. Asked before any warning too, so nothing is announced that will not happen. A page
     * that Android gives no picture of stays as closed to it as to a touch by position, which needs the picture. */
    fun refusal(view: ScreenView, act: Act.Swipe, final: Boolean): String? = when {
        view.secret || view.unreadable || view.items.any { it.secret } || view.imageBlock == PictureBlock.PRIVATE ||
            view.imageBlock == PictureBlock.REFUSED -> PRIVATE
        // The page must stand as it was approved, as for a final drag ([Hands.sameApproval]). With a window over it, it never does.
        final && !Hands.sameApproval(view, view) -> COVERED
        else -> null
    }

    /**
     * Whether a swipe that is not final would start where a finger can do something final: on a row of a list (sideways it archives or
     * deletes), on a slider or a switch, or on a button that [AgentGate] knows as final. The controls of the other side of a split
     * screen are not known, so there it would start on one of them. [strips]: see [Scrolling.Guard]. The caller leaves this out where the
     * page does not get the finger, as at Android's own edge.
     */
    fun blocked(view: ScreenView, act: Act.Swipe, width: Int, height: Int, strips: List<List<Int>> = emptyList(), sources: List<RawNode>? = null): String? {
        // The last thousandth belongs to the row that ends there.
        val x = act.from.x.coerceAtMost(999)
        val y = act.from.y.coerceAtMost(999)
        if (view.panes.any { !it.active && x in it.area[0]..it.area[2] && y in it.area[1]..it.area[3] }) return HELD
        val (x1, y1, x2, y2) = pixels(act, width, height)
        val sideways = 2 * kotlin.math.abs(x2 - x1) > kotlin.math.abs(y2 - y1)
        Scrolling.Guard(strips, page = sources).held(view, x, y, !sideways, x1, y1, rows = true)?.let {
            return if (it == Scrolling.Held.ACTIONS) it.reason else HELD
        }
        val under = view.items.filter { it.tappable && it.area.size == 4 && x in it.area[0]..it.area[2] && y in it.area[1]..it.area[3] }
            .minByOrNull { (it.area[2] - it.area[0]) * (it.area[3] - it.area[1]) } ?: return null
        return HELD.takeIf { AgentGate.looksFinal(view, Act.Tap(under.ref)) }
    }
}
