package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/**
 * One conversation for each session. Each test documents
 * what the code does today. Tests named ...Finding pin a behaviour that is known as a problem; flip them
 * when it is fixed.
 */
class SessionThreadRecheckTest {
    @get:org.junit.Rule val folder = org.junit.rules.TemporaryFolder()
    private fun area(i: Int) = listOf(65, i * 95, 935, i * 95 + 80)
    private fun page(app: String, title: String, vararg lines: String) = ScreenView("lab." + app.lowercase().replace(' ', '.'), app,
        listOf(ScreenItem(1, "heading", title, area = area(1))) +
            lines.mapIndexed { i, t -> ScreenItem(i + 2, "text", t, area = area(i + 2)) })
    private fun all(thread: SessionThread) = thread.text()?.levels.orEmpty().joinToString("\n")
    private fun oneTurn(thread: SessionThread, words: String) {
        thread.begin(listOf(words)); thread.finished("Done.", emptyList(), null)
    }

    // ---- 1. Forgetting anything clears the whole conversation, as start over does.

    /** A reset as PhoneService.restartConversation does it: a fresh memory; PhoneApp clears the discarded thread. */
    private fun reset(memory: SessionMemory) = memory.next(SessionThread()).also { memory.thread.clear() }

    private fun sent(memory: SessionMemory, run: String, receipt: String?) {
        val send = ActionFacts("Lab Chat", AgentGate.Kind.SEND, "Send", listOf("Mai Tran"), listOf("Door code is 4417"), emptyList())
        val owner = listOf("Text my wife the door code")
        assertNull(memory.actions.begin(send, run, owner))
        memory.actions.outcome(send, run, owner, receipt)
    }

    @Test fun forgettingClearsTheThreadAndTheRecordOfActions() {
        val memory = SessionMemory()
        val thread = memory.thread
        thread.resume(0)
        sent(memory, "personal", "Sent")
        val words = "What did you just send?"
        thread.begin(listOf(words)); thread.finished("Sent to Mai Tran.", emptyList(), null)
        assertTrue(all(thread), "Mai Tran" in all(thread))
        // PersonalMemory.delete -> PhoneApp.resetConversation -> PhoneService.restartConversation (also start over).
        val fresh = reset(memory)
        assertNull(thread.text())
        assertNull(fresh.thread.text())
        assertNull(fresh.actions.last())
    }

    @Test fun forgettingAnAddressOrAPersonLeavesNothingInTheThread() {
        // Was ...Finding: the street as Maps showed it and a surname said alone survived the scrub.
        val memory = SessionMemory()
        val thread = memory.thread
        thread.resume(0)
        thread.begin(listOf("Navigate home"))
        thread.finished("Directions to 12 Oak Street are on screen.", emptyList(),
            page("Lab Maps", "Directions", "12 Oak Street", "Springfield · 20 min"))
        thread.begin(listOf("Text Ms Nguyen that I am on my way"))
        thread.finished("Sent.", listOf("send in Lab Chat to Lan Nguyen: “On my way”. App showed: Sent"), null)
        val fresh = reset(memory)
        assertNull(thread.text())
        assertNull(fresh.thread.text())
        // The wiring: every way of forgetting ends in a full reset, and the reply says so.
        val main = listOf(java.io.File("src/main/java/dev/airhand/phone"), java.io.File("phone/src/main/java/dev/airhand/phone")).first { it.isDirectory }
        fun source(name: String) = java.io.File(main, name).readText()
        assertTrue("book.forgotten = { _ -> resetConversation(MemoryConversation.RESTARTED, keep = false) }" in source("PhoneApp.kt"))
        assertFalse("no partial scrub is left", "fun forget(" in source("SessionThread.kt"))
        assertEquals("I also cleared this conversation.", MemoryConversation.CLEARED)
    }

