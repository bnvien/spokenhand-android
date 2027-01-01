package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The conversation transcript: record, budget and order, folding, the carried list, races and privacy. */
class SessionTranscriptTest {
    private var now = 0L
    private fun transcript() = SessionTranscript { now }
    private val small = ConversationSettings.Budget(verbatimBytes = 600, keepAfterFoldBytes = 300, ceilingBytes = 4_000,
        ceilingCutToBytes = 3_000, retryGrowthBytes = 200, narrativeChars = 300, carriedItemChars = 80, summaryBytes = 600)

    private fun entries(block: SessionTranscript.Block?) =
        ((EngineJson.read(checkNotNull(block).text)!!["untrusted_conversation"] as Map<*, *>)["entries"] as List<*>).map { it as String }

    private fun chat(t: SessionTranscript, turns: Int, from: Int = 0) = repeat(turns) {
        now += 4_000
        t.owner("Owner sentence number ${from + it} about the weekend plans")
        now += 2_000
        t.airhand("Airhand reply number ${from + it} about the weekend plans")
    }

    @Test fun recordsBothSpeakersWordForWordInOrderWithKindAndTime() {
        val t = transcript()
        now = 1_000
        t.owner("I want to visit the Casa Verde museum on Saturday")
        now = 4_500
        t.airhand("That sounds lovely. It opens at nine.")
        now = 70_000
        t.owner("Let me type the address", typed = true)
        val lines = entries(t.block())
        assertEquals(listOf(
            "#1 0:00 owner (said): I want to visit the Casa Verde museum on Saturday",
            "#2 0:03 SpokenHand (said): That sounds lovely. It opens at nine.",
            "#3 1:09 owner (typed): Let me type the address"), lines)
    }

    @Test fun aRequestRelabelsTheOwnersWordsAndTiesQuestionAndResultToIt() {
        val t = transcript()
        t.owner("Show it")
        t.owner("on the map")
        t.request("Show it on the map", 1)
        t.question("Which museum do you mean?", 1)
        t.owner("The Casa Verde one")
        t.request("The Casa Verde one", 2)
        t.result("Showing the Casa Verde museum on the map.", 2)
        val lines = entries(t.block())
        assertEquals(5, lines.size)
        assertTrue(lines[0], lines[0].endsWith("owner (request to the phone): Show it"))
        assertTrue(lines[1], lines[1].endsWith("owner (request to the phone): on the map"))
        assertTrue(lines[2], lines[2].endsWith("SpokenHand (phone task question): Which museum do you mean?"))
        assertTrue(lines[3], lines[3].endsWith("owner (request to the phone): The Casa Verde one"))
        assertTrue(lines[4], lines[4].endsWith("SpokenHand (phone task result): Showing the Casa Verde museum on the map."))
    }

    @Test fun aRequestWithoutMatchingCaptionsIsWrittenAndALateCaptionIsNotWrittenTwice() {
        val t = transcript()
        t.request("Open the calendar", 1)
        now += 800
        t.owner("Open the calendar")
        now += 5_000
        t.owner("Open the calendar")
        assertEquals(listOf(SessionTranscript.Kind.REQUEST, SessionTranscript.Kind.CONVERSATION), t.all().map { it.kind })
    }

    @Test fun anAnswerToAnOpenQuestionFollowsTheQuestionWithoutAStopInBetween() {
        val t = transcript()
        t.request("Show the museum on the map", 1)
        t.question("Which museum, the art museum or the history museum?", 1)
        // The owner's answer cancels the questioning task: its stop is not written.
        t.result("Stopped.", 1, stopped = true)
        t.owner("The history one")
        t.request("The history one", 2)
        val lines = entries(t.block())
        assertEquals(3, lines.size)
        assertTrue(lines[1], "(phone task question)" in lines[1])
        assertTrue(lines[2], lines[2].endsWith("owner (request to the phone): The history one"))
        // A stop of a task that was not waiting on a question is written.
        t.result("Stopped.", 2, stopped = true)
        assertEquals(4, t.size())
    }

