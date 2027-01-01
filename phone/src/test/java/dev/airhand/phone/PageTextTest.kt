package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The exact text of items and pages, joined from what the phone sees of them, and ranges by their first and last words. */
class PageTextTest {
    private fun node(role: String, text: String = "", top: Int = 0, bottom: Int = 0, left: Int = 0, right: Int = 1000, children: List<RawNode> = emptyList(), visible: Boolean = true,
                     desc: String = "", scrollable: Boolean = false, editable: Boolean = false, secret: Boolean = false, web: String = "", row: Int = -1, hint: String = "",
                     showingHint: Boolean = false, clickable: Boolean = false, actions: Set<String>? = null) =
        RawNode(role, text = text, desc = desc, hint = hint, bounds = listOf(left, top, right, bottom), visible = visible, clickable = clickable, editable = editable, scrollable = scrollable,
            children = children, secret = secret, showingHint = showingHint, scrollActions = actions, row = row, web = web)
    private fun text(root: RawNode) = PageText.text(PageText.pieces(root))

    private val letter = "Dear Ines,\n\nthe boat leaves at 7:05.\tBring “warm” clothes – it’s 4\u00a0°C.\n\n  • rope\n  • 🧭 compass\n\nBest,\nOle " + "and the crew. ".repeat(60)

    @Test fun aTextKeepsEveryCharacterHoweverLongItIs() {
        assertTrue(letter.length > 450)
        val page = node("FrameLayout", bottom = 2000, children = listOf(node("TextView", letter, 100, 900), node("Button", "Reply", 900, 1000, clickable = true), node("TextView", "Sent at noon", 1000, 1100)))
        assertEquals("$letter\nSent at noon", text(page))
        // Next to each other: a name and its time.
        assertEquals("Ines 7:05\nHello", text(node("FrameLayout", bottom = 2000, children = listOf(node("TextView", "Ines", 0, 50, 0, 400), node("TextView", "7:05", 0, 50, 700, 900), node("TextView", "Hello", 60, 110)))))
        // A row that repeats its parts says them once. A description counts only where there is no text.
        assertEquals("Ines, 7:05", text(node("ViewGroup", "Ines, 7:05", 0, 100, children = listOf(node("TextView", "Ines", 0, 100)))))
        assertEquals("A spoken row", text(node("FrameLayout", bottom = 2000, children = listOf(node("ViewGroup", desc = "A spoken row", bottom = 100), node("ImageView", desc = "Photo of a boat", top = 100, bottom = 300)))))
    }

    @Test fun nothingPrivateAndNothingHiddenIsRead() {
        val page = node("FrameLayout", bottom = 2000, children = listOf(
            node("EditText", "hunter2", 0, 100, editable = true, secret = true),
            node("EditText", "Your name", 100, 200, editable = true, hint = "Your name", showingHint = true),
            node("EditText", "A draft\nof two lines", 200, 300, editable = true, hint = "Message"),
            node("TextView", "Not shown at all", 300, 400, visible = false),
            node("LinearLayout", "Code 4711", 400, 500, children = listOf(node("EditText", "4711", 400, 500, editable = true, secret = true)))))
        assertEquals("A draft\nof two lines", text(page))
    }

    @Test fun whatAPageHoldsOutOfSightIsReadAndAnotherTabIsNot() {
        // Android cuts the place of a part that is out of sight at the edge of what is around it.
        val scroll = node("ScrollView", top = 100, bottom = 1000, scrollable = true, actions = setOf("forward", "down"), children = listOf(node("LinearLayout", top = 100, bottom = 1000, children = listOf(
            node("TextView", "Seen", 100, 200), node("TextView", "Below", 1500, 1000, visible = false), node("TextView", "Hidden here", 300, 400, visible = false),
            node("TextView", "Other tab", 1500, 1000, 1000, 1000, visible = false)))))
        val pieces = PageText.pieces(node("FrameLayout", bottom = 2000, children = listOf(node("TextView", "Title", 0, 100), scroll)))
        assertEquals(listOf("Title", "Seen", "Below"), pieces.map { it.text })
        assertEquals(listOf(false, true, true), pieces.map { it.inside })
        assertEquals(listOf(false, false, true), pieces.map { it.hidden })
    }

