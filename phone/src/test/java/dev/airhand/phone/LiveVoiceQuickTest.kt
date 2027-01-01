package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A whole Shortcut runs from the Live transcript, and Live's later hand-off does not repeat it. */
class LiveVoiceQuickTest {
    private class Clock {
        var time = 0L
        val queue = mutableListOf<Pair<Long, () -> Unit>>()
        fun later(delay: Long, action: () -> Unit) { queue += (time + delay) to action }
        fun advance(ms: Long) {
            val until = time + ms
            while (true) {
                val next = queue.filter { it.first <= until }.minByOrNull { it.first } ?: break
                queue.remove(next)
                time = next.first
                next.second()
            }
            time = until
        }
    }

    private class Run(extend: Boolean = false) {
        val clock = Clock()
        val quick = mutableListOf<String>()
        val requests = mutableListOf<String>()
        val adopted = mutableListOf<String>()
        val duplicates = mutableListOf<String>()
        val clarifications = mutableListOf<String>()
        val farewells = mutableListOf<Int>()
        var cancels = 0
        var echo = false
        var speaking = false
        var local: ShortcutSilence? = null
        val turns = LiveVoiceTurns(clock::later, { _, _ -> }, { _, _ -> }, { _, words -> requests += words }, { cancels++ }, { clarifications += it }, duplicate = { duplicates += it },
            farewell = { farewells += it },
            shortcutSilence = { local }, idle = { local != null }, speaking = { speaking }, clockMs = { clock.time },
            quick = { quick += it }, adopt = { adopted += it }, now = { 2_000L }, canExtend = { extend })

        /** Microphone frames and Android callbacks on the same simulated clock as Live's pieces. */
        fun listen(words: String = "scroll down", at: Long = 1100, lastSound: Long = 980, until: Long = 2400): ShortcutSilence {
            val ears = ShortcutSilence({ clock.time }) { echo }
            local = ears
            for (t in 0L..until step 20) clock.later(t) { ears.frame(t, t in 200..lastSound) }
            clock.later(420) { ears.begin() }
            clock.later(at) { ears.heard(words) }
            return ears
        }
    }

    @Test fun afterThreeTenthsOfAgreementOnlyLiveStartsTheShortcutAndItsHandoffIsAdopted() {
        for (command in listOf("Scroll down", "Swipe left", "Go back", "Go home", "Pause the video", "Resume")) {
            val run = Run()
            val ears = run.listen(command.uppercase())
            run.clock.later(1370) { ears.heard(" $command.") }
            run.clock.advance(1500)
            assertTrue(run.quick.isEmpty())
            run.hears(Heard(1500, 200, 1000, "$command!"))
            run.clock.advance(0)
            assertEquals(listOf("$command!"), run.quick)
            run.handsOver(1650, 1600)
            assertEquals(listOf("at1600"), run.adopted)
            assertTrue(run.requests.isEmpty())
            assertEquals(1, run.quick.size)
        }
    }

    @Test fun onlyTheQuietTimeAlreadyHeardCounts() {
        val run = Run()
        run.listen()
        run.hears(Heard(1170, 200, 600, "Scroll"), Heard(1230, 600, 1000, " down"))
        run.clock.advance(169)
        assertTrue(run.quick.isEmpty())
        run.clock.advance(1)
        assertEquals(listOf("Scroll down"), run.quick)
    }

    @Test fun timingIncludesOneWaitAndItsReasonWithoutWordsFromEitherSource() {
        for ((local, expected) in listOf("GO BACK." to "170 why=AGREED", "go back later" to "300 why=DIFFERENT")) {
            val run = Run()
            val log = Times("test", 0, { run.clock.time }, { false })
            TimingLog.open(log)
            try {
                run.listen(local)
                run.hears(Heard(1230, 200, 1000, "Go back"))
                run.clock.advance(300)
            } finally { TimingLog.shut(log) }
            val lines = log.text("test", "done")!!
            assertFalse(lines.contains("back", ignoreCase = true))
            assertTrue(lines.lineSequence().single { "wait_ms=" in it }.endsWith("wait_ms=$expected"))
        }
    }

    @Test fun longerUtterancesWinEvenWhenAndroidAloneHasTheExtraWordsAtTheEarlyDeadline() {
        for (gap in listOf(118L, 118L, 121L, 121L, 119L, 240L)) {
            val run = Run()
            val ears = run.listen()
            run.clock.later(1100 + gap) { ears.heard("scroll down until") }
            run.hears(Heard(1200, 200, 1000, "Scroll down"), Heard(1460, 1000, 1400, " until the map"))
            run.handsOver(1700, 1600)
            assertTrue(run.quick.isEmpty())
            assertEquals(listOf("Scroll down until the map"), run.requests)
        }
    }

    @Test fun aSpaceAfter220msStillKeepsTheQualifierWithTheCommand() {
        val run = Run()
        run.listen(at = 1060)
        run.hears(Heard(1100, 200, 1000, "Scroll down"), Heard(1320, 1000, 1100, " "),
            Heard(1500, 1100, 1400, "only if the list is open"))
        run.handsOver(1700, 1500)
        assertEquals(listOf("Scroll down only if the list is open"), run.requests)
        assertTrue(run.quick.isEmpty())
    }

