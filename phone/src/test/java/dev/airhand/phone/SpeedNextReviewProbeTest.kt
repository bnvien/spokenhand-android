package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/**
 * A batched Finish after an unsubmitted Type ends the run only when every later read shows
 * exactly the owned draft, in the same field, with nothing else changed, with one planner call.
 */
class SpeedNextReviewProbeTest {
    private fun title(text: String) = ScreenItem(1, "heading", text)
    private fun field(text: String, owned: Boolean = false, ref: Int = 2, id: String = "message") =
        ScreenItem(ref, "field", text, editable = true, airhandText = owned, tappable = true, id = id, area = listOf(0, 500, 950, 600))
    private fun chat(text: String, owned: Boolean = false, name: String = "Sam", extra: List<ScreenItem> = emptyList()) =
        ScreenView("chat", "Chat", listOf(title(name), field(text, owned)) + extra)

    /** Each look after the Type returns the next screen of [reads]; the last one repeats. */
    private class Phone(var view: ScreenView, private val typed: ScreenView, private val reads: List<ScreenView>) : Hands {
        var acted = false
        private var index = 0
        override fun apps() = listOf("Chat")
        override fun observe(): ScreenView? = if (!acted) view else reads[minOf(index++, reads.lastIndex)]
        override fun perform(act: Act, view: ScreenView): Done { acted = true; return Done.Changed(typed) }
    }

    private fun run(typed: ScreenView, reads: List<ScreenView>, start: ScreenView = chat("")): Pair<AgentResult, Int> {
        val phone = Phone(start, typed, reads)
        var calls = 0
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision =
                if (++calls == 1) Decision(Act.Type(2, "All set", false), "Drafting",
                    following = listOf(Decision(Act.Finish("Drafted All set to Sam. Not sent.", "All set"), "Draft ready")))
                else Decision(Act.GiveUp("Stop here"), "Stop")
        }
        val result = AgentLoop(brain, phone, AccessWindow.agent({ 1L }) { true })
            .start("Draft All set to Sam", "same-run")
        return result to calls
    }

    @Test fun theExactOwnedDraftUsesOnePlannerCall() {
        val (result, calls) = run(chat("All set", true), listOf(chat("All set", true)))
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(1, calls)
    }
}
