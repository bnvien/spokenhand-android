package dev.airhand.phone

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import dev.airhand.phone.FinalAnswer.Said.*

/** A final action: the owner is asked, and only their yes does it. */
class AskFirstTest {
    /** English as it comes with the app. */
    @Before fun trial() { Languages.now = Languages.english }
    @After fun back() { Languages.now = Languages.english }

    private var time = 0L
    private var screen = chat("See you at six")
    private val did = mutableListOf<Act>()
    private var atTap: () -> Unit = {}
    private var atLook: () -> Unit = {}
    private var atPlan: () -> Unit = {}
    private var contact: String? = null
    /** There is a voice, it can be used now, and the icon can be pressed. */
    private var speaks = true
    private var askable = true
    private var icon = true
    /** What comes of a step. */
    private var comes: () -> Done = { Done.Changed(screen) }
    private fun chat(text: String, who: String = "Mira", more: List<ScreenItem> = emptyList()) = ScreenView("chat", "Chat", listOf(ScreenItem(1, "button", "Send", tappable = true, area = listOf(900, 750, 990, 880)),
        ScreenItem(2, "heading", who, area = listOf(0, 20, 900, 90)), ScreenItem(3, "field", text, "Message", editable = true, area = listOf(0, 750, 890, 880))) + more, window = "w").pictured()
    private val phone = object : Hands {
        private val gate = readyGate { if (!icon) finalGate!!.stopFrame(it, false, 0L) }
        override val finalGate: FinalGate? get() = gate.takeIf { speaks }
        override fun canAsk() = askable
        override fun apps() = listOf("Chat", "Maps")
        override fun contactName(number: String) = contact
        override fun observe(): ScreenView { atLook(); return screen }
        override fun perform(act: Act, view: ScreenView): Done { did += act; return comes() }
        override fun performFinal(act: Act, view: ScreenView, target: FinalAction?, current: () -> Boolean): Done {
            atTap()
            return if (current()) perform(act, view) else Done.Refused(Hands.CHANGED, untouched = true)
        }
    }
    private val send = Decision(Act.Tap(1), "Sending the message", Effect.COMMIT, kind = AgentGate.Kind.SEND, recipient = "Mira", message = "See you at six")
    private val sent = Decision(Act.Finish("It is sent.", ""), "Answering")

