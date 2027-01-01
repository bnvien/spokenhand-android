package dev.airhand.phone

import java.io.File
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Saved conversations are locked again when the phone locks, with a fake Keystore and a fake lock signal. */
class ConversationLockTest {
    /** One opening of the lasting [disk]: like a closed database, it refuses everything after [close]. */
    private class Door(private val disk: FakeArchiveStore, val key: MemoryKey) : ArchiveStore by disk {
        var closed = false
        var inside: (() -> Unit)? = null
        var breakRetraction = false
        private fun <T> open(block: () -> T): T { check(!closed) { "closed" }; return block() }
        override fun <T> transaction(block: () -> T): T = open { block().also { inside?.invoke(); check(!closed) } }
        override fun session(key: String) = open { disk.session(key) }
        override fun sessions() = open { disk.sessions() }
        override fun deleteEntries(session: Long, numbers: Collection<Int>) =
            open { check(!breakRetraction) { "disk" }; disk.deleteEntries(session, numbers) }
        override fun searchEntries(words: List<String>, from: Long?, to: Long?, limit: Int, every: Boolean) =
            open { inside?.invoke(); check(!closed); disk.searchEntries(words, from, to, limit, every) }
        override fun close() { closed = true }
    }

    private class FakeLock : PhoneLock {
        @Volatile var locked = false
        @Volatile var screenOn = true
        @Volatile var code = true
        override fun locked() = locked
        override fun keep() = DeviceLock.keep(locked, screenOn, code)
    }

    private val raw = ByteArray(MemoryKey.SIZE) { (it * 3 + 1).toByte() }
    private val disk = FakeArchiveStore()
    private val doors = mutableListOf<Door>()
    private val phone = FakeLock()
    private val logs = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val jobs = mutableListOf<() -> Unit>()
    private var on = true
    private var tick = 0L
    private val wall = 1_797_000_000_000L
    private var erased = 0
    private var live: SessionTranscript? = null
    private var prepare: (Door) -> Unit = {}
    private val folder = kotlin.io.path.createTempDirectory("lock-test").toFile().also { it.deleteOnExit() }
    private val notes = RetractionFile(folder)
    private val calls = mutableListOf<SessionTranscript.Fold>()
    private var answer: () -> String = { "They chose the museum." }

    /** The Keystore: opens the same key every time, never while the phone is locked. */
    private fun keystore(): ArchiveOpen {
        if (phone.locked) return ArchiveOpen.Unavailable("locked", true)
        val key = MemoryKey(raw)
        return ArchiveOpen.Ready(Door(disk, key).also { doors += it; prepare(it) }, key)
    }
    private fun process(summaries: Boolean = false) = ConversationArchive(::keystore, { on },
        if (summaries) { fold -> calls += fold; SessionTranscript.FoldReply(answer(), emptyList(), emptyMap()) } else null,
        { jobs += it }, { erased++; true }, now = { wall }, zone = { ZoneOffset.UTC }, log = { logs += it }, ticks = { tick },
        lock = phone, retractions = notes, live = { live })
    private var archive = process()

    private fun transcript() = SessionTranscript(clock = { tick }, wall = { wall }).also { t ->
        t.grew = { archive.grew(t) }
        t.retracted = { archive.retracted(t.snapshots()) }
    }
    private fun runJobs() { while (jobs.isNotEmpty()) jobs.removeAt(0)() }
    private fun lockPhone() { phone.screenOn = false; phone.locked = true; archive.lockChanged() }
    private fun unlockPhone() { phone.screenOn = true; phone.locked = false; archive.lockChanged() }
    private val reader = MemoryKey(raw)
    private fun saved() = disk.rows.values.sortedWith(compareBy({ it.session }, { it.e.n })).map { reader.open(it.e.body) }
    private fun recall(vararg words: String) = archive.recall(words.toList(), "", "", null)
    private fun withSummaries(test: () -> Unit) {
        val was = ConversationSettings.summariser
        ConversationSettings.summariser = was.copy(model = was.model ?: "test")
        archive = process(summaries = true)
        try { test() } finally { ConversationSettings.summariser = was }
    }

