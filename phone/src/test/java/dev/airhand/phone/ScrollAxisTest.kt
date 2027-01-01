package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A scroll goes on the axis asked for: forward on a tab pager is the next tab, not further down the feed. */
class ScrollAxisTest {
    private fun post(i: Int, top: Int) = RawNode("ViewGroup", text = "Post $i", bounds = listOf(0, top, 1080, top + 300))
    private fun feed(top: Int = 400, actions: Set<String> = setOf("forward", "backward"), collection: Pair<Int, Int>? = 40 to 1,
                     extra: List<RawNode> = emptyList()) =
        RawNode("RecyclerView", id = "list", scrollable = true, scrollActions = actions, collection = collection,
            bounds = listOf(0, top, 1080, 2200), children = (0..5).map { post(it, top + it * 300) } + extra)
    private fun tabs() = RawNode("LinearLayout", bounds = listOf(0, 250, 1080, 400), children = listOf(
        RawNode("TextView", text = "For you", selected = true, clickable = true, bounds = listOf(0, 250, 540, 400)),
        RawNode("TextView", text = "Following", clickable = true, bounds = listOf(540, 250, 1080, 400))))
    private fun root(vararg children: RawNode) = RawNode("FrameLayout", bounds = listOf(0, 0, 1080, 2400), children = children.toList())
    private fun action(n: RawNode, a: String) = Scrolling.Plan.Action(n, a)

    /** X: a horizontal tab pager holds the vertical timeline. Scroll down on the pager scrolls the timeline. */
    @Test fun pagerOverFeedScrollsTheFeedNotTheNextTab() {
        val timeline = feed()
        val hidden = feed().let { RawNode("RecyclerView", scrollable = true, visible = false, scrollActions = setOf("forward"),
            collection = 40 to 1, bounds = listOf(1080, 400, 2160, 2200)) }
        val pager = RawNode("ViewPager", id = "pager", scrollable = true, scrollActions = setOf("forward", "backward"),
            bounds = listOf(0, 400, 1080, 2200), children = listOf(timeline, hidden))
        val screen = root(tabs(), pager)
        assertEquals(Axis.HORIZONTAL, Scrolling.axis(pager))
        assertEquals(Axis.VERTICAL, Scrolling.axis(timeline))
        assertEquals(action(timeline, "forward"), Scrolling.plan(screen, pager, Direction.DOWN))
        assertEquals(action(timeline, "backward"), Scrolling.plan(screen, pager, Direction.UP))
        assertEquals(action(pager, "forward"), Scrolling.plan(screen, pager, Direction.RIGHT))
        // The same shape with no class name to go by: a Compose or custom pager with one visible page.
        val unnamed = RawNode("View", scrollable = true, scrollActions = setOf("forward", "backward"),
            bounds = listOf(0, 400, 1080, 2200), children = listOf(timeline))
        assertNull(Scrolling.axis(unnamed))
        assertEquals(action(timeline, "forward"), Scrolling.plan(root(tabs(), unnamed), unnamed, Direction.DOWN))
        // ViewPager2 reports one row and a column per page.
        val pager2 = RawNode("ViewPager2", scrollable = true, scrollActions = setOf("forward", "backward"), collection = 1 to 2,
            bounds = listOf(0, 400, 1080, 2200), children = listOf(timeline))
        assertEquals(action(timeline, "forward"), Scrolling.plan(root(pager2), pager2, Direction.DOWN))
    }

    @Test fun aPlainVerticalListUsesItsOwnActions() {
        val list = feed()
        val screen = root(list)
        assertEquals(action(list, "forward"), Scrolling.plan(screen, list, Direction.DOWN))
        assertEquals(action(list, "backward"), Scrolling.plan(screen, list, Direction.UP))
        // Without collection info, stacked entries say it moves up and down, but layout alone never permits forward:
        // the swipe goes inside the list on the asked axis.
        val bare = feed(collection = null)
        assertEquals(Axis.VERTICAL, Scrolling.axis(bare))
        assertNull(Scrolling.knownAxis(bare))
        assertEquals(Scrolling.Plan.Swipe(bare.bounds), Scrolling.plan(root(bare), bare, Direction.DOWN))
        // A directional action is always on its own axis.
        val directional = feed(actions = setOf("forward", "down"), collection = null)
        assertEquals(action(directional, "down"), Scrolling.plan(root(directional), directional, Direction.DOWN))
        // A vertical list never takes forward for a sideways request, and gets no sideways swipe across its rows.
        assertEquals(Scrolling.Plan.None, Scrolling.plan(screen, list, Direction.RIGHT))
        assertEquals(Axis.VERTICAL, Scrolling.axis(RawNode("ScrollView", scrollable = true, scrollActions = setOf("forward"))))
    }

