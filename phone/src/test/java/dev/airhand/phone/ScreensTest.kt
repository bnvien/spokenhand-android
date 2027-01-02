package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Split screen on the inner display, the cover size and folding mid-task. */
class ScreensTest {
    private val lab = "dev.airhand.lab"
    private val clock = "com.google.android.deskclock"
    private val names = AppNames.names(listOf(
        AppNames.Entry("Lab Chat", lab, "$lab.ChatActivity"), AppNames.Entry("Lab Notes", lab, "$lab.NotesActivity"),
        AppNames.Entry("Lab Mail", lab, "$lab.MailActivity"), AppNames.Entry("Clock", clock, "com.android.deskclock.DeskClock"),
    )) { if (it == lab) "Task Lab" else it }
    // The inner display of the lab Fold, as Android reports the split: Chat on the left, Notes on the right.
    private val w = 2208
    private val h = 1840
    private val left = listOf(0, 0, 1091, 1840)
    private val right = listOf(1117, 0, 2208, 1840)

    private fun chat(focused: Boolean, box: List<Int> = left, id: Int = 1) = RawWindow("app", lab, "Lab Chat", RawNode("FrameLayout", bounds = box,
        children = listOf(RawNode("TextView", text = "Ari Lane", heading = true, bounds = listOf(box[0] + 40, 60, box[2] - 40, 140)),
            RawNode("EditText", text = "Running late", hint = "Message", editable = true, bounds = listOf(box[0] + 40, 1700, box[2] - 240, 1800)),
            RawNode("Button", text = "Send", clickable = true, bounds = listOf(box[2] - 220, 1700, box[2] - 40, 1800)))), focused, box, id = id)
    private fun notes(focused: Boolean, box: List<Int> = right, id: Int = 2) = RawWindow("app", lab, "Lab Notes", RawNode("FrameLayout", bounds = box,
        children = listOf(RawNode("TextView", text = "My notes", heading = true, bounds = listOf(box[0] + 40, 60, box[2] - 40, 140)),
            RawNode("Button", text = "Packing", clickable = true, bounds = listOf(box[0] + 40, 300, box[2] - 40, 400)),
            RawNode("TextView", text = "Hat and water bottle", bounds = listOf(box[0] + 40, 420, box[2] - 40, 480)))), focused, box, id = id)
    private fun clockWindow(focused: Boolean, box: List<Int> = right) = RawWindow("app", clock, "Clock", RawNode("FrameLayout", bounds = box,
        children = listOf(RawNode("TextView", text = "Alarms", heading = true, bounds = listOf(box[0] + 40, 60, box[2] - 40, 140)),
            RawNode("TextView", text = "8:30 AM", bounds = listOf(box[0] + 40, 300, box[2] - 40, 400)))), focused, box, id = 3)

    private fun read(vararg windows: RawWindow, width: Int = w, height: Int = h): ScreenView =
        ScreenReader.summarizeWindow(windows.toList(), width, height, names, { app ->
            names.entries.firstOrNull { it.value.packageName == app }?.key ?: app
        }).let { checkNotNull(it.first) { "No view: " + it.second } }.view

    private fun send(v: ScreenView): String {
        val tap = Act.Tap(v.items.single { it.text == "Send" }.ref)
        val c = AgentGate.classify(v, emptyList(), Decision(tap, "Send", Effect.COMMIT, kind = AgentGate.Kind.SEND))
        return if (c is AgentGate.Check.Review) "Review " + c.action.kind + " app=" + c.action.app else c::class.simpleName.orEmpty()
    }

