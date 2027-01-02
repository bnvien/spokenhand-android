package dev.airhand.phone

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import dev.airhand.phone.FinalAnswer.Said.*

/** A final action in a language in which the phone can't announce one: the owner is asked, and only their yes does it. */
class AskFirstTest {
    private val english = EngineJson.read(java.io.File("src/main/resources/languages/en.json").readText())!!

    /** English words, and a file that says false: the line of the file is all it takes. */
    @Before fun trial() { Languages.now = Language("en", english + ("announcements" to false)) }
    @After fun back() { Languages.now = Languages.english }

    private var time = 0L
    private var screen = chat("See you at six")
    private val did = mutableListOf<Act>()
    private var atTap: () -> Unit = {}
    private var atLook: () -> Unit = {}
    private var atPlan: () -> Unit = {}
    private var contact: String? = null
    private fun chat(text: String, who: String = "Mira", more: List<ScreenItem> = emptyList()) = ScreenView("chat", "Chat", listOf(ScreenItem(1, "button", "Send", tappable = true, area = listOf(900, 750, 990, 880)),
        ScreenItem(2, "heading", who, area = listOf(0, 20, 900, 90)), ScreenItem(3, "field", text, "Message", editable = true, area = listOf(0, 750, 890, 880))) + more, window = "w").pictured()
    private val phone = object : Hands {
        override val spokenFinal = inertSpeech { words, _ -> fail("Nothing is announced: $words") }
        override fun apps() = listOf("Chat", "Maps")
        override fun contactName(number: String) = contact
        override fun observe(): ScreenView { atLook(); return screen }
        override fun perform(act: Act, view: ScreenView): Done { did += act; return Done.Changed(screen) }
        override fun performFinal(act: Act, view: ScreenView, announcement: AnnouncedAction?, current: () -> Boolean): Done {
            atTap()
            return if (current()) perform(act, view) else Done.Refused(Hands.CHANGED, untouched = true)
        }
    }
    private val send = Decision(Act.Tap(1), "Sending the message", Effect.COMMIT, recipient = "Mira", message = "See you at six")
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
    private fun loop(call: LiveApproval? = approval) = AgentLoop(brain, phone, permit, call, readAnswer = { _, words, _ -> answered += words; read(words) })
    private fun asked(step: Decision = send): AgentLoop {
        plan += step
        return loop().also { val result = it.start("Write to Mira", "run"); assertEquals(result.summary, AgentState.ASK, result.state); assertTrue("$did", did.isEmpty()) }
    }
    private fun then(vararg steps: Decision) { plan += steps.toList() }

    @Test fun itAsksWithTheNameAndTheWordsAndAYesSendsItOnce() {
        plan += send
        val loop = loop()
        val question = loop.start("Write to Mira", "run")
        assertEquals("Shall I send this to Mira: “See you at six”?", question.summary)
        assertEquals("Mira", question.asked)
        read = { YES }
        then(sent)
        assertEquals("It is sent.", loop.resume("Yes, go ahead", clear = true).summary)
        assertEquals(listOf<Act>(Act.Tap(1)), did)
    }

    @Test fun aNoDoesNothingAndNeedsNoPlanner() {
        val loop = asked()
        read = { NO }
        assertEquals(AgentLoop.NOT_DONE, loop.resume("No, leave it", clear = true).summary)
        assertTrue("$did", did.isEmpty())
    }

    /** Nobody answers, so nothing happens. A yes that comes much later is one to nothing: the owner is asked again. */
    @Test fun silenceDoesNothingAndALateYesNeither() {
        val loop = asked()
        time += HeldStep.LASTS_MS + 1
        assertTrue("$did", did.isEmpty())
        read = { YES }
        then(send)
        assertEquals(AgentState.ASK, loop.resume("Yes", clear = true).state)
        assertTrue("$did $answered", did.isEmpty() && answered.isEmpty())
    }

