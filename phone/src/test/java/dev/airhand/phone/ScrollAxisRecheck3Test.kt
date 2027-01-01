package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * Rule under test: a plan for left and right is an accessibility action or nothing; a finger swipe never starts on a list row.
 */
class ScrollAxisRecheck3Test {
    private val page = listOf(0, 0, 1080, 2400)
    private val sideways = listOf(Direction.LEFT, Direction.RIGHT)
    private val upDown = listOf(Direction.UP, Direction.DOWN)
    private fun root(vararg children: RawNode) = RawNode("FrameLayout", bounds = page, children = children.toList())
    private fun row(i: Int, top: Int) = RawNode("ViewGroup", text = "Post $i", clickable = true, bounds = listOf(0, top, 1080, top + 300))

    // ---- 1. Fuzz: no plan for left or right is a swipe, and forward/backward only on a list known to move that way.

    private val roles = listOf("RecyclerView", "View", "ViewPager", "ViewPager2", "ScrollView", "HorizontalScrollView",
        "ListView", "GridView", "TabLayout", "ViewGroup", "FrameLayout", "ComposeView", "CarouselView", "WebView")
    private val actionSets: List<Set<String>?> = listOf(null, emptySet(), setOf("forward"), setOf("backward"), setOf("forward", "backward"),
        setOf("up", "down", "forward", "backward"), setOf("left", "right", "forward", "backward"), setOf("down"), setOf("right"),
        setOf("up", "left"), setOf("forward", "down", "right"))
    private val collections: List<Pair<Int, Int>?> = listOf(null, 40 to 1, -1 to 1, 0 to 1, 1 to 40, 1 to -1, 1 to 0, 1 to 1, 10 to 3, -1 to -1, 3 to 0, 0 to 3)

    private fun randomTree(r: Random, depth: Int, box: List<Int>): RawNode {
        val (l, t, rt, b) = box
        val kids = if (depth >= 3 || rt - l < 40 || b - t < 40) emptyList() else (0 until r.nextInt(0, 4)).map {
            val vertical = r.nextBoolean()
            val box2 = if (vertical) { val h = (b - t) / 3; val top = t + r.nextInt(0, (b - t - h).coerceAtLeast(1)); listOf(l, top, rt, top + h) }
                else { val w = (rt - l) / 3; val left = l + r.nextInt(0, (rt - l - w).coerceAtLeast(1)); listOf(left, t, left + w, b) }
            randomTree(r, depth + 1, if (r.nextInt(5) == 0) box else box2)
        }
        val scrollable = r.nextInt(3) > 0
        return RawNode(roles.random(r), scrollable = scrollable, clickable = r.nextInt(4) == 0, visible = r.nextInt(10) > 0,
            enabled = r.nextInt(10) > 0, scrollActions = if (scrollable) actionSets.random(r) else null,
            collection = if (scrollable) collections.random(r) else null, bounds = box, children = kids)
    }

