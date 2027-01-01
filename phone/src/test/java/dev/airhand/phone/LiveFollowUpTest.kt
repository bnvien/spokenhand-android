package dev.airhand.phone

import dev.airhand.phone.LiveFollowUp.Intent
import org.junit.Assert.*
import org.junit.Test

class LiveFollowUpTest {
    private val first = "Find two quiet parks near the lake"
    private val second = "Actually, near the library"
    private val permit = AccessWindow.agent({ 0L }) { true }
    private val prompts = mutableListOf<String>()
    private lateinit var loop: AgentLoop
    private val hands = object : Hands {
        override fun apps() = listOf("Directory", "Clock")
        override fun observe() = ScreenView("directory", "Directory", listOf(
            ScreenItem(1, "Button", "Next", tappable = true)))
        override fun perform(act: Act, view: ScreenView): Done = throw AssertionError("Stale touch: $act")
    }

    private fun runTask(tail: String, route: (List<String>) -> Intent): AgentResult {
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                prompts += goal
                if (prompts.size == 1) {
                    assertTrue(loop.liveFollowUp(tail))
                    return Decision(Act.Tap(1), "Old plan")
                }
                return Decision(Act.Ask("Which city?"), "Clarifying")
            }
        }
        loop = AgentLoop(brain, hands, permit, liveRouter = LiveFollowUp { active, words, window ->
            assertTrue(window.active())
            assertEquals(listOf(first), active)
            route(words)
        })
        return loop.forDelivery(loop.start(first, "test"))
    }

    @Test fun correctionRetainsTheOriginalRequirementsAndCountsOneRoutingDecision() {
        val result = runTask(second) { Intent.CORRECT }
        assertEquals(AgentState.ASK, result.state)
        assertEquals(3, result.steps)
        assertEquals(listOf(first, second), loop.ownerWords)
        assertEquals(listOf(mapOf("owner" to first), mapOf("owner" to second)), loop.exchange.wire())
        assertTrue(first in prompts.last() && second in prompts.last())
    }

    @Test fun independentTaskGetsOnlyItsOwnWords() {
        val next = "Look up a flight instead"
        assertEquals(AgentState.ASK, runTask(next) { Intent.REPLACE }.state)
        assertEquals(listOf(next), loop.ownerWords)
        assertEquals(listOf(mapOf("owner" to next)), loop.exchange.wire())
        // The planner may think about all the words meanwhile, but only the last question's answer counts.
        assertEquals(first, prompts.first())
        assertEquals(next, prompts.last())
    }

    @Test fun pauseStopsHereWithoutExecutingOrClaimingTheOldPlan() {
        val result = runTask("Hold on a moment") { Intent.PAUSE }
        assertEquals(AgentState.STOPPED, result.state)
        assertEquals("I paused here.", result.summary)
        assertFalse(permit.active())
        assertEquals(first, prompts.first())
        assertTrue(prompts.drop(1).all { first in it && it != first })
    }

    @Test fun wordsThatCouldNotBeSortedGoToThePlannerAndTheTaskGoesOn() {
        for (route in listOf<(List<String>) -> Intent>({ error("timeout") }, { Intent.UNCLEAR })) {
            prompts.clear()
            val result = runTask("Hmm, that one looks nice", route)
            assertEquals(AgentState.ASK, result.state)
            assertEquals("Which city?", result.summary)
            assertEquals(first, prompts.first())
            assertTrue(prompts.drop(1).isNotEmpty() && prompts.drop(1).all { first in it && "Hmm, that one looks nice" in it })
            assertEquals(listOf(first, "Hmm, that one looks nice"), loop.ownerWords)
        }
    }

    @Test fun aSortingWithoutAnAnswerInTimeLeavesTheWordsToThePlanner() {
        val began = System.nanoTime()
        val result = runTask("Hmm, that one looks nice") { Thread.sleep(20_000); Intent.REPLACE }
        val ms = (System.nanoTime() - began) / 1_000_000
        assertTrue("$ms", ms in AgentLoop.SORT_MS..AgentLoop.SORT_MS + 3_000)
        assertEquals(AgentState.ASK, result.state)
        assertEquals("Which city?", result.summary)
        assertEquals(listOf(first, "Hmm, that one looks nice"), loop.ownerWords)
    }

    @Test fun localStopWinsAgainstAnOutstandingDecision() {
        val result = runTask(second) { loop.stop(); Intent.CONTINUE }
        assertEquals(AgentState.STOPPED, result.state)
        assertEquals("Stopped.", result.summary)
        assertEquals(first, prompts.first())
        assertTrue(prompts.drop(1).all { first in it && it != first })
    }

    @Test fun additionalSpeechSupersedesAnOutstandingPauseDecision() {
        val more = "and include opening times"
        val result = runTask(second) { words ->
            if (words.size == 1) {
                assertTrue(loop.liveFollowUp(more))
                Intent.PAUSE
            } else {
                assertEquals(listOf(second, more), words)
                Intent.CORRECT
            }
        }
        assertEquals(AgentState.ASK, result.state)
        assertEquals(listOf(first, second, more), loop.ownerWords)
        // A question that the second words ended is counted when it was already asked.
        assertTrue(result.steps in 4..5)
    }

    @Test fun strictIntentOnlyNoModelSuppliedOwnerTextOrActions() {
        assertNotNull(EngineJson.read(LiveFollowUp.template))
        for (intent in Intent.entries)
            assertEquals(intent, LiveFollowUp.decode("""{"intent":"$intent"}"""))
        for (invalid in listOf("", "{}", """{"intent":"SEND"}""", """{"intent":"CONTINUE","goal":"send"}"""))
            assertEquals(Intent.UNCLEAR, LiveFollowUp.decode(invalid))
    }
}
