package dev.airhand.phone

/**
 * What SpokenHand draws over the page when the owner asks for it. The planner writes it as short lines ([read]). The phone knows these few
 * shapes and nothing else: no picture, no address, nothing that runs. It lies on glass, so nothing under it is pressed or changed.
 */
internal class Drawing private constructor(val shapes: List<Shape>) {
    /** [line]: as the planner wrote it, in the square [frame] (left, top, width) or in the whole screen. [steps]: M, L, Q, C and Z with their points;
     * a circle, an oval and a text have their numbers in O and T. */
    class Shape(val line: String, val frame: List<Float>?, val steps: List<Pair<Char, List<Float>>>, val ink: Int?, val fill: Int?, val wide: Float, val words: String = "") {
        // The words and places never reach a log through a data class.
        override fun toString() = "Shape"
        /** Thousandths as pixels of a screen [w] by [h]. A square keeps its shape on every screen. */
        fun x(v: Float, w: Int) = (if (frame == null) v else frame[0] + v * frame[2] / 1000) * w / 1000
        fun y(v: Float, w: Int, h: Int) = if (frame == null) v * h / 1000 else frame[1] * h / 1000 + v * frame[2] / 1000 * w / 1000
        fun long(v: Float, w: Int) = v * (frame?.get(2) ?: 1000f) / 1000 * w / 1000
        /** Left, top, right, bottom in pixels. */
        fun box(w: Int, h: Int): List<Float> {
            val (kind, at) = steps.first()
            if (kind == 'M') return steps.flatMap { it.second.chunked(2) }.let { all -> listOf(all.minOf { x(it[0], w) }, all.minOf { y(it[1], w, h) }, all.maxOf { x(it[0], w) }, all.maxOf { y(it[1], w, h) }) }
            val high = if (kind == 'T') long(at[2], w) / 2 else if (at.size == 3) long(at[2], w) else y(at[3], w, h) - y(0f, w, h)
            val half = if (kind == 'T') high * 1.2f * words.length else long(at[2], w)
            return listOf(x(at[0], w) - half, y(at[1], w, h) - high, x(at[0], w) + half, y(at[1], w, h) + high)
        }
        val closed get() = steps.first().first == 'O' || steps.last().first == 'Z'
    }

    /** For the planner's next question: every shape with its number, as it was written. */
    fun told() = buildString {
        var frame: List<Float>? = null
        shapes.forEachIndexed { i, s ->
            if (s.frame != frame) append(s.frame?.joinToString(" ", "square ", "\n", transform = ::plain) ?: "screen\n")
            frame = s.frame
            append(i + 1).append(' ').append(s.line).append('\n')
        }
    }.trim()

    /** What a step comes to. [drawing] null: nothing stands any more. [kept]: it goes on with what stood. [fresh]: it has shapes whose places come from a picture. */
    class Plan(val drawing: Drawing?, val save: Boolean, val kept: Boolean = false, val fresh: Boolean = false)
    /** With a reason the planner can use. */
    class Refused(why: String) : IllegalArgumentException(why)

