package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A call goes on with the screen off or the phone locked. What needs the phone stops or is refused for certain. */
class CallScreenTest {
    // ---- When the screen can be used.
    private var usable = true
    private var lit = true
    private val later = mutableListOf<() -> Unit>()
    private val changes = mutableListOf<Boolean>()
    private val screen = CallScreen({ usable }, { lit }, { ms, job -> assertEquals(CallScreen.AGAIN_MS, ms); later += job }, { changes += it })
    private fun second() { val due = later.toList(); later.clear(); due.forEach { it() } }

    @Test fun lightWithoutAnUnlockChangesNothing() {
        usable = false; lit = false
        screen.dark()
        assertEquals(listOf(false), changes)
        assertTrue("a dark phone is not asked again and again", later.isEmpty())
        lit = true
        screen.check()
        second(); second()
        assertEquals(listOf(false), changes)
        // This device says nothing of the unlock. The next look finds it.
        usable = true
        second()
        assertEquals(listOf(false, true), changes)
        assertTrue(later.isEmpty())
    }

    @Test fun aSleepOfAMomentCountsAndALockWithoutADarkScreenIsSeen() {
        screen.dark()
        assertEquals(listOf(false), changes)
        second()
        assertEquals(listOf(false, true), changes)
        usable = false // folded: the cover shows its lock
        screen.check()
        assertEquals(listOf(false, true, false), changes)
        screen.close()
        usable = true
        second(); screen.check(); screen.dark()
        assertEquals("the call is over", 3, changes.size)
    }

    // ---- The hands.
    private val page = ScreenView("shop", "Shop", listOf(ScreenItem(1, "button", "Send", tappable = true), ScreenItem(2, "field", "", editable = true)))
    private inner class Phone : Hands {
        val done = mutableListOf<Act>()
        var onLook: () -> Unit = {}
        override val availableNow = "Direct calls work now"
        override fun apps() = listOf("Shop", "Clock")
        override fun observe(): ScreenView? { onLook(); return page.takeIf { usable } }
        override fun perform(act: Act, view: ScreenView): Done { done += act; return Done.Changed(page) }
        override fun contactName(number: String) = "Ana"
    }

    @Test fun everyWayToActIsRefusedInTheDarkAndSoIsAStepPlannedThere() {
        val phone = Phone()
        val hands = CallHands(phone) { usable }
        val before = checkNotNull(hands.observe())
        assertFalse(before.dark)
        val type = Act.Type(2, "Hi")
        val ways = listOf<(ScreenView) -> Done>({ hands.perform(Act.Tap(1), it) }, { hands.perform(Act.Home, it, true) },
            { hands.performOpenOnly(Act.OpenApp("Clock"), it) }, 
            { hands.performPersonalType(type, it) { true } }, { hands.performRoutine(Act.Tap(1), it) },
            { hands.performFinal(Act.Tap(1), it, AnnouncedAction(AgentGate.Kind.SEND)) { true } },
            { hands.perform(Act.Control(SystemControl.entries.first(), "10"), it) }, { hands.perform(Act.ReadNotices("", "", 0), it) },
            { hands.perform(Act.Request("android.intent.action.CALL", "tel:1", "", "", emptyList(), false), it) }, { hands.perform(Act.Lock, it) })
        usable = false
        val dark = checkNotNull(hands.observe())
        assertTrue(dark.dark && dark.app.isEmpty() && dark.picture == null)
        assertEquals(CallScreen.NOTE, dark.items.single().text)
        for (view in listOf(before, dark)) for ((i, way) in ways.withIndex())
            assertEquals("$i", Done.Refused(CallScreen.REFUSED, untouched = true), way(view))
        assertNull(hands.contactName("1"))
        assertNull(hands.notices())
        assertNull(hands.opened("Shop"))
        assertEquals("", hands.availableNow)
        usable = true
        for (way in ways) assertEquals(Done.Refused(CallScreen.NOT_DONE, untouched = true), way(dark))
        assertTrue("nothing reached the phone", phone.done.isEmpty())
        assertTrue(hands.perform(Act.Tap(1), checkNotNull(hands.quickLook())) is Done.Changed)
    }

    @Test fun aFinalStepIsGoneTheMomentTheScreenIs() {
        var allowed: Boolean? = null
        val phone = object : Hands {
            override fun apps() = emptyList<String>()
            override fun observe() = page
            override fun perform(act: Act, view: ScreenView) = Done.Changed(view)
            override fun performFinal(act: Act, view: ScreenView, announcement: AnnouncedAction?, current: () -> Boolean): Done {
                usable = false
                allowed = current()
                return Done.Refused("", untouched = true)
            }
        }
        CallHands(phone) { usable }.performFinal(Act.Tap(1), page, null) { true }
        assertEquals(false, allowed)
    }

