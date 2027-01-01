package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class PageSlideTest {
    // Signed-out Lab2. Settings > About clipped its list to [83,40,1000,954]
    // while the actual accessibility root reached past the right edge.
    private val rest = listOf(0, 0, 2208, 1840)
    private val entering = listOf(184, 0, 2392, 1840)
    private val returning = listOf(-239, 0, 1968, 1840)

    private fun frame(window: List<Int>, root: List<Int> = window) =
        RawWindow("app", "com.android.settings", "", RawNode("FrameLayout", bounds = root), bounds = window)

    @Test fun aboutDoesNotSettleOnRepeatedOffsetFramesOrTheFirstRestingRead() {
        val slide = PhoneHands.PageSlide(rest, rest)
        assertFalse(slide.ready(frame(entering), 493 - 442L, false))
        assertFalse(slide.ready(frame(entering), 563 - 442L, true))
        assertFalse(slide.ready(frame(entering, rest), 835 - 393L, true))
        assertFalse(slide.ready(frame(rest), 910 - 856L, false))
        assertTrue(slide.ready(frame(rest), 978 - 856L, true))
    }

    @Test fun backWaitsEvenWhenEventsWentQuiet() {
        val slide = PhoneHands.PageSlide(rest, rest)
        assertFalse(slide.ready(frame(returning), 268 - 121L, false))
        assertFalse(slide.ready(frame(returning), 414 - 121L, true))
        assertFalse(slide.ready(frame(returning), 449 - 121L, true))
        assertFalse(slide.ready(frame(rest), 588 - 552L, true))
        assertTrue(slide.ready(frame(rest), 713 - 552L, true))
    }

    @Test fun aPausedZoomIsNotARestingPageButANewWindowSizeCanSettle() {
        val slide = PhoneHands.PageSlide(rest, rest)
        val small = listOf(43, 36, 2165, 1804)
        assertFalse(slide.ready(frame(small), 300, true))
        assertFalse(slide.ready(frame(small), 510, true))
        assertTrue(slide.ready(frame(small), 610, true))
    }

    @Test fun noExtraReadsForStationaryTabsKeyboardOrPopups() {
        for (box in listOf(rest, listOf(0, 0, 2208, 1040), listOf(440, 310, 1800, 1510)))
            assertTrue(PhoneHands.PageSlide(rest, rest).ready(frame(box), 20, false))
    }
}
