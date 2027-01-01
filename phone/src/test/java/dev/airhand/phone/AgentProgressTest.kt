package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class AgentProgressTest {
    private var now = 0L
    private var visible = true
    private val permit = AccessWindow.agent({ now }) { visible }
    private val field = ScreenItem(1, "field", hint = "Search", editable = true, tappable = true)
    private val title = ScreenItem(2, "text", "Books")
    // A search app: Enter in its search box needs no review, so it can share a batch.
    private val view = ScreenView("com.android.vending", "Books", listOf(field, title)).pictured()
    private val batch = Decision(Act.Tap(1), "Opening search", following = listOf(
        Decision(Act.Type(1, "tacos", true), "Searching")))
    private fun finish(value: String) = Decision(Act.Finish(value, value), "Checking")

    private inner class Device : Hands {
        var state = view
        val actions = mutableListOf<Act>()
        val light = mutableListOf<Boolean>()
        var observations = 0
        var next: (Act) -> ScreenView = { state }
        override fun apps() = listOf("Books", "Messages", "Mail")
        override fun observe() = state.also { observations++ }
        override fun perform(act: Act, view: ScreenView, more: Boolean): Done {
            light += more
            return perform(act, view)
        }
        override fun perform(act: Act, view: ScreenView): Done {
            assertEquals(state, view)
            actions += act
            state = next(act)
            return if (state == view) Done.Unchanged(state) else Done.Changed(state)
        }
    }
    private class Fake(val next: (String, ScreenView, List<Turn>) -> Decision) : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        var count = 0
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String): Decision {
            count++
            return next(goal, view, history)
        }
    }

    @Test fun sameFieldFocusAndTypeShareOneDecision() {
        val device = Device()
        device.next = { act -> if (act is Act.Tap) view.copy(keyboard = true)
            else view.copy(items = listOf(title.copy(text = "Three results"))) }
        val brain = Fake { _, _, h -> if (h.isEmpty()) batch else finish("Three results") }
        val progress = mutableListOf<String>()
        val result = AgentLoop(brain, device, permit) { progress.add(it) }.start("Find taco books", "run")
        assertEquals(2, result.steps)
        assertEquals(AgentState.FINISH, result.state)
        assertEquals("Three results", result.summary)
        assertEquals(listOf(Act.Tap(1), Act.Type(1, "tacos", true)), device.actions)
        assertEquals(listOf("Opening search", "Searching"), progress)
        assertEquals(listOf(true, false), device.light)
        assertEquals(2, device.observations) // initial and final screen
    }

    @Test fun aCorrectionDropsTheNoteAndAnAnswerKeepsIt() {
        val facts = listOf("Flight AB123", "Gate C4", "Boarding 6:30 PM")
        val mail = ScreenView("mail", "Mail", facts.mapIndexed { i, s -> ScreenItem(i + 1, "text", s) })
        val draft = ScreenView("sms", "Messages", listOf(
            field.copy(hint = "Message", area = listOf(0, 650, 900, 750)),
            ScreenItem(2, "heading", "Sam", area = listOf(70, 25, 600, 120))))
        val device = Device().apply { state = mail }
        lateinit var loop: AgentLoop
        device.next = { act ->
            when (act) {
                is Act.OpenApp -> {
                    assertTrue(loop.update("Make that a draft instead", replace = false))
                    draft
                }
                is Act.Type -> draft.copy(items = listOf(title.copy(text = "Unsent draft")))
                else -> error("Unexpected action")
            }
        }
        var step = 0
        val brain = Fake { goal, view, history ->
            val payload = ScreenJson.parse(asked(goal, "today", view, history, device.apps())) as Map<*, *>
            assertFalse((payload["goal"] as String).contains("AB123"))
            // The correction drops the model's note, and an answer keeps new ones.
            val noted = payload["untrusted_notes"] ?: ""
            if (step > 0) {
                assertTrue(goal.contains("draft instead"))
                assertEquals(if (step == 1) "" else facts.joinToString(", "), noted)
            }
            when (step++) {
                0 -> Decision(Act.OpenApp("Messages"), "Opening Messages", notes = view.items.joinToString(", ") { it.text })
                1 -> Decision(Act.Ask("Who is this for?"), "Checking recipient", notes = facts.joinToString(", "))
                2 -> Decision(Act.Type(1, noted as String), "Writing details")
                else -> finish("Unsent draft")
            }
        }
        loop = AgentLoop(brain, device, permit)
        assertEquals(AgentState.ASK, loop.start("Find my flight and text the details", "run").state)
        assertEquals(AgentState.FINISH, loop.resume("Sam").state)
        assertEquals(Act.Type(1, facts.joinToString(", ")), device.actions.last())
        assertThrows(IllegalArgumentException::class.java) { batch.copy(notes = "x".repeat(Notes.MOST + 1)) }
    }

    @Test fun newPopupDropsBatchEvenWhenTheFieldStillExists() {
        val device = Device().apply { next = { view.copy(dialog = true) } }
        val brain = Fake { _, screen, _ -> if (screen.dialog) Decision(Act.GiveUp("Popup"), "Waiting") else batch }
        assertEquals(AgentState.GIVEUP, AgentLoop(brain, device, permit).start("Find tacos", "run").state)
        assertEquals(listOf(Act.Tap(1)), device.actions)
    }

    @Test fun spokenCorrectionDuringDecisionOrActionInvalidatesRestAndKeepsBudget() {
        for (duringCall in listOf(true, false)) {
            lateinit var loop: AgentLoop
            val device = Device()
            val brain = Fake { goal, _, _ ->
                if (goal.contains("instead")) finish("Books") else {
                    if (duringCall) assertTrue(loop.update("Books instead"))
                    batch
                }
            }
            device.next = {
                assertTrue(loop.update("Books instead", replace = false))
                view
            }
            loop = AgentLoop(brain, device, AccessWindow.agent({ now }) { visible })
            val result = loop.start("Tacos", "run")
            assertEquals(2, result.steps)
            assertEquals(AgentState.FINISH, result.state)
            assertEquals(if (duringCall) emptyList() else listOf(Act.Tap(1)), device.actions)
        }
    }

    @Test fun ordinaryReadUsesThePlannerAnswerWithoutReview() {
        for (dialog in listOf(false, true)) {
            val device = Device()
            val brain = Fake { _, screen, _ ->
                device.state = if (dialog) screen.copy(dialog = !screen.dialog)
                    else screen.copy(app = if (screen.app == "books") "other" else "books")
                finish("Books")
            }
            val result = AgentLoop(brain, device, AccessWindow.agent({ now }) { visible })
                .start("Find Books", "run")
            assertEquals(AgentState.FINISH, result.state)
            assertEquals(1, brain.count)
        }
    }

    @Test fun theRunawayGuardEndsATaskWhoseScreenChangesEveryTime() {
        val device = Device()
        device.next = { view.copy(items = listOf(title.copy(text = "Page ${device.actions.size}"))) }
        val brain = Fake { _, _, _ -> Decision(Act.Scroll(null, Direction.DOWN), "Scrolling") }
        val result = AgentLoop(brain, device, permit).start("Read more", "run")
        assertEquals(AgentState.FAILED, result.state)
        assertEquals(100, brain.count)
        assertTrue(result.summary.contains("100 decisions"))
    }

    @Test fun aLongTaskThatKeepsMovingIsNotCutOff() {
        // 60 steps of 13 seconds each: past five minutes and past 30 decisions.
        val device = Device()
        device.next = { now += 1_000; view.copy(items = listOf(title.copy(text = "Page ${device.actions.size}"))) }
        val brain = Fake { _, _, _ ->
            now += 12_000
            if (device.actions.size == 60) finish("Books") else Decision(Act.Scroll(null, Direction.DOWN), "Scrolling")
        }
        val result = AgentLoop(brain, device, permit).start("Read more", "run")
        assertEquals(result.summary, AgentState.FINISH, result.state)
        assertEquals(60, device.actions.size)
    }

    @Test fun aTaskThatRepeatsItselfOnAnUnchangedScreenEnds() {
        for (moves in listOf(listOf<Act>(Act.Tap(1)), listOf(Act.Wait), listOf(Act.Tap(1), Act.Scroll(null, Direction.DOWN), Act.Back))) {
            val device = Device()
            var turn = 0
            val brain = Fake { _, _, _ -> Decision(moves[turn++ % moves.size], "Trying") }
            val result = AgentLoop(brain, device, AccessWindow.agent({ now }) { visible }).start("Read more", "run")
            assertEquals(AgentState.FAILED, result.state)
            assertTrue(result.summary, result.summary.contains("repeating the same steps"))
            assertEquals(moves.size + AgentLoop.MAX_REPEATS, brain.count)
        }
    }

    @Test fun aVoiceTaskIsStuckAfterThirtySecondsUnlessItWaitsForTheOwner() {
        val clock = StuckClock { now }
        clock.moved()
        now += 29_999
        assertFalse(clock.stuck(false))
        now += 1
        assertTrue(clock.stuck(false))
        repeat(60) { now += 2_000; assertFalse(clock.stuck(true)) }
        now += 28_000
        assertFalse(clock.stuck(false))
        now += 2_000
        assertTrue(clock.stuck(false))
    }

    @Test fun aWebSearchHasItsOwnDeadlineThenTheOrdinaryClockRunsAgain() {
        val clock = StuckClock { now }
        clock.step(TaskStep.WEB)
        now += 40_000
        assertFalse(clock.stuck(false))
        clock.step(TaskStep.Ended)
        now += STUCK_MS
        assertTrue(clock.stuck(false))
    }

    @Test fun waitingForTheOwnersAnswerDoesNotCount() {
        permit.waitForOwner()
        now += 600_000
        assertTrue(permit.active())
        assertTrue(permit.renewAgent())
        now += 120_000
        assertFalse("without an answer pending the window still closes", permit.active())
        val locked = AccessWindow.agent({ now }) { visible }
        locked.waitForOwner()
        visible = false
        assertFalse(locked.active())
        visible = true
        assertFalse(locked.renewAgent())
    }

    @Test fun aRenewedVisibleWindowLastsAndCannotResumeAfterLock() {
        repeat(20) { now += 70_000; assertTrue(permit.renewAgent()) }
        now += 120_000
        assertFalse(permit.renewAgent())
        val idle = AccessWindow.agent({ now }) { visible }
        val old = AccessWindow({ now }) { visible }
        assertFalse(old.renewAgent())
        now += 120_000
        assertFalse(idle.renewAgent())
        assertFalse(old.active())
        val locked = AccessWindow.agent({ now }) { visible }
        visible = false
        assertFalse(locked.renewAgent())
        visible = true
        assertFalse(locked.active())
    }

}