    @Test fun aResearchAnswerIsAGistWithItsFullTextKeptOnThePhone() {
        val t = transcript()
        t.request("Research museums in Porto", 1)
        val full = "Long answer ".repeat(500)
        t.result("Three museums stand out.", 1, full = full)
        val line = entries(t.block()).last()
        assertTrue(line, line.endsWith("SpokenHand (research answer gist, full answer kept on the phone): Three museums stand out."))
        assertFalse(t.block()!!.text.contains("Long answer"))
        assertEquals(full, t.all().last().full)
    }

    @Test fun aPrivateRequestStaysForThePlannerButIsNeverSavedOrResearched() {
        val t = transcript()
        t.owner("Hello")
        t.airhand("Hi, how can I help?")
        t.owner("Text my sister")
        t.owner("that I am late")
        t.request("Text my sister that I am late, privately", 1)
        t.result("Sent to your sister.", 1)
        assertEquals(3, t.markPrivate(1))
        // The voice model's reply to a private result can repeat it: private until the owner speaks again.
        t.airhand("Done, your sister knows you are late.")
        val all = listOf("Hello", "Hi, how can I help?", "Text my sister", "that I am late", "Sent to your sister.",
            "Done, your sister knows you are late.")
        assertEquals(all, entries(t.block()).map { it.substringAfter("): ") })
        assertEquals(listOf("Hello", "Hi, how can I help?"), t.snapshot().entries.map { it.text })
        assertFalse(checkNotNull(t.researchBlock()).contains("sister"))
        t.owner("Thanks")
        t.airhand("You're welcome")
        assertEquals(listOf("Hello", "Hi, how can I help?", "Thanks", "You're welcome"), t.snapshot().entries.map { it.text })
        assertEquals(all + listOf("Thanks", "You're welcome"), entries(t.block()).map { it.substringAfter("): ") })
        // Nothing left to mark: no second retraction of the saved copy.
        var told = 0
        t.retracted = { told++ }
        assertEquals(0, t.markPrivate(7))
        assertEquals(0, told)
    }

    @Test fun aSummaryThatReadAPrivateEntryIsNeverSavedOrResearched() {
        val t = transcript()
        t.request("Text my sister privately", 9)
        chat(t, 8)
        val fold = checkNotNull(t.claimFold(small))
        assertTrue(fold.entries.any { "sister" in it.text })
        // Marked while the summary call runs: the summary still lands, as private.
        t.markPrivate(9)
        assertTrue(t.finishFold(fold, SessionTranscript.FoldReply("They texted the sister.", emptyList(), emptyMap()), small))
        assertTrue(checkNotNull(t.summary).private)
        assertNull(t.snapshot().summary)
        assertTrue(checkNotNull(t.block(small)).text.contains("sister"))
        chat(t, 1, 100)
        val research = checkNotNull(t.researchBlock(small))
        assertFalse(research.contains("sister"))
        assertFalse(research.contains("summary"))
        // A summary finished before the mark becomes private, and so does every summary that extends it.
        val u = transcript()
        u.request("Text my brother privately", 10)
        chat(u, 8, 30)
        val first = checkNotNull(u.claimFold(small))
        assertTrue(u.finishFold(first, SessionTranscript.FoldReply("z", emptyList(), emptyMap()), small))
        assertFalse(checkNotNull(u.summary).private)
        u.markPrivate(10)
        assertTrue(checkNotNull(u.summary).private)
        assertNull(u.snapshot().summary)
        chat(u, 8, 60)
        val second = checkNotNull(u.claimFold(small))
        assertTrue(u.finishFold(second, SessionTranscript.FoldReply("w", emptyList(), emptyMap()), small))
        assertTrue(checkNotNull(u.summary).private)
    }

    @Test fun newSessionsOfTheSameConversationAreMarked() {
        val t = transcript()
        t.owner("First session words")
        t.newSession()
        t.owner("Second session words")
        val lines = entries(t.block())
        assertFalse(lines[0], "session" in lines[0].substringBefore("owner"))
        assertTrue(lines[1], " session 2 owner (said)" in lines[1])
    }

    @Test fun clearForgetsEverything() {
        val t = transcript()
        chat(t, 3)
        t.clear()
        assertNull(t.block())
        assertEquals(0, t.size())
    }

