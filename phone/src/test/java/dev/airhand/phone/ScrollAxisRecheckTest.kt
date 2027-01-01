package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/**
 * Faults that were found and repaired: a scroll with no list named, the refusal text, a carousel inside a pager, a two-column grid.
 */
class ScrollAxisRecheckTest {
    private val box = listOf(0, 0, 1080, 2400)
    private fun root(vararg children: RawNode) = RawNode("FrameLayout", bounds = box, children = children.toList())
    private fun row(i: Int, top: Int, left: Int = 0, right: Int = 1080, h: Int = 200) =
        RawNode("ViewGroup", text = "Row $i", clickable = true, bounds = listOf(left, top, right, top + h))
    private fun feed(actions: Set<String> = setOf("forward", "backward"), collection: Pair<Int, Int>? = 40 to 1, role: String = "RecyclerView",
                     extra: List<RawNode> = emptyList()) =
        RawNode(role, id = "feed", scrollable = true, scrollActions = actions, collection = collection,
            bounds = listOf(0, 400, 1080, 2200), children = (0..5).map { row(it, 400 + it * 300, h = 300) } + extra)
    private fun tabs() = RawNode("LinearLayout", bounds = listOf(0, 250, 1080, 400), children = listOf(
        RawNode("TextView", text = "For you", selected = true, clickable = true, bounds = listOf(0, 250, 540, 400)),
        RawNode("TextView", text = "Following", clickable = true, bounds = listOf(540, 250, 1080, 400))))
    private fun act(n: RawNode, a: String) = Scrolling.Plan.Action(n, a)
    private val vertical = setOf(Direction.UP, Direction.DOWN)
    private fun moves(p: Scrolling.Plan, d: Direction): Boolean = when (p) {
        is Scrolling.Plan.Action -> p.action == d.name.lowercase() ||
            p.action in setOf("forward", "backward") && Scrolling.knownAxis(p.node) == (if (d in vertical) Axis.VERTICAL else Axis.HORIZONTAL)
        else -> true
    }

    /** X: tabs over a pager that holds the feed, in each pager form. Down scrolls the feed, left and right the pager. */
    @Test fun theXShapeScrollsTheFeedDownAndThePagerSideways() {
        val compose = setOf("forward", "backward", "left", "right")
        val pagers = listOf(
            "ViewPager" to { f: RawNode -> RawNode("ViewPager", scrollable = true, scrollActions = setOf("forward", "backward"), bounds = f.bounds, children = listOf(f)) },
            // ViewPager2 itself is not scrollable; its inner RecyclerView reports one row and a column per page.
            "ViewPager2" to { f: RawNode -> RawNode("ViewPager2", bounds = f.bounds, children = listOf(RawNode("RecyclerView", scrollable = true,
                scrollActions = setOf("forward", "backward"), collection = 1 to 4, bounds = f.bounds, children = listOf(f)))) },
            "Compose pager with directional actions" to { f: RawNode -> RawNode("View", scrollable = true, scrollActions = compose, bounds = f.bounds, children = listOf(f)) },
            "unnamed pager, forward and backward only" to { f: RawNode -> RawNode("View", scrollable = true, scrollActions = setOf("forward", "backward"), bounds = f.bounds, children = listOf(f)) })
        for ((name, make) in pagers) for (timeline in listOf(feed(), feed(setOf("forward", "backward", "up", "down"), null, "View"))) {
            val outer = make(timeline)
            val pager = ScreenReader.walk(outer).first { it.scrollable }
            val screen = root(tabs(), outer)
            for (d in Direction.entries) {
                val p = Scrolling.plan(screen, pager, d)
                println("PROBE|X $name|feed ${timeline.role}|target pager|$d|$p")
                if (d in vertical) assertTrue("$name $d $p", p is Scrolling.Plan.Action && p.node === timeline)
                // An unnamed pager with only forward and backward is not known to move sideways: no gesture (was a swipe).
                else assertTrue("$name $d $p", p is Scrolling.Plan.Action && p.node === pager || name.startsWith("unnamed") && p == Scrolling.Plan.None)
                assertTrue("$name $d $p", moves(p, d))
                // Targeting the feed itself: down stays on the feed, never the next tab.
                val q = Scrolling.plan(screen, timeline, d)
                println("PROBE|X $name|feed ${timeline.role}|target feed|$d|$q")
                if (d in vertical) assertTrue(q is Scrolling.Plan.Action && q.node === timeline)
                assertTrue("$name $d $q", moves(q, d))
            }
        }
    }

