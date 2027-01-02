package dev.airhand.phone

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A saved detail reaches a page only after the planner has been asked whether the request points to it. */
class SavedDetailTest {
    @get:Rule val folder = TemporaryFolder()
    private val seal = object : Sealer {
        override fun seal(plain: ByteArray) = plain
        override fun open(sealed: ByteArray) = sealed
    }
    private val book by lazy { PersonalMemory(File(folder.root, "facts"), seal, { true }) { emptyList() }.apply {
        remember(PersonalFact("home", "8 Birch Lane, postcode 40999")) } }

    private inner class Form(val hint: String = "Street", val role: String = "field") : Hands {
        val typed = mutableListOf<String>()
        override fun apps() = listOf("Fir")
        override fun observe() = ScreenView("lab.fir", "Fir", listOf(ScreenItem(1, "heading", "Delivery"),
            ScreenItem(2, role, typed.lastOrNull().orEmpty(), hint = hint, editable = true)))
        override fun perform(act: Act, view: ScreenView): Done { typed += (act as Act.Type).text; return Done.Changed(observe()) }
    }
    private class Planner(val steps: List<Act>) : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        val told = mutableListOf<String>()
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            told += history.lastOrNull()?.result.orEmpty()
            return Decision(steps[minOf(told.size - 1, steps.lastIndex)], "Filling in")
        }
    }
    private fun run(words: String, form: Form, vararg acts: Act): Pair<AgentResult, Planner> {
        val planner = Planner(acts.toList())
        val use = checkNotNull(MemoryConversation(book).context(words))
        return AgentLoop(MemoryBrain(planner, use), form, AccessWindow.agent({ 0L }) { true }).start(words, "test") to planner
    }
    private val street = Act.Type(2, "8 Birch Lane")

    @Test fun itStaysOutHoweverOftenThePlannerTries() {
        val form = Form()
        val (result, planner) = run("When would the kettle come?", form, street, street, Act.Type(2, "40999"), Act.Ask("Which address should I use?"))
        assertEquals(AgentState.ASK, result.state)
        assertTrue(planner.told[1], planner.told[1].startsWith(AgentLoop.SAVED))
        assertTrue(form.typed.isEmpty())
    }

    @Test fun itIsTypedAtOnceWhenTheRequestPointsToIt() {
        val form = Form()
        run("When would the kettle come? Use my home address.", form, street, Act.Type(2, "40999"), Act.Ask("Done?"))
        assertEquals(listOf("8 Birch Lane", "40999"), form.typed)
    }

    @Test fun theFasterPlannerIsToldTheRule() {
        val rules = LineWire.basics
        assertTrue("Give a page only the personal details the owner gave for this request; a saved one counts only if the request points to it. If it needs another, Ask." in rules)
    }

    @Test fun yesToTheQuestionAboutItIsEnough() {
        val use = checkNotNull(MemoryConversation(book).context("When would the kettle come?"))
        val asked = listOf("When would the kettle come?", "May I use your saved home address?", "Yes.")
        assertNotNull(use.unsaid("8 Birch Lane", asked.take(1) + asked.last()))
        assertNull(use.unsaid("8 Birch Lane", asked))
    }

    @Test fun wordsOfTheRequestAndSearchesAreNotHeldUp() {
        val given = Form()
        run("Send the kettle to 8 Birch Lane", given, street, Act.Ask("Done?"))
        assertEquals(listOf("8 Birch Lane"), given.typed)
        val ordinary = Form("Search")
        run("When would the kettle come?", ordinary, street, Act.Ask("Which street?"))
        assertTrue(ordinary.typed.isEmpty())
        val search = Form("Tìm", "search")
        run("When would the kettle come?", search, street, Act.Ask("Done?"))
        assertEquals(listOf("8 Birch Lane"), search.typed)
    }

    @Test fun onlyTheSavedDetailItselfCounts() {
        val use = checkNotNull(MemoryConversation(book).context("Kettle"))
        assertNotNull(use.unsaid("Birch Lane 8, 40999", listOf("Kettle")))
        assertNull(use.unsaid("12 Elm Road", listOf("Kettle")))
        assertNull(use.unsaid("Lane", listOf("Kettle")))
    }

    @Test fun ordinaryWordsOfASavedSentenceAreNobodysDetail() {
        fun held(fact: String, text: String, owner: String): Boolean {
            val own = PersonalMemory(File(folder.root, "own"), seal, { true }) { emptyList() }
            own.list().forEach(own::delete)
            own.remember(PersonalFact("fact", fact))
            return checkNotNull(MemoryConversation(own).context(owner)).unsaid(text, listOf(owner)) != null
        }
        assertFalse(held("My son is allergic to peanuts", "My son is sick today, he will stay home.", "Write a note for the teacher, he is ill"))
        assertFalse(held("I like to sit in the front row", "The keys are in the drawer", "Take a note about where the keys went"))
        assertFalse(held("I get up at 7 am", "Lunch at 7 am", "Add it to the calendar"))
        assertTrue(held("We live at 8 Birch Lane", "8 Birch Lane", "When would the kettle come?"))
        assertTrue(held("You can reach me at 555 0100", "555 0100", "Fill in the form"))
        assertTrue(held("Write to sam@example.com for bills", "sam@example.com", "Sign up for the news"))
    }
}