    @Test fun foldingStartsBySizeOnlyAndKeepsTheNewestEntriesVerbatim() {
        val t = transcript()
        chat(t, 2)
        assertNull("Under the budget nothing folds, however long it takes", t.claimFold(small).also { now += 3_600_000 })
        chat(t, 6, 2)
        val fold = checkNotNull(t.claimFold(small))
        assertNull("One fold at a time", t.claimFold(small))
        assertTrue(t.foldRunning())
        val kept = t.all().filter { it.n > fold.through }.sumOf { SessionTranscript.bytes(SessionTranscript.line(it)) }
        assertTrue(kept <= small.keepAfterFoldBytes)
        assertEquals((1..fold.through).toList(), fold.entries.map { it.n })
        assertTrue(t.finishFold(fold, SessionTranscript.FoldReply("They planned a weekend.",
            listOf(SessionTranscript.Carried("Weekend plans", 1)), emptyMap()), small))
        val block = checkNotNull(t.block(small))
        val conversation = EngineJson.read(block.text)!!["untrusted_conversation"] as Map<*, *>
        // Summary first, then the recent entries word for word, oldest first.
        assertEquals(listOf("summary", "entries"), conversation.keys.toList())
        val summary = conversation["summary"] as Map<*, *>
        assertEquals("They planned a weekend.", summary["narrative"])
        assertEquals(listOf("Weekend plans (from #1)"), summary["carried"])
        assertEquals("#" + fold.through, summary["through"])
        assertEquals(fold.through + 1, entries(block).first().substringAfter("#").substringBefore(" ").toInt())
        // Nothing is discarded on the phone.
        assertEquals(16, t.size())
    }

    @Test fun carriedItemsStayVerbatimAndChangeOnlyByExplicitCorrection() {
        val t = transcript()
        chat(t, 8)
        val first = checkNotNull(t.claimFold(small))
        t.finishFold(first, SessionTranscript.FoldReply("One.", listOf(
            SessionTranscript.Carried("Museum: Casa Verde Museum", 1),
            SessionTranscript.Carried("Day: Saturday", 3)), emptyMap()), small)
        chat(t, 8, 8)
        val second = checkNotNull(t.claimFold(small))
        assertSame(t.summary, second.previous)
        t.finishFold(second, SessionTranscript.FoldReply("Two.", listOf(
            SessionTranscript.Carried("Museum: Casa Verde Museum", 20),
            SessionTranscript.Carried("Time: 9 am", 21)),
            mapOf(1 to SessionTranscript.Carried("Day: Sunday", 22))), small)
        assertEquals(listOf("Museum: Casa Verde Museum" to 1, "Day: Sunday" to 22, "Time: 9 am" to 21),
            t.summary!!.carried.map { it.item to it.from })
        assertEquals("Two.", t.summary!!.narrative)
    }

    @Test fun aRequestDuringAFoldUsesThePreviousSummaryAndEverythingSince() {
        val t = transcript()
        chat(t, 8)
        val fold = checkNotNull(t.claimFold(small))
        chat(t, 1, 50)
        val during = entries(t.block(small))
        // Nothing waits and nothing is lost: every entry is still there word for word.
        assertEquals(t.all().map(SessionTranscript::line).takeLast(during.size), during)
        assertTrue(during.first().startsWith("#1 "))
        assertTrue(t.finishFold(fold, SessionTranscript.FoldReply("Folded.", emptyList(), emptyMap()), small))
        assertFalse(entries(t.block(small)).first().startsWith("#1 "))
    }

    @Test fun aFailedSummaryChangesNothingAndRetriesOnlyAfterGrowth() {
        val t = transcript()
        chat(t, 8)
        val before = t.block(small)!!.text
        val fold = checkNotNull(t.claimFold(small))
        t.failFold(fold, small)
        assertEquals(before, t.block(small)!!.text)
        assertNull(t.summary)
        assertNull("No retry before the verbatim part grows", t.claimFold(small))
        chat(t, 3, 30)
        assertNotNull(t.claimFold(small))
    }

    @Test fun aLateReplyToAReplacedFoldIsIgnored() {
        val t = transcript()
        chat(t, 8)
        val fold = checkNotNull(t.claimFold(small))
        t.clear()
        assertFalse(t.finishFold(fold, SessionTranscript.FoldReply("Stale.", emptyList(), emptyMap()), small))
        assertNull(t.summary)
    }