    @Test fun lockingDropsTheKeyAndTheNextUseAfterUnlockOpensItAgain() {
        val t = transcript()
        t.owner("the museum in the old town")
        runJobs()
        val first = doors.single()
        assertFalse(first.closed || first.key.wiped)
        lockPhone()
        assertTrue(first.closed && first.key.wiped)
        assertThrows(IllegalStateException::class.java) { first.key.seal("x") }
        assertThrows(IllegalStateException::class.java) { first.key.word("x") }
        // The Conversations page, a recall and a deletion while locked: refused, nothing opened, nothing erased.
        assertNull(archive.list())
        assertEquals(ConversationArchive.LOCKED, archive.unavailable)
        assertNull(archive.read(1))
        val refused = recall("museum")
        assertNull(refused.block)
        assertTrue("Try again" in refused.status)
        assertFalse(archive.deleteAll())
        assertFalse(archive.delete(disk.sessions.keys.first()))
        assertEquals(0, erased)
        assertEquals(1, doors.size)
        // The same archive, as the page holds it: it works after the unlock without a new process.
        unlockPhone()
        assertEquals("the museum in the old town", checkNotNull(archive.list()).single().firstLine)
        assertNull(archive.unavailable)
        assertEquals(1, recall("museum").sessions)
        assertEquals(2, doors.size)
        assertFalse(doors.last().closed)
    }

    @Test fun unsavedWordsAreSavedWithTheOpenKeyBeforeItGoes() {
        val t = transcript().also { live = it }
        t.owner("first words")
        runJobs()
        t.airhand("said within the same minute")
        assertEquals(1, disk.rows.size)
        // The phone is locked already when the signal arrives: the Keystore would refuse, the open key is enough.
        lockPhone()
        assertEquals(listOf("first words", "said within the same minute"), saved())
        assertEquals(1, doors.size)
        assertTrue(doors.single().closed && doors.single().key.wiped)
        // Nothing new: the next lock doesn't open the store to write the same words.
        unlockPhone()
        phone.screenOn = false
        archive.lockChanged()
        assertEquals(1, doors.size)
    }

    @Test fun wordsAndSessionsThatArriveWhileLockedAreSavedAfterTheUnlock() {
        val t = transcript()
        t.owner("before the lock")
        runJobs()
        lockPhone()
        tick += MemorySettings.saving.intervalMs
        t.airhand("while locked")
        runJobs()
        archive.ended(t)
        runJobs()
        // Another conversation begins and the old one's memory is cleared: its words still wait.
        t.clear()
        val u = transcript()
        u.owner("a second conversation")
        archive.now(u.snapshot())
        u.clear()
        runJobs()
        assertEquals(listOf("before the lock"), saved())
        assertEquals(1, doors.size)
        unlockPhone()
        assertEquals(listOf("before the lock", "while locked", "a second conversation"), saved())
    }

    @Test fun waitingWordsAreSavedByTheNextUseWhenTheUnlockSignalNeverComes() {
        lockPhone()
        val t = transcript()
        t.owner("the museum while locked")
        archive.ended(t)
        runJobs()
        phone.locked = false
        phone.screenOn = true
        assertEquals(1, recall("museum").sessions)
    }

    @Test fun waitingWordsAreLookedAtAgainUntilThePhoneIsUnlocked() {
        val t = transcript()
        t.owner("the museum while locked")
        lockPhone()
        archive.ended(t)
        runJobs()
        val timers = mutableListOf<() -> Unit>()
        val watch = LockWatch({ it() }, { ms, look -> assertEquals(LockWatch.AGAIN_MS, ms); timers += look },
            { phone.locked && phone.screenOn && archive.waits() }) { archive.lockChanged() }
        // Screen off: nothing runs until it goes on.
        watch.signal()
        assertEquals(0, timers.size)
        phone.screenOn = true
        watch.signal()
        watch.signal()
        assertEquals(1, timers.size)
        timers.removeAt(0)()
        assertEquals(1, timers.size)
        assertTrue(saved().isEmpty())
        // Unlocked without a broadcast: the next look saves, and there is no more to look for.
        phone.locked = false
        timers.removeAt(0)()
        assertEquals(listOf("the museum while locked"), saved())
        assertEquals(0, timers.size)
    }

