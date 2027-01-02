package dev.airhand.phone

import android.app.NotificationManager.*
import org.junit.Assert.*
import org.junit.Test

/** Which volume the voice follows over earbuds depends on whether Do Not Disturb lets the sound of apps through. */
class DoNotDisturbTest {
    @Test fun aSoundThatIsNoCallsCountsOnlyWhereAndroidLetsItThrough() {
        assertFalse(VoiceRoute.silenced(INTERRUPTION_FILTER_PRIORITY) { true })
        assertTrue(VoiceRoute.silenced(INTERRUPTION_FILTER_PRIORITY) { false })
        assertTrue("Not known", VoiceRoute.silenced(INTERRUPTION_FILTER_PRIORITY) { throw SecurityException() })
        assertTrue("Total silence", VoiceRoute.silenced(INTERRUPTION_FILTER_NONE) { true })
        for (mode in listOf(INTERRUPTION_FILTER_ALL, INTERRUPTION_FILTER_UNKNOWN, INTERRUPTION_FILTER_ALARMS)) assertFalse("$mode", VoiceRoute.silenced(mode) { false })
    }
}