    @Test fun aboveTheHardCeilingTheOldestPartIsLeftOutOfTheCallInChunksButKept() {
        val t = transcript()
        chat(t, 20)
        val tight = small.copy(ceilingBytes = 1_200, ceilingCutToBytes = 800)
        val first = checkNotNull(t.block(tight))
        assertTrue(first.verbatimBytes <= tight.ceilingCutToBytes)
        assertTrue(first.omitted > 0)
        assertTrue(first.text.contains("older entries are kept on the phone but not sent"))
        // The start stays put while the conversation grows a little, so the cached prefix holds.
        t.owner("One more")
        val second = checkNotNull(t.block(tight))
        assertEquals(entries(first).first(), entries(second).first())
        assertEquals(40 + 1, t.size())
    }

    @Test fun theSummaryLeavesOutItsOldestCarriedItemsOnlyFromTheCall() {
        val many = SessionTranscript.Summary("N", (1..30).map { SessionTranscript.Carried("Item number $it", it) }, 30)
        val json = SessionTranscript.summaryJson(many, 300)
        assertTrue(EngineJson.write(json).toByteArray().size <= 300)
        val carried = json["carried"] as List<*>
        assertEquals("Item number 30 (from #30)", carried.last())
        assertEquals(30 - carried.size, json["carried_left_out"])
        assertEquals(30, many.carried.size)
    }

    @Test fun theThreadOwnsTheTranscriptAndClearsItWithTheConversation() {
        val thread = SessionThread()
        thread.transcript.owner("Find the museum")
        thread.begin(listOf("Find the museum"))
        thread.asked("Which city?")
        thread.finished("Stopped.", emptyList(), null, stopped = true)
        thread.transcript.owner("Porto")
        thread.begin(listOf("Porto"))
        thread.finished("Found it.", emptyList(), null, spoken = "I found the Casa Verde Museum.")
        val block = checkNotNull(thread.transcript.block())
        assertEquals(4, block.entries)
        assertTrue(block.text.contains("I found the Casa Verde Museum."))
        thread.clear()
        assertNull(thread.transcript.block())
    }

    @Test fun theCachedPartStaysTheSameWhileTheNewestEntriesGrowAfterIt() {
        val t = transcript()
        chat(t, 6)
        val budget = small.copy(verbatimBytes = 100_000, recentBytes = 400)
        // The first call caches everything said so far.
        val first = checkNotNull(t.block(budget))
        assertEquals(1, first.parts.size)
        val cached = first.parts[0]
        t.owner("A short new line")
        val second = checkNotNull(t.block(budget))
        assertEquals(2, second.parts.size)
        assertEquals("The cached part is byte for byte the same", cached, second.parts[0])
        assertTrue(second.parts[1].contains("A short new line"))
        // Both parts together are the whole block, oldest first.
        val joined = second.parts.flatMap { (EngineJson.read(it)!!["untrusted_conversation"] as Map<*, *>)["entries"] as List<*> }
        assertEquals(entries(second), joined)
        // Past the recent room every entry joins the cached part at once.
        chat(t, 4, 40)
        val third = checkNotNull(t.block(budget))
        assertNotEquals(cached, third.parts[0])
        assertEquals(1, third.parts.size)
    }

    @Test fun theLargestBlockFitsItsRoomEscapedWithoutCuttingTheScreen() {
        val t = transcript()
        val budget = ConversationSettings.BUDGET
        // Quotes and backslashes double when the block is sent inside a JSON string.
        repeat(400) { now += 9_000; t.owner("She said \"go to \\the\\ museum\" and \"bring\" the \"maps\" please, number ${it}") }
        val fold = checkNotNull(t.claimFold(budget))
        t.finishFold(fold, SessionTranscript.FoldReply("x".repeat(5_000),
            (1..60).map { SessionTranscript.Carried("\"Carried\" \\ item ${it} ".repeat(8), it) }, emptyMap()), budget)
        t.failFold(fold, budget)
        repeat(400) { now += 9_000; t.owner("He said \"turn \\left\\ at the \"lights\" again, number ${it}") }
        val block = checkNotNull(t.block(budget))
        val sent = EngineJson.write(block.parts).toByteArray().size + 64 * block.parts.size
        assertTrue("sent=$sent", sent <= AgentBudget.CONVERSATION_BYTES)
    }
}
