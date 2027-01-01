package dev.airhand.phone

/**
 * What is painted black in a picture, by the window it lies in, in pixels of the screen. Until December 25, 2026 one part that
 * could not be read cost the picture of the whole page. Free of Android types so it can be tested; [PagePictures] paints it on the pixels
 * before anything else sees them, and [PictureGuard] gives no picture when it no longer lies where it lay before.
 */
internal data class Blackout(val boxes: Map<Int, List<List<Int>>>,
                             /** A private field is under it, not only something unread. */
                             val secret: Boolean = false) {
    val empty get() = boxes.values.all { it.isEmpty() }

    /** Only what lies in the windows of a picture. */
    fun within(layout: TaskFrames.Layout) = copy(boxes = boxes.filter { (id, all) -> all.isNotEmpty() && layout.windows.any { it.first == id } })

    /** In thousandths of the screen, for the phone's own comparisons. */
    fun thousandths(width: Int, height: Int) = boxes.values.flatten().map { ScreenShot.thousandths(it, width, height) }

    companion object {
        val NONE = Blackout(emptyMap())

        /** For windows [PictureBlock.from] lets through. */
        fun of(windows: List<RawWindow>): Blackout {
            val shown = windows.filter { it.kind == "app" || it.kind == "dialog" }
            val private = shown.associate { it.id to private(it).orEmpty() }
            return Blackout(shown.associate { it.id to (private.getValue(it.id) + unread(it).orEmpty()).distinct() }.filterValues { it.isNotEmpty() },
                private.values.any { it.isNotEmpty() })
        }

        /** Black over more than this part of a window leaves nothing worth a picture. */
        private const val MOST = .75

        /** Where [window] has parts that were not read. Null when that cannot be told, or when it is nearly all of it. */
        fun unread(window: RawWindow): List<List<Int>>? {
            val found = mutableListOf<List<Int>>()
            fun go(n: RawNode, page: RawNode?): Boolean {
                // A web page can put a part of itself anywhere on it, whatever the box of the part around it.
                val web = page ?: n.takeIf { it.role == "WebView" }
                if (n.unread) {
                    val box = (web ?: n).bounds
                    if (!placed(box)) return false
                    clipped(box, window.bounds)?.let(found::add)
                }
                return n.children.all { go(it, web) }
            }
            if (!go(window.root ?: return null, null)) return null
            return found.distinct().takeIf { all -> all.none { area(it) >= area(window.bounds) * MOST } }
        }

        /** Pixels around a private field in any case. */
        private const val MARGIN = 24

        /**
         * Where [window] shows private fields and what can repeat them: the whole width of the page at the height of the field, with
         * half a field above and below it. On that line stand a shown password and the button that shows it. Above a field in use Android
         * magnifies its text under the finger, so there it is three fields. A text that reaches into it goes as a whole, and so does
         * a control that holds the field and has words of its own. Null when a field has no place, lies partly past the edge, stands on
         * a web page, whose places can be late, or when nearly the whole window would be black. A field past the edge is not in
         * the picture. (The keyboard, its word strip and the letter it shows over a key are windows of their own and in no picture.)
         */
        fun private(window: RawWindow): List<List<Int>>? {
            val root = window.root ?: return null
            if (!root.holdsSecret) return emptyList()
            val by = window.bounds
            if (!placed(by)) return null
            val bands = mutableListOf<List<Int>>()
            fun fields(n: RawNode, web: Boolean): Boolean {
                val inWeb = web || n.role == "WebView"
                if (!n.secret) return n.children.all { fields(it, inWeb) }
                if (inWeb || !placed(n.bounds)) return false
                val shown = clipped(n.bounds, by) ?: return true
                if (shown != n.bounds) return false
                val tall = n.bounds[3] - n.bounds[1]
                val margin = maxOf(MARGIN, tall / 2)
                clipped(listOf(by[0], n.bounds[1] - if (n.focused) maxOf(margin, tall * 3) else margin, by[2], n.bounds[3] + margin), by)?.let(bands::add)
                return true
            }
            if (!fields(root, false)) return null
            val more = mutableListOf<List<Int>>()
            fun repeats(n: RawNode): Boolean {
                if (n.secret) return true
                // Its own words were not read, because they could repeat the field.
                if (n.muted) {
                    if (!placed(n.bounds)) return false
                    clipped(n.bounds, by)?.let(more::add)
                } else if (n.children.isEmpty() && n.text.isNotBlank()) clipped(n.bounds, by)?.takeIf { box -> bands.any { meets(it, box) } }?.let(more::add)
                return n.children.all(::repeats)
            }
            if (!repeats(root)) return null
            return (bands + more).distinct().takeIf { all -> all.none { area(it) >= area(by) * MOST } }
        }

        private fun meets(a: List<Int>, b: List<Int>) = a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3]
        private fun area(b: List<Int>) = (b[2] - b[0]).toLong() * (b[3] - b[1])
        private fun placed(b: List<Int>) = b.size == 4 && b[2] > b[0] && b[3] > b[1]
        private fun clipped(b: List<Int>, by: List<Int>) = listOf(maxOf(b[0], by[0]), maxOf(b[1], by[1]), minOf(b[2], by[2]), minOf(b[3], by[3])).takeIf(::placed)
    }
}
