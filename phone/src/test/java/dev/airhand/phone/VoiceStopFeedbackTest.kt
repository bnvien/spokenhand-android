package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The session can cancel the action worker before, during or after the local Stop line. */
class VoiceStopFeedbackTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    @Test fun stopClosesAccessBeforeFeedback() = trial("early")
    @Test fun stopDuringFeedbackDoesNotWithdrawIt() = trial("during")
    @Test fun stopQueuedBeforeDeliveryPreservesTheUntouchedResult() = trial("delivery")
    @Test fun repeatedInputCannotInterruptItsOwnFeedback() = trial("repeat")
    @Test fun failedFeedbackDoesNotRetry() = trial("failure")
    @Test fun withdrawnFeedbackCannotReturnWithAnOldTask() = trial("withdraw")
    @Test fun aReplacementRetiresTheOldApproval() = trial("replacement")
    @Test fun lockStillBlocksFeedback() = trial("locked")
    @Test fun expiredWindowStillBlocksFeedback() = trial("expired")
    @Test fun closureAloneCannotSpeak() = trial("cancel")

    private fun trial(mode: String) {
        val goal = "Call Oak Pharmacy"
        val screen = ScreenView("example.dialer", "Phone", listOf(
            ScreenItem(1, "button", "Call", tappable = true, area = listOf(810, 750, 985, 870)),
            ScreenItem(2, "heading", "Oak Pharmacy", id = "contact_name")))
        var time = 0L
        var unlocked = true
        val permit = AccessWindow.agent({ time }) { unlocked }
        val window = ReadbackWindow()
        val approval = LiveApproval().apply { input(goal, false, false) }
        lateinit var loop: AgentLoop
        fun stop() {
            if (mode != "cancel") window.voiceStop()
            loop.stop()
            assertFalse(permit.active())
            assertFalse(permit.renewAgent())
        }
        var reviews = 0
        var plans = 0
        var attempts = 0
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "test", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                assertEquals(1, ++plans)
                return Decision(Act.Tap(1), "Calling the pharmacy", Effect.COMMIT, kind = AgentGate.Kind.CALL)
            }
        }
        val hands = object : Hands {
            override fun apps() = listOf("Phone")
            override fun observe() = screen
            override fun quickLook() = screen
            override fun perform(act: Act, view: ScreenView): Done = throw AssertionError("Unexpected tap")
            override val spokenFinal = SpokenFinal(window, { time }, { time += it }, { true }, { line, ticket, valid ->
                assertTrue(valid())
                ticket.playing = true
                if (!ticket.feedback) {
                    assertEquals("Calling Oak Pharmacy.", line)
                    window.recognized(ticket, "recognizer")
                    assertFalse(valid())
                    if (mode != "during" && mode != "delivery") stop()
                    when (mode) {
                        "locked" -> unlocked = false
                        "expired" -> time = AccessWindow.LIFETIME
                        "replacement" -> approval.input("Check the time", true, false)
                    }
                    true // A late playback success cannot undo a veto.
                } else {
                    assertEquals("Stopped. I didn’t place the call.", line)
                    attempts++
                    if (mode == "during") stop()
                    if (mode != "delivery") assertFalse(permit.active())
                    when (mode) {
                        "repeat" -> window.voiceStop()
                        "withdraw" -> window.interrupt()
                    }
                    mode != "failure" && valid()
                }
            }, feedback = true)
        }
        loop = AgentLoop(brain, hands, permit, approval)
        val worker = loop.start(goal, "task")
        if (mode == "delivery") stop()
        val result = loop.forDelivery(worker)
        assertEquals(0, reviews)
        assertEquals(1, plans)
        assertEquals(AgentState.STOPPED, result.state)
        assertFalse(window.active)
        assertFalse(permit.active())
        assertEquals(if (mode in setOf("locked", "expired", "replacement", "cancel")) 0 else 1, attempts)
        if (mode == "withdraw") assertNull(result.interruptedFinal)
        else if (attempts == 1) {
            val acknowledged = mode in setOf("early", "during", "delivery", "repeat")
            assertEquals(InterruptedFinal(AgentGate.Kind.CALL, acknowledged), result.interruptedFinal)
            assertEquals("Stopped. I didn’t place the call.", result.summary)
        }
    }
}
