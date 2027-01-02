package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class DragDropTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private val item = ScreenItem(1, "row", "Photo", tappable = true, area = listOf(100, 180, 290, 340))
    private val folder = item.copy(ref = 2, text = "Album", area = listOf(540, 575, 840, 760))
    private val page = ScreenView("viewer", "Viewer", listOf(item, folder), window = "viewer#1")
    private val move = Act.DragDrop(1, 2)
    private val step = Decision(move, "Organizing")
    private val words = "Drag Photo onto Album"

    @Test fun menuPickupStaysInsideSourceAndCannotReachTheDrop() {
        val box = DropSurface.Box(50, 50, 150, 150)
        assertEquals(147f to 100f, DragDrop.pickupPoint(100f, 100f, 400f, 100f, box, 16))
        val small = box.copy(r = 127)
        assertEquals(124f to 100f, DragDrop.pickupPoint(100f, 100f, 400f, 100f, small, 16))
        val (x, y) = DragDrop.pickupPoint(100f, 100f, 300f, -50f, box, 16)!!
        assertTrue(x > 124 && x < box.r && y in 53f..100f)
        assertEquals(-.75f, (y - 100f) / (x - 100f), .001f)
        assertTrue(DragDrop.recheckPickup(DropSurface.Block.OCCUPIED, 100))
        assertFalse(DragDrop.recheckPickup(DropSurface.Block.OCCUPIED, 320))
        for (block in DropSurface.Block.entries - DropSurface.Block.OCCUPIED)
            assertFalse(DragDrop.recheckPickup(block, 40))
        assertFalse(DragDrop.recheckPickup(null, 40))
        assertNull(DragDrop.pickupPoint(100f, 100f, 160f, 100f, box, 16))
        assertNull(DragDrop.pickupPoint(140f, 100f, 400f, 100f, box, 16))
        val held = DragDrop.Attempt().apply { down = true; pickup = true }
        assertFalse(held.failure().untouched)
        assertTrue("started the drag" in held.failure().reason)
    }


    private inner class Run(val stop: Boolean = false) : Hands {
        var now = page
        val log = mutableListOf<String>()
        override val spokenFinal = inertSpeech { words, ticket ->
            log += "warning: $words"
            if (stop) ticket.interrupted = true
        }
        override fun apps() = emptyList<String>()
        override fun observe() = now
        override fun perform(act: Act, view: ScreenView): Done {
            assertEquals(move, act)
            log += "drag"
            return Done.Changed(view)
        }
        fun execute(decision: Decision = step): Done = AgentExecutor(this, AccessWindow.agent({ 0L }) { true })
            .forRun("test", null).execute(words, page, emptyList(), decision, listOf(words))
    }

    @Test fun earlyCallbackCannotSkipTheLongPressOrDoubleTheWait() {
        val hold = 620L
        for (elapsed in listOf(0L, 12L, 551L, 619L, 620L, 700L)) {
            val wait = DragDrop.remainingHold(1200, 1200 + elapsed, hold)
            assertEquals(maxOf(hold, elapsed), elapsed + wait)
        }
    }

    @Test fun earlierDragIsAnAttemptAndOnlyTheCurrentRequestLimitsRetries() {
        assertTrue(SessionThread.step(move, page)!!.startsWith("Attempted to drag"))
        val prompt = LineWire.instructions
        assertTrue("Repeated command after confirmed failure = new attempt" in prompt)
        assertTrue("Status question = report only" in prompt)
        assertTrue("as often as the request needs: look at what one did before the next." in prompt && "Drag alone" in prompt)
        assertFalse("Never retry" in prompt)
    }

    @Test fun repeatingARequestCarriesTheVerdictButStartsWithNoAttempts() {
        val result = AgentResult(AgentState.FAILED, "The items remain separate.", 3, "first",
            FeedbackKind.AGENT_FAILED, 9000)
        val thread = SessionThread()
        thread.begin(listOf(words))
        thread.step(SessionThread.step(move, page))
        thread.finished(SessionThread.outcome(result), emptyList(), page)
        thread.begin(listOf(words))
        val input = asked(words, "now", page.copy(thread = thread.text()), emptyList(), emptyList())
        val parsed = EngineJson.read(input)!!
        assertEquals(words, parsed["goal"])
        assertNull(parsed["results"])
        val previous = (parsed["untrusted_thread"] as List<*>).single() as Map<*, *>
        assertTrue(previous["result"].toString().startsWith("Confirmed failure"))
        assertTrue("Attempted to drag" in previous["steps"].toString())
        assertNull(previous["done"])
        assertTrue(SessionThread.outcome(result.copy(state = AgentState.UNVERIFIED,
            feedback = FeedbackKind.AGENT_UNVERIFIED)).startsWith("Outcome unknown"))
        assertEquals(result.summary, SessionThread.outcome(result.copy(feedback = FeedbackKind.NETWORK)))
    }


    @Test fun aDragIsAnnouncedOnlyWhenThePlannerMarksItFinal() {
        val ordinary = Run()
        assertTrue(ordinary.execute() is Done.Changed)
        assertEquals(listOf("drag"), ordinary.log)
        val final = step.copy(effect = Effect.COMMIT)
        val run = Run()
        assertTrue(run.execute(final) is Done.Changed)
        assertEquals(listOf("warning: Organizing.", "drag"), run.log)
        val stopped = Run(stop = true)
        val result = stopped.execute(final)
        assertTrue("$result", result is Done.Refused && result.untouched)
        assertEquals(listOf("warning: Organizing."), stopped.log)
    }

    @Test fun anOrdinaryDragNeedsNoWarning() {
        val events = mutableListOf<String>()
        val driver = object : Hands, Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", Runs.PHONE)
            override val spokenFinal = inertSpeech { _, _ -> events += "warning" }
            override fun apps() = emptyList<String>()
            override fun observe() = if ("drag" in events) page.copy(items = listOf(folder)) else page
            override fun perform(act: Act, view: ScreenView): Done {
                assertEquals(move, act)
                events += "drag"
                return Done.Changed(observe())
            }
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String) = if (history.isEmpty()) step else
                Decision(Act.Finish("Moved", "Album", announce = false), "Check move")
        }
        val result = AgentLoop(driver, driver, AccessWindow.agent({ 0L }) { true }).start(words, "test")
        assertEquals(listOf("drag"), events)
        assertEquals(AgentState.FINISH, result.state)
        assertTrue(result.quiet)
    }

    @Test fun holdingAnIconLeavesTheNewMenuOpenAndChecksIt() {
        val menu = page.copy(dialog = true, items = listOf(item.copy(ref = 3, text = "App info")))
        val actions = mutableListOf<Act>()
        val driver = object : Hands, Brain {
            override val info = EngineInfo(Part.BRAIN, "fixture", "Fake", Runs.PHONE)
            override fun observe() = if (actions.isEmpty()) page else menu
            override fun apps() = emptyList<String>()
            override fun perform(act: Act, view: ScreenView): Done {
                actions += act
                return Done.Changed(menu)
            }
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                if (history.isEmpty()) return Decision(Act.LongPress(1), "Hold icon")
                assertEquals(menu, view)
                assertTrue("leave it open" in history.single().result)
                return Decision(Act.Finish("Menu open", "App info", announce = false), "Check menu")
            }
        }
        val result = AgentLoop(driver, driver, AccessWindow.agent({ 0L }) { true })
            .start("Show the context menu for Photo", "test")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(listOf(Act.LongPress(1)), actions)
        assertTrue(result.quiet)
    }


    @Test fun wireRejectsMixedGesturesAndMalformedDragsButLeavesTheEffectToThePlanner() {
        fun wire(op: String, effect: String, vararg args: Pair<String, Int>): Map<String, Any> = mapOf(
            "note" to "Step", "effect" to effect, "act" to mapOf("op" to op, *args))
        val drag = wire("DragDrop", "COMMIT", "from" to 1, "to" to 2)
        val hold = wire("LongPress", "NONE", "ref" to 1)
        assertEquals(move, AgentWire.batch(listOf(drag)).act)
        for (effect in listOf("NONE", "CHANGE"))
            assertEquals(Effect.valueOf(effect), AgentWire.batch(listOf(drag + ("effect" to effect))).effect)
        assertEquals(Act.LongPress(1), AgentWire.batch(listOf(hold)).act)
        for (bad in listOf(wire("DragDrop", "COMMIT", "from" to 1, "to" to 1), wire("DragDrop", "COMMIT", "from" to 0, "to" to 2),
            wire("DragDrop", "COMMIT", "from" to 1), wire("LongPress", "NONE", "ref" to 1, "to" to 2)))
            assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(listOf(bad)) }
        for (first in listOf(drag, hold))
            assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(listOf(first, wire("Tap", "NONE", "ref" to 2))) }
    }
}