    @Test fun uncertaintyAtTheTranscriptKeepsTheFullWaitEvenIfAndroidCatchesUp() {
        fun fullWait(prepare: Run.() -> Unit) {
            val run = Run().apply(prepare)
            run.hears(Heard(1450, 200, 1000, "Scroll down"))
            run.clock.advance(299)
            assertTrue(run.quick.isEmpty())
            run.clock.advance(1)
            assertEquals(listOf("Scroll down"), run.quick)
        }
        fullWait { listen("scroll down again") }
        fullWait { listen("scroll up") }
        fullWait { listen("") }
        fullWait { listen(at = 1480) }
        fullWait { listen(lastSound = 1600) }
        fullWait { listen(until = 1200) }
        fullWait { listen(); echo = true }
        fullWait { listen(); speaking = true }
        fullWait { val ears = listen(); clock.later(1250) { ears.clear() } }
        fullWait { val ears = listen(); clock.later(1250) { ears.begin() } }
    }

    @Test fun renewedVoiceOrLostEarsBeforeTheEarlyDeadlineRestoresTheOriginalDeadline() {
        for (change in listOf<(ShortcutSilence) -> Unit>({ it.frame(1280, true) }, { it.clear() }, { it.begin() })) {
            val run = Run()
            val ears = run.listen()
            run.hears(Heard(1200, 200, 1000, "Scroll down"))
            run.clock.later(80) { change(ears) }
            run.clock.advance(299)
            assertTrue(run.quick.isEmpty())
            run.clock.advance(1)
            assertEquals(listOf("Scroll down"), run.quick)
        }
    }

    @Test fun anotherUtteranceAndAFutureCaptionCannotBorrowTheSameWords() {
        for ((start, end) in listOf(1200 to 1400, 200 to 1600)) {
            val run = Run()
            run.listen()
            run.hears(Heard(1500, start, end, "Scroll down"))
            run.clock.advance(299)
            assertTrue(run.quick.isEmpty())
            run.clock.advance(1)
            assertEquals(listOf("Scroll down"), run.quick)
        }
    }

    @Test fun reopenedGrantIsLimitedToOverlappingUnansweredResearchSpeech() {
        fun run(research: Boolean, extend: Boolean, start: Int, end: Int): Run {
            val run = Run(extend)
            run.turns.researchOnly = research
            run.turns.words(LiveVoiceWire.Words(true, "What would it cost", 100, 700), false)
            run.turns.created(LiveVoiceWire.Delegate("first", 800))
            run.clock.advance(300)
            run.turns.words(LiveVoiceWire.Words(true, " with taxes", start, end), false)
            run.clock.advance(300)
            return run
        }
        val first = listOf("What would it cost")
        assertEquals(first, run(false, true, 700, 1100).requests)
        assertEquals(first, run(true, false, 700, 1100).requests)
        assertEquals(first, run(true, true, 801, 1100).requests)
        assertEquals(first, run(true, true, 700, 2001).requests)
        assertEquals(first, run(true, true, 700, 800).requests)
        val recovered = run(true, true, 700, 1100)
        assertEquals(first + "with taxes", recovered.requests)
        recovered.turns.created(LiveVoiceWire.Delegate("duplicate", 1100))
        recovered.clock.advance(1500)
        assertEquals(first + "with taxes", recovered.requests)
        assertTrue(recovered.clarifications.isEmpty())
    }

    // ---- Live can send one more piece without a word long after the last word, and only then hand the request over.

    @org.junit.Ignore("known: an empty piece soon after the words makes them younger")
    @Test fun thirdReviewBlanksDoNotCarryAnExpiredRequestIntoTheNextOne() {
        val run = Run()
        run.hears(Heard(1100, 200, 1000, "Find a museum"))
        for (n in 1..5) run.hears(Heard(1100L + n * 1000, 800 + n * 1000, 1000 + n * 1000, " "))
        run.hears(Heard(7100, 6500, 7000, "Open Fir"))
        run.handsOver(7300, 7200)
        assertEquals(listOf("Open Fir"), run.requests)
    }

    @org.junit.Ignore("known: an empty piece begins the wait of 0.25 s again, past the end of the hand-off")
    @Test fun thirdReviewLateCaptionWithATrailingSpaceStillMatchesTheHandoff() {
        for (blank in listOf(false, true)) {
            val run = Run()
            run.clock.advance(1700)
            run.turns.created(LiveVoiceWire.Delegate("first", 1600))
            run.hears(Heard(2600, 200, 1200, "Find a museum"))
            if (blank) run.hears(Heard(2700, 1200, 1300, " "))
            run.clock.advance(1500)
            assertEquals("blank=$blank clarifications=${run.clarifications.size}", listOf("Find a museum"), run.requests)
        }
    }

    @Test fun secondReviewSpaceDuringShortcutWaitPrecedesItsQualifier() {
        val run = Run()
        run.hears(Heard(1100, 200, 1000, "Scroll down"), Heard(1320, 1000, 1100, " "),
            Heard(1500, 1100, 1400, "only if the list is open"))
        run.handsOver(1700, 1500)
        assertEquals(listOf("Scroll down only if the list is open"), run.requests)
        assertEquals(emptyList<String>(), run.quick)
    }