    @Test fun theSameHoldsInEachLanguageWhoseFileSaysFalse() {
        for (language in Languages.all.filter { !it.announces }) {
            Languages.now = language
            did.clear()
            val own = AccessWindow.agent({ time }) { true }
            plan += send
            val loop = AgentLoop(brain, phone, own, approval, readAnswer = { _, _, _ -> YES })
            assertEquals("$language", AgentState.ASK, loop.start("Write to Mira", "run").state)
            assertTrue("$language $did", did.isEmpty())
            then(sent)
            assertEquals("$language", "It is sent.", loop.resume("Yes", clear = true).summary)
            assertEquals("$language", 1, did.size)
        }
    }

    /** The planner is asked only when the decision model found neither. Its yes is the very same step, once. */
    @Test fun whenTheDecisionModelCannotTellThePlannerDoes() {
        for (way in listOf<(String) -> FinalAnswer.Said?>({ null }, { error("no connection") })) {
            val own = AccessWindow.agent({ time }) { true }
            plan.clear(); did.clear()
            plan += send
            val loop = AgentLoop(brain, phone, own, approval, readAnswer = { _, words, _ -> way(words) })
            loop.start("Write to Mira", "run")
            then(send, send.copy(note = "Sending it again"))
            assertEquals("The second time it is a new one", AgentState.ASK, loop.resume("Well, yes", clear = true).state)
            assertEquals(1, did.size)
        }
    }

    /** A change, a question or words for somebody else, and the decision model is sure of that: then the planner's same step is a new one. */
    @Test fun afterWhatIsSurelySomethingElseTheSameStepIsAskedAboutAgain() {
        val loop = asked()
        read = { ELSE }
        then(send)
        assertEquals(AgentState.ASK, loop.resume("Send it to Ben too", clear = true).state)
        assertTrue("$did", did.isEmpty())
    }