    @Test fun aLinkInASentenceOfAWebPageBreaksNoLine() {
        val sentence = node("View", top = 0, bottom = 100, web = "paragraph", children = listOf(node("TextView", "See ", 0, 50, 0, 80, web = "staticText"),
            node("View", "the tide table", 0, 50, 80, 300, web = "link", clickable = true), node("TextView", ", then sail.", 0, 100, 0, 1000, web = "staticText")))
        val next = node("View", top = 120, bottom = 200, web = "paragraph", children = listOf(node("TextView", "Good wind!", 120, 200, web = "staticText")))
        assertEquals("See the tide table, then sail.\nGood wind!", text(node("WebView", bottom = 2000, scrollable = true, children = listOf(sentence, next))))
    }

    @Test fun aSmallWindowOverThePageIsNotThePage() {
        val app = { words: String -> RawWindow("app", "mail", "Mail", node("FrameLayout", bottom = 2000, children = if (words.isEmpty()) emptyList() else listOf(node("TextView", words, 100, 200))), true, listOf(0, 0, 1000, 2000), id = 1) }
        val preview = RawWindow("dialog", "android.ui", "", node("FrameLayout", top = 1800, bottom = 1950, right = 300, children = listOf(node("TextView", "Text copied", 1800, 1950, right = 300))), false, listOf(0, 1800, 300, 1950), id = 2)
        val question = RawWindow("dialog", "mail", "", node("FrameLayout", top = 500, bottom = 1500, children = listOf(node("TextView", "Discard the draft?", 600, 700))), true, listOf(0, 500, 1000, 1500), id = 3)
        fun chosen(vararg windows: RawWindow) = PageText.window(windows.toList(), checkNotNull(ScreenReader.summarize(windows.toList(), 1000, 2000, { it }).first))?.id
        assertEquals(1, chosen(preview, app("Dear Ines")))
        // Also when the app tells Android no word of its own.
        assertEquals(1, chosen(preview, app("")))
        assertEquals(3, chosen(question, app("Dear Ines")))
        assertEquals(1, chosen(app("Dear Ines")))
    }

    // ---- Ranges

    private fun cut(text: String, from: String, to: String) = PageText.find(text, from, to).let { f -> f.range?.let(text::substring) ?: "${f.miss!!.first} ${f.miss!!.count}" }

    @Test fun aRangeIsTakenFromTheTextItselfNotFromThePlannersWords() {
        assertEquals("the boat leaves at 7:05.\tBring “warm” clothes – it’s 4\u00a0°C.", cut(letter, "the boat leaves", "clothes – it's 4 °C."))
        assertEquals("“warm” clothes", cut(letter, "\"warm\"", "clothes"))
        assertEquals("  • rope\n  • 🧭", cut(letter, "", "🧭").substringAfter("C.\n\n"))
        assertEquals(letter, cut(letter, "", ""))
        assertEquals("Dear Ines,", cut(letter, "Dear Ines,", "Dear Ines,"))
        assertEquals("DEAR ines", cut("DEAR ines · 7:05", "dear Ines", "ines"))
        assertEquals("Ines\nHello", cut("Ines\nHello", "Ines · Hello", "hello"))
    }

    @Test fun wordsThatStandThereTwiceOrNotAtAllNameNothing() {
        val twice = "Total: 5\nTax: 1\nTotal: 6"
        assertEquals("true 2", cut(twice, "Total", ""))
        assertEquals("false 2", cut("$twice\nTotal: 7", "Tax", "Total"))
        assertEquals("true 0", cut(twice, "Sum", ""))
        assertEquals("false 0", cut(twice, "Tax", "Dear"))
        // The last words count from the first ones on, and a name is not a part of a longer one.
        assertEquals("Tax: 1\nTotal", cut(twice, "Tax", "Total"))
        assertEquals("Paul", cut("Pauline and Paul", "Paul", "Paul"))
        assertEquals("東京都", cut("これは東京都です", "東京", "都"))
    }

