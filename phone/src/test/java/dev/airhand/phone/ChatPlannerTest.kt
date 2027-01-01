package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** What a planner can do for a typed message, and how a call writes in the chat. */
class ChatPlannerTest {
    /** Memory was switched, or something forgotten, while the answer was made. */
    @Test fun aLateAnswerGoesOnlyIntoTheConversationThatAskedForIt() {
        val asked = SessionThread().apply { transcript.chat("q", owner = true, "What is a kite?") }
        val fresh = SessionThread()
        val reply = ChatItem(ChatItem.fresh(), 1, ChatItem.Kind.ANSWER, "A toy.", to = "q")
        val outcome = ChatTurns.Outcome(ChatItem.Kind.ANSWER, "A toy.")
        ChatDesk.known(reply, outcome, asked, now = fresh)
        assertEquals("so the next question still reads the chat first", 0, fresh.transcript.size())
        ChatDesk.known(reply, outcome, asked, now = asked)
        assertTrue("A toy." in asked.transcript.block()!!.text)
    }

    private fun permit() = AccessWindow.agent({ 0L }) { true }
    private class Script(private val steps: List<Decision>) : Brain {
        override val info = ClaudeProfile.SONNET.describe(Part.BRAIN)
        val views = mutableListOf<ScreenView>()
        val photos = mutableListOf<MemoryPhoto?>()
        var history = emptyList<Turn>()
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) =
            next(goal, view, history, apps, permit, run, BrainProgress.Silent)
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String, progress: BrainProgress): Decision {
            views += view; photos += progress.photo; this.history = history.toList()
            return steps[minOf(views.size, steps.size) - 1]
        }
    }
    private fun say(text: String) = Decision(Act.Finish(text, ""), "Answering")
    private val message = ChatItem(ChatItem.fresh(), 0, ChatItem.Kind.TYPED, "How tall is this one?", ChatItem.Quote("SpokenHand", "Meadow lantern"))
    private val every = listOf(Act.OpenApp("Clock"), Act.OpenSettings(SettingsPage.entries.first()), Act.Tap(1), Act.TapAt(1, 1), Act.LongPress(1), Act.Type(1, "x"),
        Act.Scroll(null, Direction.DOWN), Act.ScrollBy(Direction.DOWN, 10), Act.Zoom(ZoomDirection.IN), Act.Back, Act.Home, Act.Lock, Act.Wait,
        Act.Request("android.intent.action.VIEW", "https://example.org", "", "", emptyList(), true), Act.Control(SystemControl.entries.first(), "up"),
        Act.FindContact("Ana"), Act.ReadNotices("", "", 0), Act.ReplyNotice("n1", "", "", "x"), Act.MarkNoticeRead("n1"), Act.DismissNotice("n1"),
        Act.Remember("fact", "x", "x"), Act.Forget(listOf("f1"), "x"), Act.LookCloser(0, 0, 10, 10), Act.Point(1, "x"), Act.PutInChat("x"))

    @Test fun aTypedMessageNeverControlsThePhone() {
        val hands = ChatHands(message)
        for (act in every) {
            assertFalse("$act", ChatScreen.allows(act))
            for (done in listOf(hands.perform(act, hands.observe()), hands.perform(act, hands.observe(), true), hands.performRoutine(act, hands.observe()),
                hands.performFinal(act, hands.observe(), null) { true })) assertTrue("$act", (done as Done.Refused).untouched)
        }
        assertTrue(hands.apps().isEmpty())
        assertNull(hands.notices())
        for (act in listOf(Act.OpenApp("Clock"), Act.Tap(1), Act.Home)) {
            val brain = Script(listOf(Decision(act, "Trying"), say("I can do that in a call.")))
            val result = AgentLoop(brain, hands, permit()).start("open the clock", "run")
            assertEquals(AgentState.FINISH, result.state)
            assertEquals("I can do that in a call.", result.summary)
            assertEquals(ChatScreen.NOT_DONE, brain.history.single().result)
        }
        // A planner that insists is ended, in words that fit the chat.
        val end = AgentLoop(Script(listOf(Decision(Act.OpenApp("Clock"), "Trying"))), hands, permit()).start("open the clock", "run")
        assertEquals(AgentState.FAILED, end.state)
        assertEquals(ChatScreen.REFUSED, end.summary)
    }

    @Test fun thePlannerGetsExactlyTheQuoteAndThePhoto() {
        val brain = Script(listOf(say("About 1 to 2 feet.")))
        val photo = MemoryPhoto(byteArrayOf(1), 0, "A photo")
        AgentLoop(brain, ChatHands(message.copy(photo = "p1")), permit(), attached = photo).start("How tall is this one?", "run")
        val view = brain.views.single()
        assertEquals(ChatScreen.NOTE, view.items[0].text)
        assertTrue(view.items[1].text.endsWith("written by SpokenHand: Meadow lantern"))
        assertTrue("p1" in view.items[2].text)
        assertTrue(view.dark && view.chat && view.picture == null)
        assertSame(photo, brain.photos.single())
        val said = LineWire.opening("x", "now", view, emptyList(), emptyList())
        assertTrue("typed in the chat" in said && "screen is off" !in said)
    }

    @Test fun aLongMessageFitsTheChatAsItFitsACall() {
        val long = "word ".repeat(400).trim()
        assertEquals(AgentState.FINISH, AgentLoop(Script(listOf(say("ok"))), ChatHands(message), permit()).start(long, "run").state)
        assertEquals(AgentState.FINISH, AgentLoop(Script(listOf(say("ok"))), ChatHands(message), permit(), room = ChatScreen.MOST).start(long, "run").state)
    }

    // ---- "Put this in the chat", said in a call.
    private val dark = object : Hands {
        override fun apps() = emptyList<String>()
        override fun observe() = CallScreen.view()
        override fun perform(act: Act, view: ScreenView) = Done.Refused(CallScreen.REFUSED, untouched = true)
    }
    private val written = mutableListOf<String>()
    private fun put(act: Act.PutInChat, works: Boolean = true, research: PhoneResearch? = null, vararg then: Decision) = Script(
        listOf(Decision(act, "Writing", following = listOf(say("It’s in the chat.")))) + then).let { brain ->
        brain to AgentLoop(brain, dark, permit(), putInChat = { if (works) written += it; works }, research = research).start("put it in the chat", "run")
    }

    @Test fun theTextIsStoredWordForWordBeforeAirhandSaysSoAlsoInTheDark() {
        val names = "Pebble lamp\nMeadow lantern"
        val (brain, result) = put(Act.PutInChat(names))
        assertEquals(listOf(names), written)
        assertEquals("It’s in the chat.", result.spoken)
        assertFalse("always said", result.quiet)
        assertEquals("one question", 1, brain.views.size)
    }

    @Test fun whatCouldNotBeStoredIsSaidAndNeverClaimed() {
        val (_, result) = put(Act.PutInChat("Names"), works = false)
        assertEquals(AgentState.FAILED, result.state)
        assertEquals(AgentLoop.NOT_IN_CHAT, result.summary)
        assertTrue(written.isEmpty())
    }

    @Test fun theWholeAnswerIsCopiedByThePhone() {
        val report = "**All** of it\n- with every price"
        put(Act.PutInChat("", whole = true), research = PhoneResearch(ResearchRecord(report)))
        assertEquals(listOf(report), written)
        written.clear()
        // Without one the planner is told, and writes the text itself.
        val (brain, result) = put(Act.PutInChat("", whole = true), research = null, then = arrayOf(Decision(Act.PutInChat("Names"), "Writing", following = listOf(say("Done.")))))
        assertEquals(listOf("Names"), written)
        assertTrue("no researched answer" in brain.history.single().result)
        assertEquals(AgentState.FINISH, result.state)
    }

    private fun step(act: String, effect: String = "CHANGE") = """{"note":"Writing","effect":"$effect","act":$act}"""
    private fun answer(vararg steps: String) = """{"steps":[${steps.joinToString(",")}],"notes":""}"""
    private val finish = step("""{"op":"Finish","text":"It is there.","evidence":"","announce":true,"photo":""}""", "NONE")

    @Test fun theStepHasOneFormAndKeepsItsLines() {
        val put = step("""{"op":"PutInChat","text":"Pebble lamp\nMeadow lantern","whole":false}""")
        val decision = LineWire.decode(answer(put, finish), CallScreen.view())
        assertEquals(Act.PutInChat("Pebble lamp\nMeadow lantern"), decision.act)
        assertTrue(decision.following.single().act is Act.Finish)
        assertEquals(Act.PutInChat("", whole = true), LineWire.decode(answer(step("""{"op":"PutInChat","text":"","whole":true}""")), CallScreen.view()).act)
        // What may not stand behind it is left out.
        for (more in listOf(answer(put, step("""{"op":"Home"}""", "NONE")), answer(put, put))) assertTrue(LineWire.decode(more, CallScreen.view()).let { it.act is Act.PutInChat && it.following.isEmpty() })
        for (bad in listOf(answer(finish, put), answer(step("""{"op":"PutInChat","text":" ","whole":false}""")),
            answer(step("""{"op":"PutInChat","text":"${"x".repeat(Act.PutInChat.MOST + 1)}","whole":false}""")), answer(step("""{"op":"PutInChat","text":"x","whole":false}""", "COMMIT"))))
            assertThrows(LineWire.Unusable::class.java) { LineWire.decode(bad, CallScreen.view()) }
    }

    @Test fun onlyInTheChatAnAnswerIsLongAndKeepsItsLines() {
        val long = "First\\n- one\\n" + "x".repeat(1_500)
        val reply = answer(step("""{"op":"Finish","text":"$long","evidence":"","announce":true,"photo":""}""", "NONE"))
        assertTrue((LineWire.decode(reply, ChatScreen.view()).act as Act.Finish).summary.startsWith("First\n- one\n"))
        assertEquals(LineWire.Reason.TEXT_LONG, (runCatching { LineWire.decode(reply, CallScreen.view()) }.exceptionOrNull() as LineWire.Unusable).reason)
    }

    // ---- One conversation for calls and the chat.
    @Test fun callsAndChatShareOneConversationAndTheChatIsNeverSavedTwice() {
        var t = 0L
        val thread = SessionThread()
        thread.resume(0, "engine")
        thread.begin(listOf("Find reading lamps")); thread.finished("Two lamps", emptyList(), null)
        val call = thread.transcript.snapshot()
        thread.pause(1_000)
        val typed = thread.typed("How tall?", 2_000, "engine", call = false)
        thread.transcript.chat("k1", owner = true, "How tall?")
        thread.transcript.chat("k2", owner = false, "Two feet", full = "The whole answer")
        typed.ended("Two feet", ResearchRecord("The whole answer"), 3_000, call = false)
        val told = thread.transcript.block()!!.text
        assertTrue(listOf("Find reading lamps", "How tall?", "in the chat").all { it in told })
        assertTrue("the chat's messages are no part of a call", thread.transcript.snapshot().entries.isEmpty())
        assertEquals(call.entries, thread.transcript.snapshots().first().entries)
        // The next call knows the chat and its whole answer.
        thread.resume(4_000, "engine")
        thread.begin(listOf("Put the whole answer in the chat"))
        assertEquals("The whole answer", thread.research?.answer)
        assertTrue("How tall?" in thread.transcript.block()!!.text)
        assertEquals(listOf("Put the whole answer in the chat"), thread.transcript.snapshot().entries.map { it.text })
        assertTrue(thread.transcript.carries("k2") && !thread.transcript.carries("k3"))
        assertEquals("The whole answer", thread.transcript.lastFull())
    }

    /** A real planner told what the ended search had found when it was asked about it later. */
    @Test fun ofAMessageTakenBackOnlyTheQuestionIsKnown() {
        val thread = SessionThread()
        for ((at, back) in listOf(1_000L to false, 3_000L to true)) {
            val typed = thread.typed("When was the lighthouse finished?", at, "engine", call = false)
            typed.noted("Lab atlas: finished in 1874")
            if (back) typed.takenBack(ChatDesk.TAKEN_BACK, at + 1_000, call = false) else typed.ended("In 1874", null, at + 1_000, call = false)
            val told = thread.text()!!.levels.first()
            assertEquals(if (back) 1 else 0, told.split("took this back").size - 1)
            assertEquals("what was answered stays, what was taken back does not", 1, told.split("Lab atlas").size - 1)
            assertEquals(if (back) 2 else 1, told.split("When was the lighthouse finished?").size - 1)
        }
    }

    @Test fun afterALongTimeTheChatBeginsAfresh() {
        val thread = SessionThread()
        thread.resume(0, "engine")
        thread.begin(listOf("Old words")); thread.finished("Old", emptyList(), null)
        thread.pause(1_000)
        thread.typed("New words", 1_000 + SessionThread.CARRY_MS + 1, "engine", call = false)
        assertEquals(0, thread.transcript.size())
        assertNull(thread.research)
    }

    @Test fun aCallsBubbleIsWrittenForTheOwner() {
        val fold = SessionTranscript.Fold(null, listOf(SessionTranscript.Entry(1, 0, true, SessionTranscript.Kind.REQUEST, "x")), 1, bubble = true)
        val settings = ConversationSettings.summariser.copy(model = "test")
        assertTrue("two or three short sentences to the owner" in ConversationSummary.request(fold, settings))
        assertTrue("at most six short sentences" in ConversationSummary.request(SessionTranscript.Fold(null, fold.entries, 1), settings))
    }
}
