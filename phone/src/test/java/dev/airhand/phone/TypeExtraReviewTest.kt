package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The real loop and executor. Only the planner and the hands are simulated. */
class TypeExtraReviewTest {
    private lateinit var page: ScreenView
    private lateinit var next: () -> Decision
    private var ordinary: (Act) -> Done = { error("Unexpected ordinary step") }
    private var history = emptyList<Turn>()
    private val hands = object : Hands {
        override fun apps() = listOf("Messages")
        override fun observe() = page
        override fun quickLook() = page
        override fun perform(act: Act, view: ScreenView): Done {
            return ordinary(act)
        }
    }
    private val brain = object : Brain {
        override val info = EngineInfo(Part.BRAIN, "script", "Script", Runs.PHONE)
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String): Decision {
            this@TypeExtraReviewTest.history = history.toList()
            return next()
        }
    }

    // No submission took place. Let the planner handle the refusal without asking the user.
    @Test fun unconfirmedTypingGoesBackToThePlannerNotTheOwner() {
        fun search(text: String) = ScreenView("com.android.settings", "Settings", listOf(
            ScreenItem(1, "field", text, "Search settings", editable = true, airhandText = text.isNotEmpty())))
        page = search("")
        var attempts = 0
        var proposals = 0
        next = {
            if (++proposals <= 2) Decision(Act.Type(1, "Oak", submit = true), "Search")
            else Decision(Act.GiveUp("End"), "Done")
        }
        ordinary = { act ->
            assertEquals(Act.Type(1, "Oak", submit = true), act)
            if (++attempts == 1) {
                page = search("Oak")
                Done.Refused(FieldSwap.UNCONFIRMED)
            } else Done.Unchanged(page)
        }
        val result = AgentLoop(brain, hands, AccessWindow.agent({ 0L }) { true }).start("Search settings for Oak", "run")
        assertNotEquals(AgentState.ASK, result.state)
        assertEquals("planner calls=$proposals, state=" + result.state, 2, attempts)
        assertTrue(history.any { it.result.contains(FieldSwap.UNCONFIRMED) })
        assertFalse(Hands.TYPED in result.summary)
    }
}