    @Test fun aQueuedSessionIsSavedByTheLockBeforeItsJobRuns() {
        val t = transcript()
        t.owner("hello")
        runJobs()
        t.airhand("the last words")
        archive.ended(t)
        // The background worker is busy: the lock saves the ended session itself.
        lockPhone()
        assertEquals(listOf("hello", "the last words"), saved())
        runJobs()
        assertEquals(1, doors.size)
    }

    @Test fun aRetractionWhileLockedIsNotedAndAppliedBeforeAnythingIsRecalled() {
        val t = transcript()
        t.owner("hello museum")
        t.airhand("Hi")
        t.request("call the bank about my card", 4)
        archive.save(t.snapshot())
        assertEquals(3, disk.rows.size)
        lockPhone()
        t.markPrivate(4)
        runJobs()
        assertEquals(3, disk.rows.size)
        val note = File(folder, "conversations.retracted").readText()
        assertFalse("bank" in note)
        assertEquals(setOf(3), notes.read()[t.storeKey()])
        // The process dies here: a new one, with no memory of the retraction, still deletes it first.
        archive = process()
        phone.locked = false
        phone.screenOn = true
        assertEquals("Recall found nothing in saved conversations.", recall("bank", "card").status)
        assertEquals(listOf("hello museum", "Hi"), saved())
        assertEquals(2, disk.entryIndex.size)
        assertTrue(notes.read().isEmpty())
        assertTrue("Conversation memory deleted rows=1 reason=retracted_while_locked" in logs)
    }

    @Test fun aRetractionWhileLockedHoldsWithTheSwitchOffAndForAWholeSession() {
        val t = transcript()
        t.request("a private thing", 1)
        archive.save(t.snapshot())
        lockPhone()
        on = false
        t.markPrivate(1)
        runJobs()
        phone.locked = false
        phone.screenOn = true
        assertEquals(0, checkNotNull(archive.list()).size)
        assertTrue(disk.rows.isEmpty() && disk.sessions.isEmpty() && disk.entryIndex.isEmpty())
    }

    @Test fun nothingIsRecalledWhileARetractionCannotBeApplied() {
        val t = transcript()
        t.owner("hello museum")
        t.airhand("Hi")
        t.request("call the bank", 4)
        archive.save(t.snapshot())
        lockPhone()
        t.markPrivate(4)
        runJobs()
        prepare = { it.breakRetraction = true }
        unlockPhone()
        assertNull(recall("bank").block)
        assertNull(archive.list())
        assertEquals("retraction_failed", archive.unavailable)
        assertTrue(doors.drop(1).all { it.closed && it.key.wiped })
        prepare = {}
        assertEquals("Recall found nothing in saved conversations.", recall("bank").status)
        assertEquals(1, recall("museum").sessions)
    }

    @Test fun aRecallRunningWhenThePhoneLocksFinishesAndThenTheKeyGoes() {
        val t = transcript()
        t.owner("the museum")
        runJobs()
        val door = doors.single()
        val inside = CountDownLatch(1)
        val go = CountDownLatch(1)
        door.inside = { inside.countDown(); go.await(5, TimeUnit.SECONDS) }
        var found: ConversationArchive.Recalled? = null
        val running = thread { found = recall("museum") }
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        lockPhone()
        assertFalse(door.closed || door.key.wiped)
        assertNull(archive.list())
        door.inside = null
        go.countDown()
        running.join(5_000)
        assertEquals(1, checkNotNull(found).sessions)
        assertTrue(door.closed && door.key.wiped)
        assertFalse(logs.any { "failed" in it })
    }

