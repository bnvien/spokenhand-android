package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What is spoken may be as long as a message in the chat. */
class LongWordsTest {
    @get:Rule val folder = TemporaryFolder()
    private fun words(length: Int, start: String = "Write to Sam that") = start.padEnd(length - 4, 'x').let { it.replaceRange(start.length, start.length + 1, " ") + " end" }
    private val page = ScreenView("shop", "Shop", listOf(ScreenItem(1, "button", "Next", tappable = true)))

    private inner class Run(private val during: (AgentLoop) -> Unit = {}) : Hands, Brain {
        val asked = mutableListOf<String>()
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        override fun apps() = listOf("Shop")
        override fun observe() = page
        override fun perform(act: Act, view: ScreenView): Done = error("Nothing to do")
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            asked += goal
            if (asked.size == 1) during(loop)
            return Decision(Act.Ask("Which one?"), "Asking")
        }
        val loop = AgentLoop(this, this, AccessWindow.agent({ 0L }) { true }, liveRouter = LiveFollowUp { _, _, _ -> LiveFollowUp.Intent.CORRECT })
    }

    @Test fun aRequestOfTheLongestLengthIsTakenWhole() {
        for (length in listOf(601, 4_000)) Run().let { run ->
            assertEquals(AgentState.ASK, run.loop.start(words(length), "one").state)
            assertEquals(listOf(words(length)), run.asked)
        }
        // What the phone adds from before does not count.
        val follow = words(4_000, "And again") + LocalMoves.EARLIER + words(4_000) + ")"
        assertEquals(AgentState.ASK, Run().loop.start(follow, "one").state)
    }

    @Test fun aLongerOneIsRefusedAndNeverCut() {
        val run = Run()
        val result = run.loop.start(words(4_001), "one")
        assertEquals(AgentState.FAILED, result.state)
        assertTrue(run.asked.isEmpty())
    }

    @Test fun aLongCorrectionAndALongAnswerReachThePlanner() {
        val more = words(4_000, "No, tell Kim that")
        for (typed in listOf(true, false)) {
            val run = Run { assertTrue(if (typed) it.update(more, replace = false) else it.liveFollowUp(more)) }
            assertEquals(AgentState.ASK, run.loop.forDelivery(run.loop.start("Write to Sam", "one").also { }).state)
            assertTrue(more in run.asked.last())
            val answer = words(4_000, "The one who")
            assertTrue(run.loop.canAnswer(answer))
            assertFalse(run.loop.canAnswer(words(4_001)))
            run.loop.resume(answer)
            assertTrue(answer in run.asked.last() && more in run.asked.last())
        }
    }

    @Test fun theUnfinishedExchangeHoldsFiveOfThem() {
        val long = ("Nhắn cho Sam rằng ngày mai chúng ta gặp nhau ở quán cà phê ".repeat(80)).take(3_990)
        val exchange = (1..4).fold(ReviewExchange()) { all, n -> all.owner("$long $n") }.ask("Which one?").owner("Remember that the blue one is mine")
        assertEquals(6, exchange.wire().size)
        assertNotNull(exchange.clarification())
        assertTrue(exchange.said("the blue one is mine"))
        assertFalse(exchange.said("the red one is mine"))
    }

    @Test fun thePatternsForShortCommandsAreNotSlowedByALongText() {
        val texts = listOf("not ".repeat(1_000), " ".repeat(3_990) + "go home", "Remember that my wife is " + "Anna not ".repeat(440), "Velrin, ".repeat(500),
            "thanks, ".repeat(500), "a-".repeat(2_000), "okay ".repeat(800), "https://a.example/".padEnd(4_000, 'q'))
        val seal = object : Sealer {
            override fun seal(plain: ByteArray) = plain
            override fun open(sealed: ByteArray) = sealed
        }
        val memory = MemoryConversation(PersonalMemory(java.io.File(folder.root, "facts"), seal, { true }) { emptyList() })
        val began = System.nanoTime()
        for (text in texts) {
            Reflexes.quick(text); Reflexes.scrollOnly(text); Reflexes.settledMediaPause(text); Reflexes.incompletePlayback(text); Reflexes.appShortcut(text)
            Reflexes.settled(text, page, listOf("Shop")); ShortcutIntent.classify(text); MemoryConversation.command(text); MemoryConversation.english(text)
            SpokenStop.alone(text); Goodbye.closes(text); Goodbye.mentioned(text); SpokenResume.command(text); Notices.hide(text); AgentGate.check(text)
            memory.handles(text); memory.turn(text)
        }
        val ms = (System.nanoTime() - began) / 1_000_000
        assertTrue("$ms ms", ms < 1_500)
    }
}
