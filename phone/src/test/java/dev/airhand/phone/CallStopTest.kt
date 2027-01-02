package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** A spoken Stop in a call. The Live adapter and the session are real; the service, clock and phone are not. */
class CallStopTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private class Room : SessionHost, VoiceAudio, LiveVoiceTransport {
        val begun = mutableListOf<String>()
        val sent = mutableListOf<Map<*, *>>()
        val shown = mutableListOf<LiveEvent>()
        var stops = 0
        var played = 0
        private var time = 10_000L
        private val delayed = mutableListOf<Pair<Long, () -> Unit>>()
        private lateinit var packet: (String) -> Unit
        private var offset = 1_000
        private var ids = 0
        val readback = ReadbackWindow()
        var headStart: HeadStart? = null
        fun clock() = time
        fun later(ms: Long, action: () -> Unit) { delayed += time + ms to action }
        private val recorder = SessionRecorder(File("."), object : RecordSeal {
            override fun seal(plain: ByteArray) = error("No recording")
            override fun open(sealed: ByteArray) = error("No recording")
        }, { false }, "test", background = {})
        val agent = LiveVoiceAgent(this, this, later = { delay, job -> delayed += time + delay to job }, clockMs = { time }, trace = {})
        val session = VoiceSession(agent, this, recorder, "fake", { true }, { true }, {}, {}, tone = {}, pace = null,
            uptime = { time }, readback = readback, handedOver = { headStart?.request(); handedOver += begun.size }, stopEarly = { headStart?.stop() })
        /** How many requests had begun each time the ears were told of one. */
        val handedOver = mutableListOf<Int>()

        override val approval = LiveApproval()
        override val pendingAnswer = false
        override fun begin(words: String): Boolean { begun += words; return true }
        override fun answer(words: String) = false
        override fun stopTask() { stops++ }
        override fun advance(turn: Long, run: String) = Unit
        override fun show(event: LiveEvent) { shown += event }
        var over = false
        override fun ended() { over = true }
        override fun execute(turn: Long, decision: Decision, ownerWords: List<String>, callback: (Done) -> Unit) = error("no quick step")
        override fun look(callback: (ScreenView?) -> Unit) = error("no quick look")

        override val rateHz get() = 24_000
        private lateinit var mic: (ShortArray) -> Unit
        override fun startMic(samples: (ShortArray) -> Unit) { mic = samples }
        /** The microphone hears someone. */
        fun sound() { mic(ShortArray(rateHz / 5) { if (it % 2 == 0) 4_000 else -4_000 }); pass(0) }
        override fun stopMic() = Unit
        override fun play(samples: ShortArray) { played++ }
        override fun flushPlayback() = Unit
        override fun close() = Unit
        override fun finish() = Unit
        override fun connect(first: String, receive: (String) -> Unit, failed: (String) -> Unit) { packet = receive }
        override fun send(text: String) { sent += checkNotNull(EngineJson.read(text)) }

        fun open() = apply {
            session.start()
            packet("""{"type":"session.started","session":{"model":"gpt-live-1.2"}}""")
            pass(0)
            sent.clear()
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
        fun handoffThrough(end: Int, pause: Int) {
            packet("""{"type":"session.delegation.created","offset_ms":$end,"delegation":{"id":"d${++ids}","target":"client"}}""")
            offset += pause
        }
        fun say(words: String) {
            caption(words)
            packet("""{"type":"session.delegation.created","offset_ms":$offset,"delegation":{"id":"d${++ids}","target":"client"}}""")
            offset += 4_000
            pass(2_000)
        }
        fun voice() {
            packet("""{"type":"session.output_audio.delta","delta":"$speech"}""")
            pass(0)
        }
        private val speech = java.util.Base64.getEncoder().encodeToString(ByteArray(9_600) { 40 })
        /** What Live was asked to say aloud. */
        val spoken get() = sent.filter { it["type"] == "session.commentary.append" }.map { it["content"].toString() }
    }

    @org.junit.Ignore("known: the session accepts typed work without a Live task, so a spoken Stop misses it. In-call typing UI unconfirmed")
    @Test fun spokenStopCancelsWorkTypedInTheCall() {
        val room = Room().open()
        room.session.typed("Find the library hours")
        assertEquals(1, room.begun.size)
        assertTrue(room.session.busy)
        room.caption("Stop")
        val stopped = room.stops
        val busy = room.session.busy
        room.session.stop()
        assertEquals(1, stopped)
        assertFalse(busy)
    }

