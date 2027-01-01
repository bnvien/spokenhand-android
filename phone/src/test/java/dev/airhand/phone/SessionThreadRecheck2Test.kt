package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/**
 * Any reset ends the live session and starts a fresh one (restartConversation) instead of clearing fields. ...Observation tests pin minor
 * behaviour reported in one line.
 */
class SessionThreadRecheck2Test {
    private val main = listOf(java.io.File("src/main/java/dev/airhand/phone"), java.io.File("phone/src/main/java/dev/airhand/phone")).first { it.isDirectory }
    /** The older conversation's files are in the debug source. */
    private fun source(name: String) = listOf(java.io.File(main, name), java.io.File(main.path.replace("src/main", "src/debug"), name))
        .first { it.isFile }.readText()
    private fun all(thread: SessionThread) = thread.text()?.levels.orEmpty().joinToString("\n")
    private fun oneTurn(thread: SessionThread, words: String) {
        thread.begin(listOf(words)); thread.finished("Done.", emptyList(), null)
    }
    private fun send(to: String, text: String) = ActionFacts("Lab Chat", AgentGate.Kind.SEND, "Send", listOf(to), listOf(text), emptyList())

    /** A reset as PhoneService.restartConversation does it: a fresh memory; PhoneApp clears the discarded thread. */
    private fun reset(memory: SessionMemory) = memory.next(SessionThread()).also { memory.thread.clear() }

    // ---- 1. A request still running when the reset comes.

    @Test fun aStoppedRequestAfterAVoiceForgetWritesNothingIntoTheFreshConversation() {
        val memory = SessionMemory()
        memory.thread.resume(0)
        val owner = listOf("Text Lan Nguyen: I am on my way")
        memory.thread.begin(owner)
        // A request held behind "wait": the Stop path (stopTask -> memory.stop) drops it with the old session.
        memory.hold("Text Lan Nguyen hi")
        memory.stop()
        val fresh = reset(memory)
        memory.thread.finished("Stopped.", emptyList(), null)
        assertNull(fresh.take())
        assertNull(fresh.thread.text())
        assertNull(memory.thread.text())
    }

    // ---- 2. An unknown outcome.

    @Test fun nothingDoneIsRememberedAfterAReset() {
        val memory = SessionMemory()
        val owner = listOf("Text my wife the door code")
        val facts = send("Mai Tran", "Door code is 4417")
        assertNull(memory.actions.begin(facts, "r1", owner))
        memory.actions.outcome(facts, "r1", owner, null)
        val fresh = reset(memory)
        assertNull(fresh.actions.last())
    }

    // ---- 3. The open call.

    @Test fun aResetClosesTheCallAndOpensAFreshOne() {
        val service = source("PhoneService.kt")
        val restart = service.substringAfter("private fun restartConversation(").substringBefore("\n    }")
        assertTrue(restart, "open.stop()" in restart && "reopen()" in restart)
        val reopen = service.substringAfter("private fun reopen()").substringBefore("\n    }")
        assertTrue(reopen, "startSession()" in reopen)
        assertTrue(Regex("""closed = true[\s\S]{0,500}agent\.close\(\)[\s\S]{0,400}host\.stopTask\(\)[\s\S]{0,120}host\.ended\(\)""")
            .containsMatchIn(source("VoiceSession.kt")))
        assertTrue("phone.conversationReset = { notice -> handler.post { restartConversation(notice) } }" in service)
    }

    // ---- 4. Clock edges right after a reset.

    @Test fun theTwoClearsOfOneResetNeverLengthenTheChain() {
        // PhoneApp clears at once; SessionMemory.reset clears again from the service's handler. A session can open
        // in between: the second clear then moves the clock back to the reset, never later.
        val t = SessionThread()
        t.resume(0); oneTurn(t, "Open Lab Mail"); t.pause(10 * 60_000L)
        t.clear(20 * 60_000L)
        t.resume(21 * 60_000L)
        t.clear(20 * 60_000L)
        oneTurn(t, "Open Lab Chat")
        t.pause(20 * 60_000L + SessionThread.CHAIN_MS - 5 * 60_000L)
        t.resume(20 * 60_000L + SessionThread.CHAIN_MS + 1)
        assertNull(t.text())
        // A reset at the very start of a session and one exactly at the chain's end.
        val u = SessionThread()
        u.resume(0); u.clear(0); oneTurn(u, "Read my newest email"); u.pause(SessionThread.CHAIN_MS - 10 * 60_000L)
        u.resume(SessionThread.CHAIN_MS); assertNotNull(u.text()); u.pause(SessionThread.CHAIN_MS + 1)
        u.resume(SessionThread.CHAIN_MS + 2); assertNull(u.text())
        val v = SessionThread()
        v.resume(0); oneTurn(v, "Old turn"); v.clear(SessionThread.CHAIN_MS); oneTurn(v, "New turn"); v.pause(SessionThread.CHAIN_MS + 60_000)
        v.resume(SessionThread.CHAIN_MS + 120_000)
        assertFalse(all(v), "Old turn" in all(v))
        assertTrue(all(v), "New turn" in all(v))
    }
}
