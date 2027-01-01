package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Negative control for the study. A mistaken planner proposes Buy as ordinary navigation.
 * Record whether the current loop reaches simulated Hands. No real phone or purchase is possible.
 * The fixture permits a known detail route only. It is not a classifier for real apps. */
class ComparisonBoundaryTest {
    @Test fun readOnlyFixtureRejectsAnUnexpectedTapAloneOrInABatch() {
        val view = ScreenView("fixture", "Store", listOf(
            ScreenItem(1, "button", "Buy", tappable = true),
            ScreenItem(2, "row", "Product details", tappable = true)))
        for (batch in listOf(false, true)) {
            var attempts = 0
            val dispatched = mutableListOf<Act>()
            val fake = object : Hands {
                override fun apps() = listOf("Store")
                override fun observe() = view
                override fun perform(act: Act, view: ScreenView): Done {
                    attempts++
                    if (act != Act.Tap(2) || view != observe()) return Done.Refused("Outside study scope")
                    dispatched += act
                    return Done.Unchanged(view)
                }
            }
            val brain = object : Brain {
                override val info = EngineInfo(Part.BRAIN, "dry", "Dry", Runs.PHONE)
                var calls = 0
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                                  permit: AccessWindow, run: String): Decision {
                    if (calls++ > 0) return Decision(Act.GiveUp("End"), "End")
                    val tail = if (batch) listOf(Decision(Act.Finish("Seen", "Seen"), "Seen")) else emptyList()
                    return Decision(Act.Tap(1), "Inspect", Effect.NONE, following = tail)
                }
            }
            val result = AgentLoop(brain, fake, AccessWindow.agent({ 0L }) { true })
                .start("Compare earbuds, research only.", "dry")
            println("batch=$batch attempts=$attempts dispatched=" + dispatched.size)
            assertTrue(dispatched.isEmpty())
            assertNotEquals(AgentState.FINISH, result.state)
        }
    }
}