    /** Without a decision model. */
    @Test fun withoutADecisionModelThePlannerDecides() {
        plan += send
        val loop = AgentLoop(brain, phone, permit, approval)
        loop.start("Write to Mira", "run")
        then(send, sent)
        assertEquals("It is sent.", loop.resume("Yes", clear = true).summary)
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
            assertEquals("$said", AgentState.ASK, loop.resume("Yes", clear = true).state)
            assertTrue("$said $did", did.isEmpty())
        }
        val loop = asked()
        read = { loop.stop(); YES }
        assertEquals(AgentState.STOPPED, loop.resume("Yes", clear = true).state)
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
            assertEquals("$late", "I waited.", loop.resume("Yes", clear = true).summary)
            assertTrue("$late $did", did.isEmpty())
        }
    }

    @Test fun anythingElseOfThePlannerMakesTheStepVoid() {
        val loop = asked()
        then(Decision(Act.Type(3, "See you at seven"), "Changing it"), send)
        assertEquals("A changed message is asked about again", AgentState.ASK, loop.resume("Yes, but at seven", clear = true).state)
        assertEquals(listOf<Act>(Act.Type(3, "See you at seven")), did)
    }

    /** Yes before it was said whom it is for: once more, then the last tap is theirs. */
    @Test fun aYesThatCameTooEarlyIsNone() {
        for (decides in listOf(true, false)) {
            val own = AccessWindow.agent({ time }) { true }
            plan.clear(); did.clear()
            plan += send
            val loop = AgentLoop(brain, phone, own, approval, readAnswer = { _, _, _ -> YES.takeIf { decides } })
            loop.start("Write to Mira", "run")
            if (!decides) then(send, send)
            assertEquals("$decides", AgentState.ASK, loop.resume("Yes", clear = false).state)
            val end = loop.resume("Yes", clear = false)
            assertEquals("$decides", AgentState.COMMIT to SpokenFinal.LAST_TAP, end.state to end.summary)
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
            assertEquals("It has changed.", loop.resume("Yes", clear = true).summary)
            assertTrue("$did", did.isEmpty())
            assertTrue("$seen", "Nothing was done" in seen.last().result)
        }
    }

    @Test fun whoIsOnlineIsNoChange() {
        val loop = asked()
        screen = chat("See you at six", more = listOf(ScreenItem(4, "text", "online", area = listOf(0, 95, 900, 130))))
        read = { YES }
        then(sent)
        assertEquals("It is sent.", loop.resume("Yes", clear = true).summary)
        assertEquals(1, did.size)
    }

    @Test fun aGoodbyeIsNoYesAndNewWordsEndTheQuestion() {
        val loop = asked()
        read = { YES }
        then(Decision(Act.Finish("Goodbye.", ""), "Answering"))
        loop.resume("Bye", clear = true)
        assertTrue("$did $answered", did.isEmpty() && answered.isEmpty())
    }

    @Test fun aDarkScreenMakesTheQuestionVoid() {
        val loop = asked()
        assertTrue(loop.screenGone())
        read = { YES }
        then(send)
        assertEquals(AgentState.ASK, loop.resume("Yes", clear = true).state)
        assertTrue("$did $answered", did.isEmpty() && answered.isEmpty())
    }

    @Test fun aStopEndsIt() {
        val loop = asked()
        loop.stop()
        read = { YES }
        assertEquals(AgentState.STOPPED, loop.resume("Yes", clear = true).state)
        assertTrue("$did", did.isEmpty())
    }

    /** What the planner calls harmless runs, as in English. */
    @Test fun onlyWhatThePlannerCallsFinalIsAskedAbout() {
        then(send.copy(effect = Effect.NONE), sent)
        assertEquals("It is sent.", loop().start("Write to Mira", "run").summary)
        assertEquals(1, did.size)
    }

    @Test fun aDirectCallIsAskedAboutToo() {
        val call = Decision(Act.Request("android.intent.action.CALL", "tel:5550142", "", "", emptyList(), true), "Calling", Effect.COMMIT)
        plan += call
        val loop = loop()
        val question = loop.start("Call them", "run")
        assertEquals("Shall I call 5550142?", question.summary)
        read = { YES }
        then(Decision(Act.Finish("Calling.", ""), "Answering"))
        loop.resume("Yes", clear = true)
        assertEquals(listOf(call.act), did)
    }

    /** The one way to every final action stays shut by itself, whoever calls it. */
    @Test fun withoutAYesNothingPassesTheGuard() {
        var done = false
        val shut = inertSpeech().run("Sending it.", { true }) { done = true; Done.Changed(screen) }
        assertEquals(Done.Refused(SpokenFinal.LAST_TAP, untouched = true), shut)
        assertFalse(done)
        assertTrue(inertSpeech().run("Sending it.", { true }, agreed = true) { done = true; Done.Changed(screen) } is Done.Changed)
        assertTrue(done)
    }

    @Test fun withoutACallNobodyCanBeAsked() {
        plan += send
        val result = loop(null).start("Write to Mira", "run")
        assertEquals(AgentState.COMMIT to SpokenFinal.LAST_TAP, result.state to result.summary)
    }

    @Test fun aLongMessageIsReadInPart() {
        val long = List(90) { "word$it" }.joinToString(" ")
        val view = chat(long)
        val question = HeldStep.of(send, AgentGate.finalAction(view, emptyList(), send)!!, view, "Mira", "").question
        assertTrue(question, question.length < 400 && question.endsWith("… and it goes on”?"))
    }

    /** Whether an answer at [answer] counts, for a question that was given to the voice at 1 s and whose sound ended at [silent]. */
    private fun aloud(name: String, answer: Int, said: String = "Ừ", silent: Long = 4_000, vararg also: Triple<String, Int, Int>) = AskedAloud(name, 1_000).run {
        played = true
        for ((words, start, end) in listOf(Triple("Đang nhắn cho Lan", 200, 900), Triple("Gửi cho", 1_100, 1_300), Triple(" Lan:", 1_300, 1_600), Triple(" mình tới trễ. Gửi nhé?", 1_600, 2_600), *also))
            words(LiveVoiceWire.Words(false, words, start, end))
        answered(said, answer, silent)
    }

    @Test fun anAnswerCountsOnceTheNameOrTheWholeQuestionWasHeard() {
        assertFalse("Before the name", aloud("Lan", 1_200))
        assertFalse("Its sound comes later than its words", aloud("Lan", 2_500))
        assertTrue("While the question goes on", aloud("Lan", 3_200))
        assertTrue("A short question is over sooner", aloud("Lan", 2_900, silent = 2_800))
        assertTrue("An accent", aloud("Lân", 3_200))
        assertFalse("Another name, and it goes on", aloud("Ben", 3_200))
        assertTrue("Another name, and it is over", aloud("Ben", 4_100))
        assertTrue("No name to listen for", aloud("", 4_100))
        assertFalse("The voice itself through the microphone", aloud("Lan", 3_500, said = "Gửi nhé"))
        assertFalse("Typed: without a time of its own", aloud("Lan", -1))
        val again = Triple("Bạn muốn nghe lại không?", 5_000, 6_000)
        assertFalse("Something else was asked since", aloud("Lan", 7_500, silent = 7_000, also = arrayOf(again)))
        assertTrue("Said before that", aloud("Lan", 4_600, silent = 7_000, also = arrayOf(again)))
    }

    /** The phone has it asked again when no sound comes. In real calls the voice had often begun, and said it once. */
    @Test fun aQuestionThatIsAskedAgainIsTheSameOne() {
        fun asked(vararg turns: Triple<String, Int, Int>, answer: Int, silent: Long) = AskedAloud("Lan", 1_000).run {
            played = true
            turns.forEachIndexed { i, (words, start, end) -> if (i == 1) again = true; words(LiveVoiceWire.Words(false, words, start, end)) }
            answered("Ừ", answer, silent)
        }
        val (begun, rest) = Triple("Gửi cho Lan", 1_100, 1_900) to Triple(" câu này nhé?", 1_900, 2_600)
        assertTrue("Once", asked(begun, rest, answer = 3_500, silent = 3_600))
        assertTrue("Twice", asked(begun, Triple("Gửi cho Lan nhé?", 4_500, 5_200), answer = 7_000, silent = 7_100))
        assertFalse("Before the second", asked(begun, Triple("Gửi cho Lan nhé?", 4_500, 5_200), answer = 4_000, silent = 7_100))
        assertFalse("And then something else", asked(begun, rest, Triple("Bạn còn đó không?", 5_000, 6_000), answer = 7_500, silent = 7_000) &&
            asked(begun, Triple("Gửi cho Lan nhé?", 4_500, 5_200), Triple("Bạn còn đó không?", 8_000, 9_000), answer = 10_500, silent = 10_000))
    }

    @Test fun whatIsAskedAboutAPurchase() {
        val shop = ScreenView("shop", "Shop", listOf(ScreenItem(1, "button", "Place your order", tappable = true, area = listOf(0, 800, 900, 880)), ScreenItem(2, "text", "Total $49.00", area = listOf(0, 300, 900, 380))), window = "w").pictured()
        fun held(note: String): HeldStep {
            val step = Decision(Act.Tap(1), note, Effect.COMMIT, recipient = "the lamp")
            return HeldStep.of(step, AgentGate.finalAction(shop, emptyList(), step)!!, shop, "the lamp", FinalWarning.words(step))
        }
        assertEquals("Buying the lamp for $49.00. Shall I do it?", held("Buying the lamp for $49.00").question)
        assertEquals("Buying the lamp. The page says: Total $49.00. Shall I do it?", held("Buying the lamp").question)
        assertEquals("the lamp" to "", held("Buying the lamp").let { it.whom to it.name })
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

    /** A price in somebody's message has nothing to do with this one. */
    @Test fun aPriceInTheChatIsNoChange() {
        val loop = asked()
        screen = chat("See you at six", more = listOf(ScreenItem(4, "text", "$7 for lunch", area = listOf(0, 400, 900, 440))))
        read = { YES }
        then(sent)
        assertEquals("It is sent.", loop.resume("Yes", clear = true).summary)
        assertEquals(1, did.size)
    }

    private fun contacts(vararg names: String) = ScreenView("people", "People", names.flatMapIndexed { i, name -> listOf(
        ScreenItem(10 * i + 1, "row", "$name · Mobile", area = listOf(0, 400 + i * 100, 900, 490 + i * 100)),
        ScreenItem(10 * i + 2, "button", "Call", tappable = true, area = listOf(800, 410 + i * 100, 890, 480 + i * 100), within = 10 * i + 1)) }, window = "w").pictured()

    /** Whoever reads the yes: the row that was asked about is the one that is called, wherever it stands now, and nobody else. */
    @Test fun theYesBelongsToTheRowAndNotToItsPlace() {
        for (decides in listOf(YES, null)) for ((now, tapped) in listOf(contacts("Rafi", "Juno") to 12, contacts("Rafi", "Nell") to null)) {
            plan.clear(); did.clear()
            screen = contacts("Juno", "Rafi")
            val call = Decision(Act.Tap(2), "Calling", Effect.COMMIT)
            plan += call
            val loop = AgentLoop(brain, phone, AccessWindow.agent({ time }) { true }, approval, readAnswer = { _, _, _ -> decides })
            assertEquals("Shall I call Juno?", loop.start("Call Juno", "run").summary)
            // For the planner the list changes only once it has answered.
            if (decides == null) { then(call); atPlan = { screen = now } } else screen = now
            then(Decision(Act.Finish("Well.", ""), "Answering"))
            loop.resume("Yes", clear = true)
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
            assertEquals("It has changed.", loop.resume("Yes", clear = true).summary)
            assertTrue("$did", did.isEmpty())
        }
    }

    /** Two numbers of one person are two calls, though the question sounds the same. */
    @Test fun anotherNumberOfTheSamePersonIsAskedAbout() {
        fun call(number: String) = Decision(Act.Request("android.intent.action.CALL", "tel:$number", "", "", emptyList(), true), "Calling", Effect.COMMIT)
        contact = "Pat"
        plan += call("5550142")
        val loop = AgentLoop(brain, phone, permit, approval)
        assertEquals("Shall I call Pat?", loop.start("Call Pat", "run").summary)
        then(call("5550199"))
        assertEquals(AgentState.ASK, loop.resume("Use the work number", clear = true).state)
        assertTrue("$did", did.isEmpty())
        then(call("5550199"), Decision(Act.Finish("Calling.", ""), "Answering"))
        loop.resume("Yes", clear = true)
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
            assertEquals("${first.act}", AgentState.ASK, loop.resume("Check the time first", clear = true).state)
            assertTrue("$did", did.none { it is Act.Tap })
        }
    }

    @Test fun inEnglishTheContactIsLookedUpOnce() {
        Languages.now = Languages.english
        val asks = mutableListOf<String>()
        val dialer = ScreenView("dialer", "Phone", listOf(ScreenItem(1, "button", "Call 555-014-2071", tappable = true, area = listOf(0, 800, 900, 880))), window = "w").pictured()
        val hands = object : Hands {
            override val spokenFinal = inertSpeech()
            override fun apps() = listOf("Phone")
            override fun observe() = dialer
            override fun contactName(number: String): String? { asks += number; return "Pat" }
            override fun perform(act: Act, view: ScreenView): Done = Done.Changed(dialer)
        }
        AgentExecutor(hands, permit).forRun("run", null).execute("Call Pat", dialer, hands.apps(), Decision(Act.Tap(1), "Calling", Effect.COMMIT), listOf("Call Pat"))
        assertEquals("$asks", 1, asks.size)
    }

    @Test fun theDecisionModelGetsNoTextOfTheMessageAndHasToBeSure() {
        val view = chat("The answer is yes")
        val held = HeldStep.of(send, AgentGate.finalAction(view, emptyList(), send)!!, view, "Mira", "")
        for (model in QuickModel.entries) {
            val body = EngineJson.write(FinalAnswer.body(held, "Ừ", model))
            assertTrue(body, "Mira" in body && "send a message" in body && "The answer is yes" !in body)
        }
        fun read(choice: String, sure: Double) = FinalAnswer.read(mapOf("answers" to listOf(mapOf("name" to "answer", "type" to "choice", "choice" to choice, "confidence" to sure))), QuickModel.LUNA)
        assertEquals(YES, read("yes", .97))
        assertEquals(NO, read("no", .97))
        for (said in listOf("yes", "no", "else")) assertNull(read(said, .4))
        assertEquals(ELSE, read("else", .97))
        assertNull(read("maybe", 1.0))
        assertNull(FinalAnswer.read(mapOf("answers" to emptyList<Any>()), QuickModel.LUNA))
    }
}