    /** At the end of the feed, down must not fall through to the pager's forward (the next tab). */
    @Test fun downAtTheEndOfTheFeedNeverTurnsTheTab() {
        val end = feed(actions = setOf("backward"))
        val pager = RawNode("ViewPager", scrollable = true, scrollActions = setOf("forward", "backward"), bounds = end.bounds, children = listOf(end))
        for (target in listOf(pager, end)) {
            val p = Scrolling.plan(root(tabs(), pager), target, Direction.DOWN)
            println("PROBE|feed at end|target ${target.role}|DOWN|$p")
            assertFalse(p is Scrolling.Plan.Action && p.node === pager)
            assertTrue(moves(p, Direction.DOWN))
        }
    }

    /** Gmail and Messages inboxes, View or Compose: a sideways request makes no gesture across a row. */
    @Test fun aSidewaysRequestOnAKnownVerticalInboxMakesNoGesture() {
        val inboxes = listOf(
            RawNode("RecyclerView", scrollable = true, scrollActions = setOf("forward", "backward"), collection = 30 to 1,
                bounds = listOf(0, 300, 1080, 2200), children = (0..8).map { row(it, 300 + it * 200) }),
            RawNode("View", scrollable = true, scrollActions = setOf("forward", "backward", "up", "down"), collection = -1 to 1,
                bounds = listOf(0, 300, 1080, 2200), children = (0..8).map { row(it, 300 + it * 200) }),
            // Scrolled to the very top: only forward and down are offered.
            RawNode("View", scrollable = true, scrollActions = setOf("forward", "down"), bounds = listOf(0, 300, 1080, 2200)),
            RawNode("ListView", scrollable = true, scrollActions = setOf("forward"), bounds = listOf(0, 300, 1080, 2200)))
        for (inbox in inboxes) for (d in listOf(Direction.LEFT, Direction.RIGHT)) {
            val p = Scrolling.plan(root(inbox), inbox, d)
            println("PROBE|inbox ${inbox.role} ${inbox.scrollActions}|$d|$p")
            assertEquals(Scrolling.Plan.None, p)
        }
    }

    /** A plain vertical list with no collection info still scrolls down: by its action, or a vertical swipe inside it. */
    @Test fun aPlainVerticalListWithoutCollectionInfoStillScrollsDown() {
        val lists = listOf(feed(collection = null), feed(collection = null, role = "View"),
            feed(actions = setOf("forward", "backward", "down", "up"), collection = null, role = "View"))
        for (list in lists) {
            val p = Scrolling.plan(root(list), list, Direction.DOWN)
            println("PROBE|plain list ${list.role} ${list.scrollActions}|DOWN|$p")
            assertTrue(p == act(list, "down") || p == Scrolling.Plan.Swipe(list.bounds))
            val s = Scrolling.stroke(list.bounds, box, Direction.DOWN, 72)!!
            assertEquals(s[0], s[2]); assertTrue(s[3] < s[1])
        }
    }

    /** A carousel inside a feed scrolls sideways when it is the target, whether its axis is reported or only seen. */
    @Test fun aCarouselInsideAFeedScrollsSideways() {
        val cards = (0..3).map { RawNode("ViewGroup", text = "Card $it", clickable = true, bounds = listOf(it * 400, 1000, it * 400 + 380, 1300)) }
        val reported = RawNode("RecyclerView", scrollable = true, scrollActions = setOf("forward", "backward"), collection = 1 to 8,
            bounds = listOf(0, 1000, 1080, 1300), children = cards)
        val outer = feed(extra = listOf(reported))
        assertEquals(act(reported, "forward"), Scrolling.plan(root(outer), reported, Direction.RIGHT))
        assertEquals(act(reported, "backward"), Scrolling.plan(root(outer), reported, Direction.LEFT))
        assertEquals(act(outer, "forward"), Scrolling.plan(root(outer), reported, Direction.DOWN))
    }