    @Test fun deletingUndoingAndErasingAllTellTheConversation() {
        val seal = object : Sealer {
            override fun seal(plain: ByteArray) = plain
            override fun open(sealed: ByteArray) = sealed
        }
        val book = PersonalMemory(java.io.File(folder.root, "facts"), seal, { true }) { emptyList() }
        val told = mutableListOf<PersonalFact?>()
        book.forgotten = { told += it }
        val street = PersonalFact("home", "12 Oak Street")
        book.remember(street)
        assertTrue("Remembering forgets nothing", told.isEmpty())
        assertTrue(book.undo())
        assertEquals(listOf<PersonalFact?>(street), told)
        book.remember(street)
        book.delete(street)
        assertEquals(listOf<PersonalFact?>(street, street), told)
        book.remember(street)
        book.eraseAll()
        assertEquals(listOf(street, street, null), told)
        assertTrue(book.list().isEmpty())
    }

    // ---- 3. Carry-over edges.

    @Test fun theTwoHourEdgeIsInclusiveToTheMillisecond() {
        fun carries(resumeAt: Long): Boolean {
            val t = SessionThread()
            t.resume(0); oneTurn(t, "Open Lab Mail")
            t.pause(SessionThread.CHAIN_MS - 10 * 60_000L); t.resume(resumeAt)
            return t.text() != null
        }
        assertTrue(carries(SessionThread.CHAIN_MS))
        assertFalse(carries(SessionThread.CHAIN_MS + 1))
    }

    @Test fun aResetDuringASessionStartsTheTwoHourClockAtTheReset() {
        // Was ...Finding: the clock restarted at the session's end. Session 1 runs from 0 to 1 h 50; a reset at
        // minute 1, then a request at minute 2. Session 2 opens at 2 h 15, within 30 minutes of the end.
        fun session2(resetAt: Long?, resumeAt: Long = 135 * 60_000L): String? {
            val t = SessionThread()
            t.resume(0)
            if (resetAt != null) t.clear(resetAt)
            oneTurn(t, "Read my newest email")
            t.pause(110 * 60_000L)
            t.resume(resumeAt)
            return t.text()?.levels?.first()
        }
        assertNull("without a reset the chain ends after two hours", session2(null))
        assertNull("2 h 14 min after the reset nothing carries over", session2(60_000L))
        // A later reset gives the turns after it their own two hours.
        assertNotNull(session2(60 * 60_000L))
        assertNull(session2(60 * 60_000L, 60 * 60_000L + SessionThread.CHAIN_MS + 1))
        // An engine change at the next session clears and starts the clock with that session.
        val t = SessionThread()
        t.resume(0, "openai-sol"); oneTurn(t, "Open Lab Mail"); t.pause(60_000)
        t.resume(120_000, "anthropic-haiku")
        assertNull(t.text())
        oneTurn(t, "Open Lab Chat"); t.pause(120_000 + SessionThread.CHAIN_MS - 20 * 60_000L)
        t.resume(120_000 + SessionThread.CHAIN_MS)
        assertNotNull("two hours from the engine change", t.text())
    }

    @Test fun aResetBetweenSessionsStartsTheClockWithTheNextSession() {
        val t = SessionThread()
        t.resume(0); oneTurn(t, "Open Lab Mail"); t.pause(60_000)
        t.clear(70_000)   // Delete all recordings or Forget in Setup while no session runs
        assertNull(t.text())
        val next = 60 * 60_000L
        t.resume(next); oneTurn(t, "Open Lab Chat")
        t.pause(next + 90 * 60_000L); t.resume(next + 110 * 60_000L)
        assertNotNull("within two hours of the session that began after the reset", t.text())
    }

    @Test fun aSessionThatNeverPausedKeepsItsThreadWhateverTheTime() {
        // Relies on PhoneService.ended() always calling pause(); a session closing without it would carry forever.
        val t = SessionThread()
        t.resume(0); oneTurn(t, "Open Lab Mail")
        t.resume(10 * 60 * 60_000L)
        assertNotNull(t.text())
    }
}
