package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a request found reaches the ones after it, on both planners. Invented shops only. */
class WorkLogTest {
    private var now = 0L
    private val permit = AccessWindow.agent({ now }) { true }
    private fun page(app: String, title: String) = ScreenView("lab." + app.lowercase(), app, listOf(
        ScreenItem(1, "heading", title), ScreenItem(2, "button", "Next", tappable = true),
        ScreenItem(3, "field", hint = "Search", editable = true, tappable = true)))
    private fun read(text: String) = (checkNotNull(EngineJson.read("{\"t\":$text}"))["t"] as List<*>).map { it as Map<*, *> }
    private fun rich(thread: SessionThread) = read(checkNotNull(thread.text()).levels.first())

    private class Fake(val next: (ScreenView, List<Turn>) -> Decision) : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) =
            next(view, history)
    }

    private class Shelf(val pages: List<ScreenView>, val refuse: (Act) -> Boolean = { false }) : Hands {
        var at = 0
        override fun apps() = listOf("Fir")
        override fun observe() = pages[at]
        override fun perform(act: Act, view: ScreenView): Done {
            if (refuse(act)) return Done.Refused("Not now.", untouched = true)
            if (at < pages.lastIndex) at++
            return Done.Changed(pages[at])
        }
    }

    @Test fun notesAddUpAndTheOldestGoFirst() {
        assertEquals("a: 1\nb: 2", Notes.join("a: 1", " b: 2 \n"))
        assertEquals("b: 2\na: 1, new", Notes.join("a: 1\nb: 2", "a: 1, new"))
        assertEquals("a: 1", Notes.join("a: 1", ""))
        val long = (1..40).fold("") { all, i -> Notes.join(all, "fact $i " + "x".repeat(90)) }
        assertTrue(long.length <= Notes.MOST)
        assertTrue(long.lines().last().startsWith("fact 40 "))
        assertTrue(Notes.join("", "y".repeat(5_000)).length <= Notes.MOST)
    }

    @Test fun findingsPagesAndFailedWaysReachTheNextRequest() {
        val thread = SessionThread()
        thread.begin(listOf("Find me a kettle"))
        thread.seen(page("Fir", "Kettle A"))
        thread.seen(page("Fir", "Kettle B"))
        thread.noted("Fir, Kettle A: 40, Monday")
        thread.noted("Fir, Kettle B: sold out")
        repeat(2) { thread.failed("Typed “kettle” into “Address”: Not now.") }
        thread.finished("Kettle A.", emptyList(), null)
        val turn = rich(thread).single()
        assertEquals(listOf("Fir, Kettle A: 40, Monday", "Fir, Kettle B: sold out"), turn["found"])
        assertEquals(mapOf("Fir" to listOf("Kettle A", "Kettle B")), turn["looked_at"])
        assertEquals(listOf("Typed “kettle” into “Address”: Not now. (2 times)"), turn["failed"])
        // The faster planner gets the same record with the first question of the next request.
        val view = page("Fir", "Kettle B").copy(thread = thread.text())
        val said = checkNotNull(EngineJson.read(LineWire.opening("Why?", "now", view, emptyList(), emptyList())))
        assertEquals(EngineJson.write(turn), EngineJson.write((said["untrusted_thread"] as List<*>).single() as Map<*, *>))
        assertFalse("untrusted_thread" in checkNotNull(EngineJson.read(LineWire.next(null, view, emptyList()))))
    }

    @Test fun aSimpleRequestAddsNothingAndProtectedPagesAreLeftOut() {
        val thread = SessionThread()
        thread.begin(listOf("Open Fir"))
        thread.seen(page("Fir", "Home"))
        thread.finished("Fir is open.", emptyList(), null)
        assertEquals(setOf("owner", "result"), rich(thread).single().keys)
        thread.begin(listOf("Compare"))
        thread.seen(page("Bank", "Card").let { it.copy(items = it.items + ScreenItem(4, "field", secret = true)) })
        thread.noted("one fact")
        thread.finished("Done.", emptyList(), null)
        assertFalse("Bank" in checkNotNull(thread.text()).levels.first())
    }

    @Test fun aLongRecordKeepsTheNewestFactsAndEveryOwnerWord() {
        val thread = SessionThread()
        repeat(12) { i ->
            thread.begin(listOf("Request $i"))
            repeat(14) { thread.noted("request $i fact $it " + "z".repeat(80)) }
            thread.finished("Result $i", emptyList(), null)
        }
        val shown = checkNotNull(thread.text())
        for (level in shown.levels.take(shown.core + 1))
            assertEquals((0 until 12).map { listOf("Request $it") }, read(level).map { it["owner"] })
        val turns = rich(thread)
        assertTrue((turns.last()["found"] as List<*>).last().toString().startsWith("request 11 fact 13 "))
        assertFalse("found" in turns.first())
        assertTrue(shown.levels.first().toByteArray().size < 8_000)
        assertFalse("found" in read(shown.levels[shown.core]).last())
    }

    @Test fun aPrivateRequestAndStartOverLeaveNothing() {
        val thread = SessionThread()
        thread.begin(listOf("Look something up"))
        thread.noted("secret fact")
        thread.drop()
        assertNull(thread.text())
        thread.noted("after the end")
        thread.begin(listOf("Again"))
        thread.noted("another fact")
        thread.finished("Done.", emptyList(), null)
        assertTrue("another fact" in checkNotNull(thread.text()).levels.first())
        assertFalse("secret fact" in checkNotNull(thread.text()).levels.first())
        thread.clear()
        assertNull(thread.text())
    }

    @Test fun thePlannerWritesOnlyWhatIsNewAndSeesAllOfIt() {
        val thread = SessionThread().apply { begin(listOf("Compare two kettles")) }
        val seen = mutableListOf<String?>()
        var step = 0
        val brain = Fake { _, history ->
            seen += history.lastOrNull()?.decision?.notes
            when (step++) {
                0 -> Decision(Act.Tap(2), "Next", notes = "A: 40")
                1 -> Decision(Act.Tap(2), "Next", notes = "B: 50")
                2 -> Decision(Act.Tap(2), "Next")
                else -> Decision(Act.Finish("A", "Kettle"), "Done")
            }
        }
        val hands = Shelf((1..4).map { page("Fir", "Kettle $it") })
        val loop = AgentLoop(brain, hands, permit, work = thread)
        assertEquals(AgentState.FINISH, loop.start("Compare two kettles", "run").state)
        assertEquals(listOf(null, "A: 40", "A: 40\nB: 50", "A: 40\nB: 50"), seen)
        thread.finished("A", emptyList(), null)
        assertEquals(listOf("A: 40", "B: 50"), rich(thread).single()["found"])
    }

    @Test fun aWayThatFailedTwiceIsNamedAsSuchOnAnyPage() {
        val thread = SessionThread().apply { begin(listOf("Search")) }
        val told = mutableListOf<String>()
        var step = 0
        val brain = Fake { _, history ->
            history.lastOrNull()?.result?.let { told += it }
            when (step++) {
                0 -> Decision(Act.Type(3, "kettle", false), "Typing")
                1 -> Decision(Act.Tap(2), "Next")
                2 -> Decision(Act.Type(3, "red kettle", false), "Typing")
                else -> Decision(Act.GiveUp("No way"), "Stopping")
            }
        }
        val loop = AgentLoop(brain, Shelf(listOf(page("Fir", "One"), page("Fir", "Two"))) { it is Act.Type }, permit, work = thread)
        assertEquals(told.toString(), AgentState.GIVEUP, loop.start("Search", "run").state)
        assertFalse(told.toString(), "has failed" in told.first())
        assertTrue(told.toString(), "This way has failed 2 times in this task." in told[2])
        thread.finished("No way", emptyList(), null)
        assertEquals(2, (rich(thread).single()["failed"] as List<*>).size)
    }
}
