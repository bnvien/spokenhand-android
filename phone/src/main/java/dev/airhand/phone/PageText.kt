package dev.airhand.phone

/**
 * The text of an item or a page exactly as Android has it: with its line breaks, never flattened, never cut and never from a
 * picture. Free of Android types, so it can be tested from recorded trees.
 */
internal object PageText {
    /** The most characters one reading brings together. */
    const val MOST = 60_000
    /** The most characters of one part for the planner. */
    const val PART = 8_000

    /** One text of the page. [before]: what stands between it and the one before it. [inside]: it moves with the page's list. */
    class Piece(val text: String, val bounds: List<Int>, val before: String = "\n", val inside: Boolean = false, val row: Int = -1,
                /** It lies above or below what can be seen now. */
                val hidden: Boolean = false) {
        override fun toString() = "Piece"
    }

    private val control = Regex("Button|Switch|CheckBox|RadioButton|SeekBar|ProgressBar|Spinner|TabView|TabWidget")
    private val picture = Regex("Image")
    private val blank = Regex("[\\s\\p{Z}]+")
    /** Parts of one line of a web page: words, and links between them. */
    private val inline = setOf("staticText", "link", "inlineTextBox", "listMarker", "strong", "emphasis", "code", "mark", "superscript", "subscript", "time", "abbr")

    /** [block]: the paragraph or cell it belongs to, past links and bold words around it. */
    private class At(val piece: Piece, val block: RawNode?, val web: String, val at: List<Int>)
    private fun place(n: RawNode) = n.place.ifEmpty { n.bounds }

    /** The window whose text is the page. A small window over the app, such as Android's own preview of what was just copied, is not. A
     * dialog that stands in the app's place is. */
    fun window(windows: List<RawWindow>, shown: Summary): RawWindow? {
        val own = shown.view.items.indexOfFirst { !it.overlay && !it.passing }.takeIf { it >= 0 }?.let(shown.sources::getOrNull)
        return if (own != null) windows.firstOrNull { w -> w.root?.let { root -> ScreenReader.walk(root).any { it === own } } == true }
            else if (shown.view.dialog) windows.firstOrNull { it.app + "#" + it.id == shown.view.window }
            else windows.filter { it.kind == "app" && it.root != null }.let { apps -> apps.firstOrNull { it.focused } ?: apps.firstOrNull() }
    }

    /** The list or page that moves up and down, or null. */
    fun mover(root: RawNode): RawNode? = Scrolling.pick(ScreenReader.walk(root)
        .filter { it.scrollable && !it.secret && Scrolling.axis(it) != Axis.HORIZONTAL }.toList(), Direction.DOWN)

    /** Whether [mover] can still go up and down, as Android offers it. Without a word of Android's: perhaps. */
    fun ways(mover: RawNode?): Pair<Boolean, Boolean> {
        if (mover == null) return false to false
        val offers = mover.scrollActions ?: return true to true
        return ("up" in offers || "backward" in offers) to ("down" in offers || "forward" in offers)
    }

    /** After such a step on its page, a reading made before says nothing certain any more. */
    fun mayChange(act: Act) = act is Act.Tap || act is Act.TapAt || act is Act.Swipe || act is Act.Type || act is Act.Paste || act is Act.LongPress || act is Act.DragDrop

