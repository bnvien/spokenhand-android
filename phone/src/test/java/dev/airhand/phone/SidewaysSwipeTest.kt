package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** "next photo" and "swipe left" were refused in a viewer that offers no list. */
class SidewaysSwipeTest {
    private fun item(ref: Int, role: String, area: List<Int>, text: String = "", list: Boolean = false, axis: String = "") =
        ScreenItem(ref, role, text, tappable = !list, scrollable = list, area = area, axis = axis)
    private fun view(vararg items: ScreenItem) = ScreenView("app.any", "Any", items.toList())
    private val all = listOf(0, 80, 1000, 950)
    private val rows = (0..7).map { item(it + 2, "row", listOf(0, 100 + it * 100, 1000, 195 + it * 100), "Mail $it") }

    @Test fun aPhotoViewerWithoutAListCanBeSwiped() {
        val viewer = view(item(1, "button", listOf(20, 60, 100, 100), "Navigate up"), item(2, "heading", listOf(400, 60, 600, 100), "Photos"),
            item(3, "text", listOf(460, 160, 540, 180), "1/2"), item(4, "row", listOf(980, 210, 1000, 300), "Edge panels"))
        assertFalse(Scrolling.onRow(viewer, 820, 500))
        // The whole viewer reported as one unnamed scroll area, and a photo with its own item.
        assertFalse(Scrolling.onRow(view(item(1, "list", all, list = true)), 820, 500))
        assertFalse(Scrolling.onRow(view(item(1, "list", all, list = true), item(2, "image", listOf(0, 200, 1000, 800))), 820, 500))
        // A map with a few buttons over it.
        assertFalse(Scrolling.onRow(view(item(1, "button", listOf(850, 700, 950, 760), "Location")), 820, 500))
    }

    @Test fun theFirstPassAvoidsEveryRow() {
        val inbox = view(item(1, "list", all, list = true), *rows.toTypedArray())
        for (y in 100..900 step 10) assertTrue("$y", Scrolling.onRow(inbox, 820, y))
        // Above and below the list it is free.
        assertFalse(Scrolling.onRow(inbox, 820, 40))
        // An inbox with one mail, and rows that say nothing about being tappable.
        assertTrue(Scrolling.onRow(view(item(1, "list", all, list = true), rows[4]), 500, 550))
        assertTrue(Scrolling.onRow(view(item(1, "list", all, list = true), rows[4].copy(tappable = false)), 500, 550))
    }

    @Test fun aTallPostOrASidewaysStripIsNoRow() {
        val post = item(2, "image", listOf(0, 200, 1000, 700), "Photo by Lan")
        val label = item(3, "text", listOf(100, 400, 900, 430), "Caption")
        assertFalse(Scrolling.onRow(view(item(1, "list", all, list = true), post, label), 500, 410))
        val strip = item(1, "list", listOf(0, 300, 1000, 450), list = true, axis = "horizontal")
        assertFalse(Scrolling.onRow(view(strip, item(2, "image", listOf(0, 300, 400, 450))), 200, 400))
    }

    @Test fun thePlannerMayNameAPhotoOrARowSideways() {
        val inbox = view(rows[0], rows[1])
        val apps = listOf("Any")
        fun check(act: Act, effect: Effect = Effect.NONE) = AgentGate.classify(inbox, apps, Decision(act, "Swipe", effect))
        assertEquals(AgentGate.Check.Allow, check(Act.Scroll(2, Direction.RIGHT)))
        assertTrue(check(Act.Scroll(2, Direction.DOWN)) is AgentGate.Check.Retry)
        assertTrue(check(Act.Scroll(99, Direction.RIGHT)) is AgentGate.Check.Retry)
        // Final: it is announced for the named row. Without a row there is nothing to announce, so it is refused.
        assertNotNull(AgentGate.finalAction(inbox, apps, Decision(Act.Scroll(2, Direction.RIGHT), "Archive Mail 0", Effect.COMMIT)))
        assertNull(AgentGate.finalAction(inbox, apps, Decision(Act.Scroll(null, Direction.RIGHT), "Archive", Effect.COMMIT)))
    }

    @Test fun theReasonReachesThePlannerWhole() {
        val marked = Scrolling.Held.ACTIONS.reason
        assertTrue(marked.length < 160 && "actions of their own" in marked && "tab or button" in marked && "Back only" in marked)
        for (reason in listOf(Scrolling.ON_ROW, Swiping.HELD, Swiping.ICON, Scrolling.Held.ROOM.reason, Scrolling.Held.CONTROL.reason)) {
            assertTrue(reason, reason.length < 160)
            assertTrue(reason, "Scroll target null" in reason && "Back only" in reason)
        }
    }

