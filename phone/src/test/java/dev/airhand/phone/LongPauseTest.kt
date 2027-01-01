package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Test

/** The owner thinks in the middle of a sentence. What they had said before belongs to it, as long as nobody answered or acted since. */
class LongPauseTest {
    private class Call {
        var now = 0L
        val asked = mutableListOf<String>()
        private val timers = mutableListOf<Pair<Long, () -> Unit>>()
        private val turns = LiveVoiceTurns(later = { delay, action -> timers += now + delay to action }, heard = { _, _ -> }, said = { _, _ -> },
            request = { _, text -> asked += text }, quick = { asked += "quick: $it" }, adopt = {}, cancel = {}, clarify = {}, clockMs = { now })
        private var count = 0
        fun until(at: Long) {
            while (true) { val next = timers.filter { it.first <= at }.minByOrNull { it.first } ?: break; timers -= next; now = maxOf(now, next.first); next.second() }
            now = at
        }
        fun says(text: String, at: Int, owner: Boolean = true) { until(at + 800L); turns.words(LiveVoiceWire.Words(owner, text, at, at + 800), false) }
        fun handsOver(at: Int) { until(at.toLong()); turns.created(LiveVoiceWire.Delegate("d${count++}", at)); until(at + 3_000L) }
    }
    private val first = "Write to the harbor office"
    private val rest = "about the blue boat and its key"

    /** [between] runs 1.5 s after the first words. */
    private fun whole(pause: Int, begin: String = first, between: Call.(Int) -> Unit = {}): String = Call().run {
        says(begin, 1_000)
        between(3_300)
        says(rest, 1_800 + pause)
        handsOver(2_700 + pause)
        asked.last()
    }

    @Test fun aLongPauseInASentenceKeepsItsBeginning() {
        for (pause in listOf(2_000, 4_900, 6_000, 7_900)) assertEquals("$pause ms", "$first $rest", whole(pause))
        assertEquals("Too long for one sentence", rest, whole(8_400))
    }

    @Test fun anAnswerOrAHandOverInBetweenSeparatesIt() {
        assertEquals("A reply", rest, whole(6_000) { at -> says("Which office?", at, owner = false) })
        assertEquals("A hand-over", rest, whole(8_000) { at -> handsOver(at) })
        assertEquals("A Shortcut", rest, whole(6_000, "Scroll down"))
    }

    @Test fun aStopOrAGoodbyeBeforeItIsNotItsBeginning() {
        for (words in listOf("Stop", "Goodbye", "Okay, goodbye")) assertEquals(words, rest, whole(6_000, words))
    }

    @Test fun threePartsBelongTogetherToo() {
        val call = Call()
        call.says(first, 1_000); call.says("about the", 8_000); call.says("blue boat", 15_500); call.handsOver(16_500)
        assertEquals("$first about the blue boat", call.asked.last())
    }
}