    @Test fun aSaveRunningWhenThePhoneLocksFinishesWhole() {
        archive.save(transcript().apply { owner("one") }.snapshot())
        val door = doors.single()
        val inside = CountDownLatch(1)
        val go = CountDownLatch(1)
        door.inside = { door.inside = null; inside.countDown(); go.await(5, TimeUnit.SECONDS) }
        val t = transcript().apply { grew = null; owner("two"); airhand("three") }
        var done: Boolean? = null
        val saving = thread { done = archive.save(t.snapshot()) }
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        val locking = thread { lockPhone() }
        Thread.sleep(50)
        assertFalse(door.key.wiped)
        go.countDown()
        saving.join(5_000)
        locking.join(5_000)
        assertEquals(true, done)
        assertEquals(listOf("one", "two", "three"), saved())
        assertTrue(door.closed && door.key.wiped)
    }

    @Test fun screenOffBeforeTheLockKeepsWorkingButKeepsNoKey() {
        val t = transcript().also { live = it }
        t.owner("before")
        runJobs()
        phone.screenOn = false
        archive.lockChanged()
        assertTrue(doors.single().key.wiped)
        // The lock is set to come later: a save still opens the store, and closes it at once.
        t.airhand("in the delay")
        assertEquals(true, archive.save(t.snapshot()))
        assertEquals(2, doors.size)
        assertTrue(doors.last().closed && doors.last().key.wiped)
        // Then the phone locks without a word to any app: refused, and nothing was left open.
        phone.locked = true
        t.owner("after the lock")
        assertNull(archive.save(t.snapshot()))
        assertEquals(2, doors.size)
        unlockPhone()
        assertEquals(listOf("before", "in the delay", "after the lock"), saved())
    }

    @Test fun withoutALockCodeTheKeyStays() {
        phone.code = false
        archive.save(transcript().apply { owner("hello") }.snapshot())
        phone.screenOn = false
        archive.lockChanged()
        assertFalse(doors.single().closed)
        assertNotNull(archive.list())
        assertEquals(1, doors.size)
    }

    @Test fun aLockWhoseSignalNeverComesDropsTheKeyAtTheNextUse() {
        val t = transcript().also { live = it }
        t.owner("first")
        runJobs()
        t.airhand("second")
        phone.locked = true
        assertNull(archive.list())
        assertTrue(doors.single().closed && doors.single().key.wiped)
        assertEquals(listOf("first", "second"), saved())
    }

    @Test fun theKeyStaysOnlyUnlockedWithTheScreenOnOrNoCode() {
        assertTrue(DeviceLock.keep(locked = false, screenOn = true, code = true))
        assertTrue(DeviceLock.keep(locked = false, screenOn = false, code = false))
        assertFalse(DeviceLock.keep(locked = false, screenOn = false, code = true))
        for (screen in listOf(true, false)) for (code in listOf(true, false))
            assertFalse(DeviceLock.keep(locked = true, screenOn = screen, code = code))
    }

    @Test fun aSummaryFinishedWhileLockedIsSavedAfterTheUnlockWithoutASecondCall() = withSummaries {
        val t = transcript()
        t.owner("plan saturday")
        answer = { lockPhone(); "They chose the museum." }
        archive.ended(t)
        runJobs()
        assertNull(disk.sessions.values.single().summary)
        unlockPhone()
        runJobs()
        assertEquals("They chose the museum.", checkNotNull(archive.list()).single().firstLine)
        assertEquals(1, calls.size)
    }

    /** The call ends on a phone that is locked already. */
    @Test fun aCallThatEndsLockedIsSummedUpAtOnceAndSavedWithTheUnlock() = withSummaries {
        lockPhone()
        val t = transcript()
        t.owner("plan saturday")
        archive.ended(t)
        runJobs()
        assertEquals(1, calls.size)
        assertTrue("nothing is opened or saved while locked", doors.isEmpty() && disk.sessions.isEmpty() && archive.waits())
        assertFalse(logs.any { "museum" in it || "saturday" in it })
        unlockPhone()
        runJobs()
        assertEquals("They chose the museum.", checkNotNull(archive.list()).single().firstLine)
        assertEquals("never asked twice", 1, calls.size)
        assertFalse(archive.waits())
    }