    /** What the planner answers, one after the other. */
    private val plan = ArrayDeque<Decision>()
    private val seen = mutableListOf<Turn>()
    private val brain = object : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", Runs.PHONE)
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) = error("with progress")
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String, progress: BrainProgress): Decision {
            history.lastOrNull()?.let(seen::add)
            atPlan().also { atPlan = {} }
            return plan.removeFirst()
        }
    }
    private val answered = mutableListOf<String>()
    private var read: (String) -> FinalAnswer.Said? = { null }
    private val approval = LiveApproval().apply { voiceExchange = ReviewExchange() }
    private val permit = AccessWindow.agent({ time }) { true }
    private val told = mutableListOf<TaskStep>()
    private fun loop(call: LiveApproval? = approval) = AgentLoop(brain, phone, permit, call, onSay = { told += it }, readAnswer = { _, said, _ -> answered += said.last().second; read(said.last().second) })
    private fun asked(step: Decision = send): AgentLoop {
        plan += step
        return loop().also { val result = it.start("Write to Mira", "run"); assertEquals(result.summary, AgentState.ASK, result.state); assertTrue("$did", did.isEmpty()) }
    }
    /** [words] as an answer that was spoken behind the question. */
    private fun AgentLoop.spoken(words: String) = resume(words, said = listOf(false to "Shall I?", true to words))
    private fun then(vararg steps: Decision) { plan += steps.toList() }

    @Test fun itAsksWithTheNameAndTheWordsAndAYesSendsItOnce() {
        plan += send
        val loop = loop()
        val question = loop.start("Write to Mira", "run")
        assertEquals("Shall I send this to Mira: “See you at six”?", question.summary)
        read = { YES }
        then(sent)
        assertEquals("It is sent.", loop.spoken("Yes, go ahead").summary)
        assertEquals(listOf<Act>(Act.Tap(1)), did)
    }

    /** A button without a name is known by its resource name, never by the word the phone says for it. */
    @Test fun aYesIsForTheSameNamelessButtonAndNoOther() {
        fun icons(vararg ids: String, first: Int = 1) = chat("See you at six").let { page -> page.copy(items = page.items.drop(1) + ids.mapIndexed { i, id ->
            ScreenItem(first + 10 * i, "button", tappable = true, id = id, area = listOf(900 - 100 * i, 750, 990 - 100 * i, 880)) }) }
        for (decides in listOf(YES, null)) for ((later, tapped) in listOf(icons("send", "voice", first = 7) to listOf<Act>(Act.Tap(7)), icons("delete") to emptyList())) {
            plan.clear(); did.clear()
            screen = icons("send", "voice")
            plan += send
            val loop = AgentLoop(brain, phone, AccessWindow.agent({ time }) { true }, approval, readAnswer = { _, _, _ -> decides })
            assertEquals("Shall I send this to Mira: “See you at six”?", loop.start("Write to Mira", "run").summary)
            screen = later
            if (decides == null && tapped.isNotEmpty()) then(send.copy(act = Act.Tap(7)))
            then(sent)
            loop.spoken("Yes")
            assertEquals("$decides", tapped, did)
        }
    }

    private val quiet = Decision(Act.Finish("It is done.", "", announce = false), "Answering")
    /** Asks about [step], says yes, and gives the result. [behind]: what the planner answers then. [told] begins at the yes. */
    private fun agreedTo(step: Decision, vararg behind: Decision, decides: FinalAnswer.Said? = YES, call: AgentLoop.() -> Unit = {}): AgentResult {
        plan.clear(); did.clear(); seen.clear()
        plan += step
        val loop = AgentLoop(brain, phone, AccessWindow.agent({ time }) { true }, approval, liveRouter = { _, _, _ -> LiveFollowUp.Intent.CONTINUE }, onSay = { told += it }, readAnswer = { _, _, _ -> decides })
        assertEquals(AgentState.ASK, loop.start("Do it", "run").state)
        told.clear()
        if (decides == null) then(step)
        then(*behind)
        loop.call()
        return loop.spoken("Yes")
    }

    /** "Done" means that the phone has done it, whatever it was. The planner knows that it was told, and its ending has nothing to add. */
    @Test fun whatTheySaidYesToIsConfirmedAsSoonAsItIsDone() {
        val files = ScreenView("files", "Files", listOf(ScreenItem(1, "button", "Delete", tappable = true, area = listOf(0, 800, 900, 880)), ScreenItem(2, "text", "Delete Picnic list?", area = listOf(0, 300, 900, 380))), window = "w").pictured()
        val call = Decision(Act.Request("android.intent.action.CALL", "tel:5550142", "", "", emptyList(), true), "Calling", Effect.COMMIT)
        val delete = Decision(Act.Tap(1), "Deleting the picnic list", Effect.COMMIT)
        for ((page, step) in listOf(chat("See you at six") to send, chat("See you at six") to call, files to delete)) for (decides in listOf(YES, null)) {
            screen = page
            val end = agreedTo(step, quiet, decides = decides) { if (decides == YES) atPlan = { assertTrue("Before the planner looks: $told", TaskStep.Confirmed in told) } }
            assertEquals("$step $decides", listOf<Act>(step.act), did)
            assertEquals("$step $decides", 1, told.count { it == TaskStep.Confirmed })
            assertTrue("$seen", "was told at once that it is done" in seen.last().result)
            assertEquals("$step $decides", listOf(AgentState.FINISH, true, true), listOf(end.state, end.quiet, end.confirmed))
        }
    }

    @Test fun withoutAChangeThePhoneConfirmsNothing() {
        for (none in listOf(Done.Unchanged(screen), Done.Refused("The button did not react."), Done.Refused(Hands.CHANGED, untouched = true))) {
            comes = { none }
            val end = agreedTo(send, sent)
            assertFalse("$none $told", TaskStep.Confirmed in told)
            assertFalse("$none", end.quiet || end.confirmed)
            assertFalse("$none $seen", seen.any { "was told at once" in it.result })
        }
        comes = { Done.Changed(screen) }
        told.clear(); plan.clear()
        then(send.copy(effect = Effect.NONE), sent)
        assertFalse("Nobody was asked", loop().start("Write to Mira", "run").confirmed || TaskStep.Confirmed in told)
    }

    /** What is left of the request is done and told. So is what the planner has to add, a failure too. */
    @Test fun whatElseThereIsToSayIsSaid() {
        val two = agreedTo(send, Decision(Act.Tap(2), "Opening the details"), sent)
        assertEquals(listOf(AgentState.FINISH, false, false), listOf(two.state, two.quiet, two.confirmed))
        assertEquals(2, did.size)
        val more = agreedTo(send, sent)
        assertEquals("It waits, and then has something to add", listOf(AgentState.FINISH, false, true), listOf(more.state, more.quiet, more.confirmed))
        val failed = agreedTo(send, Decision(Act.GiveUp("It was not sent."), "Answering"), Decision(Act.GiveUp("It was not sent."), "Answering"))
        assertTrue("${failed.state}", failed.state == AgentState.GIVEUP && !failed.quiet)
    }

    /** Behind the yes they want the next thing, while the planner still looks at what came of the first. */
    @Test fun aNewRequestRightBehindTheYesIsTakenAndAnswered() {
        lateinit var loop: AgentLoop
        val end = agreedTo(send, quiet, Decision(Act.Tap(2), "Opening the details"), Decision(Act.Finish("The details are open.", "", announce = false), "Answering")) {
            loop = this
            atPlan = { assertTrue(loop.liveFollowUp("and open the details")) }
        }
        assertEquals("$did", listOf<Act>(send.act, Act.Tap(2)), did)
        assertEquals("The details are open.", end.summary)
        assertFalse(end.confirmed)
        assertEquals(1, told.count { it == TaskStep.Confirmed })
    }

    /** Before anything is done, so that the voice says nothing of its own behind a plain yes or no. */
    @Test fun theVoiceLearnsAtOnceWhetherItWasAPlainAnswer() {
        for ((answer, plain) in listOf(YES to true, NO to true, ELSE to false, null to true)) {
            plan.clear(); told.clear()
            plan += send
            val loop = AgentLoop(brain, phone, AccessWindow.agent({ time }) { true }, approval, onSay = { told += it }, readAnswer = { _, _, _ -> answer })
            loop.start("Write to Mira", "run")
            told.clear()
            then(Decision(Act.Finish("Well.", ""), "Answering"))
            loop.spoken("Well")
            assertEquals("$answer", TaskStep.Answered(plain), told.first())
        }
    }

    @Test fun aNoDoesNothingAndNeedsNoPlanner() {
        val loop = asked()
        read = { NO }
        assertEquals(AgentLoop.NOT_DONE, loop.spoken("No, leave it").summary)
        assertTrue("$did", did.isEmpty())
    }

    /** Nobody answers, so nothing happens. A yes that comes much later is one to nothing: the owner is asked again. */
    @Test fun silenceDoesNothingAndALateYesNeither() {
        val loop = asked()
        time += HeldStep.LASTS_MS + 1
        assertTrue("$did", did.isEmpty())
        read = { YES }
        then(send)
        assertEquals(AgentState.ASK, loop.spoken("Yes").state)
        assertTrue("$did $answered", did.isEmpty() && answered.isEmpty())
    }

    @Test fun theSameHoldsInEachLanguage() {
        for (language in Languages.all) {
            Languages.now = language
            did.clear()
            val own = AccessWindow.agent({ time }) { true }
            plan += send
            val loop = AgentLoop(brain, phone, own, approval, readAnswer = { _, _, _ -> YES })
            assertEquals("$language", AgentState.ASK, loop.start("Write to Mira", "run").state)
            assertTrue("$language $did", did.isEmpty())
            then(sent)
            assertEquals("$language", "It is sent.", loop.spoken("Yes").summary)
            assertEquals("$language", 1, did.size)
        }
    }

    /** The planner is asked only when the decision model found neither. Its yes is the very same step, once. */
    @Test fun whenTheDecisionModelCannotTellThePlannerDoes() {
        for (way in listOf<(String) -> FinalAnswer.Said?>({ null }, { error("no connection") })) {
            val own = AccessWindow.agent({ time }) { true }
            plan.clear(); did.clear()
            plan += send
            val loop = AgentLoop(brain, phone, own, approval, readAnswer = { _, said, _ -> way(said.last().second) })
            loop.start("Write to Mira", "run")
            then(send, send.copy(note = "Sending it again"))
            assertEquals("The second time it is a new one", AgentState.ASK, loop.spoken("Well, yes").state)
            assertEquals(1, did.size)
        }
    }

    /** A change, a question or words for somebody else, and the decision model is sure of that: then the planner's same step is a new one. */
    @Test fun afterWhatIsSurelySomethingElseTheSameStepIsAskedAboutAgain() {
        val loop = asked()
        read = { ELSE }
        then(send)
        assertEquals(AgentState.ASK, loop.spoken("Send it to Ben too").state)
        assertTrue("$did", did.isEmpty())
    }

    /** Without a decision model. */
    @Test fun withoutADecisionModelThePlannerDecides() {
        plan += send
        val loop = AgentLoop(brain, phone, permit, approval)
        loop.start("Write to Mira", "run")
        then(send, sent)
        assertEquals("It is sent.", loop.spoken("Yes").summary)
        assertEquals(1, did.size)
    }

    /** What the owner says or does while their answer is being read comes first. */
    @Test fun newWordsAndAStopWhileTheAnswerIsReadWin() {
        for (said in listOf(YES, NO, ELSE, null)) {
            val own = AccessWindow.agent({ time }) { true }
            plan.clear(); did.clear()
            plan += send
            lateinit var loop: AgentLoop
            loop = AgentLoop(brain, phone, own, approval, liveRouter = { _, _, _ -> LiveFollowUp.Intent.CORRECT }, readAnswer = { _, _, window ->
                assertTrue(loop.liveFollowUp("no, wait"))
                assertFalse("The question to it is given up", window.active())
                said
            })
            loop.start("Write to Mira", "run")
            then(send, send)
            assertEquals("$said", AgentState.ASK, loop.spoken("Yes").state)
            assertTrue("$said $did", did.isEmpty())
        }
        val loop = asked()
        read = { loop.stop(); YES }
        assertEquals(AgentState.STOPPED, loop.spoken("Yes").state)
        assertTrue("$did", did.isEmpty())
    }

    /** The answer was a yes, and then they say more: while the page is looked at again, or when the tap is on its way. */
    @Test fun newWordsBehindAYesEndIt() {
        for (late in listOf(false, true)) {
            val own = AccessWindow.agent({ time }) { true }
            plan.clear(); did.clear()
            lateinit var loop: AgentLoop
            plan += send
            loop = AgentLoop(brain, phone, own, approval, liveRouter = { _, _, _ -> LiveFollowUp.Intent.CORRECT }, readAnswer = { _, _, _ -> YES })
            loop.start("Write to Mira", "run")
            val more = { atTap = {}; atLook = {}; assertTrue(loop.liveFollowUp("no, wait")) }
            if (late) atTap = more else { var looks = 0; atLook = { if (++looks == 2) more() } }
            then(Decision(Act.Finish("I waited.", ""), "Answering"))
            assertEquals("$late", "I waited.", loop.spoken("Yes").summary)
            assertTrue("$late $did", did.isEmpty())
        }
    }

    @Test fun anythingElseOfThePlannerMakesTheStepVoid() {
        val loop = asked()
        then(Decision(Act.Type(3, "See you at seven"), "Changing it"), send)
        assertEquals("A changed message is asked about again", AgentState.ASK, loop.spoken("Yes, but at seven").state)
        assertEquals(listOf<Act>(Act.Type(3, "See you at seven")), did)
    }

    /** Typed, from before the question or the voice's echo: nothing was said behind it. Once more, then the last tap is theirs. */
    @Test fun aYesThatWasNotSpokenBehindTheQuestionIsNone() {
        for (decides in listOf(true, false)) {
            val own = AccessWindow.agent({ time }) { true }
            plan.clear(); did.clear()
            plan += send
            val loop = AgentLoop(brain, phone, own, approval, readAnswer = { _, _, _ -> YES.takeIf { decides } })
            loop.start("Write to Mira", "run")
            then(send, send)
            assertEquals("$decides", AgentState.ASK, loop.resume("Yes").state)
            val end = loop.resume("Yes")
            assertEquals("$decides", AgentState.COMMIT to FinalGate.LAST_TAP, end.state to end.summary)
            assertTrue("$decides $did", did.isEmpty())
        }
    }

    @Test fun aChangedPageIsNotWhatTheySaidYesTo() {
        for (now in listOf(chat("See you at seven"), chat("See you at six", "Ben"), chat("See you at six").copy(window = "other"), chat("See you at six").copy(app = "other"))) {
            val own = AccessWindow.agent({ time }) { true }
            screen = chat("See you at six"); plan.clear(); did.clear(); seen.clear()
            plan += send
            val loop = AgentLoop(brain, phone, own, approval, readAnswer = { _, _, _ -> YES })
            loop.start("Write to Mira", "run")
            screen = now
                then(Decision(Act.Finish("It has changed.", ""), "Answering"))
            assertEquals("It has changed.", loop.spoken("Yes").summary)
            assertTrue("$did", did.isEmpty())
            assertTrue("$seen", "Nothing was done" in seen.last().result)
        }
    }

    @Test fun whoIsOnlineIsNoChange() {
        val loop = asked()
        screen = chat("See you at six", more = listOf(ScreenItem(4, "text", "online", area = listOf(0, 95, 900, 130))))
        read = { YES }
        then(sent)
        assertEquals("It is sent.", loop.spoken("Yes").summary)
        assertEquals(1, did.size)
    }

    @Test fun aGoodbyeIsNoYesAndNewWordsEndTheQuestion() {
        val loop = asked()
        read = { YES }
        then(Decision(Act.Finish("Goodbye.", ""), "Answering"))
        loop.spoken("Bye")
        assertTrue("$did $answered", did.isEmpty() && answered.isEmpty())
    }

    @Test fun aDarkScreenMakesTheQuestionVoid() {
        val loop = asked()
        assertTrue(loop.screenGone())
        read = { YES }
        then(send)
        assertEquals(AgentState.ASK, loop.spoken("Yes").state)
        assertTrue("$did $answered", did.isEmpty() && answered.isEmpty())
    }

    @Test fun aStopEndsIt() {
        val loop = asked()
        loop.stop()
        read = { YES }
        assertEquals(AgentState.STOPPED, loop.spoken("Yes").state)
        assertTrue("$did", did.isEmpty())
    }

    /** What the planner calls harmless runs, as in English. */
    @Test fun onlyWhatThePlannerCallsFinalIsAskedAbout() {
        then(send.copy(effect = Effect.NONE), sent)
        assertEquals("It is sent.", loop().start("Write to Mira", "run").summary)
        assertEquals(1, did.size)
    }

    @Test fun aDirectCallIsAskedAboutToo() {
        val call = Decision(Act.Request("android.intent.action.CALL", "tel:5550142", "", "", emptyList(), true), "Calling", Effect.COMMIT, kind = AgentGate.Kind.CALL)
        plan += call
        val loop = loop()
        val question = loop.start("Call them", "run")
        assertEquals("Shall I call 5550142?", question.summary)
        read = { YES }
        then(Decision(Act.Finish("Calling.", ""), "Answering"))
        loop.spoken("Yes")
        assertEquals(listOf(call.act), did)
    }

    /** Spoken answers off, the phone locked, or no voice at all: nobody can be asked, so nothing is done and nothing waits for a yes. */
    @Test fun withoutAVoiceNothingIsAskedOrDone() {
        for (gone in listOf({ speaks = false }, { askable = false })) {
            plan.clear(); told.clear()
            speaks = true; askable = true
            gone()
            plan += send
            then(sent, sent)
            val loop = AgentLoop(brain, phone, AccessWindow.agent({ time }) { true }, approval, onSay = { told += it })
            assertNotEquals(AgentState.ASK, loop.start("Write to Mira", "run").state)
            assertFalse(loop.asksFirst)
            assertTrue("$did", did.isEmpty())
        }
    }

    /** They said yes, and then the voice, the icon or the screen is gone before the tap. */
    @Test fun aYesIsWorthNothingWithoutAVoiceAndAnIcon() {
        for ((why, gone) in listOf("no voice" to { speaks = false }, "answers off" to { askable = false }, "no icon" to { icon = false })) for (late in listOf(false, true)) {
            if (late && why != "answers off") continue
            speaks = true; askable = true; icon = true
            val end = agreedTo(send) { if (late) atTap = { atTap = {}; gone() } else gone() }
            assertEquals("$why $late", AgentState.FAILED to FinalGate.FAILED, end.state to end.summary)
            assertTrue("$why $late $did", did.isEmpty())
            assertFalse("$why $late", TaskStep.Confirmed in told)
        }
    }

    /** The owner begins to speak when the tap is on its way. What they say is not known yet, so it waits for them. */
    @Test fun wordsThatBeginBeforeTheTapHoldItBack() {
        var speech = 0L
        for (step in listOf(send, Decision(Act.Swipe(DropSpot(800, 350), DropSpot(100, 350)), "Deleting the message", Effect.COMMIT))) {
            plan.clear()
            plan += step
            val loop = AgentLoop(brain, phone, AccessWindow.agent({ time }) { true }, approval, speechStarts = { speech }, readAnswer = { _, _, _ -> YES })
            assertEquals(AgentState.ASK, loop.start("Write to Mira", "run").state)
            var onTheWay = false
            atTap = { speech++; onTheWay = true }
            then(Decision(Act.Finish("Well.", ""), "Answering"))
            loop.spoken("Yes")
            assertTrue("${step.act}", onTheWay)
            assertTrue("$did", did.isEmpty())
        }
    }

    /** One yes is one tap. What may have gone out is not done again, neither on the old yes nor by asking once more. */
    @Test fun whatMayHaveGoneOutIsNotDoneAgain() {
        comes = { Done.Refused(SessionActions.UNCERTAIN) }
        val end = agreedTo(send, send, send, Decision(Act.Finish("I can't tell whether it went out.", ""), "Answering"))
        assertNotEquals("${end.summary} $did", AgentState.ASK, end.state)
        assertEquals("$did", 1, did.size)
        assertFalse(TaskStep.Confirmed in told)
    }

    /** A password on the page is neither read out nor sent to the model that reads the yes, and nothing final is written into it. */
    @Test fun aSecretIsNoPartOfTheQuestion() {
        val secret = ScreenItem(4, "field", "lantern-7", "Password", editable = true, secret = true, area = listOf(0, 500, 900, 600))
        screen = chat("See you at six", more = listOf(secret))
        val step = send.copy(recipient = "lantern-7", message = "lantern-7")
        val held = checkNotNull(AgentExecutor(phone, permit).inACall().apply { execute("Write", screen, emptyList(), step, listOf("Write")) }.asks)
        assertEquals("Shall I send this to Mira: “See you at six”?", held.question)
        assertFalse("lantern-7" in EngineJson.write(FinalAnswer.body(held, listOf(false to held.question, true to "Yes"), QuickModel.LUNA)))
        val typed = AgentExecutor(phone, permit).inACall()
        assertTrue(typed.execute("Write", screen, emptyList(), Decision(Act.Type(4, "value", true), "Typing", Effect.COMMIT), listOf("Write")).let { it is Done.Refused && it.untouched })
        assertNull(typed.asks)
        assertTrue("$did", did.isEmpty())
    }

    /** Whom a call reaches is read from the page and the phone's contacts, never from the planner. A name has to belong to that number. */
    @Test fun aCallNamesWhoeverThePageTiesToTheNumber() {
        fun pad(vararg rows: ScreenItem) = ScreenView("dialer", "Phone", listOf(ScreenItem(1, "button", "Call", tappable = true, area = listOf(810, 750, 985, 870)),
            ScreenItem(2, "field", "202-555-0138", "Phone number", editable = true, id = "digits")) + rows, window = "w").pictured()
        val number = "the number ending in 0 1 3 8"
        for ((page, saved, whom) in listOf(
            Triple(pad(), null, number), Triple(pad(), "Nell Ford", "Nell Ford"),
            Triple(pad(ScreenItem(3, "row", "Nell Ford +12025550138 · +1 202-555-0138", tappable = true)), null, "Nell Ford"),
            Triple(pad(ScreenItem(3, "row", "Juno Hale +1 202-555-0199")), null, number),
            Triple(pad(ScreenItem(3, "button", "Add 202-555-0138 to contacts", tappable = true)), null, number),
            Triple(pad(ScreenItem(3, "row", "Nell Ford 202-555-0138"), ScreenItem(4, "row", "Juno Hale 202-555-0138")), null, number))) {
            screen = page
            contact = saved
            val asked = AgentExecutor(phone, permit).inACall()
            asked.execute("Call", page, emptyList(), Decision(Act.Tap(1), "Calling Sam", Effect.COMMIT, kind = AgentGate.Kind.CALL, recipient = "Sam"), listOf("Call"))
            assertEquals("${page.items}", "Shall I call $whom?", asked.asks?.question)
        }
    }

    @Test fun withoutACallNobodyCanBeAsked() {
        plan += send
        val result = loop(null).start("Write to Mira", "run")
        assertEquals(AgentState.COMMIT to FinalGate.LAST_TAP, result.state to result.summary)
    }

    @Test fun aLongMessageIsReadInPart() {
        val long = List(90) { "word$it" }.joinToString(" ")
        val view = chat(long)
        val question = HeldStep.of(send, AgentGate.finalAction(view, emptyList(), send)!!, view, "Mira", "").question
        assertTrue(question, question.length < 400 && question.endsWith("… and it goes on”?"))
    }

    private val question = "Gửi cho Lan: mình tới trễ. Gửi nhé?"
    /** Who speaks from when, for a question that was given to the voice at 1 s. */
    private fun since(vararg said: Triple<Boolean, String, Int>) = dialogue(said.map { (owner, words, at) -> LiveVoiceWire.Words(owner, words, at, at + 200) }, 1_000)

    @Test fun theDialogueIsWhatWasSaidSinceTheQuestionInItsOrder() {
        assertEquals("A caption that comes late, and what the voice says behind the answer", listOf(false to question, true to "Ừ, gửi đi"),
            since(Triple(true, "Mở bản đồ", 300), Triple(true, "Ừ,", 4_000), Triple(false, "Gửi cho Lan: mình", 1_200), Triple(false, " tới trễ. Gửi nhé?", 2_000), Triple(true, " gửi đi", 4_300), Triple(false, "Vâng.", 5_000)))
        assertEquals("A breath of the owner splits no sentence", listOf(false to question, true to "Ừ"),
            since(Triple(false, "Gửi cho Lan: mình", 1_200), Triple(true, " ", 1_500), Triple(false, " tới trễ. Gửi nhé?", 2_000), Triple(true, "Ừ", 4_000), Triple(false, "Vâng", 5_000), Triple(true, ".", 5_200)))
        assertEquals("Each question with its own answer", listOf(false to question, true to "Hả?", false to "Bạn muốn nghe lại không?", true to "Ừ"),
            since(Triple(false, question, 1_200), Triple(true, "Hả?", 4_000), Triple(false, "Bạn muốn nghe lại không?", 5_000), Triple(true, "Ừ", 7_000)))
        for ((why, none) in listOf("Nobody answered" to since(Triple(false, question, 1_200)), "Nothing was asked" to since(Triple(true, "Ừ", 4_000)), "From before it" to since(Triple(true, "Ừ", 900), Triple(false, question, 1_200)),
            "The voice itself through the microphone" to since(Triple(false, question, 1_200), Triple(true, "gửi nhé", 4_000)), "And only some of its words" to since(Triple(false, question, 1_200), Triple(true, "cho Lan trễ", 4_000)))) assertNull(why, none)
        assertNotNull("One word can be both", since(Triple(false, "Gửi nhé, được không?", 1_200), Triple(true, "Được", 4_000)))
    }

    /** With or without a decision model, both read the same. */
    @Test fun thePlannerReadsTheDialogueToo() {
        val loop = asked()
        then(Decision(Act.Finish("Well.", ""), "Answering"))
        loop.resume("Ừ", said = listOf(false to "That is $7.50, shall I?Do you want to hear it again?", true to "Ừ"))
        assertTrue("$seen", """[{"by":"assistant","words":"That is $7.50, shall I?"},{"by":"assistant","words":"Do you want to hear it again?"},{"by":"person","words":"Ừ"}]""" in seen.last().result)
        assertTrue("$did", did.isEmpty())
    }

    @Test fun whatIsAskedAboutAPurchase() {
        val shop = ScreenView("shop", "Shop", listOf(ScreenItem(1, "button", "Place your order", tappable = true, area = listOf(0, 800, 900, 880)), ScreenItem(2, "text", "Total $49.00", area = listOf(0, 300, 900, 380))), window = "w").pictured()
        fun held(note: String): HeldStep {
            val step = Decision(Act.Tap(1), note, Effect.COMMIT, kind = AgentGate.Kind.BUY, recipient = "the lamp")
            return HeldStep.of(step, AgentGate.finalAction(shop, emptyList(), step)!!, shop, "the lamp", FinalWarning.words(step))
        }
        assertEquals("Buying the lamp for $49.00. Shall I do it?", held("Buying the lamp for $49.00").question)
        assertEquals("Buying the lamp. The page says: Total $49.00. Shall I do it?", held("Buying the lamp").question)
        assertEquals("the lamp", held("Buying the lamp").whom)
    }

    /** What the button is called decides nothing about the message. */
    @Test fun theMessageIsPartOfTheQuestionWhateverTheButtonIsCalled() {
        for (label in listOf("Send", "Reply", "Post", "Share", "Forward")) {
            screen = chat("See you at six").let { it.copy(items = it.items.map { item -> if (item.ref == 1) item.copy(text = label) else item }) }
            plan.clear()
            plan += send
            val question = AgentLoop(brain, phone, AccessWindow.agent({ time }) { true }, approval).start("Write to Mira", "run")
            assertEquals(label, AgentState.ASK, question.state)
            assertTrue("$label: ${question.summary}", "“See you at six”" in question.summary)
        }
    }

    /** Money behind a button called Send: the question names the amount, and another one is asked about again, whoever reads the yes. */
    @Test fun aPaymentThatIsCalledSendNamesItsAmount() {
        fun page(total: String) = ScreenView("bank", "Bank", listOf(ScreenItem(1, "button", "Send", tappable = true, area = listOf(0, 800, 900, 880)),
            ScreenItem(2, "heading", "Mira", area = listOf(0, 20, 900, 90)), ScreenItem(3, "text", "Total $total", area = listOf(0, 300, 900, 380))), window = "w").pictured()
        val pay = Decision(Act.Tap(1), "Sending $18.20 to Mira", Effect.COMMIT, kind = AgentGate.Kind.BUY, recipient = "Mira")
        for (decides in listOf(YES, null)) for ((now, times) in listOf("$18.20" to 1, "$81.20" to 0)) {
            plan.clear(); did.clear()
            screen = page("$18.20")
            plan += pay
            val loop = AgentLoop(brain, phone, AccessWindow.agent({ time }) { true }, approval, readAnswer = { _, _, _ -> decides })
            val question = loop.start("Pay Mira back", "run").summary
            assertTrue(question, "$18.20" in question)
            if (decides == null) { then(pay); atPlan = { screen = page(now) } } else screen = page(now)
            then(Decision(Act.Finish("Well.", ""), "Answering"))
            loop.spoken("Yes")
            assertEquals("$decides $now $did", times, did.size)
        }
    }

    /** A memo beside the money makes it no message, neither in the question nor for the model that reads the yes. */
    @Test fun aPaymentWithAMemoIsNoMessage() {
        screen = chat("Two bags of clay").let { it.copy(items = it.items + ScreenItem(9, "text", "Total $18.20", area = listOf(0, 300, 900, 380))) }
        val pay = Decision(Act.Tap(1), "Sending $18.20 to Mira", Effect.COMMIT, kind = AgentGate.Kind.BUY, recipient = "Mira", message = "Two bags of clay")
        plan.clear()
        plan += pay
        var about = ""
        val loop = AgentLoop(brain, phone, AccessWindow.agent({ time }) { true }, approval, readAnswer = { held, _, _ -> about = held.about; YES })
        assertEquals("Sending $18.20 to Mira. It says: “Two bags of clay”. Shall I do it?", loop.start("Pay Mira back for the clay", "run").summary)
        then(Decision(Act.Finish("It is sent.", ""), "Answering"))
        loop.spoken("Yes")
        assertEquals("Sending $18.20 to Mira", about)
        assertEquals(1, did.size)
    }

    /** The planner's yes is the same step, also when it calls it something else this time. What was asked about is what is done. */
    @Test fun aYesMayNameAnotherKind() {
        val loop = asked()
        then(send.copy(kind = AgentGate.Kind.OTHER), sent)
        assertEquals("It is sent.", loop.spoken("Well, yes").summary)
        assertEquals(listOf<Act>(Act.Tap(1)), did)
    }

    /** An amount in the planner's words makes no payment of a message: its kind does. */
    @Test fun aMessageAboutMoneyIsAMessage() {
        val step = send.copy(note = "Telling Mira that the clay was $18.20")
        val held = HeldStep.of(step, AgentGate.finalAction(screen, emptyList(), step)!!, screen, "Mira", "")
        assertEquals("Shall I send this to Mira: “See you at six”?" to "send a message", held.question to held.about)
    }

    /** The button's language decides nothing. Each of these names is one that the phone has never known. */
    @Test fun theKindIsThePlannersInEveryLanguage() {
        fun question(label: String, kind: String): String {
            val page = screen.copy(items = screen.items.map { if (it.ref == 1) it.copy(text = label) else it })
            val step = AgentWire.parse(mapOf("note" to "Doing what was asked", "effect" to kind, "act" to mapOf("op" to "Tap", "ref" to 1, "recipient" to "Mira", "message" to "")))
            return HeldStep.of(step, AgentGate.finalAction(page, emptyList(), step)!!, page, "Mira", FinalWarning.words(step)).question
        }
        for (label in listOf("Gửi", "Absenden", "Send", "")) {
            assertEquals(label, "Shall I send this to Mira: “See you at six”?", question(label, "COMMIT_SEND"))
            assertEquals(label, "Shall I call Mira?", question(label, "COMMIT_CALL"))
            for (kind in listOf("COMMIT_BUY", "COMMIT_DELETE", "COMMIT")) assertEquals(label, "Doing what was asked: Mira. Shall I do it?", question(label, kind))
        }
    }

    /** The planner gives only the first words of what it pasted. What stands in the field is read. */
    @Test fun aPastedMessageIsReadInFullWhateverTheButtonIsCalled() {
        val whole = "Bring the ladder and the two blue buckets"
        for (label in listOf("Send", "Reply", "Post", "Share", "Forward")) {
            screen = chat(whole).let { it.copy(items = it.items.map { item -> if (item.ref == 1) item.copy(text = label) else item }) }
            plan.clear()
            plan += send.copy(message = "Bring the")
            val question = AgentLoop(brain, phone, AccessWindow.agent({ time }) { true }, approval).start("Write to Mira", "run").summary
            assertTrue("$label: $question", "“$whole”" in question)
        }
    }

    /** More words behind the yes make another request. The planner's same step is then a new one. */
    @Test fun aYesIsNotTakenOverIntoANewRequest() {
        for (decides in listOf(YES, null)) {
            plan.clear(); did.clear()
            screen = chat("See you at six")
            plan += send
            lateinit var loop: AgentLoop
            loop = AgentLoop(brain, phone, AccessWindow.agent({ time }) { true }, approval, liveRouter = { _, _, _ -> LiveFollowUp.Intent.CORRECT }, readAnswer = { _, _, _ -> decides })
            loop.start("Write to Mira", "run")
            var looks = 0
            atLook = { if (++looks == 2) { atLook = {}; assertTrue(loop.liveFollowUp("then show me the weather")) } }
            then(send, send)
            assertEquals("$decides", AgentState.ASK, loop.spoken("Yes").state)
            assertTrue("$decides $did", did.isEmpty())
        }
    }

    private fun contacts(vararg names: String) = ScreenView("people", "People", names.flatMapIndexed { i, name -> listOf(
        ScreenItem(10 * i + 1, "row", "$name · Mobile", area = listOf(0, 400 + i * 100, 900, 490 + i * 100)),
        ScreenItem(10 * i + 2, "button", "Call", tappable = true, area = listOf(800, 410 + i * 100, 890, 480 + i * 100), within = 10 * i + 1)) }, window = "w").pictured()

    /** Whoever reads the yes: the row that was asked about is the one that is called, wherever it stands now, and nobody else. */
    @Test fun theYesBelongsToTheRowAndNotToItsPlace() {
        for (decides in listOf(YES, null)) for ((now, tapped) in listOf(contacts("Rafi", "Juno") to 12, contacts("Rafi", "Nell") to null)) {
            plan.clear(); did.clear()
            screen = contacts("Juno", "Rafi")
            val call = Decision(Act.Tap(2), "Calling", Effect.COMMIT, kind = AgentGate.Kind.CALL)
            plan += call
            val loop = AgentLoop(brain, phone, AccessWindow.agent({ time }) { true }, approval, readAnswer = { _, _, _ -> decides })
            assertEquals("Shall I call Juno?", loop.start("Call Juno", "run").summary)
            // For the planner the list changes only once it has answered.
            if (decides == null) { then(call); atPlan = { screen = now } } else screen = now
            then(Decision(Act.Finish("Well.", ""), "Answering"))
            loop.spoken("Yes")
            assertEquals("$decides", listOfNotNull(tapped?.let { Act.Tap(it) }), did)
        }
    }

    /** The planner answers for the page it was shown. What is done is the held step, on the page as it is now. */
    @Test fun aDraftThatChangesWhileThePlannerThinksIsNotSent() {
        for (now in listOf(chat("See you at nine"), chat("See you at six", "Noel"), chat("See you at six").copy(window = "other"))) {
            plan.clear(); did.clear()
            screen = chat("See you at six")
            plan += send
            val loop = AgentLoop(brain, phone, AccessWindow.agent({ time }) { true }, approval)
            loop.start("Write to Mira", "run")
            atPlan = { screen = now }
            then(send, Decision(Act.Finish("It has changed.", ""), "Answering"))
            assertEquals("It has changed.", loop.spoken("Yes").summary)
            assertTrue("$did", did.isEmpty())
        }
    }

    /** "Text Mira and Ben": each message has its own question, and the yes to the first is none to the second. */
    @Test fun eachOfTwoMessagesInOneRequestIsAskedAbout() {
        plan += send
        val loop = loop()
        assertEquals("Shall I send this to Mira: “See you at six”?", loop.start("Tell Mira and Ben that I will be there at six", "run").summary)
        read = { YES }
        comes = { screen = chat("See you at six", "Ben"); Done.Changed(screen) }
        then(send.copy(recipient = "Ben"))
        val second = loop.spoken("Yes")
        assertEquals(AgentState.ASK to "Shall I send this to Ben: “See you at six”?", second.state to second.summary)
        assertEquals(1, did.size)
        assertEquals("The first is confirmed by itself", 1, told.count { it == TaskStep.Confirmed })
        then(sent)
        loop.spoken("Yes")
        assertEquals(2, did.size)
        assertEquals(2, told.count { it == TaskStep.Confirmed })
    }

    /** A final swipe or drag has no button to find again. So after the yes the whole page has to be the one they were asked on. */
    @Test fun aFinalSwipeOrDragIsAskedAboutAndNeedsTheSamePage() {
        val mail = ScreenView("mail", "Mail", listOf(ScreenItem(1, "list", scrollable = true, area = listOf(0, 100, 1000, 900)), ScreenItem(2, "text", "Jo Diaz · Invoice", within = 1, area = listOf(0, 300, 1000, 400)),
            ScreenItem(3, "text", "Bin", area = listOf(0, 910, 1000, 990))), window = "w").pictured()
        val fewer = mail.copy(items = mail.items.map { if (it.ref == 2) it.copy(text = "Ada Reed · Lunch") else it })
        val swipe = Decision(Act.Swipe(DropSpot(800, 350), DropSpot(100, 350)), "Deleting the mail from Jo Diaz", Effect.COMMIT)
        for (step in listOf(swipe, swipe.copy(act = Act.DragDrop(2, 3)), swipe.copy(act = Act.Scroll(2, Direction.RIGHT)))) for (decides in listOf(YES, null, NO)) for (later in listOf(mail, fewer)) {
            val case = "${step.act} $decides ${later === mail}"
            plan.clear(); did.clear(); told.clear()
            screen = mail
            plan += step
            val loop = AgentLoop(brain, phone, AccessWindow.agent({ time }) { true }, approval, onSay = { told += it }, readAnswer = { _, _, _ -> decides })
            assertEquals(case, AgentState.ASK to "Deleting the mail from Jo Diaz. Shall I do it?", loop.start("Delete the mail from Jo Diaz", "run").let { it.state to it.summary })
            assertTrue(case, did.isEmpty())
            screen = later
            // The planner is asked only when it has to tell, and afterwards.
            if (decides == null && later === mail) then(step)
            then(Decision(Act.Finish("That is all.", ""), "Answering"))
            loop.spoken("Yes")
            val done = decides != NO && later === mail
            assertEquals(case, if (done) listOf(step.act) else emptyList(), did)
            assertEquals(case, done, TaskStep.Confirmed in told)
        }
    }

    /** A yes that comes with another step than the one it was given for asks about that step, and does neither. */
    @Test fun aYesForOneStepIsAQuestionForAnother() {
        fun swipe(what: String) = Decision(Act.Swipe(DropSpot(800, 350), DropSpot(100, 350)), "Deleting the mail from $what", Effect.COMMIT)
        for ((first, other) in listOf((send to chat("See you at six")) to (send.copy(message = "See you at nine") to chat("See you at nine")),
            (swipe("Jo Diaz") to screen) to (swipe("Ada Reed") to screen))) {
            did.clear()
            fun execute(what: Pair<Decision, ScreenView>, agreed: HeldStep? = null) = AgentExecutor(phone, AccessWindow.agent({ time }) { true }).forRun("run", approval).let { on ->
                screen = what.second
                on.execute("Do it", what.second, emptyList(), what.first, listOf("Do it"), agreed = agreed) to on.asks
            }
            val (_, asked) = execute(first)
            assertNotNull(asked)
            val (result, next) = execute(other, asked)
            assertTrue("$result", result is Done.Refused && result.untouched)
            assertTrue("$did", did.isEmpty())
            assertNotEquals(asked!!.question, checkNotNull(next).question)
            assertTrue(execute(other, next).first is Done.Changed)
            assertEquals(listOf(other.first.act), did)
        }
    }

    /** Nobody can press a slider that takes a level, and it is still a control of its own that is found again. */
    @Test fun aSliderThatPaysIsAskedAbout() {
        fun page(more: Int = 0, price: String = "12 credits") = ScreenView("ferry", "Ferry", (0 until more).map { ScreenItem(it + 1, "image", area = listOf(0, 50 * it, 1000, 50 * it + 40)) } +
            ScreenItem(more + 1, "slider", "Slide to pay $price", settable = true, value = "0%", area = listOf(50, 700, 950, 780)), window = "w").pictured()
        val pay = Decision(Act.Tap(1, level = "100%"), "Paying for the ticket", Effect.COMMIT, kind = AgentGate.Kind.BUY)
        for ((later, done) in listOf(page() to listOf(pay.act), page(more = 2) to listOf(Act.Tap(3, level = "100%")), page(price = "90 credits") to emptyList())) {
            plan.clear(); did.clear()
            screen = page()
            plan += pay
            val loop = AgentLoop(brain, phone, AccessWindow.agent({ time }) { true }, approval, readAnswer = { _, _, _ -> YES })
            assertEquals(AgentState.ASK, loop.start("Pay for the ticket", "run").state)
            screen = later
            then(Decision(Act.Finish("That is all.", ""), "Answering"))
            loop.spoken("Yes")
            assertEquals(done, did)
        }
    }

    /** "No, only pay half" is another step, asked about anew, and never a yes to the whole. */
    @Test fun anotherLevelOfTheSameSliderIsAskedAboutAnew() {
        val half = paying("50%")
        for ((next, done) in listOf(half to emptyList(), paying("100%") to listOf(paying("100%").act))) with(AskFirstTest()) {
            screen = slider
            val loop = asked(paying("100%"))
            then(next, Decision(Act.Finish("That is all.", ""), "Answering"))
            val result = loop.spoken("No, only pay half")
            assertEquals(done, did)
            if (next == half) {
                assertEquals(AgentState.ASK, result.state)
                plan.clear()
                then(half, Decision(Act.Finish("That is all.", ""), "Answering"))
                loop.spoken("Yes")
                assertEquals(listOf(half.act), did)
            }
        }
    }

    /** It takes a level and no press. A yes to a press could never be carried out. */
    @Test fun aPressOnASliderThatOnlyTakesALevelIsNotAskedAbout() {
        screen = slider
        then(paying(null), Decision(Act.Finish("That is all.", ""), "Answering"))
        assertNotEquals(AgentState.ASK, loop().start("Pay for the ticket", "run").state)
        assertTrue("$did", did.isEmpty())
    }
    private val slider = ScreenView("ferry", "Ferry", listOf(ScreenItem(1, "slider", "Slide to pay 12 credits", settable = true, value = "0%", area = listOf(50, 700, 950, 780))), window = "w").pictured()
    private fun paying(level: String?) = Decision(Act.Tap(1, level = level), "Paying for the ticket", Effect.COMMIT, kind = AgentGate.Kind.BUY)

    /** A spot inside a row, such as an icon that Android doesn't list, stays that spot and never becomes a tap on the row. */
    @Test fun aSpotInsideARowIsTappedThereAndNotTheRow() {
        val albums = ScreenView("photos", "Albums", listOf(ScreenItem(1, "row", "Harbor walk", tappable = true, area = listOf(0, 250, 1000, 350)), ScreenItem(2, "text", "4 albums", area = listOf(0, 900, 1000, 950))), window = "w").pictured()
        val spot = Decision(Act.TapAt(925, 300), "Deleting the album Harbor walk", Effect.COMMIT, kind = AgentGate.Kind.DELETE)
        for ((later, done) in listOf(albums to listOf<Act>(spot.act), albums.copy(items = albums.items.map { if (it.ref == 2) it.copy(text = "3 albums") else it }) to emptyList())) {
            plan.clear(); did.clear()
            screen = albums
            plan += spot
            val loop = AgentLoop(brain, phone, AccessWindow.agent({ time }) { true }, approval, readAnswer = { _, _, _ -> YES })
            assertEquals(AgentState.ASK, loop.start("Delete the album Harbor walk", "run").state)
            screen = later
            then(Decision(Act.Finish("That is all.", ""), "Answering"))
            loop.spoken("Yes")
            assertEquals(done, did)
        }
    }

    /** Two numbers of one person are two calls, though the question sounds the same. */
    @Test fun anotherNumberOfTheSamePersonIsAskedAbout() {
        fun call(number: String) = Decision(Act.Request("android.intent.action.CALL", "tel:$number", "", "", emptyList(), true), "Calling", Effect.COMMIT, kind = AgentGate.Kind.CALL)
        contact = "Pat"
        plan += call("5550142")
        val loop = AgentLoop(brain, phone, permit, approval)
        assertEquals("Shall I call Pat?", loop.start("Call Pat", "run").summary)
        then(call("5550199"))
        assertEquals(AgentState.ASK, loop.spoken("Use the work number").state)
        assertTrue("$did", did.isEmpty())
        then(call("5550199"), Decision(Act.Finish("Calling.", ""), "Answering"))
        loop.spoken("Yes")
        assertEquals(listOf(call("5550199").act), did)
    }

    /** Also something that only looks: the yes was the planner's to give at once or not at all. */
    @Test fun aReadBeforeTheSameStepMakesItANewOne() {
        for (first in listOf(Decision(Act.ReadText(null), "Reading"), Decision(Act.Wait, "Waiting"))) {
            plan.clear(); did.clear()
            plan += send
            val loop = AgentLoop(brain, phone, AccessWindow.agent({ time }) { true }, approval)
            loop.start("Write to Mira", "run")
            then(first, send)
            assertEquals("${first.act}", AgentState.ASK, loop.spoken("Check the time first").state)
            assertTrue("$did", did.none { it is Act.Tap })
        }
    }

    @Test fun theDecisionModelGetsTheDialogueAndHasToBeSure() {
        val view = chat("A line from the page")
        val held = HeldStep.of(send, AgentGate.finalAction(view, emptyList(), send)!!, view, "Mira", "")
        for (model in QuickModel.entries) {
            val body = EngineJson.write(FinalAnswer.body(held, listOf(false to "Gửi cho Mira nhé?", true to "Ừ"), model))
            assertTrue(body, "Mira" in body && "send a message" in body && "Gửi cho Mira nhé?" in body && "A line from the page" !in body)
        }
        fun read(choice: String, sure: Double) = FinalAnswer.read(mapOf("answers" to listOf(mapOf("name" to "answer", "type" to "choice", "choice" to choice, "confidence" to sure))), QuickModel.LUNA)
        assertEquals(YES, read("yes", .97))
        assertEquals(NO, read("no", .97))
        for (said in listOf("yes", "no", "else")) assertNull(read(said, .5))
        assertEquals(ELSE, read("else", .97))
        assertNull(read("maybe", 1.0))
        assertNull(FinalAnswer.read(mapOf("answers" to emptyList<Any>()), QuickModel.LUNA))
    }
}