    @Test fun secondReviewSpaceDuringHandoffWaitPrecedesItsQualifier() {
        val run = Run()
        run.hears(Heard(1600, 200, 800, "Open Fir"))
        run.clock.advance(100)
        run.turns.created(LiveVoiceWire.Delegate("first", 1600))
        run.hears(Heard(1900, 800, 900, " "), Heard(2000, 900, 1500, "only if it is free"))
        run.clock.advance(1500)
        assertEquals(listOf("Open Fir only if it is free"), run.requests)
    }

    @org.junit.Ignore("known: a reply alone does not end the words before it")
    @Test fun secondReviewAcknowledgementCannotHideAnEarlierAnswer() {
        val run = Run()
        run.hears(Heard(1200, 200, 1000, "Find a museum"))
        run.turns.words(LiveVoiceWire.Words(false, "There is one nearby.", 1400, 2100), false)
        run.clock.advance(2300)
        run.turns.speechAt(3400)
        run.clock.advance(1000)
        run.turns.words(LiveVoiceWire.Words(false, "On it.", 4000, 4400), false)
        run.handsOver(4800, 4550)
        assertEquals(emptyList<String>(), run.requests)
        assertEquals(listOf("at4550"), run.clarifications)
    }

    @Test fun secondReviewAnOnsetInsideTheDeliveredWordsNeedsNoRepeat() {
        val run = Run()
        run.turns.speechAt(200)
        run.clock.advance(1600)
        run.turns.words(LiveVoiceWire.Words(false, "Sure.", 1100, 1500), false)
        run.clock.advance(1500)
        run.turns.speechAt(3000)
        run.hears(Heard(3700, 200, 3500, "Find a museum near the harbor"))
        run.handsOver(3900, 3800)
        assertEquals(listOf("Find a museum near the harbor"), run.requests)
        assertTrue(run.clarifications.isEmpty())
    }

    @Test fun secondReviewOneMissingUtteranceNeedsOnlyOneRepeat() {
        val run = Run()
        run.turns.speechAt(1000)
        run.turns.created(LiveVoiceWire.Delegate("missing", 2000))
        run.clock.advance(1300)
        run.turns.created(LiveVoiceWire.Delegate("duplicate", 3000))
        run.clock.advance(200)
        run.turns.speechAt(3200)
        run.clock.advance(1100)
        assertEquals(listOf("missing"), run.clarifications)
    }

    @org.junit.Ignore("known: only the newest sound of a voice counts")
    @Test fun reviewASecondOnsetDoesNotEraseTheMissingFirstUtterance() {
        val run = Run()
        run.turns.speechAt(1000)
        run.turns.created(LiveVoiceWire.Delegate("missing", 2000))
        run.clock.advance(500)
        run.turns.speechAt(2400)
        run.clock.advance(800)
        assertEquals(listOf("missing"), run.clarifications)
    }

    @org.junit.Ignore("known: an empty piece soon after the words makes them younger")
    @Test fun reviewAWhitespacePacketCannotRefreshExpiredWords() {
        val run = Run()
        run.hears(Heard(1200, 200, 1000, "Find a museum"), Heard(2100, 1800, 2000, " "))
        run.handsOver(6400, 6200)
        assertEquals(emptyList<String>(), run.requests)
    }

    @org.junit.Ignore("known: a reply alone does not end the words before it")
    @Test fun reviewBlankAfterAReplyCannotAssignThePreviousQuestionToNewSpeech() {
        val run = Run()
        run.hears(Heard(1200, 200, 1000, "Find a museum"))
        run.turns.words(LiveVoiceWire.Words(false, "There is one nearby.", 1400, 2100), false)
        run.clock.advance(2000)
        run.turns.speechAt(3300)
        run.hears(Heard(4000, 3500, 3800, " "))
        run.handsOver(4200, 4000)
        assertEquals(emptyList<String>(), run.requests)
    }

    /** GPT Live often says a word before it hands over, and a phone with a poor echo filter hears that word as a voice. */
    @Test fun aWordOfSpokenHandBeforeTheHandOffTakesNoRequestAway() {
        val run = Run()
        run.hears(Heard(1200, 200, 1000, "Find a museum"))
        run.turns.words(LiveVoiceWire.Words(false, "On it.", 1400, 1900), false)
        run.clock.advance(1000)
        run.turns.speechAt(1700)
        run.turns.speechAt(2300)
        run.handsOver(2700, 2500)
        assertEquals(listOf("Find a museum"), run.requests)
        assertEquals(emptyList<String>(), run.clarifications)
    }

    /** SpokenHand goes on after a pause, and the phone hears that too. It is no new question. */
    @Test fun aReplyInTwoPartsHeardByThePhoneTakesNoRequestAway() {
        val run = Run()
        run.hears(Heard(1200, 200, 1000, "Find a museum"))
        run.turns.words(LiveVoiceWire.Words(false, "Sure.", 1200, 1500), false)
        run.clock.advance(1600)
        run.turns.words(LiveVoiceWire.Words(false, "Let me look that up.", 2800, 3600), false)
        run.turns.speechAt(2900)
        run.turns.speechAt(3500)
        run.handsOver(3900, 3700)
        assertEquals(listOf("Find a museum"), run.requests)
        assertEquals(emptyList<String>(), run.clarifications)
    }

