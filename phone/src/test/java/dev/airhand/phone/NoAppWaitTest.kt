package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** How long a look waits while Android reports no app window ([PhoneHands.noAppUntil]). */
class NoAppWaitTest {
    @Test fun aWindowBeingReplacedRightAfterAnActionIsWaitedOut() {
        // Even two short looks can miss a replacement window. Allow three seconds from the action.
        val act = 10_000L
        val firstLook = act + 270
        val until = PhoneHands.noAppUntil(firstLook + TaskFrames.WAIT_LIMIT, act)
        assertEquals(act + PhoneHands.NO_APP_AFTER_ACT, until)
        val secondLook = until
        val total = PhoneHands.noAppUntil(secondLook + TaskFrames.WAIT_LIMIT, act) - act
        assertTrue("both looks now span $total ms, more than the 1.6 s seen on the phone", total >= 3_000)
    }

    @Test fun aLookLongAfterAnyActionKeepsItsOwnLimit() {
        val act = 10_000L
        val late = act + 5_000
        assertEquals(late + TaskFrames.WAIT_LIMIT, PhoneHands.noAppUntil(late + TaskFrames.WAIT_LIMIT, act))
        // Before any action (the run's first look) nothing changes either.
        assertEquals(1_750L, PhoneHands.noAppUntil(1_750L, 0L))
    }

    @Test fun theWaitIsBounded() {
        // However the clock stands, a screen with no app window ends the wait 3 s after the action at the latest.
        val act = 10_000L
        for (start in listOf(act, act + 100, act + 2_000, act + 2_900))
            assertTrue(PhoneHands.noAppUntil(start + TaskFrames.WAIT_LIMIT, act) <= act + PhoneHands.NO_APP_AFTER_ACT + TaskFrames.WAIT_LIMIT)
    }
}