    /** All texts under [root] in the page's own order, without buttons, private fields and what is not shown at all. */
    fun pieces(root: RawNode, mover: RawNode? = mover(root)): List<Piece> {
        val out = ArrayList<At>()
        fun add(text: String, n: RawNode, block: RawNode?, inside: Boolean, row: Int, hidden: Boolean) {
            if (text.isBlank()) return
            out += At(Piece(text, n.bounds, out.lastOrNull()?.let { between(it, text, n, block) } ?: "\n", inside, row, hidden), block, n.web, place(n))
        }
        fun words(n: RawNode): Boolean = !n.secret && (!n.silent && n.text.isNotBlank() || n.children.any(::words))
        fun go(n: RawNode, block: RawNode?, around: RawNode?, inside: Boolean, web: Boolean, row: Int) {
            if (n.secret || n !== root && control.containsMatchIn(n.role) && !n.field) return
            val at = if (n.row >= 0) n.row else row
            val page = web || n.role == "WebView"
            val below = inside || n === mover
            val hidden = !shown(n)
            // A wrapper may call itself hidden while what it holds is on the screen, so its children are always looked at.
            val counts = !hidden || around != null && beyond(n, around)
            if (counts && !n.silent) {
                val own = if (n.editable && (n.showingHint || n.text == n.hint)) "" else n.text
                if (own.isNotBlank()) {
                    add(own, n, block, below, at, hidden)
                    // The parts of a text that already holds them say nothing new.
                    val flat = own.replace(blank, " ")
                    if (n.editable || n.children.all { c -> ScreenReader.walk(c).all { it.text.isBlank() || it.text.trim().replace(blank, " ") in flat } }) return
                } else if (!n.editable && n.desc.isNotBlank() && !picture.containsMatchIn(n.role) && !n.scrollable && !words(n)) {
                    // Some apps give a message only as the description of its row.
                    add(n.desc, n, block, below, at, hidden)
                    return
                }
            }
            for (child in n.children) go(child, if (n.web in inline) block else n, if (n === mover || n.role == "WebView" || n.scrollable) n else around, below, page, at)
        }
        go(root, null, null, false, false, -1)
        return out.map { it.piece }
    }

    private fun shown(n: RawNode) = n.visible && n.bounds.size == 4 && n.bounds[2] - n.bounds[0] >= 2 && n.bounds[3] - n.bounds[1] >= 2

    /** Not on the screen only because the page around it has to be moved up or down. Hidden parts and other tabs are neither. */
    private fun beyond(n: RawNode, around: RawNode): Boolean {
        if (n.bounds.size != 4 || around.bounds.size != 4) return false
        val (left, top, right, bottom) = place(n)
        if (right - left < 2 || left >= around.bounds[2] || right <= around.bounds[0]) return false
        return top >= around.bounds[3] - 1 || bottom <= around.bounds[1] + 1
    }

    /** Parts of one line of a web page follow each other without anything between them. Other texts side by side get a space, all others a new line. */
    private fun between(last: At, text: String, n: RawNode, block: RawNode?): String {
        if (block != null && block === last.block && n.web in inline && last.web in inline)
            return ""
        val a = last.at
        val b = place(n)
        if (a.size != 4 || b.size != 4) return "\n"
        val shared = minOf(a[3], b[3]) - maxOf(a[1], b[1])
        return if (shared * 2 > minOf(a[3] - a[1], b[3] - b[1]) && shared > 0 && b[0] >= a[2] - 2) " " else "\n"
    }

    fun text(pieces: List<Piece>): String = buildString { pieces.forEachIndexed { i, p -> if (i > 0) append(p.before); append(p.text) } }

    /** The pieces that [range] of [text] touches. */
    fun touched(pieces: List<Piece>, range: IntRange): Set<Int> {
        val found = mutableSetOf<Int>()
        var at = 0
        pieces.forEachIndexed { i, p ->
            if (i > 0) at += p.before.length
            if (at <= range.last && at + p.text.length > range.first) found += i
            at += p.text.length
        }
        return found
    }

    /** How many pieces at the end of [last] are the ones [now] begins with, both of the page's list and one after the other. Null: not certain,
     * because nothing connects them, the page changed, or it repeats itself. [least]: how many pixels the shared part has to cover. */
    fun shared(last: List<Piece>, now: List<Piece>, least: Int): Int? {
        fun once(all: List<Piece>) = all.groupingBy { it.text }.eachCount().filterValues { it == 1 }.keys
        val sure = once(last) intersect once(now)
        class Fit(val size: Int, val sure: Int)
        val fits = (1..minOf(last.size, now.size)).mapNotNull { m ->
            val old = last.subList(last.size - m, last.size)
            val new = now.subList(0, m)
            if (old.indices.any { old[it].text != new[it].text || old[it].row >= 0 && new[it].row >= 0 && old[it].row != new[it].row }) return@mapNotNull null
            val high = old.filter { it.bounds.size == 4 }.let { all -> if (all.isEmpty()) 0 else all.maxOf { it.bounds[3] } - all.minOf { it.bounds[1] } }
            if (high < least) null else Fit(m, old.count { it.text in sure } + if (old.all { it.row >= 0 }) 1 else 0)
        }
        val best = fits.maxByOrNull { it.sure } ?: return null
        return best.size.takeIf { fits.count { it.sure == best.sure } == 1 }
    }