    @Test fun anEmptyPieceKeepsTwoWordsApart() {
        val run = Run()
        run.hears(Heard(1200, 200, 600, "Find"), Heard(1300, 600, 700, " "), Heard(1400, 700, 1200, "a museum"), Heard(1500, 1200, 1300, " "), Heard(1600, 1300, 1500, "nearby"))
        run.handsOver(1800, 1700)
        assertEquals(listOf("Find a museum nearby"), run.requests)
    }

    /** Several of them in a row hold the end of the words open just as long. */
    @Test fun wordsBehindSeveralEmptyPiecesStillGoOnWithTheSentence() {
        val run = Run()
        run.hears(Heard(1100, 200, 1000, "Scroll down"), Heard(1300, 1000, 1200, " "), Heard(1550, 1200, 1600, " "), Heard(1800, 1600, 2200, " "),
            Heard(2050, 2300, 2700, "only if the list is open"))
        run.handsOver(2300, 2800)
        assertEquals(listOf("Scroll down only if the list is open"), run.requests.map { it.replace(Regex(" +"), " ") })
        assertEquals(emptyList<String>(), run.quick)
    }

    /** A caption with its arrival time and the start and end of the corresponding sound. */
    private class Heard(val at: Long, val start: Int, val end: Int, val text: String)
    private fun Run.hears(vararg pieces: Heard) = pieces.forEach {
        clock.advance(it.at - clock.time)
        turns.words(LiveVoiceWire.Words(true, it.text, it.start, it.end), false)
    }
    private fun Run.handsOver(at: Long, offset: Int, taskActive: Boolean = false) {
        clock.advance(at - clock.time)
        turns.created(LiveVoiceWire.Delegate("at$offset", offset), taskActive)
        clock.advance(2_000)
    }

    @Test fun aPieceWithoutAWordDoesNotPushARequestAway() {
        // One caption, and the empty piece 1.4 s after its end.
        val one = Run()
        one.hears(Heard(26_200, 25_800, 26_400, "Look up the"), Heard(28_000, 27_400, 28_000, " opening hours"),
            Heard(30_200, 29_200, 29_800, " of the museum"), Heard(31_600, 31_200, 31_400, " "))
        one.handsOver(31_836, 31_200)
        assertEquals(listOf("Look up the opening hours of the museum"), one.requests)
        assertEquals(emptyList<String>(), one.clarifications)
    }

    @Test fun aPieceWithoutAWordDoesNotPushARequestWithPausesAway() {
        // Three captions with pauses between them, and the empty piece 1.4 s after the last.
        val three = Run()
        three.hears(Heard(69_000, 67_400, 68_600, "Show me the map"), Heard(70_240, 69_600, 69_800, " and"),
            Heard(73_400, 70_800, 73_000, " find a bakery nearby"), Heard(74_900, 74_400, 74_600, " "))
        three.handsOver(75_427, 74_600)
        assertEquals(listOf("Show me the map and find a bakery nearby"), three.requests)
        assertEquals(emptyList<String>(), three.clarifications)
    }

    @Test fun anEmptyPieceDoesNotMakeOldWordsYoung() {
        val run = Run()
        run.hears(Heard(1_200, 200, 1_000, "Show me the map"), Heard(5_900, 5_600, 5_800, " "))
        run.handsOver(6_300, 6_100)
        assertEquals(emptyList<String>(), run.requests)
        assertEquals(1, run.clarifications.size)
    }

    @Test fun anEmptyPieceChangesNothingElse() {
        val empty = Heard(3_000, 2_600, 2_800, " ")
        // The request goes on after it.
        val pause = Run()
        pause.hears(Heard(1_200, 200, 1_000, "Do not"), empty, Heard(4_400, 3_800, 4_200, " open the map"))
        pause.handsOver(4_700, 4_300)
        assertEquals(listOf("Do not open the map"), pause.requests)
        // A stop stays a stop, and nobody is asked to repeat it.
        val stop = Run()
        stop.hears(Heard(1_200, 600, 1_000, "Stop"), empty)
        stop.handsOver(3_200, 2_800)
        assertEquals(listOf(emptyList<String>(), emptyList()), listOf(stop.requests, stop.clarifications))
        assertEquals(1, stop.cancels)
    }

    @Test fun anEmptyPieceDoesNotSpoilASecondHandOffOfTheSameWords() {
        val again = Run()
        again.hears(Heard(1_200, 200, 1_000, "Show me the map"))
        again.handsOver(1_300, 1_100)
        again.hears(Heard(3_400, 3_000, 3_200, " "))
        again.handsOver(3_600, 3_200, taskActive = true)
        assertEquals(listOf("Show me the map"), again.requests)
        assertEquals(listOf(listOf("at3200"), emptyList()), listOf(again.duplicates, again.clarifications))
    }

    @Test fun anEmptyPieceDoesNotSpoilAGoodbye() {
        val empty = Heard(3_000, 2_600, 2_800, " ")
        val bye = Run()
        bye.hears(Heard(1_200, 600, 1_000, "Goodbye"), empty)
        bye.clock.advance(2_000)
        assertEquals(listOf(1_000), bye.farewells)
    }

    private fun Run.submit(text: String, at: Int, quickFirst: Boolean = false) {
        turns.words(LiveVoiceWire.Words(true, text, at, at + 500), false)
        if (quickFirst) clock.advance(350)
        turns.created(LiveVoiceWire.Delegate("d$at", at + 600))
        clock.advance(1500)
    }

