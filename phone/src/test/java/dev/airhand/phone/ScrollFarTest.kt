package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** All the way up or down: by the list's own action, until there is no more, and never on after something ended it. */
class ScrollFarTest {
    private class Page(var left: Int, val more: (Long) -> Int = { 0 }) {
        var time = 1_000L; var moved = 0L; var steps = 0; var may: (Page) -> Boolean = { true }; var moves = true
        private var given = false
        private fun left(): Int { if (left == 0 && !given) more(time).let { if (it > 0) { left = it; given = true } }; return left }
        var tells = true; var gone = false; var refusesAt = -1; var takes = 0L
        fun go(limit: Long = 10_000, rest: Long = Scrolling.rest(Direction.DOWN)) = Scrolling.toEnd(limit, rest, 120, { may(this) }, { if (gone) null else tells && left() > 0 },
            { left() > 0 && steps != refusesAt && true.also { time += takes; steps++; if (moves) { left--; moved = time } } }, { moved }, { time }, { time += it })
    }

    @Test fun itEndsWhereThePageEnds() {
        val page = Page(10)
        assertEquals(Scrolling.Way.END, page.go())
        assertEquals(10, page.steps)
        assertTrue("${page.time}", page.time - 1_000 < 2_800)
        val up = Page(10)
        assertEquals(Scrolling.Way.END, up.go(rest = Scrolling.rest(Direction.UP)))
        assertEquals("A top is the end at once", 2_200, up.time)
        assertTrue("It was there before", Page(0).let { it.go(rest = 0) == Scrolling.Way.END && it.steps == 0 && it.time == 1_000L })
    }

    @Test fun aWebPageThatSaysTooEarlyThatItIsAtItsEndIsAskedForAStep() {
        val page = Page(10).apply { tells = false }
        assertEquals(Scrolling.Way.END, page.go(rest = 0))
        assertEquals(10, page.steps)
    }

    /** One second for what it fetches. */
    @Test fun aFeedThatFetchesMoreGoesOnAndTheTimeEndsIt() {
        val late = Page(3) { now -> if (now >= 2_360) 4 else 0 }
        assertEquals(Scrolling.Way.END, late.go())
        assertEquals(7, late.steps)
        val endless = Page(Int.MAX_VALUE)
        assertEquals(Scrolling.Way.SHORT, endless.go(Scrolling.limit(Direction.DOWN)))
        assertTrue(endless.time - 1_000 in 5_000..5_200)
        // A way up that takes longer than ten seconds. Everything has a top, so it goes on while the page moves.
        val far = Page(150)
        assertEquals(Scrolling.Way.END, far.go(Scrolling.limit(Direction.UP), rest = 0))
        assertEquals(150, far.steps)
        assertEquals(30_000L, Scrolling.limit(Direction.UP))
    }

    @Test fun theTimeAStepTakesIsPartOfThePause() {
        val page = Page(10).apply { takes = 60 }
        assertEquals(Scrolling.Way.END, page.go(rest = 0))
        assertEquals(2_200, page.time)
        val slow = Page(10).apply { takes = 200 }
        assertEquals(Scrolling.Way.END, slow.go(rest = 0))
        assertEquals("No pause is left, but it is asked in between", 3_010, slow.time)
    }

    /** The step before it arrives between the question and the step. */
    @Test fun aStepThatComesTooLateIsNotTheEndOfAFeed() {
        var now = 0L; var steps = 0; var left = 3; var late = true
        fun offers(): Boolean { if (now >= 600 && steps == 3) left = 4; return left > 0 || steps == 3 && late }
        fun step() = (left > 0).also { if (it) { left--; steps++ } else late = false }
        assertEquals(Scrolling.Way.END, Scrolling.toEnd(5_000, Scrolling.rest(Direction.DOWN), 120, { true }, ::offers, ::step, { now }, { now }, { now += it }))
        assertEquals("It went on with what came after 0.6 s", 7, steps)
        var turn = 0
        assertEquals("Once refused, then taken", Scrolling.Way.END, Page(5).let { page -> Scrolling.toEnd(5_000, 0, 120, { true }, { page.left > 0 }, { page.left > 0 && (turn++ != 2).also { if (it) page.left-- } }, { page.time }, { page.time }, { page.time += it }) })
        assertEquals(6, turn)
    }

    @Test fun nothingIsMadeAfterItWasEnded() {
        val page = Page(50).apply { may = { it.steps < 4 } }
        assertEquals(Scrolling.Way.TAKEN, page.go())
        assertEquals(4, page.steps)
        val never = Page(50).apply { may = { false } }
        assertEquals(Scrolling.Way.TAKEN, never.go())
        assertEquals(0, never.steps)
    }

    @Test fun aPageThatIsGoneIsNotAtItsEnd() {
        assertEquals(Scrolling.Way.TAKEN, Page(10).apply { gone = true }.go())
        val page = Page(0)
        page.may = { it.gone = true; true }
        assertEquals("It went with the last step", Scrolling.Way.TAKEN, page.go(rest = 0))
    }

    @Test fun aPageThatOffersMoreIsNeverAtItsEnd() {
        for (at in listOf(0, 4)) Page(50).apply { refusesAt = at }.let { assertEquals("refuses at $at", Scrolling.Way.REFUSED, it.go()); assertEquals(at, it.steps) }
        val page = Page(50).apply { moves = false }
        assertEquals("It never moved", Scrolling.Way.SHORT, page.go())
        assertTrue(page.time - 1_000 < 1_100)
        val stalls = Page(50).apply { may = { if (it.steps == 3) it.moves = false; true } }
        assertEquals("It moved and then stood", Scrolling.Way.SHORT, stalls.go())
    }