    /** In the X shape, a carousel seen sideways only by its layout and offering no sideways action refuses: never the tab. */
    @Test fun aLayoutOnlyCarouselInsideThePagerScrollsItselfNotTheTab() {
        val cards = (0..3).map { RawNode("ViewGroup", text = "Card $it", clickable = true, bounds = listOf(it * 400, 1000, it * 400 + 380, 1300)) }
        val carousel = RawNode("RecyclerView", scrollable = true, scrollActions = setOf("forward", "backward"),
            bounds = listOf(0, 1000, 1080, 1300), children = cards)
        val timeline = feed(extra = listOf(carousel))
        val pager = RawNode("ViewPager", scrollable = true, scrollActions = setOf("forward", "backward"), bounds = timeline.bounds, children = listOf(timeline))
        assertEquals(Axis.HORIZONTAL, Scrolling.axis(carousel))
        for (d in listOf(Direction.RIGHT, Direction.LEFT)) {
            val p = Scrolling.plan(root(tabs(), pager), carousel, d)
            println("PROBE|layout-only carousel in X pager|$d|$p")
            assertEquals(Scrolling.Plan.None, p)   // was a sideways swipe inside the carousel
        }
        // Down on the carousel still scrolls the feed around it; the pager is still the target for a tab change.
        assertEquals(act(timeline, "forward"), Scrolling.plan(root(tabs(), pager), carousel, Direction.DOWN))
        assertEquals(act(pager, "forward"), Scrolling.plan(root(tabs(), pager), pager, Direction.RIGHT))
        // A carousel with a known axis at its end refuses, never the next tab (was a drag inside itself).
        val atEnd = RawNode("RecyclerView", scrollable = true, scrollActions = setOf("backward"), collection = 1 to 8,
            bounds = listOf(0, 1000, 1080, 1300), children = cards)
        val pager2 = RawNode("ViewPager", scrollable = true, scrollActions = setOf("forward", "backward"), bounds = timeline.bounds,
            children = listOf(feed(extra = listOf(atEnd))))
        assertEquals(Scrolling.Plan.None, Scrolling.plan(root(tabs(), pager2), atEnd, Direction.RIGHT))
    }


    /**
     * A vertical two-column grid (GridLayoutManager reports rows by columns) showing one row: up and down get a vertical
     * drag inside it, left and right are refused, and the planner is not told it moves sideways.
     */
    @Test fun aTwoColumnGridShowingOneRowScrollsDownAndRefusesSideways() {
        val grid = RawNode("RecyclerView", scrollable = true, scrollActions = setOf("forward", "backward"), collection = 12 to 2,
            bounds = listOf(0, 1200, 1080, 2200), children = listOf(row(0, 1200, 0, 540, 1000), row(1, 1200, 540, 1080, 1000)))
        assertNull(Scrolling.axis(grid))
        for (d in Direction.entries) {
            val p = Scrolling.plan(root(grid), grid, d)
            println("PROBE|two-column grid one row|$d|$p")
            assertEquals(if (d in vertical) Scrolling.Plan.Swipe(grid.bounds) else Scrolling.Plan.None, p)
        }
        val view = checkNotNull(ScreenReader.summarize(listOf(RawWindow("app", "shop", "Shop", root(grid), true, box, id = 3)), 1080, 2400, { "Shop" }).first).view
        assertEquals(listOf(""), view.items.filter { it.scrollable }.map { it.axis })
        val s = Scrolling.stroke(grid.bounds, box, Direction.DOWN, 72)!!
        assertEquals(s[0], s[2]); assertTrue(s[1] - s[3] >= 72)
        // Seen sideways by layout alone with no grid report: up and down get a drag inside it rather than a refusal.
        val strip = RawNode("RecyclerView", scrollable = true, scrollActions = setOf("forward", "backward"),
            bounds = listOf(0, 1200, 1080, 2200), children = listOf(row(0, 1200, 0, 540, 1000), row(1, 1200, 540, 1080, 1000)))
        assertEquals(Axis.HORIZONTAL, Scrolling.axis(strip))
        assertEquals(Scrolling.Plan.Swipe(strip.bounds), Scrolling.plan(root(strip), strip, Direction.DOWN))
    }

