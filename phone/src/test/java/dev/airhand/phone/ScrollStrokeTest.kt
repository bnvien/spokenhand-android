package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A scroll's drag is never short enough to be a tap, and avoids starting on a tappable row when there is room. */
class ScrollStrokeTest {
    private val page = listOf(0, 0, 1080, 2400)
    private val slop = 24
    private val minimum = 3 * slop
    private fun length(s: List<Int>) = maxOf(kotlin.math.abs(s[2] - s[0]), kotlin.math.abs(s[3] - s[1]))

    @Test fun everyDragIsWellAboveTheTouchSlopAndStaysOnItsAxis() {
        val areas = listOf(listOf(0, 1000, 1080, 1040), listOf(0, 400, 1080, 2200), listOf(500, 0, 530, 2400), listOf(10, 10, 20, 20))
        for (area in areas) for (d in Direction.entries) {
            val s = Scrolling.stroke(area, page, d, minimum) ?: continue
            assertTrue("$area $d $s", length(s) >= minimum)
            if (d == Direction.UP || d == Direction.DOWN) assertEquals(s[0], s[2]) else assertEquals(s[1], s[3])
            // The finger moves against the content: down means the finger goes up.
            when (d) {
                Direction.DOWN -> assertTrue(s[3] < s[1]); Direction.UP -> assertTrue(s[3] > s[1])
                Direction.RIGHT -> assertTrue(s[2] < s[0]); Direction.LEFT -> assertTrue(s[2] > s[0])
            }
            // The other axis stays inside the target.
            if (d == Direction.UP || d == Direction.DOWN) assertTrue(s[0] in area[0] until area[2]) else assertTrue(s[1] in area[1] until area[3])
        }
    }

    @Test fun aThinTargetUsesThePageSpanAndATinyPageRefuses() {
        val strip = listOf(0, 1000, 1080, 1040)
        val s = Scrolling.stroke(strip, page, Direction.DOWN, minimum)!!
        assertTrue(length(s) >= minimum)
        assertTrue(s[1] !in 1000..1040 || s[3] !in 1000..1040)
        assertNull(Scrolling.stroke(strip, listOf(0, 1000, 1080, 1040), Direction.DOWN, minimum))
        assertNull(Scrolling.stroke(listOf(0, 0, 1080, 2400), page, Direction.DOWN, 2400))
    }

    @Test fun theStartAvoidsATappableRowWhenTheTargetHasAMargin() {
        val list = listOf(0, 400, 1080, 2200)
        // Rows fill the middle of the width; the edges are empty margin (an avatar gutter or padding).
        val rows = (0..8).map { listOf(120, 400 + it * 200, 960, 600 + it * 200) }
        val s = Scrolling.stroke(list, page, Direction.DOWN, minimum, rows)!!
        assertTrue("$s", rows.none { s[0] >= it[0] && s[0] < it[2] && s[1] >= it[1] && s[1] < it[3] })
        // No margin anywhere: still a long drag, from the centre.
        val full = (0..8).map { listOf(0, 400 + it * 200, 1080, 600 + it * 200) }
        val t = Scrolling.stroke(list, page, Direction.DOWN, minimum, full)!!
        assertEquals(540, t[0])
        assertTrue(length(t) >= minimum)
    }
}
