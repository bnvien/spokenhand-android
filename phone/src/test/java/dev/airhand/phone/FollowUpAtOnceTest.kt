package dev.airhand.phone

import dev.airhand.phone.LiveFollowUp.Intent
import org.junit.Assert.*
import org.junit.Test

/** "Scroll down again", "just go home", "and go back" behind an earlier request need no planner. It still gets both. */
class FollowUpAtOnceTest {
    private val page = ScreenView("fixture.shop", "Shop", listOf(ScreenItem(1, "list", scrollable = true, area = listOf(0, 0, 1000, 900)), ScreenItem(2, "row", "Kettle", tappable = true, area = listOf(0, 100, 1000, 200))),
        window = "w1", frame = FrameStamp(1, intArrayOf(1))).pictured()
    private var session = SessionActions()

    private inner class Run(val move: Pair<String, String?>? = null, val sure: Double = 0.95, val sorted: Intent? = null) : Hands, Brain {
        val acts = mutableListOf<Act>()
        val asked = mutableListOf<String>()
        val heard = mutableListOf<String>()
        val moves = mutableListOf<Pair<List<String>, List<String>>>()
        private var screen = page
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        override fun apps() = listOf("Shop", "Clock")
        override fun observe() = screen
        override fun perform(act: Act, view: ScreenView): Done {
            acts += act
            screen = if (act is Act.OpenApp) page.copy(app = "fixture.clock", appName = act.name) else page.copy(items = page.items + ScreenItem(20 + acts.size, "row", "New ${acts.size}", area = listOf(0, 300, 1000, 400)))
            return if (act is Act.Control) Done.Unchanged(view, "Media volume is now 60%.") else Done.Changed(screen)
        }
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            asked += goal
            if (sorted != null) { val cut = java.util.concurrent.CountDownLatch(1); permit.bind { cut.countDown() }; if (cut.await(2, java.util.concurrent.TimeUnit.SECONDS)) throw java.io.IOException("Closed") }
            return Decision(Act.Ask("Which one?"), "Asking")
        }
        /** As [PhoneService] asks: whether a move may come of it is decided from the whole request, and the decision model hears the owner's own words. */
        private fun quick(goal: String): QuickChoice.Asked? {
            val (kind, app) = move ?: return null
            val asked = QuickChoice(emptyList(), { emptyList() }, true, { listOfNotNull(app) }) { body, _ ->
                heard += (((body["input"] as List<*>).single() as Map<*, *>)["content"] as List<*>).single().let { ((it as Map<*, *>)["data"] as Map<*, *>)["request"] as String }
                quickReply(kind, sure, app)
            }.begin(goal, listOf(goal), { "Shop" }, session.moves, AccessWindow.agent({ 1L }) { true })
            Thread.sleep(60)
            return asked
        }
        fun go(words: String, earlier: String?) = AgentLoop(this, this, AccessWindow.agent({ System.nanoTime() / 1_000_000 }) { true }, actions = session,
            quick = quick(words + earlier?.let { LocalMoves.EARLIER + it + ")" }.orEmpty()),
            liveRouter = sorted?.let { intent -> LiveFollowUp { active, incoming, _ -> moves += active to incoming; intent } })
            .let { loop -> loop.forDelivery(loop.start(words + earlier?.let { LocalMoves.EARLIER + it + ")" }.orEmpty(), "one")) }
    }
    private fun sure(kind: String, app: String? = null) = kind to app
    private val earlier = "Show me the kettles"

    @Test fun aPlainCommandRunsAtOnce() {
        for ((words, act) in listOf("Scroll down again" to Act.Scroll(null, Direction.DOWN), "Scroll up once more" to Act.Scroll(null, Direction.UP), "Just go home" to Act.Home,
            "And go back" to Act.Back, "And open Clock" to Act.OpenApp("Clock"))) {
            session = SessionActions()
            val run = Run()
            assertEquals(words, AgentState.FINISH, run.go(words, earlier).state)
            assertEquals(words, listOf<Act>(act), run.acts)
            assertTrue(words, run.asked.isEmpty())
        }
    }

    @Test fun theDecisionModelHearsTheRawWords() {
        val run = Run(sure("volume_up"))
        assertEquals(AgentState.FINISH, run.go("Turn it up a bit more", earlier).state)
        assertEquals(listOf("Turn it up a bit more"), run.heard)
        assertTrue(run.asked.isEmpty())
    }

    @Test fun whatThePhoneCannotDoGoesToThePlannerWithTheEarlierRequest() {
        for ((words, move) in listOf("And search for bookends" to null, "And the blue one too" to sure("none"),
            // Something is taken back or pointed at: only the request before says what is meant.
            "No, go back to the red one" to sure("back"), "Don't go home" to sure("home"), "Clock instead" to sure("open_app", "Clock"), "The other one" to sure("back"),
            // Of what? It would have to guess.
            "A bit more" to sure("volume_up"), "Again" to sure("volume_up"))) {
            session = SessionActions()
            val run = Run(move)
            assertEquals(words, AgentState.ASK, run.go(words, earlier).state)
            assertTrue(words, run.acts.isEmpty())
            assertEquals("Not a byte of it changed", listOf(words + LocalMoves.EARLIER + earlier + ")"), run.asked)
        }
    }

    @Test fun againMeansTheRequestBeforeIt() {
        Run().go("Scroll down", null)
        val run = Run(sorted = Intent.REPEAT)
        assertEquals(AgentState.FINISH, run.go("And again", "Scroll down").state)
        assertEquals(listOf<Act>(Act.Scroll(null, Direction.DOWN)), run.acts)
        assertEquals(listOf(listOf("Scroll down") to listOf("again")), run.moves)
        // Another request came between: the old move is not what is meant.
        val other = Run(sure("repeat"))
        assertEquals(AgentState.ASK, other.go("And again", "Turn the volume up").state)
        assertTrue(other.acts.isEmpty())
        val sorter = Run(sorted = Intent.REPEAT)
        sorter.go("Once more", "Turn the volume up")
        assertTrue(sorter.acts.isEmpty() && sorter.moves.isEmpty())
    }

    @Test fun aChainOfRepeatsKeepsItsRequest() {
        assertTrue(LocalMoves.follows("One more time" + LocalMoves.EARLIER + "Scroll up)", listOf("Scroll up")))
        assertTrue(LocalMoves.follows("One more time" + LocalMoves.EARLIER + "Scroll up)", listOf("And again" + LocalMoves.EARLIER + "Scroll up)")))
        assertFalse(LocalMoves.follows("One more time" + LocalMoves.EARLIER + "Scroll up)", listOf("Scroll down")))
        assertTrue(LocalMoves.follows("Next", listOf("Scroll down")))
        assertEquals("go back", LocalMoves.said("And then go back" + LocalMoves.EARLIER + "Open Shop)"))
        assertEquals("and go back", LocalMoves.said("and go back"))
    }
}
