package dev.airhand.phone

import dev.airhand.phone.LiveFollowUp.Intent
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** New words that replace a running task are a request like any other: a plain command needs no planner. */
class ReplacedTaskTest {
    private val list = ScreenItem(1, "list", "", scrollable = true, area = listOf(0, 0, 1000, 1000))
    private val plain = page(list, button(2, "Basket"), button(3, "Details"))
    private fun button(ref: Int, text: String, id: String = "") = ScreenItem(ref, "button", text, tappable = true, area = listOf(0, ref * 80, 900, ref * 80 + 60), id = id)
    private fun page(vararg items: ScreenItem) = ScreenView("fixture.shop", "Shop", items.toList(), window = "w1", frame = FrameStamp(1, intArrayOf(1))).pictured()
    private val TASK = "Compare the two kettles in the shop"

    private inner class Run(val steps: List<Decision>, val sorted: Intent? = Intent.REPLACE, val move: QuickChoice.Asked? = null, var screen: ScreenView = plain,
                            /** Which question the owner speaks into, and what they say. */
                            val at: Int = 1, vararg val said: String) : Hands, Brain {
        val acts = mutableListOf<Act>()
        val asked = mutableListOf<String>()
        val pasts = mutableListOf<List<Turn>>()
        val before = mutableListOf<List<SaidBefore>>()
        val told = mutableListOf<String>()
        val records = mutableListOf<String>()
        var sorts = 0
        /** What GPT-6 Luna was asked about after the first request. [move]: its answer. */
        val heardAll = mutableListOf<List<String>>()
        val heard get() = heardAll.size
        var looks = 0
        val session = SessionActions()
        var during: (Act) -> Unit = {}
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        override fun apps() = listOf("Shop", "Clock", "Maps")
        override fun observe(): ScreenView { looks++; return screen }
        override fun quickLook() = screen
        override fun perform(act: Act, view: ScreenView): Done {
            during(act)
            acts += act
            val after = screen.copy(items = screen.items + button(20 + acts.size, "New ${acts.size}"))
            if (act is Act.OpenApp) screen = after.copy(app = "fixture." + act.name.lowercase(), appName = act.name)
            else if (act !is Act.Tap || act.playbackPause == null) screen = after
            else screen = screen.copy(items = screen.items.map { if (it.ref == act.ref) it.copy(text = if (act.playbackPause == true) "Play video" else "Pause video") else it })
            return Done.Changed(screen)
        }
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            asked += goal
            pasts += history
            before += view.before
            if (asked.size == at && said.isNotEmpty()) {
                said.forEach { assertTrue(loop.liveFollowUp(it)) }
                // A real connection ends here: the question was closed.
                val cut = CountDownLatch(1)
                permit.bind { cut.countDown() }
                assertTrue(cut.await(5, TimeUnit.SECONDS))
                throw java.io.IOException("Closed")
            }
            return steps.getOrNull(asked.size - 1) ?: Decision(Act.GiveUp("Nothing more"), "Done")
        }
        val loop = AgentLoop(this, this, AccessWindow.agent({ System.nanoTime() / 1_000_000 }) { true }, actions = session,
            onAct = { told += it }, onEvent = { records += it }, askQuick = { words -> heardAll += words; move },
            liveRouter = LiveFollowUp { _, _, _ -> sorts++; sorted ?: error("Sorted") })
        fun go(words: String = TASK) = loop.forDelivery(loop.start(words, "one"))
    }

    private val open = listOf(SaidBefore("With the long handle", 8))

    @Test fun whatWasSaidBeforeTheOldTaskEndsWithIt() {
        val back = Run(listOf(swipe), at = 2, said = arrayOf("Go back"))
        back.loop.start(AgentLoop.Request(TASK, before = open), "one")
        assertEquals("At once, as ever", listOf(swipe.act, Act.Back), back.acts)
        assertFalse("Go back" in back.asked)
        val other = Run(listOf(swipe), at = 2, said = arrayOf("How many stars does the blue one have"))
        other.loop.start(AgentLoop.Request(TASK, before = open), "one")
        assertEquals(open to emptyList<SaidBefore>(), other.before.first() to other.before.last())
        assertEquals("How many stars does the blue one have", other.asked.last())
    }

    @Test fun theSameWordsTwiceAreStillARequest() {
        val run = Run(listOf(swipe), Intent.REPLACE, at = 9)
        run.during = { if (run.acts.isEmpty()) assertTrue(run.loop.liveFollowUp("Show me the lids", listOf(SaidBefore("Show me the lids", 8)))) }
        run.loop.start(AgentLoop.Request(TASK), "one")
        assertEquals("Show me the lids" to 1, run.asked.last() to run.before.last().size)
    }

    @Test fun whatIsSaidBeforeNewWordsGoesWithThemToTheTask() {
        for (sorted in listOf(Intent.REPLACE, Intent.CONTINUE)) {
            lateinit var exchange: ReviewExchange
            val run = Run(listOf(swipe), sorted, at = 2)
            run.during = { assertTrue(run.loop.liveFollowUp("Go back", listOf(SaidBefore("When the page has loaded", 8)))) }
            run.loop.start(AgentLoop.Request(TASK), "one")
            exchange = run.loop.exchange
            assertFalse("$sorted: not a command alone", Act.Back in run.acts)
            if (sorted == Intent.REPLACE) assertEquals("Go back" to listOf("When the page has loaded"), run.asked.last() to run.before.last().map { it.words })
            else assertTrue(run.asked.last(), run.asked.last().endsWith("Owner said: When the page has loaded\nOwner said: Go back"))
            if (sorted == Intent.CONTINUE) assertEquals(listOf("When the page has loaded", "Go back"), exchange.wire().mapNotNull { it["owner"] }.takeLast(2))
        }
    }

    private val swipe = Decision(Act.Scroll(1, Direction.DOWN), "Further down")

    @Test fun aPlainCommandInPlaceOfTheTaskRunsAtOnce() {
        for (move in listOf(null, quickAnswer("back"))) for ((words, act) in listOf("Go home" to Act.Home, "Go back" to Act.Back, "Scroll down" to Act.Scroll(null, Direction.DOWN),
            "Open Clock" to Act.OpenApp("Clock"), "Could you go to the home screen please?" to Act.Home)) {
            val run = Run(listOf(swipe), move = move, at = 2, said = arrayOf(words))
            val result = run.go()
            assertEquals(words, AgentState.FINISH, result.state)
            assertTrue(words, result.quiet)
            assertEquals("Nothing of the old task went on", listOf(swipe.act, act), run.acts)
            assertFalse("The planner was not asked about it", words in run.asked)
            assertEquals(words, 1, run.sorts)
            assertTrue("The fixed patterns come first", run.records.none { it.startsWith("quick=") })
            assertEquals("What the next request may lean on", listOf(words), run.loop.ownerWords)
            assertEquals("What the planner and the voice learn", 2, run.told.size)
            assertFalse(words, "kettle" in result.summary)
        }
    }

    @Test fun lunaIsAskedAgainForOtherWords() {
        val on = Run(listOf(swipe), move = quickAnswer("home"), at = 2, said = arrayOf("away from here, the home screen"))
        assertEquals(AgentState.FINISH, on.go().state)
        assertEquals(listOf(swipe.act, Act.Home), on.acts)
        assertEquals("Once, about the new words alone", listOf(listOf("away from here, the home screen")), on.heardAll)
        assertFalse("away from here, the home screen" in on.asked)
        assertTrue("quick=home while_thinking=false" in on.records)
        // Without it, or when it is unsure, the planner gets the words alone, once.
        for (move in listOf(null, quickAnswer("home", sure = 0.6))) {
            val off = Run(listOf(swipe), move = move, at = 2, said = arrayOf("away from here, the home screen"))
            assertEquals(AgentState.GIVEUP, off.go().state)
            assertEquals("away from here, the home screen", off.asked.last())
            assertTrue("Nothing of the old task is told as its past", off.pasts.last().isEmpty())
            assertEquals(1, off.heard)
        }
    }

    @Test fun pauseTheVideoInPlaceOfATaskIsPressedOnThePage() {
        val player = page(button(4, "Pause video", id = "player_pause"))
        val run = Run(emptyList(), screen = player, at = 1, said = arrayOf("Pause the video"))
        val result = run.go()
        assertEquals("Paused.", result.summary)
        assertEquals(listOf<Act>(Act.Tap(4, playbackPause = true)), run.acts)
        // Without a player in sight the planner decides, as before.
        val none = Run(emptyList(), at = 1, said = arrayOf("Pause the video"))
        none.go()
        assertTrue(none.acts.isEmpty())
        assertEquals("Pause the video", none.asked.last())
    }

    @Test fun wordsThatBelongToTheTaskStayWithThePlanner() {
        for (intent in listOf(Intent.CONTINUE, Intent.CORRECT)) for (words in listOf("Go home", "Scroll down")) {
            val run = Run(listOf(swipe), sorted = intent, move = quickAnswer("home"), at = 2, said = arrayOf(words))
            run.go()
            assertEquals("$intent $words", listOf<Act>(swipe.act), run.acts)
            assertTrue(words in run.asked.last() && "kettles" in run.asked.last())
            assertEquals(0, run.heard)
        }
        val pause = Run(listOf(swipe), sorted = Intent.PAUSE, move = quickAnswer("pause"), at = 2, said = arrayOf("Pause"))
        assertEquals("I paused here.", pause.go().summary)
        assertEquals(listOf<Act>(swipe.act), pause.acts)
    }

    @Test fun aRequestInPiecesIsThePlanners() {
        val run = Run(listOf(swipe), move = quickAnswer("home"), at = 2, said = arrayOf("Next", "Go home"))
        run.go()
        assertEquals(listOf<Act>(swipe.act), run.acts)
        assertTrue("What was asked for and not done is not lost", "Next" in run.asked.last() && "Go home" in run.asked.last())
    }

    @Test fun afterAChangeThePlannerSumsUp() {
        val change = Decision(Act.Tap(2), "Into the basket", Effect.CHANGE)
        val run = Run(listOf(change), move = quickAnswer("home"), at = 2, said = arrayOf("Go home"))
        run.go()
        assertEquals(listOf<Act>(Act.Tap(2)), run.acts)
        assertEquals("Go home", run.asked.last())
    }

    @Test fun anAnswerToAQuestionIsNoNewRequest() {
        val run = Run(listOf(Decision(Act.Ask("Which kettle?"), "Asking")), move = quickAnswer("home"), at = 9)
        assertEquals(AgentState.ASK, run.go().state)
        run.loop.resume("Go home")
        assertTrue(run.acts.isEmpty())
        assertTrue("Which" !in run.asked.last() && "Go home" in run.asked.last() && "kettles" in run.asked.last())
        assertEquals(0, run.heard)
    }

    @Test fun aPageThatNeverRestsHoldsUpNoCommand() {
        val restless = plain.copy(frame = FrameStamp(1, intArrayOf(1), late = true))
        val run = Run(listOf(swipe), screen = restless, at = 2, said = arrayOf("Go home"))
        assertEquals(AgentState.FINISH, run.go().state)
        assertEquals(listOf(swipe.act, Act.Home), run.acts)
        // The same as a call's new request: one look and no wait for a picture.
        val fresh = Run(emptyList(), screen = restless, at = 9)
        assertEquals(AgentState.FINISH, fresh.go("Go home").state)
        assertEquals(listOf<Act>(Act.Home), fresh.acts)
        assertEquals(1, fresh.looks)
        assertTrue(fresh.asked.isEmpty())
    }

    @Test fun theModelsAnswerIsTriedAgainOnANewerLook() {
        // The button comes with the second look.
        val run = object {
            var looks = 0
        }
        val early = page(list).copy(frame = FrameStamp(1, intArrayOf(1), late = true))
        val hands = object : Hands {
            val acts = mutableListOf<Act>()
            override fun apps() = listOf("Shop")
            override fun observe() = if (run.looks++ == 0) early else page(list, ScreenItem(5, "button", "Next photo", tappable = true, area = listOf(0, 900, 400, 990)))
            override fun perform(act: Act, view: ScreenView): Done { acts += act; return Done.Changed(view.copy(items = view.items + button(7, "Books"))) }
        }
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) = error("Asked")
        }
        val records = mutableListOf<String>()
        val loop = AgentLoop(brain, hands, AccessWindow.agent({ 1L }) { true }, onEvent = { records += it }, quick = quickAnswer("next"))
        assertEquals(AgentState.FINISH, loop.start("the one after this", "one").state)
        assertEquals(listOf<Act>(Act.Tap(5)), hands.acts)
        assertEquals(1, records.count { it.startsWith("quick=") })
    }

    // A move sideways without anything that fills its list: the phone cannot tell where it stands, so the planner looks.
    private val row = ScreenItem(1, "list", "", scrollable = true, axis = "horizontal", area = listOf(0, 200, 1000, 600))
    private val unreadable = page(row, button(3, "Card"))
    private val still = Decision(Act.Scroll(1, Direction.RIGHT), "The next photo", following = listOf(Decision(Act.Finish("The next one", "", announce = false), "Done")))

    @Test fun alsoAfterTheEndingOnlyTheSortingReplacesATask() {
        val run = Run(listOf(still), screen = unreadable, at = 2, said = arrayOf("Go home"))
        assertEquals(AgentState.FINISH, run.go().state)
        assertTrue(run.records.toString(), "move_end=planner" in run.records)
        assertEquals(listOf(still.act, Act.Home) to 1, run.acts to run.sorts)
        val kept = Run(listOf(still), sorted = Intent.CONTINUE, screen = unreadable, at = 2, said = arrayOf("Go home"))
        kept.go()
        assertEquals(listOf(still.act) to 1, kept.acts to kept.sorts)
        assertTrue("kettles" in kept.asked.last() && "Go home" in kept.asked.last())
    }

    @Test fun aMoveThatHasBegunIsFinishedFirst() {
        val run = Run(listOf(swipe))
        run.during = { act ->
            if (act is Act.Scroll) {
                assertTrue(run.loop.liveFollowUp("Go home"))
                Thread.sleep(150)
                assertTrue("Nothing overtakes it", run.acts.isEmpty())
            }
        }
        assertEquals(AgentState.FINISH, run.go().state)
        assertEquals(listOf(swipe.act, Act.Home) to 1, run.acts to run.sorts)
    }

    @Test fun stopEndsTheNewRequestToo() {
        val run = Run(listOf(swipe), at = 2, said = arrayOf("Go home"))
        run.during = { act -> if (act == Act.Home) run.loop.stop() }
        assertEquals(AgentState.STOPPED, run.go().state)
        assertTrue("Go home" !in run.asked)
    }
}
