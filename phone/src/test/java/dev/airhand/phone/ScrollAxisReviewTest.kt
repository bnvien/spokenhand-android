package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** No scroll on the wrong axis, never a tap, de-duplication safe. */
class ScrollAxisReviewTest {
    private fun row(i: Int, top: Int, left: Int = 0, right: Int = 1080, h: Int = 200) =
        RawNode("ViewGroup", text = "Conversation $i", clickable = true, bounds = listOf(left, top, right, top + h))
    private fun root(vararg children: RawNode) = RawNode("FrameLayout", bounds = listOf(0, 0, 1080, 2400), children = children.toList())

    // An inbox: a vertical list of tappable conversation rows. In Messages and Gmail a sideways swipe on a row archives it.
    private fun inbox() = RawNode("RecyclerView", id = "conversation_list", scrollable = true, scrollActions = setOf("forward", "backward"),
        collection = 30 to 1, bounds = listOf(0, 300, 1080, 2200), children = (0..8).map { row(it, 300 + it * 200) })

    // Asked to scroll sideways on a list known to move only up and down: nothing on that axis can move, so no gesture at
    // all is right. A sideways swipe across a conversation row can archive it.
    @Test fun aSidewaysScrollOnAVerticalListNeverSwipesAcrossItsRows() {
        val list = inbox()
        assertEquals(Axis.VERTICAL, Scrolling.axis(list))
        for (direction in listOf(Direction.LEFT, Direction.RIGHT)) {
            val plan = Scrolling.plan(root(list), list, direction)
            println("PROBE|vertical inbox $direction|$plan")
            assertFalse("${direction}: ${plan}", plan is Scrolling.Plan.Swipe)
            assertFalse(plan is Scrolling.Plan.Action && (plan as Scrolling.Plan.Action).action in setOf("forward", "backward"))
        }
    }

    // A two-column grid showing one row reads as a horizontal row by layout alone. Forward then moves it down.
    @Test fun aGridShowingOneRowIsNotTakenForASidewaysList() {
        val grid = RawNode("RecyclerView", scrollable = true, scrollActions = setOf("forward", "backward"),
            bounds = listOf(0, 1800, 1080, 2200), children = listOf(row(0, 1800, 0, 540, 400), row(1, 1800, 540, 1080, 400)))
        val plan = Scrolling.plan(root(grid), grid, Direction.RIGHT)
        println("PROBE|grid one row|axis=${Scrolling.axis(grid)}|$plan")
        assertNotEquals(Scrolling.Plan.Action(grid, "forward"), plan)
    }

    // Forward or backward is used only on a list whose axis is known to be the one asked; an unknown axis never does.
    @Test fun anUnknownAxisNeverUsesForwardOrBackward() {
        val single = RawNode("View", scrollable = true, scrollActions = setOf("forward", "backward"),
            bounds = listOf(0, 0, 1080, 2400), children = listOf(row(0, 0, h = 2400)))
        assertNull(Scrolling.axis(single))
        // Up and down get a drag inside it; left and right get nothing, since Airhand never swipes sideways (was a swipe).
        for (d in Direction.entries) assertEquals(if (d == Direction.UP || d == Direction.DOWN) Scrolling.Plan.Swipe(single.bounds)
            else Scrolling.Plan.None, Scrolling.plan(root(single), single, d))
        // A directional action is always on its own axis.
        val both = RawNode("View", scrollable = true, scrollActions = setOf("down", "right"), bounds = listOf(0, 0, 1080, 2400))
        assertEquals(Scrolling.Plan.Action(both, "down"), Scrolling.plan(root(both), both, Direction.DOWN))
        assertEquals(Scrolling.Plan.Action(both, "right"), Scrolling.plan(root(both), both, Direction.RIGHT))
        // A disabled or invisible inner list is never used.
        val off = RawNode("RecyclerView", scrollable = true, enabled = false, scrollActions = setOf("down"), bounds = listOf(0, 0, 1080, 2400))
        val gone = RawNode("RecyclerView", scrollable = true, visible = false, scrollActions = setOf("down"), bounds = listOf(0, 0, 1080, 2400))
        val pager = RawNode("ViewPager", scrollable = true, scrollActions = setOf("forward"), bounds = listOf(0, 0, 1080, 2400), children = listOf(off, gone))
        // A pager known to move sideways, with nothing on the vertical axis: no gesture at all.
        assertEquals(Scrolling.Plan.None, Scrolling.plan(root(pager), pager, Direction.DOWN))
    }

    private fun read(vararg children: RawNode): ScreenView {
        val box = listOf(0, 0, 1080, 2400)
        return ScreenReader.summarize(listOf(RawWindow("app", "com.twitter.android", "X", RawNode("FrameLayout", bounds = box, children = children.toList()),
            true, box, id = 3)), 1080, 2400, { "X" }).first!!.view
    }

    // The pager and the feed it holds share role and area: both are kept, with distinct refs. Nothing else is split, and a
    // hidden or secret list stays out.
    @Test fun deDuplicationKeepsBothListsWithDistinctRefsAndNothingHidden() {
        val feed = RawNode("RecyclerView", scrollable = true, scrollActions = setOf("forward", "backward"), collection = 40 to 1,
            bounds = listOf(0, 400, 1080, 2200), children = (0..3).map { RawNode("TextView", text = "Post $it", bounds = listOf(0, 400 + it * 300, 1080, 700 + it * 300)) })
        val hiddenFeed = RawNode("RecyclerView", scrollable = true, visible = false, scrollActions = setOf("forward"), collection = 40 to 1,
            bounds = listOf(0, 400, 1080, 2200))
        val pager = RawNode("ViewPager", scrollable = true, scrollActions = setOf("forward", "backward"), bounds = listOf(0, 400, 1080, 2200),
            children = listOf(feed, hiddenFeed))
        val v = read(pager, RawNode("TextView", text = "Same", bounds = listOf(0, 100, 500, 150)), RawNode("TextView", text = "Same", bounds = listOf(0, 100, 500, 150)))
        val lists = v.items.filter { it.scrollable }
        println("PROBE|lists|" + lists.map { it.ref.toString() + ":" + it.axis })
        assertEquals(2, lists.size)
        assertEquals(setOf("horizontal", ""), lists.map { it.axis }.toSet())
        assertEquals(v.items.size, v.items.map { it.ref }.toSet().size)
        assertEquals(1, v.items.count { it.text == "Same" })
    }
}
