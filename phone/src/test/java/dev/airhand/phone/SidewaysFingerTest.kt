package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/** "next photo" stopped between two photos, because the list's own action was used. */
class SidewaysFingerTest {
    private val sideways = listOf(Direction.LEFT, Direction.RIGHT)
    private fun item(ref: Int, role: String, area: List<Int>, list: Boolean = false, axis: String = "") =
        ScreenItem(ref, role, "$role $ref", tappable = !list, scrollable = list, area = area, axis = axis)
    private fun view(vararg items: ScreenItem) = ScreenView("app.any", "Any", items.toList())
    private fun photos(n: Int, width: Int = 1080, top: Int = 0, height: Int = 900) =
        (0 until n).map { RawNode("ImageView", bounds = listOf(it * width, top, (it + 1) * width, top + height)) }
    private fun gallery(children: List<RawNode>, role: String = "HorizontalScrollView", actions: Set<String>? = setOf("forward", "backward"),
                        collection: Pair<Int, Int>? = null) =
        RawNode(role, scrollable = true, scrollActions = actions, collection = collection, bounds = listOf(0, 0, 1080, 900), children = children)

    @Test fun aGalleryMovesByMoreThanHalfAndLessThanOnePageOnEveryWidth() {
        val slop = 24
        for (w in listOf(1080, 1840, 2208)) for ((l, r) in listOf(0 to w, 0 to w / 2, w / 2 to w, w * 55 / 100 to w, 100 to 500, w / 4 to w * 3 / 4)) for (d in sideways) {
            val page = listOf(0, 0, w, 2000)
            val edge = 80
            val s = checkNotNull(Scrolling.stroke(listOf(l, 500, r, 900), page, d, 3 * slop, slop = slop, safe = listOf(edge, 120, w - edge, 1840))) { "$w $l $r" }
            val moved = (abs(s[2] - s[0]) - slop).toDouble() / (r - l)
            assertTrue("$w $l-$r $d moved $moved", moved > 0.52 && moved < 0.75)
            assertEquals("in the middle", 700, s[1]); assertEquals(s[1], s[3])
            for (x in listOf(s[0], s[2])) assertTrue("$w $l-$r $d $s", x >= maxOf(l, edge) && x <= minOf(r, w - edge))
            if (d == Direction.RIGHT) assertTrue(s[2] < s[0]) else assertTrue(s[2] > s[0])
        }
    }

    @Test fun aSidewaysStrokeNeverLeavesTheTargetOrStartsWhereItMayNot() {
        val r = Random(323)
        var drawn = 0
        repeat(20_000) {
            val w = r.nextInt(600, 2300); val h = r.nextInt(600, 2300)
            val l = r.nextInt(-50, w); val t = r.nextInt(-50, h)
            val area = listOf(l, t, l + r.nextInt(1, w), t + r.nextInt(1, h))
            val safe = listOf(60, 100, w - 60, h - 100)
            val no = r.nextInt(0, w).let { x -> listOf(x, 0, x + r.nextInt(1, 300), h) }
            fun bad(x: Int, y: Int) = x >= no[0] && x < no[2] && y >= no[1] && y < no[3]
            for (d in sideways) {
                val s = Scrolling.stroke(area, listOf(0, 0, w, h), d, 72, slop = 24, safe = safe, bad = ::bad) ?: continue
                drawn++
                assertFalse("$area $no $s", bad(s[0], s[1]))
                assertTrue(abs(s[2] - s[0]) >= 72)
                for (x in listOf(s[0], s[2])) assertTrue("$area $s", x >= maxOf(area[0], 60) && x <= minOf(area[2], w - 60))
                assertTrue(s[1] >= maxOf(area[1], 100) && s[1] < minOf(area[3], h - 100))
            }
        }
        assertTrue("$drawn", drawn > 10_000)
    }

