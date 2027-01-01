package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/**
 * Any reset ends the live session and opens a fresh
 * one (PhoneService.restartConversation); late results are dropped by a conversation id. Tests named ...Finding pin a behaviour that is known as a
 * problem; flip them when it is fixed. ...Observation tests pin minor behaviour reported in one line.
 */
class SessionThreadRecheck3Test {
    private val main = listOf(java.io.File("src/main/java/dev/airhand/phone"), java.io.File("phone/src/main/java/dev/airhand/phone")).first { it.isDirectory }
    /** The older conversation's files are in the debug source. */
    private fun source(name: String) = listOf(java.io.File(main, name), java.io.File(main.path.replace("src/main", "src/debug"), name))
        .first { it.isFile }.readText()
    private val service by lazy { source("PhoneService.kt") }
    private fun body(start: String, end: String = "\n    }") = service.substringAfter(start).substringBefore(end.replace("\\n", "\n"))
    private fun send(to: String, text: String, app: String = "Lab Chat") = ActionFacts(app, AgentGate.Kind.SEND, "Send", listOf(to), listOf(text), emptyList())

    /** A reset as PhoneService.restartConversation does it: a fresh memory; PhoneApp clears the discarded thread. */
    private fun reset(memory: SessionMemory) = memory.next(SessionThread()).also { memory.thread.clear() }

    private fun unknownSend(memory: SessionMemory, to: String, text: String, run: String) {
        val owner = listOf("Text $to: $text")
        val facts = send(to, text)
        assertNull(memory.actions.begin(facts, run, owner))
        memory.actions.outcome(facts, run, owner, null)
    }

    // ---- 1. A reset.

    @Test fun nothingOfAnUnfinishedActionCrossesAReset() {
        val memory = SessionMemory()
        unknownSend(memory, "Bob Lee", "Our new address is 12 Oak Street", "r1")
        // A second action still in progress at the reset.
        val owner = listOf("Text Mai Tran: door code 4417")
        val pending = send("Mai Tran", "Door code 4417", app = "Lab Mail")
        assertNull(memory.actions.begin(pending, "r2", owner))
        val twice = reset(reset(memory))
        assertNull(twice.actions.last())
        assertNull(twice.thread.text())
    }

    // ---- 3. Stop and the announcement.

    // ---- 4. The restart racing a new request.

    @Test fun aSecondResetWhileTheStoppedRequestIsStillEndingStillOpensOneFreshSession() {
        // Was ...Observation: the second reset cleared reopenWith and returned, so no session and no notice followed.
        val restart = body("private fun restartConversation(")
        assertTrue(restart, Regex("""val waiting = reopenWith != null\s*reopenWith = null[\s\S]*if \(open == null && !waiting\) return[\s\S]*reopenWith = notice\s*reopen\(\)""").containsMatchIn(restart))
        // reopen() waits for the stopped request (dropped() calls it) and opens one session with the latest notice.
        val reopen = body("private fun reopen()")
        assertTrue(reopen, "val notice = reopenWith ?: return" in reopen && "if (agentRun != null) return" in reopen && "reopenWith = null" in reopen)
        assertTrue("reopen()" in body("private fun dropped("))
    }

    @Test fun aResetStartsTheNewSessionFresh() {
        // The thread is replaced at once; the rest of the memory when the posted restart runs.
        val reset = source("PhoneApp.kt").substringAfter("fun resetConversation(").substringBefore("\n    }")
        assertTrue(reset, Regex("""val old = thread\s*(?:if \(keep[^\n]*\n\s*)?thread = (?:watched\()?SessionThread\(\)[\s\S]*old\.clear\(\)[\s\S]*conversationReset\(notice\)""").containsMatchIn(reset))
        val memory = SessionMemory()
        memory.thread.clear()
        val fresh = memory.next(SessionThread())
        assertNull(fresh.take())
        // The reopened session opens with startSession, which resumes only the fresh thread.
        val reopen = body("private fun reopen()")
        assertTrue(reopen, "startSession()" in reopen && "LiveEvent.Result(notice, true)" in reopen)
    }
}
