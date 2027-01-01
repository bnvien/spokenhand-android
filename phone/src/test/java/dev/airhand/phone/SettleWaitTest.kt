package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The re-reads after an action share one deadline with the wait through "no app window" ([PhoneHands.settleUntil]). */
class SettleWaitTest {
    private val act = 10_000L
    private val input = act + 300
    private val start = input + TaskFrames.AFTER_INPUT
    private val own = start + TaskFrames.WAIT_LIMIT

    @Test fun aClosingWindowIsWaitedForAfterTheInput() {
        assertEquals(input + PhoneHands.CLOSING, PhoneHands.settleUntil(own, start, input, act, launching = false, unchanged = true))
        assertEquals(own, PhoneHands.settleUntil(own, start, input, act, launching = false, unchanged = false))
    }

    @Test fun anOpeningAppIsWaitedForFromTheLookStart() {
        assertEquals(start + PhoneHands.SETTLE_LIMIT, PhoneHands.settleUntil(own, start, input, act, launching = true, unchanged = false))
    }

    @Test fun noWaitOutlastsTheNoAppWindowWaitOfTheSameAction() {
        // A late look after a slow action: every re-read still ends with the wait through "no app window".
        val lateInput = act + 1_000
        val lateStart = lateInput + TaskFrames.AFTER_INPUT
        val lateOwn = lateStart + TaskFrames.WAIT_LIMIT
        for (launching in listOf(false, true)) for (unchanged in listOf(false, true)) {
            val end = PhoneHands.settleUntil(lateOwn, lateStart, lateInput, act, launching, unchanged)
            assertTrue(end <= PhoneHands.noAppUntil(lateOwn, act))
            assertTrue(end >= lateOwn)
        }
        assertEquals(act + PhoneHands.NO_APP_AFTER_ACT, PhoneHands.settleUntil(lateOwn, lateStart, lateInput, act, launching = true, unchanged = false))
    }

    @Test fun aLookWithNoActionKeepsItsOwnLimit() {
        assertEquals(1_750L, PhoneHands.settleUntil(1_750L, 1_000L, 0L, 0L, launching = false, unchanged = true))
    }
}
