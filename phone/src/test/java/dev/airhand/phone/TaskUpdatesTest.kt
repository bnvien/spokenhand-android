package dev.airhand.phone

import dev.airhand.phone.TaskLine.Kind.*
import org.junit.Assert.*
import org.junit.Test

/** When a running task is heard, on a clock of its own. */
class TaskUpdatesTest {
    private var now = 0L
    private val jobs = mutableListOf<Pair<Long, () -> Unit>>()
    private var task: String? = null
    private var taken = false
    private var noise = false
    /** How long the voice takes to start, and how long it then speaks. Null: it never does. */
    private var speech: Pair<Long, Long>? = 1_000L to 2_000L
    private val said = mutableListOf<Pair<Long, String?>>()
    private val lines = mutableListOf<TaskLine>()
    private val kinds get() = lines.map { it.kind }
    private val updates: TaskUpdates = TaskUpdates({ now }, { ms, job -> jobs += now + ms to job }, { task }, { step -> taken || step && noise }) { line ->
        said += now to line.words
        lines += line
        speech?.let { (delay, length) -> at(now + delay) { updates.sounding(now + length) } }
    }

    private fun at(time: Long, job: () -> Unit) { jobs += time to job }
    private fun until(end: Long) {
        while (true) {
            val next = jobs.filter { it.first <= end }.minByOrNull { it.first } ?: break
            jobs.remove(next)
            now = maxOf(now, next.first)
            next.second()
        }
        now = end
    }
    /** The owner's last word ends at 0; the phone has the request 1 s later. */
    private fun start(level: UpdateLevel, id: String = "a") {
        updates.heard(now)
        until(now + 1_000)
        task = id
        updates.begin(id, level)
    }
    /** A step that begins at [time] and, when known, is over at [end]. */
    private fun step(time: Long, words: String?, end: Long? = null) {
        at(time) { updates.step(TaskStep.Doing(words)) }
        if (end != null) at(end) { updates.step(TaskStep.Ended) }
    }

    @Test fun quietIsTheGenericLineAtTwentySecondsThenEveryThirtyWhateverHappens() {
        start(UpdateLevel.QUIET)
        for (i in 1..80) step(1_000L + i * 1_000, "Opening page $i")
        until(82_000)
        // From the start of the task, as before. The agent decides what to say with the step it is given.
        assertEquals(listOf(21_000L, 51_000L, 81_000L), said.map { it.first })
    }

    /** Times as measured on a phone: chosen 3.4 s after the last word, open at 4.8, ended at 7.7. It was heard at 7.1. */
    @Test fun theMeasuredRequestIsHeardBeforeTheAppIsOpenAndNothingComesLater() {
        for (level in listOf(UpdateLevel.NORMAL, UpdateLevel.CHATTY)) TaskUpdatesTest().apply {
            speech = 1_100L to 900L
            start(level)
            step(3_400, "Opening Lab Feed", 4_800)
            at(7_700) { task = null }
            until(60_000)
            assertEquals(listOf("Opening Lab Feed"), said.map { it.second })
            assertTrue(said.single().first + 1_100 <= 4_800)
        }
    }

    @Test fun normalSaysTheFirstStepAtOnceThenWhatIsBeingDoneAfterTenSecondsWithoutAWord() {
        start(UpdateLevel.NORMAL)
        step(3_000, "Opening Lab Mail", 4_000)
        step(5_000, "Reading the message", 8_000)
        step(9_000, "Opening Lab Chat", 12_900)
        step(15_500, "Writing the draft", 25_000)
        until(40_000)
        // Heard from 1 to 3 s after it was asked for. Then ten seconds of silence, each time, and never the same line again.
        assertEquals(listOf(3_001L to TaskLine("Opening Lab Mail", NOW), 16_001L to TaskLine("Writing the draft", NOW), 29_001L to TaskLine("Writing the draft", AFTER)),
            said.map { it.first }.zip(lines))
    }

    /** A long research: something is heard every ten silent seconds, and it is never the line before it. */
    @Test fun aLongResearchIsNamedAndThenSaidToGoOn() {
        for (level in listOf(UpdateLevel.NORMAL, UpdateLevel.CHATTY)) TaskUpdatesTest().apply {
            updates.heard(0)
            until(1_000)
            task = "a"
            updates.begin("a", level, introduced = true)
            at(1_400) { updates.handedOver(); updates.sounding(3_000) } // "I'll compare a few lamps."
            step(5_000, "Researching desk lamps", 64_000)
            until(70_000)
            assertEquals("$level", listOf(13_000L, 26_000L, 39_000L, 52_000L, 65_000L), said.map { it.first })
            assertEquals(List(4) { STILL } + AFTER, kinds)
            assertEquals(listOf(8, 21, 34, 47), lines.dropLast(1).map { it.seconds })
            assertTrue(lines.all { it.words == "Researching desk lamps" })
            assertEquals(lines.map { VoiceProgress.line(it) }.distinct(), lines.map { VoiceProgress.line(it) })
        }
    }