    @Test fun fuzzNoSidewaysSwipeAndNoGenericActionOffItsAxis() {
        val r = Random(20261217)
        var sidewaysActions = 0; var sidewaysNone = 0; var downSwipes = 0; var downActions = 0; var trees = 0
        repeat(4000) {
            val screen = root(randomTree(r, 0, listOf(0, 200, 1080, 2300)))
            trees++
            val all = ScreenReader.walk(screen).toList()
            for (target in all.filter { it.scrollable }) for (d in Direction.entries) {
                val plan = Scrolling.plan(screen, target, d)
                val named = d.name.lowercase()
                val generic = if (d == Direction.DOWN || d == Direction.RIGHT) "forward" else "backward"
                if (d in sideways) {
                    assertFalse("sideways swipe for $d on ${target.role}", plan is Scrolling.Plan.Swipe)
                    if (plan is Scrolling.Plan.Action) {
                        sidewaysActions++
                        assertTrue("action ${plan.action} for $d", plan.action == named || plan.action == generic)
                        if (plan.action == generic) assertEquals("generic $generic for $d on a list not known sideways",
                            Axis.HORIZONTAL, Scrolling.knownAxis(plan.node))
                        else assertTrue(plan.node.scrollActions?.contains(named) == true)
                    } else sidewaysNone++
                } else {
                    when (plan) {
                        is Scrolling.Plan.Action -> {
                            downActions++
                            assertTrue("action ${plan.action} for $d", plan.action == named || plan.action == generic)
                            if (plan.action == generic) assertEquals("generic $generic for $d on a list not known vertical",
                                Axis.VERTICAL, Scrolling.knownAxis(plan.node))
                        }
                        is Scrolling.Plan.Swipe -> { downSwipes++; assertEquals(4, plan.bounds.size) }
                        Scrolling.Plan.None -> {}
                    }
                }
            }
            val lists = all.filter { it.scrollable }
            for (d in sideways) Scrolling.pick(lists, d)?.let { assertEquals(Axis.HORIZONTAL, Scrolling.axis(it)) }
        }
        println("PROBE fuzz trees=$trees sidewaysActions=$sidewaysActions sidewaysNone=$sidewaysNone upDownActions=$downActions upDownSwipes=$downSwipes sidewaysSwipes=0")
    }

    // ---- 2. Fuzz the stroke: vertical only, never shorter than the minimum, inside the page.

    @Test fun fuzzStrokeIsVerticalLongAndInside() {
        val r = Random(17)
        var drawn = 0; var refused = 0
        repeat(20000) {
            val w = r.nextInt(300, 2200); val h = r.nextInt(300, 2600)
            val pg = listOf(0, 0, w, h)
            val l = r.nextInt(-50, w); val t = r.nextInt(-50, h)
            val area = listOf(l, t, l + r.nextInt(0, w), t + r.nextInt(0, h))
            val minimum = 3 * r.nextInt(8, 60)
            val taps = (0 until r.nextInt(0, 6)).map { val x = r.nextInt(0, w); val y = r.nextInt(0, h); listOf(x, y, x + r.nextInt(1, 400), y + r.nextInt(1, 400)) }
            for (d in upDown) {
                val s = Scrolling.stroke(area, pg, d, minimum, taps)
                if (s == null) { refused++; continue }
                drawn++
                val (x1, y1, x2, y2) = s
                assertEquals("vertical stroke drifts sideways: $s", x1, x2)
                assertTrue("short stroke $s < $minimum", kotlin.math.abs(y2 - y1) >= minimum)
                // Content moves against the finger: down means the finger goes up.
                if (d == Direction.DOWN) assertTrue(y2 < y1) else assertTrue(y2 > y1)
                val lo = minOf(area[1], pg[1]); val hi = maxOf(area[3], pg[3])
                assertTrue("outside: $s area=$area page=$pg", y1 in lo..hi && y2 in lo..hi)
            }
        }
        println("PROBE stroke drawn=$drawn refused=$refused allVertical=true minLengthHeld=true")
    }

    // ---- 3. Backstop: dispatch is limited to tap, guarded swipe, zoom and reviewed drag and drop.