    // ---- A request.
    private class Planner(val decide: (Int, ScreenView, List<Turn>) -> Decision) : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
        val seen = mutableListOf<ScreenView>()
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            seen += view
            return decide(seen.size, view, history)
        }
    }
    private fun loop(planner: Planner, phone: Hands, research: PhoneResearch? = null, recall: (Act.Recall) -> ConversationArchive.Recalled = { error("read") }) =
        AgentLoop(planner, CallHands(phone) { usable }, AccessWindow.agent({ 0L }) { true }, research = research, recallMemory = recall)
    private val cannot = Decision(Act.Finish("I can't open Clock while the phone is locked.", ""), "Answering")

    @Test fun aRequestInTheDarkIsAnsweredAndWhatItAsksOfThePhoneIsNotTried() {
        usable = false
        val phone = Phone()
        val steps = listOf(Decision(Act.OpenApp("Clock"), "Opening Clock"), Decision(Act.Recall(listOf("museum"), "", ""), "Looking back"), cannot)
        val planner = Planner { n, _, history ->
            if (n > 1) assertEquals(CallScreen.NOT_DONE, history.last().result)
            steps[n - 1]
        }
        val result = loop(planner, phone).start("Open Clock", "r")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals("I can't open Clock while the phone is locked.", result.spoken)
        assertEquals("the phone's own shortcut for an app does nothing here either", 3, planner.seen.size)
        assertTrue(planner.seen.all { it.dark })
        assertTrue(phone.done.isEmpty())
    }

    @Test fun aPlannerThatNeverGivesInEndsWithThePhonesOwnWords() {
        usable = false
        val phone = Phone()
        val planner = Planner { _, _, _ -> Decision(Act.Remember("fact", "x", "remember x"), "Saving") }
        val result = loop(planner, phone).start("Remember x", "r")
        assertEquals(AgentState.FAILED to CallScreen.REFUSED, result.state to result.summary)
        assertEquals(AgentLoop.DARK_REFUSALS, planner.seen.size)
    }

    @Test fun onlyWhatNeedsNothingOfThePhoneIsAllowed() {
        for (act in listOf(Act.Finish("Hi", ""), Act.Ask("Which one?"), Act.GiveUp("No"), Act.Research("q", kind = ResearchKind.QUICK, answer = false), Act.Research("q")))
            assertTrue("$act", CallScreen.allows(act))
        for (act in listOf(Act.Wait, Act.Back, Act.Lock, Act.SeePhoto("m1"), Act.Finish("Hi", "", photo = "m1"), Act.Ask("Who is your wife?", "wife"),
            Act.FindContact("Ana"), Act.ReadNotices("", "", 0), Act.Forget(listOf("m1"), "forget it"), Act.LookCloser(0, 0, 10, 10), Act.TapAt(1, 1)))
            assertFalse("$act", CallScreen.allows(act))
    }

    @Test fun aTaskThatUsesTheScreenStopsAndOneThatOnlyThinksLooksAgain() {
        // Nothing done yet: the answer being thought out is dropped, and the planner is asked about the dark phone.
        lateinit var running: AgentLoop
        val phone = Phone()
        val thinking = Planner { n, view, _ ->
            if (n == 1) { usable = false; assertTrue(running.screenGone()); Decision(Act.Tap(1), "Tapping") }
            else { assertTrue(view.dark); cannot }
        }
        running = loop(thinking, phone)
        assertEquals(AgentState.FINISH, running.start("Tell me about this", "r").state)
        assertTrue(phone.done.isEmpty())
        // One step was taken: from then on it is a task on the screen.
        usable = true
        val working = Planner { n, _, _ ->
            if (n == 2) { usable = false; assertFalse(running.screenGone()); running.stop() }
            Decision(Act.Tap(if (n == 1) 1 else 2), "Tapping")
        }
        running = loop(working, phone)
        assertEquals(AgentState.STOPPED, running.start("Tell me about this", "r").state)
        assertEquals(listOf<Act>(Act.Tap(1)), phone.done)
    }

    // Locking the phone while the answer is in flight must preserve a completed result.
    @Test fun aLockThatComesWithTheAnswerLeavesItAsItIs() {
        val steps = listOf(Decision(Act.Tap(1), "Tapping"), Decision(Act.Finish("The kettle is in the list.", ""), "Answering"))
        val running = loop(Planner { n, _, _ -> steps[n - 1] }, Phone())
        val result = running.start("Put the kettle on the list", "r")
        assertEquals(AgentState.FINISH, result.state)
        usable = false
        assertTrue(running.screenGone())
        assertEquals("The kettle is in the list.", running.forDelivery(result).summary)
        // A stopped one was using the screen, as before.
        usable = true
        val stopped = loop(Planner { _, _, _ -> Decision(Act.Tap(1), "Tapping") }, Phone())
        stopped.stop()
        assertFalse(stopped.screenGone())
    }

    @Test fun aQuickAnswerWithTheScreenOffNeedsOnlyOneQuestion() {
        usable = false
        val found = WebEvidence("Paris, says Atlas.", mapOf(java.net.URI("https://example.org/paris") to "Atlas"))
        val planner = Planner { _, view, _ ->
            assertTrue(view.dark)
            Decision(Act.Research("capital of France", kind = ResearchKind.QUICK), "Checking", research = PhoneResearch.Selection("collect", "", emptyList()))
        }
        val running = loop(planner, Phone(), PhoneResearch(search = { _, _, _ -> found }))
        assertEquals(found.text, running.start("Look it up", "r").spoken)
        assertEquals(1, planner.seen.size)
        assertEquals(found.links.keys.toList(), running.releasedResearch?.card?.citations)
    }

    @Test fun researchGoesOnInTheDarkAndItsAnswerIsHeard() {
        lateinit var running: AgentLoop
        val found = WebEvidence("Paris.", mapOf(java.net.URI("https://example.org/paris") to "Atlas"))
        val research = PhoneResearch(search = { _, permit, _ ->
            usable = false
            assertTrue(running.screenGone())
            assertTrue(permit.active())
            found
        })
        val planner = Planner { n, view, _ ->
            if (n == 1) Decision(Act.Research("capital of France", kind = ResearchKind.QUICK, answer = false), "Looking it up", research = PhoneResearch.Selection("collect", "", emptyList()))
            else { assertTrue(view.dark); assertTrue("Paris." in "${view.research?.get("untrusted_web")}"); Decision(Act.Finish("Paris, says Atlas.", ""), "Answering") }
        }
        running = loop(planner, Phone(), research)
        val result = running.start("What is the capital of France, look it up", "r")
        assertEquals(AgentState.FINISH to "Paris, says Atlas.", result.state to result.spoken)
    }

    @Test fun aHalfDoneTaskTellsWhatItFoundButNeverGoesOnByItself() {
        lateinit var running: AgentLoop
        val phone = Phone()
        val research = PhoneResearch(search = { _, _, _ ->
            usable = false
            assertTrue(running.screenGone())
            usable = true // unlocked again before the answer is there
            WebEvidence("Paris.", mapOf(java.net.URI("https://example.org/paris") to "Atlas"))
        })
        val planner = Planner { n, view, history ->
            when (n) {
                1 -> Decision(Act.Tap(1), "Tapping")
                2 -> Decision(Act.Research("capital of France", kind = ResearchKind.QUICK, answer = false), "Looking it up", research = PhoneResearch.Selection("collect", "", emptyList()))
                3 -> { assertFalse(view.dark); Decision(Act.Type(2, "Paris"), "Typing") }
                else -> { assertEquals(CallScreen.PARKED, history.last().result.substringBefore(" Screen seen")); Decision(Act.Finish("It is Paris.", ""), "Answering") }
            }
        }
        running = loop(planner, phone, research)
        assertEquals("It is Paris.", running.start("Look up the capital of France and type it here", "r").summary)
        assertEquals(listOf<Act>(Act.Tap(1)), phone.done)
    }

    @Test fun afterAnUnlockTheSameRequestLooksAfreshBeforeItActs() {
        usable = false
        val phone = Phone()
        val planner = Planner { n, view, history ->
            if (n == 1) { usable = true; Decision(Act.OpenApp("Clock"), "Opening Clock") }
            else { assertFalse(view.dark); if (n == 2) { assertEquals(CallScreen.NOT_DONE, history.last().result); Decision(Act.OpenApp("Clock"), "Opening Clock") }
                else Decision(Act.Finish("Done.", ""), "Done") }
        }
        assertEquals(AgentState.FINISH, loop(planner, phone).start("Please set things up in Clock", "r").state)
        assertEquals("planned again on the lit screen, and only then done", listOf<Act>(Act.OpenApp("Clock")), phone.done)
    }

    @Test fun aQuestionWaitsForItsAnswerAndLockingThePhoneIsNoReasonToStop() {
        lateinit var running: AgentLoop
        val asks = Planner { n, _, _ -> if (n == 1) Decision(Act.Tap(1), "Tapping") else if (n == 2) Decision(Act.Ask("Which one?"), "Asking") else cannot }
        running = loop(asks, Phone())
        assertEquals(AgentState.ASK, running.start("Do it", "r").state)
        usable = false
        assertTrue(running.screenGone())
        assertEquals(AgentState.FINISH, running.resume("The first").state)
        assertTrue(asks.seen.last().dark)
        usable = true
        val locks = object : Hands by Phone() {
            override fun perform(act: Act, view: ScreenView, more: Boolean): Done { usable = false; assertTrue(running.screenGone()); return Done.Changed(view) }
        }
        running = loop(Planner { _, _, _ -> Decision(Act.Lock, "Locking") }, locks)
        assertEquals("Your phone is locked.", running.start("Lock my phone", "r").summary)
    }

    @Test fun thePlannerReadsOnlyThatThereIsNoScreen() {
        val asked = LineWire.opening("Open Clock", "now", CallScreen.view(), emptyList(), listOf("Clock"))
        val told = checkNotNull(EngineJson.read(asked))
        assertTrue(CallScreen.NOTE in EngineJson.write(told["screen"]))
        assertEquals("None: the phone's screen is off or locked.", told["picture"])
        assertFalse("seen" in (told["screen"] as Map<*, *>))
        // Nothing of a private page, which the owner would be told about.
        assertNull(PrivateScreens.notice(CallScreen.view()))
    }

    @Test fun nothingMoreIsReadFromMemoryForARequestInTheDark() {
        var reads = 0
        val book = PersonalMemory(java.io.File("unused"), object : Sealer {
            override fun seal(plain: ByteArray) = plain
            override fun open(sealed: ByteArray) = sealed
        }, { reads++; true }) { emptyList() }
        val brain = Planner { _, _, _ -> cannot }
        fun context(dark: Boolean) = AgentContext("Call my aunt", brain, null, book, null, null, true, dark)
        val planner = context(true).planner(SessionActions(), SessionRecorder(java.io.File("."), KeystoreRecordSeal(), { false }, "t", background = {}), null)
        // It still notices when a file is opened, and hands the request on without a word of Memory.
        assertNull(planner.taskMemory)
        assertEquals(cannot, planner.next("Call my aunt", CallScreen.view(), emptyList(), emptyList(), AccessWindow.agent({ 0L }) { true }, "run"))
        assertEquals(0, reads)
        assertNull(context(true).contacts)
    }

    // If the phone locks during a reset, wait to start the next conversation.
    @Test fun aNewConversationAfterForgettingWaitsForTheUnlockedScreen() {
        for (end in listOf("unlocked", "hung up", "replaced")) {
            var time = 0L
            var next: (() -> Unit)? = null
            var usable = true; var busy = true; var call = true; var current = true
            var resets = 0
            val afresh = Afresh({ time }, { ms, step -> next = { time += ms; step() } }, { current }, { call }, { busy }, { usable }) { resets++ }
            fun pass(looks: Int) = repeat(looks) { next?.also { next = null }?.invoke() }
            afresh.look()
            pass(10)
            busy = false
            usable = false
            pass(500)
            assertEquals(end, 0, resets)
            when (end) { "unlocked" -> usable = true; "hung up" -> call = false; else -> current = false }
            pass(500)
            assertEquals(end, if (end == "replaced") 0 else 1, resets)
        }
    }

    @Test fun afterUnlockingTheNewConversationLeavesAMomentToSpeak() {
        var time = 0L
        var next: (() -> Unit)? = null
        var usable = false; var busy = true
        var at = -1L
        Afresh({ time }, { ms, step -> next = { time += ms; step() } }, { true }, { true }, { busy }, { usable }) { at = time }.look()
        while (at < 0 && time < 60_000) {
            if (time >= 1_000) busy = false
            if (time >= 30_000) usable = true
            next!!.also { next = null }()
        }
        assertTrue("$at", at in 30_800L..31_400L)
    }

    @Test fun withoutALockTheNewConversationComesASecondAfterTheVoice() {
        var time = 0L
        var next: (() -> Unit)? = null
        var busy = true
        var at = -1L
        Afresh({ time }, { ms, step -> next = { time += ms; step() } }, { true }, { true }, { busy }, { true }) { at = time }.look()
        while (at < 0 && time < 60_000) { if (time >= 3_000) busy = false; next!!.also { next = null }() }
        assertTrue("$at", at in 3_800L..4_400L)
    }
}