    @Test fun secondReviewFirstRecognitionOfOldAudioComesAfterStop() {
        val room = Room().open()
        val opened = mutableListOf<String>()
        val start = HeadStart(object : HeadStart.Stage {
            override fun free() = room.session.ownersFloor && room.stops == 0
            override fun ask(words: String, answered: (String?) -> Unit): AutoCloseable {
                room.later(250) { answered("Fir") }
                return AutoCloseable {}
            }
            override fun open(app: String, words: String, current: () -> Boolean, done: (Boolean) -> Unit) {
                if (current() && free()) opened += app
                done(opened.isNotEmpty())
            }
            override fun handedOver(mine: Boolean) = Unit
        }, room::clock, room::later, {})
        room.headStart = start
        // The recognizer is still processing a segment when Live catches Stop.
        room.later(100) { start.heard("Open Fir", true) }
        room.caption("Stop")
        room.pass(800)
        room.session.stop()
        assertEquals(emptyList<String>(), opened)
    }

    @Test fun reviewStopWhileOnlyTheEarlyQuestionIsPending() {
        val room = Room().open()
        val opened = mutableListOf<String>()
        val asked = mutableListOf<String>()
        val stage = object : HeadStart.Stage {
            override fun free() = room.session.ownersFloor && room.stops == 0
            override fun ask(words: String, answered: (String?) -> Unit): AutoCloseable {
                asked += words
                var active = true
                room.later(700) { if (active) answered("Fir") }
                return AutoCloseable { active = false }
            }
            override fun open(app: String, words: String, current: () -> Boolean, done: (Boolean) -> Unit) {
                if (current() && free()) opened += app
                done(opened.isNotEmpty())
            }
            override fun handedOver(mine: Boolean) = Unit
        }
        val start = HeadStart(stage, room::clock, room::later, {})
        room.headStart = start
        start.heard("Open Fir", true)
        room.pass(300)
        assertEquals(listOf("Open Fir"), asked)
        room.caption("Stop")
        room.pass(800)
        room.session.stop()
        assertEquals(emptyList<String>(), opened)
    }

    /** Also without a task, and at once: whoever unlocks again right away finds nothing opened. */
    @Test fun aStopAndALockEndTheEarlyQuestion() {
        for (end in listOf<(Room) -> Unit>({ it.caption("Stop") }, { it.session.screenGone(null) })) {
            val room = Room().open()
            var closed = 0
            val opened = mutableListOf<String>()
            val start = HeadStart(object : HeadStart.Stage {
                override fun free() = true
                override fun ask(words: String, answered: (String?) -> Unit): AutoCloseable {
                    room.later(700) { answered("Fir") }
                    return AutoCloseable { closed++ }
                }
                override fun open(app: String, words: String, current: () -> Boolean, done: (Boolean) -> Unit) { if (current()) opened += app; done(current()) }
                override fun handedOver(mine: Boolean) = Unit
            }, room::clock, room::later, {})
            room.headStart = start
            start.heard("Open Fir", true)
            room.pass(300)
            end(room)
            assertEquals(1, closed)
            room.pass(1_000)
            assertEquals(emptyList<String>(), opened)
        }
    }

    @Test fun secondLookStopBehindAHandoffStillStopsTheNewRequest() {
        val room = Room().open()
        val first = "Send the draft to Morgan"
        room.say(first)
        repeat(24) { room.sound() }
        val gate = SpokenFinal(room.readback, room::clock, room::pass, { true },
            audible = { _, _, valid ->
                // The microphone is at 4800. The next request is at 5400–5800 and Stop at 6100–6500.
                for (ms in 200L..3_000L step 200) room.later(ms) { room.sound() }
                room.later(1_400) { room.caption("Find the library hours") }
                room.later(1_850) { room.handoffThrough(6_600, pause = 300) }
                room.later(2_300) { room.caption("Stop") }
                valid()
            })
        val result = gate.run("Sending a message to Morgan.", { true }, AgentGate.Kind.SEND) {
            Done.Changed(ScreenView("example.chat", "Chat", emptyList()))
        }
        val held = (result as? Done.Refused)?.interruptedFinal
        assertTrue("result=$result", held != null || result is Done.Changed)
        // Run the posted handoff, if any. Only deliver the first result if that request still owns the session.
        room.pass(0)
        if (room.begun.size == 1) room.session.result(if (held != null)
            AgentResult(AgentState.STOPPED, "Stopped.", 1, "r", FeedbackKind.STOPPED, 1, interruptedFinal = held)
            else AgentResult(AgentState.FINISH, "Sent.", 1, "r", FeedbackKind.SENT, 1))
        room.pass(4_000)
        val busy = room.session.busy
        val stops = room.stops
        room.session.stop()
        assertFalse("held=$held begun=${room.begun} stops=$stops busy=$busy", busy && room.begun.size > 1)
    }

