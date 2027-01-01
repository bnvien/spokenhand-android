package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** "Go home" from any page, and up and down with several lists. */
class HomeAlwaysTest {
    private val list = ScreenItem(1, "list", scrollable = true, axis = "vertical", area = listOf(0, 200, 1000, 900))
    private val chips = list.copy(ref = 2, axis = "horizontal", area = listOf(0, 100, 1000, 180))
    private val page = ScreenView("fixture.shop", "Shop", listOf(list, ScreenItem(3, "row", "Kettle", tappable = true, area = listOf(0, 220, 1000, 300))), window = "w1", frame = FrameStamp(1, intArrayOf(1)))
    private val busy = mapOf("a keyboard" to page.copy(keyboard = true), "a dialog" to page.copy(dialog = true), "an unsent text" to page.copy(edits = setOf("fixture.shop")),
        "a private page" to PrivateScreens.view("fixture.bank", "Bank"), "half a page" to page.copy(partial = true), "another window" to page.copy(foreign = true), "no picture" to page.copy(frame = null))

    private inner class Run(val screen: ScreenView) : Hands, Brain {
        val acts = mutableListOf<Act>()
        val asked = mutableListOf<String>()
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        override fun apps() = listOf("Shop")
        override fun observe() = screen
        override fun perform(act: Act, view: ScreenView): Done {
            acts += act
            return Done.Changed(if (act == Act.Home) page.copy(app = "fixture.launcher", window = "home") else page.copy(items = page.items + ScreenItem(9, "row", "New", area = listOf(0, 300, 1000, 400))))
        }
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision { asked += goal; return Decision(Act.Ask("What?"), "Asking") }
        fun go(words: String) = AgentLoop(this, this, AccessWindow.agent({ 0L }) { true }).start(words, "one")
    }

    @Test fun homeWorksFromAnyPage() {
        for ((what, view) in busy) for (words in listOf("Go home", "Go to the home screen", "Could you go to the home screen please?", "Take me to my home screen")) Run(view).let { run ->
            assertEquals("$what: $words", AgentState.FINISH, run.go(words).state)
            assertEquals("$what: $words", listOf<Act>(Act.Home), run.acts)
            assertTrue(run.asked.isEmpty())
        }
    }

    @Test fun backStaysAsItWasWhereSomethingCouldBeLost() {
        for ((what, view) in busy - "a private page") for (words in listOf("Go back", "Take me back")) Run(view).let { run ->
            assertEquals("$what: $words", AgentState.ASK, run.go(words).state)
            assertTrue(what, run.acts.isEmpty())
        }
        assertEquals(listOf<Act>(Act.Back), Run(page).also { it.go("Go back") }.acts)
    }

    @Test fun aLongerWishIsNoGoHome() {
        for (words in listOf("Go home when it is done", "Go home and open Shop", "Don't go home", "Take me home")) Run(page.copy(keyboard = true)).let { run ->
            assertEquals(words, AgentState.ASK, run.go(words).state)
            assertTrue(words, run.acts.isEmpty())
        }
    }

    @Test fun upAndDownNeedNoSingleList() {
        val several = page.copy(items = listOf(chips, chips.copy(ref = 4, area = listOf(0, 910, 1000, 990))) + page.items)
        for ((words, way) in listOf("Swipe up" to Direction.DOWN, "Swipe down" to Direction.UP, "Could you scroll the page down?" to Direction.DOWN)) Run(several).let { run ->
            assertEquals(words, AgentState.FINISH, run.go(words).state)
            assertEquals("The hands pick the list", way, (run.acts.single() as Act.Scroll).direction)
            assertNull((run.acts.single() as Act.Scroll).ref)
        }
        // Left and right as before, and nothing where only sideways lists are.
        for ((words, view) in listOf("Swipe left" to several, "Could you swipe right?" to several, "Swipe up" to page.copy(items = listOf(chips, chips.copy(ref = 4))),
            "Swipe up" to several.copy(keyboard = true), "Swipe up" to several.copy(dialog = true))) Run(view).let { run ->
            assertEquals(words, AgentState.ASK, run.go(words).state)
            assertTrue(words, run.acts.isEmpty())
        }
        val small = RawNode("RecyclerView", scrollable = true, bounds = listOf(0, 0, 300, 300), scrollActions = setOf("up", "down"))
        val large = RawNode("RecyclerView", scrollable = true, bounds = listOf(0, 300, 1000, 1000), scrollActions = setOf("up", "down"))
        val row = RawNode("RecyclerView", scrollable = true, bounds = listOf(0, 0, 1000, 1900), scrollActions = setOf("left", "right"))
        assertSame(large, Scrolling.pick(listOf(small, row, large), Direction.DOWN))
    }
}