    @Test fun phoneHandsBackstop() {
        val dispatchers = AppSource.where("dispatchGesture(")
        assertEquals(listOf(Allowed.GESTURES), dispatchers)
        assertEquals(emptyList<String>(), AppSource.where(Regex("input (swipe|draganddrop)|Runtime\\.getRuntime\\(\\)\\.exec")))
        val src = AppSource.text(Allowed.GESTURES)
        assertTrue(src.contains("service.dispatchGesture(lift, finish, null)"))
        assertEquals(2, Regex("dispatchGesture\\(").findAll(src).count())
        val calls = Regex("(?<!fun )\\bgesture\\(").findAll(src).map { m -> src.lastIndexOf("private fun ", m.range.first).let { src.substring(it, src.indexOf('(', it)) } }.toList()
        assertEquals(listOf("private fun dragDrop", "private fun zoom", "private fun swipeBetween", "private fun tap", "private fun swipe"), calls)
        // The swipe from spot to spot has one caller, behind its own guards.
        assertEquals(1, Regex("(?<!fun )\\bswipeBetween\\(").findAll(src).count())
        val between = src.substringAfter("is Act.Swipe -> {").substringBefore("swipeBetween(")
        for (guard in listOf("Swiping.refusal(fresh, act, finalStep)", "Swiping.blocked(fresh, act, w, h, strips, before.summary.sources)", "!mayDispatch()")) assertTrue(guard, guard in between)
        val menu = src.substringAfter("is Act.LongPress -> {").substringBefore("is Act.Type ->")
        assertFalse("ACTION_LONG_CLICK" in menu)
        assertTrue("MenuHold.target(fresh, item)" in menu)
        assertEquals(1, Regex("tap\\(").findAll(menu).count())
        assertTrue("tap(area, duration)" in menu && "val duration = holdMs()" in menu)
        assertTrue(src.contains("gesture(down, hold, holdAt = travel, dropAllowed ="))
        assertTrue(src.contains("stroke.continueStroke(it, 0, travelMs, false)"))
        assertTrue(src.contains("stroke.continueStroke(path, 0, 40L, false)"))
        assertTrue(src.contains("gesture(path(strokes.upper), 320L, second = path(strokes.lower))"))
        assertTrue(src.contains("addStroke(GestureDescription.StrokeDescription(second, 0, ms))"))
        val tap = src.substring(src.indexOf("private fun tap("), src.indexOf("/** A drag on the asked axis"))
        assertFalse("tap moves", "lineTo" in tap)
        val swipe = src.substring(src.indexOf("private fun swipe("))
        // A sideways finger always checks the start. An unknown screen stays blocked even on the last pass.
        assertTrue("over == null -> if (finalStep) null else Scrolling.Held.ROW" in swipe)
        assertTrue("else -> guard.held(over, x * 1000 / w, y * 1000 / h, finalStep, x, y, slop, rows)" in swipe)
        assertTrue(swipe.indexOf("if (guard.search) stroke") in 1 until swipe.indexOf("block(first[0], first[1], rows = true)"))
        val held = swipe.indexOf("val blocked = block(first[0], first[1])")
        assertTrue(held in 1 until swipe.indexOf("return gesture("))
        assertTrue("else return refuse(blocked)" in swipe.substring(held, swipe.indexOf("return gesture(")))
        // Every engine's scroll is an Act.Scroll, and only this place carries one out.
        assertEquals(listOf(Allowed.GESTURES), AppSource.where("is Act.Scroll -> {"))
        // The floating icon and notices give way to a sideways swipe too.
        assertTrue("Aim.Touch.SWIPE_LEFT)" in src && "Aim.Touch.SWIPE_RIGHT)" in src)
        println("PROBE backstop dispatchers=$dispatchers gestureCallers=$calls rowGuardBeforeGesture=true shellGestures=0")
    }

    // ---- 4. The X shape, View-based and Compose-based.

    private fun xShape(compose: Boolean, pagerActions: Set<String>?, feedActions: Set<String>?): Triple<RawNode, RawNode, RawNode> {
        val feed = RawNode(if (compose) "View" else "RecyclerView", id = "timeline", scrollable = true, scrollActions = feedActions,
            collection = if (compose) -1 to 1 else 40 to 1, bounds = listOf(0, 300, 1080, 2200), children = (0..5).map { row(it, 300 + it * 300) })
        val pager = RawNode(if (compose) "View" else "ViewPager", id = "pager", scrollable = true, scrollActions = pagerActions,
            collection = if (compose) 1 to -1 else null, bounds = listOf(0, 300, 1080, 2200), children = listOf(feed))
        val tabs = RawNode(if (compose) "View" else "HorizontalScrollView", id = "tabs", scrollable = true,
            scrollActions = emptySet(), collection = if (compose) 1 to 2 else null, bounds = listOf(0, 160, 1080, 300),
            children = listOf(RawNode("ViewGroup", text = "For you", clickable = true, selected = true, bounds = listOf(0, 160, 540, 300)),
                RawNode("ViewGroup", text = "Following", clickable = true, bounds = listOf(540, 160, 1080, 300))))
        return Triple(root(tabs, pager), pager, feed)
    }