    @Test fun aGalleryIsAStripAndARowThatSlidesAsideIsNot() {
        assertTrue(Scrolling.strip(gallery(photos(8))))
        // The usual shape: one wrapper that holds the pages.
        assertTrue(Scrolling.strip(gallery(listOf(RawNode("LinearLayout", bounds = listOf(0, 0, 8640, 900), children = photos(8))))))
        // Only the photo in front is in the tree, but the list says how many it has.
        assertTrue(Scrolling.strip(gallery(photos(1), "RecyclerView", collection = 1 to 8)))
        // A mail row that slides aside: its content and two narrow buttons.
        val mail = listOf(RawNode("LinearLayout", bounds = listOf(0, 0, 1080, 200)),
            RawNode("Button", bounds = listOf(1080, 0, 1280, 200)), RawNode("Button", bounds = listOf(1280, 0, 1480, 200)))
        assertFalse(Scrolling.strip(gallery(listOf(RawNode("LinearLayout", bounds = listOf(0, 0, 1480, 200), children = mail)))))
        // The same row when its parts are of one kind and out of sight.
        fun part(l: Int, r: Int) = RawNode("View", bounds = listOf(l, 0, r, 200))
        assertFalse(Scrolling.strip(gallery(listOf(part(0, 1080), part(1080, 1080), part(1080, 1080), part(1080, 1080)))))
        // A low web banner with eight photos: Android cuts those out of sight down to nothing.
        assertTrue(Scrolling.strip(gallery(listOf(part(0, 1080)) + List(7) { part(1080, 1080) })))
        // Two lines of text in one row are not two entries.
        val lines = listOf(RawNode("TextView", bounds = listOf(0, 0, 1000, 90)), RawNode("TextView", bounds = listOf(0, 90, 1000, 180)))
        assertFalse(Scrolling.strip(gallery(listOf(RawNode("LinearLayout", bounds = listOf(0, 0, 1000, 180), children = lines)))))
        // Known to move up and down, or unknown.
        assertFalse(Scrolling.strip(gallery(photos(8), "ListView")))
        assertFalse(Scrolling.strip(gallery(photos(8), "View")))
    }

    @Test fun aStripInsideAPageIsNoRowButAPagerAroundAnInboxChangesNothing() {
        val list = listOf(0, 100, 1000, 900)
        val chips = listOf(0, 300, 1000, 380)
        val page = view(item(1, "list", list, list = true), item(2, "row", listOf(0, 100, 1000, 290)), item(3, "row", listOf(0, 300, 300, 380)),
            item(4, "row", listOf(310, 300, 600, 380)), item(5, "row", listOf(0, 390, 1000, 600)))
        assertTrue(Scrolling.onRow(page, 200, 340))
        assertFalse(Scrolling.onRow(page, 200, 340, listOf(chips)))
        assertTrue("the row under the strip", Scrolling.onRow(page, 200, 500, listOf(chips)))
        // The pager covers the inbox, or more than the inbox.
        for (pager in listOf(list, listOf(0, 50, 1000, 950))) assertTrue("$pager", Scrolling.onRow(page, 200, 500, listOf(pager)))
    }

    @Test fun aSwipeStartsOnNoSliderSwitchOrOtherListUnlessNamed() {
        val screen = view(item(1, "list", listOf(0, 0, 1000, 1000), list = true, axis = "horizontal"),
            item(2, "slider", listOf(0, 450, 1000, 550)), item(3, "switch", listOf(800, 100, 950, 200)))
        val guard = Scrolling.Guard()
        assertEquals(Scrolling.Held.CONTROL, guard.held(screen, 500, 500, false))
        assertEquals("also a final step", Scrolling.Held.CONTROL, guard.held(screen, 500, 500, true))
        assertEquals(Scrolling.Held.CONTROL, guard.held(screen, 900, 150, false))
        assertNull(guard.held(screen, 500, 300, false))
        assertNull(guard.copy(named = 2).held(screen, 500, 500, false))
        assertEquals(Scrolling.Held.CONTROL, guard.copy(others = listOf(listOf(0, 600, 1000, 800))).held(screen, 500, 700, false))
        // With no information about a row's actions only a final step may start.
        val inbox = view(item(1, "list", listOf(0, 0, 1000, 1000), list = true), item(2, "row", listOf(0, 400, 1000, 500)))
        assertEquals(Scrolling.Held.ROW, guard.held(inbox, 500, 450, false))
        assertNull(guard.held(inbox, 500, 450, true))
    }