    /** Nothing was heard for a long time while pages were opened and read, each step short, the planner thinking between them. */
    @Test fun noSilenceIsLongWhileStepsChangeAndThePlannerThinks() {
        var drops = 0
        lateinit var mine: TaskUpdates
        // As GPT Live: it starts about a second after it was asked, and an update whose step ended before that is kept back.
        mine = TaskUpdates({ now }, { ms, job -> jobs += now + ms to job }, { task }, { taken }, { drops++; speech = null }) { line ->
            said += now to line.words; lines += line; speech = 1_000L to 2_000L
            at(now + 1_000) { if (speech != null) { mine.sounding(now + 2_000); heard += now; speech = null } }
        }
        task = "a"
        mine.begin("a", UpdateLevel.NORMAL, introduced = true)
        mine.handedOver(); mine.sounding(1_500); heard += 0
        for ((i, times) in listOf(4_500 to 5_900, 7_400 to 10_200, 13_300 to 14_500, 19_400 to 23_800, 26_100 to 27_100, 33_500 to 35_000, 38_000 to 44_000, 48_000 to 49_000).withIndex()) {
            at(times.first.toLong()) { mine.step(TaskStep.Doing("Step $i")) }
            at(times.second.toLong()) { mine.step(TaskStep.Ended) }
        }
        until(60_000)
        // From one first word to the next: the line itself, ten seconds, and at the most one that was dropped.
        val gaps = heard.zipWithNext { a, b -> b - a }
        assertTrue("$heard $lines", heard.size >= 5 && gaps.all { it <= 2_000 + TaskUpdates.QUIET_MS + TaskUpdates.ANSWER_MS + 1_500 })
        assertTrue(lines.zipWithNext().none { (a, b) -> a == b })
        assertTrue("$lines", lines.any { it.kind == AFTER })
    }
    private val heard = mutableListOf<Long>()

    @Test fun aStepThatHasEndedIsNeverSaidToRun() {
        for (level in listOf(UpdateLevel.NORMAL, UpdateLevel.CHATTY)) TaskUpdatesTest().apply {
            taken = true
            start(level)
            step(2_000, "One", 3_000)
            at(3_100) { taken = false }
            until(9_900)
            assertTrue("$level $said", said.isEmpty())
            until(10_300)
            // The planner looks at what it brought.
            assertEquals(listOf(TaskLine("One", AFTER)), lines)
        }
    }

    @Test fun chattyDropsAStepThatEndsWhileTheOneBeforeIsStillSpoken() {
        start(UpdateLevel.CHATTY)
        step(3_000, "One", 3_500)
        step(4_200, "Two", 5_500)
        until(15_000)
        assertEquals(listOf("One"), said.map { it.second })
    }

    @Test fun aQuickTaskThatEndsBeforeTheVoiceIsFreeGetsNoUpdate() {
        for (level in listOf(UpdateLevel.NORMAL, UpdateLevel.CHATTY)) TaskUpdatesTest().apply {
            start(level)
            at(1_200) { updates.sounding(3_000) } // "On it."
            step(1_500, "Opening Lab Mail", 2_500)
            at(2_600) { task = null }
            until(60_000)
            assertTrue(said.isEmpty())
        }
    }

    @Test fun theSilenceIsCountedFromTheEndOfTheLastWordsOfEitherSide() {
        start(UpdateLevel.NORMAL)
        at(1_500) { updates.sounding(4_500) }
        step(2_000, "Opening Lab Mail")
        at(5_200) { updates.heard(5_200) }
        until(5_900)
        assertTrue(said.isEmpty())
        until(6_100)
        assertEquals(listOf(5_200L + TaskUpdates.BETWEEN_MS to "Opening Lab Mail"), said)
    }

    /** The warning right before it dials is the only announcement of a call. A step that runs much longer is named. */
    @Test fun aCallThatWasHandedOverWithoutAWordNamesNoStepBeforeItsWarningUnlessItTakesLong() {
        for (level in listOf(UpdateLevel.NORMAL, UpdateLevel.CHATTY)) for (long in listOf(false, true)) TaskUpdatesTest().apply {
            updates.heard(0)
            until(1_000)
            task = "a"
            updates.begin("a", level, introduced = true)
            step(2_500, "Looking up Pat", 2_900)
            step(3_800, "Opening the dial pad", if (long) 8_000 else 4_200)
            at(if (long) 8_100 else 5_000) { updates.step(TaskStep.Ending) }
            until(10_000)
            assertEquals("$level $long", if (long) listOf(1_000 + TaskUpdates.UNSAID_MS to "Opening the dial pad") else emptyList(), said)
        }
    }

