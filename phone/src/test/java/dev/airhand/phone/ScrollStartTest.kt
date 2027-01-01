package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A swipe avoids the call controls, and the end of a page is named. Pixels as on a folded phone, all content invented. */
class ScrollStartTest {
    private val page = listOf(0, 0, 1080, 2520)
    private val safe = listOf(44, 152, 1036, 2318)
    private val slop = 24
    private val bar = listOf(24, 119, 1056, 317)
    /** Something that can be pressed where a swipe usually starts, and nothing above it. */
    private val controls = listOf(listOf(0, 330, 1080, 2000))

    private fun stroke(direction: Direction, bar: List<Int>? = null, taps: List<List<Int>> = controls, area: List<Int> = page, pane: List<Int> = page,
                       distance: Int? = null, confined: Boolean = false, bad: (Int, Int) -> Boolean = { _, _ -> false }) =
        Scrolling.stroke(area, pane, direction, 3 * slop, taps, slop, listOf(safe[0], maxOf(pane[1], safe[1]), safe[2], minOf(pane[3], safe[3])), distance, confined, bar, bad = bad)
    private fun List<Int>.on(b: List<Int>) = this[0] in b[0]..b[2] && this[1] in b[1]..b[3]
    private fun far(s: List<Int>) = kotlin.math.abs(s[3] - s[1])

    @Test fun aWholePageSwipeCanStartBesideTheIconButNeverOnItsButtons() {
        val icon = Box(440, 155, 620, 295)
        for (direction in listOf(Direction.LEFT, Direction.RIGHT)) {
            fun room(buttons: List<Box>) = Scrolling.stroke(page, page, direction, 3 * slop, slop = slop, safe = safe,
                bar = bar, pageButtons = buttons) { _, y -> y > 300 }
            assertNull(room(emptyList()))
            assertNull(room(listOf(icon, Box(0, 155, 1080, 295))))
            val (x, y, end) = checkNotNull(room(listOf(icon)))
            assertEquals(icon.centerY, y)
            assertTrue(x in safe[0] until safe[2] && end in safe[0] until safe[2])
            assertFalse(icon.grow(slop).contains(Box(x, y, x, y)))
            val mail = (0..9).map { listOf(0, 330 + 200 * it, 1080, 530 + 200 * it) }
            assertNull("the icon above the list does not make the heading a gap", Scrolling.stroke(page, page, direction,
                3 * slop, mail, slop, safe, bar = bar, pageButtons = listOf(icon)) { _, down -> down >= 330 })
        }
    }

    @Test fun aSwipeUpDoesNotStartOnTheBar() {
        val before = checkNotNull(stroke(Direction.UP))
        assertTrue("The fault on the phone: $before", before.on(bar))
        val now = checkNotNull(stroke(Direction.UP, bar))
        assertFalse("$now", now.on(bar))
        assertEquals("As far as before", far(before), far(now))
        // The icon alone: there is room beside it.
        val icon = listOf(453, 115, 626, 288)
        val beside = checkNotNull(stroke(Direction.UP, icon))
        assertFalse("$beside", beside.on(icon))
        assertEquals(before[1], beside[1])
    }

    @Test fun withoutABarOrWithOneElsewhereNothingChanges() {
        assertEquals(listOf(540, 430, 540, 2092), stroke(Direction.UP, taps = emptyList()))
        assertEquals(listOf(540, 228, 540, 1890), stroke(Direction.UP))
        assertEquals(listOf(540, 2090, 540, 428), stroke(Direction.DOWN, taps = emptyList()))
        for (d in listOf(Direction.UP, Direction.DOWN, Direction.LEFT, Direction.RIGHT)) for (distance in listOf(null, 400))
            assertEquals(stroke(d, distance = distance, taps = emptyList()), stroke(d, listOf(24, 119, 1056, 160), distance = distance, taps = emptyList()))
    }

    @Test fun underATallBarItStartsBelowIt() {
        val tall = listOf(24, 119, 1056, 1200)
        val up = checkNotNull(stroke(Direction.UP, tall))
        assertTrue("$up", up[1] > 1200 && up[3] < safe[3])
        assertTrue("A real scroll: $up", far(up) >= 2520 / 4)
        // Neither does it start on a panel there.
        val panel = listOf(0, 1100, 1080, 1400)
        assertTrue(checkNotNull(stroke(Direction.UP, tall) { x, y -> listOf(x, y).on(panel) })[1] > 1400)
        // The other way it goes the whole way, and passes under the bar.
        val low = listOf(24, 1500, 1056, 2290)
        val down = checkNotNull(stroke(Direction.DOWN, low))
        assertTrue("$down", down[1] > 2290 && down[3] < 1500)
        assertNull("No room for a real scroll", stroke(Direction.UP, listOf(24, 119, 1056, 1900)))
    }

    @Test fun inASmallPaneItStartsBelowTheBarToo() {
        val pane = listOf(0, 0, 1080, 1000)
        val bar = listOf(24, 119, 1056, 500)
        assertTrue(checkNotNull(stroke(Direction.UP, area = pane, pane = pane)).on(bar))
        val now = checkNotNull(stroke(Direction.UP, bar, area = pane, pane = pane))
        assertTrue("$now", now[1] > 500 && now[3] < 1000 && far(now) >= 250)
    }

    @Test fun aSwipeOfAGivenLengthStartsBelowTheBar() {
        val tall = listOf(0, 119, 1080, 1500)
        val usual = checkNotNull(stroke(Direction.UP, distance = 600, confined = true))
        assertTrue(usual.on(tall))
        val now = checkNotNull(stroke(Direction.UP, tall, distance = 600, confined = true))
        assertTrue("$now", now[1] > 1500)
        assertEquals("Its whole length", far(usual), far(now))
    }

