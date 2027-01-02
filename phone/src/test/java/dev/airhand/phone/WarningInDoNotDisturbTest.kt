package dev.airhand.phone

import android.app.NotificationManager.*
import org.junit.Assert.*
import org.junit.Test

/** The warning in the phone's own voice while Do Not Disturb is on. */
class WarningInDoNotDisturbTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private val modes = listOf(INTERRUPTION_FILTER_ALL, INTERRUPTION_FILTER_PRIORITY, INTERRUPTION_FILTER_ALARMS, INTERRUPTION_FILTER_NONE, INTERRUPTION_FILTER_UNKNOWN)

    @Test fun inACallItIsHeardInEveryMode() {
        for (mode in modes) assertFalse("$mode", AndroidReadback.silenced(mode, call = true) { false })
    }

    @Test fun outsideOneItCountsOnlyWhereAndroidLetsTheSoundThrough() {
        assertFalse(AndroidReadback.silenced(INTERRUPTION_FILTER_PRIORITY, call = false) { true })
        assertTrue(AndroidReadback.silenced(INTERRUPTION_FILTER_PRIORITY, call = false) { false })
        assertTrue("Not known", AndroidReadback.silenced(INTERRUPTION_FILTER_PRIORITY, call = false) { throw SecurityException() })
        assertTrue("Total silence", AndroidReadback.silenced(INTERRUPTION_FILTER_NONE, call = false) { true })
        for (mode in listOf(INTERRUPTION_FILTER_ALL, INTERRUPTION_FILTER_UNKNOWN, INTERRUPTION_FILTER_ALARMS)) assertFalse("$mode", AndroidReadback.silenced(mode, call = false) { false })
    }

    /** Whatever the mode: a warning that was not really played allows nothing. */
    @Test fun whatWasNotHeardStaysRefused() {
        assertEquals("interruption_filter", AndroidReadback.outputFailure(false, false, 5, false, AndroidReadback.silenced(INTERRUPTION_FILTER_NONE, false) { true }))
        assertEquals("mute", AndroidReadback.outputFailure(false, true, 5, false, false))
        assertEquals("volume", AndroidReadback.outputFailure(false, false, 0, false, false))
        assertFalse(AndroidReadback.drained(bytes = 200, written = 200, playedFrames = 99, route = 1))
        assertFalse(AndroidReadback.drained(bytes = 200, written = 200, playedFrames = 100, route = null))
        var acted = false
        var now = 0L
        val gate = SpokenFinal(ReadbackWindow(), { now }, { now += it }, { true }, { _, _, _ -> false })
        val done = gate.run("Calling Oak Pharmacy.", { true }) { acted = true; Done.Refused("") }
        assertTrue(done is Done.Refused && !acted)
    }
}
