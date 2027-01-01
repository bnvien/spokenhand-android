package dev.airhand.phone

import dev.airhand.phone.LiveEvent.*
import dev.airhand.phone.LiveView.Caption
import org.junit.Assert.*
import org.junit.Test

/** A question waits in the pill for the person. A plain confirmation still fades. */
class QuestionStaysTest {
    private fun LiveView.then(now: Long, vararg events: LiveEvent) = events.fold(this) { view, event -> view.on(event, now) }
    private val who = "Who should I send it to?"

    @Test fun aQuestionStaysWhileTheSessionListens() {
        val asked = LiveView().then(0, Heard("Text Sam Carter test message one"), Thinking, Said(who, question = true), Listening)
        for (t in listOf(4_000L, 10_000L, 60_000L, 600_000L)) {
            val view = asked.tick(t)
            assertEquals("at $t", who, view.caption)
            assertEquals(Caption.SAID, view.kind)
        }
        // Mute changes nothing about it.
        assertEquals(who, asked.then(20_000, Muted(true)).tick(90_000).caption)
    }

    @Test fun anAnswerOrNewWordsReplaceIt() {
        val asked = LiveView().then(0, Said(who, question = true), Listening)
        val answered = asked.then(30_000, Heard("Sam", final = false))
        assertEquals("Sam", answered.caption)
        assertFalse(answered.question)
        // Once replaced, the person's words fade as usual and the question does not come back.
        val done = answered.then(31_000, Heard("Sam Carter"), Listening)
        assertEquals("", done.tick(60_000).caption)
    }

    @Test fun aConfirmationStillFades() {
        val on = LiveView().then(0, Heard("Talk to me"), Result("Voice replies on."), Listening)
        assertEquals("Voice replies on.", on.tick(3_000).caption)
        assertEquals("", on.tick(10_000).caption)
        val said = LiveView().then(0, Said("Not sent."), Listening)
        assertEquals("", said.tick(10_000).caption)
    }

    @Test fun aWarningOverAQuestionHandsItBack() {
        val asked = LiveView().then(0, Said(who, question = true))
        val warned = asked.then(1_000, Warning("This page is private, so Airhand is not reading it."))
        val cleared = warned.then(2_000, Warning(""))
        val after = cleared.tick(60_000)
        assertEquals(who, after.caption)
        assertTrue(after.question)
        assertEquals(who, after.tick(600_000).caption)
    }

    @Test fun aQuestionBehindAResultWaitsThenStays() {
        val view = LiveView().then(0, Result("Left a draft to Sam Carter."), Said(who, question = true))
        assertEquals("Left a draft to Sam Carter.", view.caption)
        val later = view.tick(10_000)
        assertEquals(who, later.caption)
        assertEquals(who, later.tick(600_000).caption)
    }
}
