package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The planner is asked only once a chosen option's values are there. */
class ChosenOptionTest {
    private val permit get() = AccessWindow.agent({ 0L }) { true }
    private fun page(option: String, price: String) = ScreenView("lab.fir", "Fir", listOf(
        ScreenItem(1, "heading", "Kettle"), ScreenItem(2, "text", "Size: $option"), ScreenItem(3, "text", price),
        ScreenItem(4, "text", "In stock"), ScreenItem(5, "button", "Large", tappable = true)))

    private inner class Shop(val late: ScreenView?) : Hands {
        var view = page("Small", "40")
        var waits = 0
        val acts = mutableListOf<Act>()
        override fun apps() = listOf("Fir")
        override fun observe() = view
        override fun awaitRest(after: ScreenView): ScreenView? { waits++; late?.let { view = it }; return late }
        override fun perform(act: Act, view: ScreenView): Done {
            acts += act
            this.view = page("Large", "40")
            return Done.Changed(this.view)
        }
    }

    private class Fake(val steps: List<Decision>) : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        val views = mutableListOf<ScreenView>()
        val told = mutableListOf<String>()
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            views += view
            told += history.lastOrNull()?.result.orEmpty()
            return steps[minOf(views.size - 1, steps.lastIndex)]
        }
    }
    private val done = Decision(Act.Finish("The large one", "Kettle"), "Done")

    @Test fun aChosenOptionIsReadOnceItsValuesAreThere() {
        val shop = Shop(page("Large", "55"))
        val thread = SessionThread().apply { begin(listOf("Which kettle?")) }
        val brain = Fake(listOf(Decision(Act.Tap(5), "Large", notes = "Small: 40"), done))
        assertEquals(AgentState.FINISH, AgentLoop(brain, shop, permit, work = thread).start("Which kettle?", "run").state)
        assertEquals(1, shop.waits)
        assertEquals("55", brain.views.last().items[2].text)
        assertFalse(LateValues.SAME in brain.told.last())
    }

    @Test fun thePlannerHearsThatNothingElseChanged() {
        val shop = Shop(null)
        val thread = SessionThread().apply { begin(listOf("Which kettle?")) }
        val brain = Fake(listOf(Decision(Act.Tap(5), "Large", notes = "Small: 40"), done))
        AgentLoop(brain, shop, permit, work = thread).start("Which kettle?", "run")
        assertTrue(brain.told.last(), LateValues.SAME in brain.told.last())
    }

    @Test fun aSimpleTapNeverWaits() {
        val shop = Shop(page("Large", "55"))
        val thread = SessionThread().apply { begin(listOf("Tap Large")) }
        AgentLoop(Fake(listOf(Decision(Act.Tap(5), "Large"), done)), shop, permit, work = thread).start("Choose the size I like", "run")
        assertEquals(0, shop.waits)
    }
}
