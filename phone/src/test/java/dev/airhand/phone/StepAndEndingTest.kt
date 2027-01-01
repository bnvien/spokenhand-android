package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A step and its ending in one answer: the ending counts only once the phone itself saw that the step did what it was
 * meant to, and otherwise the planner gets the new picture. */
class StepAndEndingTest {
    private val permit = AccessWindow.agent({ System.nanoTime() / 1_000_000 }) { true }
    private val notes = mutableListOf<String>()
    private var asked = 0

    private inner class Phone : Hands {
        var front = "Notes"
        /** What a step leads to, when not where it should. */
        var lands: String? = null
        /** How long the new screen takes to be in front. */
        var lateMs = 0L
        var unreadable = false
        var knowsHome = true
        var during: () -> Unit = {}
        var checking: () -> Unit = {}
        val acts = mutableListOf<Act>()
        private var next = front
        private var at = 0L
        private var id = 0L
        private fun now(): String { if (System.nanoTime() >= at) front = next; return front }
        private fun page() = now().let { ScreenView(it.lowercase(), it, listOf(ScreenItem(1, "Text", "Page of $it", area = listOf(0, 0, 1000, 100)),
            ScreenItem(2, "switch", "Quiet mode", tappable = true, area = listOf(0, 200, 1000, 300))), window = it, id = ++id,
            unreadable = unreadable && acts.isNotEmpty()) }
        override fun apps() = listOf("Clock", "Shop", "Notes")
        override fun observe() = page()
        override fun atHome(): ScreenView? { checking(); return page().takeIf { knowsHome && it.appName == "Home" } }
        override fun opened(name: String): ScreenView? { checking(); return page().takeIf { it.appName == name } }
        override fun perform(act: Act, view: ScreenView): Done {
            acts += act
            during()
            next = lands ?: when (act) { Act.Home -> "Home"; is Act.OpenApp -> act.name; else -> front }
            at = System.nanoTime() + lateMs * 1_000_000
            return Done.Changed(page())
        }
    }
    private val phone = Phone()

    private val home = Decision(Act.Home, "Go home")
    private fun open(app: String) = Decision(Act.OpenApp(app), "Open $app")
    private fun ending(evidence: String = "", endCall: Boolean = true) =
        Decision(Act.Finish("All done.", evidence, announce = false, endCall = endCall), "Done")
    private fun Decision.then(vararg next: Decision) = copy(following = next.toList())
    /** As the planner writes it: every step after the first one is named, and runs on the screen that is there then. */
    private fun written(vararg steps: Pair<String, String>) = LineWire.decode(steps.joinToString(",", """{"steps":[""", """],"notes":""}""") { (act, effect) ->
        """{"note":"Working","effect":"$effect","act":$act}""" }, phone.observe())
    private val goHome = """{"op":"Home"}""" to "NONE"
    private fun opens(app: String) = """{"op":"OpenApp","text":"$app"}""" to "NONE"
    private val ends = """{"op":"Finish","text":"All done.","evidence":"","announce":false,"photo":"","again":[],"end_call":true}""" to "NONE"
    private fun toggle(effect: String) = """{"op":"Tap","target":{"label":"Quiet mode","role":"switch","others":[]}}""" to effect
    private val looked = Decision(Act.GiveUp("Looked at the picture"), "Look")

