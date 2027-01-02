package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Only transport, Android UI, time, engine answers and physical gestures are simulated.
 * The adapters, session, action loop, executor, announcement and duplicate record are real. */
class SpokenResumeTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private val original = "Text Sarah Lee 'Hello'"
    private val call = "Call Oak Pharmacy"
    private fun chat(name: String = "Sarah Lee", body: String = "Hello") =
        ScreenView("example.chat", "Chat", listOf(
            ScreenItem(1, "button", "Send", tappable = true, area = listOf(810, 750, 985, 870)),
            ScreenItem(2, "heading", name, area = listOf(20, 30, 930, 100)),
            ScreenItem(3, "field", body, "Message", editable = true, area = listOf(20, 750, 800, 870))),
            window = "chat-1")
    private fun dial(number: String = "202-555-0138") = ScreenView("example.dialer", "Phone", listOf(
        ScreenItem(1, "button", "Call", tappable = true),
        ScreenItem(2, "heading", "Oak Pharmacy", id = "contact_name"),
        ScreenItem(3, "text", number)), window = "phone-1")

    private inner class Room(var view: ScreenView = chat()) :
        SessionHost, Hands, VoiceAudio, LiveVoiceTransport {
        val window = ReadbackWindow()
        val actions = SessionActions()
        var clock = 10_000L
        var micMs = 0
        var recognizedStops = 1
        var uncertain = false
        var clicks = 0
        var plans = 0
        var stops = 0
        var prepare = { true }
        var onWait: (Long) -> Unit = {}
        var atAudio = {}
        var feedbackRange = 0 to 0
        val feedbackLines = mutableListOf<String>()
        var cancelOnDelivery = false
        var wrongRun = false
        var separateRecord = false
        /** What the planner chooses; otherwise a tap on the first control. */
        var chosen: Decision? = null
        val acts = mutableListOf<Act>()
        var staleBinding = false
        val spoken = mutableListOf<String>()
        val starts = mutableListOf<String>()
        val preparations = mutableListOf<Long>()
        val results = mutableListOf<AgentResult>()
        private val delayed = mutableListOf<Pair<Long, () -> Unit>>()
        private lateinit var packet: (String) -> Unit
        private lateinit var mic: (ShortArray) -> Unit
        private var run = ""
        private var turn = 0
        private var time = 0L
        private val agent = LiveVoiceAgent(this, this, later = { delay, job -> delayed += time + delay to job }, clockMs = { time })
        private val recorder = SessionRecorder(File("."), object : RecordSeal {
            override fun seal(plain: ByteArray) = error("no recording")
            override fun open(sealed: ByteArray) = error("no recording")
        }, { false }, "test", background = {})
        var visible = true
        val session = VoiceSession(agent, this, recorder, "fake", { visible }, { true }, {}, {},
            readback = window, pace = null, uptime = { clock })
        override val approval = LiveApproval()
        override val rateHz get() = 24_000
        override val spokenFinal = SpokenFinal(window, { clock }, { ms ->
            clock += ms
            onWait(clock - drained)
        }, { ticket -> if (!ticket.feedback) preparations += clock; prepare() }, { words, ticket, valid ->
            ticket.playing = true
            if (ticket.feedback) {
                feedbackLines += words
                val start = micMs
                repeat(15) { frame(false) }
                feedbackRange = start to micMs
                clock += 300
                return@SpokenFinal valid()
            }
            spoken += words
            frame(false)
            if (recognizedStops > 0) {
                recognizedStops--
                frame(true)
                window.recognized(ticket, "recognizer")
                assertFalse(valid())
            }
            atAudio()
            clock += 810
            drained = clock
            true // a late successful callback must never undo a veto
        }, feedback = true)
        var drained = 0L
        override fun connect(first: String, receive: (String) -> Unit, failed: (String) -> Unit) { packet = receive }
        override fun send(text: String) = Unit
        override fun finish() = Unit
        override fun startMic(samples: (ShortArray) -> Unit) { mic = samples }
        override fun stopMic() = Unit
        var played = 0
        override fun play(samples: ShortArray) { played += samples.size }
        override fun flushPlayback() = Unit
        override fun close() = Unit
        fun start() {
            session.start()
            live("""{"type":"session.started","session":{"model":"gpt-live-1.2"}}""")
        }
        val typedResults = mutableListOf<LiveEvent.Result>()
        override fun show(event: LiveEvent) {
            if (event is LiveEvent.Result && event.localReply && !VoiceCaptions.hidden(event)) typedResults += event
        }
        override fun advance(turn: Long, run: String) { this.run = run }
        override fun answer(words: String) = false
        override fun stopTask() { stops++ }
        var ended = 0
        override fun ended() { ended++ }
        override fun execute(turn: Long, decision: Decision, ownerWords: List<String>, callback: (Done) -> Unit) =
            error("unexpected quick action")
        override fun look(callback: (ScreenView?) -> Unit) = error("unexpected look")
        override fun apps() = listOf(view.appName)
        override fun observe() = view
        override fun quickLook() = view
        override fun perform(act: Act, view: ScreenView): Done {
            assertEquals(1500L, clock - drained)
            assertTrue(window.active)
            clicks++
            acts += act
            return if (uncertain) Done.Refused("unknown dispatch") else Done.Changed(view)
        }
        override fun begin(words: String) = executeTask(words, null)
        override fun beginSpoken(retry: SpokenResume.Retry) = executeTask(retry.owner, retry)
        private fun executeTask(words: String, retry: SpokenResume.Retry?): Boolean {
            starts += words
            val brain = object : Brain {
                override val info = EngineInfo(Part.BRAIN, "fake", "Fake", Runs.PHONE)
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                                  permit: AccessWindow, run: String): Decision {
                    plans++
                    check(retry == null)
                    if (goal == "Open Calendar" || history.isNotEmpty()) return Decision(Act.GiveUp("Stopped"), "Stopped")
                    return chosen ?: Decision(Act.Tap(1), "Sending", Effect.COMMIT, kind = if (view.items.any { it.text == "Call" }) AgentGate.Kind.CALL else AgentGate.Kind.SEND)
                }
            }
            val loop = AgentLoop(brain, this, AccessWindow.agent({ clock }) { visible }, approval = approval, actions = actions)
            val id = if (separateRecord) "private-" + run else run
            if (separateRecord) {
                session.privateRun(if (staleBinding) "older" else run, id)
            }
            val raw = loop.start(AgentLoop.Request(words), id, retry)
            if (cancelOnDelivery) loop.stopForRepeat()
            val result = loop.forDelivery(if (wrongRun) raw.copy(run = "different") else raw)
            results += result
            session.interrupted(result, loop.interrupted)
            session.result(result)
            return true
        }

        fun frame(strong: Boolean) {
            mic(ShortArray(480) { if (strong) 540 else 0 })
            micMs += 20
        }
        fun utterance(): Pair<Int, Int> {
            repeat(20) { frame(false) }
            val start = micMs
            repeat(12) { frame(true) }
            repeat(3) { frame(false) }
            return start to micMs
        }
        fun live(text: String) { packet(text); advanceTime(0) }
        fun advanceTime(delta: Long) {
            val end = time + delta
            while (true) {
                val next = delayed.minByOrNull { it.first }?.takeIf { it.first <= end } ?: break
                time = next.first
                delayed.remove(next)
                next.second()
            }
            time = end
        }
        fun caption(words: String, times: Pair<Int, Int> = utterance(), side: String = "input") {
            live("""{"type":"session.""" + side + """_transcript.delta","start_ms":""" + times.first +
                ""","end_ms":""" + times.second + ""","delta":""" + ScreenJson.quote(words) + "}")
        }
        fun delegate() {
            live("""{"type":"session.delegation.created","offset_ms":""" + micMs +
                ""","delegation":{"id":"d""" + ++turn + """","target":"client"}}""")
        }
        fun say(words: String, delegated: Boolean = true) {
            caption(words)
            if (delegated) delegate()
            advanceTime(1201)
        }
        fun cancelled() {
            assertEquals(results.toString(), AgentState.STOPPED, results.last().state)
            assertNotNull(results.last().interruptedFinal)
            assertEquals(0, clicks)
            assertFalse(window.active)
        }
    }


    @Test fun aGoodbyeAtTheStopDeadlineLetsTheActionGoOut() {
        for ((goal, screen) in listOf(original to chat(), call to dial())) with(Room(view = screen)) {
            recognizedStops = 0
            start()
            onWait = {
                if (it == 1500L) {
                    onWait = {}
                    caption("That's all, please hang up")
                    live("""{"type":"session.output_audio.delta","delta":"AAM="}""")
                    caption("Bye for now.", micMs to micMs + 300, "output")
                    assertEquals(0, played)
                    advanceTime(2000)
                }
            }
            say(goal)
            assertEquals(1, clicks)
            assertEquals(0, recognizedStops)
            advanceTime(15_000)
            // The planner of this room gives up after the action, and a failure takes a goodbye back.
            assertEquals(0, ended)
            assertEquals(listOf(goal), starts)
            assertEquals(1, clicks)
        }
    }

    /** A chat whose buttons have no name, only a resource name. */
    private fun icons(vararg ids: String, first: Int = 1) = chat().let { page -> page.copy(items = page.items.drop(1) + ids.mapIndexed { i, id ->
        ScreenItem(first + 10 * i, "button", tappable = true, id = id, area = listOf(810 - 100 * i, 750, 900 - 100 * i, 870)) }) }

    @Test fun continueTakesTheSameNamelessButtonAndNoOther() {
        for ((later, tapped) in listOf(icons("send", "voice", first = 7) to listOf<Act>(Act.Tap(7)), icons("delete") to emptyList(),
            icons("") to emptyList(), icons("send", "send") to emptyList())) with(Room(icons("send", "voice"))) {
            start()
            say(original)
            cancelled()
            view = later
            session.typed("Continue")
            assertEquals(later.items.joinToString { it.id }, tapped, acts)
            session.stop()
        }
    }

    /** The row tells two buttons of one name apart, also when nothing else on the page does. */
    @Test fun continueStaysInItsRow() {
        fun rows(vararg names: String) = chat().let { page -> page.copy(items = page.items.drop(1) + names.flatMapIndexed { i, name -> listOf(
            ScreenItem(10 + 2 * i, "row", name, tappable = true, area = listOf(0, 200 + 100 * i, 1000, 290 + 100 * i)),
            ScreenItem(11 + 2 * i, "button", "Send", tappable = true, area = listOf(800, 210 + 100 * i, 900, 280 + 100 * i), within = 10 + 2 * i)) }) }
        for ((later, tapped) in listOf(rows("Birch", "Cedar") to listOf<Act>(Act.Tap(13)), rows("Birch") to emptyList())) with(Room(rows("Cedar", "Birch"))) {
            chosen = Decision(Act.Tap(11), "Sending", Effect.COMMIT, kind = AgentGate.Kind.SEND)
            start()
            say(original)
            cancelled()
            view = later
            session.typed("Continue")
            assertEquals(tapped, acts)
            session.stop()
        }
    }

    /** What is no single tap would be done as one. It is stopped and answered like any other. */
    @Test fun onlyASingleTapIsContinued() {
        val keys = dial().let { it.copy(items = it.items + ScreenItem(4, "button", "2", tappable = true, area = listOf(400, 300, 600, 400))) }
        for (act in listOf(Act.LongPress(4), Act.Tap(4, double = true), Act.TapAt(500, 350))) with(Room(keys)) {
            chosen = Decision(act, "Calling", Effect.COMMIT, kind = AgentGate.Kind.CALL)
            start()
            say(call)
            cancelled()
            assertEquals(listOf("Stopped. I didn’t place the call."), feedbackLines)
            session.typed("Continue")
            assertEquals("$act", emptyList<Act>(), acts)
            assertEquals("$act", SpokenResume.STOPPED, typedResults.single().text)
            session.stop()
        }
    }

    @Test fun aStopDuringTheWarningOfAFinalSwipeOrDragIsAStop() {
        val page = dial().copy(items = listOf(ScreenItem(1, "row", "Oak Pharmacy", tappable = true, area = listOf(0, 300, 1000, 400))))
        for (act in listOf(Act.Swipe(DropSpot(200, 350), DropSpot(800, 350)), Act.DragDrop(1, spot = DropSpot(500, 800)))) with(Room(page)) {
            chosen = Decision(act, "Calling Oak Pharmacy", Effect.COMMIT, kind = AgentGate.Kind.CALL)
            start()
            say(call)
            cancelled()
            assertEquals(AgentGate.Kind.CALL, results.last().interruptedFinal?.kind)
            assertEquals("Stopped. I didn’t place the call.", results.last().summary)
            assertEquals(listOf(results.last().summary), feedbackLines)
            session.typed("Continue")
            assertEquals("$act", 0, clicks)
            session.stop()
        }
    }

    @Test fun privateRecordIdentityBindsOnlyToTheCurrentTurn() {
        for (stale in listOf(false, true)) with(Room()) {
            separateRecord = true
            staleBinding = stale
            start()
            say(original)
            cancelled()
            session.typed("Continue")
            assertEquals(if (stale) 0 else 1, clicks)
            assertEquals(if (stale) 1 else 2, starts.size)
            session.stop()
        }
    }

    @Test fun possibleCorrectionDuringLocalSpeechInvalidatesTheOldIntentWithoutStartingAnother() = with(Room()) {
        start()
        say(original)
        cancelled()
        caption("Stop, call Oak Pharmacy", feedbackRange)
        delegate()
        advanceTime(1400)
        session.typed("Continue")
        assertEquals(listOf(original), starts)
        assertEquals(0, clicks)
        session.stop()
    }

    @Test fun staleDeliveryCannotMintAContinuation() {
        for (cancel in listOf(false, true)) with(Room()) {
            start()
            cancelOnDelivery = cancel
            wrongRun = !cancel
            say(original)
            session.typed("Continue")
            assertEquals(listOf(original), starts)
            assertEquals(0, clicks)
            session.stop()
        }
    }

    @Test fun delayedCaptionCannotContinueAReplacementAfterASecondRecognizedStop() = with(Room()) {
        start()
        val old = utterance()
        caption(original, old)
        delegate()
        advanceTime(1201)
        cancelled()
        assertTrue(results.last().interruptedFinal!!.acknowledged)
        val oldFeedback = feedbackRange
        view = dial()
        recognizedStops = 1
        atAudio = { caption("Continue", old) }
        say(call)
        cancelled()
        assertEquals(2, feedbackLines.size)
        assertEquals(AgentGate.Kind.CALL, results.last().interruptedFinal!!.kind)
        assertTrue(results.last().interruptedFinal!!.acknowledged)
        atAudio = {}
        caption("Continue", oldFeedback)
        caption("Continue", feedbackRange)
        delegate()
        advanceTime(1500)
        assertEquals(0, clicks)
        assertEquals(listOf(original, call), starts)
        say("Continue")
        assertEquals(listOf(original, call, call), starts)
        assertEquals(1, clicks)
        assertEquals(2, plans)
        view = chat()
        session.typed("Continue")
        assertEquals(1, clicks)
        session.stop()
    }

    @Test fun acknowledgmentEchoDoesNotEraseOrAuthorizeTheFreshRequest() = with(Room()) {
        start()
        say(original)
        cancelled()
        caption(feedbackLines.single(), feedbackRange)
        advanceTime(1201)
        assertEquals(1, starts.size)
        say("Continue", delegated = false)
        assertEquals(listOf(original, original), starts)
        assertEquals(1, clicks)
        session.stop()
    }

    @Test fun thirdReviewBlankInsideContinueWaitButBeyondAudioGapPrecedesQuestionMark() = with(Room()) {
        start()
        say(original)
        cancelled()
        val span = utterance()
        // Caption delivery trails the microphone by 700 ms. The blank arrives
        // inside the wait, but has an audio offset 1300 ms past the word.
        repeat(35) { frame(false) }
        caption("Continue", span)
        repeat(50) { frame(false) }
        advanceTime(1000)
        caption(" ", span.second + 1300 to span.second + 1400)
        var delivered = false
        fun finishQuestion() {
            delivered = true
            caption("?", span.second + 1400 to span.second + 1450)
        }
        atAudio = { finishQuestion() }
        advanceTime(1250 - 1000)
        if (!delivered) finishQuestion()
        advanceTime(1500)
        session.stop()
        assertEquals(0, clicks)
        assertEquals(listOf(original), starts)
    }

    @Test fun thirdReviewSeveralSpacesHoldContinueOpenThroughTheHandoff() {
        for (handed in listOf(false, true)) for (question in listOf(false, true)) with(Room()) {
            start()
            say(original)
            cancelled()
            val span = utterance()
            caption("Continue", span)
            if (handed) delegate()
            repeat(2) { i ->
                repeat(45) { frame(false) }
                advanceTime(900)
                caption(" ", span.second + i * 100 to span.second + (i + 1) * 100)
                assertEquals(0, clicks)
            }
            advanceTime(1199)
            assertEquals(0, clicks)
            if (question) caption("?", span.second + 200 to span.second + 250)
            advanceTime(1600)
            session.stop()
            assertEquals("handoff=$handed question=$question", if (question) 0 else 1, clicks)
        }
    }

    @org.junit.Ignore("known: a period behind a space is not read as the end of Continue")
    @Test fun thirdReviewAStatementWithASpaceBeforeThePeriodStillContinues() {
        for (blank in listOf(false, true)) with(Room()) {
            start()
            say(original)
            cancelled()
            val span = utterance()
            caption("Continue", span)
            repeat(25) { frame(false) }
            advanceTime(300)
            if (blank) caption(" ", span.second to span.second + 100)
            advanceTime(100)
            caption(".", span.second + 100 to span.second + 150)
            delegate()
            advanceTime(2000)
            session.stop()
            assertEquals("blank=$blank", 1, clicks)
        }
    }

    @Test fun secondReviewASpaceBeforeTheQuestionMarkCannotRestartAStoppedAction() = with(Room()) {
        start()
        say(original)
        cancelled()
        val span = utterance()
        caption("Continue", span)
        repeat(50) { frame(false) }
        advanceTime(1000)
        caption(" ", span.second to span.second + 100)
        // The final punctuation arrives just after the original caption gap.
        // Deliver it even if a retry has already begun, during the simulated warning.
        var delivered = false
        fun finishQuestion() {
            delivered = true
            caption("?", span.second + 100 to span.second + 150)
        }
        atAudio = { finishQuestion() }
        advanceTime(1250 - 1000)
        if (!delivered) finishQuestion()
        advanceTime(1500)
        session.stop()
        assertEquals(0, clicks)
        assertEquals(listOf(original), starts)
    }

    @Test fun liveRecognizedStopThenSettledContinueWithAndWithoutHandoff() {
        for (withHandoff in listOf(true, false)) for ((screen, words) in listOf(chat() to original, dial() to call)) with(Room(view = screen)) {
            start()
            say(words)
            cancelled()
            caption("Continue.")
            if (withHandoff) delegate()
            advanceTime(1199)
            assertEquals(1, starts.size)
            advanceTime(1)
            assertEquals(results.toString(), 1, clicks)
            assertEquals(listOf(words, words), starts)
            assertEquals(2, preparations.size)
            assertEquals(2, spoken.size)
            assertEquals(spoken.first(), spoken.last())
            assertEquals(1, plans)
            assertEquals(AgentState.FINISH, results.last().state)
            say("Continue")
            assertEquals(1, clicks)
            assertEquals(2, starts.size)
            session.stop()
        }
    }

    @Test fun ordinaryOverlappingWordsCannotInvalidateAResumedAnnouncement() = with(Room()) {
        start()
        say(original)
        cancelled()
        atAudio = {
            session.overlapping("ordinary conversation", true)
            session.heard("the bus stop is here", true)
        }
        session.typed("Continue")
        assertEquals(2, starts.size)
        assertEquals(2, spoken.size)
        assertEquals(1, clicks)
        session.stop()
    }

    @Test fun ambiguousFirstDispatchDoesNotCreateAnOffer() = with(Room()) {
        start()
        recognizedStops = 0
        uncertain = true
        say(original)
        assertEquals(AgentState.UNVERIFIED, results.single().state)
        say("Continue")
        session.typed("Continue")
        assertEquals(1, starts.size)
        assertEquals(1, clicks)
        assertEquals(1, preparations.size)
        session.stop()
    }

    @Test fun explicitStopBeforeDeliveryCannotBeResurrectedByLatePlaybackSuccess() = with(Room()) {
        start()
        atAudio = { session.cancelPhoneTask() }
        say(original)
        cancelled()
        session.typed("Continue")
        assertEquals(1, starts.size)
        assertEquals(0, clicks)
        session.stop()
    }

    @Test fun recognizedStopAtTheDeadlineStillPermitsOnlyAFreshAnnouncement() = with(Room()) {
        start()
        recognizedStops = 0
        onWait = { if (it == 1500L) window.voiceStop() }
        say(original)
        cancelled()
        onWait = {}
        session.typed("Continue")
        assertEquals(1, clicks)
        assertEquals(2, starts.size)
        assertEquals(2, spoken.size)
        session.stop()
    }

    @Test fun secondStopNeedsAnotherOwnerTurnAndGetsTheWholeWindow() = with(Room()) {
        recognizedStops = 2
        start()
        say(original)
        cancelled()
        say("Continue")
        cancelled()
        assertEquals(2, starts.size)
        advanceTime(3000)
        assertEquals(0, clicks)
        session.typed("Continue!")
        assertEquals(results.toString(), 1, clicks)
        assertEquals(3, starts.size)
        assertEquals(3, spoken.size)
        assertEquals(1, plans)
        session.stop()
    }

    @Test fun muteNeitherBlocksNorStopsAnAnnouncedAction() {
        for (moment in listOf("before", "while spoken", "in the Stop window", "off again")) with(Room()) {
            recognizedStops = 0
            start()
            when (moment) {
                "before" -> session.mute(true)
                "while spoken" -> atAudio = { session.mute(true) }
                "in the Stop window" -> onWait = { session.mute(true) }
                "off again" -> onWait = { session.mute(true); session.mute(false) }
            }
            say(original)
            assertEquals(moment, 1, clicks)
            assertEquals(moment, 1, spoken.size)
            session.stop()
        }
        // The floating icon still stops it.
        with(Room()) {
            recognizedStops = 0
            start()
            session.mute(true)
            onWait = { window.interrupt() }
            say(original)
            assertEquals(0, clicks)
            session.stop()
        }
    }

    @Test fun expiredExplicitCancellationSessionEndOrUnrelatedTaskCannotReplay() {
        for (mode in listOf("expiry", "stop", "typed", "mute", "end", "other", "version", "lock")) with(Room()) {
            start()
            say(original)
            cancelled()
            when (mode) {
                "expiry" -> clock += SpokenResume.LIMIT
                "stop" -> say("Stop")
                "typed" -> session.typed("Cancel")
                "mute" -> session.mute(true)
                "end" -> session.stop()
                "other" -> say("Open Calendar")
                "version" -> approval.input("Another request", false, false)
                "lock" -> visible = false
            }
            session.typed("Continue")
            assertEquals(mode, 0, clicks)
            if (mode == "expiry") assertEquals(SpokenResume.STOPPED, typedResults.single().text)
            assertEquals(mode, 1, preparations.size)
            assertEquals(mode, if (mode == "other") listOf(original, "Open Calendar") else listOf(original), starts)
            session.stop()
        }
    }


    @Test fun noContinuationFromFailedPlaybackOrAmbiguousClick() {
        for (mode in listOf("failed", "uncertain", "stop before playback", "control before playback", "last frame")) with(Room()) {
            start()
            say(original)
            cancelled()
            when (mode) {
                "failed" -> prepare = { false }
                "uncertain" -> uncertain = true
                "stop before playback" -> prepare = { session.cancelPhoneTask(); true }
                "control before playback" -> prepare = { window.interrupt(); true }
                "last frame" -> onWait = { if (it == 1500L) window.interrupt() }
            }
            session.typed("Continue")
            session.typed("Continue")
            assertEquals(mode, 2, preparations.size)
            assertEquals(mode, if (mode == "uncertain") 1 else 0, clicks)
            assertEquals(mode, 2, starts.size)
            if (mode == "uncertain") {
                assertEquals(AgentState.UNVERIFIED, results.last().state)
                assertTrue(actions.last() is SessionActions.Last.Unconfirmed)
            }
            session.stop()
        }
    }

    @Test fun typedContinueCannotBeatPendingCorrectionAndOnlyReplacementResumes() = with(Room()) {
        start()
        say(original)
        cancelled()
        caption(call)
        delegate()
        advanceTime(249)
        session.typed("Continue")
        assertEquals(SpokenResume.STOPPED, typedResults.single().text)
        assertEquals(listOf(original), starts)
        assertEquals(1, starts.size)
        view = dial()
        recognizedStops = 1
        advanceTime(1201)
        cancelled()
        assertEquals(listOf(original, call), starts)
        session.typed("Continue")
        session.typed("Continue")
        assertEquals(listOf(original, call, call), starts)
        assertEquals(1, clicks)
        session.stop()
    }

    @Test fun liveMixedStopAndCorrectionReplacesTheOriginal() = with(Room()) {
        start()
        say(original)
        cancelled()
        val replacement = "Stop, call Oak Pharmacy"
        view = dial()
        caption("Stop")
        caption(", call Oak Pharmacy")
        delegate()
        advanceTime(1300)
        assertEquals(listOf(original, replacement), starts)
        assertEquals("Calling Oak Pharmacy.", spoken.last())
        assertEquals(1, clicks)
        session.typed("Continue")
        assertEquals(2, starts.size)
        session.stop()
    }

    @Test fun noAuthorityFromFillerModelEchoEmptyDelegationStaleCaptionOrSilentMic() {
        for (mode in listOf("filler", "model", "background", "empty", "stale", "silent", "overlap", "late tool",
                "question", "quoted", "continuous", "hesitant")) with(Room()) {
            start()
            say(original)
            cancelled()
            when (mode) {
                "filler" -> say("Um")
                "quoted" -> say("\"continue\"")
                "question" -> say("Continue?")
                "hesitant" -> say("Uh, continue.")
                "continuous" -> {
                    repeat(40) { frame(true) }
                    caption("Continue", micMs - 500 to micMs)
                    delegate()
                }
                "model" -> caption("Continue.", side = "output")
                "background" -> repeat(32) { frame(true) }
                "empty" -> delegate()
                "stale" -> { utterance(); caption("Continue", 250 to 500); delegate() }
                "silent" -> { repeat(30) { frame(false) }; caption("Continue", micMs - 300 to micMs); delegate() }
                "overlap" -> {
                    session.state(VoiceAgentState.TALKING)
                    caption("Continue")
                    session.state(VoiceAgentState.LISTENING)
                    delegate()
                }
                "late tool" -> session.phoneTask("Continue", {}) {}
            }
            advanceTime(2500)
            assertEquals(mode, 1, preparations.size)
            assertEquals(mode, 0, clicks)
            session.stop()
        }
    }
}