    @Test fun onlyTwoFullPageSiblingsWithDistinctDrawingOrdersHaveAClearFront() {
        val back = item(1, "list", listOf(0, 0, 1000, 1000), "Cards", list = true)
        val front = back.copy(ref = 2, axis = "horizontal")
        val both = view(back, front)
        assertNull(ScreenReader.shifted(back, both))
        for (page in listOf(both, view(front, back))) {
            assertEquals(front, Scrolling.front(back, page) { "parent" to it.ref })
            assertEquals(back, Scrolling.front(front, page) { "parent" to 3 - it.ref })
            assertNull(Scrolling.front(back, page) { it.ref to it.ref })
            assertNull(Scrolling.front(back, page) { "parent" to 2 })
            assertNull(Scrolling.front(back, page) { "parent" to it.ref - 1 })
            assertNull(Scrolling.front(back, page) { null })
        }
        assertNull(Scrolling.front(back, both.copy(partial = true)) { "parent" to it.ref })
        assertNull(Scrolling.front(back, view(back, front.copy(area = all))) { "parent" to it.ref })
        val header = back.copy(area = listOf(0, 0, 1000, 160))
        assertNull(Scrolling.front(header, view(header, header.copy(ref = 2))) { "parent" to it.ref })
        val inset = back.copy(area = all)
        val top = front.copy(area = all, more = true)
        assertEquals(top, Scrolling.front(inset, view(top, inset)) { "parent" to it.ref })
    }

    @Test fun identicalPagersKeepTheirOwnPlacesOnlyWhenTheyAreSiblings() {
        fun pager(vararg pages: RawNode) = RawNode("HorizontalScrollView", desc = "Cards", bounds = all,
            scrollable = true, children = pages.toList(), scrollActions = setOf("right"))
        fun read(vararg pages: RawNode): Summary {
            val root = RawNode("FrameLayout", bounds = all, children = pages.toList())
            val window = RawWindow("app", "lab", "Lab", root, true, all)
            return checkNotNull(ScreenReader.summarizeWindow(listOf(window), 1000, 1000, emptyMap(), { "Lab" }).first)
        }
        val back = pager()
        val front = pager()
        val both = read(back, front)
        assertEquals(listOf(back, front), both.sources)
        assertEquals(1, read(pager(pager())).sources.size)
        assertNull(Scrolling.front(both.view.items[0], both.view) { null })
        assertEquals(both.view.items[1], Scrolling.front(both.view.items[0], both.view) { "parent" to it.ref })
    }

    @Test fun aPagerAroundThePageItShowsIsTheListThatMovesSideways() {
        val page = listOf(0, 0, 1000, 1000)
        fun feed() = RawNode("ScrollView", bounds = page, scrollable = true, scrollActions = setOf("down"),
            children = (0..3).map { RawNode("TextView", text = "Post $it", bounds = listOf(0, it * 250, 1000, it * 250 + 250), clickable = true) })
        fun pager(vararg inside: RawNode) = RawNode("HorizontalScrollView", bounds = page, scrollable = true, scrollActions = setOf("right"), children = inside.toList())
        fun read(vararg nodes: RawNode) = checkNotNull(ScreenReader.summarizeWindow(listOf(RawWindow("app", "lab", "Lab",
            RawNode("FrameLayout", bounds = page, children = nodes.toList()), true, page)), 1000, 1000, emptyMap(), { "Lab" }).first)
        fun lists(now: Summary) = now.view.items.filter { it.scrollable }
        val stack = read(pager(feed()))
        assertEquals(listOf("horizontal", ""), lists(stack).map { it.axis })
        for (named in lists(stack)) {
            assertNull("The two look the same", ScreenReader.shifted(named, stack.view))
            assertEquals(lists(stack)[0], Scrolling.stacked(named, stack, sideways = true))
            assertEquals("Up and down the page inside it is meant", lists(stack)[1], Scrolling.stacked(named, stack, sideways = false))
        }
        // The same two lists, one over the other: nobody knows from the tree which of them has the finger.
        for (over in listOf(read(pager(), feed()), read(feed(), pager()))) for (named in lists(over)) {
            assertNull(ScreenReader.shifted(named, over.view))
            for (sideways in listOf(true, false)) assertNull(Scrolling.stacked(named, over, sideways))
            assertEquals("A finger reaches the one on top", page, Scrolling.shared(named, over.view))
        }
        for (sideways in listOf(true, false)) assertNull(Scrolling.stacked(lists(stack)[1].copy(area = listOf(0, 0, 1000, 160)), stack, sideways))
    }