    @Test fun twoAppsSideBySideAreASplit() {
        assertEquals(0 to 1, Panes.split(listOf(left, right), w, h))
        // One above the other, as on a phone held upright.
        assertEquals(0 to 1, Panes.split(listOf(listOf(0, 0, 1080, 1180), listOf(0, 1220, 1080, 2400)), 1080, 2400))
        // One app filling the screen, a dialog over it or a picture-in-picture window is not.
        assertNull(Panes.split(listOf(listOf(0, 0, w, h)), w, h))
        assertNull(Panes.split(listOf(listOf(300, 500, 1900, 1300), listOf(0, 0, w, h)), w, h))
        assertNull(Panes.split(listOf(listOf(1700, 1300, 2150, 1600), listOf(0, 0, w, h)), w, h))
        // A large dialog inside the left side does not pair with the right side: the sides are furthest back.
        assertEquals(1 to 2, Panes.split(listOf(listOf(100, 300, 1000, 1500), left, right), w, h))
        assertEquals("left", Panes.side(left, right))
        assertEquals("right", Panes.side(right, left))
        assertEquals("bottom", Panes.side(listOf(0, 1220, 1080, 2400), listOf(0, 0, 1080, 1180)))
    }

    @Test fun theActiveSideIsReadAndTheOtherIsNamedWithItsText() {
        for (order in listOf(listOf(chat(true), notes(false)), listOf(notes(false), chat(true)))) {
            val v = read(*order.toTypedArray())
            assertEquals("Lab Chat", v.appName)
            assertFalse("A split side is the page, not a dialog", v.dialog)
            assertFalse("The other side is not in front of this one", v.foreign)
            assertTrue(v.items.none { it.text == "Packing" })
            assertEquals(listOf("left" to true, "right" to false), v.panes.map { it.side to it.active })
            assertEquals(listOf("Lab Chat", "Lab Notes"), v.panes.map { it.appName })
            assertEquals(listOf("My notes", "Packing", "Hat and water bottle"), v.panes[1].text)
            assertTrue(v.panes[0].text.isEmpty())
            assertEquals(listOf(0, 0, 494, 1000), v.panes[0].area)
            // The announcement names the app of the active side.
            assertEquals("Review SEND app=Lab Chat", send(v))
        }
        val other = read(chat(false), notes(true))
        assertEquals("Lab Notes", other.appName)
        assertEquals(listOf("left" to false, "right" to true), other.panes.map { it.side to it.active })
        assertTrue(other.panes[0].text.containsAll(listOf("Ari Lane", "Send")))
        assertTrue(other.items.none { it.text == "Send" })
    }

    @Test fun anotherAppOnTheOtherSide() {
        val v = read(clockWindow(false), chat(true))
        assertEquals(listOf("Lab Chat", "Clock"), v.panes.map { it.appName })
        assertEquals("Review SEND app=Lab Chat", send(v))
        assertEquals(listOf("Alarms", "8:30 AM"), v.panes[1].text)
    }

    @Test fun withNoFocusTheSideIsUnknown() {
        val v = read(chat(false), notes(false))
        assertTrue(v.foreign)
    }

    @Test fun aDialogOverOneSideBelongsToThatSide() {
        val dialog = RawWindow("dialog", lab, "", RawNode("FrameLayout", bounds = listOf(1300, 600, 2000, 1100), children = listOf(
            RawNode("TextView", text = "Delete note?", bounds = listOf(1340, 640, 1960, 700)),
            RawNode("Button", text = "Delete", clickable = true, bounds = listOf(1700, 1000, 1960, 1080)))), true, listOf(1300, 600, 2000, 1100), id = 9)
        val v = read(dialog, chat(false), notes(false))
        assertEquals(listOf("left" to false, "right" to true), v.panes.map { it.side to it.active })
        assertTrue(v.items.any { it.text == "Delete" })
        assertTrue(v.items.none { it.text == "Send" })
        // A dialog over the other side stays with it: the active side reads as before.
        val mine = read(dialog.let { RawWindow("dialog", lab, "", it.root, false, it.bounds, id = 9) }, chat(true), notes(false))
        assertEquals("Lab Chat", mine.appName)
        assertFalse(mine.foreign)
        assertTrue(mine.items.none { it.text == "Delete" })
        assertEquals("Delete note?", mine.panes[1].text.first())
    }

