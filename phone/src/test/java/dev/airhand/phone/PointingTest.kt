package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Showing where something is. It never touches the screen and never claims that something was done. */
class PointingTest {
    private fun item(ref: Int, role: String, text: String, top: Int, checked: Boolean? = null, secret: Boolean = false, id: String = "") =
        ScreenItem(ref, role, text, tappable = role != "heading", checked = checked, secret = secret, area = listOf(40, top, 960, top + 80), id = id)
    private fun display(shift: Int = 0, dark: Boolean = false) = ScreenView("settings", "Settings", listOf(item(1, "heading", "Display", 60),
        item(2, "row", "Brightness", 200 - shift), item(3, "switch", "Dark mode", 300 - shift, dark), item(4, "row", "Font size", 400 - shift),
        item(5, "row", "Screen timeout", 500 - shift)))
    private val main = ScreenView("settings", "Settings", listOf(item(1, "heading", "Settings", 60), item(2, "row", "Display", 200)))
    private fun point(ref: Int, label: String = "Tap here for dark mode") = mapOf("note" to label, "effect" to "NONE", "act" to mapOf("op" to "Point", "ref" to ref))
    private fun finish(text: String = "This switch turns on dark mode.") = mapOf("note" to "Answering", "effect" to "NONE", "act" to mapOf("op" to "Finish", "text" to text, "evidence" to "Dark mode"))
    private fun tap(ref: Int) = mapOf("note" to "Opening", "effect" to "NONE", "act" to mapOf("op" to "Tap", "ref" to ref))