    // ---- A range by its first and last words

    class Miss(val first: Boolean, val count: Int)
    class Found(val range: IntRange?, val miss: Miss? = null)

    /** Where the text from the words [from] to the words [to] stands. Each has to stand there exactly once; "" is the beginning or the end. */
    fun find(text: String, from: String, to: String): Found {
        var start = 0
        var least = 0
        if (from.isNotBlank()) {
            val hits = places(text, from, 0)
            start = hits.singleOrNull()?.first ?: return Found(null, Miss(true, hits.size))
            least = hits.single().last
        }
        if (to.isBlank()) return Found(start..text.lastIndex)
        // The last words may be among the first ones, as in a short sentence.
        val hits = places(text, to, start).filter { it.last >= least }
        return hits.singleOrNull()?.let { Found(start..it.last) } ?: Found(null, Miss(false, hits.size))
    }

    /** The words may differ from the text in spaces, line breaks and the form of quotation marks, then also in case. The text itself is never changed. */
    private fun places(text: String, words: String, from: Int): List<IntRange> {
        for (loose in listOf(false, true)) {
            val (all, at) = fold(text, loose)
            val want = fold(words, loose).first.trim()
            if (want.isEmpty()) return emptyList()
            val hits = generateSequence(all.indexOf(want)) { all.indexOf(want, it + 1) }.takeWhile { it >= 0 }
                .filter { at[it] >= from }.toList()
            // "Paul" is not the beginning of "Pauline", unless nothing else is there: some languages write no spaces.
            fun open(i: Int, j: Int) = i < 0 || j >= all.length || !all[i].isLetterOrDigit() || !all[j].isLetterOrDigit()
            val whole = hits.filter { open(it - 1, it) && open(it + want.length - 1, it + want.length) }
            val found = whole.ifEmpty { hits }
            if (found.isNotEmpty()) return found.map { at[it]..last(text, at[it + want.length - 1]) }
        }
        return emptyList()
    }
    private fun last(text: String, i: Int) = if (text[i].isHighSurrogate() && i < text.lastIndex) i + 1 else i

    /** [text] for comparing, and where each of its letters stands. */
    private fun fold(text: String, loose: Boolean): Pair<String, IntArray> {
        val out = StringBuilder(text.length)
        val at = ArrayList<Int>(text.length)
        for ((i, c) in text.withIndex()) {
            val kind = Character.getType(c)
            val plain = when {
                c.isWhitespace() || kind == Character.SPACE_SEPARATOR.toInt() || kind == Character.LINE_SEPARATOR.toInt() || kind == Character.PARAGRAPH_SEPARATOR.toInt() -> ' '
                kind == Character.FORMAT.toInt() -> continue
                // The screen data joins the texts of a row with this mark.
                loose && c == '·' -> ' '
                c in "’‘‛" -> '\''
                c in "“”„‟" -> '"'
                loose -> c.lowercaseChar()
                else -> c
            }
            if (plain == ' ' && out.lastOrNull() == ' ') continue
            out.append(plain)
            at += i
        }
        return out.toString() to at.toIntArray()
    }