    @Test fun reviewALocalWarningEchoWithOneMisheardWordCannotBecomeARequest() {
        for (echo in listOf("Bye. Check the calendar.", "Goodbye. Check the calendar.")) {
            val room = Room().open()
            val request = "Send the draft to Morgan"
            room.say(request)
            assertEquals(listOf(request), room.begun)
            repeat(14) { room.sound() }
            val gate = SpokenFinal(room.readback, room::clock, room::pass, { true }, feedback = true,
                audible = { _, ticket, valid ->
                    if (!ticket.feedback) {
                        ticket.playing = true
                        repeat(16) { room.sound() }
                        // Room's second input is at 5400–5800, inside the local warning.
                        assertTrue(room.readback.overlapsPlayback(5_400, 5_800))
                        room.say(echo)
                    }
                    valid()
                })
            val result = gate.run(SpokenFinal.sendWords("Morgan", "Bye. Check the calendar."), { true }, AgentGate.Kind.SEND) {
                Done.Changed(ScreenView("example.chat", "Chat", emptyList()))
            }
            val held = (result as? Done.Refused)?.interruptedFinal
            if (held != null) room.session.result(AgentResult(AgentState.STOPPED, "Stopped.", 1, "r", FeedbackKind.STOPPED, 1,
                interruptedFinal = held))
            room.pass(2_000)
            room.session.stop()
            assertEquals(echo, listOf(request), room.begun)
        }
    }

    @Test fun aSpokenStopAfterTheActionWentOutIsAnsweredAloud() {
        val room = Room().open()
        room.say("Text Ari that I am running late")
        assertEquals(1, room.begun.size)
        room.readback.dispatchedFinal = AgentGate.Kind.SEND to true
        room.caption("Stop")
        room.pass(3_000)
        assertEquals(1, room.stops)
        assertTrue(room.sent.toString(), room.spoken.any { "Too late to stop: the message was already sent." in it })
        // The gate is open for it.
        room.voice()
        assertEquals(1, room.played)
        room.session.stop()
    }

    /** The recognizer that listens along is let go before anything of the request can need it, and it only listens while nothing else goes on. */
    @Test fun theEarsAreToldBeforeTheRequestBegins() {
        val room = Room()
        assertFalse("not connected", room.session.ownersFloor)
        room.open()
        assertTrue(room.session.ownersFloor)
        room.session.mute(true)
        assertFalse(room.session.ownersFloor)
        room.session.mute(false)
        room.say("Text Ari that I am running late")
        assertEquals(listOf(0), room.handedOver)
        assertEquals(1, room.begun.size)
        assertFalse("a request runs", room.session.ownersFloor)
        room.caption("Stop")
        room.pass(3_000)
        assertTrue(room.session.ownersFloor)
        val ticket = checkNotNull(room.readback.begin())
        assertFalse("a warning is open", room.session.ownersFloor)
        room.readback.end(ticket)
        room.session.stop()
        assertFalse(room.session.ownersFloor)
    }

    /** What Live gets is the very sound of the microphone, whether somebody listens along or not. */
    @Test fun theCopyOfTheSoundChangesNothing() {
        val sounds = listOf(false, true).map { along ->
            val room = Room().open()
            val heard = mutableListOf<ShortArray>()
            if (along) room.readback.along = { samples, rate -> assertEquals(24_000, rate); heard += samples }
            room.sound()
            assertEquals(if (along) 1 else 0, heard.size)
            room.sent.map { it["audio"] ?: it["type"] }.also { assertTrue(it.isNotEmpty()); room.session.stop() }
        }
        assertEquals(sounds[0], sounds[1])
    }

