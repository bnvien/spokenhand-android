package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/**
 * After a launch the opening animation can pause on a frame that two reads agree on, then grow to full size
 * without another event. Times, window bounds and positions are from apps opening on the lab emulator.
 */
class LaunchSettleTest {
    private fun page(search: List<Int>, row: List<Int>) = ScreenView("com.android.settings", "Settings", listOf(
        ScreenItem(1, "field", "Search settings", tappable = true, area = search),
        ScreenItem(2, "row", "Network & internet", tappable = true, area = row)))
    private val paused = page(listOf(28, 75, 971, 175), listOf(9, 319, 990, 422))
    private val final = page(listOf(19, 51, 980, 154), listOf(0, 301, 1000, 405))
    private val launcher = listOf(0, 0, 2208, 1840)
    private val scaling = listOf(43, 36, 2165, 1804)

    private class Read(val at: Long, val view: ScreenView, val window: List<Int>)

    /** Replays timed reads on a fake clock; the time and view the settle ends on, or null at the end. */
    private fun settle(reads: List<Read>, events: List<Long>, launched: Boolean): Pair<Long, ScreenView>? {
        var previous: ScreenView? = null
        for (read in reads) {
            val lastEvent = events.filter { it <= read.at }.maxOrNull() ?: 0L
            val still = previous != null && ScreenReader.signature(previous) == ScreenReader.signature(read.view)
            if (PhoneHands.settledAt(read.at, lastEvent, moving = true, launched = launched, still = still, view = read.view,
                    window = read.window, before = launcher)) return read.at to read.view
            previous = read.view
        }
        return null
    }

    // Lab Mail: the scaled frame holds from 242 to 521 ms with the last event at 237, then grows with no event.
    private val events = listOf(85L, 191L, 195L, 201L, 236L, 237L)
    private val opening = listOf(Read(300, paused, scaling), Read(410, paused, scaling), Read(520, paused, scaling),
        Read(630, final, launcher), Read(740, final, launcher), Read(850, final, launcher))

    @Test fun aPausedOpeningFrameDoesNotEndTheSettleAfterALaunch() {
        // Events have been quiet for 283 ms at 520, so a quiet rule of 250 ms alone would end here too early.
        assertEquals(740L to final, settle(opening, events, launched = true))
    }

    @Test fun withoutTheLaunchRuleTheSameFramesEndTooEarly() {
        // The rule still used between steps in one app.
        assertEquals(410L to paused, settle(opening, events, launched = false))
    }

    @Test fun aStillFullSizeWindowPassesWithNoAddedWait() {
        val reads = listOf(Read(233, final, launcher), Read(343, final, launcher), Read(453, final, launcher))
        assertEquals(343L to final, settle(reads, listOf(120L, 216L), launched = true))
    }

    @Test fun anAppThatOpensInASmallerWindowPassesOnceEventsAreQuietLonger() {
        val small = listOf(400, 300, 1800, 1500)
        val reads = (0..8).map { Read(300L + 110 * it, final, small) }
        val (at, _) = checkNotNull(settle(reads, listOf(237L), launched = true))
        assertEquals(850L, at)
        assertTrue(at - 237 >= 600)
    }

    @Test fun aWindowIsOpeningUntilItHasTheBoundsOfTheOneItCovers() {
        assertTrue(PhoneHands.opening(scaling, launcher))
        // Messages slides up while it scales, so its window can reach past the screen's bottom edge.
        assertTrue(PhoneHands.opening(listOf(0, 27, 2207, 1866), launcher))
        assertTrue(PhoneHands.opening(listOf(9, 42, 2199, 1868), launcher))
        assertFalse(PhoneHands.opening(launcher, launcher))
        assertFalse(PhoneHands.opening(null, launcher))
        assertFalse(PhoneHands.opening(scaling, null))
    }

    @Test fun aSlidingFrameAtTheBottomEdgeDoesNotPass() {
        // Messages: the frame read at 373 and 446 ms is still sliding; the window reaches full size at 583.
        val sliding = listOf(0, 27, 2207, 1866)
        val reads = listOf(Read(373, paused, sliding), Read(483, paused, sliding), Read(593, final, launcher), Read(703, final, launcher))
        assertEquals(703L to final, settle(reads, listOf(357L, 471L), launched = true))
    }

    @Test fun aStartingWindowStillNeverPasses() {
        val splash = ScreenView("com.android.settings", "Settings", listOf(ScreenItem(1, "text", "Settings")))
        assertNull(settle(listOf(Read(1700, splash, launcher), Read(1810, splash, launcher)), events, launched = true))
    }
}
