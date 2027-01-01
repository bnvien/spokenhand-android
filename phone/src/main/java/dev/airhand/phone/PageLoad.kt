package dev.airhand.phone

/**
 * A page that has opened and shows nothing of its own yet: its bar and its tabs stand, and the room between them is empty.
 * Check again locally before asking the planner about an empty page. The check uses the layout alone.
 */
internal object PageLoad {
    /** How long an empty page is looked at again before the planner gets it as it is. */
    const val LIMIT_MS = 4_000L
    const val STEP_MS = 120L
    /** Once something stands there, the rest of it may follow for this long. */
    const val REST_MS = 600L
    /** Lab only: without this wait, to measure the difference. */
    @Volatile internal var testOff = false
        get() = BuildConfig.DEBUG && field
    private const val CELLS = 50
    /** Empty room, as a share of the page: alone, or when the page itself says that it is loading. */
    private const val EMPTY = 0.6
    private const val EMPTY_LOADING = 0.35
    /** An empty page begins right under its bar. A short page has its few lines there. */
    private const val BAR = 0.25
    private const val PLAIN = 0.85
    /** Empty from side to side. A page with its words in one narrow column is not. */
    private const val WIDE = 0.9

    /**
     * Whether [view] still shows nothing of its own. [says]: a sign of loading in the page itself ([says]). [samples]: the
     * picture's colour grid, null when this look has none. [again]: a look within the wait, whose first look had a picture.
     */
    fun empty(view: ScreenView, says: Boolean, samples: IntArray?, again: Boolean = false, web: Set<Int> = emptySet()): Boolean {
        if (view.unreadable || view.dialog || view.keyboard || view.secret || view.dark || view.app.isEmpty()) return false
        if (view.imageBlock.let { it != null && it != PictureBlock.UNKNOWN }) return false
        // Without a picture an empty tree can also be a drawing, a game or a film.
        if (samples == null && !says && !again) return false
        val page = view.panes.firstOrNull { it.active }?.area?.takeIf { it.size == 4 } ?: listOf(0, 0, 1000, 1000)
        val room = room(view, page, web) ?: return false
        val share = area(room).toDouble() / area(page).coerceAtLeast(1)
        val bare = share >= EMPTY && room[1] - page[1] <= BAR * (page[3] - page[1]) && room[2] - room[0] >= WIDE * (page[2] - page[0])
        return (bare || says && share >= EMPTY_LOADING) && (samples == null || plain(samples, room))
    }

    /** The page says so itself: a turning wheel, or a web page that has nothing in it yet. */
    fun says(windows: List<RawWindow>): Boolean = windows.filter { it.kind == "app" }.any { w -> w.root?.let(::busy) == true }

    private fun busy(n: RawNode): Boolean = n.visible && (n.role.endsWith("ProgressBar") && n.value.isEmpty() ||
        n.role == "WebView" && n.children.none(::filled) || n.children.any(::busy))

    private fun filled(n: RawNode): Boolean = n.visible && (n.text.isNotBlank() || n.desc.isNotBlank() || n.children.any(::filled))

    private fun area(b: List<Int>) = (b[2] - b[0]).coerceAtLeast(0) * (b[3] - b[1]).coerceAtLeast(0)

    /** The largest part of [page] where no item stands. A list, a frame without words and the web page as a whole hold items
     * and are none themselves. */
    private fun room(view: ScreenView, page: List<Int>, web: Set<Int>): List<Int>? {
        val w = page[2] - page[0]
        val h = page[3] - page[1]
        if (w <= 0 || h <= 0) return null
        val taken = Array(CELLS) { BooleanArray(CELLS) }
        for (item in view.items) {
            if (item.area.size != 4 || item.ref in web || item.scrollable || !item.editable && item.text.isBlank()) continue
            val (l, t, r, b) = item.area
            for (y in cells(t, b, page[1], h)) for (x in cells(l, r, page[0], w)) taken[y][x] = true
        }
        // The largest rectangle of free cells, row by row.
        val high = IntArray(CELLS)
        var best = 0
        var found: List<Int>? = null
        for (y in 0 until CELLS) {
            for (x in 0 until CELLS) high[x] = if (taken[y][x]) 0 else high[x] + 1
            for (x in 0 until CELLS) {
                var low = high[x]
                var to = x
                while (to < CELLS && high[to] > 0) {
                    low = minOf(low, high[to])
                    val size = low * (to - x + 1)
                    if (size > best) { best = size; found = listOf(x, y - low + 1, to + 1, y + 1) }
                    to++
                }
            }
        }
        return found?.let { (l, t, r, b) -> listOf(page[0] + l * w / CELLS, page[1] + t * h / CELLS, page[0] + r * w / CELLS, page[1] + b * h / CELLS) }
    }

    private fun cells(from: Int, to: Int, start: Int, length: Int): IntRange {
        val first = ((from - start) * CELLS).floorDiv(length).coerceAtLeast(0)
        val last = ((to - start) * CELLS - 1).floorDiv(length).coerceAtMost(CELLS - 1)
        return first..last
    }

    /** One or two tones, as an empty page or its grey placeholders have, and at most a small wheel on it. A photo, a map or a film is
     * something to see. */
    private fun plain(samples: IntArray, room: List<Int>): Boolean {
        val side = Math.sqrt(samples.size.toDouble()).toInt()
        if (side == 0 || side * side != samples.size) return false
        val seen = ArrayList<Int>()
        // One cell in from the edge, where the bar's own colour runs into it.
        for (y in room[1] * side / 1000 + 1 until room[3] * side / 1000 - 1)
            for (x in room[0] * side / 1000 + 1 until room[2] * side / 1000 - 1) seen += samples[y * side + x]
        if (seen.isEmpty()) return false
        fun near(a: Int, b: Int) = listOf(16, 8, 0).all { Math.abs((a shr it and 255) - (b shr it and 255)) <= 10 }
        var left: List<Int> = seen
        repeat(2) {
            val tone = left.groupingBy { it and 0xF8F8F8 }.eachCount().maxByOrNull { it.value }?.key ?: return true
            left = left.filterNot { near(it, tone + 0x040404) }
        }
        return left.size <= seen.size * (1 - PLAIN)
    }
}
