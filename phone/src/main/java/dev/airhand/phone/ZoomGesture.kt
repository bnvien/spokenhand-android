package dev.airhand.phone

/** Two simultaneous, mirrored strokes in a clear part of the page.
 * The planner chooses the scale direction only. No free-form points or single-finger fallback. */
internal object ZoomGesture {
    data class Stroke(val x: Int, val start: Int, val end: Int, val endX: Int = x)
    data class Pair(val upper: Stroke, val lower: Stroke)

    /** A large change in the active window that holds for another frame. A dot is too small, a video keeps changing. Without [confirm] any large change
     * counts, also of a page that still moves. */
    fun changed(before: ScreenView, after: ScreenView, confirm: ((Long) -> FrameStamp?)?): Boolean {
        val first = before.frame ?: return false
        val next = after.frame ?: return false
        val (w, h) = first.size ?: return false
        if (w <= 0 || h <= 0 || next.size != first.size || !PreciseScroll.samePage(before, after) || before.front != after.front || confirm != null && (first.late || next.late) ||
            before.pictureBlock != null || after.pictureBlock != null || next.at <= first.at) return false
        val (l, t, r, b) = if (before.front.size == 4) ScreenShot.thousandths(before.front, w, h) else PreciseScroll.pane(before)
        val grid = next.colours()
        val side = kotlin.math.sqrt(grid.size.toDouble()).toInt()
        if (side == 0 || side * side != grid.size) return false
        fun centre(cell: Int) = (cell * 1000 + 500) / side
        val page = grid.indices.filter { centre(it % side) in l until r && centre(it / side) in t until b }
        fun differences(frame: FrameStamp): Int {
            val other = frame.colours()
            return page.count { i -> (0..16 step 8).any { kotlin.math.abs((grid[i] shr it and 255) - (other[i] shr it and 255)) > 24 } }
        }
        // At least 10% changed by the gesture, at most 1% still moving one capture interval later.
        if (page.isEmpty() || first.colours().size != grid.size || differences(first) * 10 < page.size) return false
        if (confirm == null) return true
        val earliest = next.at + TaskFrames.INTERVAL
        val held = confirm(earliest) ?: return false
        return held.at >= earliest && held.size == first.size && !held.late && held.ticket?.blocked == null &&
            held.colours().size == grid.size && differences(held) * 100 <= page.size
    }

    fun plan(view: ScreenView, direction: ZoomDirection, w: Int, h: Int, slop: Int): Pair? {
        if (w < 100 || h < 100 || slop <= 0 || view.unreadable) return null
        // The same app window can survive rotation with different controls under the pinch.
        view.frame?.size?.let { if (it != (w to h)) return null }
        // On a split screen the page is one side of it, also where the two sides differ too much in size to count as panes ([Panes.split]).
        val (left, top, right, bottom) = view.front.takeIf { it.size == 4 }?.let { listOf(maxOf(it[0], 0), maxOf(it[1], 0), minOf(it[2], w), minOf(it[3], h)) }
            ?: PreciseScroll.pane(view).let { listOf(it[0] * w / 1000, it[1] * h / 1000, it[2] * w / 1000, it[3] * h / 1000) }
        val radius = minOf(right - left, bottom - top)
        val inner = radius * 7 / 100
        val outer = radius * 19 / 100
        if (inner < 2 * slop || outer - inner < 3 * slop) return null
        val controls = view.items.filter {
            it.editable || it.checked != null || it.role in setOf("button", "slider", "switch") ||
                it.tappable && !it.scrollable && it.role != "image"
        }
        if (controls.any { it.area.size != 4 }) return null
        // Keep the full span a pinch needs. If a panel blocks it, try across the page above or below it.
        for (across in listOf(false, true)) for (offset in listOf(50, 45, 55, 35, 65, 25, 75)) {
            val x = left + (right - left) * (if (across) 50 else offset) / 100
            val y = top + (bottom - top) * (if (across) offset else 50) / 100
            val dx = slop + if (across) outer else 0
            val dy = slop + if (across) 0 else outer
            if (controls.any {
                val (l, t, r, b) = it.area
                x in (l * w / 1000 - dx)..(r * w / 1000 + dx) && y in (t * h / 1000 - dy)..(b * h / 1000 + dy)
            }) continue
            fun stroke(sign: Int): Stroke {
                val from = sign * if (direction == ZoomDirection.IN) inner else outer
                val to = sign * if (direction == ZoomDirection.IN) outer else inner
                return if (across) Stroke(x + from, y, y, x + to) else Stroke(x, y + from, y + to)
            }
            return Pair(stroke(-1), stroke(1))
        }
        return null
    }
}