    @Test fun aStopLongAfterTheActionStopsTheRestAndSaysBoth() {
        val room = Room().open()
        room.say("Text Ari that I am running late, then find a kettle")
        room.readback.dispatchedFinal = AgentGate.Kind.SEND to true
        room.session.step(TaskStep.Doing("Looking for kettles"))
        room.pass(40_000)
        room.caption("Stop")
        room.pass(3_000)
        assertTrue(room.spoken.toString(), room.spoken.any { it == "Stopped. The message was already sent." })
        assertTrue(room.spoken.none { "Too late" in it })
        room.session.stop()
    }

    // Live hears the word before the phone has proof, so the task is over by the time the proof comes.
    @Test fun theProofThatNothingWentOutIsHeardAfterASpokenStop() {
        val room = Room().open()
        room.say("Text Ari that I am running late")
        val ticket = checkNotNull(room.readback.begin()).also { it.modelVoice = true }
        room.caption("Stop")
        assertTrue(ticket.voiceStopped)
        room.readback.end(ticket)
        room.sent.clear()
        room.agent.confirmStopped(AgentGate.Kind.SEND)
        room.agent.confirmStopped(AgentGate.Kind.SEND)
        assertEquals("once", listOf("Message not sent. The message was not sent."), room.spoken)
        room.voice()
        assertEquals(1, room.played)
        room.session.stop()
    }

    @Test fun aSpokenStopBeforeAnythingWentOutClaimsNothing() {
        val room = Room().open()
        room.say("Text Ari that I am running late")
        room.caption("Stop")
        room.pass(3_000)
        assertEquals(1, room.stops)
        assertTrue(room.spoken.toString(), room.spoken.isEmpty())
        assertTrue(room.sent.any { it["content"].toString().startsWith("Stop requested") })
        room.session.stop()
    }

    // After a reset, wait for speech to end and respect a goodbye before starting another call.
    @Test fun theOwnersTurnLastsFromTheirFirstSoundUntilTheirWordsAreSettled() {
        val room = Room().open()
        assertFalse(room.session.ownersTurn)
        room.sound()
        room.pass(700)
        assertTrue("the caption trails the sound", room.session.ownersTurn)
        room.caption("Bye")
        while (!room.over) {
            assertTrue("a goodbye that has not ended the call yet", room.session.ownersTurn)
            room.pass(50)
        }
        assertFalse(room.session.ownersTurn)
        val quiet = Room().open()
        quiet.caption("Well")
        quiet.pass(5_000)
        assertFalse("words that led nowhere", quiet.session.ownersTurn)
        quiet.session.stop()
    }

    @Test fun aMutedCallSaysSoSoThatTheOneAfterItIsMutedToo() {
        val room = Room().open()
        assertFalse(room.session.muted)
        room.session.mute(true)
        assertTrue(room.session.muted)
        room.session.stop()
        val service = AppSource.text("PhoneService")
        val restart = service.substringAfter("private fun restartConversation(").substringBefore("\n    }")
        assertTrue(restart.indexOf("reopenMuted = ") in 0 until restart.indexOf("open.stop()"))
        val reopen = service.substringAfter("private fun reopen()").substringBefore("\n    }")
        assertTrue(reopen.indexOf("startSession()") in 0 until reopen.indexOf("session?.mute(true)"))
    }

