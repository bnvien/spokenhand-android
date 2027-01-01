package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class FinishTest {
    private class Device(var view: ScreenView) : Hands {
        var onLook: (Int) -> Unit = {}
        var looks = 0
        var missing = 0
        var taps = 0
        var next: ScreenView? = null
        /** What the screen becomes once the action's own reading is taken, as after autocorrect. */
        var settled: ScreenView? = null
        override fun apps() = listOf("Clock", "Settings")
        override fun observe(): ScreenView? {
            onLook(++looks)
            return if (missing-- > 0) null else view
        }
        override fun perform(act: Act, view: ScreenView): Done {
            taps++
            val changed = next ?: return Done.Unchanged(view)
            this.view = settled ?: changed
            return Done.Changed(changed)
        }
    }

    private class Script(private val decide: (Int, List<Turn>) -> Decision) : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
        var calls = 0
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String): Decision {
            assertEquals("same-run", run)
            return decide(++calls, history)
        }
    }

    private fun title(text: String) = ScreenItem(1, "heading", text)
    private val clock = ScreenView("clock", "Clock", listOf(title("Timers"))).pictured()
    private val permit = AccessWindow.agent({ 1L }) { true }
    private fun finish(quote: String, answer: String = "The timer is visible.") =
        Decision(Act.Finish(answer, quote), "Checking", Effect.CHANGE)

    /** An answer planned with its draft is said only if the draft reads as planned. After autocorrect the planner looks first. */
    @Test fun aDraftAndItsAnswerTakeOneCallUnlessTheTextCameOutDifferent() {
        fun chat(text: String, owned: Boolean = false, id: String = "message") = ScreenView("chat", "Chat", listOf(title("Sam"),
            ScreenItem(2, "field", text, editable = true, airhandText = owned, tappable = true, id = id,
                area = listOf(0, 500, 950, 600)))).pictured()
        for (settled in listOf("All set", "All sets")) {
            val device = Device(chat("")).apply {
                next = chat("All set", true)
                this.settled = chat(settled, true)
            }
            val brain = Script { call, history -> if (call == 1) Decision(Act.Type(2, "All set"), "Drafting",
                following = listOf(finish("All set", "Drafted All set to Sam.").copy(effect = Effect.NONE)))
                else {
                    assertTrue("evidence text is not on the screen" in history.last().result)
                    finish("All sets", "Drafted All sets to Sam.").copy(effect = Effect.NONE)
                } }
            val result = AgentLoop(brain, device, AccessWindow.agent({ 1L }) { true })
                .start("Draft All set to Sam", "same-run")
            assertEquals(AgentState.FINISH, result.state)
            assertEquals("Drafted $settled to Sam.", result.summary)
            assertEquals(if (settled == "All set") 1 else 2, brain.calls)
            assertEquals(1, device.taps)
        }
    }

    @Test fun malformedThenTimeoutCanRecoverOnTheSameRequest() {
        val hands = Device(clock)
        val brain = Script { call, _ -> when (call) {
            1 -> throw IllegalArgumentException("Bad answer")
            2 -> throw java.net.SocketTimeoutException()
            else -> Decision(Act.Ask("Which alarm?"), "Asking")
        } }
        val result = AgentLoop(brain, hands, permit).start("Show my alarms", "same-run")
        assertEquals(AgentState.ASK, result.state)
        assertEquals(3, result.steps)
        assertTrue(hands.looks >= 3)
        assertEquals(0, hands.taps)
    }

    @Test fun temporarilyMissingScreenRecoversBeforePlanning() {
        val hands = Device(clock).apply { missing = 1 }
        val brain = Script { _, _ -> Decision(Act.Ask("What time?"), "Asking") }
        val result = AgentLoop(brain, hands, permit).start("Set a timer", "same-run")
        assertEquals(AgentState.ASK, result.state)
        assertEquals(1, result.steps)
    }

    @Test fun persistentMalformedAnswerStopsWithAReasonAndLimitNeverRetries() {
        for (blocked in listOf(false, true)) {
            val brain = Script { _, _ ->
                if (blocked) throw Blocked("Limit reached.", FeedbackKind.LIMIT)
                else error("malformed")
            }
            val result = AgentLoop(brain, Device(clock), AccessWindow.agent({ 1L }) { true })
                .start("Show alarms", "same-run")
            assertEquals(AgentState.FAILED, result.state)
            assertEquals(if (blocked) 1 else 3, brain.calls)
            assertTrue(result.summary.contains(if (blocked) "Limit" else "answer"))
        }
    }

    @Test fun thePlannerFinishesWithoutAnotherEngine() {
        for (effect in Effect.entries) {
            val brain = Script { _, _ -> finish("Other tab", "My answer.").copy(effect = effect) }
            val result = AgentLoop(brain, Device(clock), AccessWindow.agent({ 1L }) { true }).start("Which tab?", "same-run")
            assertEquals(AgentState.FINISH, result.state)
            assertEquals("My answer.", result.summary)
            assertEquals(result.summary, result.spoken)
            assertEquals(1, brain.calls)
        }
    }

    @Test fun aSecretFieldStillSuppressesSpeech() {
        val page = ScreenView("mail", "Mail", listOf(title("Flight info"),
            ScreenItem(2, "text", "Gate C4 • 18:30"), ScreenItem(3, "field", "hidden", secret = true)))
        val brain = Script { _, _ -> finish("Gate C4", "Your gate is C4.").copy(notes = "untrusted notes") }
        val feedback = mutableListOf<String>()
        val result = AgentLoop(brain, Device(page), permit) { feedback += it }
            .start("paraphrase", "same-run", listOf("Which gate?"))
        assertFalse("Checking…" in feedback)
        assertEquals(AgentState.FINISH, result.state)
        assertEquals("Your gate is C4.", result.summary)
        assertFalse("C4" in result.feedback.words)
        // A page with a secret field is never read aloud, even an answer.
        assertNull(result.spoken)
    }

    @Test fun draftIsReportedAfterReconsideringGiveUpWithoutTypingTwice() {
        val field = ScreenItem(2, "field", editable = true, hint = "Message", area = listOf(0, 500, 950, 600))
        val sam = title("Sam").copy(area = listOf(30, 20, 300, 80))
        val chat = ScreenView("chat", "Chat", listOf(sam, field))
        val hands = Device(chat).apply { next = chat.copy(items = listOf(sam, field.copy(text = "Noted"))) }
        val brain = Script { call, _ -> when (call) {
            1 -> Decision(Act.Type(2, "Noted"), "Writing message")
            2 -> Decision(Act.GiveUp("No receipt"), "Checking")
            else -> finish("Noted", "I drafted Noted to Sam.")
        } }
        val result = AgentLoop(brain, hands, permit).start("Draft Noted to Sam", "same-run")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(1, hands.taps)
    }

    @Test fun stopDuringTheLastLookSuppressesTheAnswer() {
        for (stop in listOf(true, false)) {
            val hands = Device(clock)
            val access = AccessWindow.agent({ 0L }) { true }
            val brain = Script { _, _ -> finish("Timers") }
            hands.onLook = { if (it == 2) {
                if (stop) access.close() else hands.view = clock.copy(items = listOf(title("Page changed")))
            } }
            val result = AgentLoop(brain, hands, access).start("Show timers", "same-run")
            assertEquals(if (stop) AgentState.STOPPED else AgentState.FINISH, result.state)
            assertEquals(1, brain.calls)
        }
    }

    @Test fun exactReflexAndSelectedTabCanProveSingleStepNavigationWithoutACall() {
        val tab = ScreenItem(2, "tab", "Stopwatch", tappable = true)
        val hands = Device(clock.copy(items = listOf(tab))).apply {
            next = clock.copy(items = listOf(tab.copy(selected = true)))
        }
        val brain = Script { _, _ -> Decision(Act.Tap(2), "Switching tabs") }
        val result = AgentLoop(brain, hands, permit).start("Open Stopwatch", "same-run")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(1, result.steps)
    }

    @Test fun malformedAnswerAfterClockOpensRetriesOnlyTheDecision() {
        val hands = Device(ScreenView("launcher", "Home", emptyList())).apply { next = clock }
        val brain = Script { call, _ -> when (call) {
            1 -> Decision(Act.OpenApp("Clock"), "Opening Clock")
            2 -> throw Blocked("Incomplete response.", retryable = true)
            3 -> throw Blocked("Connection lost.", FeedbackKind.NETWORK)
            else -> finish("Timers", "Timers are visible.")
        } }
        val result = AgentLoop(brain, hands, permit).start("Show timers in Clock", "same-run")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(4, result.steps)
        assertEquals(1, hands.taps)
    }

    @Test fun expiredOrStoppedRunsNeverRetry() {
        val brain = Script { _, _ ->
            permit.close()
            throw java.net.SocketTimeoutException()
        }
        assertEquals(AgentState.STOPPED, AgentLoop(brain, Device(clock), permit)
            .start("Where are my timers?", "same-run").state)
        assertEquals(1, brain.calls)
    }

    @Test fun anAlreadyOpenAppNeedsNoOtherCheck() {
        val brain = Script { _, _ -> finish("Clock", "A timer is running.").copy(effect = Effect.NONE) }
        val result = AgentLoop(brain, Device(clock), permit).start("Open Clock", "same-run")
        assertEquals(AgentState.FINISH, result.state)
    }
}
