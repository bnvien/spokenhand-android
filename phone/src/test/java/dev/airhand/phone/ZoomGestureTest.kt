package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ZoomGestureTest {
    private val page = ScreenView("viewer", "Viewer",
        listOf(ScreenItem(1, "list", scrollable = true, area = listOf(0, 0, 1000, 1000))), window = "viewer#1")

    @Test fun aTappablePhotoCanBePinchedWithOrWithoutEdgeButtons() {
        val photo = ScreenItem(1, "image", tappable = true, area = listOf(0, 0, 1000, 1000))
        val edges = listOf(ScreenItem(2, "button", tappable = true, area = listOf(0, 0, 1000, 200)),
            ScreenItem(3, "button", tappable = true, area = listOf(0, 800, 1000, 1000)))
        for (direction in ZoomDirection.entries) for (buttons in listOf(emptyList(), edges)) {
            val view = page.copy(items = listOf(photo) + buttons)
            val (up, down) = checkNotNull(ZoomGesture.plan(view, direction, 1000, 1000, 10))
            for (y in listOf(up.start, up.end, down.start, down.end)) assertTrue(y in 211..789)
        }
        val button = photo.copy(role = "button")
        assertNull(ZoomGesture.plan(page.copy(items = listOf(button)), ZoomDirection.OUT, 1000, 1000, 10))
    }

    @Test fun bothStrokesClearAFullWidthPanelAndTheOppositeToolbar() {
        for (direction in ZoomDirection.entries) for (above in listOf(true, false)) {
            val free = if (above) 100..480 else 520..900
            val items = listOf(ScreenItem(1, "button", area = listOf(0, 0, 1000, free.first)),
                ScreenItem(2, "button", area = listOf(0, free.last, 1000, 1000)))
            val (up, down) = checkNotNull(ZoomGesture.plan(page.copy(items = items), direction, 1200, 1000, 10))
            for (y in listOf(up.start, up.end, down.start, down.end)) assertTrue(y in free.first + 11 until free.last - 10)
            assertTrue(kotlin.math.abs(up.endX - up.x) >= 30)
            assertEquals(direction == ZoomDirection.IN, down.endX - up.endX > down.x - up.x)
        }
    }

    @Test fun onlyABroadChangeThatSettlesInTheSameWindowCounts() {
        val size = 1200 to 1000
        fun frame(at: Long, colour: (Int) -> Int) = FrameStamp(at, IntArray(48 * 48, colour), size)
        val before = page.copy(frame = frame(100) { 0 })
        val after = page.copy(frame = frame(500) { 0x4080ff })
        assertTrue(ZoomGesture.changed(before, after) { at -> frame(at) { 0x4080ff } })
        assertFalse(ZoomGesture.changed(before, after) { at -> frame(at) { 0xff8040 } }) // video
        assertFalse(ZoomGesture.changed(before, after) { after.frame }) // same capture
        assertFalse(ZoomGesture.changed(before, after) { null })
        fun unproved(now: ScreenView) = assertFalse(ZoomGesture.changed(before, now) { error("No second capture needed") })
        unproved(after.copy(frame = frame(500) { if (it in 100..110) 0xffffff else 0 })) // moving dot
        unproved(after.copy(frame = frame(500) { 0x101010 })) // slight fade
        unproved(after.copy(window = "viewer#2"))
        unproved(after.copy(frame = after.frame!!.late()))
        unproved(after.copy(imageBlock = PictureBlock.PRIVATE))
        unproved(page)
        // Without a second capture: whether the planner sees another picture at all, also of a map that still moves.
        assertTrue(ZoomGesture.changed(before, after.copy(frame = after.frame!!.late()), null))
        assertFalse(ZoomGesture.changed(before, after.copy(frame = frame(500) { 0x101010 }), null))
        val left = before.copy(front = listOf(0, 0, 600, 1000))
        val rightChanged = left.copy(frame = frame(500) { if (it % 48 >= 24) 0xffffff else 0 })
        assertFalse(ZoomGesture.changed(left, rightChanged) { error("Other side only") })
    }

    @Test fun fingersMirrorOneAnotherAndNeverCross() {
        for (w in listOf(360, 900, 1080, 1812, 2176, 2400)) for (h in listOf(640, 1080, 1812, 2176, 2400)) {
            for (direction in ZoomDirection.entries) {
                val (up, down) = ZoomGesture.plan(page, direction, w, h, 10)!!
                assertEquals(w / 2, up.x)
                assertEquals(up.x, down.x)
                assertEquals(h / 2 * 2, up.start + down.start)
                assertEquals(h / 2 * 2, up.end + down.end)
                assertTrue(maxOf(up.start, up.end) < minOf(down.start, down.end))
                assertTrue(minOf(up.start, up.end) > h / 4 && maxOf(down.start, down.end) < 3 * h / 4)
                assertTrue(kotlin.math.abs(up.end - up.start) >= 30)
                assertEquals(direction == ZoomDirection.IN, down.end - up.end > down.start - up.start)
            }
        }
    }

    /** A page that never rests may have no picture. One of another size means that the screen turned. */
    @Test fun noPictureIsNeededButOneOfAnotherSizeForbids() {
        fun plan(size: Pair<Int, Int>?) = ZoomGesture.plan(page.copy(frame = size?.let { FrameStamp(1, intArrayOf(), it) }), ZoomDirection.OUT, 1080, 2400, 10)
        assertNotNull(plan(null))
        assertEquals(plan(null), plan(1080 to 2400))
        assertNull(plan(2400 to 1080))
        // Without room for both fingers it does not go ahead either way.
        assertNull(ZoomGesture.plan(page.copy(items = page.items + ScreenItem(2, "button", tappable = true, area = listOf(0, 0, 1000, 1000))), ZoomDirection.OUT, 1080, 2400, 10))
    }

    /** Sides that differ too much in size are no panes, and the middle of the screen can lie in the other app. */
    @Test fun bothFingersStayInTheWindowInFrontOfAnUnevenSplit() {
        fun view(front: List<Int>, other: List<Int>, w: Int, h: Int): ScreenView {
            val boxes = listOf(front, other)
            val plan = LiveScreen.classify(boxes.mapIndexed { i, b ->
                LiveScreen.Companion.Shape(android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION, b, true, "fixture$i", i == 0)
            }, w, h, "own")
            return ScreenReader.summarize(boxes.mapIndexed { i, b ->
                RawWindow(plan[i].first, "fixture$i", "", RawNode("View", scrollable = true, bounds = b), plan[i].second, b, id = i + 1)
            }, w, h, { it }).first!!.view
        }
        val slop = 10
        fun inside(front: List<Int>, other: List<Int>, w: Int = 1000, h: Int = 1000) {
            val view = view(front, other, w, h)
            assertEquals("fixture0", view.app)
            for (direction in ZoomDirection.entries) {
                val (up, down) = checkNotNull(ZoomGesture.plan(view, direction, w, h, slop)) { "$front" }
                for (finger in listOf(up, down)) {
                    assertTrue("$front $finger", finger.x in front[0] + slop..front[2] - slop)
                    for (y in listOf(finger.start, finger.end)) assertTrue("$front $finger", y in front[1] + slop..front[3] - slop)
                }
            }
        }
        for (height in listOf(1000, 950, 700)) {
            inside(listOf(0, 0, 330, height), listOf(340, 0, 1000, 1000))
            inside(listOf(670, 1000 - height, 1000, 1000), listOf(0, 0, 660, 1000))
        }
        // One above the other, with another width.
        inside(listOf(0, 0, 900, 330), listOf(0, 340, 1000, 1000))
        inside(listOf(100, 670, 1000, 1000), listOf(0, 0, 1000, 660))
        // Without room in its own window it does not take the other's.
        assertNull(ZoomGesture.plan(view(listOf(0, 0, 250, 950), listOf(260, 0, 1000, 1000), 1000, 1000), ZoomDirection.IN, 1000, 1000, slop))
        // One app on the whole screen stays as it was.
        val whole = page.copy(front = listOf(0, 0, 1080, 2400))
        for (direction in ZoomDirection.entries) assertEquals(ZoomGesture.plan(page, direction, 1080, 2400, slop), ZoomGesture.plan(whole, direction, 1080, 2400, slop))
    }

    /** The wide side of a split Fold, with the selected place of a map shown as a button in its middle. */
    @Test fun aSelectedPlaceLeavesRoomToZoomOnTheWideSide() {
        val (width, height, slop) = Triple(2208, 1840, 18)
        for ((left, right) in listOf(0 to 1462, 746 to width)) for (marker in listOf(96, 128, 180)) {
            val x = (left + right) / 2
            val y = height / 2
            val side = listOf(left, 0, right, height)
            val other = if (left == 0) listOf(right + 26, 0, width, height) else listOf(0, 0, left - 26, height)
            val place = RawNode("ImageButton", desc = "Selected place", clickable = true,
                bounds = listOf(x - marker / 2, y - 80, x + marker / 2, y + 40))
            val map = RawWindow("app", "example.map", "Map",
                RawNode("View", bounds = side, scrollable = true, children = listOf(place)), true, side, id = 1)
            val notes = RawWindow("app", "example.notes", "Notes", RawNode("View", bounds = other), false, other, id = 2)
            val view = ScreenReader.summarize(listOf(map, notes), width, height, { it }).first!!.view
            for (direction in ZoomDirection.entries) {
                val (up, down) = ZoomGesture.plan(view, direction, width, height, slop)!!
                assertEquals(up.x, down.x)
                assertTrue(up.x in left + slop..right - slop)
                assertTrue(kotlin.math.abs(up.x - x) >= marker / 2 + slop)
            }
        }
    }
}
