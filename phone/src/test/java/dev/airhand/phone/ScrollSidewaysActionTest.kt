package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Left and right are only ever an accessibility action: no plan for them is a swipe, whatever the shape. */
class ScrollSidewaysActionTest {
    private val page = listOf(0, 0, 1080, 2400)
    private fun root(vararg children: RawNode) = RawNode("FrameLayout", bounds = page, children = children.toList())
    private fun row(i: Int, top: Int) = RawNode("ViewGroup", text = "Row $i", clickable = true, bounds = listOf(0, top, 1080, top + 300))
    private fun feed(extra: List<RawNode> = emptyList(), actions: Set<String>? = setOf("forward", "backward"), collection: Pair<Int, Int>? = 40 to 1) =
        RawNode("RecyclerView", scrollable = true, scrollActions = actions, collection = collection,
            bounds = listOf(0, 400, 1080, 2200), children = (0..3).map { row(it, 700 + it * 300) } + extra)
    private fun cards() = (0..3).map { RawNode("ViewGroup", text = "Card $it", clickable = true, bounds = listOf(it * 400, 400, it * 400 + 380, 700)) }
    private val sideways = listOf(Direction.LEFT, Direction.RIGHT)

    @Test fun aCarouselOfferingScrollRightAndLeftStillScrolls() {
        val carousel = RawNode("RecyclerView", scrollable = true, scrollActions = setOf("forward", "backward", "left", "right"),
            bounds = listOf(0, 400, 1080, 700), children = cards())
        val outer = feed(listOf(carousel))
        val screen = root(outer)
        for (d in sideways) {
            assertEquals(Scrolling.Plan.Action(carousel, d.name.lowercase()), Scrolling.plan(screen, carousel, d))
            // Named by the feed around it, the carousel inside still takes its own sideways action.
            assertEquals(Scrolling.Plan.Action(carousel, d.name.lowercase()), Scrolling.plan(screen, outer, d))
        }
        // Up and down on the carousel go to the feed.
        assertEquals(Scrolling.Plan.Action(outer, "forward"), Scrolling.plan(screen, carousel, Direction.DOWN))
    }

    @Test fun theXPagerTurnsTabsByActionFromThePagerOrTheFeed() {
        for (actions in listOf(setOf("forward", "backward"), setOf("left", "right", "forward", "backward"))) {
            val timeline = feed()
            val pager = RawNode("ViewPager", scrollable = true, scrollActions = actions, bounds = timeline.bounds, children = listOf(timeline))
            val screen = root(pager)
            val right = if ("right" in actions) "right" else "forward"
            assertEquals(Scrolling.Plan.Action(pager, right), Scrolling.plan(screen, pager, Direction.RIGHT))
            assertEquals(Scrolling.Plan.Action(pager, right), Scrolling.plan(screen, timeline, Direction.RIGHT))
            assertEquals(Scrolling.Plan.Action(timeline, "forward"), Scrolling.plan(screen, pager, Direction.DOWN))
        }
    }

    @Test fun lazyListCountsGiveTheAxis() {
        fun list(c: Pair<Int, Int>) = RawNode("View", scrollable = true, scrollActions = setOf("forward"), collection = c)
        for (c in listOf(-1 to 1, 0 to 1, 5 to 1)) assertEquals("$c", Axis.VERTICAL, Scrolling.knownAxis(list(c)))
        for (c in listOf(1 to -1, 1 to 0, 1 to 5)) assertEquals("$c", Axis.HORIZONTAL, Scrolling.knownAxis(list(c)))
        for (c in listOf(1 to 1, -1 to -1, 4 to 3)) assertNull("$c", Scrolling.knownAxis(list(c)))
    }

    /** Every shape that once went wrong: left and right are an action on a sideways-capable list, or nothing. */
    @Test fun noSidewaysPlanIsEverASwipe() {
        val inbox = feed()
        val shapes = listOf(
            "known inbox" to root(inbox),
            "unknown wrapper round inbox" to root(RawNode("View", scrollable = true, scrollActions = setOf("forward", "backward"), bounds = inbox.bounds, children = listOf(feed()))),
            "pager at its end round inbox" to root(RawNode("ViewPager", scrollable = true, scrollActions = setOf("backward"), bounds = inbox.bounds, children = listOf(feed()))),
            "inbox, no reports, inset header" to root(feed(listOf(RawNode("TextView", text = "Today", bounds = listOf(48, 400, 600, 480))), collection = null)),
            "inbox, capture says nothing" to root(feed(actions = null, collection = null)),
            "layout-only carousel in feed" to root(feed(listOf(RawNode("RecyclerView", scrollable = true, scrollActions = setOf("forward", "backward"),
                bounds = listOf(0, 400, 1080, 700), children = cards())))),
            "two-column grid" to root(RawNode("RecyclerView", scrollable = true, scrollActions = setOf("forward", "backward"), collection = 12 to 2,
                bounds = listOf(0, 400, 1080, 2200), children = cards())))
        for ((name, screen) in shapes) {
            val lists = ScreenReader.walk(screen).filter { it.scrollable }.toList()
            for (d in sideways) for (target in lists + listOfNotNull(Scrolling.pick(lists, d))) {
                val p = Scrolling.plan(screen, target, d)
                println("PROBE|$name|${target.role}|$d|$p")
                assertFalse("$name $d $p", p is Scrolling.Plan.Swipe)
                if (p is Scrolling.Plan.Action) assertTrue("$name $d $p", p.action == d.name.lowercase() ||
                    p.action in setOf("forward", "backward") && Scrolling.knownAxis(p.node) == Axis.HORIZONTAL)
            }
        }
    }
}