    @Test fun xDownScrollsTheFeedAndSidewaysTurnsTabsByAction() {
        for (compose in listOf(false, true)) for (pa in listOf(setOf("forward", "backward"), setOf("forward", "backward", "left", "right"), setOf("forward")))
            for (fa in listOf(setOf("forward", "backward"), setOf("forward", "backward", "up", "down"), null)) {
                val (screen, pager, feed) = xShape(compose, pa, fa)
                val lists = ScreenReader.walk(screen).filter { it.scrollable }.toList()
                val tag = "compose=$compose pager=$pa feed=$fa"
                // Down, named pager, named feed, or nothing named: the feed, never the pager.
                for (target in listOf(pager, feed, Scrolling.pick(lists, Direction.DOWN)!!)) {
                    val plan = Scrolling.plan(screen, target, Direction.DOWN)
                    assertTrue("$tag down from ${target.id}: $plan", plan is Scrolling.Plan.Action && plan.node === feed ||
                        plan is Scrolling.Plan.Swipe && plan.bounds == feed.bounds)
                }
                // Right with nothing named, or naming the pager or the feed: the pager's own action.
                assertSame(tag, pager, Scrolling.pick(lists, Direction.RIGHT))
                for (target in listOf(pager, feed)) {
                    val plan = Scrolling.plan(screen, target, Direction.RIGHT)
                    val want = if ("right" in pa) "right" else "forward"
                    assertEquals("$tag right from ${target.id}", Scrolling.Plan.Action(pager, want), plan)
                    assertTrue("turn the pager before touching a row", Scrolling.turns(plan as Scrolling.Plan.Action))
                    val left = Scrolling.plan(screen, target, Direction.LEFT)
                    if ("backward" in pa || "left" in pa) assertEquals(Scrolling.Plan.Action(pager, if ("left" in pa) "left" else "backward"), left)
                    else assertEquals("$tag left at first tab", Scrolling.Plan.None, left)
                }
            }
        println("PROBE x down=feed right/left=pager action, 2 builds x 3 pager x 3 feed action sets")
    }

    @Test fun xViewKeepsPagerAndFeedAndOnlyAddsAxis() {
        val (screen, _, _) = xShape(false, setOf("forward", "backward"), setOf("forward", "backward"))
        val view = checkNotNull(ScreenReader.summarize(listOf(RawWindow("app", "com.twitter.android", "X", screen, true, page, id = 3)), 1080, 2400, { "X" }).first).view
        val lists = view.items.filter { it.scrollable }
        println("PROBE xView lists=" + lists.map { it.ref.toString() + ":" + it.id + ":" + it.axis.ifEmpty { "-" } + ":" + it.area })
        // Same role, text and area: both are kept, told apart by the axis.
        assertEquals(2, lists.count { it.area == lists.last().area })
    }

    // ---- 5. Vertical lists, grids and feeds still scroll up and down.