    @Test fun theLongTextComesInPartsThatMakeItUpAgain() {
        val long = (1..3_000).joinToString("\n") { "Line $it 🧭" }
        val parts = PageText.parts(long)
        assertTrue(parts.size > 3 && parts.all { it.length <= PageText.PART })
        assertEquals(long, parts.joinToString(""))
        assertEquals("🧭".repeat(9_001), PageText.parts("🧭".repeat(9_001)).also { all -> assertTrue(all.none { it.last().isHighSurrogate() }) }.joinToString(""))
    }

    // ---- A page that has to be moved

    /** Rows of [high] pixels in a window of 1,000, as a list gives them: only those in sight. */
    private class Lazy(val rows: MutableList<String>, val high: Int = 130, val numbered: Boolean = false, var at: Int = 0, val pinned: Boolean = false, val stop: Int = 99) : PageReader.Page {
        val pane = 100..1100
        var looks = 0
        var downs = 0
        var change: (Lazy) -> Unit = {}
        var window = "app#1"
        private val end get() = maxOf(0, rows.size * high - 1000)
        override val least = 40
        override fun look(): PageLook? {
            if (++looks > stop) return null
            change(this)
            val seen = rows.indices.filter { it * high < at + 1000 && (it + 1) * high > at }.map { i ->
                PageText.Piece(rows[i], listOf(0, maxOf(100, 100 + i * high - at), 1000, minOf(1100, 100 + (i + 1) * high - at)), inside = true, row = if (numbered) i else -1) }
            val head = if (pinned) listOf(PageText.Piece("Pinned", listOf(0, 100, 1000, 140), inside = true)) else emptyList()
            return PageLook(window, listOf(PageText.Piece("Title", listOf(0, 0, 1000, 100))) + head + seen + PageText.Piece("Footer", listOf(0, 1100, 1000, 1200)), pane, at > 0, at < end)
        }
        override fun down(pixels: Int): Boolean { downs++; at = minOf(end, at + pixels); return true }
        override fun up(pixels: Int): Boolean { check(pixels <= at) { "pulled past the beginning" }; at -= pixels; return true }
        override fun back(): Boolean { at = maxOf(0, at - 1000); return true }
    }
    private fun rows(n: Int) = MutableList(n) { "Row number ${it + 1}" }
    private fun read(page: Lazy, reach: PageReader.Reach) = PageReader(page) { 0L }.read(reach)
    private fun whole(rows: List<String>) = "Title\n" + rows.joinToString("\n") + "\nFooter"

    @Test fun aListIsJoinedWithoutDoublesAndGapsAndStandsWhereItStood() {
        for (n in listOf(3, 9, 20, 41, 60)) for (high in listOf(90, 130, 333, 700)) for (at in listOf(0, 77, 900)) {
            val page = Lazy(rows(n), high)
            page.at = minOf(at, maxOf(0, n * high - 1000))
            val stood = page.at
            val all = read(page, PageReader.Reach.ALL)
            if (all.end == PageReader.End.LIMIT) continue
            assertEquals("$n $high $at", whole(page.rows), all.text)
            assertTrue(all.top && all.bottom && all.returned && all.stale.isEmpty())
            assertTrue("$n $high $at: ${page.at} $stood", kotlin.math.abs(page.at - stood) <= page.least / 2)
        }
        // Down only: from what is seen now. Up only: as far as what is seen now.
        val page = Lazy(rows(40), at = 2000)
        val down = read(page, PageReader.Reach.DOWN)
        assertTrue(down.text.startsWith("Title\nRow number 16\n") && down.text.endsWith("Row number 40\nFooter") && !down.top && down.bottom)
        val up = read(page, PageReader.Reach.UP)
        assertTrue(up.text, up.text.startsWith("Title\nRow number 1\n") && "Row number 23" in up.text && "Row number 35" !in up.text && up.top && !up.bottom)
        assertEquals(2000, page.at)
        // What is there now costs no move.
        assertFalse(read(page, PageReader.Reach.HERE).moved)
    }

