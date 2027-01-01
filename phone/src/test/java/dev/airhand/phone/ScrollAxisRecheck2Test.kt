package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/**
 * Question: can any plan, with or without a list named, drag sideways across the rows of a vertical list?
 */
class ScrollAxisRecheck2Test {
    private val page = listOf(0, 0, 1080, 2400)
    private val minimum = 63   // 3 x touch slop at 8 dp on a 2.625 density screen
    private fun row(i: Int, top: Int, left: Int = 0, h: Int = 300) =
        RawNode("ViewGroup", text = "Row $i", clickable = true, bounds = listOf(left, top, 1080, top + h))
    private fun inbox(actions: Set<String>? = setOf("forward", "backward"), collection: Pair<Int, Int>? = 40 to 1,
                      role: String = "RecyclerView", rows: List<RawNode> = (0..5).map { row(it, 400 + it * 300) }) =
        RawNode(role, id = "inbox", scrollable = true, scrollActions = actions, collection = collection,
            bounds = listOf(0, 400, 1080, 2200), children = rows)
    private fun root(vararg children: RawNode) = RawNode("FrameLayout", bounds = page, children = children.toList())
    private val sideways = listOf(Direction.LEFT, Direction.RIGHT)

    /** The drag a Swipe plan becomes, and the clickable rows of vertical lists it starts on or crosses. */
    private fun rowsOf(list: RawNode): List<RawNode> {
        // Clickable entries whose nearest scrollable ancestor is [list] itself, not a carousel inside it.
        fun under(n: RawNode): List<RawNode> = n.children.flatMap { c ->
            if (c.scrollable) emptyList() else listOfNotNull(c.takeIf { it.clickable && it.bounds.size == 4 }) + under(c) }
        return under(list)
    }
    private fun rowsCrossed(screen: RawNode, plan: Scrolling.Plan, d: Direction, vertical: List<RawNode>? = null): List<RawNode> {
        val bounds = when (plan) { is Scrolling.Plan.Swipe -> plan.bounds; else -> return emptyList() }
        val all = ScreenReader.walk(screen).toList()
        val taps = all.filter { it.clickable && !it.scrollable && it.bounds.size == 4 }
        val (x1, y1, x2, _) = Scrolling.stroke(bounds, page, d, minimum, taps.map { it.bounds }) ?: return emptyList()
        val lists = vertical ?: all.filter { it.scrollable && Scrolling.axis(it) == Axis.VERTICAL }
        val rows = lists.flatMap(::rowsOf)
        val lo = minOf(x1, x2); val hi = maxOf(x1, x2)
        // A card that holds the whole swipe area (a button strip inside a place card) is not crossed.
        fun holds(r: RawNode) = r.bounds[0] <= bounds[0] && r.bounds[1] <= bounds[1] && r.bounds[2] >= bounds[2] && r.bounds[3] >= bounds[3]
        return rows.filter { r -> !holds(r) && y1 >= r.bounds[1] && y1 < r.bounds[3] && hi > r.bounds[0] && lo < r.bounds[2] }
    }

    /** A wrapper nobody can name an axis for, holding a known vertical inbox: the planner names the wrapper and asks sideways. */
    @Test fun anUnknownAxisWrapperRoundAKnownVerticalInboxIsNotSweptSideways() {
        val list = inbox()
        val wrapper = RawNode("View", scrollable = true, scrollActions = setOf("forward", "backward"),
            bounds = list.bounds, children = listOf(list))
        val screen = root(wrapper)
        for (d in sideways) {
            val p = Scrolling.plan(screen, wrapper, d)
            val crossed = rowsCrossed(screen, p, d)
            println("PROBE|wrapper over known vertical inbox|ref wrapper|$d|$p|crosses ${crossed.map { it.text }}")
            assertTrue("$d drags across inbox rows ${crossed.map { it.text }}", crossed.isEmpty())
        }
    }

    /** A known pager at its last page (backward only) round a known inbox: right names the pager, which cannot move. */
    @Test fun aKnownPagerAtItsEndIsNotSweptAcrossTheInboxInside() {
        val list = inbox()
        for (actions in listOf(setOf("backward"), setOf("backward", "left"))) {
            val pager = RawNode("ViewPager", scrollable = true, scrollActions = actions, bounds = list.bounds, children = listOf(list))
            val screen = root(pager)
            val p = Scrolling.plan(screen, pager, Direction.RIGHT)
            val crossed = rowsCrossed(screen, p, Direction.RIGHT)
            println("PROBE|ViewPager $actions round known inbox|ref pager|RIGHT|$p|crosses ${crossed.map { it.text }}")
            assertTrue("$actions RIGHT drags across inbox rows ${crossed.map { it.text }}", crossed.isEmpty())
        }
    }

    /** A list saying one column and an unknown row count, as lazy lists report, with only forward and backward. */
    @Test fun aOneColumnListWithUnknownRowCountIsKnownVertical() {
        val list = inbox(collection = -1 to 1, role = "View")
        println("PROBE|collection -1x1|knownAxis ${Scrolling.knownAxis(list)}|axis ${Scrolling.axis(list)}")
        assertEquals(Axis.VERTICAL, Scrolling.knownAxis(list))
    }