    @Test fun oneToThreeMarksThenAnAnswerAndNothingThatActs() {
        assertEquals(listOf(Act.Point(3, "Tap here for dark mode")), Pointing.answer(AgentWire.batch(listOf(point(3)))).first)
        val (points, claim) = Pointing.answer(AgentWire.batch(listOf(point(2, "Brighter"), point(3, "Darker"), point(4, "Bigger"), finish())))
        assertEquals(listOf(2, 3, 4), points.map { it.ref })
        assertEquals("This switch turns on dark mode.", claim.summary)
        // Without an answer the labels are the answer.
        assertEquals("Brighter. Darker", Pointing.answer(AgentWire.batch(listOf(point(2, "Brighter"), point(3, "Darker")))).second.summary)
        for (steps in listOf(listOf(point(1), point(2), point(3), point(4)), listOf(point(3), point(3)), listOf(point(3), tap(3)), listOf(tap(3), point(3)), listOf(finish(), point(3)),
            listOf(point(3), finish(), finish()), listOf(point(3) + ("effect" to "CHANGE")), listOf(point(3) + ("effect" to "COMMIT")), listOf(point(0)), listOf(point(3, "a\u202eb"))))
            assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(steps) }
    }

    private class Run(val result: AgentResult, val acts: List<Act>, val notices: Int, val results: List<String>)

    private fun run(first: ScreenView, answers: List<List<Map<String, Any?>>>, goal: String = "Where do I turn on dark mode?"): Run {
        val acts = mutableListOf<Act>()
        val seen = mutableListOf<String>()
        var notices = 0
        val hands = object : Hands {
            var now = first
            override fun apps() = listOf("Settings")
            override fun observe() = now
            override fun perform(act: Act, view: ScreenView): Done { acts += act; now = display(); return Done.Changed(now) }
        }
        val steps = ArrayDeque(answers)
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
                history.lastOrNull()?.let { seen += it.result }
                return AgentWire.batch(steps.removeFirstOrNull() ?: listOf(mapOf("note" to "Stopping", "effect" to "NONE", "act" to mapOf("op" to "GiveUp", "text" to "No."))))
            }
        }
        val result = AgentLoop(brain, hands, AccessWindow.agent({ 1L }) { true }).start(goal, "run")
        return Run(result, acts, notices, seen)
    }

    @Test fun pointingEndsWithTheMarkWithoutAnAction() {
        val run = run(display(), listOf(listOf(point(3), finish())))
        assertEquals(AgentState.FINISH, run.result.state)
        assertEquals("This switch turns on dark mode.", run.result.summary)
        assertEquals(FeedbackKind.AGENT_POINT, run.result.feedback)
        assertEquals(listOf("Dark mode" to "Tap here for dark mode"), run.result.points.map { it.item.text to it.label })
        assertEquals(emptyList<Act>() to 0, run.acts to run.notices)
        assertTrue(run(display(), listOf(listOf(finish()))).result.points.isEmpty())
    }

    @Test fun itGoesToThePageFirstAndThenPoints() {
        val run = run(main, listOf(listOf(tap(2)), listOf(point(2, "Brightness"), point(3), finish())))
        assertEquals(listOf<Act>(Act.Tap(2)), run.acts)
        assertEquals(listOf("Brightness", "Dark mode"), run.result.points.map { it.item.text })
    }

    @Test fun aMissingMarkIsNeverShown() {
        val missing = run(display(), listOf(listOf(point(42), finish())))
        assertEquals(AgentState.UNVERIFIED, missing.result.state)
        assertTrue(missing.result.points.isEmpty())
    }

    // ---- The marks on the screen

    private class Screen(var view: ScreenView?, var size: Pair<Int, Int> = 1000 to 2000) {
        val events = mutableListOf<LiveEvent>()
        val waiting = mutableListOf<Pair<Long, () -> Unit>>()
        val reads = mutableListOf<() -> Unit>()
        var gone = 0
        fun marks() = events.filterIsInstance<LiveEvent.Marks>().last().marks
        fun read() { while (reads.isNotEmpty()) reads.removeAt(0)() }
        fun pass() { val due = waiting.toList(); waiting.clear(); due.forEach { it.second() } }
        fun keep(points: List<Pointed>, start: ScreenView) = MarkKeeper(points, start, { answer -> reads += { answer(view, size) } },
            { ms, step -> waiting += ms to step }, { events += it }) { gone++ }
    }
    private val dark = Pointed(display().items[2], "Dark mode is here")

    @Test fun marksAreAirhandsWordsInScreenPixelsOnBothDisplays() {
        val (mark) = Pointing.marks(listOf(dark), 1080, 2520)
        assertEquals(Box(43, 756, 1036, 957), mark.area)
        assertEquals("SpokenHand 1", mark.label)
        assertFalse(mark.circle)
        assertEquals(Box(88, 552, 2119, 699), Pointing.marks(listOf(dark), 2208, 1840).single().area)
        val twins = Pointing.marks(listOf(dark, dark.copy(item = display().items[3])), 1000, 1000)
        assertEquals(2, twins.map { it.id }.toSet().size)
    }

    @Test fun marksStayWhenTheFirstLookCaughtTheWindowSlidingIn() {
        // Folded, right after a theme switch: the look that found the switch saw a window smaller than the screen.
        val screen = Screen(display())
        val keeper = screen.keep(listOf(dark), display().copy(dialog = true))
        keeper.moved()
        screen.read()
        assertTrue(keeper.active)
        assertEquals(1, screen.marks().size)
        // A real dialog in front hides the control, so the marks go.
        screen.view = ScreenView("settings", "Settings", listOf(item(1, "text", "Turn on dark mode?", 300)), dialog = true)
        keeper.moved()
        screen.read()
        screen.pass()
        screen.read()
        assertTrue(!keeper.active)
    }

    @Test fun marksFollowAScrollAndFadeWhenTheControlIsGone() {
        val screen = Screen(display())
        val keeper = screen.keep(listOf(dark, Pointed(display().items[1], "Brightness")), display())
        // Nothing is drawn before a fresh look.
        assertTrue(screen.events.isEmpty())
        screen.read()
        assertEquals(listOf(600, 400), screen.marks().map { it.area.top })
        screen.view = display(shift = 150)
        keeper.touched()
        keeper.moved(scrolled = true)
        assertEquals(LiveEvent.ScreenChanged, screen.events.last())
        keeper.moved(scrolled = true)
        assertEquals("One look at a time", 1, screen.reads.size)
        screen.read()
        assertEquals(listOf(300, 100), screen.marks().map { it.area.top })
        screen.pass()
        screen.read()
        assertTrue("A touch that scrolls keeps them", keeper.active)
        // One row leaves the screen, then the other.
        screen.view = display(150).let { it.copy(items = it.items.filterNot { item -> item.text == "Brightness" }) }
        keeper.moved(true); screen.read()
        assertEquals(1, screen.marks().size)
        // A different display keeps the place, in its own pixels.
        screen.size = 2000 to 1000
        keeper.moved(); screen.read()
        assertEquals(Box(80, 150, 1920, 230), screen.marks().single().area)
        // One empty look while the page settles is not the end. A second one is.
        val settled = screen.view
        screen.view = main
        keeper.moved(); screen.read()
        assertTrue(keeper.active)
        screen.view = settled
        screen.pass(); screen.read()
        assertEquals(1, screen.marks().size)
        screen.view = main
        keeper.moved(); screen.read(); screen.pass(); screen.read()
        assertEquals(emptyList<Mark>(), screen.marks())
        assertFalse(keeper.active)
        assertEquals(1, screen.gone)
        keeper.clear(); keeper.moved()
        assertEquals(1, screen.gone)
        assertTrue(screen.reads.isEmpty())
    }

    @Test fun aTouchAnotherPageOrAnUnreadablePageEndsThem() {
        fun ends(name: String, step: (Screen, MarkKeeper) -> Unit) {
            val screen = Screen(display())
            val keeper = screen.keep(listOf(dark), display())
            step(screen, keeper)
            screen.read(); screen.pass(); screen.read(); screen.pass()
            assertFalse(name, keeper.active)
            assertEquals(name, emptyList<Mark>() to 1, screen.marks() to screen.gone)
        }
        ends("touch") { _, keeper -> keeper.touched() }
        ends("speech or a click") { _, keeper -> keeper.clear() }
        ends("other app") { screen, keeper -> screen.view = display().copy(app = "mail"); keeper.moved() }
        ends("dialog") { screen, keeper ->
            screen.view = ScreenView("settings", "Settings", listOf(item(1, "text", "Turn on dark mode?", 300)), dialog = true); keeper.moved() }
        ends("private page") { screen, keeper -> screen.view = null; keeper.moved() }
        ends("two that look the same") { screen, keeper ->
            screen.view = display(90).let { it.copy(items = it.items + item(9, "switch", "Dark mode", 800, false)) }; keeper.moved() }
        // Something else on the page changed, such as a clock. Nothing moves.
        val screen = Screen(display().let { it.copy(items = it.items + item(9, "text", "9:41", 900)) })
        val keeper = screen.keep(listOf(dark), display())
        keeper.moved(); screen.read()
        assertEquals(600, screen.marks().single().area.top)
        assertTrue(keeper.active)
    }
}