    @Test fun equalRowsAreToldApartOrNotJoinedAtAll() {
        val same = MutableList(30) { if (it % 3 == 0) "OK" else "Step $it" }
        assertEquals(whole(same), read(Lazy(same), PageReader.Reach.ALL).text)
        val alike = MutableList(30) { "OK" }
        assertEquals(PageReader.End.CHANGED, read(Lazy(alike), PageReader.Reach.ALL).end)
        assertEquals(whole(alike), read(Lazy(alike, numbered = true), PageReader.Reach.ALL).text)
        // A heading that stays while the rows move below it is read once.
        val pinned = read(Lazy(rows(30), pinned = true), PageReader.Reach.ALL).text
        assertEquals(1, pinned.split("Pinned").size - 1)
        assertEquals(30, pinned.split("Row number").size - 1)
    }

    @Test fun aPageThatChangesWhileItIsReadIsNeverJoinedAsIfItHadNot() {
        // New rows above push the rest down in the middle of the reading.
        val page = Lazy(rows(40)).apply { change = { if (looks == 3) { rows.addAll(5, List(9) { "New $it" }); rows[12] = "Another" } } }
        val read = read(page, PageReader.Reach.ALL)
        assertTrue(read.end == PageReader.End.CHANGED || read.stale.isNotEmpty())
        // A row that reads differently afterwards is known by its place.
        val late = Lazy(rows(20)).apply { change = { if (looks == 4) rows[1] = "Row number 2, edited" } }
        val stale = read(late, PageReader.Reach.ALL)
        assertEquals(setOf(2), stale.stale)
        assertTrue(PageText.touched(stale.pieces, PageText.find(stale.text, "Row number 1", "Row number 3").range!!).any { it in stale.stale })
        assertFalse(PageText.touched(stale.pieces, PageText.find(stale.text, "Row number 7", "Row number 9").range!!).any { it in stale.stale })
        // Another window, and the owner's hand or a lock.
        assertEquals(PageReader.End.CHANGED, read(Lazy(rows(40)).apply { change = { if (looks == 3) window = "other#2" } }, PageReader.Reach.ALL).end)
        val stopped = Lazy(rows(40), stop = 3)
        assertEquals(PageReader.End.STOPPED, read(stopped, PageReader.Reach.ALL).end)
        assertEquals(3, stopped.downs)
    }

    @Test fun reviewOverlapRetryCannotJoinAnotherWindow() {
        val page = Lazy(rows(15), high = 100).apply {
            change = {
                when (looks) {
                    2 -> rows[5] = "Loading"
                    3 -> {
                        window = "app#2"
                        rows[5] = "Row number 6"
                        rows[14] = "Only in the next window"
                    }
                }
            }
        }
        val result = read(page, PageReader.Reach.ALL)
        assertFalse("Text from a second window was returned as part of the first",
            result.end == PageReader.End.DONE && "Only in the next window" in result.text)
    }

    @Test fun reviewPartialSecondPageCannotPassAsAnExactCopy() {
        val list = Lazy(rows(15), high = 100)
        val page = object : PageReader.Page by list {
            override fun look(): PageLook {
                val view = checkNotNull(list.look())
                if (list.at == 0) return view
                return PageLook(view.window, view.pieces.filterNot { it.text == "Row number 12" },
                    view.pane, view.up, view.down, partial = true)
            }
        }
        val result = PageReader(page) { 0L }.read(PageReader.Reach.ALL)
        assertFalse("One row was unread but the page qualified as a complete copy",
            result.end == PageReader.End.DONE && !result.partial && result.top && result.bottom &&
                result.stale.isEmpty() && result.text != whole(list.rows))
    }

    /** A gap in any look that the text is made of is told. One on the way, or on the way back, takes nothing from the text. */
    @Test fun onlyAGapInTheTextItselfMakesAReadingPartial() {
        fun partial(at: Int, reach: PageReader.Reach, gap: (Lazy) -> Boolean): Boolean {
            val list = Lazy(rows(40), at = at)
            val page = object : PageReader.Page by list {
                override fun look() = checkNotNull(list.look()).let { PageLook(it.window, it.pieces, it.pane, it.up, it.down, partial = gap(list)) }
            }
            return PageReader(page) { 0L }.read(reach).also { assertEquals(PageReader.End.DONE, it.end) }.partial
        }
        for (reach in listOf(PageReader.Reach.ALL, PageReader.Reach.DOWN)) {
            assertFalse(partial(0, reach) { false })
            assertTrue("in the middle", partial(0, reach) { it.downs == 2 })
            assertTrue("at the end", partial(0, reach) { it.at == 40 * 130 - 1000 })
        }
        assertFalse("on the way up", partial(2_000, PageReader.Reach.ALL) { it.looks == 2 })
        assertTrue("at the beginning", partial(2_000, PageReader.Reach.UP) { it.at == 0 })
    }

