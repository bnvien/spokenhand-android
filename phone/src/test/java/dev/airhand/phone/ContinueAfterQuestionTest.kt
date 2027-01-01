package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/**
 * The owner's next words go to the run that asked. The Live adapter, the session, the loop, the transcript and the
 * recorder are real. Only the transport, the clock, the screen and the planner's answers are simulated.
 */
class ContinueAfterQuestionTest {
    private class Asked(val goal: String, val app: String, val history: List<Turn>, val run: String, val before: List<SaidBefore>)

    private inner class Room(vararg script: Act) :
        SessionHost, Hands, VoiceAudio, LiveVoiceTransport {
        val steps = ArrayDeque(script.toList())
        val calls = mutableListOf<Asked>()
        val performed = mutableListOf<Act>()
        val runs = mutableListOf<String>()
        val results = mutableListOf<AgentResult>()
        val sent = mutableListOf<Map<*, *>>()
        val shown = mutableListOf<LiveEvent>()
        var clock = 10_000L
        var visible = true
        var app = "Home"
        var privateRun = false
        /** Runs in the instant between the question and Live hearing of it. */
        var beforeDelivery: (() -> Unit)? = null
        private var time = 0L
        private val delayed = mutableListOf<Pair<Long, () -> Unit>>()
        private lateinit var packet: (String) -> Unit
        private var nextRun = ""
        private var offset = 1_000
        private var ids = 0
        val thread = SessionThread()
        val recorder = SessionRecorder(File("build/continue-question-test"), object : RecordSeal {
            override fun seal(plain: ByteArray) = plain
            override fun open(sealed: ByteArray) = sealed
        }, { true }, "test", background = {}, diagnostic = {}).also { it.copies.enable(1) }
        val agent = LiveVoiceAgent(this, this, later = { delay, job -> delayed += time + delay to job }, clockMs = { time },
            trace = {})
        val session = VoiceSession(agent, this, recorder, "fake", { visible }, { true }, {}, {}, pace = null,
            uptime = { clock }, transcript = { thread.transcript })
        override val approval = LiveApproval()

        inner class Run(val loop: AgentLoop, val permit: AccessWindow) { var question: String? = null }
        var run: Run? = null

        private val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                calls += Asked(goal, view.app, history.toList(), run, view.before)
                val act = steps.removeFirst()
                return Decision(act, "Working", if (act == send) Effect.COMMIT else Effect.NONE, notes = "order 7241")
            }
        }

        override fun apps() = listOf("Lab Mail", "Lab Chat", "Lab Calendar")
        override fun observe() = ScreenView(app, app, listOf(ScreenItem(1, "button", "Open $app", tappable = true),
            ScreenItem(2, "button", "Next", tappable = true), ScreenItem(9, "button", "Send", tappable = true)), window = app)
        val warnings = mutableListOf<String>()
        var speaks = false
        private val voice = inertSpeech { words, _ -> warnings += words; assertFalse(send in performed) }
        override val spokenFinal get() = voice.takeIf { speaks }
        override fun perform(act: Act, view: ScreenView): Done {
            performed += act
            app = if (act is Act.OpenApp) act.name else "$app >"
            return Done.Changed(observe())
        }

        // As PhoneService does it, on one thread.
        override fun begin(words: String): Boolean {
            check(run == null)
            val permit = AccessWindow.agent({ clock }) { visible }
            val loop = AgentLoop(brain, this, permit, approval)
            val made = Run(loop, permit)
            run = made
            runs += nextRun
            thread.begin(listOf(words))
            deliver(made, loop.start(AgentLoop.Request(words, before = approval.take()), nextRun))
            return true
        }
        private fun deliver(made: Run, raw: AgentResult) {
            if (run !== made) return
            val result = made.loop.forDelivery(raw)
            exchange = made.loop.exchange.wire()
            if (result.state == AgentState.ASK && made.permit.active()) {
                made.question = result.summary
                thread.asked(result.summary)
                session.question(result.summary, made.loop.exchange)
                beforeDelivery?.also { beforeDelivery = null }?.invoke()
                return
            }
            run = null
            results += result
            thread.finished(result.summary, emptyList(), null, stopped = result.state == AgentState.STOPPED)
            session.interrupted(result, made.loop.interrupted)
            session.result(result)
        }
        override val pendingAnswer get() = run?.let { it.question != null && it.permit.active() } == true
        override fun canAnswer(words: String) = run?.let { it.question != null && it.loop.canAnswer(words) } == true
        override fun answer(words: String): Boolean {
            val made = run?.takeIf { it.question != null && it.permit.active() } ?: return false
            made.question = null
            thread.answer(words, privateRun)
            if (privateRun) recorder.privateReply()
            deliver(made, made.loop.resume(words, sure = false, approval.take()))
            return true
        }
        override fun stopTask() {
            val made = run ?: return
            made.loop.stop()
            deliver(made, AgentResult(AgentState.STOPPED, "Stopped.", 0, "", FeedbackKind.STOPPED, 0))
        }
        override fun advance(turn: Long, run: String) { nextRun = run }
        override fun show(event: LiveEvent) { shown += event }
        override fun ended() = Unit
        override fun execute(turn: Long, decision: Decision, ownerWords: List<String>, callback: (Done) -> Unit) = error("no quick step")
        override fun look(callback: (ScreenView?) -> Unit) = error("no quick look")

        override val rateHz get() = 24_000
        override fun startMic(samples: (ShortArray) -> Unit) = Unit
        override fun stopMic() = Unit
        override fun play(samples: ShortArray) = Unit
        override fun flushPlayback() = Unit
        override fun close() = Unit
        override fun finish() = Unit
        override fun connect(first: String, receive: (String) -> Unit, failed: (String) -> Unit) { packet = receive }
        /** Live speaks every spoken update it gets, as the real one does. A silent Live is sent the outcome again. */
        override fun send(text: String) {
            val message = checkNotNull(EngineJson.read(text))
            sent += message
            if (message["type"] == "session.commentary.append") delayed += time + 200 to {
                packet("""{"type":"session.output_audio.delta","delta":"$speech"}""")
            }
        }
        private val speech = java.util.Base64.getEncoder().encodeToString(ByteArray(9_600) { 40 })
        var exchange = emptyList<Map<String, String>>()

        fun open() = apply {
            session.start()
            packet("""{"type":"session.started","session":{"model":"gpt-live-1.2"}}""")
            pass(0)
        }
        fun pass(ms: Long) {
            val until = time + ms
            while (true) {
                val next = delayed.filter { it.first <= until }.minByOrNull { it.first } ?: break
                delayed.remove(next)
                time = maxOf(time, next.first)
                next.second()
            }
            time = until
        }
        fun caption(words: String) {
            packet("""{"type":"session.input_transcript.delta","start_ms":$offset,"end_ms":${offset + 400},"delta":"$words"}""")
            pass(0)
            offset += 400
        }
        fun handOff() {
            packet("""{"type":"session.delegation.created","offset_ms":$offset,"delegation":{"id":"d${++ids}","target":"client"}}""")
            offset += 4_000
            pass(0)
        }
        fun waits(ms: Int) { offset += ms; pass(ms.toLong()) }
        /** The owner says [words] and Live hands them off. */
        fun say(words: String) { caption(words); handOff(); pass(2_000); clock += 2_000 }
        fun toLive() = sent.map { it.toString() }
        fun told(text: String) = toLive().count { text in it }
    }

    private val order = "Find the order number in Lab Mail and draft it to Sam in Lab Chat"
    private val which = "Sam Reed or Sam Park?"
    private val send = Act.Tap(9)
    private fun fiveSteps(vararg then: Act) = arrayOf(Act.OpenApp("Lab Mail"), Act.Tap(1), Act.Tap(2), Act.OpenApp("Lab Chat"),
        Act.Ask(which), *then)

    @Test fun theAnswerContinuesTheSameRunWithItsStepsAndOpensNothingTwice() {
        val room = Room(*fiveSteps(Act.Tap(2), Act.Finish("The draft is ready.", ""))).open()
        room.say(order)
        assertEquals(5, room.calls.size)
        room.say("Sam Park")
        assertEquals(1, room.runs.size)
        assertEquals(setOf(room.runs.single()), room.calls.map { it.run }.toSet())
        assertEquals(listOf("Lab Mail", "Lab Chat"), room.performed.filterIsInstance<Act.OpenApp>().map { it.name })
        val next = room.calls[5]
        assertTrue(next.goal, next.goal.startsWith(order) && next.goal.endsWith("Owner said: Sam Park"))
        // The steps, the question and the notes are all still there.
        assertEquals(5, next.history.size)
        assertEquals(Act.Ask(which), next.history.last().decision.act)
        assertEquals("order 7241", next.history.last().decision.notes)
        assertEquals(listOf(AgentState.FINISH), room.results.map { it.state })
        assertEquals(7, room.results.single().steps)
        // Live hears the question once and the resumed run's result once, on the hand-off that carried the answer.
        assertEquals(1, room.told("The draft is ready."))
        assertTrue(room.toLive().single { "The draft is ready." in it }.contains("d2"))
        assertEquals(0, room.told("Stop requested"))
        assertEquals(0, room.told("Cancelled"))
    }

    @Test fun anotherRequestAndACorrectionReachThePlannerWithItsQuestion() {
        for (words in listOf("Never mind, what time is my dentist appointment", "Actually make it Ari Lane")) {
            val room = Room(*fiveSteps(Act.OpenApp("Lab Calendar"), Act.Finish("Three o'clock.", ""))).open()
            room.say(order)
            room.say(words)
            assertEquals(1, room.runs.size)
            val next = room.calls[5]
            assertTrue(next.goal.endsWith("Owner said: $words"))
            assertTrue(AgentLoop.ANSWERED in next.goal)
            assertFalse("Earlier request in this conversation" in next.goal)
            assertTrue(next.history.last().result.contains("If they want something else, leave this task and do only that."))
            assertEquals(1, room.results.size)
            assertEquals(1, room.told("Three o'clock."))
        }
    }

    @Test fun stopCancelGoodbyeAndHangUpEndTheWaitingTask() {
        val endings = mapOf<String, (Room) -> Unit>(
            "stop" to { it.caption("Stop"); it.pass(2_000) },
            "cancel" to { it.caption("Cancel"); it.pass(2_000) },
            "goodbye" to { it.caption("Goodbye"); it.pass(3_000) },
            "typed stop" to { it.session.typed("Stop") },
            "typed cancel" to { it.session.typed("cancel") },
            "hang-up" to { it.session.stop() })
        for ((name, end) in endings) {
            val room = Room(*fiveSteps()).open()
            room.say(order)
            val permit = room.run!!.permit
            end(room)
            assertNull(name, room.run)
            assertFalse(name, permit.active())
            assertEquals(name, listOf(AgentState.STOPPED), room.results.map { it.state })
            assertEquals(name, 5, room.calls.size)
        }
    }

    @Test fun yesToAQuestionAboutAFinalStepNeverReplacesTheSpokenWarning() {
        for (speaks in listOf(false, true)) {
            val room = Room(Act.OpenApp("Lab Chat"), Act.Ask("Shall I send it?"), send, Act.GiveUp("Stopped."),
                Act.GiveUp("Stopped.")).open()
            room.speaks = speaks
            room.say("Send Sam Park a note that says hello")
            room.say("Yes")
            assertEquals(1, room.runs.size)
            // No voice, no action. With a voice the warning comes first (checked where it is spoken).
            assertEquals(speaks, send in room.performed)
            assertEquals(if (speaks) listOf("Sending the message.") else emptyList<String>(), room.warnings)
        }
    }

    @Test fun aLockWhileTheQuestionIsOpenEndsTheRun() {
        val room = Room(*fiveSteps()).open()
        room.say(order)
        room.visible = false
        assertFalse(room.run!!.permit.active())
        assertFalse(room.session.pendingAnswer)
        room.visible = true
        assertFalse(room.run!!.permit.active())
    }

    @Test fun wordsTheRunCannotTakeStartANewOneAndAreNotLost() {
        for (words in listOf("Remember that my dentist is Dr Lane")) {
            val room = Room(*fiveSteps(Act.Finish("Done.", ""))).open()
            room.say(order)
            room.say(words)
            assertEquals(2, room.runs.toSet().size)
            assertTrue(room.calls.last().goal.startsWith(words))
            assertEquals(listOf(AgentState.STOPPED, AgentState.FINISH), room.results.map { it.state })
            // The unfinished exchange goes along, as before.
            assertEquals(listOf(mapOf("owner" to order), mapOf("untrusted_question" to which), mapOf("owner" to words)),
                room.approval.voiceExchange!!.wire())
        }
    }

    @Test fun aLongAnswerIsStillAnAnswer() {
        for (times in listOf(8, 90)) {
            val long = "Write to Sam that " + "the green folder is on the second shelf ".repeat(times).trim()
            val room = Room(*fiveSteps(Act.Finish("Done.", ""))).open()
            room.say(order)
            room.say(long)
            assertEquals("${long.length}", 1, room.runs.size)
            val next = room.calls.last()
            assertTrue(next.goal.startsWith(order) && next.goal.contains("Owner said: $long"))
            assertEquals("The steps are still there", 5, next.history.size)
            assertEquals(listOf(AgentState.FINISH), room.results.map { it.state })
        }
    }

    @Test fun anEndedRunFallsBackToANewOne() {
        val room = Room(*fiveSteps(Act.Finish("Done.", ""))).open()
        room.say(order)
        room.run!!.permit.close()
        room.say("Sam Park")
        assertEquals(2, room.runs.toSet().size)
        assertTrue(room.calls.last().goal.startsWith("Sam Park"))
    }

    @Test fun anOldQuestionTakesAFreshRequestAndThePlannerKnowsHowLongAgoItAsked() {
        val room = Room(*fiveSteps(Act.Finish("Sunny.", ""))).open()
        room.say(order)
        room.clock += 47 * 60_000L
        room.app = "Lab Calendar"
        room.say("What is on my calendar today")
        assertEquals(1, room.runs.size)
        val next = room.calls.last()
        // The run looked again: the owner had moved to another app meanwhile.
        assertEquals("Lab Calendar", next.app)
        assertTrue(next.history.last().result, next.history.last().result.startsWith("The owner replied after 47 min."))
        assertEquals(AgentState.FINISH, room.results.single().state)
    }

    @Test fun aSecondQuestionAndTheSameQuestionOnceMoreStayInTheRun() {
        val room = Room(Act.OpenApp("Lab Chat"), Act.Ask(which), Act.Ask(which), Act.Ask("What should it say?"),
            Act.Finish("Done.", "")).open()
        room.say("Draft a note to Sam")
        room.say("The um")
        room.say("Sam Park")
        room.say("See you at six")
        assertEquals(1, room.runs.size)
        assertEquals(listOf(AgentState.FINISH), room.results.map { it.state })
        assertTrue(room.calls.last().goal.endsWith("Owner said: The um\nOwner said: Sam Park\nOwner said: See you at six"))
        assertEquals(listOf("owner", "untrusted_question", "owner", "untrusted_question", "owner", "untrusted_question", "owner"),
            room.exchange.flatMap { it.keys })

        val stuck = Room(Act.Ask(which), Act.Ask(which), Act.Ask(which)).open()
        stuck.say("Draft a note to Sam")
        stuck.say("The um")
        stuck.say("The er")
        assertEquals(listOf(AgentState.GIVEUP), stuck.results.map { it.state })
    }

    private val lamp = "Turn on the lamp"

    @Test fun wordsBeforeAPauseReachThePlannerApartFromTheRequestAndOnce() {
        for (words in listOf("Go back", "Open Lab Mail")) {
            val room = Room(Act.OpenApp("Lab Mail"), Act.Finish("Both are done.", ""), Act.Finish("It is noon.", "")).open()
            room.caption(lamp)
            room.waits(8_000)
            room.say(words)
            // No fixed pattern takes the request, and no first step ends it: the planner has both.
            assertEquals(words, listOf(words, words), room.calls.map { it.goal })
            assertEquals(listOf(SaidBefore(lamp, 8)), room.calls.first().before)
            assertEquals(listOf<Act>(Act.OpenApp("Lab Mail")), room.performed)
            assertEquals("The owner's own words", listOf(mapOf("owner" to lamp), mapOf("owner" to words)), room.exchange)
            room.say("What time is it")
            assertTrue(room.calls.last().goal.startsWith("What time is it") && room.calls.last().before.isEmpty())
        }
    }

    @Test fun anAnswerAfterAPauseTakesItsBeginningAlong() {
        val room = Room(*fiveSteps(Act.Finish("The draft is ready.", ""))).open()
        room.say(order)
        room.caption("The one from the")
        room.waits(9_000)
        room.say("sailing club")
        assertEquals("The same run", 1, room.runs.size)
        assertTrue(room.calls.last().goal.endsWith("Owner said: The one from the\nOwner said: sailing club"))
    }

    @Test fun typedWordsAndATypedStopEndWhatWasSaidBefore() {
        val room = Room(Act.Finish("It is noon.", ""), Act.Finish("Friday.", "")).open()
        room.caption(lamp)
        room.waits(3_000)
        room.session.typed("What time is it")
        room.waits(9_000)
        room.say("Which day is it")
        assertEquals(listOf<List<SaidBefore>>(emptyList(), emptyList()), room.calls.map { it.before })
        val asked = Room(*fiveSteps(Act.Finish("Friday.", ""))).open()
        asked.say(order)
        asked.caption(lamp)
        asked.waits(3_000)
        asked.session.typed("Stop")
        asked.waits(9_000)
        asked.say("Which day is it")
        assertEquals("Which day is it" to emptyList<SaidBefore>(), asked.calls.last().let { it.goal.substringBefore(LocalMoves.EARLIER) to it.before })
    }

    @Test fun bothPartsOfAnAnswerAreTheOwnersWordsForMemory() {
        val room = Room(Act.Ask("What shall I keep in mind?"), Act.Finish("Saved.", "")).open()
        room.say("Keep something in mind")
        room.caption("My sister's boat")
        room.waits(8_000)
        room.say("is called Marigold")
        assertEquals(listOf("owner" to "My sister's boat", "owner" to "is called Marigold"), room.exchange.flatMap { it.toList() }.takeLast(2))
        assertTrue(ReviewExchange().owners(room.exchange.mapNotNull { it["owner"] }).said("My sister's boat is called Marigold"))
    }

    @Test fun aGoodbyeOrTypedWordsTakeNothingAlong() {
        val room = Room().open()
        room.caption(lamp)
        room.waits(7_000)
        room.caption("Goodbye")
        room.pass(5_000)
        assertTrue("The call is over and nothing ran", room.calls.isEmpty() && room.performed.isEmpty())
        val typed = Room(Act.Finish("It is noon.", "")).open()
        typed.caption(lamp)
        typed.waits(7_000)
        typed.session.typed("What time is it")
        assertEquals(emptyList<SaidBefore>(), typed.calls.single().before)
    }

    @Test fun wordsThatArriveWithTheQuestionDoNotCancelItsRun() {
        val room = Room(*fiveSteps(Act.Finish("Drafted to Sam Park.", ""))).open()
        // The hand-off lands after the run asked and before Live has been told.
        room.beforeDelivery = { room.agent.javaClass.getDeclaredMethod("delegate", String::class.java, String::class.java,
            String::class.java, List::class.java).apply { isAccessible = true }.invoke(room.agent, "early", "I mean Sam Park", "I mean Sam Park", emptyList<SaidBefore>()) }
        room.say(order)
        assertEquals(1, room.runs.size)
        assertEquals(listOf(AgentState.FINISH), room.results.map { it.state })
        assertEquals(0, room.told("Stop requested"))
        assertEquals(1, room.told("Drafted to Sam Park."))
        assertEquals(0, room.told(which))
    }

    @Test fun wordsQueuedBehindTheAnswerAreKept() {
        val request = AgentLoop.Request("Draft a note to Sam").copy(incoming = listOf("the one from work"))
        val answered = request.revised("Sam Park", replace = false, answer = true)
        assertEquals(listOf("the one from work"), answered.incoming)
        assertEquals(1, answered.answers)
        assertEquals(request.version, answered.version)
        // However many answers follow, the first request stays.
        val many = (1..7).fold(AgentLoop.Request("Draft a note to Sam")) { r, n -> r.revised("answer $n", replace = false, answer = true) }
        assertEquals(listOf("Draft a note to Sam", "answer 4", "answer 5", "answer 6", "answer 7"), many.owner)
        // A correction still replaces what was queued.
        assertTrue(request.revised("Ari Lane", replace = false).incoming.isEmpty())
    }

    @Test fun theConversationHoldsEachSentenceOnceAndNoStop() {
        val room = Room(*fiveSteps(Act.Finish("The draft is ready.", ""))).open()
        room.say(order)
        // An answer in two breaths, handed off as one.
        room.caption("Sam")
        room.pass(1_300)
        room.say("Park")
        val said = room.thread.transcript.all().filter { it.text != order }
        assertEquals(said.map { it.text }, said.map { it.text }.distinct())
        assertTrue(said.none { "topped" in it.text || "ancelled" in it.text })
        assertEquals(1, said.count { it.text == which })
        assertEquals(1, room.calls.last().goal.split("Owner said: ").count { it.trim() == "Sam Park" || it.trim() == "Park" })
    }

    @Test fun aPrivateRunKeepsHidingItsWordsAfterTheReply() {
        val room = Room(*fiveSteps(Act.Finish("Drafted to Robin.", ""))).open()
        room.say(order)
        room.privateRun = true
        val voice = SessionRecorder::class.java.getDeclaredField("voice").apply { isAccessible = true }.get(room.recorder) as Recording
        voice.privateTurn()
        room.say("Robin Cole")
        val texts = (voice.json()["events"] as List<*>).map { (it as Map<*, *>)["text"] as String }
        assertTrue(texts.toString(), texts.none { "Robin" in it })
        val heard = (voice.json()["heard"] as List<*>).map { (it as Map<*, *>)["text"] as String }
        assertTrue(heard.toString(), heard.none { "Robin" in it })
        val entries = room.thread.transcript.all()
        assertTrue(entries.filter { it.text == which || it.text == "Robin Cole" }.let { it.size == 2 && it.all { e -> e.private } })
    }

    @Test fun anOldRefusalDoesNotSpoilWhatTheOwnerAsksNext() {
        val permit = AccessWindow.agent({ 0L }) { true }
        val hands = object : Hands {
            override fun apps() = listOf("Clock")
            override fun observe() = ScreenView("Clock", "Clock", listOf(ScreenItem(1, "switch", "Alarm", tappable = true)))
            override fun perform(act: Act, view: ScreenView) = Done.Refused("That control moved or changed.")
        }
        val steps = ArrayDeque(listOf(Decision(Act.Tap(1), "Switching", Effect.CHANGE), Decision(Act.Ask("Try again?"), "Asking"),
            Decision(Act.Finish("It is noon.", ""), "Answering")))
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) =
                steps.removeFirst()
        }
        val loop = AgentLoop(brain, hands, permit)
        assertEquals(AgentState.ASK, loop.start("Switch the alarm on", "run").state)
        val result = loop.resume("No, what time is it?")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals("It is noon.", result.summary)
    }

    @Test fun aTypedAnswerContinuesTheRunAndShowsItsResultOnce() {
        val room = Room(*fiveSteps(Act.Finish("The draft is ready.", ""))).open()
        room.session.typed(order)
        room.session.typed("Sam Park")
        assertEquals(1, room.runs.size)
        assertEquals(1, room.shown.count { it is LiveEvent.Result && it.localReply })
        assertEquals(1, room.shown.count { it is LiveEvent.Said && it.question })
    }
}
