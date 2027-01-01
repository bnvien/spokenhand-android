package dev.airhand.phone

import java.net.URI
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class AnswerLayoutTest {
    private val answer = AnswerCard("A long answer.", emptyList())
    private val shown = LiveView().on(LiveEvent.Result("Summary", detail = answer), 0)

    @Test fun coverAndUnfoldedLeaveHalfThePageAndCenterTheCard() {
        // Free rectangles after system bars and the overlay margin on the two lab displays.
        for ((area, density, expectedWidth) in listOf(
            Triple(Box(21, 95, 883, 2231), 420 / 160f, 862),
            Triple(Box(24, 108, 2232, 2384), 480 / 160f, 1800)
        )) {
            val inset = (AnswerLayout.INSET_DP * density).roundToInt()
            val width = AnswerLayout.width(area.width, density)
            val height = AnswerLayout.viewport(area.height, inset) + 2 * inset
            val spot = LivePlacement.pill(width, height, .5f, 0f, area, emptyList(), 0)
            assertEquals(expectedWidth, spot.width)
            assertEquals(area.centerX, spot.centerX)
            assertEquals(area.height / 2, spot.height)
            assertTrue(spot in area)
        }
    }

    @Test fun theSameCaptionSpaceIsReservedFromOpeningThroughExpiry() {
        val short = shown.on(LiveEvent.Said("One", model = true), 100)
        val long = short.on(LiveEvent.Said("One two three. ".repeat(14), model = true), 200)
        val expired = long.tick(long.until)
        assertTrue(expired.caption.isEmpty())
        for (view in listOf(shown, short, long, expired)) {
            assertSame(answer, view.detail)
            assertEquals(3, AnswerLayout.captionRows(view, true, false, 1f))
            assertEquals(4, AnswerLayout.captionRows(view, true, false, 1.5f))
            assertEquals(0, AnswerLayout.captionRows(view, true, true, 1f))
            assertEquals(0, AnswerLayout.captionRows(view.dismissCard(), true, false, 1f))
        }
    }

    @Test fun theSmallCloseDiscHasAFullTouchTargetAndSpokenLabel() {
        assertEquals("Close answer", AnswerLayout.CLOSE)
        assertEquals(28, AnswerLayout.DISC_DP)
        assertTrue(AnswerLayout.TARGET_DP >= 48)
    }

    @Test fun onlyTheConsultedFooterIsDimmedEvenWhenTheAnswerContainsItsTitle() {
        val title = "Also opened, without inline citations"
        val page = URI("https://example.org/article")
        val other = URI("https://example.org/extra")
        val card = AnswerCard("Opening\n\n$title\n\n[Article]($page)", listOf(page, other), listOf(other, page))
        val display = card.display()
        val start = AnswerLayout.footerStart(display, card.consulted.size)
        assertEquals(display.body.lastIndexOf(title), start)
        assertTrue(display.body.indexOf("Sources") in 0 until start!!)
        assertNull(AnswerLayout.footerStart(answer.display(), 0))
        assertNull(AnswerLayout.footerStart(AnswerCard("Body", listOf(page)).display(), 0))
    }
}