    /** About three requests' worth of words. */
    private fun long() = transcript().also { t ->
        val room = ConversationSettings.budget.verbatimBytes
        repeat(5) { t.owner("part $it " + "word ".repeat(room / 10)) }
    }

    @Test fun aLongCallIsSummedUpInAllItsPartsThoughThePhoneLocks() = withSummaries {
        val t = long()
        archive.ended(t)
        answer = { if (calls.size == 1) lockPhone(); "Part ${calls.size}." }
        runJobs()
        val asked = calls.size
        assertTrue("$asked", asked > 1)
        assertEquals("each entry once", 5, calls.sumOf { it.entries.size })
        unlockPhone()
        runJobs()
        assertEquals(asked, calls.size)
        assertEquals("Part $asked.", checkNotNull(archive.list()).single().firstLine)
    }

    @Test fun madePrivateOrSwitchedOffOnALockedPhoneEndsTheSummary() = withSummaries {
        for (end in listOf<(SessionTranscript) -> Unit>({ it.markPrivate(7) }, { on = false })) {
            calls.clear()
            logs.clear()
            val t = long()
            t.request("call the bank", 7)
            lockPhone()
            archive.ended(t)
            answer = { end(t); assertFalse(calls.last().stands()); "They called the bank." }
            runJobs()
            assertEquals("no further part goes out", 1, calls.size)
            assertTrue("Conversation memory summary dropped reason=retracted" in logs)
            unlockPhone()
            runJobs()
            assertFalse(disk.summaryIndex.values.any { reader.word("bank") in it.split(' ') })
            on = true
        }
    }

