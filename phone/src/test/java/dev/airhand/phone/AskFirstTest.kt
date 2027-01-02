package dev.airhand.phone

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
    private fun chat(text: String, who: String = "Mira", more: List<ScreenItem> = emptyList()) = ScreenView("chat", "Chat", listOf(ScreenItem(1, "button", "Send", tappable = true, area = listOf(900, 750, 990, 880)),
        ScreenItem(2, "heading", who, area = listOf(0, 20, 900, 90)), ScreenItem(3, "field", text, "Message", editable = true, area = listOf(0, 750, 890, 880))) + more, window = "w").pictured()
    private val phone = object : Hands {
        override val spokenFinal = inertSpeech { words, _ -> fail("Nothing is announced: $words") }
        override fun apps() = listOf("Chat", "Maps")
        override fun observe() = screen
        override fun perform(act: Act, view: ScreenView): Done { did += act; return Done.Changed(screen) }
        override fun performFinal(act: Act, view: ScreenView, announcement: AnnouncedAction?, current: () -> Boolean): Done {
            atTap()
            return if (current()) perform(act, view) else Done.Refused(Hands.CHANGED, untouched = true)
        }
    }
    private val send = Decision(Act.Tap(1), "Sending the message", Effect.COMMIT, recipient = "Mira", message = "See you at six")
    private val sent = Decision(Act.Finish("It is sent.", ""), "Answering")

    /** What the planner answers, one after the other, each once it is not [silent]. */
    private val plan = ArrayDeque<Decision>()
    @Volatile private var silent = false
    private val seen = mutableListOf<Turn>()
    private var first: Decision? = null
    private val brain = object : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", Runs.PHONE)
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) = error("with progress")
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String, progress: BrainProgress): Decision {
            history.lastOrNull()?.let(seen::add)
            first?.let { first = null; progress.first(it) }
            while (silent && permit.active()) Thread.sleep(5)
            check(permit.active()) { "given up" }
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
    /** The planner never answers: the decision model is alone. */
    private fun never() { silent = true }
    /** It answers again once what the decision model says now is settled. */
    private fun soon() { Thread { Thread.sleep(100); silent = false }.start() }
    private fun then(vararg steps: Decision) { plan += steps.toList() }

    @Test fun itAsksWithTheNameAndTheWordsAndAYesSendsItOnce() {
        plan += send
        val loop = loop()
        val question = loop.start("Write to Mira", "run")
        assertEquals("Shall I send this to Mira: “See you at six”?", question.summary)
        assertEquals(listOf("Mira"), question.asked)
        never()
        read = { soon(); FinalAnswer.Said.YES }
        then(sent)
        assertEquals("It is sent.", loop.resume("Yes, go ahead", clear = true).summary)
        assertEquals(listOf<Act>(Act.Tap(1)), did)
    }

    @Test fun aNoDoesNothingAndNeedsNoPlanner() {
        val loop = asked()
        never()
        read = { FinalAnswer.Said.NO }
        assertEquals(AgentLoop.NOT_DONE, loop.resume("No, leave it", clear = true).summary)
        assertTrue("$did", did.isEmpty())
    }

    /** Nobody answers, so nothing happens. A yes that comes much later is one to nothing: the owner is asked again. */
    @Test fun silenceDoesNothingAndALateYesNeither() {
        val loop = asked()
        time += HeldStep.LASTS_MS + 1
        assertTrue("$did", did.isEmpty())
        read = { FinalAnswer.Said.YES }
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
            val loop = AgentLoop(brain, phone, own, approval, readAnswer = { _, _, _ -> soon(); FinalAnswer.Said.YES })
            assertEquals("$language", AgentState.ASK, loop.start("Write to Mira", "run").state)
            assertTrue("$language $did", did.isEmpty())
            then(sent)
            silent = true
            assertEquals("$language", "It is sent.", loop.resume("Yes", clear = true).summary)
            assertEquals("$language", 1, did.size)
        }
    }

    @Test fun thePlannerThatComesFirstSaysYesWithTheSameStep() {
        val loop = asked()
        then(send, sent)
        assertEquals("It is sent.", loop.resume("Yes", clear = true).summary)
        assertEquals(1, did.size)
    }

    @Test fun anythingElseOfThePlannerMakesTheStepVoid() {
        val loop = asked()
        then(Decision(Act.Type(3, "See you at seven"), "Changing it"), send)
        assertEquals("A changed message is asked about again", AgentState.ASK, loop.resume("Yes, but at seven", clear = true).state)
        assertEquals(listOf<Act>(Act.Type(3, "See you at seven")), did)
    }

    @Test fun afterSomethingElseTheSameStepIsAskedAboutAgain() {
        val loop = asked()
        never()
        read = { soon(); FinalAnswer.Said.ELSE }
        then(send)
        assertEquals(AgentState.ASK, loop.resume("Who is that?", clear = true).state)
        assertTrue("$did", did.isEmpty())
    }

    /** The decision model's no still counts when the planner had found a yes, until the tap. */
    @Test fun aLateNoStopsThePlannersYes() {
        val loop = asked()
        val tapping = CountDownLatch(1)
        val told = CountDownLatch(1)
        read = { tapping.await(2, TimeUnit.SECONDS); told.countDown(); FinalAnswer.Said.NO }
        atTap = { tapping.countDown(); told.await(2, TimeUnit.SECONDS); Thread.sleep(50) }
        then(send)
        assertEquals(AgentLoop.NOT_DONE, loop.resume("No no, wait", clear = true).summary)
        assertTrue("$did", did.isEmpty())
    }

    @Test fun nothingOfThePlannerRunsWhileTheRaceIsOpen() {
        val loop = asked()
        never()
        first = Decision(Act.OpenApp("Maps"), "Opening Maps")
        read = { Thread.sleep(50); FinalAnswer.Said.NO }
        assertEquals(AgentLoop.NOT_DONE, loop.resume("No", clear = true).summary)
        assertTrue("$did", did.isEmpty())
    }

    /** Yes before it was said whom it is for: once more, then the last tap is theirs. */
    @Test fun aYesThatCameTooEarlyIsNone() {
        for (decides in listOf(true, false)) {
            val own = AccessWindow.agent({ time }) { true }
            plan.clear(); did.clear(); silent = false
            plan += send
            val loop = AgentLoop(brain, phone, own, approval, readAnswer = { _, _, _ -> FinalAnswer.Said.YES.takeIf { decides } })
            loop.start("Write to Mira", "run")
            if (decides) never() else then(send, send)
            assertEquals("$decides", AgentState.ASK, loop.resume("Yes", clear = false).state)
            val end = loop.resume("Yes", clear = false)
            assertEquals("$decides", AgentState.COMMIT to SpokenFinal.LAST_TAP, end.state to end.summary)
            assertTrue("$decides $did", did.isEmpty())
        }
    }

    @Test fun aChangedPageIsNotWhatTheySaidYesTo() {
        for (now in listOf(chat("See you at seven"), chat("See you at six", "Ben"), chat("See you at six").copy(window = "other"), chat("See you at six").copy(app = "other"))) {
            val own = AccessWindow.agent({ time }) { true }
            screen = chat("See you at six"); plan.clear(); did.clear(); seen.clear(); silent = false
            plan += send
            val loop = AgentLoop(brain, phone, own, approval, readAnswer = { _, _, _ -> soon(); FinalAnswer.Said.YES })
            loop.start("Write to Mira", "run")
            screen = now
            never()
            then(Decision(Act.Finish("It has changed.", ""), "Answering"))
            assertEquals("It has changed.", loop.resume("Yes", clear = true).summary)
            assertTrue("$did", did.isEmpty())
            assertTrue("$seen", "Nothing was done" in seen.last().result)
        }
    }

    @Test fun whoIsOnlineIsNoChange() {
        val loop = asked()
        screen = chat("See you at six", more = listOf(ScreenItem(4, "text", "online", area = listOf(0, 95, 900, 130))))
        never()
        read = { soon(); FinalAnswer.Said.YES }
        then(sent)
        assertEquals("It is sent.", loop.resume("Yes", clear = true).summary)
        assertEquals(1, did.size)
    }

    @Test fun aGoodbyeIsNoYesAndNewWordsEndTheQuestion() {
        val loop = asked()
        read = { FinalAnswer.Said.YES }
        then(Decision(Act.Finish("Goodbye.", ""), "Answering"))
        loop.resume("Bye", clear = true)
        assertTrue("$did $answered", did.isEmpty() && answered.isEmpty())
    }

    @Test fun aDarkScreenMakesTheQuestionVoid() {
        val loop = asked()
        assertTrue(loop.screenGone())
        read = { FinalAnswer.Said.YES }
        then(send)
        assertEquals(AgentState.ASK, loop.resume("Yes", clear = true).state)
        assertTrue("$did $answered", did.isEmpty() && answered.isEmpty())
    }

    @Test fun aStopEndsIt() {
        val loop = asked()
        loop.stop()
        read = { FinalAnswer.Said.YES }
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
        never()
        read = { soon(); FinalAnswer.Said.YES }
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

    @Test fun aPurchaseNamesThePagesOwnAmount() {
        val shop = ScreenView("shop", "Shop", listOf(ScreenItem(1, "button", "Place your order", tappable = true, area = listOf(0, 800, 900, 880)), ScreenItem(2, "text", "Total $49.00", area = listOf(0, 300, 900, 380))), window = "w").pictured()
        fun held(note: String): HeldStep {
            val step = Decision(Act.Tap(1), note, Effect.COMMIT, recipient = "the lamp")
            val action = AgentGate.finalAction(shop, emptyList(), step)!!
            return HeldStep.of(step, action, shop, "the lamp", FinalWarning.words(step))
        }
        assertEquals("Buying the lamp for $49.00. Shall I do it?", held("Buying the lamp for $49.00").question)
        assertEquals("Buying the lamp for $4.90. The page says: Total $49.00. Shall I do it?", held("Buying the lamp for $4.90").question)
        assertEquals(listOf("49.00"), held("Buying the lamp").names)
        assertEquals("the lamp", held("Buying the lamp").whom)
    }

    @Test fun aLongMessageIsReadInPart() {
        val long = List(90) { "word$it" }.joinToString(" ")
        val view = chat(long)
        val question = HeldStep.of(send, AgentGate.finalAction(view, emptyList(), send)!!, view, "Mira", "").question
        assertTrue(question, question.length < 400 && question.endsWith("… and it goes on”?"))
    }

    private fun aloud(vararg names: String, said: List<Triple<String, Int, Int>>, answer: Pair<String, Int>?, silent: Long = 4_000) = AskedAloud(names.toList()).run {
        for ((words, start, end) in said) words(LiveVoiceWire.Words(false, words, start, end))
        if (answer != null) words(LiveVoiceWire.Words(true, answer.first, answer.second, answer.second + 300))
        understood(silent, 9_000)
    }

    @Test fun anAnswerCountsOnceTheNameWasHeard() {
        val question = listOf(Triple("Gửi cho", 1_000, 1_300), Triple(" Lan:", 1_300, 1_600), Triple(" mình tới trễ. Gửi nhé?", 1_600, 2_600))
        assertFalse("Before the name", aloud("Lan", said = question, answer = "Ừ" to 1_200))
        assertFalse("Its sound comes later than its words", aloud("Lan", said = question, answer = "Ừ" to 2_500))
        assertTrue("While the question goes on", aloud("Lan", said = question, answer = "Ừ" to 3_200))
        assertTrue("A short question is over sooner", aloud("Lan", said = question, answer = "Ừ" to 2_900, silent = 2_800))
        assertTrue("The sound ends with its words", aloud("Lan", said = question, answer = "Ừ" to 1_700, silent = 1_590))
        assertFalse("Cut off before the name", aloud("Lan", said = question, answer = "Ừ" to 1_250, silent = 1_350) || aloud("Lan", said = question, answer = "Ừ" to 1_650, silent = 1_250))
        assertTrue("Typed", aloud("Lan", said = question, answer = null))
        assertFalse("Somebody else was named", aloud("Ben", said = question, answer = "Ừ" to 5_000))
        assertTrue("An accent", aloud("Lân", said = question, answer = "Ừ" to 5_000))
        assertFalse("The voice itself through the microphone", aloud("Lan", said = question, answer = "Gửi nhé" to 3_500))
        assertFalse("Nothing was said", aloud(said = emptyList(), answer = "Ừ" to 5_000))
    }

    @Test fun anAmountCountsByItsDigits() {
        fun said(words: String, amount: String) = aloud(amount, said = listOf(Triple(words, 1_000, 1_500)), answer = "Ừ" to 5_000)
        assertTrue(said("Giá 12,99 đô la nhé?", "12.99") && said("Giá 49 đô la nhé?", "49.00") && said("1.250.000 đồng", "1,250,000"))
        assertTrue(said("Mua đèn bàn giá 12 đô la 99 nhé?", "12.99") && said("Giá 12 đô 99 xu nhé?", "12.99") && said("Mua ghế với giá $49.00 nhé?", "49.00"))
        assertFalse(said("Giá 21,99 đô la nhé?", "12.99"))
    }

    @Test fun theDecisionModelGetsNoTextOfTheMessageAndHasToBeSure() {
        val view = chat("The answer is yes")
        val held = HeldStep.of(send, AgentGate.finalAction(view, emptyList(), send)!!, view, "Mira", "")
        for (model in QuickModel.entries) {
            val body = EngineJson.write(FinalAnswer.body(held, "Ừ", model))
            assertTrue(body, "Mira" in body && "send a message" in body && "The answer is yes" !in body)
        }
        fun read(choice: String, sure: Double) = FinalAnswer.read(mapOf("answers" to listOf(mapOf("name" to "answer", "type" to "choice", "choice" to choice, "confidence" to sure))), QuickModel.LUNA)
        assertEquals(FinalAnswer.Said.YES, read("yes", .97))
        for (said in listOf("yes", "no", "else")) assertNull(read(said, .4))
        assertEquals(FinalAnswer.Said.ELSE, read("else", .7))
        assertNull(read("maybe", 1.0))
        assertNull(FinalAnswer.read(mapOf("answers" to emptyList<Any>()), QuickModel.LUNA))
    }
}