    @Test fun aListInsideAnotherSidewaysListIsNested() {
        val clips = gallery(photos(3))
        val feed = RawNode("ScrollView", scrollable = true, scrollActions = setOf("down"), bounds = listOf(0, 0, 1080, 2000), children = listOf(clips))
        val pager = RawNode("ViewPager", scrollable = true, scrollActions = setOf("forward"), bounds = listOf(0, 0, 1080, 2000), children = listOf(feed))
        assertTrue(Scrolling.nested(pager, clips))
        assertFalse(Scrolling.nested(feed, clips))
        assertFalse(Scrolling.nested(pager, pager))
        assertFalse(Scrolling.nested(null, clips))
    }

    /** A pager that offers its page action on its first page and refuses it there left "swipe right" without any effect. */
    @Test fun aFingerFollowsARefusedPageActionOnly() {
        assertTrue(Scrolling.fingerToo(turn = true, nested = false, final = false, answered = 70))
        assertFalse("taken or never asked", Scrolling.fingerToo(turn = true, nested = false, final = false, answered = null))
        assertFalse("the list around it would move", Scrolling.fingerToo(turn = true, nested = true, final = false, answered = 70))
        assertFalse("a final step", Scrolling.fingerToo(turn = true, nested = false, final = true, answered = 70))
        assertFalse("the finger was held back before the action", Scrolling.fingerToo(turn = false, nested = false, final = false, answered = 70))
        assertFalse("silence is no refusal", Scrolling.fingerToo(turn = true, nested = false, final = false, answered = 5_000))
    }

    @Test fun atItsEndAListInsideAnotherIsNotSwiped() {
        val inner = gallery(photos(3), actions = setOf("backward"))
        val pager = RawNode("ViewPager", scrollable = true, scrollActions = setOf("forward"), bounds = listOf(0, 0, 1080, 2000), children = listOf(inner))
        assertTrue(Scrolling.leaves(pager, inner, Direction.RIGHT, rtl = false))
        assertFalse(Scrolling.leaves(pager, inner, Direction.LEFT, rtl = false))
        // Nothing around it moves sideways: a swipe there is harmless and some pages load more.
        assertFalse(Scrolling.leaves(RawNode("FrameLayout", children = listOf(inner)), inner, Direction.RIGHT, rtl = false))
        // A list that reports nothing is not at its end.
        assertFalse(Scrolling.leaves(pager, gallery(photos(3), actions = emptySet()), Direction.RIGHT, rtl = false))
        assertFalse("forward says no side right to left", Scrolling.leaves(pager, inner, Direction.RIGHT, rtl = true))
        val sides = gallery(photos(3), actions = setOf("left", "backward"))
        val around = RawNode("ViewPager", scrollable = true, scrollActions = setOf("forward"), bounds = listOf(0, 0, 1080, 2000), children = listOf(sides))
        assertTrue(Scrolling.leaves(around, sides, Direction.RIGHT, rtl = true))
    }

    @Test fun rightToLeftOnlyLeftAndRightNameASide() {
        val generic = gallery(photos(3))
        assertEquals(Scrolling.Plan.Action(generic, "forward"), Scrolling.plan(null, generic, Direction.RIGHT))
        assertEquals(Scrolling.Plan.None, Scrolling.plan(null, generic, Direction.RIGHT, rtl = true))
        val sides = gallery(photos(3), actions = setOf("left", "right", "forward", "backward"))
        for (d in sideways) assertEquals(Scrolling.Plan.Action(sides, d.name.lowercase()), Scrolling.plan(null, sides, d, rtl = true))
        // Up and down do not depend on it.
        val list = RawNode("ListView", scrollable = true, scrollActions = setOf("forward"), bounds = listOf(0, 0, 1080, 900))
        assertEquals(Scrolling.Plan.Action(list, "forward"), Scrolling.plan(null, list, Direction.DOWN, rtl = true))
    }

    @Test fun everyReasonReachesThePlannerWhole() {
        for (h in Scrolling.Held.entries) assertTrue("$h ${h.reason.length}", h.reason.length <= 160 && h.word.matches(Regex("[a-z_]+")))
    }
}
