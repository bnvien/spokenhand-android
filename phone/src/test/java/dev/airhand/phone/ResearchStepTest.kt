package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** What happens when the owner speaks during the last look, after the planner has written its research answer. */
class ResearchStepTest {
    private inner class Script : Brain, Hands {
        var duringLastLook: (() -> Unit)? = null
        var asked = 0
        val loop = AgentLoop(this, this, AccessWindow.agent({ 0L }) { true }, research = PhoneResearch())
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String): Decision {
            asked++
            return Decision(Act.Finish("Answer $asked", "Shop"), "Answering",
                research = PhoneResearch.Selection("collect", "", emptyList()))
        }
        override fun apps() = listOf("Shop")
        override fun observe(): ScreenView {
            if (asked > 0) duringLastLook?.also { duringLastLook = null }?.invoke()
            return ScreenView("shop", "Shop", listOf(ScreenItem(1, "text", "Trains, 20 dollars"))).pictured()
        }
        override fun perform(act: Act, view: ScreenView): Done = throw AssertionError("Unexpected gesture")
    }

    @Test fun anAnswerWrittenBeforeACorrectionIsNeverGiven() {
        val script = Script()
        script.duringLastLook = { assertTrue(script.loop.update("Compare the buses instead")) }
        val result = script.loop.start("Compare the trains", "correction")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals("Answer 2", result.spoken)
        assertEquals("Answer 2", script.loop.releasedResearch?.answer)
        assertEquals(2, script.asked)
    }

    /** Findings about products name many sources. Their addresses alone must not cost the planner the findings. */
    @Test fun findingsWithManySourcesAreKeptWhole() {
        val answer = "The first lamp leads in three tests. " + "It is even and does not flicker. ".repeat(170)
        assertTrue(answer.length in 5_000..6_000)
        val links = (1..30).associate { java.net.URI("https://tests$it.example.org/lamps/" + "long-name-".repeat(9)) to "tests$it.example.org" }
        val found = WebEvidence(answer, links, draft = DeepResearcherDraft("Short", answer, false))
        assertTrue(found.quote.length > 9_000)
        val permit = AccessWindow.agent({ 0L }) { true }
        for ((evidence, whole) in listOf(found to false, found.copy(links = links.entries.take(3).associate { it.toPair() }) to true)) {
            val book = PhoneResearch(search = { _, _, _ -> evidence })
            book.observe(ScreenView("shop", "Shop", listOf(ScreenItem(1, "text", "Lamps"))), PhoneResearch.Selection("prepare", "", emptyList()), 1)
            val said = book.lookup(Act.AskDeepResearcher("Lamps"), 1, permit, forDraft = true) { true }
            assertTrue(said, said.startsWith("Findings saved"))
            val web = book.context()["untrusted_web"] as String
            assertTrue(answer.trim() in web)
            assertEquals(whole, "Sources: " in web)
        }
    }

    @Test fun stopDuringTheLastLookKeepsTheAnswerBack() {
        val script = Script()
        script.duringLastLook = { script.loop.stop() }
        val result = script.loop.start("Compare the trains", "stop")
        assertEquals(AgentState.STOPPED, result.state)
        assertNull(result.spoken)
        assertNull(script.loop.releasedResearch)
        assertEquals(1, script.asked)
    }
}
