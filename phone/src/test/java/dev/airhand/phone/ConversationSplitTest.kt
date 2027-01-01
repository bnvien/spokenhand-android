package dev.airhand.phone

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Each session is a separate remembered conversation, even if the planner carries context across a short gap.
 */
class ConversationSplitTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val key = MemoryKey(ByteArray(MemoryKey.SIZE) { it.toByte() })
    private val store = FakeArchiveStore()
    private val logs = mutableListOf<String>()
    private var tick = 0L
    private val nine = LocalDate.parse("2026-12-14").atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() + 9 * 3_600_000L
    private val jobs = mutableListOf<() -> Unit>()
    private val folds = mutableListOf<SessionTranscript.Fold>()
    private val deleted = mutableListOf<String>()
    private val archive = ConversationArchive({ ArchiveOpen.Ready(store, key) }, { true }, { fold ->
        folds += fold
        SessionTranscript.FoldReply("Summary of " + fold.entries.joinToString(" / ") { it.text }, emptyList(), emptyMap())
    }, { jobs += it }, now = { nine }, zone = { zone }, log = { logs += it }, ticks = { tick }, deleted = { deleted += it })

    private fun runJobs() { while (jobs.isNotEmpty()) jobs.removeAt(0)() }
    private fun transcript() = SessionTranscript(clock = { tick }, wall = { nine })
    private fun saved(t: SessionTranscript, session: Int): List<String> {
        val id = store.session(t.storeKey(session))?.id ?: return emptyList()
        return store.entries(id, Int.MIN_VALUE, Int.MAX_VALUE).map { key.open(it.body) }
    }
    private fun <T> withSummariser(block: () -> T): T {
        val was = ConversationSettings.summariser
        ConversationSettings.summariser = was.copy(model = was.model ?: "test")
        try { return block() } finally { ConversationSettings.summariser = was }
    }

    @Test fun twoSessionsFourMinutesApartAreTwoConversationsAndThePlannerKeepsTheFirst() {
        val thread = SessionThread()
        val t = thread.transcript
        t.grew = { archive.grew(t) }
        thread.resume(0, "live")
        t.owner("find a soup place near the lake")
        thread.begin(listOf("find a soup place near the lake"))
        thread.finished("Sopa Alta is open until ten.", emptyList(), null)
        t.airhand("Sopa Alta is a short walk away.")
        thread.pause(60_000)
        archive.ended(t)
        runJobs()
        // Four minutes later: the same carried conversation for the planner.
        thread.resume(60_000 + 4 * 60_000, "live")
        assertEquals(1, t.session())
        t.owner("and what time does the museum open")
        thread.begin(listOf("and what time does the museum open"))
        thread.finished("It opens at 8:30.", emptyList(), null)
        val block = checkNotNull(t.block()).text
        assertTrue("soup place" in block)
        assertTrue("museum open" in block)
        thread.pause(400_000)
        archive.ended(t)
        runJobs()
        // Two saved conversations, each with only its own words.
        assertEquals(2, store.sessions.size)
        val first = saved(t, 0)
        val second = saved(t, 1)
        assertEquals(listOf("find a soup place near the lake", "Sopa Alta is open until ten.", "Sopa Alta is a short walk away."), first)
        assertEquals(listOf("and what time does the museum open", "It opens at 8:30."), second)
        val list = checkNotNull(archive.list())
        assertEquals(2, list.size)
        // Each opens on its own.
        val texts = list.map { checkNotNull(archive.read(it.id)).joinToString("\n") }
        assertTrue(texts.single { "soup place" in it }.let { "museum" !in it })
        assertTrue(texts.single { "museum" in it }.let { "soup" !in it.lowercase() })
    }

    @Test fun theListIsOneEntryPerSessionNewestFirstWithItsOwnStartAndFirstLine() {
        val t = transcript()
        t.owner("first session words")
        t.airhand("an answer")
        archive.save(t.snapshot())
        tick += 4 * 60_000
        t.newSession()
        t.owner("second session words")
        archive.save(t.snapshot())
        val list = checkNotNull(archive.list())
        assertEquals(listOf("second session words", "first session words"), list.map { it.firstLine })
        assertEquals(listOf(nine + 4 * 60_000, nine), list.map { it.started })
        assertEquals(listOf(1, 2), list.map { it.entries })
        // Entries keep their number in the carried conversation: the second session starts at #3.
        assertEquals(listOf(3), store.entries(list[0].id, Int.MIN_VALUE, Int.MAX_VALUE).map { it.n })
    }

    @Test fun aSaveRunningAfterTheNextSessionBeganStillWritesTheEndedSessionUnderItsOwnKey() {
        val t = transcript()
        t.grew = { archive.grew(t) }
        t.owner("words of the first session")
        archive.ended(t)
        // The jobs have not run yet when the next session begins.
        t.newSession()
        tick += 60_000 + MemorySettings.saving.intervalMs
        t.owner("words of the second session")
        runJobs()
        assertEquals(listOf("words of the first session"), saved(t, 0))
        assertEquals(listOf("words of the second session"), saved(t, 1))
    }

    @Test fun aPrivateRequestInEitherSessionStaysOutOfEverySavedCopy() {
        val t = transcript()
        t.retracted = { archive.retracted(t.snapshots()) }
        t.owner("hello")
        t.airhand("Hi")
        t.request("text my sister I am late", 1)
        t.result("Sent to your sister.", 1)
        t.markPrivate(1)
        runJobs()
        archive.save(t.snapshot())
        assertEquals(listOf("hello", "Hi"), saved(t, 0))
        t.newSession()
        t.owner("what is the weather")
        t.airhand("Sunny")
        archive.save(t.snapshot())
        t.request("call my wife", 2)
        archive.save(t.snapshot())
        assertEquals(listOf("what is the weather", "Sunny", "call my wife"), saved(t, 1))
        t.markPrivate(2)
        runJobs()
        assertEquals(listOf("hello", "Hi"), saved(t, 0))
        assertEquals(listOf("what is the weather", "Sunny"), saved(t, 1))
        // The planner of the carried conversation still reads both private requests.
        val block = checkNotNull(t.block()).text
        assertTrue("text my sister" in block && "call my wife" in block)
    }

    @Test fun aRetractionReachingBackIntoTheEndedSessionRemovesTheRightRows() {
        val t = transcript()
        t.retracted = { archive.retracted(t.snapshots()) }
        t.owner("good morning")
        t.airhand("Morning")
        t.owner("text Lan that")
        archive.save(t.snapshot())
        assertEquals(3, saved(t, 0).size)
        t.newSession()
        // The owner's words just before the private request closed the first session; the request opens the second.
        t.request("I am on my way", 1)
        archive.save(t.snapshot())
        val rowsBefore = store.rows.size
        assertEquals(4, rowsBefore)
        t.markPrivate(1)
        runJobs()
        assertEquals(listOf("good morning", "Morning"), saved(t, 0))
        assertEquals(emptyList<String>(), saved(t, 1))
        assertNull(store.session(t.storeKey(1)))
        assertEquals(2, store.entryIndex.size)
    }

    @Test fun deletingOneSessionLeavesTheOtherAndNothingWritesItAgain() {
        val t = transcript()
        t.owner("museum in the first session")
        archive.save(t.snapshot())
        val stale = t.snapshot()
        t.newSession()
        t.owner("museum in the second session")
        archive.save(t.snapshot())
        val first = checkNotNull(archive.list()).single { it.firstLine == "museum in the first session" }
        assertTrue(archive.delete(first.id))
        assertEquals(listOf("museum in the second session"), checkNotNull(archive.list()).map { it.firstLine })
        // The live conversation is told, so it can be replaced: the planner forgets what the owner deleted.
        assertEquals(listOf(t.storeKey(0)), deleted)
        assertTrue(t.carries(deleted.single()))
        assertFalse(transcript().carries(deleted.single()))
        // A save that read the deleted session before the delete writes nothing.
        assertEquals(false, archive.save(stale))
        assertNull(store.session(t.storeKey(0)))
        assertEquals(1, store.indexRows())
        assertEquals(1, archive.recall(listOf("museum"), "", "", null).sessions)
    }

    @Test fun recallNamesEachSessionWithItsOwnDateAndNeverRepeatsWhatTheBlockCarries() {
        // An earlier, separate conversation.
        val old = SessionTranscript(clock = { tick }, wall = { nine - 86_400_000L })
        old.owner("the museum on Sunday was closed")
        archive.save(old.snapshot())
        val t = transcript()
        t.owner("the museum was called Casa Azul")
        repeat(80) { t.airhand("filler line $it " + "y".repeat(400)) }
        t.owner("the museum ticket was twelve euros")
        // Its save at the end is still queued when the recall comes: the recall saves the chain's sessions itself.
        archive.ended(t)
        tick += 4 * 60_000
        t.newSession()
        t.owner("and the museum shop")
        t.block()
        assertTrue(t.sentFrom() > 1)
        assertTrue(t.sentFrom() <= 82)
        val found = archive.recall(listOf("museum"), "", "", t)
        val text = checkNotNull(found.block)
        // Folded out of the block: recalled, from the first session, with that session's own date and time.
        assertTrue("Casa Azul" in text)
        // Still in the block word for word: not returned again, from either session of the chain.
        assertFalse("twelve euros" in text)
        assertFalse("museum shop" in text)
        val sessions = checkNotNull(EngineJson.read(text))["found"] as List<*>
        val chain = sessions.map { it as Map<*, *> }.single { "this_conversation" in it }
        assertTrue((chain["when"] as String).startsWith("2026-12-14 Mon 09:00-"))
        val earlier = sessions.map { it as Map<*, *> }.single { "this_conversation" !in it }
        assertTrue((earlier["when"] as String).startsWith("2026-12-13 Sun 09:00"))
    }

    @Test fun eachSessionsFinalSummaryReadsOnlyItsOwnWords() = withSummariser {
        val t = transcript()
        t.owner("plan saturday")
        t.airhand("museum it is")
        archive.ended(t)
        runJobs()
        assertEquals(listOf("plan saturday", "museum it is"), folds.single().entries.map { it.text })
        // A rolling summary that read both sessions is never saved with either.
        tick += 4 * 60_000
        t.newSession()
        t.owner("and sunday")
        t.airhand("the lake")
        val fold = checkNotNull(t.claimFold(ConversationSettings.budget.copy(verbatimBytes = 10, keepAfterFoldBytes = 10)))
        assertTrue(fold.entries.any { it.session == 1 })
        t.finishFold(fold, SessionTranscript.FoldReply("Both days planned.", emptyList(), emptyMap()))
        assertNull(t.snapshot(0).summary)
        assertNull(t.snapshot(1).summary)
        folds.clear()
        archive.ended(t)
        runJobs()
        val last = folds.single()
        assertNull(last.previous)
        assertEquals(listOf("and sunday", "the lake"), last.entries.map { it.text })
        val list = checkNotNull(archive.list())
        assertEquals(listOf("Summary of and sunday / the lake", "Summary of plan saturday / museum it is"),
            list.map { it.firstLine })
        // A later correction pass over the ended session that changes nothing keeps its summary.
        archive.retracted(t.snapshots())
        runJobs()
        assertEquals(list.map { it.firstLine }, checkNotNull(archive.list()).map { it.firstLine })
    }

    /** A second call saves the first one again, whose rolling summary had read only its beginning. */
    @Test fun aFinishedSummaryIsNotReplacedByTheEarlierRollingOne() = withSummariser {
        val t = transcript()
        t.retracted = { archive.retracted(t.snapshots()) }
        repeat(4) { t.owner("first call line $it") }
        val fold = checkNotNull(t.claimFold(ConversationSettings.budget.copy(verbatimBytes = 10, keepAfterFoldBytes = 10)))
        t.finishFold(fold, SessionTranscript.FoldReply("About its beginning.", emptyList(), emptyMap()))
        t.airhand("noted")
        t.request("the lake it is", 7)
        fun shown() = checkNotNull(archive.list()).single { it.id == store.session(t.storeKey(0))!!.id }.firstLine
        // While the call goes on, the rolling one is all there is.
        archive.save(t.snapshot())
        assertEquals("About its beginning.", shown())
        archive.ended(t)
        runJobs()
        val final = shown()
        assertTrue(final, "the lake it is" in final)
        tick += 4 * 60_000
        t.newSession()
        t.owner("what did we say")
        assertEquals("About its beginning.", t.snapshot(0).summary?.narrative)
        repeat(2) { archive.recall(listOf("lake"), "", "", t) }
        assertEquals(final, shown())
        // Made private: the finished one read it and goes. The rolling one had not.
        t.markPrivate(7)
        runJobs()
        assertEquals("About its beginning.", shown())
        assertFalse(saved(t, 0).any { "lake" in it })
        assertFalse(store.summaryIndex.values.any { key.word("lake") in it.split(' ') })
    }

    @Test fun theRollingSummaryIsSavedWithTheFirstSessionOnlyWhileItReadNothingElse() {
        val t = transcript()
        repeat(4) { t.owner("first session line $it") }
        val fold = checkNotNull(t.claimFold(ConversationSettings.budget.copy(verbatimBytes = 10, keepAfterFoldBytes = 10)))
        t.finishFold(fold, SessionTranscript.FoldReply("About the first session.", emptyList(), emptyMap()))
        assertEquals("About the first session.", t.snapshot(0).summary?.narrative)
        t.newSession()
        t.owner("second session line")
        assertNull(t.snapshot(1).summary)
        assertEquals("About the first session.", t.snapshot(0).summary?.narrative)
    }

    @Test fun aConversationSavedMergedBeforeThisStaysAsItWasReadableAndDeletable() {
        // 1.7.0 to 1.7.3 saved every session of a carried conversation under the conversation's bare key. Its rows hold
        // no session number, so it is left as one entry: nothing is split, moved or lost.
        val t = transcript()
        t.owner("museum before the break")
        tick += 4 * 60_000
        t.newSession()
        t.owner("museum after the break")
        val all = t.all()
        val merged = SessionTranscript.Snapshot(t.key, nine, all, null)
        assertEquals(true, archive.save(merged))
        // New saves of the same conversation go under per-session keys and never touch the merged row.
        archive.save(t.snapshot(0))
        archive.save(t.snapshot(1))
        val list = checkNotNull(archive.list())
        assertEquals(3, list.size)
        val legacy = list.single { it.entries == 2 }
        assertEquals("museum before the break", legacy.firstLine)
        assertEquals(2, checkNotNull(archive.read(legacy.id)).size)
        assertEquals(3, archive.recall(listOf("museum"), "", "", null).sessions.coerceAtMost(3))
        assertTrue(archive.delete(legacy.id))
        assertEquals(2, checkNotNull(archive.list()).size)
        // Its key is not one of the live conversation's sessions: deleting it does not replace the conversation.
        assertFalse(t.carries(deleted.single()))
    }
}
