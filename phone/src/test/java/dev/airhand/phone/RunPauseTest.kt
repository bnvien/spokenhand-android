package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class RunPauseTest {
    @Test fun aRunningTurnIsNotHeld() {
        assertFalse(RunPause().hold({ true }, { 0L }) { fail("must not wait") })
    }

    @Test fun workContinuesAfterOneAndAHalfQuietSecondsThenLooksAgain() {
        val pause = RunPause()
        var clock = 10_000L
        pause.touched(clock)
        var waits = 0
        val held = pause.hold({ true }, { clock }) { waits++; clock += it; if (waits == 5) pause.touched(clock) }
        assertTrue("The caller must look again", held)
        assertFalse(pause.paused)
        // The second touch at the fifth wait restarts the quiet period: 5 + 15 waits of 100 ms.
        assertEquals(20, waits)
    }

    /** Between two requests nobody holds: what listens ahead asks for the time alone, and the run still looks again. */
    @Test fun aTouchIsOverForTheListenerAfterTheQuietTime() {
        val pause = RunPause()
        assertFalse(pause.recent(5_000))
        pause.touched(10_000)
        assertTrue(pause.recent(11_499))
        assertFalse(pause.recent(11_500))
        assertTrue("The next look starts anew", pause.paused)
        pause.touched(11_600)
        assertTrue(pause.recent(11_700))
        pause.release()
        assertFalse(pause.recent(11_700))
    }

    @Test fun aTouchSinceTheRequestStaysKnownAlsoWhenTheRunWentOn() {
        val pause = RunPause()
        assertFalse(pause.since(5_000))
        pause.touched(10_000)
        pause.hold({ true }, { 20_000 })
        assertFalse(pause.paused)
        assertTrue(pause.since(9_000))
        assertFalse("New words came after it", pause.since(10_001))
    }

    @Test fun stopReleasesAPausedRunAtOnce() {
        val pause = RunPause()
        pause.touched(0)
        var active = true
        var waits = 0
        assertTrue(pause.hold({ active }, { 0L }) { waits++; active = false })
        assertEquals(1, waits)
        assertTrue("Nothing may act after Stop", pause.paused)
    }

    @Test fun onlyThePersonsOwnTouchPauses() {
        val pause = RunPause()
        pause.actingUntil = 1_000
        assertFalse(pause.ownersTouch("com.android.settings", "dev.airhand.phone", 900, true))
        assertTrue(pause.ownersTouch("com.android.settings", "dev.airhand.phone", 1_100, true))
        assertFalse(pause.ownersTouch("dev.airhand.phone", "dev.airhand.phone", 1_100, true))
        assertFalse(pause.ownersTouch("com.android.settings", "dev.airhand.phone", 1_100, false))
    }
}