    @Test fun aCarouselInsideAFeedPassesUpAndDownToTheFeed() {
        val cards = (0..3).map { RawNode("ViewGroup", text = "Card $it", bounds = listOf(it * 400, 1000, it * 400 + 380, 1300)) }
        val carousel = RawNode("RecyclerView", id = "carousel", scrollable = true, scrollActions = setOf("forward", "backward"),
            bounds = listOf(0, 1000, 1080, 1300), children = cards)
        val outer = feed(extra = listOf(carousel))
        val screen = root(outer)
        assertEquals(Axis.HORIZONTAL, Scrolling.axis(carousel))
        assertEquals(action(outer, "forward"), Scrolling.plan(screen, carousel, Direction.DOWN))
        assertEquals(action(outer, "backward"), Scrolling.plan(screen, carousel, Direction.UP))
        // The carousel's axis comes from its layout only and it offers no left or right: Airhand never swipes sideways,
        // so it refuses.
        assertEquals(Scrolling.Plan.None, Scrolling.plan(screen, carousel, Direction.RIGHT))
        assertEquals(Scrolling.Plan.None, Scrolling.plan(screen, carousel, Direction.LEFT))
        // The feed itself still takes down; the carousel inside it is smaller and on the other axis.
        assertEquals(action(outer, "forward"), Scrolling.plan(screen, outer, Direction.DOWN))
        // A sideways request on the feed finds no sideways action inside or around it (was a swipe on the carousel).
        assertEquals(Scrolling.Plan.None, Scrolling.plan(screen, outer, Direction.RIGHT))
        // With collection info and no shape hint.
        val reported = RawNode("RecyclerView", scrollable = true, scrollActions = setOf("forward"), collection = 1 to 8,
            bounds = listOf(0, 1000, 1080, 1300), children = cards.take(1))
        assertEquals(Axis.HORIZONTAL, Scrolling.axis(reported))
    }

    @Test fun aPagerWithOnlyForwardIsNeverScrolledDownByForward() {
        val pager = RawNode("ViewPager", scrollable = true, scrollActions = setOf("forward"), bounds = listOf(0, 400, 1080, 2200),
            children = listOf(RawNode("TextView", text = "Page one", bounds = listOf(0, 400, 1080, 2200))))
        val screen = root(tabs(), pager)
        // Known to move sideways and nothing inside moves vertically: no gesture, and the planner is told.
        assertEquals(Scrolling.Plan.None, Scrolling.plan(screen, pager, Direction.DOWN))
        assertEquals(action(pager, "forward"), Scrolling.plan(screen, pager, Direction.RIGHT))
        // Left on its own axis without backward: no action, so no gesture (was a sideways swipe inside the pager).
        assertEquals(Scrolling.Plan.None, Scrolling.plan(screen, pager, Direction.LEFT))
        // Unknown axis and only forward: no guess either way.
        val unknown = RawNode("View", scrollable = true, scrollActions = setOf("forward"), bounds = listOf(0, 400, 1080, 2200))
        assertEquals(Scrolling.Plan.Swipe(unknown.bounds), Scrolling.plan(root(unknown), unknown, Direction.DOWN))
        assertEquals(Scrolling.Plan.None, Scrolling.plan(root(unknown), unknown, Direction.RIGHT))
    }

    @Test fun thePlannerIsToldWhichListMovesSideways() {
        val timeline = feed()
        val pager = RawNode("ViewPager", id = "pager", scrollable = true, scrollActions = setOf("forward", "backward"),
            bounds = listOf(0, 400, 1080, 2200), children = listOf(timeline))
        val box = listOf(0, 0, 1080, 2400)
        val view = checkNotNull(ScreenReader.summarize(listOf(RawWindow("app", "com.twitter.android", "X", root(tabs(), pager), true, box, id = 3)),
            1080, 2400, { "X" }).first).view
        // Before, the timeline had the pager's role, text and area and was dropped as a duplicate.
        val lists = view.items.filter { it.scrollable }
        assertEquals(listOf("pager" to "horizontal", "list" to ""), lists.map { it.id to it.axis })
        val json = ScreenJson.view(view)
        assertEquals(1, Regex("\"axis\":\"horizontal\"").findAll(json).count())
        assertEquals(view.items.map { it.axis }, ScreenJson.readView(json).items.map { it.axis })
        // Recorded trees keep the collection info.
        val (windows) = ScreenJson.readWindows(ScreenJson.windows(listOf(RawWindow("app", "x", "", root(timeline), true, box)), 1080, 2400))
        assertEquals(40 to 1, ScreenReader.walk(windows.single().root!!).first { it.scrollable }.collection)
    }
}