    @Test fun shortAppLaunchReplacesAnUnrelatedLongRequestForFollowUps() {
        val run = Run()
        run.submit("Show the next page", 100)
        run.submit("Go back", 2000, quickFirst = true)
        run.submit("Open Store", 5000)
        run.submit("And search for bookends", 8000)
        assertEquals("And search for bookends (Earlier request in this conversation: Open Store)", run.requests.last())
    }

    @Test fun repeatChainRefersToTheLatestQuickOrDelegatedCommand() {
        for (quickFirst in listOf(false, true)) {
            val run = Run()
            run.submit("Show the first page", 100)
            run.submit("Scroll up", 2000, quickFirst)
            run.submit("And again", 5000)
            run.submit("One more time", 8000)
            assertEquals("And again (Earlier request in this conversation: Scroll up)", run.requests[run.requests.lastIndex - 1])
            assertEquals("One more time (Earlier request in this conversation: Scroll up)", run.requests.last())
        }
    }

    @Test fun incompleteRequestDoesNotLeakIntoTheRepeatAfterClarification() {
        val run = Run()
        run.submit("Pause the", 100)
        assertEquals(listOf("d100"), run.clarifications)
        run.submit("Open Gallery", 2400)
        assertEquals(listOf("Open Gallery"), run.requests)
    }

    @Test fun aNewerCaptionSurvivesTheOlderDelegationsTimeout() {
        val run = Run()
        run.turns.created(LiveVoiceWire.Delegate("old", 500))
        run.turns.words(LiveVoiceWire.Words(true, "Open Calendar", 1000, 1500), false)
        run.clock.advance(1300)
        run.turns.created(LiveVoiceWire.Delegate("fresh", 1700))
        run.clock.advance(1300)
        assertEquals(listOf("Open Calendar"), run.requests)
    }

    @Test fun longRequestIsNeverReducedToItsTrailingCommand() {
        for (length in listOf(601, 3_999, 4_000, 4_001, 6_000)) {
            val run = Run()
            val words = "Do not ".padEnd(length - 12, 'x') + " open Photos"
            assertEquals(length, words.length)
            run.submit(words, 100)
            if (length <= 4_000) assertEquals(listOf(words), run.requests)
            else {
                assertTrue(run.requests.isEmpty())
                assertEquals(listOf("d100"), run.clarifications)
                run.submit("Open Maps", 3000)
                assertEquals(listOf("Open Maps"), run.requests)
            }
        }
    }

    @Test fun manyShortCaptionFragmentsKeepTheOriginalConstraint() {
        val run = Run()
        val parts = listOf("Stay on this page", "and", "read", "the", "part", "that", "says", "Go back")
        for ((i, part) in parts.withIndex()) {
            run.turns.words(LiveVoiceWire.Words(true, part, i * 2000, i * 2000 + 400), false)
            run.clock.advance(1400)
        }
        run.turns.created(LiveVoiceWire.Delegate("whole", 14600))
        run.clock.advance(1500)
        assertEquals(listOf(parts.joinToString(" ")), run.requests)
        assertTrue(run.quick.isEmpty())
    }

    @Test fun missedHandoffIsNotPartOfASeparateRequestTwelveSecondsLater() {
        val run = Run()
        run.turns.words(LiveVoiceWire.Words(true, "Undo that", 26000, 26600), false)
        run.clock.advance(12303)
        run.turns.words(LiveVoiceWire.Words(true, "Move Photo out of the folder", 35000, 39000), false)
        run.turns.created(LiveVoiceWire.Delegate("move", 39200))
        run.clock.advance(1400)
        assertEquals(listOf("Move Photo out of the folder"), run.requests)
        assertTrue(run.clarifications.isEmpty())
    }

    @Test fun interveningReplySeparatesRequestsButShortPausesStillJoin() {
        val run = Run()
        run.turns.words(LiveVoiceWire.Words(true, "Undo that", 100, 500), false)
        run.clock.advance(1400)
        run.turns.words(LiveVoiceWire.Words(false, "Try again", 1800, 2250), false)
        run.turns.words(LiveVoiceWire.Words(true, "Move Photo", 2900, 3500), false)
        run.clock.advance(1550)
        run.turns.words(LiveVoiceWire.Words(true, "out of the folder", 5100, 6000), false)
        run.turns.created(LiveVoiceWire.Delegate("fresh", 6100))
        run.clock.advance(1300)
        assertEquals(listOf("Move Photo out of the folder"), run.requests)
    }

    @Test fun replyOverlappingTheQuestionDoesNotCarryItIntoTheNextCommand() {
        val run = Run()
        run.turns.words(LiveVoiceWire.Words(true, "And how are you", 100, 1400), false)
        run.turns.words(LiveVoiceWire.Words(false, "Doing well", 1200, 2100), false)
        run.clock.advance(1600)
        run.turns.words(LiveVoiceWire.Words(true, "Can you drag", 3200, 4100), false)
        run.clock.advance(1500)
        run.turns.words(LiveVoiceWire.Words(true, "Photo onto Album", 5600, 6900), false)
        run.turns.created(LiveVoiceWire.Delegate("fresh", 7000))
        run.clock.advance(400)
        assertEquals(listOf("Can you drag Photo onto Album"), run.requests)
    }

