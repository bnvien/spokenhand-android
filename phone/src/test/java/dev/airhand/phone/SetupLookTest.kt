package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Setup's colours. The pill's are in LiveLookTest. */
class SetupLookTest {
    private fun light(color: Int): Double {
        fun part(shift: Int): Double {
            val c = (color shr shift and 0xFF) / 255.0
            return if (c <= .04045) c / 12.92 else Math.pow((c + .055) / 1.055, 2.4)
        }
        return .2126 * part(16) + .7152 * part(8) + .0722 * part(0)
    }
    private fun contrast(a: Int, b: Int): Double {
        val (high, low) = listOf(light(a), light(b)).sortedDescending()
        return (high + .05) / (low + .05)
    }

    @Test fun theOneRedCanBeReadOnCardsAndPages() {
        assertEquals("the owner's choice", 0xFFFF5252.toInt(), ScreenTone.red(night = true))
        for (night in listOf(false, true)) for (below in listOf(ScreenTone.raised(night), ScreenTone.paper(night)))
            assertTrue("$night", contrast(ScreenTone.red(night), below) >= 4.5)
        assertTrue(contrast(ScreenTone.ON_BUBBLE, ScreenTone.BUBBLE) >= 4.5)
        // Its edge against the button it sits on is the ring in the page's colour.
        for (night in listOf(false, true)) assertTrue(contrast(ScreenTone.BUBBLE, ScreenTone.paper(night)) >= 3.0)
    }

    @Test fun aFieldEdgeShowsAgainstItsCardAndThePageInLightAndDark() {
        // Before: 1.4:1 on a light card and 1.8:1 on a dark one, so a key field looked like plain text.
        for (night in listOf(false, true)) {
            assertTrue(contrast(ScreenTone.line(night), ScreenTone.raised(night)) >= 3.0)
            assertTrue(contrast(ScreenTone.line(night), ScreenTone.paper(night)) >= 3.0)
        }
    }
}