    @Test fun aPasswordOnTheOtherSideDoesNotHideTheChat() {
        val login = RawWindow("app", clock, "Clock", RawNode("FrameLayout", bounds = right, children = listOf(
            RawNode("EditText", text = "•", password = true, editable = true, bounds = listOf(1200, 300, 2100, 400)))), false, right, id = 3)
        val (summary, reason) = ScreenReader.summarizeWindow(listOf(chat(true), login), w, h, names, { it })
        assertNull(reason)
        assertEquals("Lab Chat", checkNotNull(summary).view.appName)
    }

    @Test fun theModelIsToldWhichAppIsWhereAndWhichIsActive() {
        val json = ScreenJson.view(read(chat(true), notes(false)))
        assertTrue(json, json.contains("\"split\":{\"note\":"))
        assertTrue(json.contains("\"side\":\"left\",\"app\":\"Lab Chat\",\"active\":true"))
        assertTrue(json.contains("\"side\":\"right\",\"app\":\"Lab Notes\",\"active\":false"))
        assertTrue(json.contains("\"text\":[\"My notes\",\"Packing\",\"Hat and water bottle\"]"))
        // One app on the screen: nothing new.
        assertFalse(ScreenJson.view(read(chat(true, listOf(0, 0, w, h)))).contains("split"))
    }

    @Test fun touchesStayInTheActiveSide() {
        val panes = read(chat(true), notes(false)).panes
        val page = Panes.page(panes, listOf(100, 200, 900, 800))
        assertTrue(page[0] >= 0 && page[2] <= 494)
        assertEquals(listOf(100, 200, 900, 800), Panes.page(emptyList(), listOf(100, 200, 900, 800)))
    }

    @Test fun reviewZoomStaysInTheActivePageOnUnevenSplit() {
        val narrow = listOf(0, 0, 720, h)
        val wide = listOf(746, 0, w, h)
        val shown = read(notes(true, narrow), clockWindow(false, wide))
        val before = shown.copy(frame = FrameStamp(1, intArrayOf(), w to h))
        val act = Act.Zoom(ZoomDirection.IN)
        check(AgentGate.classify(before, emptyList(), Decision(act, "Zoom in")) == AgentGate.Check.Allow)
        check(PreciseScroll.samePage(before, shown))
        val plan = ZoomGesture.plan(before, act.direction, w, h, 18) ?: return
        if (plan != ZoomGesture.plan(shown, act.direction, w, h, 18)) return
        val active = before.panes.single { it.active }.area
        assertTrue("Both fingers should land in the active pane $active, got $plan",
            listOf(plan.upper, plan.lower).all { it.x * 1000 / w in active[0] until active[2] })
    }

    @Test fun reviewInactiveMailRowsKeepTheirSwipeGuard() {
        fun mail(focus: Boolean) = RawWindow("app", "fixture.mail", "Mail", RawNode("RecyclerView",
            scrollable = true, bounds = right, scrollActions = setOf("down"), children = listOf(
                RawNode("View", text = "Seed list", clickable = true, bounds = listOf(1120, 550, 2200, 700))
            )), focus, right, id = 5)
        val swipe = Act.Swipe(DropSpot(900, 350), DropSpot(540, 350))
        val active = read(mail(true), notes(false, left))
        check(Swiping.blocked(active, swipe, w, h) != null)
        val other = read(notes(true, left), mail(false))
        check("Seed list" in other.panes.single { !it.active }.text)
        val allowed = AgentGate.classify(other, emptyList(), Decision(swipe, "Swipe")) == AgentGate.Check.Allow &&
            Swiping.refusal(other, swipe, false) == null &&
            ScreenReader.sameUnder(other, other, 900, 350, pictured = true) &&
            Swiping.blocked(other, swipe, w, h) == null
        assertFalse("The same non-final swipe passed with Mail in the inactive pane", allowed)
    }

