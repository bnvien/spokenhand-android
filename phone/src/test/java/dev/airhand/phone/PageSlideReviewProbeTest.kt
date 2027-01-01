package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A page that slides into place, with frames as the lab logged them. */
class PageSlideReviewProbeTest {
    private val rest = listOf(0, 0, 2208, 1840)
    private fun frame(window: List<Int>, root: List<Int> = window) =
        RawWindow("app", "com.android.settings", "", RawNode("FrameLayout", bounds = root), bounds = window)

    // About held its entering frame [184..2392] from 434 to 840 ms with the last window event at ~403 ms: about
    // 440 ms of identical reads. Had it held 200 ms longer, the layout escape (window quiet for SCALED_QUIET) would
    // accept a page reaching past the screen as settled.
    @Test fun probeAHeldSlideFrameIsNeverARestingPage() {
        val slide = PhoneHands.PageSlide(rest, rest)
        val entering = listOf(184, 0, 2392, 1840)
        assertFalse(slide.ready(frame(entering), 100, false))
        assertFalse(slide.ready(frame(entering), 450, true))
        assertFalse(slide.ready(frame(entering), 610, true))
    }

    // Back to the Messages list: the window sat entirely off screen at [-2317..-109] for ~350 ms (logafter
    // backsms0). The same escape accepts it once window events are quiet for 600 ms.
    @Test fun probeAnOffScreenWindowIsNeverSettled() {
        val slide = PhoneHands.PageSlide(rest, rest)
        val gone = listOf(-2317, 0, -109, 1840)
        assertFalse(slide.ready(frame(gone, listOf(-2317, 0, -110, 1840)), 50, false))
        assertFalse(slide.ready(frame(gone, listOf(-2317, 0, -110, 1840)), 610, true))
    }

    // Messages to a thread: root and window never moved in any run, so the rule adds no wait there.
    @Test fun messagesThreadIsNotHeldByTheSlideRule() {
        val slide = PhoneHands.PageSlide(rest, rest)
        assertTrue(slide.ready(frame(rest), 0, false))
        assertTrue(slide.ready(frame(rest), 0, false))
    }
}