    /** The parts of about [PART] in which the planner reads a long text, cut at a line or a space where there is one. */
    fun parts(text: String): List<String> {
        val out = ArrayList<String>()
        var at = 0
        while (at < text.length) {
            var end = minOf(text.length, at + PART)
            if (end < text.length) {
                val line = text.lastIndexOf('\n', end - 1)
                val space = text.lastIndexOf(' ', end - 1)
                end = if (line > at + PART / 2) line + 1 else if (space > at + PART / 2) space + 1 else if (text[end - 1].isHighSurrogate()) end - 1 else end
            }
            out += text.substring(at, end)
            at = end
        }
        return out
    }
}

/** What one look at the page gives [PageReader]. */
internal class PageLook(val window: String, val pieces: List<PageText.Piece>,
                        /** Top and bottom of the list that moves, in pixels, or null when nothing does. */
                        val pane: IntRange?, val up: Boolean, val down: Boolean,
                        /** Android gave what is out of sight as well. */
                        val whole: Boolean = false,
                        /** A part of the page was not read. */
                        val partial: Boolean = false)

/**
 * Reads a page further than it can be seen: moves it down by less than its height and joins what comes. For an exact copy it also brings the page
 * back and compares what stands there with what was read first. Reading for an answer leaves the page where the reading ended.
 * [Page] is the phone, so the joining can be tested without one.
 */
internal class PageReader(private val page: Page, private val now: () -> Long) {
    interface Page {
        /** The page at rest. Null: it became private or locked, or the owner took over. */
        fun look(): PageLook?
        /** Moves down by so many pixels, as a finger does. */
        fun down(pixels: Int): Boolean
        /** The same upwards. Only for a way that is known, because a pull past the beginning would load the page anew. */
        fun up(pixels: Int): Boolean
        /** Moves up by about a page, never past the beginning. */
        fun back(): Boolean
        /** A move shorter than this cannot be made. */
        val least: Int
    }

    enum class Reach { HERE, DOWN, UP, ALL }
    enum class End { DONE, LIMIT, CHANGED, STOPPED }
    /** [top], [bottom]: the text begins or ends where the page does. [stale]: pieces that read differently afterwards. [loose]: joined well enough to
     * answer from, not to copy. [stood]: what the list showed at the last look. */
    class Read(val window: String, val pieces: List<PageText.Piece>, val end: End, val top: Boolean, val bottom: Boolean,
               val returned: Boolean = true, val stale: Set<Int> = emptySet(), val moved: Boolean = false, val partial: Boolean = false,
               val loose: Boolean = false, val stood: List<PageText.Piece> = emptyList()) {
        val text by lazy { PageText.text(pieces) }
        override fun toString() = "Read($end)"
    }