    companion object {
        const val LENGTH = 3_000
        const val SHAPES = 40
        private const val POINTS = 60
        const val WORDS = 24
        /** Centres of circles near an edge and the handles of a curve lie a little outside. */
        private val PLACES = -200f..1200f
        private val COLOURS = mapOf("red" to 0xE5202B, "blue" to 0x1B6FE0, "green" to 0x1E9E4A, "yellow" to 0xF6C52E, "orange" to 0xF0801A, "purple" to 0x8A3FD1,
            "pink" to 0xF26BA5, "brown" to 0x8A5A2B, "black" to 0x222222, "gray" to 0x808080, "grey" to 0x808080, "white" to 0xFFFFFF)
        private val SHAPE = Regex("(circle|oval|line|area|path|text) ((?:[-0-9., ]|[MLQCZ])+)(.*)")
        private const val COLOUR = "none|#[0-9a-fA-F]{6}|[a-zA-Z]+"
        private val LOOK = Regex("($COLOUR)(?:/($COLOUR))?(?: w([0-9]{1,2}))?(?: (.*))?")
        private val COPIED = Regex("^[0-9]+[.:)]? (?=[a-z])")
        private fun plain(v: Float) = if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString()
        private fun no(why: String): Nothing = throw Refused(why)

        private fun colour(name: String): Int? = if (name == "none") null else 0xFF000000.toInt() or
            (if (name.startsWith("#")) name.drop(1).toInt(16) else COLOURS[name.lowercase()] ?: no("“${name.take(20)}” is no colour here. Use ${COLOURS.keys.joinToString(", ")} or #rrggbb."))

        /** [text] as the planner wrote it, beside what [stands] now, on a screen of [w] by [h] pixels. */
        fun read(text: String, stands: Drawing?, w: Int, h: Int): Plan {
            var kept: List<Shape>? = null
            var save = false
            var clear = false
            var frame: List<Float>? = null
            val fresh = mutableListOf<Shape>()
            for (raw in text.split('\n', ';')) {
                val line = raw.replace(Regex("\\s+"), " ").trim().replace(COPIED, "")
                val parts = line.split(' ')
                fun numbers() = parts.drop(1).map { it.toFloatOrNull() ?: no("“${line.take(60)}” has something other than numbers.") }
                when (parts[0]) {
                    "" -> Unit
                    "clear" -> clear = true
                    "save" -> save = true
                    "screen" -> frame = null
                    "square" -> frame = numbers().also { if (it.size != 3 || it.any { v -> v !in 0f..1000f } || it[2] < 10) no("square needs left, top and width in thousandths of the screen.") }
                    "keep" -> {
                        val now = stands ?: no("Nothing you drew stands on the page any more, so there is nothing to keep. Give every shape.")
                        val out = Regex("[0-9]+").findAll(line).map { it.value.toIntOrNull() ?: 0 }.toSet()
                        out.firstOrNull { it !in 1..now.shapes.size }?.let { no("The drawing has no number $it, only 1 to ${now.shapes.size}.") }
                        kept = now.shapes.filterIndexed { i, _ -> i + 1 !in out }
                    }
                    else -> shape(line, frame)?.let(fresh::add)
                }
            }
            if (clear && fresh.isEmpty()) return Plan(null, false)
            if (save && kept == null && fresh.isEmpty()) kept = stands?.shapes ?: no("Nothing you drew stands on the page, so there is nothing to save.")
            val all = kept.orEmpty() + fresh
            if (all.isEmpty()) return if (kept != null) Plan(null, false) else no("It had no shape.")
            if (all.size > SHAPES) no("At most $SHAPES shapes, not ${all.size}.")
            for (t in all) if (t.words.length > 2 && all.any { it !== t && button(it, t, w, h) }) no("Words on a filled or small closed shape look like a button. Put them beside it.")
            return Plan(Drawing(all), save, kept != null, fresh.isNotEmpty())
        }

        private fun button(shape: Shape, text: Shape, w: Int, h: Int): Boolean {
            if (shape.words.isNotEmpty() || shape.fill == null && !shape.closed) return false
            val (l, t, r, b) = shape.box(w, h)
            val (tl, tt, tr, tb) = text.box(w, h)
            return minOf(r, tr) > maxOf(l, tl) && minOf(b, tb) > maxOf(t, tt) && (shape.fill != null || b - t < 4 * (tb - tt))
        }

        /** Null: nobody would see it. */
        private fun shape(line: String, frame: List<Float>?): Shape? {
            val (kind, places, rest) = SHAPE.matchEntire(line)?.destructured ?: no("“${line.take(60)}” is no shape. Use circle, oval, line, area, path or text, then numbers, a colour and w for the width.")
            if (Regex("none(?:/none)?(?: .*)?").matches(rest.trim())) return null
            val steps = path(if (kind == "path") places else places.also { if (it.any(Char::isLetter)) no("Only path has letters among its numbers.") }, kind)
            val points = steps.sumOf { it.second.size } / 2
            if (points > POINTS) no("At most $POINTS points in one shape.")
            if (steps.any { s -> s.second.any { it !in PLACES } }) no("A place in “${line.take(60)}” lies outside 0 to 1000.")
            val look = LOOK.matchEntire(rest.trim().ifEmpty { "red" }) ?: no("“${line.take(60)}”: after the numbers comes a colour, then w and a width.")
            val (ink, fill, wide, words) = look.destructured
            val said = words.trim()
            if (kind != "text" && said.isNotEmpty()) no("“${said.take(20)}” is not known. Words belong to text.")
            if (kind == "text" && (said.isEmpty() || said.length > WORDS || said.any(LocalDraft::unsafeCharacter))) no("text needs x, y, size, a colour and 1 to $WORDS plain characters.")
            val edge = colour(ink)
            val inside = if (fill.isEmpty()) null else colour(fill)
            return Shape("$kind ${places.trim()} ${rest.trim()}".trim(), frame, steps, edge, inside, wide.toFloatOrNull()?.also { if (it !in 1f..12f) no("A width is 1 to 12.") } ?: 4f, said)
        }

        /** Its steps with their numbers. As in a path of a web picture, more numbers than a letter takes repeat it. */
        private fun path(places: String, kind: String): List<Pair<Char, List<Float>>> {
            val found = Regex("[MLQCZ]|-?[0-9]+(?:\\.[0-9]+)?").findAll(places).map { it.value }.toList()
            fun need(n: IntRange, what: String) { if (found.size !in n) no("$kind needs $what.") }
            fun all() = found.map { it.toFloat() }
            when (kind) {
                "circle" -> { need(3..3, "x, y and r"); return listOf('O' to all().also { if (it[2] <= 0) no("r is more than 0.") }) }
                "oval" -> { need(4..4, "x, y, rx and ry"); return listOf('O' to all().also { if (it[2] <= 0 || it[3] <= 0) no("rx and ry are more than 0.") }) }
                "text" -> { need(3..3, "x, y and size, then a colour and the words"); return listOf('T' to all().also { if (it[2] !in 5f..300f) no("A text's size is 5 to 300.") }) }
                "line", "area" -> {
                    if (found.size < 4 || found.size % 2 != 0) no("$kind needs x and y of at least two points.")
                    return all().chunked(2).mapIndexed { i, p -> (if (i == 0) 'M' else 'L') to p } + if (kind == "area") listOf('Z' to emptyList()) else emptyList()
                }
            }
            val out = mutableListOf<Pair<Char, List<Float>>>()
            var letter = ' '
            var i = 0
            while (i < found.size) {
                if (found[i][0].isLetter()) { letter = found[i++][0]; if (letter == 'Z') { out += 'Z' to emptyList(); continue } }
                val takes = when (letter) { 'M', 'L' -> 2; 'Q' -> 4; 'C' -> 6; else -> no("A path begins with M and goes on with L, Q, C or Z.") }
                val next = found.subList(i, minOf(i + takes, found.size)).mapNotNull { it.toFloatOrNull() }
                if (next.size < takes || out.isEmpty() && letter != 'M') no("A path begins with M x y; L takes 2 numbers, Q 4 and C 6.")
                out += letter to next
                if (letter == 'M') letter = 'L'
                i += takes
            }
            if (out.size < 2) no("A path begins with M x y and goes on.")
            return out
        }

        const val PRIVATE = "This page is private or protected, so nothing is drawn on it."
        const val COVERED = "Another window lies over the page, so nothing is drawn. Close it first."
        const val MOVED = "The page moved or changed meanwhile, so nothing was drawn: the places would be wrong. Look at the new picture and give them again."

        /** For the owner, once that has happened twice in a request. */
        const val MOVING = "The page keeps moving, so I drew nothing. Hold it still for a moment and ask again."

        /** Whether [plan] may go on the glass at this very moment. [base]: what stood when it was read, and [stands]: what does now. A map tells Android nothing of its
         * places, so the picture they come from must be younger than the last time anybody [moved] the page. */
        fun holds(plan: Plan, base: Drawing?, stands: Drawing?, picture: Long?, moved: Long) =
            (!plan.kept || stands != null && stands === base) && (!plan.fresh || picture != null && picture > moved)

        /** Why nothing may be drawn on [view], or null. The same ends a drawing that stands. */
        fun refusal(view: ScreenView): String? = when {
            view.dark || view.chat || view.secret || view.unreadable || view.items.any { it.secret } || view.paymentMetadata || AgentGate.pays(view.app) || BlockedScreens.app(view.app) ||
                view.imageBlock == PictureBlock.PRIVATE || view.imageBlock == PictureBlock.REFUSED -> PRIVATE
            view.otherInFront -> COVERED
            else -> null
        }

        /** The page [now] is the one [before], and nothing on it has moved. Words that change in their place, such as a clock, do not count. */
        fun stands(before: ScreenView, now: ScreenView): Boolean {
            // A window that still slides in counts as a dialog for a moment. A real one is another window.
            if (!PreciseScroll.samePage(before.copy(dialog = now.dialog), now) || before.front != now.front) return false
            fun places(view: ScreenView) = view.items.filter { !it.passing && it.area.size == 4 && (it.text.isNotBlank() || it.hint.isNotBlank()) }
                .groupBy { listOf(it.role, it.text.ifBlank { it.hint }, it.id) }
            val old = places(before)
            val new = places(now)
            fun ScreenItem.at(o: ScreenItem) = area.zip(o.area).all { (a, b) -> kotlin.math.abs(a - b) <= 5 }
            val both = old.keys.filter { old.getValue(it).size == 1 && new[it]?.size == 1 }
            return both.all { old.getValue(it)[0].at(new.getValue(it)[0]) } && 2 * old.keys.count { it in new } >= old.size
        }
    }
}