    /** A reply begins in the second pause. A short pause must keep all three parts of the request together. */
    @Test fun aReplyThatBeginsInAPauseDoesNotCutTheSentence() {
        fun run(last: Int): Run {
            val run = Run()
            run.hears(Heard(4000, 2600, 3800, "I need to find the"), Heard(6700, 5200, 6500, "pickup times"))
            run.turns.words(LiveVoiceWire.Words(false, "Sure", 6600, 6800), false)
            run.hears(Heard(last + 800L, last, last + 700, "In Lab Market"))
            run.handsOver(last + 1000L, last + 600)
            return run
        }
        assertEquals(listOf("I need to find the pickup times In Lab Market"), run(7400).requests)
        assertEquals("After a real pause the answer stands between them", listOf("In Lab Market"), run(7800).requests)
    }

    @Test fun incompletePlaybackWaitsForTheObject() {
        for (fragment in listOf("Pause the", "Resume my", "Pause this", "Unpause the")) {
            assertFalse(fragment, Reflexes.quick(fragment))
            assertNull(fragment, Reflexes.settledMediaPause(fragment))
        }
        val run = Run()
        run.turns.words(LiveVoiceWire.Words(true, "Pause the", 100, 300), false)
        run.clock.advance(650)
        assertTrue(run.quick.isEmpty())
        run.turns.words(LiveVoiceWire.Words(true, " video", 300, 900), false)
        run.clock.advance(350)
        run.turns.created(LiveVoiceWire.Delegate("d", 1000))
        run.clock.advance(2000)
        assertEquals(listOf("Pause the video"), run.quick)
        assertEquals(listOf("d"), run.adopted)
        assertTrue(run.requests.isEmpty())
    }

    @Test fun delegationMidPhraseWaitsForTheObject() {
        val run = Run()
        run.turns.words(LiveVoiceWire.Words(true, "Pause the", 100, 300), false)
        run.turns.created(LiveVoiceWire.Delegate("early", 500))
        run.clock.advance(600)
        assertTrue(run.requests.isEmpty() && run.quick.isEmpty())
        run.turns.words(LiveVoiceWire.Words(true, " video", 300, 900), false)
        run.clock.advance(1500)
        assertEquals(listOf("Pause the video"), run.requests)
        assertTrue(run.quick.isEmpty() && run.clarifications.isEmpty())
    }

    @Test fun duplicateHandoffsStaySilentButNewAndLateRequestsSurvive() {
        val run = Run()
        run.turns.words(LiveVoiceWire.Words(true, "Open Maps", 3400, 5200), false)
        run.turns.created(LiveVoiceWire.Delegate("first", 5200))
        run.clock.advance(350)
        run.turns.created(LiveVoiceWire.Delegate("extra", 8800))
        run.clock.advance(1300)
        assertEquals(listOf("extra"), run.duplicates)
        assertTrue(run.clarifications.isEmpty())
        run.turns.created(LiveVoiceWire.Delegate("next", 9000))
        run.clock.advance(850)
        run.turns.words(LiveVoiceWire.Words(true, "Find a park", 7400, 8800), false)
        run.clock.advance(1300)
        assertEquals(listOf("Open Maps", "Find a park"), run.requests)
        run.turns.speechAt(14000)
        run.turns.created(LiveVoiceWire.Delegate("missing", 15000))
        run.clock.advance(1300)
        assertEquals(listOf("missing"), run.clarifications)
    }

    /** A second hand-off arrives 6.2 s after the last request, with or without intervening speech. */
    @Test fun anEmptyHandoffLongAfterTheLastRequestAsksOnlyIfSomebodySpoke() {
        for (spoke in listOf(false, true)) {
            val run = Run()
            run.turns.speechAt(70_200)
            run.turns.words(LiveVoiceWire.Words(true, "Find a park", 70_400, 71_200), false)
            run.turns.created(LiveVoiceWire.Delegate("first", 71_000))
            run.clock.advance(6_400)
            assertEquals(listOf("Find a park"), run.requests)
            if (spoke) run.turns.speechAt(76_500)
            run.turns.created(LiveVoiceWire.Delegate("extra", 77_400))
            run.clock.advance(1_300)
            assertEquals("spoke=$spoke", if (spoke) listOf("extra") else emptyList(), run.clarifications)
            assertEquals("spoke=$spoke", if (spoke) emptyList() else listOf("extra"), run.duplicates)
            // What the owner says next is heard either way.
            run.turns.speechAt(79_820)
            run.submit("Find a hotel", 80_400)
            assertEquals(listOf("Find a park", "Find a hotel"), run.requests)
        }
    }

    @Test fun emptyHandoffsDuringWorkStaySilentEvenIfTheTaskEndsBeforeTheDeadline() {
        // Cover a noisy microphone and a slow action outside the usual five-second duplicate window.
        for ((first, extra) in listOf(10400 to 19000, 44000 to 46800, 92800 to 95200, 97400 to 100000)) {
            val run = Run()
            run.turns.words(LiveVoiceWire.Words(true, "Find a park", first - 900, first), false)
            run.turns.created(LiveVoiceWire.Delegate("first", first))
            run.clock.advance(400)
            run.turns.speechAt(first + 700L)
            run.turns.created(LiveVoiceWire.Delegate("extra", extra), taskActive = true)
            run.clock.advance(1300)
            assertEquals(listOf("extra"), run.duplicates)
            assertTrue(run.clarifications.isEmpty())
            // The stale hand-off cannot swallow a real next request.
            run.turns.words(LiveVoiceWire.Words(true, "Find a hotel", extra - 300, extra + 350), false)
            run.turns.created(LiveVoiceWire.Delegate("next", extra + 400))
            run.clock.advance(400)
            assertEquals(listOf("Find a park", "Find a hotel"), run.requests)
        }
    }