    @Test fun onlyListsInOnePlaceAcrossTheMiddleShareAFinger() {
        val one = item(1, "list", all, list = true, axis = "horizontal")
        val two = one.copy(ref = 2)
        for (named in listOf(one, two)) assertEquals(all, Scrolling.shared(named, view(one, two)))
        assertNull("gone", Scrolling.shared(one, view(rows[0])))
        assertNull("one is left", Scrolling.shared(one, view(two)))
        assertNull("another page", Scrolling.shared(one.copy(text = "Cards"), view(one, two)))
        assertNull("a row", Scrolling.shared(rows[0], view(rows[0], rows[0].copy(ref = 9))))
        assertNull("half read", Scrolling.shared(one, view(one, two).copy(partial = true)))
        for (bad in listOf(two.copy(enabled = false), two.copy(overlay = true))) assertNull(Scrolling.shared(one, view(one, bad)))
        assertNull("secret", Scrolling.shared(one.copy(secret = true), view(one.copy(secret = true), two.copy(secret = true))))
        val strip = one.copy(area = listOf(0, 80, 1000, 160))
        assertNull("a strip at the top", Scrolling.shared(strip, view(strip, strip.copy(ref = 2))))
    }

    @Test fun swipeLeftIsClearOnlyWhereOneListMovesSidewaysAcrossTheMiddle() {
        val feed = item(1, "list", all, list = true)
        val pager = feed.copy(ref = 2, axis = "horizontal")
        val strip = pager.copy(ref = 3, area = listOf(0, 80, 1000, 160))
        fun clear(vararg items: ScreenItem) = listOf(Direction.LEFT, Direction.RIGHT).map { Reflexes.movable(view(*items), it) }.distinct().single()
        assertTrue(clear(feed)); assertTrue(clear(pager, feed))
        assertTrue("two pagers in one place", clear(pager, pager.copy(ref = 4)))
        assertFalse("a strip twice", clear(strip, strip.copy(ref = 4)))
        assertFalse("two feeds", clear(feed, feed.copy(ref = 2)))
        assertFalse("a pager and a strip", clear(pager, feed, strip))
        assertFalse("only a strip at the top", clear(feed, strip))
        assertFalse("in front of the app", clear(feed, pager.copy(overlay = true)))
        assertTrue(Reflexes.movable(view(pager, feed), Direction.DOWN))
    }

    @Test fun wholePageFindsSpaceBesideLinksAndBetweenRowsButNotThroughMail() {
        val page = listOf(0, 0, 1000, 1000)
        val list = item(1, "list", page, list = true)
        val full = (0..9).map { i -> item(i + 2, "row", listOf(0, i * 100, 1000, i * 100 + 100), "Note $i") }
        fun swipe(links: List<ScreenItem>, boxes: List<ScreenItem> = links, dir: Direction = Direction.RIGHT): List<Int>? {
            val shown = view(list, *links.toTypedArray())
            val raw = RawNode("ListView", scrollable = true, children = boxes.map { RawNode("View", bounds = it.area, clickable = true) })
            val guard = Scrolling.Guard(page = listOf(raw))
            return Scrolling.stroke(page, page, dir, 30, links.map { it.area }, slop = 10, safe = listOf(50, 60, 950, 920), pageButtons = emptyList()) { x, y ->
                guard.held(shown, x, y, false, pad = 10) != null
            }
        }
        val links = full.map { it.copy(area = it.area.toMutableList().apply { set(2, 915) }) }
        assertTrue(checkNotNull(swipe(links))[0] in 926..949)
        val rtl = full.map { it.copy(area = it.area.toMutableList().apply { set(0, 85) }) }
        assertTrue(checkNotNull(swipe(rtl, dir = Direction.LEFT))[0] in 50..74)
        val spaced = full.filterNot { it.ref == 7 }
        assertEquals(550, checkNotNull(swipe(spaced))[1])
        assertNull(swipe(full))
        assertNull("short labels inside full mail rows", swipe(links, full))
        assertNull("a missing label does not prove a gap", swipe(spaced, full))
        assertEquals(Scrolling.Held.ROW, Scrolling.rowBlock(null, 800, 100, 10, hit = false, allowRow = true))
        val row = RawNode("View", bounds = listOf(0, 0, 600, 100), clickable = true)
        assertEquals(Scrolling.Held.ROW, Scrolling.rowBlock(RawNode("ListView", unread = true, children = List(3) { row }), 800, 100, 10, hit = false, allowRow = true))
    }

    @Test fun aButtonDoesNotBlockAStrokeButSlidersAndSwitchesDo() {
        val pay = item(1, "button", all, "Pay 12 credits")
        val guard = Scrolling.Guard(page = emptyList())
        assertNull(guard.held(view(pay), 810, 500, false))
        for (role in listOf("switch", "slider"))
            assertEquals(Scrolling.Held.CONTROL, guard.held(view(pay.copy(role = role)), 810, 500, false))
    }