    /** [exact]: for a copy. Nothing uncertain is joined then, and the page is brought back to be compared. */
    fun read(reach: Reach, exact: Boolean = true): Read {
        val first = page.look() ?: return Read("", emptyList(), End.STOPPED, top = false, bottom = false)
        val pane = first.pane
        val height = pane?.let { it.last - it.first } ?: 0
        val seek = reach == Reach.UP || reach == Reach.ALL
        val on = reach == Reach.DOWN || reach == Reach.ALL
        // A bar that shrinks or comes while the page moves gives the list another height.
        fun step(at: PageLook) = (at.pane?.let { it.last - it.first } ?: height) * 7 / 10
        if (first.whole || first.partial || pane == null || step(first) < page.least || !(seek && first.up || on && first.down))
            return Read(first.window, first.pieces, End.DONE, first.whole || !first.up, first.whole || !first.down, partial = first.partial)
        val until = now() + MOST_MS
        val head = first.pieces.takeWhile { !it.inside }
        val tail = first.pieces.drop(head.size).filter { !it.inside }
        fun inside(look: PageLook) = look.pieces.filter { it.inside }
        fun same(a: PageLook, b: PageLook) = inside(a).let { x -> inside(b).let { y -> x.size == y.size && x.indices.all { x[it].text == y[it].text && x[it].bounds == y[it].bounds } } }
        val start = inside(first)
        var end = End.DONE
        var at = first
        var steps = 0
        var loose = false
        var stood = start
        // Every look while the page is read goes through here, so none of another window is joined.
        fun looked(moved: Boolean = true): PageLook? {
            val now = if (moved) page.look() else null
            end = if (now == null) End.STOPPED else if (now.window != first.window) End.CHANGED else return now.also { stood = inside(it) }
            return null
        }
        if (seek) while (at.up) {
            if (steps++ >= MOST_UP || now() > until) { end = End.LIMIT; break }
            val next = looked(page.back()) ?: break
            if (same(at, next)) break
            at = next
        }
        val top = !at.up
        val all = ArrayList(inside(at))
        var last = inside(at)
        // One look that missed something leaves a gap in the whole text.
        var partial = at.partial
        // Up only: as far as what was seen at first.
        fun reached() = if (on) !at.down else !at.down || run(all, start) >= 0
        while (end != End.STOPPED && end != End.CHANGED && !reached()) {
            if (steps++ >= MOST_STEPS || now() > until || all.sumOf { it.text.length } >= PageText.MOST) { end = End.LIMIT; break }
            val by = step(at)
            var next = looked(page.down(by)) ?: break
            if (same(at, next)) { end = if (next.down) End.LIMIT else End.DONE; at = next; partial = partial || next.partial; break }
            var joined = join(all, last, at, next, by, height, exact)
            // It may still have been building itself.
            if (joined == null) { next = looked() ?: break; joined = join(all, last, at, next, by, height, exact) }
            if (joined == null) { end = End.CHANGED; break }
            last = joined.seen
            all += joined.new
            loose = loose || joined.loose
            partial = partial || next.partial
            at = next
        }
        // What stood there at first has to be in it. Else the page became another one on the way up.
        if (seek && end == End.DONE && all.mapTo(HashSet()) { it.text }.let { texts -> start.count { it.text in texts } * 2 < start.size }) end = End.CHANGED
        val bottom = !at.down && end == End.DONE
        if (!exact) return Read(first.window, head + all + tail, end, top, bottom, returned = false, moved = true, partial = partial, loose = loose, stood = stood)
        gone = false
        val back = if (end == End.STOPPED) null else home(first, steps)
        // Stop, a lock or the owner's hand on the way back ends it as on the way down.
        if (gone) end = End.STOPPED
        // What can be seen again has to read as it did at first.
        val stale = HashSet<Int>()
        if (back != null) {
            val from = run(all, start)
            val again = inside(back).mapTo(HashSet()) { it.text }
            // Near an edge a piece may just have slipped out of sight.
            fun surely(p: PageText.Piece) = p.bounds.size == 4 && p.bounds[1] >= pane.first + page.least && p.bounds[3] <= pane.last - page.least || !first.up && !back.up
            if (from >= 0) start.indices.forEach { i -> if (surely(start[i]) && start[i].text !in again) stale += head.size + from + i }
        }
        return Read(first.window, head + all + tail, end, top, bottom, back != null, stale, moved = true, partial = partial, stood = back?.let(::inside) ?: stood)
    }

    /** [seen]: the list as it stands now, without its heading. [new]: what the text did not have yet. */
    private class Joined(val seen: List<PageText.Piece>, val new: List<PageText.Piece>, val loose: Boolean = false)

