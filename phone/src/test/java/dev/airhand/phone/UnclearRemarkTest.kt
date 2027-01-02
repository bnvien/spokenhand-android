package dev.airhand.phone

import dev.airhand.phone.LiveFollowUp.Intent
import org.junit.Assert.*
import org.junit.Test

/** A remark that cannot be sorted, or one more than before, no longer ends the task. */
class UnclearRemarkTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private val task = "Find a kettle and write to Sam about it"
    private val page = ScreenView("fixture.shop", "Shop", listOf(
        ScreenItem(1, "button", "Next", tappable = true, area = listOf(0, 100, 400, 200)),
        ScreenItem(2, "field", "The blue one", hint = "Message", editable = true, area = listOf(0, 800, 800, 900)),
        ScreenItem(3, "button", "Send", tappable = true, area = listOf(820, 800, 1000, 900))), window = "w1")

    private inner class Run(val steps: List<Decision>, val sorted: () -> Intent = { Intent.UNCLEAR }) : Hands, Brain {
        val acts = mutableListOf<Act>()
        val asked = mutableListOf<String>()
        val pasts = mutableListOf<List<Turn>>()
        val warnings = mutableListOf<String>()
        /** Said while question number n is out, and while the warning is spoken. */
        var during: Map<Int, List<String>> = emptyMap()
        var inWarning: List<String> = emptyList()
        var sorts = 0
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        override fun apps() = listOf("Shop")
        override fun observe() = page
        override fun perform(act: Act, view: ScreenView): Done { acts += act; return Done.Changed(page) }
        override val spokenFinal = inertSpeech { words, _ -> warnings += words; inWarning.also { inWarning = emptyList() }.forEach { assertTrue(loop.liveFollowUp(it)) } }
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            asked += goal
            pasts += history
            during[asked.size]?.forEach { assertTrue(loop.liveFollowUp(it)) }
            return steps.getOrNull(asked.size - 1) ?: Decision(Act.GiveUp("Nothing more"), "Done")
        }
        val loop: AgentLoop = AgentLoop(this, this, AccessWindow.agent({ 0L }) { true }, liveRouter = LiveFollowUp { _, _, _ -> sorts++; sorted() })
        fun go() = loop.forDelivery(loop.start(task, "one"))
    }
    private val next = Decision(Act.Tap(1), "Looking further")
    private val send = Decision(Act.Tap(3), "Sending the message to Sam", Effect.COMMIT, recipient = "Sam", message = "The blue one")
    private val done = Decision(Act.Finish("Found it.", ""), "Done")

    @Test fun anUnclearRemarkDoesNotEndTheTask() {
        for (sorted in listOf({ Intent.UNCLEAR }, { error("no answer") })) {
            val run = Run(listOf(next, next, done), sorted).apply { during = mapOf(1 to listOf("Hmm, that one looks nice")) }
            assertEquals(AgentState.FINISH, run.go().state)
            assertEquals("The step chosen without the words never ran", listOf<Act>(Act.Tap(1)), run.acts)
            assertTrue(run.asked.drop(1).all { task in it && "Owner said: Hmm, that one looks nice" in it })
        }
    }

    @Test fun moreThanFiveRemarksAreAllHeard() {
        val said = listOf("black", "under fifty", "with a cable", "no, a Larch", "two litres", "and quiet", "from this year")
        for (intent in listOf(Intent.CONTINUE, Intent.CORRECT, Intent.UNCLEAR)) {
            val run = Run(List(8) { next } + done, { intent }).apply { during = said.withIndex().associate { (i, words) -> i + 1 to listOf(words) } }
            assertEquals("$intent", AgentState.FINISH, run.go().state)
            assertEquals(listOf(task) + said, run.loop.ownerWords)
            assertTrue(said.all { "Owner said: $it" in run.asked.last() })
        }
    }

    @Test fun aLineBreakInWhatWasHeardIsNoReasonToStop() {
        val run = Run(listOf(next, done)).apply { during = mapOf(1 to listOf("the blue\none", " ")) }
        assertEquals(AgentState.FINISH, run.go().state)
        assertEquals(listOf(task, "the blue one"), run.loop.ownerWords)
    }

    @Test fun aFinalActionWaitsForThePlannerToReadTheWords() {
        // Said while the planner chose Send, and said into the warning.
        for (warned in listOf(false, true)) {
            val run = Run(listOf(send, Decision(Act.Ask("Which one, then?"), "Asking")))
            if (warned) run.inWarning = listOf("Hmm, or the other") else run.during = mapOf(1 to listOf("Hmm, or the other"))
            assertEquals(AgentState.ASK, run.go().state)
            assertTrue("Nothing was sent", run.acts.isEmpty())
            assertEquals(if (warned) 1 else 0, run.warnings.size)
            assertTrue("Hmm, or the other" in run.asked.last())
        }
        // It goes out once the planner chose it with the words before it, and is announced as always.
        val run = Run(listOf(send, send, done)).apply { inWarning = listOf("Hmm, nice") }
        run.go()
        assertEquals(listOf<Act>(Act.Tap(3)), run.acts)
        assertEquals(2, run.warnings.size)
        assertTrue(run.pasts[1].last().result, run.pasts[1].last().result.startsWith("Not done."))
    }

    @Test fun waitAndStopStillEndIt() {
        val pause = Run(listOf(next, next, done), { Intent.PAUSE }).apply { during = mapOf(1 to listOf("Hold on a second")) }
        assertEquals("I paused here.", pause.go().summary)
        assertTrue(pause.acts.isEmpty())
        val stop = Run(listOf(next, next, done))
        val sorted = Run(listOf(next, next, done), { stop.loop.stop(); Intent.UNCLEAR })
        assertEquals(AgentState.FINISH, sorted.apply { during = mapOf(1 to listOf("Hmm")) }.go().state)
        assertEquals(AgentState.STOPPED, stop.go().state)
        assertTrue(stop.acts.isEmpty())
    }
}