    /** Side by side in every shape Android offers, and one above the other. */
    @Test fun bothFingersOfAZoomStayInTheActiveSideWithRoomToMove() {
        for ((first, second) in listOf(left to right, listOf(0, 0, 720, h) to listOf(746, 0, w, h), listOf(0, 0, 1462, h) to listOf(1488, 0, w, h),
            listOf(0, 0, w, 900) to listOf(0, 940, w, h))) for (mine in listOf(true, false)) for (direction in ZoomDirection.entries) {
            fun map(box: List<Int>, focused: Boolean, id: Int) = RawWindow("app", "fixture.map$id", "Map", RawNode("View", scrollable = true, bounds = box), focused, box, id = id)
            val (box, view) = (if (mine) first else second) to read(map(first, mine, 1), map(second, !mine, 2))
            val plan = checkNotNull(ZoomGesture.plan(view, direction, w, h, 18)) { "no room in $box" }
            for (s in listOf(plan.upper, plan.lower)) assertTrue("$s in $box", s.x in box[0] + 18..box[2] - 18 && listOf(s.start, s.end).all { it in box[1] + 18..box[3] - 18 })
        }
    }

    @Test fun aSwipeOnTheActiveSideOrTheDividerGoesOutAsBefore() {
        for ((view, own, other) in listOf(Triple(read(clockWindow(true), chat(false)), 900, 100), Triple(read(clockWindow(true, left), chat(false, right)), 100, 900))) {
            fun held(x: Int) = Swiping.blocked(view, Act.Swipe(DropSpot(x, 600), DropSpot(500, 600)), w, h) != null
            assertFalse(held(own))
            assertTrue(held(other))
            // The bar between the two belongs to neither, and moving it is Android's.
            assertFalse(held(500))
        }
    }

    @Test fun thePictureLeavesOutASideThatMayNotBeRead() {
        val windows = listOf(9 to listOf(1300, 600, 2000, 1100), 1 to left, 2 to right)
        val readable = listOf(Pane(lab, "Lab Chat", "left", true, listOf(0, 0, 494, 1000)), Pane(clock, "Clock", "right", false, listOf(505, 0, 1000, 1000)))
        assertEquals(listOf(9, 1, 2), ScreenShot.layout(windows, readable, w, h))
        val hidden = listOf(readable[0], readable[1].copy(readable = false))
        assertEquals(listOf(1), ScreenShot.layout(windows, hidden, w, h))
        assertEquals(listOf(1), ScreenShot.layout(listOf(1 to listOf(0, 0, w, h)), emptyList(), w, h))
    }

    @Test fun theCoverSizeReadsAsOneOrdinaryApp() {
        // The lab's cover emulation: 1080 x 2092 at the same density.
        val cover = listOf(0, 0, 1080, 2092)
        val v = read(chat(true, cover), width = 1080, height = 2092)
        assertTrue(v.panes.isEmpty())
        assertFalse(v.dialog)
        assertFalse(v.foreign)
        assertEquals("Review SEND app=Lab Chat", send(v))
        val sendArea = v.items.single { it.text == "Send" }.area
        assertTrue(sendArea.all { it in 0..1000 })
        // An app kept in compatibility mode, scaled down and centered on the cover, is still the app.
        val scaled = listOf(90, 170, 990, 1914)
        assertFalse(read(chat(true, scaled), width = 1080, height = 2092).dialog)
    }

    @Test fun foldingOrUnfoldingIsAnotherScreenButTurningIsNot() {
        val inner = 2208 to 1840
        val cover = 1080 to 2092
        assertTrue(ScreenChange.switched(inner, cover))
        assertTrue(ScreenChange.switched(cover, inner))
        assertFalse(ScreenChange.switched(inner, 1840 to 2208))
        assertFalse(ScreenChange.switched(inner, inner))
        assertFalse(ScreenChange.switched(null, inner))
        assertFalse(ScreenChange.switched(inner, 2206 to 1840))
    }
}