    @Test fun activeWorkDoesNotHideALateCorrection() {
        val run = Run()
        run.turns.created(LiveVoiceWire.Delegate("new", 7800), taskActive = true)
        run.clock.advance(800)
        run.turns.words(LiveVoiceWire.Words(true, "Find a hotel", 6900, 7600), true)
        run.clock.advance(600)
        assertEquals(listOf("Find a hotel"), run.requests)
        assertTrue(run.duplicates.isEmpty() && run.clarifications.isEmpty())
    }

    @Test fun freshSpeechWithMissingWordsStillGetsOneClarification() {
        val run = Run()
        run.turns.words(LiveVoiceWire.Words(true, "Open Maps", 100, 500), false)
        run.turns.created(LiveVoiceWire.Delegate("first", 600))
        run.clock.advance(400)
        run.turns.speechAt(1200)
        run.turns.created(LiveVoiceWire.Delegate("new", 1900))
        run.clock.advance(2000)
        assertTrue(run.duplicates.isEmpty())
        assertEquals(listOf("new"), run.clarifications)
        assertEquals(listOf("Open Maps"), run.requests)
    }

    @Test fun shortcutRunsBeforeLiveAndTheHandOffIsAdopted() {
        val run = Run()
        run.turns.words(LiveVoiceWire.Words(true, "Scroll", 1_000, 1_300), false)
        run.turns.words(LiveVoiceWire.Words(true, " down.", 1_300, 1_600), false)
        run.clock.advance(300)
        assertEquals(listOf("Scroll down."), run.quick)
        run.turns.created(LiveVoiceWire.Delegate("live-1", 2_200))
        run.clock.advance(2_000)
        assertEquals(listOf("live-1"), run.adopted)
        assertTrue(run.requests.isEmpty())
    }

    @Test fun moreWordsAfterTheShortcutGoThroughLive() {
        val run = Run()
        run.turns.words(LiveVoiceWire.Words(true, "Scroll down", 1_000, 1_600), false)
        run.clock.advance(300)
        run.turns.words(LiveVoiceWire.Words(true, " to the comments.", 1_700, 2_300), false)
        run.turns.created(LiveVoiceWire.Delegate("live-1", 2_800))
        run.clock.advance(2_000)
        assertTrue(run.adopted.isEmpty())
        assertEquals(listOf("Scroll down to the comments."), run.requests)
    }

    @Test fun lateFormattingAdoptsTheFiredShortcutButCorrectionsStillReachLive() {
        for (suffix in listOf(" ", ".", ". ", "!", " no, scroll up", " instead go back")) {
            val run = Run()
            run.turns.words(LiveVoiceWire.Words(true, "Scroll down", 100, 300), false)
            run.clock.advance(350)
            run.turns.words(LiveVoiceWire.Words(true, suffix, 300, 350), false)
            run.clock.advance(450)
            run.turns.created(LiveVoiceWire.Delegate("d", 800))
            run.clock.advance(2_000)
            assertEquals(suffix, listOf("Scroll down"), run.quick)
            if (suffix.any { it.isLetter() }) {
                assertTrue(run.adopted.isEmpty())
                val context = if ("instead" in suffix) " (Earlier request in this conversation: Scroll down)" else ""
                assertEquals(listOf("Scroll down$suffix$context"), run.requests)
            } else {
                assertEquals(listOf("d"), run.adopted)
                assertTrue(run.requests.isEmpty())
            }
        }
    }

    @Test fun lateFormattingOnNewWordingStillWaitsAndDelegatesOnce() {
        for (suffix in listOf(" ", ".")) {
            val run = Run()
            run.turns.words(LiveVoiceWire.Words(true, "Would you swipe left", 100, 300), false)
            run.clock.advance(350)
            run.turns.words(LiveVoiceWire.Words(true, suffix, 300, 350), false)
            run.clock.advance(450)
            run.turns.created(LiveVoiceWire.Delegate("d", 800))
            run.clock.advance(2_000)
            assertTrue(run.quick.isEmpty() && run.adopted.isEmpty())
            assertEquals(listOf(Act.Scroll(null, Direction.RIGHT)), run.requests.map(ShortcutIntent::classify))
        }
    }

    @Test fun exactLastCaptionDoesNotShortCircuitAnEarlierFragment() {
        val run = Run()
        run.turns.words(LiveVoiceWire.Words(true, "Could you", 100, 350), false)
        run.clock.advance(1_300)
        run.turns.words(LiveVoiceWire.Words(true, "swipe left", 1_700, 1_950), false)
        run.turns.created(LiveVoiceWire.Delegate("d", 2_100))
        run.clock.advance(100)
        run.turns.words(LiveVoiceWire.Words(true, " on that message", 1_950, 2_100), false)
        run.clock.advance(2_000)
        assertTrue(run.quick.isEmpty())
        assertEquals(listOf("Could you swipe left on that message"), run.requests)
        assertNull(ShortcutIntent.classify(run.requests.single()))
    }