    /** The voice said what it was going to do as it handed the request over, or chose silence for a small move. */
    @Test fun theFirstStepOfAnIntroducedTaskIsNeverNamedAndTheSilenceBeginsAfterTheHandOver() {
        for (heard in listOf(true, false)) TaskUpdatesTest().apply {
            updates.heard(0)
            until(1_000)
            task = "a"
            updates.begin("a", UpdateLevel.NORMAL, introduced = true)
            if (heard) at(1_400) { updates.handedOver(); updates.sounding(2_400) }
            step(3_000, "Opening Lab Mail", 4_000)
            step(5_000, "Comparing the prices", 19_000)
            until(17_000)
            assertEquals(listOf((if (heard) 2_400 + TaskUpdates.QUIET_MS else 1_000 + TaskUpdates.UNSAID_MS) to "Comparing the prices"), said.take(1))
        }
    }

    /** With a voice that can still be kept from speaking, an update whose step ends before its first sound is dropped. */
    @Test fun anUpdateWhoseStepEndsBeforeItIsHeardIsDroppedAndSilenceDoesNotLast() {
        var drops = 0
        lateinit var mine: TaskUpdates
        mine = TaskUpdates({ now }, { ms, job -> jobs += now + ms to job }, { task }, { taken }, { drops++ }) { said += now to it.words; lines += it }
        task = "a"
        mine.begin("a", UpdateLevel.NORMAL)
        at(2_000) { mine.step(TaskStep.Doing("One")) }
        at(2_900) { mine.step(TaskStep.Ended) }
        at(3_000) { mine.step(TaskStep.Doing("Two")) }
        at(3_300) { mine.step(TaskStep.Ended) }
        until(9_900)
        assertEquals(1, drops)
        assertEquals(listOf<String?>("One"), said.map { it.second })
        until(10_100)
        // It is over as well, and that is how it is told. Such a line stays true when the next step begins, so it is never dropped.
        assertEquals(listOf(TaskLine("One", NOW), TaskLine("Two", AFTER)), lines)
        // Heard in time: nothing is dropped.
        at(11_000) { mine.sounding(12_000) }
        at(21_000) { mine.step(TaskStep.Doing("Three")) }
        at(22_500) { mine.sounding(23_500) }
        at(22_600) { mine.step(TaskStep.Ended) }
        until(24_000)
        assertEquals(1, drops)
        assertEquals("Three", said.last().second)
    }

    /** Dropped once, the next line does not depend on the step: with steps shorter than the voice's start there would be silence for ever. */
    @Test fun afterADroppedStepTheNextLineIsTrueWhateverEnds() {
        var drops = 0
        lateinit var mine: TaskUpdates
        mine = TaskUpdates({ now }, { ms, job -> jobs += now + ms to job }, { task }, { taken }, { drops++ }) { said += now to it.words; lines += it }
        task = "a"
        mine.begin("a", UpdateLevel.NORMAL, introduced = true)
        mine.handedOver(); mine.sounding(0)
        at(9_900) { mine.step(TaskStep.Doing("Zero")) } // What the hand-over said.
        at(9_950) { mine.step(TaskStep.Doing("One")) }
        at(10_500) { mine.step(TaskStep.Doing("Two")) }
        at(14_200) { mine.step(TaskStep.Ended) }
        until(14_500)
        assertEquals(1, drops)
        assertEquals(listOf(TaskLine("One", NOW), TaskLine(null, NOW)), lines)
    }

    @Test fun aTaskWithoutAnyKnownStepStillGetsTheGenericLine() {
        start(UpdateLevel.NORMAL)
        until(35_000)
        assertEquals(listOf(10_000L to TaskLine(null, NOW), 23_000L to TaskLine(null, STILL, 22)), said.map { it.first }.zip(lines))
    }

    @Test fun chattySaysEachNewStepOneAfterTheOther() {
        start(UpdateLevel.CHATTY)
        step(3_000, "Opening Lab Mail")
        step(8_000, "Reading the message")
        step(8_500, "Reading the message")
        step(13_000, "Opening Lab Chat")
        until(17_000)
        assertEquals(listOf("Opening Lab Mail", "Reading the message", "Opening Lab Chat"), said.map { it.second })
        assertEquals(listOf(3_001L, 8_001L, 13_001L), said.map { it.first })
    }