    private fun words(text: String, top: Int, visible: Boolean, left: Int = 0, right: Int = 1000) = RawNode("View", text = text, bounds = listOf(left, top, right, top + 10), visible = visible)
    private fun web(vararg parts: RawNode) = RawNode("WebView", bounds = listOf(0, 0, 1000, 2000), scrollable = true, children = parts.toList())
    @Test fun aWebPageJumpsToItsFirstOrLastWordsOutOfSight() {
        val page = web(words("Stays on top", 0, true), words("First", 0, false), words("Second", 0, false), words("Here", 900, true), words("Later", 1990, false),
            words("Last", 1990, false), words("", 1990, false), words("Banner", 1900, true))
        assertEquals("First", Scrolling.farthest(page, Direction.UP)?.text)
        assertEquals("Last", Scrolling.farthest(page, Direction.DOWN)?.text)
        val top = web(*page.children.filter { it.text !in setOf("First", "Second") }.toTypedArray())
        assertNull("It is there already", Scrolling.farthest(top, Direction.UP))
    }

    @Test fun aJumpNeverGoesBesideThePageOrIntoAPartThatScrollsByItself() {
        val last = words("Last", 1990, false)
        fun part(scrolls: Boolean) = RawNode("View", bounds = listOf(0, 1900, 1000, 2000), scrollable = scrolls, children = listOf(words("Card", 1990, false)))
        assertEquals("Card", Scrolling.farthest(web(last, part(false)), Direction.DOWN)?.text)
        assertEquals("Last", Scrolling.farthest(web(last, part(true)), Direction.DOWN)?.text)
        for ((left, right) in listOf(1000 to 1900, 800 to 1200, 1000 to 1000, -900 to 0)) assertEquals("$left", "Last", Scrolling.farthest(web(last, words("Aside", 1990, false, left, right)), Direction.DOWN)?.text)
        assertNull("Hidden in the middle of the page", Scrolling.farthest(web(words("Folded", 1200, false)), Direction.DOWN))
    }

    @Test fun onlyAPageThatCannotDoItIsThePlanners() {
        val far = Act.Scroll(null, Direction.UP, far = true)
        assertTrue(Scrolling.taken(far, Done.Refused(Scrolling.TAKEN, untouched = true)))
        assertTrue("Another window came", Scrolling.taken(far, Done.Refused(Hands.CHANGED, untouched = true)))
        assertFalse(Scrolling.taken(far, Done.Refused(Scrolling.UNSURE, untouched = true)))
        assertFalse(Scrolling.taken(far.copy(far = false), Done.Refused(Hands.CHANGED, untouched = true)))
    }

    private fun list(vararg actions: String, role: String = "WebView") = RawNode(role, bounds = listOf(0, 0, 1000, 2000), scrollable = true, scrollActions = actions.toSet())
    @Test fun onlyAnActionThatSurelyGoesUpOrDown() {
        assertEquals("up", Scrolling.onward(list("up", "backward", "down"), Direction.UP))
        assertEquals("forward", Scrolling.onward(list("forward", role = "ListView"), Direction.DOWN))
        assertNull("Forward may be the next tab", Scrolling.onward(list("forward"), Direction.DOWN))
        assertEquals("What it would be", "up", Scrolling.onward(list("down", "forward"), Direction.UP))
        assertEquals("backward", Scrolling.onward(list("forward", role = "ListView"), Direction.UP))
        assertNull(Scrolling.onward(list("left", "right"), Direction.UP))
        assertNull(Scrolling.onward(list(), Direction.UP))
        assertNull(Scrolling.onward(list("up"), Direction.LEFT))
        assertTrue("It says that it is at its top", Scrolling.ends(list("down", "forward"), Direction.UP))
        assertFalse(Scrolling.ends(list(), Direction.UP))
        val loading = RawNode("ListView", bounds = listOf(0, 0, 1000, 2000), scrollable = true, scrollActions = setOf("backward"), children = listOf(RawNode("ProgressBar", bounds = listOf(0, 1900, 1000, 2000))))
        assertFalse("It is fetching more", Scrolling.ends(loading, Direction.DOWN))
    }

    @Test fun onlyTheListReadAnewSaysThatItIsAtItsEnd() {
        val (end, refused) = Scrolling.Way.END to Scrolling.Way.REFUSED
        val low = list("up", "backward"); val still = list("down", "forward")
        assertTrue(Scrolling.there(low, Direction.DOWN, end, web = false))
        assertFalse("More came meanwhile", Scrolling.there(list("up", "down"), Direction.DOWN, end, web = false))
        for (way in listOf(Scrolling.Way.SHORT, Scrolling.Way.TAKEN)) for (web in listOf(true, false)) assertFalse(Scrolling.there(low, Direction.DOWN, way, web))
        assertFalse("It refused and offers more", Scrolling.there(still, Direction.DOWN, refused, web = false))
        assertTrue("A web page with no words left", Scrolling.there(still, Direction.DOWN, refused, web = true))
        assertFalse(Scrolling.there(web(words("Later", 1990, false)), Direction.DOWN, refused, web = true))
        assertFalse(Scrolling.there(web(RawNode("ProgressBar", bounds = listOf(0, 1900, 1000, 2000))), Direction.DOWN, refused, web = true))
    }
}