    /** The media key does not silence the player, and meanwhile the picture is refused: the planner gets the request with a look of its own. */
    @Test fun thirdReviewARefusalDuringMediaSettleStillWithholdsThePage() {
        val room = Room().open()
        val words = "Hold the film please"
        room.say(words)
        val marker = "Blueberry orchard"
        val raw = ScreenView("fixture.reader", "Lab Reader", listOf(ScreenItem(1, "heading", marker)), window = "fixture.reader#7")
        val record = Recording("test", 1, emptyMap(), "test", elapsed = room::clock)
        val now = PhoneNow(SessionThread(), { false }, room.session::known)
        val acts = mutableListOf<Act>()
        var asked: ScreenView? = null
        val phone = object : Hands, Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override val soundPlays = true
            override fun apps() = listOf("Lab Reader")
            override fun observe() = raw.copy(items = listOf(ScreenItem(1, "heading", "Open meadow")), unshown = true, imageBlock = PictureBlock.REFUSED)
            override fun observe(begins: (ReadPage) -> Boolean): ScreenView? {
                val first = ReadPage(raw.copy(frame = FrameStamp(1, IntArray(0))))
                val until = System.nanoTime() + 500_000_000
                while (System.nanoTime() < until) { if (begins(first)) return null; Thread.sleep(2) }
                return observe()
            }
            override fun quickLook() = observe()
            override fun move(move: ReadPage.Move, page: ReadPage): Moved { acts += move.step.act; return page.came(move, Done.Unchanged(raw, "Sent pause. " + LocalMoves.PLAYS)) }
            override fun perform(act: Act, view: ScreenView): Done = error("Nothing else is done")
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
                asked = view
                return Decision(Act.Ask("Which player?"), "Checking")
            }
        }
        val permit = AccessWindow.agent({ 1L }) { true }
        val quick = QuickChoice(emptyList(), { emptyList() }, true, { phone.apps() }) { _, _ -> quickReply("pause") }
        AgentLoop(RecordingBrain(phone, record), phone, permit, work = now,
            quick = quick.begin(words, listOf(words), { "Lab Reader" }, LastMove(), permit.child())).start(words, "test")
        room.pass(3500)
        val sent = room.sent.toString()
        room.session.stop()
        assertEquals(listOf<Act>(Act.Control(SystemControl.MEDIA, "pause")), acts)
        assertTrue(asked.toString(), asked?.unshown == true && marker !in asked.toString())
        assertFalse(sent, marker in sent)
        assertFalse(marker in record.json().toString())
    }

    @Test fun secondReviewRefusalOfThisWindowMustWithholdItsTextFromLive() {
        val room = Room().open()
        room.say("Go back")
        val proof = WindowProof().apply { given(7) }
        val page = ScreenView("fixture.reader", "Lab Reader", listOf(ScreenItem(1, "heading", "Amber meadow")),
            window = "fixture.reader#7")
        val log = object : WorkLog {
            override fun noted(facts: String) = Unit
            override fun seen(view: ScreenView) = Unit
            override fun gathering(app: String) = false
            override fun failed(way: String) = Unit
        }
        val now = PhoneNow(log, { false }, room.session::known)
        var began = 0
        val phone = object : Hands, Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun apps() = listOf("Lab Reader")
            override fun observe() = page.copy(unshown = true, imageBlock = PictureBlock.REFUSED)
            override fun observe(begins: (ReadPage) -> Boolean): ScreenView? {
                // Same window, new protected page. PhoneHands.finish snapshots the last answer before await.
                val first = ReadPage(if (proof.open(listOf(7))) page.copy(frame = FrameStamp(1, IntArray(0))) else page)
                val layout = TaskFrames.Layout(100, 100, listOf(7 to listOf(0, 0, 100, 100)))
                val release = java.util.concurrent.CountDownLatch(1)
                val denied = java.util.concurrent.CountDownLatch(1)
                val frames = TaskFrames(false, { true }, clock = { System.nanoTime() / 1_000_000 }) {
                    check(release.await(3, java.util.concurrent.TimeUnit.SECONDS))
                    proof.refused(7)
                    denied.countDown()
                    null
                }
                var won = false
                try {
                    frames.await(layout, 0, System.nanoTime() / 1_000_000 + 1500) {
                        won = begins(first)
                        release.countDown()
                        won
                    }
                    // Android refuses the picture before work.seen can notify the voice.
                    check(denied.await(3, java.util.concurrent.TimeUnit.SECONDS))
                    return if (won) null else observe()
                } finally { release.countDown(); frames.clear() }
            }
            override fun move(move: ReadPage.Move, page: ReadPage) = page.came(move, perform(move.step.act, observe())).also { began++ }
            override fun perform(act: Act, view: ScreenView) = Done.Changed(observe())
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String) = Decision(Act.Ask("Which page?"), "Checking")
        }
        AgentLoop(phone, phone, AccessWindow.agent({ 1L }) { true }, work = now).start("Go back", "test")
        assertEquals("The move began on the text", 1, began)
        room.pass(3500)
        val sent = room.sent.filter { it["type"] == "session.thinking.append" }
        room.session.stop()
        assertTrue(sent.toString(), sent.none { "Amber meadow" in it["content"].toString() })
    }

    @Test fun aLateStopNamesNoMessageWhereNoneWasSent() {
        for (kind in AgentGate.Kind.entries - AgentGate.Kind.SEND) for (done in listOf(true, false)) {
            val line = SpokenFinal.tooLate(kind, done)
            assertTrue(line, line.startsWith("Too late to stop: "))
            assertFalse("$kind: $line", "message" in line)
        }
    }
}
