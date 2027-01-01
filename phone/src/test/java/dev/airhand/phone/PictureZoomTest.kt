package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureZoomTest {
    private fun zoom() = PictureZoom(1000, 500).apply { screen(2000, 2000) }
    private fun PictureZoom.at() = listOf(scale, x + 0f, y + 0f)

    @Test fun allOfItIsInViewAtFirstAndOnANewScreen() {
        val z = zoom()
        assertEquals(2f, z.fit, 0f)
        z.by(3f, 100f, 0f)
        z.screen(1000, 2000)
        assertEquals(1f, z.fit, 0f)
        assertEquals(listOf(1f, 0f, 0f), z.at())
    }

    @Test fun whatLiesUnderTheFingersStaysThere() {
        val z = zoom()
        z.by(4f, 300f, 0f)
        // The place that was 300 from the middle: 300 from the picture's middle before, 1200 now.
        assertEquals(300f, z.x + 300f * 4, .01f)
    }

    @Test fun itGoesNoFurtherThanItsEdgesAndBackToAllOfIt() {
        val z = zoom()
        z.move(500f, 500f)
        assertEquals("nothing to move while all is in view", listOf(1f, 0f, 0f), z.at())
        z.by(2f, 0f, 0f)
        z.move(9_000f, 9_000f)
        // 4000 by 2000 on a screen of 2000 by 2000.
        assertEquals(listOf(2f, 1000f, 0f), z.at())
        z.by(100f, 0f, 0f)
        assertEquals(PictureZoom.MOST, z.scale, 0f)
        z.by(.001f, 700f, 700f)
        assertEquals(listOf(1f, 0f, 0f), z.at())
    }

    @Test fun twoTapsGoCloserAndBack() {
        val z = zoom()
        z.twice(200f, 100f)
        assertEquals(PictureZoom.TWICE, z.scale, 0f)
        assertTrue(z.x < 0)
        z.twice(0f, 0f)
        assertEquals(listOf(1f, 0f, 0f), z.at())
    }
}