/** The drawing that stands, on the page it was made for. It goes at the first sign that this is another page. All calls on one thread; [read] looks again and answers there. */
internal class DrawingKeeper(val drawing: Drawing, private val page: ScreenView, private val read: ((ScreenView?) -> Unit) -> Unit, private val later: (Long, () -> Unit) -> Unit,
                             private val show: (LiveEvent.Drawn) -> Unit, private val gone: (String) -> Unit) {
    @Volatile var active = true
        private set
    private var reading = false
    private var again = false
    private var missed = false
    private var holes = page.panels

    init { shown() }
    private var hidden = false
    private fun shown() { hidden = false; show(LiveEvent.Drawn(drawing, page.front, holes)) }

    /** Something on the screen changed. [window]: a window came, went or moved. It may lie under the glass now, so the drawing is out of sight until it was looked at. */
    fun changed(window: Boolean = false) {
        if (!active) return
        if (window && !hidden) { hidden = true; show(LiveEvent.Drawn(null)) }
        if (reading) { again = true; return }
        reading = true
        read(::looked)
    }

    private fun looked(now: ScreenView?) {
        if (!active) return
        val lost = now == null || now.unreadable && !now.secret
        if (!lost && (Drawing.refusal(now!!) != null || !Drawing.stands(page, now))) return clear(if (Drawing.refusal(now) != null) "page_closed" else "page_changed")
        // The same page can be empty for a moment while it is laid out again.
        if (lost && missed) return clear("no_look")
        missed = lost
        if (!lost && (hidden && !again || now!!.panels != holes)) { holes = now!!.panels; shown() }
        if (again || lost) later(AGAIN_MS) { reading = false; again = false; changed() } else reading = false
    }

    fun clear(why: String) {
        if (!active) return
        active = false
        show(LiveEvent.Drawn(null))
        gone(why)
    }
    private companion object { const val AGAIN_MS = 250L }
}
