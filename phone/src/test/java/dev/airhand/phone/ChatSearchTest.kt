package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import dev.airhand.phone.SearchWay.Part

/** When Search comes, and its way into the field and back, without a device. */
class ChatSearchTest {
    @Test fun searchComesAfterThreeScreensAndLeavesOnTheWayBack() {
        assertFalse("at the newest message", SearchWay.far(false, 0, 800))
        assertFalse("the arrow alone", SearchWay.far(false, 2_399, 800))
        assertTrue(SearchWay.far(false, 2_401, 800))
        assertTrue("a finger that trembles there does not make it flicker", SearchWay.far(true, 2_390, 800))
        assertFalse("on the way back", SearchWay.far(true, 2_199, 800))
        assertFalse("a short chat never has it", (0..2_400).any { SearchWay.far(false, it, 800) })
        assertFalse("before the page has a size", SearchWay.far(false, 10, 0))
    }

    @Test fun searchAndTheArrowStandTogetherInTheMiddleAndNeverTouch() {
        var before = 0f
        for (step in 0..100) {
            val at = SearchWay.beside(500f, 240f, 110f, 20f, step / 100f)
            val arrow = 500f + at.aside
            assertEquals("the gap grows with it", 20f * step / 100, arrow - 55 - (at.left + at.width), .01f)
            assertEquals("in the middle", 500f, (at.left + arrow + 55) / 2, .01f)
            assertTrue("the arrow glides", at.aside >= before && at.aside - before < 2f)
            before = at.aside
        }
        assertEquals("alone it stands in the middle", 0f, SearchWay.beside(500f, 240f, 110f, 20f, 0f).aside, 0f)
    }

    private fun values(walk: SearchWay.Walk) = Part.entries.map { walk[it] }

    @Test fun everyPartArrivesInAboutThreeTenthsOfASecond() {
        val walk = SearchWay.Walk()
        assertEquals(Part.entries.map { it.shut }, values(walk))
        walk.turn(true)
        walk.at(SearchWay.end(true).toFloat())
        assertEquals(Part.entries.map { it.open }, values(walk))
        walk.turn(false)
        walk.at(SearchWay.end(false).toFloat())
        assertEquals(Part.entries.map { it.shut }, values(walk))
        assertTrue(SearchWay.end(true) in 250..400 && SearchWay.end(false) in 250..400 && SearchWay.UP.end <= 400)
    }

    @Test fun aTurnAnywhereOnTheWayDoesNotJump() {
        for (stop in 0..380 step 20) for (open in listOf(true, false)) {
            val walk = SearchWay.Walk()
            walk.turn(true)
            walk.at(1_000f)
            if (open) { walk.turn(false); walk.at(1_000f) }
            walk.turn(open)
            walk.at(stop.toFloat())
            val there = values(walk)
            walk.turn(!open)
            walk.at(0f)
            assertEquals("turned after $stop", there, values(walk))
            walk.at(1_000f)
            assertEquals(Part.entries.map { if (open) it.shut else it.open }, values(walk))
        }
    }

    @Test fun theFieldIsNeverApartFromTheKeyboardAndNeverUnderIt() {
        // From beside the arrow to just above the keyboard and back, in pixels from the bottom: the field's lower edge and the keyboard's upper one.
        val button = 260f
        for (full in listOf(700, 900)) for ((from, to) in listOf(0 to full, full to 0)) {
            var last: Float? = null
            for (now in if (from < to) from..to else from downTo to) {
                val part = SearchWay.along(from, to, now)
                val low = if (to > 0) SearchWay.mix(button, full + 20f, part) else SearchWay.mix(full + 20f, button, part)
                assertTrue("over the keyboard at $now", low - now >= 20f - .01f)
                last?.let { assertTrue("one way only", if (to > 0) low >= it else low <= it) }
                last = low
            }
        }
        assertEquals("a keyboard that does not move", 1f, SearchWay.along(700, 700, 700), 0f)
        assertEquals(1f, SearchWay.along(0, 700, 900), 0f)
    }

    @Test fun theCurveIsTheOneOfTheSketch() {
        assertEquals(0f, SearchWay.calm(0f), 0f)
        assertEquals(1f, SearchWay.calm(1f), 0f)
        // cubic-bezier(.3, 0, .1, 1) at its own half: x = .275, y = .5.
        assertEquals(.5f, SearchWay.calm(.275f), .001f)
        for (n in 1..100) assertTrue(SearchWay.calm(n / 100f) >= SearchWay.calm((n - 1) / 100f))
    }

    @Test fun aFoundMessageStandsInTheMiddle() {
        val view = 200..1_800
        assertEquals("its middle at 1000", 4_050, SearchWay.scroll(5_000, 100, view, 9_000))
        assertEquals("a long one begins at the top", 4_800, SearchWay.scroll(5_000, 3_000, view, 9_000))
        assertEquals("the oldest", 0, SearchWay.scroll(300, 100, view, 9_000))
        assertEquals("the newest", 9_000, SearchWay.scroll(10_500, 100, view, 9_000))
        assertEquals(0, SearchWay.scroll(300, 100, view, 0))
    }

    @Test fun aFoundMessageGlowsOnce() {
        assertEquals(0f, FoundGlow.bright(0f), 0f)
        assertEquals(1f, FoundGlow.bright(.2f), .001f)
        assertEquals(0f, FoundGlow.bright(1f), 0f)
        for (n in 21..100) assertTrue(FoundGlow.bright(n / 100f) <= FoundGlow.bright((n - 1) / 100f))
    }
}
