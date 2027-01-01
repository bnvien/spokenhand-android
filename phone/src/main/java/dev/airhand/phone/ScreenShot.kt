package dev.airhand.phone

/** Which windows make up the picture. Free of Android types so it can be tested. */
internal object ScreenShot {
    fun thousandths(b: List<Int>, width: Int, height: Int) = listOf(b[0].coerceIn(0, width) * 1000 / width,
        b[1].coerceIn(0, height) * 1000 / height, b[2].coerceIn(0, width) * 1000 / width, b[3].coerceIn(0, height) * 1000 / height)

    /**
     * The read app and dialog windows to draw, front to back, by id. A side of a split screen that may not be read,
     * with every window over it alone, is left out, so none of its pixels go anywhere.
     */
    fun layout(windows: List<Pair<Int, List<Int>>>, panes: List<Pane>, width: Int, height: Int): List<Int> {
        val hidden = panes.filter { !it.readable }.map { it.area }
        val active = panes.filter { it.active }.map { it.area }
        fun overlaps(a: List<Int>, b: List<Int>) = a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3]
        return windows.filter { (_, bounds) ->
            val box = thousandths(bounds, width, height)
            hidden.none { overlaps(box, it) && active.none { a -> overlaps(box, a) } }
        }.map { it.first }
    }
}

/** Local capture uptime and a small colour grid. Ignore minor noise, a caret or a tiny spinner. */
internal class FrameStamp(val at: Long, private val samples: IntArray, val size: Pair<Int, Int>? = null,
                          val ticket: PictureGuard.Ticket? = null,
                          /** Something on the screen moved after the controls were read and before this picture was taken. */
                          val late: Boolean = false,
                          /** Where the picture is painted black, in thousandths ([Blackout]). */
                          private val black: List<List<Int>> = emptyList()) {
    fun withTicket(current: PictureGuard.Ticket) = FrameStamp(at, samples, size, current, late, black)
    fun late() = FrameStamp(at, samples, size, ticket, true, black)
    /** All of [area] is painted black in the picture. */
    fun blackens(area: List<Int>) = area.size == 4 && black.any { it[0] <= area[0] && it[1] <= area[1] && it[2] >= area[2] && it[3] >= area[3] }
    /** The picture does not show what is around this spot: a fingertip away it is painted black. */
    fun hides(x: Int, y: Int) = black.any { x in it[0] - NEAR..it[2] + NEAR && y in it[1] - NEAR..it[3] + NEAR }
    /** The colour grid, for [PageLoad] on the phone only. */
    fun colours() = samples
    private companion object { const val NEAR = 30 }
}
