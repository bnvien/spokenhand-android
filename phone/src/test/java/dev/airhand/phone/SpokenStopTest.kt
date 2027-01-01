package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** While a final action's warning or Stop window is open, a sentence with "stop" or "cancel" in
 *  it stops the action. Not a negated one, and not the warning's own words. Invented names only. */
class SpokenStopTest {
    private val plain = "Sending to Ana Cole. On my way."
    private val withStop = "Sending to Ana Cole. I'll stop by at six."

    @Test fun ordinaryWaysOfSayingStopAllStop() {
        for (text in listOf("Stop", "cancel.", "No, stop", "Wait, stop", "Please stop", "Airhand stop", "Oh no, cancel",
                "Stop it", "Cancel that", "stop stop", "no no no stop", "Don't send it, stop", "Don't do that. Cancel!",
                "No, cancel it please", "Hey stop that message"))
            for (warning in listOf(plain, withStop, "")) assertTrue("$text / $warning", SpokenStop.heard(text, warning))
    }

    @Test fun negatedStopsAndOtherWordsDoNot() {
        for (text in listOf("Don't stop", "Don\u2019t stop", "do not cancel", "please don't cancel it", "never stop",
                "I'm not going to stop", "don't ever cancel", "you don't have to stop", "", "Wait", "No", "stopped",
                "the cancellation", "unstoppable", "go ahead"))
            assertFalse(text, SpokenStop.heard(text, plain))
        // A second, plain stop after a negated one counts.
        assertTrue(SpokenStop.heard("Don't stop. No, stop!", plain))
    }

    @Test fun theWarningsOwnWordsAreNotAStopAndTheOwnersOnTopOfThemAre() {
        for (echo in listOf("Sending to Ana Cole I'll stop", "sending to Anna Cole I'll stop by",
                "Sending to Ana Cole I'll stop by at six", "I'll stop by at six", "I'll stop by", "stop by at six"))
            assertFalse(echo, SpokenStop.heard(echo, withStop))
        for (owner in listOf("Sending to Ana Cole stop", "Sending to Ana Cole I'll stop by stop", "I'll stop by at six no stop",
                "Sending to Ana Cole I'll stop by at six cancel", "stop", "please stop", "sending to stop Ana Cole"))
            assertTrue(owner, SpokenStop.heard(owner, withStop))
        // The name or the item holds the word.
        val item = "Deleting Stop signs list."
        assertFalse(SpokenStop.heard("Deleting stop", item))
        assertFalse(SpokenStop.heard("Deleting stop signs list", item))
        assertTrue(SpokenStop.heard("Deleting stop signs list stop", item))
        assertTrue(SpokenStop.heard("No stop", item))
        // The message is the very sentence the owner would say: that cannot be told apart, so it stops.
        assertTrue(SpokenStop.heard("Please stop", "Sending to Ana Cole. Please stop."))
        assertFalse(SpokenStop.heard("Sending to Ana Cole please stop", "Sending to Ana Cole. Please stop."))
    }

    @Test fun onlyAnOpenWindowHearsSentencesAndAStoppedOneOnlyThoseThatEndThere() {
        val window = ReadbackWindow()
        assertFalse(window.hearsStop("No, stop"))
        val ticket = checkNotNull(window.begin()).also { it.said = withStop }
        assertTrue(window.hearsStop("No, stop"))
        assertFalse(window.hearsStop("I'll stop by at six"))
        window.recognized(ticket, "test")
        assertTrue(window.hearsStop("No, stop"))
        assertFalse(window.hearsStop("No, stop, send it to Ben instead"))
        val feedback = checkNotNull(window.feedback(ticket))
        assertTrue(window.hearsStop("Oh no, cancel"))
        assertFalse(window.hearsStop("Cancel that and send it to Ben"))
        window.end(feedback)
        assertFalse(window.hearsStop("No, stop"))
    }

    @Test fun afterAReplaySpeechIsPlacedAtThePresentAgain() {
        var now = 10_000L
        val heard = HeardClock { now }
        val ticket = ReadbackWindow.Ticket().also { it.stopWindow = 12_000L..13_500L }
        assertEquals("no replay", 10_000L, heard.at)
        heard.replaying(9_000)
        now = 12_400
        ticket.speech(true, heard.at)
        assertFalse("said before the window", ticket.speechPending)
        heard.live()
        now = 13_400
        ticket.speech(true, heard.at)
        assertTrue(ticket.speechPending)
    }

    // GPT Live's own transcript, in fragments as it arrives.
    private var open = false
    private var stops = 0
    private val requests = mutableListOf<String>()
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private val turns = LiveVoiceTurns(later = { ms, f -> timers += ms to f }, heard = { _, _ -> }, said = { _, _ -> },
        request = { _, words -> requests += words }, cancel = { stops++ }, clarify = { fail("clarify") },
        activeTask = { true }, phoneTurn = { 1L },
        stopWindow = { if (open) { words -> SpokenStop.heard(words, withStop) } else null })

    private fun say(vararg parts: String, from: Int = 0) = parts.forEachIndexed { i, p ->
        turns.words(LiveVoiceWire.Words(true, p, from + i * 100 + 1, from + i * 100 + 100), true) }

    @Test fun liveTranscriptStopsInTheWindowOnceAndIsNoRequest() {
        open = true
        say("No", ",", " stop")
        assertEquals(1, stops)
        open = false
        say(".", from = 300)
        assertEquals(1, stops)
        turns.created(LiveVoiceWire.Delegate("a", 450))
        timers.filter { it.first == 250L }.forEach { it.second() }
        assertEquals(emptyList<String>(), requests)
    }

    @Test fun liveTranscriptOutsideTheWindowIsUnchanged() {
        say("No", ",", " stop")
        assertEquals(0, stops)
        // The request's own "stop" was said before the window opened.
        open = true
        say(" by the shop", from = 300)
        assertEquals(0, stops)
        say(" no", " stop", from = 500)
        assertEquals(1, stops)
    }
}
