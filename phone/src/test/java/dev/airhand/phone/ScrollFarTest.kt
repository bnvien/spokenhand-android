package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** All the way up or down: by the list's own action, until there is no more, and never on after something ended it. */
class ScrollFarTest {
    private class Page(var left: Int, val more: (Long) -> Int = { 0 }) {
        var time = 1_000L; var moved = 0L; var steps = 0; var may: (Page) -> Boolean = { true }; var moves = true
        private var given = false
        private fun left(): Int { if (left == 0 && !given) more(time).let { if (it > 0) { left = it; given = true } }; return left }
        var tells = true; var gone = false
        fun go(limit: Long = 10_000, rest: Long = 600) = Scrolling.toEnd(limit, rest, 120, { may(this) }, { if (gone) null else tells && left() > 0 },
            { left() > 0 && true.also { steps++; if (moves) { left--; moved = time } } }, { moved }, { time }, { time += it })
    }

    @Test fun itEndsWhereThePageEnds() {
        val page = Page(10)
        assertTrue(page.go())
        assertEquals(10, page.steps)
        assertTrue("${page.time}", page.time - 1_000 < 2_200)
        val up = Page(10)
        assertTrue(up.go(rest = Scrolling.rest(Direction.UP)))
        assertEquals("A top is the end at once", 2_200, up.time)
        assertTrue("It was there before", Page(0).let { it.go(rest = 0) && it.steps == 0 && it.time == 1_000L })
    }

    @Test fun aWebPageThatSaysTooEarlyThatItIsAtItsEndIsAskedForAStep() {
        val page = Page(10).apply { tells = false }
        assertTrue(page.go(rest = 0))
        assertEquals(10, page.steps)
    }

    @Test fun aFeedThatFetchesMoreGoesOnAndTheTimeEndsIt() {
        val late = Page(3) { now -> if (now >= 1_700) 4 else 0 }
        assertTrue(late.go())
        assertEquals(7, late.steps)
        val endless = Page(Int.MAX_VALUE)
        assertFalse(endless.go(Scrolling.limit(Direction.DOWN)))
        assertTrue(endless.time - 1_000 in 5_000..5_200)
        assertEquals(10_000L, Scrolling.limit(Direction.UP))
    }

    @Test fun nothingIsMadeAfterItWasEnded() {
        val page = Page(50).apply { may = { it.steps < 4 } }
        assertFalse(page.go())
        assertEquals(4, page.steps)
        val never = Page(50).apply { may = { false } }
        assertFalse(never.go())
        assertEquals(0, never.steps)
    }

    @Test fun aPageThatIsGoneIsNotAtItsEnd() {
        assertFalse(Page(10).apply { gone = true }.go())
        val page = Page(0)
        page.may = { it.gone = true; true }
        assertFalse("It went with the last step", page.go(rest = 0))
    }

    @Test fun aPageThatOffersMoreButStandsIsLeft() {
        val page = Page(50).apply { moves = false }
        assertFalse("It never moved, so nobody knows where it is", page.go())
        assertTrue(page.time - 1_000 < 1_100)
    }

    @Test fun aWebPageJumpsToItsFirstOrLastWordsOutOfSight() {
        fun words(text: String, top: Int, visible: Boolean) = RawNode("View", text = text, bounds = listOf(0, top, 1000, top + 10), visible = visible)
        val page = RawNode("WebView", bounds = listOf(0, 0, 1000, 2000), scrollable = true, children = listOf(words("Stays on top", 0, true), words("First", 0, false),
            words("Second", 0, false), words("Here", 900, true), words("Later", 1990, false), words("Last", 1990, false), words("", 1990, false), words("Banner", 1900, true)))
        assertEquals("First", Scrolling.farthest(page, Direction.UP)?.text)
        assertEquals("Last", Scrolling.farthest(page, Direction.DOWN)?.text)
        val top = RawNode("WebView", bounds = page.bounds, scrollable = true, children = page.children.filter { it.text !in setOf("First", "Second") })
        assertNull("It is there already", Scrolling.farthest(top, Direction.UP))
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
    }
}