    @Test fun verticalListsGridsAndFeedsStillScroll() {
        val shapes = listOf(
            "gmail inbox" to RawNode("RecyclerView", scrollActions = setOf("forward", "backward"), collection = 40 to 1),
            "compose feed" to RawNode("View", scrollActions = setOf("forward", "backward", "up", "down"), collection = -1 to 1),
            "compose lazy column, no directional" to RawNode("View", scrollActions = setOf("forward", "backward"), collection = -1 to 1),
            "settings ScrollView, capture silent" to RawNode("ScrollView"),
            "photo grid 10x3" to RawNode("RecyclerView", scrollActions = setOf("forward", "backward"), collection = 10 to 3),
            "compose lazy grid -1x-1" to RawNode("View", scrollActions = setOf("forward", "backward"), collection = -1 to -1),
            "unknown stacked View" to RawNode("View", scrollActions = setOf("forward", "backward")),
            "web page" to RawNode("WebView", scrollActions = setOf("forward", "backward", "down", "up")),
        ).map { (name, n) -> name to RawNode(n.role, scrollable = true, scrollActions = n.scrollActions, collection = n.collection,
            bounds = listOf(0, 300, 1080, 2200), children = (0..5).map { row(it, 300 + it * 300) }) }
        for ((name, list) in shapes) for (d in upDown) {
            val screen = root(list)
            val plan = Scrolling.plan(screen, list, d)
            val pickPlan = Scrolling.plan(screen, Scrolling.pick(listOf(list), d)!!, d)
            println("PROBE vertical '$name' $d -> $plan")
            assertEquals(plan, pickPlan)
            assertTrue("$name $d: $plan", plan is Scrolling.Plan.Action && plan.node === list || plan is Scrolling.Plan.Swipe && plan.bounds == list.bounds)
            val s = Scrolling.stroke(list.bounds, page, d, 63) ?: error("$name: no stroke")
            assertEquals(s[0], s[2])
        }
    }

    /** Trade-off, not a fault in safety: a grid that reports one row, or an unknown row count, with several columns reads as sideways. */
    @Test fun gridReportingOneRowReadsSideways() {
        for (c in listOf(1 to 3, -1 to 3, 0 to 3)) {
            val grid = RawNode("RecyclerView", scrollable = true, scrollActions = setOf("forward", "backward"), collection = c,
                bounds = listOf(0, 300, 1080, 2200), children = (0..2).map { RawNode("ViewGroup", text = "Photo $it", clickable = true, bounds = listOf(it * 360, 300, it * 360 + 350, 650)) })
            val screen = root(grid)
            val plans = Direction.entries.associateWith { Scrolling.plan(screen, grid, it) }
            println("PROBE grid $c knownAxis=" + Scrolling.knownAxis(grid) + " " + plans.entries.joinToString { it.key.name + "=" + (it.value as? Scrolling.Plan.Action)?.action.orEmpty().ifEmpty { it.value.toString() } })
            for (d in sideways) assertFalse(plans[d] is Scrolling.Plan.Swipe)
        }
    }

    // ---- 6. Recorded screens: no sideways swipe plan, and the new dedupe key keeps no extra item.

    @Test fun recordedScreensAxisAndDedupe() {
        val dir = listOf(File("src/test/resources/screens"), File("phone/src/test/resources/screens")).first { it.exists() }
        var screens = 0; var horizontal = 0; var plans = 0; val pairs = mutableListOf<String>()
        for (f in dir.listFiles()!!.filter { it.name.endsWith(".windows.json") }.sortedBy { it.name }) {
            val (windows, w, h) = ScreenJson.readWindows(f.readText())
            for (win in windows) { val r = win.root ?: continue
                for (n in ScreenReader.walk(r).filter { it.scrollable }) for (d in sideways) {
                    plans++
                    assertFalse(f.name + " " + n.id + " " + d, Scrolling.plan(r, n, d) is Scrolling.Plan.Swipe) } }
            val summary = ScreenReader.summarize(windows, w, h, { it }).first ?: continue
            screens++
            val items = summary.view.items
            horizontal += items.count { it.axis == "horizontal" }
            items.groupBy { listOf(it.role, it.text, it.hint, it.area, it.secret).joinToString("|") }.filterValues { it.size > 1 }
                .forEach { (k, v) -> pairs += f.name + ":" + k + ":" + v.map { it.axis } }
        }
        println("PROBE recorded screens=$screens sidewaysPlans=$plans horizontalItems=$horizontal itemsOnlyTheNewKeyKeeps=" + pairs.size + " " + pairs)
        assertTrue(pairs.isEmpty())
    }
}
