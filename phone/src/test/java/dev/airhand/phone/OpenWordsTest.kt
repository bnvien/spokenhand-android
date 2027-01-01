package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** When words that nobody has answered or acted on are over, and whose they are. The transcript, the hand-overs and the clock are made here. */
class OpenWordsTest {
    private class Call {
        var now = 0L
        val asked = mutableListOf<Pair<String, List<SaidBefore>>>()
        val quick = mutableListOf<String>()
        private val timers = mutableListOf<Pair<Long, () -> Unit>>()
        val turns: LiveVoiceTurns = LiveVoiceTurns(later = { delay, action -> timers += now + delay to action }, heard = { _, _ -> }, said = { _, _ -> },
            request = { _, text -> add(text) }, quick = { quick += it }, adopt = {}, cancel = {}, clarify = {}, clockMs = { now }, now = { now })
        private fun add(text: String) { asked += text to turns.along }
        private var count = 0
        fun until(at: Long) {
            while (true) { val next = timers.filter { it.first <= at }.minByOrNull { it.first } ?: break; timers -= next; now = maxOf(now, next.first); next.second() }
            now = maxOf(now, at)
        }
        fun says(text: String, at: Int, owner: Boolean = true) { until(at + 800L); turns.words(LiveVoiceWire.Words(owner, text, at, at + 800), false) }
        fun handsOver(at: Int) { until(at.toLong()); turns.created(LiveVoiceWire.Delegate("d${count++}", at)); until(at + 3_000L) }
    }
    private val ladder = "Order the green ladder"
    private val hall = "How old is the town hall"
    private val nothing = emptyList<SaidBefore>()

    @Test fun aStopThatLiveHandsOverEndsWhatWasSaidBefore() {
        for (word in listOf("Stop", "Cancel")) Call().run {
            says(ladder, 1_000); says(word, 9_000); handsOver(9_900)
            assertTrue(word, asked.isEmpty())
            says(hall, 17_000); handsOver(18_000)
            assertEquals(word, listOf(hall to nothing), asked)
        }
    }

    @Test fun whatWasSaidBeforeAMessageWasTypedIsNoBeginningOfWhatFollows() = Call().run {
        says(ladder, 1_000); until(2_500); turns.end()
        says(hall, 4_000); handsOver(5_000)
        assertEquals(listOf(hall to nothing), asked)
    }

    @Test fun afterAStopNothingIsOpenAtOnce() = Call().run {
        says(ladder, 1_000); says("Stop", 9_000)
        assertFalse(turns.wordsOpen)
    }

    @Test fun aHandOverBeforeItsCaptionKeepsTheWordsBefore() = Call().run {
        says("Under no circumstances", 1_000)
        until(9_850); turns.created(LiveVoiceWire.Delegate("early", 9_900))
        turns.words(LiveVoiceWire.Words(true, "go back", 9_000, 9_800), false); until(13_000)
        assertEquals(listOf("go back" to listOf(SaidBefore("Under no circumstances", 7))), asked)
    }

    @Test fun aShortcutThatRanNeverComesBackAsWords() = Call().run {
        says("Scroll down", 1_000); until(3_500)
        assertEquals(listOf("Scroll down"), quick)
        says("and find", 4_000); says("the chapter on bees", 13_000); handsOver(14_000)
        assertEquals(listOf("the chapter on bees" to listOf(SaidBefore("and find", 8))), asked)
    }

    @Test fun theVoiceHeardByTheMicrophoneIsNotTheOwner() {
        for ((words, kept) in listOf("a red bicycle" to nothing, "Book the small boat" to listOf(SaidBefore("Book the small boat", 9)))) Call().run {
            says("The poster shows a red bicycle", 3_000, owner = false); says(words, 3_900)
            says(hall, 14_000); handsOver(15_000)
            assertEquals(words, listOf(hall to kept), asked)
        }
    }

    @Test fun theVoiceBesideTheOwnersWordsDropsOutAlone() {
        for ((one, two) in listOf("a red bicycle" to "book the small boat", "book the small boat" to "a red bicycle")) Call().run {
            says("The poster shows a red bicycle and a dog", 3_000, owner = false); says("In front of it stands", 4_000, owner = false)
            says("a green van and a red bicycle", 5_000, owner = false)
            says(one, 5_900); turns.words(LiveVoiceWire.Words(false, " again", 6_700, 9_300), false); says(two, 9_000)
            says(hall, 20_000); handsOver(21_000)
            assertEquals("$one, $two", listOf("book the small boat"), asked.single().second.map { it.words })
        }
    }

    @Test fun theAgeCountsFromTheBeginningOfTheNewSentence() {
        for ((from, seconds) in listOf(9_000 to 7, 61_000 to 59)) Call().run {
            says(ladder, 1_000); says("How old is", from); says("the town hall", from + 3_000); handsOver(from + 4_000)
            assertEquals(listOf(hall to listOf(SaidBefore(ladder, seconds))), asked)
        }
    }

    @Test fun noAppOpensEarlyWhileWordsAreOpen() {
        fun open(pause: Int, between: Call.() -> Unit = {}) = Call().run {
            says(ladder, 1_000); between()
            until(1_800L + pause + 1_200) // The phone's recognizer has the new words by then, Live's caption comes later.
            val early = turns.wordsOpen
            says("then open", 1_800 + pause)
            early to turns.wordsOpen
        }
        for (pause in listOf(4_500, 7_000, 40_000)) assertEquals("$pause", true to true, open(pause))
        assertEquals("One sentence for the recognizer too", false to false, open(2_000))
        assertEquals("A stop", false to false, open(7_000) { says("Stop", 3_500) })
        assertEquals("An answer", false to false, open(7_000) { says("Which one?", 3_500, owner = false) })
        assertEquals("Typed", false to false, open(7_000) { until(4_000); turns.end() })
        assertEquals("Too old", false to false, open(61_000))
        assertFalse("Handed over", Call().run { says(ladder, 1_000); handsOver(1_900); until(9_000); turns.wordsOpen })
        assertFalse("A Shortcut that ran", Call().run { says("Scroll down", 1_000); until(9_000); turns.wordsOpen })
    }

    @Test fun nothingRunsFromTheTranscriptWhileWordsAreOpen() = Call().run {
        says(ladder, 1_000); says("Scroll down", 9_000); until(12_000)
        assertTrue("The hand-over brings both", quick.isEmpty())
        handsOver(12_100)
        assertEquals(listOf("Scroll down" to listOf(SaidBefore(ladder, 7))), asked)
    }
}
