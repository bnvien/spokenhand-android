package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class GestureGeometryTest {
    private val portrait = 1080 to 2400
    private val landscape = 2400 to 1080
    private val expanded = 1800 to 2200
    private fun frame(size: Pair<Int, Int>, at: Long) = ScreenView("reader", "Reader",
        listOf(ScreenItem(1, "image", area = listOf(0, 0, 1000, 1000))), image = byteArrayOf(1),
        window = "reader#1", frame = FrameStamp(at, intArrayOf(), size))
    private val original = frame(portrait, 1)

    @Test fun aThinTargetMustIntersectTheSafePaneBeforeUsingAPageStroke() {
        val pane = listOf(0, 1200, 1080, 2400)
        val safe = listOf(44, 1200, 1036, 2208)
        fun stroke(area: List<Int>) = Scrolling.stroke(area, pane, Direction.DOWN, 72, slop = 24, safe = safe)
        assertNotNull(stroke(listOf(0, 1300, 1080, 1340)))
        assertNull(stroke(listOf(0, 1160, 1080, 1200)))
        assertNull(stroke(listOf(0, 2208, 1080, 2248)))
        assertNull(stroke(listOf(0, 1300, 1080, 1300)))
    }

    @Test fun directionCueStaysInsideShortListAndRejectsEmptyBounds() {
        for (direction in listOf(Direction.UP, Direction.DOWN)) {
            val cue = checkNotNull(ScrollMotion.action(listOf(0, 100, 300, 180), direction, 100, 8))
            assertTrue("$cue", cue.y1 in 100 until 180 && cue.y2 in 100 until 180)
            assertEquals(direction == Direction.DOWN, cue.y1 > cue.y2)
            assertNull(ScrollMotion.action(listOf(0, 100, 300, 100), direction, 100, 8))
            assertNull(ScrollMotion.action(listOf(0, 100, 0, 180), direction, 100, 8))
        }
    }

    @Test fun neverReinterpretAPlannedPinchAfterRotationOrUnfolding() {
        for (direction in ZoomDirection.entries) {
            fun pinch(size: Pair<Int, Int>) = ZoomGesture.plan(original, direction, size.first, size.second, 18)
            assertNotNull(pinch(portrait))
            assertNull(pinch(landscape))
            assertNull(pinch(expanded))
        }
    }

    @Test fun neverMeasurePlacementAcrossAChangeInFrameDimensions() {
        assertTrue(PreciseScroll.samePage(original, frame(portrait, 2)))
        // An intermediate control read has no frame. The gesture checks the live display dimensions separately.
        assertTrue(PreciseScroll.samePage(original, original.copy(frame = null)))
        for (size in listOf(landscape, expanded))
            assertFalse(PreciseScroll.samePage(original, frame(size, 2)))
    }
}