    // ---- The end of a page

    private val whole = listOf(0, 200, 1080, 2300)
    private fun list(vararg actions: String, role: String = "ScrollView", bounds: List<Int> = whole, inside: List<RawNode> = emptyList(), says: Boolean = true) =
        RawNode(role, scrollable = true, bounds = bounds, scrollActions = if (says) actions.toSet() else null, children = inside)
    private fun ended(direction: Direction, vararg lists: RawNode, x: Int = 540, y: Int = 1000): Boolean {
        val items = lists.mapIndexed { i, n -> ScreenItem(i + 1, "list", "List $i", scrollable = true, area = n.bounds.mapIndexed { k, v -> v * 1000 / page[2 + k % 2] },
            axis = if (Scrolling.axis(n) == Axis.HORIZONTAL) "horizontal" else "") }
        return Scrolling.ended(Summary(ScreenView("reader", "Reader", items), lists.toList()), direction, x, y)
    }

    @Test fun aListThatOnlyGoesBackIsAtItsEnd() {
        assertTrue(ended(Direction.DOWN, list("up", "backward")))
        assertTrue(ended(Direction.UP, list("down", "forward")))
        assertTrue("Forward and backward only", ended(Direction.DOWN, list("backward")))
        assertTrue(ended(Direction.UP, list("forward")))
        assertTrue("A strip of photos on the page is no other list", ended(Direction.DOWN, list("up", "backward"),
            list("right", "forward", role = "HorizontalScrollView", bounds = listOf(0, 1000, 1080, 1300))))
    }

    @Test fun whateverIsUnclearIsNoEnd() {
        assertFalse("It can go on", ended(Direction.DOWN, list("up", "down", "backward", "forward")))
        assertFalse("It can go on", ended(Direction.DOWN, list("up", "backward", "forward")))
        assertFalse("It ends the other way", ended(Direction.UP, list("up", "backward")))
        assertFalse("It says nothing", ended(Direction.DOWN, list(says = false)))
        assertFalse("It offers nothing", ended(Direction.DOWN, list()))
        assertFalse("Backward to where?", ended(Direction.DOWN, list("backward", role = "RecyclerView")))
        assertFalse("Two lists", ended(Direction.DOWN, list("up", bounds = listOf(0, 200, 540, 2300)), list("up", bounds = listOf(540, 200, 1080, 2300))))
        assertFalse("No list", ended(Direction.DOWN))
        assertFalse("The finger was beside it", ended(Direction.DOWN, list("up"), y = 2400))
        assertFalse("Sideways", ended(Direction.RIGHT, list("left", "backward", role = "HorizontalScrollView")))
        val wheel = RawNode("ProgressBar", bounds = listOf(500, 2200, 580, 2280))
        assertFalse("More is on its way", ended(Direction.DOWN, list("up", inside = listOf(wheel))))
        assertTrue("A bar with a level is content", ended(Direction.DOWN, list("up", inside = listOf(RawNode("ProgressBar", value = "40%", bounds = wheel.bounds)))))
    }

    private inner class Run(framed: Boolean = false, val done: (ScreenView) -> Done) : Hands, Brain {
        val acts = mutableListOf<Act>()
        val told = mutableListOf<String>()
        override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
        private val screen = ScreenView("reader", "Reader", listOf(ScreenItem(1, "list", "Letters", scrollable = true, area = listOf(0, 0, 900, 900))),
            frame = if (framed) FrameStamp(1, intArrayOf()) else null)
        override fun apps() = emptyList<String>()
        override fun observe() = screen
        override fun perform(act: Act, view: ScreenView): Done { acts += act; return done(view) }
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            history.lastOrNull()?.let { told += it.result }
            return if (history.isEmpty()) Decision(Act.Scroll(null, Direction.DOWN), "Scrolling") else Decision(Act.Ask("Which one?"), "Asking")
        }
        fun start(words: String) = AgentLoop(this, this, AccessWindow.agent({ 1L }) { true }).start(AgentLoop.Request(words), "test")
    }

    @Test fun theShortcutNamesTheEndAfterItsSwipe() {
        for ((words, answer) in listOf("Scroll down" to "You’re already at the bottom.", "Scroll up" to "You’re already at the top.")) {
            val run = Run { Done.Unchanged(it, ended = true) }
            val result = run.start(words)
            assertEquals(1, run.acts.size)
            assertEquals(answer, result.summary)
            assertEquals("A finished request", AgentState.FINISH, result.state)
            assertFalse("It is said", result.quiet)
        }
        val unsure = Run { Done.Unchanged(it) }.start("Scroll down")
        assertEquals(AgentState.UNVERIFIED to "I couldn’t confirm the screen moved.", unsure.state to unsure.summary)
        assertEquals("I couldn’t scroll here.", Run { Done.Refused("No.", untouched = true) }.start("Scroll down").summary)
    }

    @Test fun aShortcutThatMeetsRowActionsHandsOverWithoutAnotherSwipe() {
        for (words in listOf("Swipe left", "Scroll right")) {
            val run = Run(framed = true) { Done.Refused(Scrolling.Held.ACTIONS.reason, untouched = true) }
            run.start(words)
            assertEquals(words, listOf(Act.Scroll(null, Direction.RIGHT)), run.acts)
            assertTrue(words, run.told.single().contains(Scrolling.Held.ACTIONS.reason))
        }
    }

    @Test fun thePlannerIsToldTheSameAsBefore() {
        fun told(ended: Boolean) = Run { Done.Unchanged(it, ended = ended) }.also { it.start("Find the letter about the garden") }.told
        assertEquals(told(false), told(true))
        assertTrue(told(true).isNotEmpty())
    }
}