    @Test fun chattyNeverQueuesOnlyTheNewestStepIsSaid() {
        start(UpdateLevel.CHATTY)
        step(3_000, "One")
        step(3_300, "Two")
        step(4_200, "Three")
        step(5_500, "Four")
        until(12_000)
        assertEquals(listOf("One", "Four"), said.map { it.second })
        // Asked for at once, heard from 1 to 3 s later, then the pause.
        assertEquals(said[0].first + 3_000 + TaskUpdates.BETWEEN_MS, said[1].first)
    }

    @Test fun aStepLeftBeforeItWasSaidIsNotSaidWhenTheTaskIsBackAtTheOneBefore() {
        start(UpdateLevel.CHATTY)
        step(3_000, "One")
        step(3_300, "Two")
        step(3_600, "One")
        until(12_000)
        assertEquals(listOf("One"), said.map { it.second })
    }

    @Test fun anUpdateThatIsNeverHeardDoesNotBlockTheNextForever() {
        speech = null
        start(UpdateLevel.CHATTY)
        step(3_000, "One")
        step(3_500, "Two")
        until(12_000)
        assertEquals(listOf(3_001L to "One", 3_001L + TaskUpdates.ANSWER_MS to "Two"), said)
    }

    @Test fun everythingWaitingIsDroppedWithTheResult() {
        for (level in UpdateLevel.entries) TaskUpdatesTest().apply {
            start(level)
            step(1_500, "One")
            at(1_400) { taken = true }
            at(5_000) { task = null; taken = false }
            step(5_100, "Two")
            until(100_000)
            assertTrue("$level $said", said.isEmpty())
        }
    }

    @Test fun nothingBelongsToTheNextTask() {
        taken = true
        start(UpdateLevel.NORMAL)
        step(2_000, "One")
        until(4_000)
        task = null
        taken = false
        start(UpdateLevel.NORMAL, "b")
        until(13_900)
        assertTrue(said.isEmpty())
        until(14_100)
        assertEquals(listOf(TaskLine(null, NOW)), lines)
    }

    @Test fun nothingIsSaidWhileSomeoneElseHasTheVoiceAndTheNewestStepAfterIt() {
        start(UpdateLevel.NORMAL)
        at(1_500) { taken = true }
        step(2_000, "One")
        step(9_000, "Two")
        at(12_000) { taken = false }
        until(12_600)
        assertEquals(listOf("Two"), said.map { it.second })
        assertTrue(said.single().first in 12_000L..12_250L)
    }

    @Test fun aSoundAtTheMicrophoneHoldsALineBackForTwentySecondsAtTheMost() {
        noise = true
        start(UpdateLevel.NORMAL)
        until(19_900)
        assertTrue(said.isEmpty())
        until(21_000)
        assertEquals(listOf(TaskLine(null, NOW)), lines)
        step(22_000, "One")
        until(42_900)
        assertEquals(1, said.size)
        until(43_500)
        assertEquals(listOf(TaskLine(null, NOW), TaskLine("One", NOW)), lines)
    }

    @Test fun theStepBeforeAResultOrAWarningIsNotSaid() {
        for (level in listOf(UpdateLevel.NORMAL, UpdateLevel.CHATTY)) TaskUpdatesTest().apply {
            taken = true
            start(level)
            step(2_000, "One")
            at(2_500) { updates.step(TaskStep.Ending); taken = false }
            until(19_000)
            assertTrue(said.isEmpty())
            // The task went on after all.
            step(19_200, "Two")
            until(19_500)
            assertEquals(listOf("Two"), said.map { it.second })
        }
    }

    @Test fun aStepThatMayNotBeSpokenIsLeftToTheGenericLine() {
        for (level in listOf(UpdateLevel.NORMAL, UpdateLevel.CHATTY)) TaskUpdatesTest().apply {
            start(level)
            step(2_000, null)
            step(4_000, null)
            step(9_000, null)
            until(20_000)
            assertEquals("$level", listOf<Pair<Long, String?>>(10_000L to null), said)
        }
    }

    @Test fun anInterruptedUpdateIsNotRepeated() {
        start(UpdateLevel.CHATTY)
        step(3_000, "One")
        at(4_500) { updates.silenced(); updates.heard(4_500) }
        until(14_400)
        assertEquals(1, said.size)
        until(14_600)
        assertEquals(listOf(TaskLine("One", NOW), TaskLine("One", STILL, 11)), lines)
    }

    @Test fun theStoredChoiceIsNormalUntilTheOwnerPicksAnother() {
        assertEquals(UpdateLevel.NORMAL, UpdateLevel.stored(null))
        assertEquals(UpdateLevel.NORMAL, UpdateLevel.stored("LOUD"))
        for (level in UpdateLevel.entries) assertEquals(level, UpdateLevel.stored(level.name))
        assertEquals(listOf("Quiet", "Normal", "Chatty"), UpdateLevel.entries.map { it.label })
    }
}