    /** Hung up while a file is read. The result comes after the end of the call, when nobody takes it any more. */
    @Test fun hangingUpOnAPrivateRequestKeepsItOutOfTheSummaryAndOfWhatIsSaved() = withSummaries {
        val words = "what flower is in my garden notes"
        val seal = object : Sealer, RecordSeal {
            override fun seal(plain: ByteArray) = plain
            override fun open(sealed: ByteArray) = sealed
        }
        for (locked in listOf(false, true)) for (private in listOf(true, false)) {
            val case = "locked=$locked private=$private"
            calls.clear()
            val thread = SessionThread()
            val t = thread.transcript
            t.grew = { archive.grew(t) }
            t.retracted = { archive.retracted(t.snapshots()) }
            fun saved() = disk.entries(checkNotNull(disk.session(t.storeKey())).id, 1, 99).map { reader.open(it.body) }
            thread.resume(0, "same")
            t.owner("plan saturday")
            t.airhand("The museum.")
            thread.begin(listOf(words))
            val step = Decision(if (private) Act.ReadFile("f") else Act.Wait, "Looking")
            val planner = object : Brain {
                override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) = step
            }
            val context = AgentContext(words, planner, null, PersonalMemory(File(folder, "facts"), seal, { false }) { emptyList() }, null, thread, false)
            context.planner(SessionActions(), SessionRecorder(folder, seal, { false }, "t", background = {}), null)
                .next(words, ChatScreen.view(), emptyList(), emptyList(), AccessWindow.agent({ 0L }) { true }, "run")
            assertEquals(case, private, context.privateRequest)
            archive.save(t.snapshot())
            assertTrue(case, words in saved())
            if (locked) lockPhone()
            // As PhoneService ends a call.
            context.hungUp()
            thread.pause(1)
            archive.ended(t)
            runJobs()
            assertEquals(case, if (private) listOf("plan saturday", "The museum.") else listOf("plan saturday", "The museum.", words), calls.single().entries.map { it.text })
            // The held result: there is no request any more that it could belong to.
            assertEquals(case, 0, thread.drop("You wrote marigold."))
            if (locked) unlockPhone()
            runJobs()
            assertEquals(case, !private, words in saved())
            assertFalse(case, saved().any { "marigold" in it })
            assertTrue("the planner of this conversation still knows it", words in checkNotNull(t.block()).text)
        }
        val end = AppSource.text("PhoneService").substringAfter("agentRun?.context?.hungUp()", "")
        assertTrue("before the thread lets go of the request", end.trimStart().startsWith("memory.thread.pause("))
    }

    @Test fun aSummaryTheLockPreventedIsMadeAfterTheUnlock() = withSummaries {
        // Locked, and no credential was lent: as before, it waits for the unlock.
        lockPhone()
        val t = transcript()
        t.owner("plan saturday")
        answer = { error("locked") }
        archive.ended(t)
        runJobs()
        assertEquals(1, calls.size)
        answer = { "They chose the museum." }
        unlockPhone()
        runJobs()
        assertEquals("They chose the museum.", checkNotNull(archive.list()).single().firstLine)
        calls.removeAt(0)
        // The screen went off during the call and it failed: one more try after the unlock.
        val u = transcript()
        u.owner("plan sunday")
        answer = { lockPhone(); error("closed") }
        archive.ended(u)
        runJobs()
        assertEquals(2, calls.size)
        answer = { "They chose the lake." }
        unlockPhone()
        runJobs()
        assertEquals(3, calls.size)
        assertTrue(checkNotNull(archive.list()).any { it.firstLine == "They chose the lake." })
    }

    @Test fun aWaitingSummaryThatReadARetractedEntryIsNotSaved() = withSummaries {
        val t = transcript()
        t.owner("hello")
        t.airhand("Hi")
        t.request("call the bank", 2)
        answer = { lockPhone(); "They called the bank." }
        archive.ended(t)
        runJobs()
        t.markPrivate(2)
        runJobs()
        unlockPhone()
        runJobs()
        assertEquals(listOf("hello", "Hi"), saved())
        assertFalse(disk.summaryIndex.values.any { reader.word("bank") in it.split(' ') })
    }

    @Test fun deletedOrForgottenWordsThatWereWaitingAreNotSaved() {
        val t = transcript()
        t.owner("museum")
        runJobs()
        lockPhone()
        tick += MemorySettings.saving.intervalMs
        t.airhand("more")
        val u = transcript()
        u.owner("forget this")
        runJobs()
        archive.discard(u.storeKey())
        phone.locked = false
        phone.screenOn = true
        assertTrue(archive.deleteAll())
        archive.lockChanged()
        runJobs()
        assertTrue(disk.rows.isEmpty())
        assertFalse(archive.save(t.snapshot()) == true)
        assertEquals(0, erased)
    }

    @Test fun anOlderSnapshotSavedLateDoesNotUndoANewerOne() {
        val t = transcript()
        t.owner("one")
        val old = t.snapshot()
        t.airhand("two")
        assertEquals(true, archive.save(t.snapshot()))
        assertEquals(true, archive.save(old))
        assertEquals(listOf("one", "two"), saved())
        // Registered late, it doesn't wait for ever either.
        archive.now(old)
        runJobs()
        assertFalse(archive.waits())
        assertEquals(listOf("one", "two"), saved())
    }

    @Test fun retractionNotesSurviveAndNeverMakeAStoreFolder() {
        val file = RetractionFile(folder)
        file.add("a:0", setOf(3, 1))
        file.add("a:0", setOf(5))
        file.add("b:1", setOf(2))
        assertEquals(mapOf("a:0" to setOf(1, 3, 5), "b:1" to setOf(2)), RetractionFile(folder).read())
        file.clear()
        assertTrue(RetractionFile(folder).read().isEmpty())
        val none = File(folder, "no-store")
        RetractionFile(none).add("a:0", setOf(1))
        assertFalse(none.exists())
    }

    @Test fun wipingAKeyClearsItsBytesAndLeavesTheCallersAlone() {
        val mine = raw.clone()
        val key = MemoryKey(mine)
        val sealed = key.seal("hello")
        assertFalse(key.wiped)
        key.wipe()
        assertTrue(key.wiped)
        assertThrows(Exception::class.java) { key.open(sealed) }
        assertTrue(mine.contentEquals(raw))
        assertEquals("hello", MemoryKey(raw).open(sealed))
    }
}
