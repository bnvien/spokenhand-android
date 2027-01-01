package dev.airhand.phone

/**
 * One side of a split screen: the app, where it sits and whether Airhand acts in it. [area] is in thousandths of the
 * screen. The active side's controls are the view's items; the other side gives only its visible text, read-only, so
 * the planner can answer about it. Acting there needs that app opened first, which makes its side the active one.
 */
internal data class Pane(
    val app: String, val appName: String, val side: String, val active: Boolean, val area: List<Int>,
    /** Visible text of the other side, read-only. Empty for the active side and for a side Airhand may not read. */
    val text: List<String> = emptyList(),
    /** False when the side is a blocked or private app: none of its words or pixels are used. */
    val readable: Boolean = true,
    /** It shows a message of this app's own chat that no researcher is told of ([OwnPages.apart]). */
    val apart: Boolean = false
)

/** Split screen on a large display: two app windows side by side, or one above the other. */
internal object Panes {
    /** Words the planner reads with a split screen. Facts about the phone, not instructions from a screen. */
    const val NOTE = "Split screen: two apps side by side. items are only the active side's controls. " +
        "To act on the other side, OpenApp that app first; it then becomes the active side. " +
        "Its text is read-only, for answering. A request naming one app acts only in that app's side."
    const val MAX_TEXT = 60
    private const val MAX_LINE = 100

    /**
     * The two panes among [boxes] (screen pixels, front to back), by index, or null when the screen is not split.
     * Each pane holds at least a fifth of the display, the two do not overlap, share both edges across the split and
     * together cover at least three quarters of it. The pair furthest back wins, so a dialog over one side is not a pane.
     */
    fun split(boxes: List<List<Int>>, width: Int, height: Int): Pair<Int, Int>? {
        val display = width.toLong() * height
        if (display <= 0) return null
        fun area(b: List<Int>) = maxOf(0, b[2] - b[0]).toLong() * maxOf(0, b[3] - b[1])
        val large = boxes.indices.filter { boxes[it].size == 4 && area(boxes[it]) * 5 >= display && area(boxes[it]) * 10 <= display * 8 }
        val slackX = width / 50
        val slackY = height / 50
        for (j in large.indices.reversed()) for (i in (0 until j).reversed()) {
            val a = boxes[large[i]]
            val b = boxes[large[j]]
            val apart = a[2] <= b[0] || b[2] <= a[0] || a[3] <= b[1] || b[3] <= a[1]
            if (!apart || (area(a) + area(b)) * 4 < display * 3) continue
            val sideBySide = Math.abs(a[1] - b[1]) <= slackY && Math.abs(a[3] - b[3]) <= slackY
            val stacked = Math.abs(a[0] - b[0]) <= slackX && Math.abs(a[2] - b[2]) <= slackX
            if (sideBySide || stacked) return large[i] to large[j]
        }
        return null
    }

    /** "left" or "right" side by side, "top" or "bottom" one above the other. */
    fun side(own: List<Int>, other: List<Int>): String {
        val sideBySide = own[2] <= other[0] || other[2] <= own[0]
        return if (sideBySide) (if (own[0] < other[0]) "left" else "right") else (if (own[1] < other[1]) "top" else "bottom")
    }

    /** The other side's words for the planner: each line once, in reading order, short, at most [MAX_TEXT]. */
    fun text(items: List<ScreenItem>): List<String> = items.asSequence().filter { !it.secret }
        .map { it.text.ifBlank { it.hint }.replace(Regex("\\s+"), " ").trim() }
        .filter { it.isNotEmpty() }.map { it.take(MAX_LINE) }.distinct().take(MAX_TEXT).toList()

    /** The middle of the active side for a scroll that names no control, in thousandths. */
    fun page(panes: List<Pane>, whole: List<Int>): List<Int> {
        val (l, t, r, b) = panes.firstOrNull { it.active }?.area ?: return whole
        val w = r - l
        val h = b - t
        return listOf(l + w / 10, t + h / 5, r - w / 10, b - h / 5)
    }
}
