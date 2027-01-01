package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class DictationTest {
    private class FakeEars : Ears {
        override val info get() = AndroidEars.description
        lateinit var emit: (Hearing) -> Unit
        var closed = false
        var finished = 0
        override fun start(rateHz: Int, emit: (Hearing) -> Unit) { this.emit = emit; emit(Hearing.Restarting) }
        override fun audio(samples: ShortArray) = error("not used")
        override fun finishTurn() { finished++ }
        override fun close() { closed = true }
        fun say(vararg events: Hearing) = events.forEach { emit(it) }
    }

    private var now = 0L
    private val due = mutableListOf<Pair<Long, () -> Unit>>()
    private val opened = mutableListOf<FakeEars>()
    private val ears get() = opened.last()
    private var box = ""
    private var listening = false
    private val told = mutableListOf<String>()
    private var cut = 0
    private val dictation = Dictation(object : Dictation.Page {
        override fun words(all: String) { box = all }
        override fun cut() { cut = box.length }
        override fun listening(on: Boolean) { listening = on }
        override fun trouble(line: String) { told += line }
    }, { FakeEars().also { opened += it } }, { ms, run -> (now + ms to run).let { due += it; { due -= it } } })

    private fun pass(ms: Long) {
        val end = now + ms
        while (true) {
            val next = due.filter { it.first <= end }.minByOrNull { it.first } ?: break
            due -= next
            now = next.first
            next.second()
        }
        now = end
    }

    private fun begin(before: String = "") { box = before; dictation.start(before); ears.say(Hearing.Ready) }

    @Test fun wordsGrowBehindWhatStandsThere() {
        begin("Hello Sam.")
        ears.say(Hearing.SpeechStarted, Hearing.Partial("does it"))
        assertEquals("Hello Sam. does it", box)
        ears.say(Hearing.Partial("does it come"), Hearing.Restarting, Hearing.Final("Does it come in blue"))
        assertEquals("Hello Sam. Does it come in blue", box)
        ears.say(Hearing.Ready, Hearing.Partial("and"))
        assertEquals("Hello Sam. Does it come in blue and", box)
        assertTrue(listening && dictation.on)
    }

    @Test fun aBlankOrALineBreakAtTheEndIsEnough() {
        begin("Hello\n")
        ears.say(Hearing.Final("Sam"))
        assertEquals("Hello\nSam", box)
    }

    @Test fun itEndsAfterAPauseAndNotBefore() {
        begin()
        ears.say(Hearing.SpeechStarted, Hearing.Final("Does it"))
        pass(2_900)
        ears.say(Hearing.Partial("come in blue"))
        pass(2_900)
        assertTrue(listening)
        ears.say(Hearing.Final("come in blue"))
        pass(200)
        assertFalse("the same words again are nothing new", listening)
        assertTrue(ears.closed)
        assertEquals("Does it come in blue", box)
    }

    @Test fun theFirstWordHasALittleMoreTime() {
        begin()
        pass(Dictation.FIRST_MS - 100)
        assertTrue(listening)
        pass(200)
        assertTrue(!listening && ears.closed)
        assertEquals("", box)
    }

    @Test fun aTapKeepsTheLastWordsAndLetsThemGetBetter() {
        begin()
        ears.say(Hearing.Partial("in blew"))
        dictation.finish()
        assertTrue(!listening && !dictation.on && !ears.closed && ears.finished == 1)
        // As AndroidEars does it: first it lets go of the recognizer, then come the words.
        ears.say(Hearing.Restarting, Hearing.Final("in blue"))
        assertEquals("in blue", box)
        assertTrue(ears.closed)
    }

    @Test fun afterATapTheMicrophoneNeverOpensAgain() {
        begin()
        ears.say(Hearing.Partial("in blue"))
        dictation.finish()
        ears.say(Hearing.Restarting)
        pass(0)
        assertTrue(ears.closed)
        begin()
        ears.say(Hearing.Partial("in blue"))
        dictation.finish()
        pass(Dictation.CLOSING_MS)
        assertTrue(ears.closed)
        assertEquals("in blue", box)
        begin()
        dictation.finish()
        assertTrue("nothing was said", ears.closed)
    }

    @Test fun afterSendingNothingComesIntoTheEmptyBox() {
        begin()
        ears.say(Hearing.Partial("in blue"))
        dictation.drop()
        box = ""
        ears.say(Hearing.Final("in blue"))
        pass(10_000)
        assertEquals("", box)
        assertTrue(!listening && ears.closed)
    }

    @Test fun aSentenceTheRecognizerLosesStays() {
        begin()
        ears.say(Hearing.Partial("does it"), Hearing.Restarting, Hearing.Lost, Hearing.Ready, Hearing.Partial("come in blue"))
        assertEquals("does it come in blue", box)
    }

    @Test fun aFaultIsToldOnceAndEndsIt() {
        begin("Hello")
        ears.say(Hearing.Failed("Microphone busy."))
        assertEquals(listOf("Microphone busy."), told)
        assertTrue(!listening && ears.closed && due.isEmpty())
        assertEquals("Hello", box)
    }

    @Test fun aLongDictationStopsAtTheLongestMessage() {
        begin("a".repeat(ChatScreen.MOST - 3))
        ears.say(Hearing.Partial("bl"))
        assertEquals("what fits is not told", 0, cut)
        ears.say(Hearing.Final("blue lamps"))
        assertEquals(ChatScreen.MOST, box.length)
        assertEquals("told, once its words stand there", ChatScreen.MOST, cut)
    }

    @Test fun wordsBehindAFullBoxAreToldAsCut() {
        begin("a".repeat(ChatScreen.MOST))
        ears.say(Hearing.Partial("blue"))
        assertEquals(ChatScreen.MOST, cut)
        assertEquals("a".repeat(ChatScreen.MOST), box)
    }
}
