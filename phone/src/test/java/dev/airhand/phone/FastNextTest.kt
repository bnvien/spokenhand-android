package dev.airhand.phone

import dev.airhand.phone.LiveFollowUp.Intent
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** "Next", "next" without the wait: old answers are dropped, words are sorted beside the planner, and a plain repeat of a
 * harmless move runs without it. */
class FastNextTest {
    private val permit = AccessWindow.agent({ System.nanoTime() / 1_000_000 }) { true }
    private var session = SessionActions()
    private val prompts = mutableListOf<String>()
    private val notes = mutableListOf<String>()
    private val asked = java.util.concurrent.atomic.AtomicInteger()

    /** Eight photos, one at a time, in a list that moves sideways. */
    private inner class Gallery : Hands {
        var photo = 1
        var window = "shop#1"
        var between = false
        /** All photos carry the same words. What tells them apart is the picture, or nothing at the last one. */
        var alike = false
        var turns = true
        var id = 0L
        val acts = java.util.concurrent.CopyOnWriteArrayList<Act>()
        var during: () -> Unit = {}
        var looking: () -> Unit = {}
        override fun apps() = listOf("Shop", "Clock")
        override fun observe(): ScreenView { looking(); return view() }
        fun view(): ScreenView {
            val photo = if (alike) 0 else photo
            val photos = if (between) listOf(ScreenItem(2, "Button", "Photo $photo", tappable = true, area = listOf(0, 200, 400, 600)),
                ScreenItem(3, "Button", "Photo ${photo + 1}", tappable = true, area = listOf(400, 200, 1000, 600)))
                else listOf(ScreenItem(2, "Button", "Photo $photo", tappable = true, area = listOf(0, 200, 1000, 600)))
            return ScreenView("shop", "Shop", listOf(ScreenItem(1, "List", scrollable = true, axis = "horizontal", area = listOf(0, 200, 1000, 600))) +
                photos + ScreenItem(9, "Text", "Sample shop", area = listOf(0, 0, 1000, 60)) + ScreenItem(10, "Button", "Buy", tappable = true, area = listOf(0, 800, 1000, 900)),
                window = window, id = ++id).pictured()
        }
        override fun perform(act: Act, view: ScreenView): Done {
            acts += act
            during()
            when (act) {
                is Act.Scroll -> photo += if (act.direction == Direction.RIGHT) 1 else -1
                is Act.Tap -> window = "shop#2"
                else -> Unit
            }
            return if (!alike) Done.Changed(view()) else if (turns) Done.Changed(view(), turned = true) else Done.Unchanged(view())
        }
        val swipes get() = acts.count { it is Act.Scroll }
    }
    private val hands = Gallery()

    private val swipe = Decision(Act.Scroll(1, Direction.RIGHT), "Next photo")
    private val back = Decision(Act.Scroll(1, Direction.LEFT), "Photo before")
    private val told = Decision(Act.Finish("A red lamp", "Photo", announce = true), "Done")
    private val shown = Decision(Act.Finish("The next photo", "", announce = false), "Done")
    private val both = swipe.copy(following = listOf(shown))