    /** The planner names an inbox whose layout is mixed (an inset header), with no collection info, and asks sideways. */
    @Test fun aVerticalInboxWithAnInsetHeaderIsNotSweptSideways() {
        for (collection in listOf<Pair<Int, Int>?>(null, -1 to 1)) {
            val list = inbox(collection = collection, role = "View",
                rows = listOf(RawNode("TextView", text = "Today", bounds = listOf(48, 400, 600, 480))) + (0..5).map { row(it, 480 + it * 280, h = 280) })
            val screen = root(list)
            for (d in sideways) {
                val p = Scrolling.plan(screen, list, d)
                val crossed = rowsCrossed(screen, p, d, listOf(list))
                println("PROBE|inset-header inbox collection $collection|ref inbox|$d|axis ${Scrolling.axis(list)}|$p|crosses ${crossed.map { it.text }}")
                assertTrue("$collection $d drags across inbox rows ${crossed.map { it.text }}", crossed.isEmpty())
            }
        }
    }

    /** Every captured screen: every scrollable named, and no list named, each sideways direction. */
    @Test fun noCapturedScreenGetsASidewaysDragAcrossVerticalRows() {
        val names = listOf("app-drawer", "calendar-start", "chrome-start", "clock-alarms", "clock-new-alarm", "contacts-list",
            "contacts-new", "home-cover", "home-wide", "maps-home", "messages-chat-contact", "messages-chat-empty",
            "messages-chat-group", "messages-chat-number", "messages-inbox", "settings-display", "settings-lock", "settings-main")
        var plans = 0
        val bad = mutableListOf<String>()
        for (name in names) {
            val text = checkNotNull(javaClass.getResourceAsStream("/screens/$name.windows.json")).bufferedReader().readText()
            val (windows, _, _) = ScreenJson.readWindows(text)
            for (w in windows) {
                val screen = w.root ?: continue
                val lists = ScreenReader.walk(screen).filter { it.scrollable && it.enabled && it.visible && it.bounds.size == 4 }.toList()
                for (d in Direction.entries) {
                    val targets = lists.map { it to "ref" } + (Scrolling.pick(lists, d)?.let { listOf(it to "no ref") } ?: emptyList())
                    for ((target, how) in targets) {
                        val p = Scrolling.plan(screen, target, d)
                        plans++
                        if (p is Scrolling.Plan.Swipe) assertNotNull("$name $d swipe cannot be drawn", Scrolling.stroke(p.bounds, page, d, minimum))
                        if (d !in sideways) continue
                        assertFalse("$name $how $d sideways swipe $p", p is Scrolling.Plan.Swipe)
                        val crossed = rowsCrossed(screen, p, d)
                        println("PROBE|$name|$how ${target.role} ${target.bounds}|$d|$p|crosses ${crossed.size}")
                        if (crossed.isNotEmpty()) bad += "$name $how ${target.role} ${target.id} ${target.bounds} axis ${Scrolling.axis(target)} actions ${target.scrollActions} $d $p crosses ${crossed.map { it.role + " " + it.desc.take(30) + " " + it.bounds }}"
                    }
                }
            }
        }
        println("PROBE|captured plans $plans|bad ${bad.size}")
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /** Controls that must keep working: plain lists, carousels and grids scroll down; a carousel scrolls sideways. */
    @Test fun plainListsCarouselsAndGridsStillScroll() {
        val plain = inbox()
        assertEquals(Scrolling.Plan.Action(plain, "forward"), Scrolling.plan(root(plain), plain, Direction.DOWN))
        val grid = RawNode("RecyclerView", scrollable = true, scrollActions = setOf("forward", "backward"), collection = 20 to 2,
            bounds = listOf(0, 400, 1080, 2200), children = (0..3).map { RawNode("ViewGroup", clickable = true,
                bounds = listOf((it % 2) * 540, 400 + (it / 2) * 500, (it % 2) * 540 + 540, 900 + (it / 2) * 500)) })
        val g = Scrolling.plan(root(grid), grid, Direction.DOWN)
        println("PROBE|grid 20x2 down|$g")
        assertTrue(g is Scrolling.Plan.Swipe || g is Scrolling.Plan.Action)
        val carousel = RawNode("HorizontalScrollView", scrollable = true, scrollActions = setOf("forward", "backward"),
            bounds = listOf(0, 400, 1080, 700), children = (0..3).map { RawNode("ViewGroup", clickable = true, bounds = listOf(it * 300, 400, it * 300 + 280, 700)) })
        val feed = RawNode("RecyclerView", scrollable = true, scrollActions = setOf("forward", "backward"), collection = 30 to 1,
            bounds = listOf(0, 300, 1080, 2200), children = listOf(carousel) + (0..3).map { row(it, 700 + it * 300) })
        val screen = root(feed)
        assertEquals(Scrolling.Plan.Action(carousel, "forward"), Scrolling.plan(screen, carousel, Direction.RIGHT))
        assertEquals(Scrolling.Plan.Action(feed, "forward"), Scrolling.plan(screen, carousel, Direction.DOWN))
        // Right on the feed moves the carousel inside it, never a drag across the feed's rows.
        assertEquals(Scrolling.Plan.Action(carousel, "forward"), Scrolling.plan(screen, feed, Direction.RIGHT))
    }
}