    /**
     * A scroll with no list named (planner ref -1, the Mac engine, Reflexes) goes to the list the planner would have
     * named. Left or right with nothing known to move sideways makes no gesture: never a page-wide swipe across a row.
     */
    @Test fun aScrollWithNoListNamedPlansOnTheLargestList() {
        val inbox = RawNode("RecyclerView", scrollable = true, scrollActions = setOf("forward", "backward"), collection = 30 to 1,
            bounds = listOf(0, 300, 1080, 2200), children = (0..8).map { row(it, 300 + it * 200) })
        val chips = RawNode("RecyclerView", scrollable = true, scrollActions = setOf("forward"), collection = 1 to 9, bounds = listOf(0, 150, 1080, 280))
        val unknown = RawNode("View", scrollable = true, scrollActions = setOf("forward", "backward"), bounds = listOf(0, 300, 1080, 2200),
            children = listOf(row(0, 300, h = 1900)))
        for (d in listOf(Direction.LEFT, Direction.RIGHT)) {
            assertNull(Scrolling.pick(listOf(inbox), d))
            assertNull(Scrolling.pick(emptyList(), d))
            // Unknown axis is not known to move sideways either.
            assertNull(Scrolling.pick(listOf(unknown), d))
            assertSame(chips, Scrolling.pick(listOf(inbox, chips), d))
        }
        assertSame(inbox, Scrolling.pick(listOf(inbox, chips), Direction.DOWN))
        assertEquals(act(inbox, "forward"), Scrolling.plan(root(chips, inbox), inbox, Direction.DOWN))
        assertEquals(act(chips, "forward"), Scrolling.plan(root(chips, inbox), chips, Direction.RIGHT))
        // X with no ref: down goes to the feed, not the pager around it; right goes to the pager.
        val timeline = feed()
        val pager = RawNode("ViewPager", scrollable = true, scrollActions = setOf("forward", "backward"), bounds = timeline.bounds, children = listOf(timeline))
        assertSame(timeline, Scrolling.pick(listOf(pager, timeline), Direction.DOWN))
        assertSame(pager, Scrolling.pick(listOf(pager, timeline), Direction.RIGHT))
        // Hidden or disabled lists are never picked.
        val hidden = RawNode("RecyclerView", scrollable = true, visible = false, collection = 1 to 9, bounds = listOf(0, 0, 1080, 2400))
        assertNull(Scrolling.pick(listOf(hidden), Direction.RIGHT))
    }

    /** Every drag, any area and direction: on its axis, against the content, at least the minimum, or no drag at all. */
    @Test fun noStrokeCanBeATapOrLeaveItsAxis() {
        val random = java.util.Random(7)
        var refused = 0
        repeat(5000) {
            val l = random.nextInt(1080); val t = random.nextInt(2400)
            val area = listOf(l, t, l + random.nextInt(1081 - l), t + random.nextInt(2401 - t))
            val slop = 8 + random.nextInt(40)
            val taps = (0 until random.nextInt(6)).map { val x = random.nextInt(1000); val y = random.nextInt(2300); listOf(x, y, x + 80 + random.nextInt(300), y + 100) }
            for (d in Direction.entries) {
                val s = Scrolling.stroke(area, box, d, 3 * slop, taps) ?: run { refused++; null } ?: continue
                val v = d in vertical
                val length = if (v) kotlin.math.abs(s[3] - s[1]) else kotlin.math.abs(s[2] - s[0])
                assertTrue("$area $d $s", length >= 3 * slop)
                if (v) assertEquals(s[0], s[2]) else assertEquals(s[1], s[3])
                assertTrue(s.all { it >= 0 } && s[0] <= 1080 && s[2] <= 1080 && s[1] <= 2400 && s[3] <= 2400)
                when (d) { Direction.DOWN -> assertTrue(s[3] < s[1]); Direction.UP -> assertTrue(s[3] > s[1])
                    Direction.RIGHT -> assertTrue(s[2] < s[0]); Direction.LEFT -> assertTrue(s[2] > s[0]) }
            }
        }
        println("PROBE|stroke fuzz|20000 drags|refused $refused")
    }
}
