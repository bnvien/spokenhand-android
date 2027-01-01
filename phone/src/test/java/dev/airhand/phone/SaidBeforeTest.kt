package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** What the owner said before a pause goes along with the next request, apart from it, once, and only while nobody has answered or acted. */
class SaidBeforeTest {
    private class Call {
        var now = 0L
        /** The words of each request and what went along with them. */
        val asked = mutableListOf<Pair<String, List<SaidBefore>>>()
        var stops = 0
        private val timers = mutableListOf<Pair<Long, () -> Unit>>()
        private val turns: LiveVoiceTurns = LiveVoiceTurns(later = { delay, action -> timers += now + delay to action }, heard = { _, _ -> }, said = { _, _ -> },
            request = { _, text -> add(text) }, quick = { add("quick: $it") }, adopt = {}, cancel = { stops++ }, clarify = {}, clockMs = { now })
        private fun add(text: String) { asked += text to turns.along }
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
    private fun after(pause: Int, begin: String = first, next: String = rest, between: Call.(Int) -> Unit = {}) = Call().run {
        says(begin, 1_000)
        between(3_300)
        says(next, 1_800 + pause)
        handsOver(2_700 + pause)
        asked.last()
    }

    @Test fun aShortPauseJoinsAndALongerOneLeavesItToTheModels() {
        for (pause in listOf(2_000, 4_900)) assertEquals("$pause ms", "$first $rest" to emptyList<SaidBefore>(), after(pause))
        for (pause in listOf(5_100, 8_400, 22_000, 59_900)) assertEquals("$pause ms", rest to listOf(SaidBefore(first, pause / 1_000)), after(pause))
        assertEquals("Too old", rest to emptyList<SaidBefore>(), after(60_100))
    }

    @Test fun anAnswerAHandOverOrAShortcutEndsWhatCameBefore() {
        val nothing = rest to emptyList<SaidBefore>()
        assertEquals("A reply", nothing, after(8_000) { at -> says("Which office?", at, owner = false) })
        assertEquals("A hand-over", nothing, after(8_000) { at -> handsOver(at) })
        assertEquals("A Shortcut", nothing, after(8_000, "Scroll down"))
    }

    @Test fun aStopOrAGoodbyeEndsItAtOnce() {
        for (words in listOf("Stop", "Cancel", "Goodbye", "Okay, goodbye")) {
            assertEquals(words, rest to emptyList<SaidBefore>(), after(8_000, words))
            val call = Call()
            call.says(first, 1_000); call.says(words, 9_000); call.until(9_900)
            assertEquals(words, if ("bye" in words) 0 else 1, call.stops)
            call.says(rest, 17_000); call.handsOver(18_000)
            assertEquals("$words in between", listOf(rest to emptyList<SaidBefore>()), call.asked)
        }
    }

    @Test fun nothingIsHandedOverTwice() {
        val call = Call()
        call.says(first, 1_000); call.says(rest, 9_000); call.handsOver(9_900)
        call.says("and what time is it", 17_000); call.handsOver(18_000)
        assertEquals(listOf(listOf(SaidBefore(first, 7)), emptyList()), call.asked.map { it.second })
    }

    @Test fun aShortcutTakesTheOlderWordsAlong() {
        val call = Call()
        call.says(first, 1_000); call.says("Scroll down", 9_000); call.until(9_800 + 600L)
        assertEquals("At once, from the transcript", listOf("quick: Scroll down" to listOf(SaidBefore(first, 7))), call.asked)
        call.handsOver(10_500)
        call.says(rest, 20_000); call.handsOver(21_000)
        assertEquals("The hand-over of the same words is no second request", 2, call.asked.size)
        assertEquals(rest to emptyList<SaidBefore>(), call.asked.last())
    }

    @Test fun severalPartsKeepTheirOrderAndTheirAge() {
        val call = Call()
        call.says(first, 1_000); call.says("no later than", 5_000); call.says("Friday, and", 15_000); call.says(rest, 30_000); call.handsOver(31_000)
        assertEquals(rest to listOf(SaidBefore("$first no later than", 24), SaidBefore("Friday, and", 14)), call.asked.last())
    }
}
