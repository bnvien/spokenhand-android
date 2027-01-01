package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class LiveVoiceCaptionsTest {
    private var time = 0L
    private var heard = 0L
    private var left = 0
    private var mute = false
    private var hidden = false
    private val events = mutableListOf<LiveEvent.Said>()
    private val jobs = mutableListOf<Pair<Long, () -> Unit>>()
    private val captions = LiveVoiceCaptions({ time }, { heard }, { left }, 24000,
        { ms, work -> jobs += time + ms to work }, { mute }, { hidden }, { events += it })

    private fun at(ms: Long) {
        while (true) {
            val job = jobs.minByOrNull { it.first }?.takeIf { it.first <= ms } ?: break
            time = job.first
            jobs.remove(job)
            job.second()
        }
        time = ms
    }

    @Test fun emphasisNeverFlashesInRollingWords() {
        mute = true
        captions.begin()
        for (text in listOf("Try", "Try *", "Try **", "Try **gree", "Try **green*")) captions.words(text, false)
        captions.words("Try **green**", false)
        captions.words("Try **green** or *", true)
        assertEquals(listOf("Try", "Try green", "Try green or *"), events.map { it.text })
    }

    @Test fun aFinalBeforeAudioSurvivesTheStartAndExpiresAfterDrain() {
        captions.begin()
        captions.words("Which one?", true)
        assertEquals("Which one?", events.single().text)
        at(300)
        left = 48000
        at(1800)
        assertEquals("Which one?", events.single().text)
        left = 0
        at(3300)
        assertEquals("Which one?", events.single().text)
        at(3400)
        assertEquals("", events.last().text)
    }

    /** Captions off: no spoken word shows, what is not spoken still does, and the switch works in the middle of a reply. */
    @Test fun withCaptionsOffOnlyWhatIsNotSpokenShows() {
        hidden = true
        captions.begin()
        captions.words("You have two orders.", true)
        at(4000)
        assertEquals(emptyList<String>(), events.map { it.text }.filter { it.isNotEmpty() })
        captions.banner("Saved")
        assertEquals("Saved", events.last().text)
        at(8000)
        assertEquals("", events.last().text)
        hidden = false
        captions.begin()
        left = 24000
        captions.words("One two three", true)
        heard = 12000
        at(8200)
        assertTrue(events.last().text.isNotEmpty())
        hidden = true
        at(8400)
        assertEquals("", events.last().text)
        hidden = false
        at(8600)
        assertTrue(events.last().text.isNotEmpty())
    }

    @Test fun lateFinalAfterDrainShowsTheEntireSentenceUnlessCut() {
        for (cut in listOf(false, true)) {
            captions.begin()
            left = 24000
            captions.words("A partial", false)
            heard += 24000
            at(time + 80)
            assertEquals("A partial", events.last().text)
            left = 0
            if (cut) captions.interrupt()
            captions.words("A partial answer with a caveat.", true)
            assertEquals(if (cut) "" else "A partial answer with a caveat.", events.last().text)
        }
    }

    @Test fun sharedPrefixAndOldTimersDoNotJoinRepliesOrClearTheNewOne() {
        captions.begin()
        captions.words("The response is red.", true)
        at(1400)
        captions.begin()
        captions.words("The response is green.", true)
        at(1600)
        assertEquals("The response is green.", events.last().text)
        at(2900)
        assertEquals("", events.last().text)
    }

    @Test fun aBannerDefersTheFinalAndMuteDoesNotSuppressIt() {
        mute = true
        captions.banner("Saved.")
        captions.begin()
        left = 24000
        captions.words("The answer is here.", true)
        at(3499)
        assertEquals("Saved.", events.single().text)
        at(3500)
        assertEquals("The answer is here.", events.last().text)
        captions.interrupt()
        at(6000)
        assertEquals("", events.last().text)
    }

    @Test fun actualDrainIgnoresStreamingSilenceAndLongSpeechKeepsItsEnding() {
        captions.begin()
        left = 48000
        captions.words("Word ".repeat(70) + "last", true)
        repeat(20) {
            heard += 24000
            at(time + 1000)
        }
        assertTrue(events.last().text.isNotEmpty())
        captions.playback(false)
        assertTrue(events.last().text.endsWith("last"))
        at(time + 1500)
        assertEquals("", events.last().text)
    }

    @Test fun expiryCannotDismissTypedAnswersWarningsOrDetail() {
        val clear = LiveEvent.Said("", model = true)
        val typed = LiveEvent.Said("Which?", question = true, localReply = true)
        val warning = LiveEvent.Warning("Warning")
        val card = AnswerCard("Long report", emptyList())
        for (event in listOf(typed, warning, LiveEvent.Result("Answer", detail = card))) {
            val view = LiveView().on(event, 0)
            assertEquals(view, view.on(clear, 1))
        }
        val queued = LiveView().on(warning, 0).on(LiveEvent.Said("Old", false, model = true), 1)
        val expired = queued.on(clear, 2).on(LiveEvent.Warning(""), 3)
        assertEquals("", expired.tick(10000).caption)
    }
}