    /** A planner whose call ends when its permit is closed, as a real connection does. */
    private fun planner(answer: (Int, AccessWindow) -> Decision) = object : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            prompts += goal
            history.lastOrNull()?.let { notes += it.result }
            return answer(asked.getAndIncrement(), permit)
        }
    }
    private fun hang(permit: AccessWindow): Nothing {
        val cut = CountDownLatch(1)
        permit.bind { cut.countDown() }
        assertTrue("The question was not dropped", cut.await(5, TimeUnit.SECONDS))
        throw java.io.IOException("Closed")
    }

    private val moves = java.util.concurrent.CopyOnWriteArrayList<String?>()
    private fun router(answer: (List<String>, List<String>) -> Intent) = object : LiveFollowUp {
        override fun decide(active: List<String>, incoming: List<String>, permit: AccessWindow) = answer(active, incoming)
        override fun decide(active: List<String>, incoming: List<String>, move: String?, permit: AccessWindow): Intent {
            moves += move
            return answer(active, incoming)
        }
    }
    private fun loop(brain: Brain, permit: AccessWindow = this.permit, router: LiveFollowUp) =
        AgentLoop(brain, hands, permit, actions = session, liveRouter = router)
    private fun fresh() = AccessWindow.agent({ System.nanoTime() / 1_000_000 }) { true }
    private fun AgentLoop.run(words: String, id: String) = forDelivery(start(words, id))
    /** "Next photo", moved and ended in one answer. */
    private fun first() = loop(planner { _, _ -> both }, fresh(), router { _, _ -> fail("No words to sort"); Intent.UNCLEAR }).run("Next photo", "one")

    @Test fun aMoveAndItsEndingComeInOneAnswer() {
        val result = first()
        assertEquals(AgentState.FINISH, result.state)
        assertTrue(result.quiet)
        assertEquals(1 to 1, asked.get() to hands.swipes)
    }

    @Test fun aPhotoWithTheSameWordsCountsAndIsRepeated() {
        hands.alike = true
        assertEquals(AgentState.FINISH, first().state)
        for (n in 2..4) assertEquals(AgentState.FINISH, loop(planner { _, permit -> hang(permit) }, fresh(), router { _, _ -> Intent.REPEAT }).run("Next", "run $n").state)
        assertEquals("The planner was asked for the first one alone", 4, hands.swipes)
        // At the last photo it is the planner's again, which is told that nothing came.
        hands.turns = false
        val end = loop(planner { _, _ -> Decision(Act.GiveUp("The last one"), "Done") }, fresh(), router { _, _ -> Intent.REPEAT }).run("Next", "last")
        assertEquals(AgentState.GIVEUP, end.state)
    }

    @Test fun thePlannerHearsThatSuchAPhotoCame() {
        hands.alike = true
        loop(planner { n, _ -> if (n < 4) swipe else told }, router = router { _, _ -> Intent.UNCLEAR }).run("Show me the fifth photo", "one")
        assertEquals(4, notes.size)
        for (note in notes) assertTrue(note, "changed" in note && "same" !in note && "Screen seen" !in note)
    }

    @Test fun aPhotoBetweenTwoIsNotAccepted() {
        hands.between = true
        val result = loop(planner { n, _ -> if (n == 0) both else Decision(Act.GiveUp("Between two"), "Done") }, router = router { _, _ -> Intent.UNCLEAR }).run("Next photo", "one")
        assertEquals(AgentState.GIVEUP, result.state)
        assertTrue(notes.any { "cannot tell" in it })
    }

    @Test fun aPageThatTellsItsNewPlacesLateIsReadAgain() {
        var moved = 0L
        hands.during = { hands.between = true; moved = System.nanoTime() }
        hands.looking = { if (moved > 0 && System.nanoTime() - moved > 300_000_000) hands.between = false }
        assertEquals(AgentState.FINISH, first().state)
        assertEquals(1 to 1, asked.get() to hands.swipes)
        // The same for a repeat, which must not reach the planner either: it might move once more.
        assertEquals(AgentState.FINISH, loop(planner { _, permit -> hang(permit) }, fresh(), router { _, _ -> Intent.REPEAT }).run("Next", "two").state)
        assertEquals(2, hands.swipes)
    }

    @Test fun aNextPhotoThatShowedAtTheEdgeCounts() {
        fun page(n: Int, left: Int) = hands.view().copy(items = listOf(ScreenItem(1, "List", scrollable = true, axis = "horizontal", area = listOf(0, 200, 1000, 600)),
            ScreenItem(2, "Button", "Photo $n", area = listOf(left, 200, left + 850, 600)), ScreenItem(3, "Button", "Photo ${n + 1}", area = listOf(left + 860, 200, 1000, 600))))
        val move = Act.Scroll(1, Direction.RIGHT)
        assertTrue(LastMove.whole(move, page(1, 75), page(2, 75)))
        assertFalse("Not moved", LastMove.whole(move, page(1, 75), page(1, 75)))
        assertFalse("Off the middle", LastMove.whole(move, page(1, 75), page(2, 135)))
    }

    // ---- Only a photo or a video has to stand in the middle.
    private fun shop(vararg items: ScreenItem) = ScreenView("shop", "Shop", listOf(ScreenItem(1, "list", scrollable = true, axis = "horizontal", area = listOf(0, 200, 1000, 600))) + items, window = "shop#1")
    private fun card(ref: Int, text: String, left: Int, right: Int, role: String = "row") = ScreenItem(ref, role, text, tappable = true, area = listOf(left, 200, right, 600))

    @Test fun aRowOfCardsMayStopAnywhere() {
        val right = Act.Scroll(1, Direction.RIGHT)
        val before = shop(card(2, "Kettle", 0, 300), card(3, "Lamp", 310, 610), card(4, "Chair", 620, 920))
        val after = shop(card(2, "Lamp", 0, 210), card(3, "Chair", 220, 520), card(4, "Table", 530, 830))
        assertTrue(LastMove.whole(right, before, after))
        assertFalse("Nothing new", LastMove.whole(right, before, before))
        assertFalse("The next photo was asked for, and none is seen in the middle", LastMove.whole(right, before, after, asked = true))
        // Wide cards that are no photos, half way.
        assertTrue(LastMove.whole(right, shop(card(2, "Morning walk · Nora", 0, 1000)), shop(card(2, "Morning walk · Nora", 0, 390), card(3, "New bench · Sam", 400, 1000))))
    }

    @Test fun aFeedWithOneBigPictureMayStopAnywhere() {
        fun feed(vararg items: ScreenItem) = ScreenView("feed", "Feed", items.toList(), window = "feed#1")
        fun picture(text: String, top: Int, bottom: Int) = ScreenItem(2, "image", text, area = listOf(0, top, 1000, bottom))
        val down = Act.Scroll(null, Direction.DOWN)
        assertTrue(LastMove.whole(down, feed(picture("Harbour", 100, 650)), feed(picture("Lighthouse", 300, 850), ScreenItem(3, "text", "Nora", area = listOf(0, 260, 300, 290)))))
        // A film that fills the page is watched one at a time.
        assertFalse(LastMove.whole(down, feed(picture("Harbour", 0, 1000)), feed(picture("Lighthouse", 300, 1000))))
        assertTrue(LastMove.whole(down, feed(picture("Harbour", 0, 1000)), feed(picture("Lighthouse", 0, 1000))))
    }

    @Test fun aPhotoStillHasToStandInTheMiddle() {
        val right = Act.Scroll(1, Direction.RIGHT)
        for ((name, role) in listOf("Harbour" to "image", "Photo 1 of 8" to "button")) {
            val next = if (role == "image") "Lighthouse" else "Photo 2 of 8"
            val before = shop(card(2, name, 0, 1000, role))
            assertTrue(LastMove.whole(right, before, shop(card(2, next, 0, 1000, role))))
            assertFalse("Between two", LastMove.whole(right, before, shop(card(2, name, 0, 390, role), card(3, next, 400, 1000, role))))
            assertFalse("Between two, neither large", LastMove.whole(right, before, shop(card(2, name, 0, 490, role), card(3, next, 510, 1000, role))))
        }
        assertTrue(LastMove.photo(listOf("Weiter", "Swiping to the next photo")) && LastMove.photo(listOf("next video")) && !LastMove.photo(listOf("Swipe left", "The next page")))
    }

    @Test fun aRepeatInANewRunMovesOnceWithoutThePlannersAnswer() {
        first()
        val result = loop(planner { _, permit -> hang(permit) }, fresh(), router { active, words ->
            assertEquals(listOf("Next photo") to listOf("Weiter"), active to words); Thread.sleep(100); Intent.REPEAT }).run("Weiter", "two")
        assertEquals(AgentState.FINISH, result.state)
        assertTrue(result.quiet)
        assertEquals(listOf<String?>("Scroll RIGHT"), moves)
        assertEquals(2, hands.swipes)
        // The same words again need nobody.
        val before = asked.get()
        val again = loop(planner { _, _ -> error("Asked") }, fresh(), router { _, _ -> error("Sorted again") }).run("weiter.", "three")
        assertEquals(AgentState.FINISH, again.state)
        assertEquals(before to 3, asked.get() to hands.swipes)
    }

    @Test fun aBareNextIsARepeatToo() {
        first()
        assertEquals(AgentState.FINISH, loop(planner { _, permit -> hang(permit) }, fresh(), router { _, _ -> Intent.REPEAT }).run("Next", "two").state)
        assertEquals(2, hands.swipes)
    }

    @Test fun thePlannersOwnWordsForARepeatNeedNobody() {
        loop(planner { _, _ -> swipe.copy(following = listOf(shown.copy(act = Act.Finish("The next photo", "", announce = false, again = listOf("nächstes"))))) },
            fresh(), router { _, _ -> Intent.UNCLEAR }).run("Nächstes Foto", "one")
        val result = loop(planner { _, _ -> error("Asked") }, fresh(), router { _, _ -> error("Sorted") }).run("Nächstes!", "two")
        assertEquals(AgentState.FINISH to 2, result.state to hands.swipes)
    }

    @Test fun wordsThatAreNoRepeatGoToThePlanner() {
        first()
        val result = loop(planner { n, _ -> if (n == 1) back.copy(following = listOf(shown)) else error("Asked again") }, fresh(), router { _, _ -> Intent.CONTINUE }).run("Previous", "two")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(listOf(Direction.RIGHT, Direction.LEFT), hands.acts.map { (it as Act.Scroll).direction })
    }

    @Test fun aRepeatOnAnotherPageGoesToThePlanner() {
        first()
        hands.window = "shop#7"
        val result = loop(planner { _, _ -> Thread.sleep(50); Decision(Act.GiveUp("Another page"), "Done") }, fresh(), router { _, _ -> Intent.REPEAT }).run("Next", "two")
        assertEquals(AgentState.GIVEUP, result.state)
        assertEquals(1, hands.swipes)
    }

    @Test fun nothingIsRepeatedAfterATap() {
        first()
        loop(planner { n, _ -> if (n == 1) Decision(Act.Tap(2), "Open it") else told }, fresh(), router { _, _ -> Intent.CONTINUE }).run("Open it", "two")
        assertNull(session.moves.get())
        hands.window = "shop#1"
        loop(planner { _, _ -> Decision(Act.GiveUp("Which one?"), "Done") }, fresh(), router { _, _ -> error("Nothing to repeat") }).run("Again", "three")
        assertEquals(1, hands.swipes)
        assertEquals(1, hands.acts.count { it is Act.Tap })
    }

    @Test fun aFinalOrChangingMoveIsNeverKept() {
        for (effect in listOf(Effect.CHANGE, Effect.COMMIT)) assertFalse(LastMove.repeatable(swipe.copy(effect = effect)))
        assertFalse(LastMove.repeatable(Decision(Act.Tap(2), "Tap")))
        // A row named for its swipe is no list.
        val view = hands.view()
        session.moves.made(Act.Scroll(2, Direction.RIGHT), view, view, listOf("Archive it"), "one", quiet = true, again = false)
        assertNull(session.moves.get())
    }

    @Test fun newWordsDuringTheEndingDropItAndTheMoveIsMadeOnceMore() {
        lateinit var running: AgentLoop
        running = loop(planner { n, permit -> when (n) {
            0 -> swipe
            1 -> { Thread { running.liveFollowUp("Next") }.start(); hang(permit) }
            // Asked beside the sorting, or for the ending after the repeat.
            else -> if (hands.swipes < 2) hang(permit) else told
        } }, router = router { active, _ -> assertEquals(listOf("Next photo"), active); Thread.sleep(80); Intent.REPEAT })
        val result = running.run("Next photo", "one")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(2, hands.swipes)
        assertTrue(notes.last().contains("made this move once more"))
        assertEquals(listOf("Next photo"), running.ownerWords)
    }

    @Test fun newWordsDuringTheMoveAreARepeatOfIt() {
        lateinit var running: AgentLoop
        hands.during = { if (hands.swipes == 1) assertTrue(running.liveFollowUp("Next")) }
        running = loop(planner { n, permit -> if (n == 0) both else hang(permit) }, router = router { _, _ -> Thread.sleep(50); Intent.REPEAT })
        val result = running.run("Next photo", "one")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(2, hands.swipes)
    }

    @Test fun anAdditionUsesTheAnswerThatWasAskedMeanwhile() {
        lateinit var running: AgentLoop
        running = loop(planner { n, permit -> when (n) {
            0 -> { Thread { running.liveFollowUp("and tell me what it shows") }.start(); hang(permit) }
            1 -> swipe
            else -> told
        } }, router = router { _, _ -> Thread.sleep(150); assertEquals("Nothing runs before the sorting", 0, hands.swipes); Intent.CONTINUE })
        val result = running.run("Next photo", "one")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(3, asked.get())
        assertTrue("and tell me what it shows" in prompts[1])
        assertEquals(listOf("Next photo", "and tell me what it shows"), running.ownerWords)
    }

    @Test fun aCorrectionIsStillOne() {
        lateinit var running: AgentLoop
        running = loop(planner { n, permit -> when (n) {
            0 -> { Thread { running.liveFollowUp("No, the one before") }.start(); hang(permit) }
            1 -> back
            else -> told
        } }, router = router { _, _ -> Intent.CORRECT })
        val result = running.run("Next photo", "one")
        assertEquals(AgentState.FINISH, result.state)
        assertFalse(result.quiet)
        assertEquals(listOf(Direction.LEFT), hands.acts.map { (it as Act.Scroll).direction })
    }

    @Test fun oldNotesNeverSteerACorrection() {
        lateinit var running: AgentLoop
        val seen = mutableListOf<List<String>>()
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
                seen += history.map { it.decision.notes }
                return when (asked.getAndIncrement()) {
                    0 -> swipe.copy(notes = "Looking for the lamp")
                    1 -> { running.liveFollowUp("No, the one before"); told }
                    2 -> Decision(Act.Tap(10), "Thought with the old notes")
                    else -> told
                }
            }
        }
        running = loop(brain, router = router { _, _ -> Thread.sleep(50); Intent.CORRECT })
        assertEquals(AgentState.FINISH, running.run("Next photo", "one").state)
        assertTrue(hands.acts.none { it is Act.Tap })
        assertTrue(seen.last().all { it.isEmpty() })
    }

    @Test fun stopEndsItAtEachPoint() {
        // While the words are sorted and the planner thinks.
        lateinit var running: AgentLoop
        val here = fresh()
        running = loop(planner { n, permit -> if (n == 0) { running.liveFollowUp("Next"); swipe } else { Thread { Thread.sleep(50); running.stop() }.start(); hang(permit) } },
            here, object : LiveFollowUp {
                override fun decide(active: List<String>, incoming: List<String>, permit: AccessWindow): Intent = hang(permit) })
        assertEquals(AgentState.STOPPED, running.run("Next photo", "one").state)
        assertEquals(0, hands.swipes)
        // At the start of a repeat, while it is sorted.
        first()
        running = loop(planner { _, permit -> hang(permit) }, fresh(), router { _, _ -> running.stop(); Intent.REPEAT })
        assertEquals(AgentState.STOPPED, running.run("Next", "two").state)
        assertEquals(1, hands.swipes)
        // During the repeated move.
        hands.during = { if (hands.swipes == 2) running.stop() }
        running = loop(planner { _, permit -> hang(permit) }, fresh(), router { _, _ -> Intent.REPEAT })
        assertEquals(AgentState.STOPPED, running.run("Next", "three").state)
        assertEquals(2, hands.swipes)
    }

    /** A planner that sees what was done, and may give its first step early. */
    private fun watching(answer: (Int, List<Turn>, AccessWindow, BrainProgress) -> Decision) = object : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) = error("Not used")
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String, progress: BrainProgress): Decision {
            prompts += goal
            return answer(asked.getAndIncrement(), history.toList(), permit, progress)
        }
    }

    @Test(timeout = 20_000) fun aFoldWhileNewWordsAreSortedLosesThemNot() {
        lateinit var running: AgentLoop
        val gone = CountDownLatch(1)
        hands.looking = { if (gone.count == 0L) Thread.sleep(200) }
        running = loop(planner { n, permit -> when (n) {
            0 -> { Thread { running.liveFollowUp("No, show me the clock instead") }.start(); hang(permit) }
            1 -> { Thread { assertTrue(running.screenGone()); gone.countDown() }.start(); hang(permit) }
            else -> told
        } }, router = router { _, _ -> gone.await(); Intent.REPLACE })
        val watchdog = Thread { try { Thread.sleep(8_000); running.stop() } catch (_: InterruptedException) { } }.apply { isDaemon = true; start() }
        val result = running.run("Next photo", "one")
        watchdog.interrupt()
        assertEquals(AgentState.FINISH, result.state)
        assertEquals("No, show me the clock instead", prompts.last())
    }

    @Test(timeout = 20_000) fun aFoldWhileNewWordsAreSortedLeavesNoStepUnrecorded() {
        lateinit var running: AgentLoop
        val seen = mutableListOf<List<Act>>()
        running = loop(watching { n, history, permit, progress ->
            seen += history.map { it.decision.act }
            when (n) {
                0 -> { Thread { running.liveFollowUp("and tell me what it shows") }.start(); hang(permit) }
                1 -> { Thread { assertTrue(running.screenGone()) }.start(); hang(permit) }
                2 -> { progress.first(swipe); swipe }
                else -> told
            }
        }, router = router { _, _ -> Thread.sleep(600); assertEquals("Nothing runs before the sorting", 0, hands.swipes); Intent.CONTINUE })
        assertEquals(AgentState.FINISH, running.run("Next photo", "one").state)
        assertEquals(1, hands.swipes)
        assertEquals(listOf(swipe.act), seen.last())
    }

    @Test(timeout = 20_000) fun wordsRightAfterARepeatedMoveDoNotHideThatItWasMade() {
        first()
        lateinit var running: AgentLoop
        var moved = 0L
        var said = false
        hands.during = { hands.between = true; moved = System.nanoTime() }
        hands.looking = { if (moved > 0 && !said && System.nanoTime() - moved > 150_000_000) { said = true; running.liveFollowUp("and tell me what it shows") } }
        val seen = mutableListOf<List<Act>>()
        running = loop(watching { _, history, permit, _ -> if (!said) hang(permit) else { seen += history.map { it.decision.act }; hands.between = false; told } },
            fresh(), router { _, words -> if (words == listOf("Next")) Intent.REPEAT else Intent.CONTINUE })
        assertEquals(AgentState.FINISH, running.run("Next", "two").state)
        assertEquals(2, hands.swipes)
        assertTrue("$seen", seen.isNotEmpty() && seen.all { all -> all.any { it is Act.Scroll } })
    }

    @Test fun newWordsHideNothingOfWhatTheLastStepDid() {
        for (intent in listOf(Intent.CONTINUE, Intent.CORRECT)) {
            asked.set(0)
            lateinit var running: AgentLoop
            val written = mutableListOf<String>()
            var last = ""
            running = AgentLoop(watching { n, history, permit, _ ->
                last = history.lastOrNull()?.result.orEmpty()
                when (n) {
                    0 -> Decision(Act.PutInChat("Milk\nBread"), "Writing the list", Effect.CHANGE)
                    1 -> { Thread { running.liveFollowUp("and tell me what the photo shows") }.start(); hang(permit) }
                    else -> told
                }
            }, hands, fresh(), actions = SessionActions(), liveRouter = router { _, _ -> intent }, putInChat = { written += it; true })
            assertEquals(AgentState.FINISH, running.run("Put my list in the chat", "one").state)
            assertEquals(1, written.size)
            assertTrue(last, "Never write it again" in last && "what is already done" in last && "Try another way" !in last)
        }
    }

    @Test fun wordsDuringAStepDoNotHideWhatThePhoneReportsOfIt() {
        for ((done, said) in listOf<Pair<(ScreenView) -> Done, String>>({ v: ScreenView -> Done.Unchanged(v, "Volume is 40%") } to "Volume is 40%",
            { v: ScreenView -> Done.Changed(v) } to "The step was made.", { _: ScreenView -> Done.Refused("No such thing.", untouched = true) } to "Not done.")) {
            asked.set(0)
            lateinit var running: AgentLoop
            var last = ""
            val phone = object : Hands by hands {
                override fun perform(act: Act, view: ScreenView): Done { assertTrue(running.liveFollowUp("and tell me what it shows")); return done(view) }
                override fun perform(act: Act, view: ScreenView, more: Boolean) = perform(act, view)
            }
            running = AgentLoop(watching { n, history, _, _ -> last = history.lastOrNull()?.result.orEmpty(); if (n == 0) swipe else told }, phone, fresh(),
                actions = SessionActions(), liveRouter = router { _, _ -> Intent.CONTINUE })
            assertEquals(AgentState.FINISH, running.run("Next photo", "one").state)
            assertTrue(last, last.startsWith(said))
        }
    }

    @Test fun aStepThatWentOutEarlyIsKnownAlsoWhenTheRequestWasReplacedMeanwhile() {
        lateinit var running: AgentLoop
        val seen = mutableListOf<List<Act>>()
        running = loop(watching { n, history, _, progress ->
            seen += history.map { it.decision.act }
            if (n == 0) { progress.first(swipe); assertTrue(running.update("Show me the clock", replace = false)); swipe } else told
        }, router = router { _, _ -> Intent.CONTINUE })
        running.run("Next photo", "one")
        assertEquals(1, hands.swipes)
        assertEquals(listOf(swipe.act), seen[1])
    }

    @Test fun wordsAfterTheResultStartARunOfTheirOwn() {
        val running = loop(planner { _, _ -> both }, router = router { _, _ -> Intent.CONTINUE })
        assertEquals(AgentState.FINISH, running.run("Next photo", "one").state)
        assertFalse(running.liveFollowUp("Next"))
    }
}
