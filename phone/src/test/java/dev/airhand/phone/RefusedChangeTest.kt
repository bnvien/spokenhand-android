package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** What the owner hears after a step was refused and the planner then ended the request. */
class RefusedChangeTest {
    private val page = ScreenView("fixture.lights", "Lights", listOf(ScreenItem(1, "switch", "Porch", tappable = true, checked = true, area = listOf(0, 100, 1000, 200)),
        ScreenItem(2, "button", "Send", tappable = true, area = listOf(0, 300, 1000, 400)), ScreenItem(3, "button", "Rooms", tappable = true, area = listOf(0, 500, 1000, 600))), window = "w1")
    private val porch = Decision(Act.Tap(1), "Switching", Effect.CHANGE)
    private val send = Decision(Act.Tap(2), "Sending to Sam", Effect.COMMIT, recipient = "Sam", message = "Hi")
    private val rooms = Decision(Act.Tap(3), "Opening the rooms")
    private fun end(text: String, announce: Boolean = true) = Decision(Act.Finish(text, "", announce = announce), "Done")

    private fun run(vararg steps: Decision): AgentResult {
        val hands = object : Hands {
            override val spokenFinal = inertSpeech()
            override fun apps() = listOf("Lights")
            override fun observe() = page
            override fun perform(act: Act, view: ScreenView): Done = if (act == Act.Tap(3)) Done.Changed(page.copy(items = page.items + ScreenItem(9, "row", "Hall")))
                else Done.Refused(if (act == Act.Tap(2)) Hands.MISSING else "Android did not accept that action.", untouched = true)
        }
        val left = ArrayDeque(steps.toList())
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) = left.removeFirst()
        }
        return AgentLoop(brain, hands, AccessWindow.agent({ 0L }) { true }, LiveApproval().apply { voiceExchange = ReviewExchange() }, readAnswer = YES_TO_ALL).withYeses("Switch the porch light on")
    }

    @Test fun thePlannersOwnWordsAreTold() {
        val result = run(porch, end("The porch light is already on."))
        assertEquals(AgentState.FINISH, result.state)
        assertEquals("The porch light is already on.", result.summary)
        assertFalse(result.quiet)
    }

    @Test fun itIsHeardAlsoWhenThePlannerWouldBeSilent() {
        val result = run(rooms, porch, end("It is on.", announce = false))
        assertEquals(AgentState.FINISH to false, result.state to result.quiet)
        assertTrue("Without a refusal it may be", run(rooms, end("The rooms are open.", announce = false)).quiet)
    }

    @Test fun aRefusedFinalActionNeverSoundsDone() {
        val result = run(send, end("Your message was sent."))
        assertEquals(AgentState.FAILED, result.state)
        assertFalse(result.summary, "was sent" in result.summary)
        assertNull(result.spoken)
    }

    @Test fun aRefusedChangeUsesThePlannersExplanationWhateverTheLabel() {
        val result = run(send.copy(effect = Effect.CHANGE), end("The draft is still here."))
        assertEquals(AgentState.FINISH, result.state)
        assertEquals("The draft is still here.", result.summary)
    }
}