    @Test fun aPlainShortcutLeavesTheStartingPlaceOpen() {
        val single = view(item(1, "list", all, list = true), *rows.toTypedArray())
        assertEquals(Act.Scroll(null, Direction.RIGHT), Reflexes.decide("swipe left", single, emptyList())?.act)
        assertEquals(Act.Scroll(null, Direction.LEFT), Reflexes.decide("swipe right", single, emptyList())?.act)
    }

    @Test fun anActionOnARowStillCountsWhenTheWholeListFits() {
        val row = rows[2]
        val guard = Scrolling.Guard(page = listOf(RawNode("View", bounds = row.area, clickable = true, rowAction = true)))
        repeat(2) { assertEquals(Scrolling.Held.ACTIONS, guard.held(view(row), 800, 350, false, rows = true)) }
        assertNull(guard.held(view(row), 800, 350, true))
    }

    @Test fun onlyAfterFreeSpaceRunsOutCanAnUnmarkedRowTakeASwipe() {
        val list = item(1, "list", all, list = true)
        val page = view(list, *rows.toTypedArray())
        val drag = Act.Swipe(DropSpot(800, 350), DropSpot(150, 350))
        fun guard(mark: Int = -1, child: Boolean = false, unread: Boolean = false): Scrolling.Guard {
            val entries = rows.mapIndexed { i, it ->
                RawNode("View", bounds = it.area.map { n -> n * 2 }, longClickable = true, rowAction = i == mark && !child,
                    children = if (i == mark && child) listOf(RawNode("TextView", rowAction = true)) else emptyList())
            }
            return Scrolling.Guard(page = listOf(RawNode("ListView", scrollable = true, unread = unread, children = entries)))
        }
        fun tryRow(g: Scrolling.Guard, v: ScreenView = page) = g.held(v, 800, 350, false, 1600, 700, rows = true)
        assertEquals(Scrolling.Held.ROW, guard().held(page, 800, 350, false, 1600, 700))
        assertNull(tryRow(guard()))
        assertNull("an action on a different row", tryRow(guard(3)))
        assertEquals(Scrolling.Held.ACTIONS, tryRow(guard(2)))
        assertEquals(Scrolling.Held.ACTIONS, tryRow(guard(2, child = true)))
        assertEquals(Scrolling.Held.ROW, tryRow(guard(unread = true)))
        assertEquals(Scrolling.Held.ROW, tryRow(guard(), page.copy(partial = true)))
        assertEquals(Scrolling.Held.ROW, tryRow(guard(), page.copy(unreadable = true)))
        assertEquals(Scrolling.Held.ROW, tryRow(guard(), page.copy(secret = true)))
        assertEquals(Scrolling.Held.ACTIONS.reason, Swiping.blocked(page, drag, 2000, 2000, sources = guard(2).page))
        assertNull(Swiping.blocked(page, drag, 2000, 2000, sources = guard().page))
        for (role in listOf("slider", "switch")) {
            val control = item(100, role, rows[2].area, "Pay 12 credits")
            assertEquals(Scrolling.Held.CONTROL, tryRow(guard(), page.copy(items = page.items + control)))
        }
    }

    @Test fun pageActionsComeBeforeFingerSwipesAndSideStripsStayOutOfTheWay() {
        val boxes = listOf(listOf(0, 0, 1000, 400), listOf(0, 400, 1000, 650))
        val items = boxes.mapIndexed { i, a -> item(i + 1, "list", a, list = true, axis = "horizontal") }
        val shown = view(*items.toTypedArray())
        for (d in listOf(Direction.RIGHT, Direction.LEFT)) {
            val way = d.name.lowercase()
            val pages = boxes.map { RawNode("View", bounds = it, scrollable = true, scrollActions = setOf("page-$way", way)) }
            val action = Act.Scroll(null, d)
            assertSame(pages[1], Scrolling.source(action, shown, Summary(shown, pages), null))
            assertNull(Scrolling.source(action, shown, Summary(view(items[0]), listOf(pages[0])), null))
            val button = items[1].copy(tappable = true, role = "button", text = "Pay 12 credits")
            assertSame(pages[1], Scrolling.source(action, shown, Summary(view(button), listOf(pages[1])), null))
            for (role in listOf("slider", "switch")) {
                val control = items[1].copy(tappable = true, role = role, text = "Pay 12 credits")
                assertNull(Scrolling.source(action, shown, Summary(view(control), listOf(pages[1])), null))
            }
            val plan = Scrolling.plan(null, pages[1], d, rtl = true) as Scrolling.Plan.Action
            assertEquals("page-$way", plan.action)
            assertTrue(Scrolling.turns(plan))
            val pager = RawNode("ViewPager2", bounds = all, scrollable = true, scrollActions = setOf(way))
            assertTrue(Scrolling.turns(Scrolling.plan(null, pager, d) as Scrolling.Plan.Action))
        }
    }
}