    /** How the look [now] goes on from [last], after the page [before] was moved by [step] pixels. A heading that shrinks, sticks or goes meanwhile
     * is no change of the page. Null: nothing shows how it goes on. */
    private fun join(all: List<PageText.Piece>, last: List<PageText.Piece>, before: PageLook, now: PageLook, step: Int, height: Int, exact: Boolean): Joined? {
        val seen = fresh(before, now)
        val least = height * 15 / 100
        PageText.shared(last, seen, least)?.let { return Joined(seen, seen.drop(it)) }
        val old = before.pane ?: return null
        val pane = now.pane ?: return null
        fun once(of: List<PageText.Piece>) = of.groupingBy { it.text }.eachCount().filterValues { it == 1 }.keys
        val sure = once(last) intersect once(seen)
        val read = all.mapTo(HashSet()) { it.text }
        // Only what stands at the top can be a heading. Words that were not read yet are kept, but nothing is copied across them.
        fun heading(p: PageText.Piece) = p.bounds.size == 4 && p.bounds[3] <= pane.first + (pane.last - pane.first) / 3 && (p.text in read || !exact)
        val most = seen.takeWhile(::heading).size
        // To answer from, one line that stands there once connects them, however narrow.
        for (wide in if (exact) listOf(least) else listOf(least, 0)) for (n in 0..minOf(most, seen.size - 1)) {
            val rest = seen.drop(n)
            val shared = PageText.shared(last, rest, wide) ?: continue
            if (last.takeLast(shared).none { it.text in sure }) continue
            val more = seen.take(n).filter { it.text !in read }
            return Joined(rest, more + rest.drop(shared), loose = more.isNotEmpty() || wide < least)
        }
        if (exact) return null
        // All that has to be in sight still had no words, as below a large picture, or went into a bar outside the list.
        val bar = now.pieces.filter { !it.inside }.mapTo(HashSet()) { it.text }
        if (last.any { it.text !in bar && (it.bounds.size != 4 || it.bounds[3] > old.first + step + height / 10) }) return null
        val rest = seen.drop(seen.takeWhile { heading(it) && it.text in read }.size)
        return Joined(rest, rest, loose = true)
    }

    /** Without a heading that stays at the top while the rest moves below it. */
    private fun fresh(before: PageLook, now: PageLook): List<PageText.Piece> {
        val old = before.pieces.filter { it.inside }
        val new = now.pieces.filter { it.inside }
        val pinned = new.indices.takeWhile { i -> old.getOrNull(i)?.let { it.text == new[i].text && it.bounds == new[i].bounds } == true }.size
        return if (pinned == new.size) new else new.drop(pinned)
    }

    /** The page could not be looked at any more on the way back. */
    private var gone = false

    /** Back to where the page stood at [first]. Null when that did not work. */
    private fun home(first: PageLook, steps: Int): PageLook? {
        val start = first.pieces.filter { it.inside }
        var corrected = false
        repeat(steps + 6) {
            val now = page.look() ?: run { gone = true; return null }
            if (now.window != first.window) return null
            if (!first.up && !now.up) return now
            val by = offset(start, now.pieces.filter { it.inside })
            if (by != null && kotlin.math.abs(by) < page.least) {
                if (corrected || !now.down || kotlin.math.abs(by) <= page.least / 2) return now
                // Too short for a move of its own: a little further, and back from there.
                corrected = true
                if (!page.down(2 * page.least)) return now
                return@repeat
            }
            val most = (first.pane!!.last - first.pane.first) * 6 / 10
            val moved = if (by == null) now.up && page.back() else if (by > 0) page.down(minOf(by, most)) else page.up(minOf(-by, most))
            if (!moved) return null
        }
        return null
    }

    /** How far below its first place the page's text stands now. Null when nothing seen then can be told now. */
    private fun offset(first: List<PageText.Piece>, now: List<PageText.Piece>): Int? {
        fun once(all: List<PageText.Piece>) = all.filter { !it.hidden && it.bounds.size == 4 }.groupBy { it.text to it.row }.filterValues { it.size == 1 }.mapValues { it.value.single() }
        val then = once(first)
        // At an edge of the list only a part of a piece shows, so the less it moved the truer.
        return once(now).mapNotNull { (key, piece) -> then[key]?.let { old ->
            listOf(piece.bounds[1] - old.bounds[1], piece.bounds[3] - old.bounds[3]).maxByOrNull { kotlin.math.abs(it) } } }.maxByOrNull { kotlin.math.abs(it) }
    }

    companion object {
        const val MOST_STEPS = 40
        const val MOST_UP = 20
        const val MOST_MS = 45_000L

        /** Where [part] stands in [all], text by text, or -1. */
        fun run(all: List<PageText.Piece>, part: List<PageText.Piece>): Int = if (part.isEmpty()) -1 else
            (0..all.size - part.size).firstOrNull { at -> part.indices.all { all[at + it].text == part[it].text } } ?: -1
    }
}
