package dev.airhand.phone

/** Two simultaneous, mirrored vertical strokes around the centre of the content.
 * The planner chooses the scale direction only. No free-form points or single-finger fallback. */
internal object ZoomGesture {
    data class Stroke(val x: Int, val start: Int, val end: Int)
    data class Pair(val upper: Stroke, val lower: Stroke)

    fun plan(view: ScreenView, direction: ZoomDirection, w: Int, h: Int, slop: Int): Pair? {
        if (w < 100 || h < 100 || slop <= 0 || view.unreadable) return null
        // The same app window can survive rotation with different controls under the pinch.
        view.frame?.size?.let { if (it != (w to h)) return null }
        // On a split screen the page is one side of it, also where the two sides differ too much in size to count as panes ([Panes.split]).
        val (left, top, right, bottom) = view.front.takeIf { it.size == 4 }?.let { listOf(maxOf(it[0], 0), maxOf(it[1], 0), minOf(it[2], w), minOf(it[3], h)) }
            ?: PreciseScroll.pane(view).let { listOf(it[0] * w / 1000, it[1] * h / 1000, it[2] * w / 1000, it[3] * h / 1000) }
        val centre = (top + bottom) / 2
        val radius = minOf(right - left, bottom - top)
        val inner = radius * 7 / 100
        val outer = radius * 19 / 100
        if (inner < 2 * slop || outer - inner < 3 * slop) return null
        val controls = view.items.filter {
            it.editable || it.checked != null || it.role in setOf("button", "slider", "switch") ||
                it.tappable && !it.scrollable && it.role != "image"
        }
        if (controls.any { it.area.size != 4 }) return null
        // A selected place in the middle of one side can cover the first three.
        val x = listOf(50, 45, 55, 35).map { left + (right - left) * it / 100 }.firstOrNull { x ->
            controls.none {
                val (l, t, r, b) = it.area
                x in (l * w / 1000 - slop)..(r * w / 1000 + slop) &&
                    t * h / 1000 - slop <= centre + outer && b * h / 1000 + slop >= centre - outer
            }
        } ?: return null
        fun stroke(sign: Int): Stroke {
            val near = centre + sign * inner
            val far = centre + sign * outer
            return if (direction == ZoomDirection.IN) Stroke(x, near, far) else Stroke(x, far, near)
        }
        return Pair(stroke(-1), stroke(1))
    }
}