    @Test fun aStopOrALockOnTheWayBackEndsTheReadingToo() {
        for (stop in 4..20) {
            val page = Lazy(rows(40), stop = stop)
            val read = read(page, PageReader.Reach.ALL)
            assertTrue("$stop", read.end == PageReader.End.STOPPED || read.returned && page.at == 0)
        }
    }

    @Test fun aPageThatBecomesAnotherOneOnTheWayUpIsNoReadingOfTheFirst() {
        val page = Lazy(rows(40), at = 2_000).apply { change = { if (looks == 3) for (i in rows.indices) rows[i] = "Other ${i + 1}" } }
        assertEquals(PageReader.End.CHANGED, read(page, PageReader.Reach.ALL).end)
        // A heading that stays and rows that come on top are no other page.
        assertEquals(PageReader.End.DONE, read(Lazy(rows(40), at = 2_000, pinned = true), PageReader.Reach.ALL).end)
        assertEquals(PageReader.End.DONE, read(Lazy(rows(40), at = 2_000).apply { change = { if (looks == 3) rows.add(0, "New") } }, PageReader.Reach.ALL).end)
    }

    @Test fun aPageThatIsNeverMovedSaysWhatIsMissing() {
        assertEquals(false to true, PageText.ways(RawNode("ScrollView", scrollable = true, scrollActions = setOf("down"))))
        assertEquals(true to true, PageText.ways(RawNode("ScrollView", scrollable = true)))
        assertEquals(false to false, PageText.ways(null))
        val page = object : PageReader.Page {
            override val least = 40
            override fun look() = PageLook("settings#1", listOf(PageText.Piece("Battery", emptyList())), null, up = false, down = true)
            override fun down(pixels: Int) = error("Moved")
            override fun up(pixels: Int) = error("Moved")
            override fun back() = error("Moved")
        }
        val read = PageReader(page) { 0L }.read(PageReader.Reach.ALL)
        assertEquals(true to false, read.top to read.bottom)
    }

    @Test fun aReadingServesNoLongerOnceItsPageWasUsed() {
        for (act in listOf(Act.Tap(1), Act.Type(1, "x"), Act.Paste(1), Act.LongPress(1), Act.TapAt(1, 1))) assertTrue("$act", PageText.mayChange(act))
        for (act in listOf(Act.Copy(1), Act.Scroll(null, Direction.DOWN), Act.OpenApp("Mail"), Act.Home)) assertFalse("$act", PageText.mayChange(act))
    }

    /** A page that begins with a picture of [high] pixels and a title below it. [bar]: how the title goes on once the picture is away. */
    private class Pictured(val high: Int, val bar: Bar, val rows: MutableList<String> = MutableList(30) { "Row number ${it + 1}" }) : PageReader.Page {
        enum class Bar { OUTSIDE, INSIDE, OTHER_WORDS, GONE }
        var at = 0
        var ups = 0
        var change: (Pictured) -> Unit = {}
        private val end get() = high + 200 + rows.size * 100 - 1000
        override val least = 40
        private fun piece(text: String, top: Int, bottom: Int, inside: Boolean = true) = PageText.Piece(text, listOf(0, maxOf(100, top), 1000, minOf(1100, bottom)), inside = inside)
        override fun look(): PageLook {
            change(this)
            val small = at > high * 2 / 3
            val above = if (small && bar == Bar.OUTSIDE) listOf(piece("Title", 0, 100, inside = false), piece("Date", 0, 100, inside = false)) else emptyList()
            val stuck = if (!small) emptyList() else when (bar) {
                // The bar goes on shrinking, so it never stands quite where it stood.
                Bar.INSIDE -> listOf(piece("Title", 100, 220 - minOf(60, at / 50)), piece("Date", 220 - minOf(60, at / 50), 240))
                Bar.OTHER_WORDS -> listOf(piece("Title in short", 100, 200))
                else -> emptyList()
            }
            val title = if (small) emptyList() else listOf("Title" to high, "Date" to high + 100)
            val seen = (title + rows.mapIndexed { i, row -> row to high + 200 + i * 100 }).map { (text, top) -> Triple(text, 100 + top - at, 200 + top - at) }
                .filter { (_, top, bottom) -> top < 1100 && bottom > 100 }.map { (text, top, bottom) -> piece(text, top, bottom) }
            return PageLook("app#1", above + stuck + seen, 100..1100, at > 0, at < end)
        }
        override fun down(pixels: Int): Boolean { at = minOf(end, at + pixels); return true }
        override fun up(pixels: Int): Boolean { ups++; at -= pixels; return true }
        override fun back(): Boolean { ups++; at = maxOf(0, at - 1000); return true }
    }

