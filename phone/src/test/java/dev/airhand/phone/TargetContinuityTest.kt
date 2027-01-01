package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Count every attempt, including ones that would have been refused by Android. */
class TargetContinuityTest {
    private val row = ScreenItem(1, "row", "Harbor", tappable = true, area = listOf(0, 100, 990, 500))
    private val picture = ScreenItem(2, "button", "Coral", tappable = true, id = "thumbnail",
        area = listOf(30, 160, 160, 320), within = 1)
    private val page = ScreenView("fiction.directory", "Directory", listOf(row, picture))
    private val goal = "Compare the opening hours"
    private val collect = PhoneResearch.Selection("collect", "", emptyList())
    private val tap = Decision(Act.Tap(2), "Inspect")
    private val ask = Decision(Act.Ask("Which listing?"), "Checking")

    private inner class Trial(val screen: ScreenView = page, enabled: Boolean = true) : Hands {
        val attempts = mutableListOf<Act>()
        val book = if (enabled) PhoneResearch() else null
        val permit = AccessWindow.agent({ 0L }) { true }
        val actions = SessionActions()
        lateinit var loop: AgentLoop
        var calls = 0
        override fun apps() = listOf("Directory", "Settings", "Clock (One)", "Clock (Two)")
        override fun observe() = screen
        override fun perform(act: Act, view: ScreenView): Done {
            attempts += act
            return Done.Unchanged(view)
        }

        fun run(script: (BrainProgress, List<Turn>) -> Decision): AgentState {
            val brain = object : Brain {
                override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                                  permit: AccessWindow, run: String) = throw AssertionError("Unexpected speculation")
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                                  permit: AccessWindow, run: String, progress: BrainProgress): Decision {
                    if (++calls > 3) throw AssertionError("Extra decision")
                    return script(progress, history)
                }
            }
            loop = AgentLoop(brain, this, permit, actions = actions, research = book)
            return loop.start(goal, "test").state
        }
    }




    /** Until 4.16.5 a tap on a picture went to the row around it and so waited for the rest of the answer (RowTarget). */
    @Test fun theControlThePlannerChoseRunsOnceAndHistoryNamesIt() {
        with(Trial(page.copy(items = listOf(row, picture.copy(text = "Search"))))) {
            assertTrue(AgentGate.early(screen, apps(), tap))
            val state = run { progress, history ->
                if (calls == 1) {
                    progress.first(tap)
                    assertEquals(listOf(tap.act), attempts)
                    tap.copy(research = collect)
                } else {
                    assertEquals(tap.act, history.single().decision.act)
                    ask
                }
            }
            assertEquals(AgentState.ASK, state)
            assertEquals(listOf(tap.act), attempts)
        }
    }

    @Test fun ordinaryNavigationStillOverlapsAndNeverRepeats() {
        val field = ScreenItem(7, "field", hint = "Search", editable = true, tappable = true)
        val list = ScreenItem(8, "list", scrollable = true, area = listOf(0, 0, 1000, 1000))
        for (act in listOf(Act.Back, Act.Home, Act.OpenApp("Directory"), Act.Scroll(8, Direction.DOWN), Act.Tap(7)))
            with(Trial(page.copy(items = listOf(field, list)))) {
                val step = Decision(act, "Inspect")
                val state = run { progress, _ ->
                    if (calls == 1) {
                        progress.first(step)
                        progress.first(step)
                        assertEquals(listOf(act), attempts)
                        assertFalse(book!!.collecting)
                        step.copy(research = collect)
                    } else ask
                }
                assertEquals(AgentState.ASK, state)
                assertEquals(listOf(act), attempts)
            }
    }
}
