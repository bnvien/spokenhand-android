package dev.airhand.phone

/**
 * What the voice silently knows of the phone. Two models work at the same time: the planner sees the screen and works on it, the
 * voice talks to the owner. The planner gets what was said ([SessionTranscript]); this is the other direction: the app in front and what
 * its page shows, the step that runs and what was found. The voice never says it by itself, and the owner's choice of updates does not
 * change it. It is data in the silent channel, never an instruction.
 *
 * It holds back what the voice must not have: a page that asks for private details, a page of an app that forbids pictures of it, a dark or
 * locked phone and a request that rests on a saved personal fact ([withheld]). One for each request. Used on the agent thread.
 */
internal class PhoneNow(private val log: WorkLog, private val withheld: () -> Boolean, private val tell: (Facts) -> Unit) : WorkLog by log {
    /**
     * Live takes in about 200 tokens a second, and whatever follows waits for them (390 tokens made its first word 0.4 s
     * later, and an answer right behind them 1.3 s). So the same is ready in three sizes: [about], the page by its first line, for within an
     * outcome, [brief] for when someone speaks or a task runs, and [more], all the rest one message holds, for a pause.
     */
    class Facts(val about: String?, val brief: String, val more: String? = null)

    private var page: Page? = null
    private var step: String? = null
    private var found = ""
    private var last: Facts? = null

    override fun seen(view: ScreenView) {
        log.seen(view)
        page = page(view)
        tell()
    }

    override fun noted(facts: String) {
        log.noted(facts)
        if (page == null || withheld()) return
        found = Notes.join(found, facts)
        tell()
    }

    /** [words]: already cleared for speech ([SpokenStep]). */
    fun doing(words: String?) {
        if (words == null || words == step) return
        step = words
        tell()
    }

    private fun tell() {
        val open = page.takeUnless { withheld() }
        val now = if (open == null) hidden else facts(open, step, Notes.lines(found))
        if (same(now.brief, last?.brief) && same(now.more, last?.more)) return
        last = now
        tell(now)
    }

    /** [lines] whole, best first: the title if there is one, then what the page shows in the order it is read. */
    private class Page(val app: String, val lines: List<String>)

