package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Isolate the host's task marker from Live's asynchronous active flag. */
class LiveVoiceTurnClaimTest {
    private var active = false
    private var marker: Long? = null
    private var assigned: Long? = 7L
    private val events = mutableListOf<String>()
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private fun claim() {
        marker = assigned
        active = true
        events += "claimed"
    }
    private val turns = LiveVoiceTurns(
        later = { delay, action -> timers += delay to action },
        heard = { _, _ -> }, said = { _, _ -> },
        request = { _, _ -> claim() }, quick = { claim() }, adopt = { events += "adopt" },
        cancel = { events += "stop" }, clarify = { fail("unexpected clarification") },
        activeTask = { active }, phoneTurn = { marker },
        ownerWords = { events += "owner" }, newSpeech = { events += "interrupt" }
    )

    private fun words(text: String, start: Int = 2210, end: Int = 2500) =
        turns.words(LiveVoiceWire.Words(true, text, start, end), active)

    private fun match() {
        words("Find the library hours", 1900, 2200)
        turns.created(LiveVoiceWire.Delegate("one", 2500))
        timers.single { it.first == 250L }.second()
        assertEquals(listOf("owner", "interrupt", "claimed"), events)
        events.clear()
    }

    @Test fun onlyAnAcceptedBrakeAdvancesTheOwnerMarkerAndInterruptsOnce() {
        match()
        words("")
        words("Stop", 2000, 2200)
        assertTrue(events.isEmpty())
        words("Stop")
        words("Stop")
        assertEquals(listOf("owner", "interrupt", "stop"), events)
    }

    @Test fun aReplacementCannotInheritTheClaimEvenWhileLiveStillReportsActive() {
        match()
        marker = 8L
        words("Stop")
        marker = 7L
        words("Stop")
        assertTrue(events.isEmpty())
    }

    @Test fun aMissingClaimCannotBeFilledByALaterTask() {
        assigned = null
        match()
        marker = 7L
        words("Stop")
        assertTrue(events.isEmpty())
    }

    @Test fun aFinishedTaskLosesItsMarkerBeforeTheCallbackArrives() {
        match()
        marker = null
        words("Stop")
        assertTrue(events.isEmpty())
    }

    @Test fun anInactiveTaskCannotBeStoppedEvenWithAMatchingMarker() {
        match()
        active = false
        words("Stop")
        assertTrue(events.isEmpty())
    }

    @Test fun delayedAdoptionKeepsTheMarkerFromShortcutExecution() {
        words("Scroll down", 1900, 2200)
        timers.single { it.first == 300L }.second()
        assertEquals(7L, marker)
        events.clear()
        marker = 8L
        turns.created(LiveVoiceWire.Delegate("shortcut", 2500))
        words("Stop")
        assertEquals(listOf("adopt"), events)
    }
}