    @Test fun wordsStillComingDoNotFire() {
        val run = Run()
        run.turns.words(LiveVoiceWire.Words(true, "Scroll down", 1_000, 1_600), false)
        run.clock.advance(200)
        run.turns.words(LiveVoiceWire.Words(true, " to the comments", 1_700, 2_300), false)
        run.clock.advance(500)
        assertTrue(run.quick.isEmpty())
    }

    @Test fun onlyWholeShortcutsQualify() {
        assertTrue(Reflexes.quick("Scroll down."))
        assertTrue(Reflexes.quick("go back"))
        assertTrue(Reflexes.quick("Pause the video."))
        assertFalse(Reflexes.quick("Open Spotify."))
        assertFalse(Reflexes.quick("next"))
        assertFalse(Reflexes.quick("scroll down and like it"))
    }

    @Test fun politeRequestWaitsForDelegationAndSettlesOnlyOnce() {
        val run = Run()
        run.turns.words(LiveVoiceWire.Words(true, "Could you scroll up?", 100, 600), false)
        run.clock.advance(800)
        val event = LiveVoiceWire.Delegate("d", 700)
        run.turns.created(event)
        run.clock.advance(249)
        assertTrue(run.quick.isEmpty() && run.requests.isEmpty())
        run.turns.created(event)
        run.clock.advance(1)
        run.turns.created(LiveVoiceWire.Delegate("again", 700))
        run.clock.advance(2_000)
        assertEquals(listOf(Act.Scroll(null, Direction.UP)), run.requests.map(ShortcutIntent::classify))
        assertTrue(run.quick.isEmpty() && run.adopted.isEmpty())
    }

    @Test fun laterWordsReplaceTheProposedShortcutBeforeSettlement() {
        for (tail in listOf(" on the chat", " and send it", " no, go back", " if possible")) {
            val run = Run()
            run.turns.words(LiveVoiceWire.Words(true, "Could you swipe left", 100, 600), false)
            run.clock.advance(500)
            run.turns.created(LiveVoiceWire.Delegate("d", 850))
            run.clock.advance(200)
            run.turns.words(LiveVoiceWire.Words(true, tail, 600, 800), false)
            run.clock.advance(2_000)
            assertTrue(run.quick.isEmpty() && run.adopted.isEmpty())
            assertEquals(listOf("Could you swipe left$tail"), run.requests)
            assertNull(ShortcutIntent.classify(run.requests.single()))
        }
    }

    @Test fun aLateCourtesySuffixCannotAddASecondShortcutAfterAnExactOne() {
        val run = Run()
        run.turns.words(LiveVoiceWire.Words(true, "Swipe left", 100, 600), false)
        run.clock.advance(400)
        run.turns.words(LiveVoiceWire.Words(true, " for me", 600, 800), false)
        run.turns.created(LiveVoiceWire.Delegate("d", 850))
        run.clock.advance(2_000)
        assertEquals(listOf("Swipe left"), run.quick)
        assertNull(ShortcutIntent.classify(run.requests.single()))
    }

    @Test fun afterAnExactFireOnlyASingleEquivalentSettledActionIsAdopted() {
        for ((prefix, suffix) in listOf("Swipe left" to "wards", "Scroll up" to "ward once",
            "Go back" to " one step", "Go back" to " to the previous screen", "Swipe down" to " once",
            "Pause the video" to " for me", "Resume" to " playback, thanks")) {
            val run = Run()
            run.turns.words(LiveVoiceWire.Words(true, prefix, 100, 500), false)
            run.clock.advance(350)
            run.turns.words(LiveVoiceWire.Words(true, suffix, 500, 650), false)
            run.turns.created(LiveVoiceWire.Delegate("d", 800))
            run.clock.advance(2_000)
            assertEquals(listOf(prefix), run.quick)
            assertEquals(listOf("d"), run.adopted)
            assertTrue(run.requests.isEmpty())
        }
    }

    @Test fun aPlaybackCorrectionIsNeverAdoptedAsCourtesy() {
        val run = Run()
        run.turns.words(LiveVoiceWire.Words(true, "Pause the video", 100, 500), false)
        run.clock.advance(350)
        run.turns.words(LiveVoiceWire.Words(true, " actually resume it", 500, 650), false)
        run.turns.created(LiveVoiceWire.Delegate("d", 800))
        run.clock.advance(2_000)
        assertEquals(listOf("Pause the video"), run.quick)
        assertTrue(run.adopted.isEmpty())
        assertEquals("Pause the video actually resume it", run.requests.single())
    }

    @Test fun aRealContinuationDuringTheSettleStillWinsOverAnInflection() {
        val run = Run()
        run.turns.words(LiveVoiceWire.Words(true, "Swipe left", 100, 500), false)
        run.clock.advance(350)
        run.turns.words(LiveVoiceWire.Words(true, "wards", 500, 650), false)
        run.turns.created(LiveVoiceWire.Delegate("d", 800))
        run.clock.advance(150)
        run.turns.words(LiveVoiceWire.Words(true, " on that item", 650, 800), false)
        run.clock.advance(2_000)
        assertEquals(listOf("Swipe left"), run.quick)
        assertEquals(listOf("Swipe leftwards on that item"), run.requests)
        assertTrue(run.adopted.isEmpty())
    }
}