    private fun brain(vararg answers: Decision) = object : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            history.lastOrNull()?.let { notes += it.result }
            return answers[minOf(asked++, answers.lastIndex)]
        }
    }
    private fun loop(vararg answers: Decision) = AgentLoop(brain(*answers), phone, permit)
    private fun run(vararg answers: Decision) = loop(*answers).start(GOAL, "one")

    private fun ended(result: AgentResult) {
        assertEquals(AgentState.FINISH, result.state)
        assertTrue(result.endCall)
        assertEquals("One question", 1, asked)
    }
    private fun askedAgain(result: AgentResult) {
        assertNotEquals(AgentState.FINISH, result.state)
        assertFalse(result.endCall)
        assertTrue("The planner looked", asked > 1)
    }

    @Test fun theHomeScreenAndItsEndingNeedOneQuestion() = ended(run(home.then(ending())))
    @Test fun anOpenedAppAndItsEndingNeedOneQuestion() = ended(run(open("Clock").then(ending())))
    @Test fun severalSuchStepsNeedOneQuestion() {
        ended(run(written(opens("Clock"), goHome, opens("Shop"), ends)))
        assertEquals(listOf(Act.OpenApp("Clock"), Act.Home, Act.OpenApp("Shop")), phone.acts)
    }
    @Test fun anEndingWithoutTheEndOfACallIsTheSame() {
        val result = run(home.then(ending(endCall = false)))
        assertEquals(AgentState.FINISH to false, result.state to result.endCall)
        assertEquals(1, asked)
    }
    @Test fun aSlowScreenIsWaitedFor() { phone.lateMs = 600; ended(run(open("Clock").then(ending()))) }

    @Test fun anotherScreenInFrontGoesToThePlanner() {
        phone.lands = "Shop"
        askedAgain(run(home.then(ending()), looked))
        assertTrue(notes.any { "cannot tell" in it })
    }
    @Test fun anotherAppInFrontGoesToThePlanner() { phone.lands = "Shop"; askedAgain(run(open("Clock").then(ending()), looked)) }
    @Test fun aPageThatCannotBeReadGoesToThePlanner() { phone.unreadable = true; askedAgain(run(open("Clock").then(ending()), looked)) }
    @Test fun aPhoneThatCannotTellItsHomeScreenAsksThePlanner() { phone.knowsHome = false; askedAgain(run(home.then(ending()), looked)) }

    @Test fun anEarlierStepThatWentWrongIsNotCoveredByTheLastOne() {
        phone.during = { phone.lands = if (phone.acts.last() == Act.Home) null else "Shop" }
        askedAgain(run(written(opens("Clock"), goHome, ends), looked))
        assertEquals(listOf(Act.OpenApp("Clock"), Act.Home), phone.acts)
    }

    @Test fun aChangeOrATapInTheSameAnswerIsNeverCovered() {
        for (answer in listOf(written(toggle("CHANGE"), goHome, ends), written(toggle("NONE"), goHome, ends),
            written(opens("Clock"), toggle("CHANGE"), goHome, ends), written("""{"op":"Home"}""" to "CHANGE", ends))) {
            asked = 0
            phone.acts.clear()
            askedAgain(AgentLoop(brain(answer, looked), phone, AccessWindow.agent({ System.nanoTime() / 1_000_000 }) { true }).start(GOAL, "one"))
            assertEquals("Every step still ran", Act.Home, phone.acts.last())
        }
    }

    @Test fun aSpokenEndingWithoutTextToFindWaitsForALook() {
        for (first in listOf(goHome, opens("Clock"))) {
            asked = 0
            phone.acts.clear()
            askedAgain(AgentLoop(brain(written(first, ends.first.replace("\"announce\":false", "\"announce\":true") to "NONE"), looked), phone,
                AccessWindow.agent({ System.nanoTime() / 1_000_000 }) { true }).start(GOAL, "one"))
            assertEquals("The step ran once", 1, phone.acts.size)
        }
    }

    @Test fun aNewQuestionStartsAnew() {
        // The planner saw the change on a new picture, then went home and ended.
        val result = run(Decision(Act.Tap(2), "Quiet mode on", Effect.CHANGE), home.then(ending()))
        assertEquals(AgentState.FINISH to 2, result.state to asked)
        assertTrue(result.endCall)
    }

    @Test fun anEndingThatNamesTextStillNeedsThatText() {
        askedAgain(run(home.then(ending(evidence = "Twelve new notes")), looked))
        assertTrue(notes.any { "evidence text is not on the screen" in it })
    }

    @Test fun newWordsBeforeTheEndingWithdrawIt() {
        for (moment in listOf("step", "check")) {
            asked = 0
            phone.acts.clear()
            lateinit var running: AgentLoop
            var said = false
            val speak = { if (!said) { said = true; assertTrue(running.liveFollowUp("and open the clock")) } }
            phone.during = { if (moment == "step") speak() }
            phone.checking = { if (moment == "check") speak() }
            running = AgentLoop(object : Brain {
                override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) =
                    if (asked++ == 0) home.then(ending()) else open("Clock").then(ending(endCall = false))
            }, phone, AccessWindow.agent({ System.nanoTime() / 1_000_000 }) { true }, liveRouter = object : LiveFollowUp {
                override fun decide(active: List<String>, incoming: List<String>, permit: AccessWindow) = LiveFollowUp.Intent.CONTINUE
            })
            val result = running.start(GOAL, "one")
            assertEquals(moment, AgentState.FINISH, result.state)
            assertFalse(moment, result.endCall)
            assertTrue(moment, Act.OpenApp("Clock") in phone.acts)
        }
    }

    @Test fun stopDuringTheCheckEndsWithoutTheEnding() {
        lateinit var running: AgentLoop
        phone.lands = "Shop"
        phone.checking = { running.stop() }
        running = loop(home.then(ending()), looked)
        val result = running.start(GOAL, "one")
        assertNotEquals(AgentState.FINISH, result.state)
        assertFalse(result.endCall)
        assertEquals(1, asked)
    }

    private companion object { const val GOAL = "Tidy up, then finish for today" }
}