    @Test fun aHeadingThatShrinksSticksOrGoesIsNoChangeOfThePage() {
        // With 790 nothing but the title is in sight at first, with 400 some rows are.
        for (bar in listOf(Pictured.Bar.OUTSIDE, Pictured.Bar.INSIDE, Pictured.Bar.OTHER_WORDS)) for (high in listOf(400, 790)) {
            val page = Pictured(high, bar)
            val read = PageReader(page) { 0L }.read(PageReader.Reach.DOWN, exact = false)
            assertEquals("$bar $high", PageReader.End.DONE, read.end)
            val lines = read.text.lines()
            assertEquals("$bar $high", page.rows, lines.filter { it.startsWith("Row") })
            assertEquals("$bar $high", 1, lines.count { it == "Title" })
            assertTrue("$bar $high", read.bottom && !read.returned && page.ups == 0)
        }
    }

    @Test fun nothingUncertainIsJoinedForACopy() {
        // Rows connect the two looks, and the title was read before: a copy may go across that.
        val inside = PageReader(Pictured(400, Pictured.Bar.INSIDE)) { 0L }.read(PageReader.Reach.DOWN)
        assertTrue(inside.end == PageReader.End.DONE && !inside.loose)
        // New words between them, or no row in both looks, is not enough. To answer from, it is, and the reading says so.
        for ((bar, high) in listOf(Pictured.Bar.OTHER_WORDS to 400, Pictured.Bar.OUTSIDE to 790)) {
            assertEquals("$bar", PageReader.End.CHANGED, PageReader(Pictured(high, bar)) { 0L }.read(PageReader.Reach.DOWN).end)
            assertTrue("$bar", PageReader(Pictured(high, bar)) { 0L }.read(PageReader.Reach.DOWN, exact = false).loose)
        }
    }

    @Test fun aPageThatBecameAnotherOneEndsTheReadingForAnAnswerToo() {
        val other = Pictured(400, Pictured.Bar.OUTSIDE).apply { change = { if (at > 0) rows.indices.forEach { i -> rows[i] = "Other ${i + 1}" } } }
        val read = PageReader(other) { 0L }.read(PageReader.Reach.DOWN, exact = false)
        assertEquals(PageReader.End.CHANGED, read.end)
        assertTrue("Other" !in read.text && !read.bottom)
        assertEquals(PageReader.End.CHANGED, PageReader(Lazy(MutableList(30) { "OK" })) { 0L }.read(PageReader.Reach.DOWN, exact = false).end)
    }

    @Test fun readingForAnAnswerLeavesThePageWhereItEnded() {
        val page = Lazy(rows(40))
        val read = PageReader(page) { 0L }.read(PageReader.Reach.ALL, exact = false)
        assertEquals(whole(page.rows), read.text)
        assertEquals(40 * 130 - 1000, page.at)
        // What the page shows then belongs to that reading.
        assertTrue(!read.returned && PageReader.run(read.pieces, read.stood) >= 0 && read.stood.last().text == "Row number 40")
    }

    @Test fun anEndlessListEndsAtTheLimit() {
        val page = Lazy(MutableList(5_000) { "Row number ${it + 1}" })
        val read = read(page, PageReader.Reach.DOWN)
        assertEquals(PageReader.End.LIMIT, read.end)
        assertTrue(!read.bottom && read.returned && page.downs <= PageReader.MOST_STEPS + 2)
        assertEquals(0, page.at)
    }
}