    companion object {
        /** A line in the short forms, and in the long one. */
        private const val LINE = 60
        private const val WHOLE = 300
        /** Tokens of the short form. */
        private const val BRIEF_MOST = 140
        /** Of the page in any case, whatever was found. */
        private const val FIRST = 3
        /** A control no larger than this, in thousandths of the screen, is an icon or a short button and not what a page is about. */
        private const val SMALL = 150
        /** Neither what the owner writes nor what only operates the page. */
        private val passed = setOf("button", "field", "list", "image", "progress")
        private val digits = Regex("\\d+")
        /** The first line of a page, and those after it. */
        private val shows = Regex("""("shows":\["(?:[^"\\]|\\.)*")((?:,"(?:[^"\\]|\\.)*")*)]""")
        private const val NOW = "The phone now, for your information only: "
        private const val MORE = "More of the same page, for your information only: "
        /** In place of what is held back, so that the voice does not go by the page before it. */
        const val HIDDEN = NOW + "you are not told which page is open."
        private val hidden = Facts(null, HIDDEN)

        /** The app and page in front, before a request. */
        fun of(view: ScreenView) = page(view)?.let { facts(it, null, emptyList()) } ?: hidden

        /** Whether two of these say the same. Below the first line a clock or a counter that went on makes no other page. */
        fun same(a: String?, b: String?) = a == b || a != null && b != null && still(a) == still(b)
        private fun still(text: String) = shows.replace(text) { it.groupValues[1] + it.groupValues[2].replace(digits, "0") + "]" }

        /** While a task runs, one message in this time is enough. The newest counts, and an outcome never waits for it. */
        const val EVERY_MS = 3_000L

        private fun page(view: ScreenView): Page? {
            if (view.unshown || view.imageBlock == PictureBlock.REFUSED || view.dark || view.secret || view.unreadable || view.appName.isBlank() || view.items.any { it.secret } || PrivateScreens.told(view)) return null
            // On most pages nothing is marked as a heading. What a page is about then stands in its first lines.
            var title: String? = null
            val lines = mutableListOf<String>()
            val chosen = view.items.filter { it.selected && it.area.size == 4 }
            for (item in view.items) {
                val text = item.text.replace('\n', ' ').trim()
                if (item.passing || item.unspoken || item.role in passed || text.none(Char::isLetterOrDigit) || small(item)) continue
                // A choice that is not made says nothing, nor do the ways to other pages beside the open one. A switch that is off does.
                if (item.role == "radio" && item.checked == false) continue
                if (item.checked == null && !item.selected && chosen.any { it.area[1] == item.area.getOrNull(1) && it.area[3] == item.area.getOrNull(3) }) continue
                val state = item.checked?.let { if (it) " (on)" else " (off)" } ?: if (item.selected) " (selected)" else ""
                val line = SessionThread.clip(text, WHOLE) + state
                // A row is read with all it holds, and its parts once more by themselves.
                if (line == title || lines.any { line in it }) continue
                // Further down a heading is one of a part of the page.
                if (item.role == "heading" && title == null && lines.size < FIRST) title = line else lines += line
            }
            return Page(SessionThread.clip(view.appName, LINE), listOfNotNull(title) + lines)
        }

        private fun small(item: ScreenItem) = item.role == "row" && item.area.size == 4 && item.area[2] - item.area[0] <= SMALL && item.area[3] - item.area[1] <= SMALL

        /** Short, with its state still at its end. */
        private fun short(line: String): String {
            val state = Regex(""" \((?:on|off|selected)\)$""").find(line)?.value.orEmpty()
            return SessionThread.clip(line.removeSuffix(state), LINE) + state
        }

        private fun facts(page: Page, step: String?, found: List<String>): Facts {
            val lines = page.lines.map(::short)
            fun text(shown: Int, kept: Int) = NOW + EngineJson.write(linkedMapOf<String, Any?>("app" to page.app).apply {
                if (shown > 0) put("shows", lines.take(shown))
                step?.let { put("doing", it) }
                if (kept > 0) put("found", found.takeLast(kept).map(::short))
            })
            var shown = most(minOf(if (found.isEmpty()) FIRST else FIRST - 1, lines.size)) { LiveTokens.fits(text(it, 0), BRIEF_MOST) }
            val kept = most(found.size) { LiveTokens.fits(text(shown, it), BRIEF_MOST) }
            while (shown < lines.size && LiveTokens.fits(text(shown + 1, kept), BRIEF_MOST)) shown++
            // Live is told so with the outcome itself: that costs no time, and it then calls the thing by its name.
            val about = lines.firstOrNull()?.let { " (On the phone's screen: " + EngineJson.write(page.app) + ", " + EngineJson.write(it) + ".)" }
            return Facts(about, text(shown, kept), more(page.lines.filterIndexed { i, line -> i >= shown || line != lines[i] },
                found.filterIndexed { i, line -> i < found.size - kept || line != short(line) }))
        }

        /** What the short form left out or cut: the newest findings, at most half of the room if the page has more to say, then the page. */
        private fun more(lines: List<String>, found: List<String>): String? {
            if (lines.isEmpty() && found.isEmpty()) return null
            fun text(shown: Int, kept: Int) = MORE + EngineJson.write(linkedMapOf<String, Any?>().apply {
                if (kept > 0) put("found", found.takeLast(kept))
                if (shown > 0) put("shows", lines.take(shown))
            })
            val kept = most(found.size) { LiveTokens.fits(text(0, it), if (lines.isEmpty()) LiveTokens.MOST else LiveTokens.MOST / 2) }
            val shown = most(lines.size) { LiveTokens.fits(text(it, kept)) }
            return if (shown + kept == 0) null else text(shown, kept)
        }

        /** The most of [all] that still fits. */
        private fun most(all: Int, fits: (Int) -> Boolean): Int {
            var n = 0
            while (n < all && fits(n + 1)) n++
            return n
        }
    }
}
