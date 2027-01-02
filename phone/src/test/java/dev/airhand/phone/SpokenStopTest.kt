package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Only the bare word is a stop. Every longer sentence is the voice model's to understand. */
class SpokenStopTest {
    @Test fun theBareWordStops() {
        for (text in listOf("Stop", "stop!", "cancel.", "SpokenHand, stop", "Stop, SpokenHand")) assertTrue(text, SpokenStop.alone(text) && LiveVoiceTurns.brake(text))
        for (text in listOf("", "No, stop", "Don't stop", "stop by the shop", "Cancel the order", "stopped", "stop cancel", "Wait", "No")) assertFalse(text, SpokenStop.alone(text))
    }

    // GPT Live's own transcript, in fragments as it arrives.
    private var stops = 0
    private val requests = mutableListOf<String>()
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private val turns = LiveVoiceTurns(later = { ms, f -> timers += ms to f }, heard = { _, _ -> }, said = { _, _ -> },
        request = { _, words -> requests += words }, cancel = { stops++ }, clarify = { fail("clarify") },
        activeTask = { true }, phoneTurn = { 1L })

    private fun say(vararg parts: String, from: Int = 0) = parts.forEachIndexed { i, p ->
        turns.words(LiveVoiceWire.Words(true, p, from + i * 100 + 1, from + i * 100 + 100), true) }
    private fun handedOver(offset: Int) {
        turns.created(LiveVoiceWire.Delegate("a", offset))
        timers.filter { it.first == 250L }.forEach { it.second() }
    }

    @Test fun theTranscriptStopsOnceAndIsNoRequest() {
        say("Stop")
        assertEquals(1, stops)
        say(".", from = 300)
        assertEquals(1, stops)
        handedOver(450)
        assertEquals(emptyList<String>(), requests)
    }

    @Test fun aSentenceWithTheWordInItIsHandedOver() {
        say("No", ",", " stop", " by the shop")
        assertEquals(0, stops)
        handedOver(450)
        assertEquals(listOf("No, stop by the shop"), requests)
    }
}
