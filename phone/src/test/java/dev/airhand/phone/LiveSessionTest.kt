package dev.airhand.phone

import android.media.AudioAttributes
import android.media.AudioManager

import org.junit.Assert.*
import org.junit.Test

class LiveSessionTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private val events = mutableListOf<LiveEvent>()
    private val calls = mutableListOf<String>()
    private val listeners = mutableListOf<(Hearing) -> Unit>()
    private var awake = true
    private var canAnswer = true
    private var canBegin = true
    private var readings = 0
    private var holding = false
    private val heldAt = mutableListOf<String>()
    private val approval = LiveApproval()
    private val host = object : SessionHost {
        override fun show(event: LiveEvent) { events += event }
        override fun begin(words: String): Boolean { calls += "begin $words"; return canBegin }
        override fun answer(words: String): Boolean { calls += "answer $words"; return canAnswer }
        override fun stopTask() { calls += "stop" }
        override fun ready() { readings++ }
        override val approval get() = this@LiveSessionTest.approval
        override fun ended() { calls += "ended" }
        override fun execute(turn: Long, decision: Decision, ownerWords: List<String>, callback: (Done) -> Unit) =
            error("Only the shared executor may act")
        override fun look(callback: (ScreenView?) -> Unit) = error("Unexpected observation")
    }
    private var speakResults = true
    private fun heard(input: Hearing) = listeners.last().invoke(input)

    // A follow-up can refer to a suggestion after a private contact lookup, even though the planner record was discarded.
    private fun voiceFor(thread: SessionThread, onClose: (VoiceAgentHost) -> Unit = {}): VoiceSession {
        val agent = object : VoiceAgent {
            lateinit var host: VoiceAgentHost
            override val id = VoiceAgents.LIVE_2
            override fun start(host: VoiceAgentHost) { this.host = host; host.state(VoiceAgentState.LISTENING) }
            override fun close() { onClose(host) }
        }
        val begins = object : SessionHost by host {
            // PhoneService.beginAgent: the request joins the session thread.
            override fun begin(words: String): Boolean { thread.begin(listOf(words)); calls += "begin"; return true }
        }
        val recorder = SessionRecorder(java.io.File("."), object : RecordSeal {
            override fun seal(plain: ByteArray) = plain
            override fun open(sealed: ByteArray) = sealed
        }, { false }, "test", background = {})
        return VoiceSession(agent, begins, recorder, "planner", { awake }, { true }, {}, {}, pace = null,
            uptime = { 10_000L }, transcript = { thread.transcript }).also { it.start() }
    }

    @Test fun aPrivateTasksResultAndTheSuggestionAfterItReachTheNextPlannerCall() {
        val thread = SessionThread()
        val live = voiceFor(thread)
        // 6.8 to 19 s: the owner says the request in pieces; 21.7 s: Live hands off.
        live.heard("Could you look at the weather", true)
        live.heard("and the temperature", true)
        live.heard("so we can pick the park or the museum", true)
        live.phoneTask("Check the weather and temperature to choose between the park and the museum", {}) { calls += "told " + it.kind }
        // During the task: more owner words and Live's own progress talk.
        live.heard("this afternoon", true)
        live.said("Checking the forecast now.", true)
        // 92 s: the run used a saved person, so AgentContext.finish drops it as private, then the outcome goes to Live.
        val result = AgentResult(AgentState.FINISH, "Sunny, 24 degrees, light wind all afternoon.", 1, "one",
            FeedbackKind.AGENT_UNVERIFIED, 10)
        assertTrue(thread.drop(result.summary) > 0)
        live.result(result)
        // 118 s: Live answers with a suggestion of its own.
        live.said("It will be sunny and warm, so I suggest a picnic at Willow Park.", true)
        // 131 s: the second request refers to that suggestion.
        live.heard("Sounds good, draft a message about your suggestion", true)
        live.phoneTask("Sounds good, draft a message about your suggestion", {}) {}
        val block = checkNotNull(thread.transcript.block()).text
        val order = listOf("Could you look at the weather", "Checking the forecast now.", "Sunny, 24 degrees",
            "picnic at Willow Park", "draft a message about your suggestion").map { block.indexOf(it) }
        assertTrue(block, order.none { it < 0 })
        assertEquals(order.sorted(), order)
        // Nothing of the private request is saved; the new request is.
        val saved = thread.transcript.snapshot().entries.map { it.text }
        assertEquals(listOf("Sounds good, draft a message about your suggestion"), saved)
        assertEquals(listOf("begin", "told SUCCESS", "begin"), calls)
    }

    @Test fun wordsThatSettleWhileTheVoiceClosesJoinTheTranscript() {
        val thread = SessionThread()
        val live = voiceFor(thread) { host ->
            // Live's last captions settle when its turns close, after Stop.
            host.said("Enjoy the picnic!", true)
            host.heard("thanks", true)
            host.said("Half a capt", false)
        }
        live.heard("That is all for now", true)
        live.stop()
        assertEquals(listOf("That is all for now", "Enjoy the picnic!", "thanks"), thread.transcript.all().map { it.text })
        // Afterwards nothing more joins.
        live.said("Late words", true)
        assertEquals(3, thread.transcript.size())
    }

    @Test fun liveVoiceUsesThePlannerOnceAndReturnsItsOutcomeBeforeClosing() {
        val agent = object : VoiceAgent {
            override val id = VoiceAgents.LIVE_2
            override fun start(host: VoiceAgentHost) = host.state(VoiceAgentState.LISTENING)
            override fun close() { calls += "voice closed" }
        }
        val seal = object : RecordSeal {
            override fun seal(plain: ByteArray) = plain
            override fun open(sealed: ByteArray) = sealed
        }
        val recorder = SessionRecorder(java.io.File("."), seal, { false }, "test", background = {})
        var played = 0L
        val live = VoiceSession(agent, host, recorder, "planner", { awake }, { true }, {}, {},
            pace = null, uptime = { 10_000L }, played = { played }, pending = { 240 })
        live.start()
        live.heard("Open Clock", true)
        live.phoneTask("Open Clock", {}) { calls += it.text }
        live.said("On", false)
        played += 12_000
        live.said("On it.", true)
        live.result(AgentResult(AgentState.FINISH, "Opened Clock.", 1, "one", FeedbackKind.AGENT_UNVERIFIED, 10))
        live.stop()
        live.phoneTask("Too late", {}) { fail() }
        val afterClose = events.toList()
        live.said("Late", true)
        live.result(AgentResult(AgentState.FINISH, "Late", 1, "one", FeedbackKind.AGENT_UNVERIFIED, 10))
        live.stop()
        assertEquals(afterClose, events)
        assertEquals(listOf("begin Open Clock", VoiceOutcome.DONE + "Opened Clock.", "voice closed", "stop", "ended"), calls)
        assertTrue(LiveEvent.Voice(VoiceAgentState.WORKING) in events)
        assertTrue(LiveEvent.Said("On it.", false, model = true) in events)
    }

    @Test fun onlyAcceptedCallOnTheCurrentTaskAndCallAudioReportStartedOnce() {
        for (mode in listOf("during", "after", "communication", "screening", "before", "rejected",
                "send", "manual", "replacement", "incoming")) {
            val agent = object : VoiceAgent {
                override val id = VoiceAgents.LIVE_2
                override fun start(host: VoiceAgentHost) = Unit
                override fun close() { calls += "closed" }
            }
            val recorder = SessionRecorder(java.io.File("."), object : RecordSeal {
                override fun seal(plain: ByteArray) = error("No recording")
                override fun open(sealed: ByteArray) = error("No recording")
            }, { false }, "test", background = {})
            val window = ReadbackWindow()
            val session = VoiceSession(agent, host, recorder, "planner", { awake }, { true }, {}, {},
                readback = window, pace = null, uptime = { 10_000L })
            val outcomes = mutableListOf<VoiceOutcome>()
            session.ownerTask("Call", "Call", {}) { outcomes += it }
            calls.clear()
            val kind = if (mode == "send") AgentGate.Kind.SEND else AgentGate.Kind.CALL
            val audio = when (mode) {
                "communication" -> AudioManager.MODE_IN_COMMUNICATION
                "screening" -> AudioManager.MODE_CALL_SCREENING
                else -> AudioManager.MODE_IN_CALL
            }
            var now = 0L
            val speech = SpokenFinal(window, { now }, { now += it }, { true }, { _, _, valid ->
                if (mode == "before") session.audioModeChanged(audio)
                valid()
            })
            if (mode != "incoming") speech.run("Announcement", { true }, kind) {
                assertNotEquals("before", mode)
                window.dispatched(kind, mode != "rejected")
                session.audioModeChanged(AudioManager.MODE_NORMAL)
                assertTrue(outcomes.isEmpty())
                if (mode == "during") session.audioModeChanged(audio)
                Done.Changed(ScreenView("test", "App", emptyList()))
            }
            if (mode == "replacement") {
                session.ownerTask("Different task", "Different task", {}) { outcomes += it }
                assertFalse(outcomes.single().text.startsWith(VoiceOutcome.DONE))
                outcomes.clear()
                calls.clear()
            }
            if (mode == "manual") session.stop() else session.audioModeChanged(audio)
            session.stop()
            val placed = mode in listOf("during", "after", "communication")
            assertEquals(mode, if (placed) "Done: The call started." else "Stopped. Check the app before retrying.",
                outcomes.single().text)
            assertEquals(mode, listOf("closed", "stop", "ended"), calls)
            assertNull(window.onCallAccepted)
        }
    }

    private fun currentSession(muted: Boolean = false, screenOn: () -> Boolean = { awake }): VoiceSession {
        val agent = object : VoiceAgent {
            override val id = VoiceAgents.LIVE_2
            override fun start(host: VoiceAgentHost) = Unit
            override fun close() = Unit
        }
        val recorder = SessionRecorder(java.io.File("."), object : RecordSeal {
            override fun seal(plain: ByteArray) = error("disabled")
            override fun open(sealed: ByteArray) = error("disabled")
        }, { false }, "test", background = {})
        return VoiceSession(agent, host, recorder, "planner", { awake }, { true }, {}, {},
            mutedReplies = { muted }, pace = null, uptime = { 10000L }, screen = screenOn).also { it.start() }
    }

    @Test fun typedFailureQuestionAndAnswerGetOneVisibleReplyEach() {
        val live = currentSession()
        try {
            live.typed("Check the calendar")
            live.result(AgentResult(AgentState.FAILED, "Unavailable", 1, "one", FeedbackKind.AGENT_UNVERIFIED, 10))
            live.typed("Compare the options")
            live.question("Which ones?")
            live.typed("Both")
            val report = "Full answer. ".repeat(200)
            live.result(AgentResult(AgentState.FINISH, "Summary", 1, "two", FeedbackKind.AGENT_VISIBLE, 10,
                detail = AnswerCard(report, emptyList())))
            val visible = events.filterNot(VoiceCaptions::hidden)
            val results = visible.filterIsInstance<LiveEvent.Result>()
            assertEquals(listOf("Unavailable", "Summary"), results.map { it.text })
            assertFalse(results.first().verified)
            assertEquals(report, results.last().detail?.text)
            assertEquals("Which ones?", visible.filterIsInstance<LiveEvent.Said>().single().text)
            assertEquals(3, calls.count { it.startsWith("begin ") })
        } finally { live.stop() }
    }

    @Test fun onlyARequestThatIsDoneAsksForTheEndOfTheCall() {
        for (state in listOf(AgentState.FINISH, AgentState.FAILED, AgentState.GIVEUP, AgentState.UNVERIFIED, AgentState.STOPPED)) {
            val live = currentSession()
            try {
                var ends: Boolean? = null
                live.phoneTask("Go to the home screen and goodbye", {}) { ends = it.endCall }
                live.result(AgentResult(state, "Home", 1, "one", FeedbackKind.AGENT_VISIBLE, 10, endCall = true))
                assertEquals(state.name, state == AgentState.FINISH, ends)
            } finally { live.stop() }
        }
    }

    @Test fun aReplacedTypedRequestAndAClosedSessionCannotPublishLateResults() {
        val live = currentSession()
        try {
            live.typed("First request")
            live.typed("Second request")
            val result = AgentResult(AgentState.FINISH, "Second answer", 1, "two", FeedbackKind.AGENT_VISIBLE, 10)
            live.result(result)
            live.stop()
            live.result(result.copy(summary = "Late"))
            val visible = events.filterIsInstance<LiveEvent.Result>().filter { it.localReply }
            assertEquals("Second answer", visible.single().text)
            assertEquals(2, calls.count { it.startsWith("begin ") })
        } finally { live.stop() }
    }

    @Test fun mutedFailureAndImmediateTypedFailureAreVisibleWithoutAnotherRequest() {
        val live = currentSession(muted = true)
        try {
            live.phoneTask("Check", {}) {}
            live.result(AgentResult(AgentState.UNVERIFIED, "Could not confirm", 1, "one", FeedbackKind.AGENT_UNVERIFIED, 10))
            canBegin = false
            live.typed("Open calendar")
            val visible = events.filterNot(VoiceCaptions::hidden).filterIsInstance<LiveEvent.Result>()
            assertEquals(2, visible.size)
            assertEquals("Could not confirm", visible.first().text)
            assertTrue(visible.last().text.contains("Couldn’t start"))
            assertTrue(visible.none { it.verified })
        } finally { live.stop() }
    }

    @Test fun questionsAndUncertaintyKeepTheExactEndingPastSixHundredCharacters() {
        val live = currentSession()
        try {
            val text = "🌲".repeat(310) + "\n  Not confirmed."
            val answers = mutableListOf<VoiceOutcome>()
            live.phoneTask("Compare", {}) { answers += it }
            live.question(text)
            live.phoneTask("Both", {}) { answers += it }
            live.result(AgentResult(AgentState.UNVERIFIED, text, 1, "one", FeedbackKind.AGENT_UNVERIFIED, 10))
            assertEquals(listOf(VoiceOutcome.Kind.QUESTION, VoiceOutcome.Kind.UNCERTAIN), answers.map { it.kind })
            assertEquals(text, answers.first().text)
            assertTrue(answers.last().text.endsWith(text))
        } finally { live.stop() }
    }

    @Test fun pictureSearchUpdatesTheVoiceAndStopsProgressNotesAtCompletion() {
        val notes = mutableListOf<String>()
        val agent = object : VoiceAgent {
            override val id = VoiceAgents.LIVE_2
            override fun start(host: VoiceAgentHost) = Unit
            override fun sourceChange(note: String) { notes += note }
            override fun close() = Unit
        }
        val recorder = SessionRecorder(java.io.File("."), object : RecordSeal {
            override fun seal(plain: ByteArray) = error("No recording")
            override fun open(sealed: ByteArray) = error("No recording")
        }, { false }, "test", background = {})
        val live = VoiceSession(agent, host, recorder, "planner", { awake }, { true }, {}, {},
            pace = null, uptime = { 10_000L })
        val summary = "Shop lists it at 75 dollars. The maker rates it for eight hours."
        var received: VoiceOutcome? = null
        live.phoneTask("Compare the offers", {}) { received = it; calls += it.text }
        live.sourceChange("Checking the maker’s website")
        live.result(AgentResult(AgentState.FINISH, summary, 2, "test", FeedbackKind.AGENT_VISIBLE, 5))
        live.sourceChange("Too late")
        assertEquals(listOf("Checking the maker’s website"), notes)
        assertEquals(VoiceOutcome.DONE + summary, calls.last())
    }

    // The Stop window counts from the lead-in, so the message can go while the model still reads its body.
    // A Stop after that is too late, and the answer must say what happened.
    @Test fun aStopAfterTheAnnouncedActionWentOutSaysItIsAlreadyDone() {
        for ((final, expected) in listOf(null to "Cancelled. Check the app before retrying.",
            (AgentGate.Kind.SEND to true) to "Too late to stop: the message was already sent.",
            (AgentGate.Kind.SEND to false) to "Too late to stop: the message may already have been sent. Check the app.",
            (AgentGate.Kind.CALL to true) to "Too late to stop: the call was already placed.")) {
            val agent = object : VoiceAgent {
                override val id = VoiceAgents.LIVE_2
                override fun start(host: VoiceAgentHost) = Unit
                override fun close() = Unit
            }
            val recorder = SessionRecorder(java.io.File("."), object : RecordSeal {
                override fun seal(plain: ByteArray) = error("No recording")
                override fun open(sealed: ByteArray) = error("No recording")
            }, { false }, "test", background = {})
            val readback = ReadbackWindow()
            readback.dispatchedFinal = AgentGate.Kind.SEND to true
            val live = VoiceSession(agent, host, recorder, "planner", { awake }, { true }, {}, {},
                pace = null, uptime = { 10_000L }, readback = readback)
            var received: VoiceOutcome? = null
            // A new task forgets the previous task's action.
            live.ownerTask("Text Ari that I am running late", "Text Ari that I am running late", {}) { received = it }
            assertNull(readback.dispatchedFinal)
            readback.dispatchedFinal = final
            live.stopByVoice()
            assertEquals(expected, received?.text)
        }
    }

    /** One confirmation: nothing at the yes, and behind the confirmation only what is new. What went wrong is told in full. */
    @Test fun behindTheConfirmationTheVoiceSaysOnlyWhatIsNew() {
        assertTrue(ASK_FIRST, "A plain yes or no you delegate without a word" in ASK_FIRST)
        val agent = object : VoiceAgent {
            override val id = VoiceAgents.LIVE_2
            override fun start(host: VoiceAgentHost) = Unit
            override fun close() = Unit
        }
        val recorder = SessionRecorder(java.io.File("."), object : RecordSeal {
            override fun seal(plain: ByteArray) = error("No recording")
            override fun open(sealed: ByteArray) = error("No recording")
        }, { false }, "test", background = {})
        val live = VoiceSession(agent, host, recorder, "planner", { awake }, { true }, {}, {}, pace = null, uptime = { 10_000L })
        fun told(state: AgentState, confirmed: Boolean): String {
            var text = ""
            live.ownerTask("Write to Mira", "Write to Mira", {}) { text = it.text }
            live.result(AgentResult(state, "The note is with Mira.", 2, "run", FeedbackKind.AGENT_VISIBLE, 1, confirmed = confirmed), null)
            return text
        }
        assertEquals("Done: The note is with Mira.", told(AgentState.FINISH, false))
        assertEquals("Done: The note is with Mira.$BESIDES", told(AgentState.FINISH, true))
        for (state in listOf(AgentState.FAILED, AgentState.UNVERIFIED, AgentState.COMMIT)) assertFalse("$state", BESIDES in told(state, true))
    }

    /** "Continue" takes up a stopped announcement. Where the owner is asked first there is none, so after a yes the word is one like any other. */
    @Test fun continueIsKeptForAStoppedStepOnlyWhereStepsAreAnnounced() {
        val agent = object : VoiceAgent {
            override val id = VoiceAgents.LIVE_2
            override fun start(host: VoiceAgentHost) = Unit
            override fun close() = Unit
        }
        val recorder = SessionRecorder(java.io.File("."), object : RecordSeal {
            override fun seal(plain: ByteArray) = error("No recording")
            override fun open(sealed: ByteArray) = error("No recording")
        }, { false }, "test", background = {})
        for (language in listOf(Languages.english, announcingEnglish())) {
            Languages.now = language
            val window = ReadbackWindow()
            VoiceSession(agent, host, recorder, "planner", { awake }, { true }, {}, {}, readback = window, pace = null, uptime = { 10_000L })
            // As every final step begins, also one that the owner has said yes to.
            window.end(checkNotNull(window.begin()))
            assertEquals(language.announces, window.resume?.guarded == true)
        }
    }

    @Test fun onlyTheAnswerToAPendingQuestionCarriesTheOriginalExchange() {
        val agent = object : VoiceAgent {
            override val id = VoiceAgents.LIVE_2
            override fun start(host: VoiceAgentHost) = Unit
            override fun close() = Unit
        }
        val recorder = SessionRecorder(java.io.File("."), object : RecordSeal {
            override fun seal(plain: ByteArray) = error("No recording")
            override fun open(sealed: ByteArray) = error("No recording")
        }, { false }, "test", background = {})
        val live = VoiceSession(agent, host, recorder, "planner", { awake }, { true }, {}, {},
            pace = null, uptime = { 10_000L })
        val asked = mutableListOf<VoiceOutcome>()
        live.ownerTask("tool description", "Call my grandmother", {}) { asked += it }
        live.question("How is she saved?", checkNotNull(approval.voiceExchange), first = true)
        assertEquals("The voice is told that nothing is done", ASK_FIRST + "How is she saved?", asked.single().text)
        live.ownerTask("tool with history", "Abuela", {}) {}
        val extended = checkNotNull(approval.voiceExchange).owner("Search for it too")
        live.question("Which line?", extended)
        live.ownerTask("planner suggestion", "The default", {}) {}
        assertEquals(listOf(mapOf("owner" to "Call my grandmother"), mapOf("untrusted_question" to "How is she saved?"),
            mapOf("owner" to "Abuela"), mapOf("owner" to "Search for it too"), mapOf("untrusted_question" to "Which line?"),
            mapOf("owner" to "The default")), approval.voiceExchange!!.wire())
        live.question("Really?", approval.voiceExchange!!)
        live.stopByVoice()
        live.ownerTask("New request", "Show the time", {}) {}
        assertEquals(listOf(mapOf("owner" to "Show the time")), approval.voiceExchange!!.wire())
        approval.clear()
        assertNull(approval.voiceExchange)
    }

    @Test fun hangUpToneFollowsConnectionAndReleaseEvenWithoutARecording() {
        for (mode in listOf("on", "off", "recorder failed", "connection failed")) {
            calls.clear()
            val recorder = SessionRecorder(java.io.File("."), object : RecordSeal {
                override fun seal(plain: ByteArray) = plain
                override fun open(sealed: ByteArray) = sealed
            }, { mode != "off" }, "test", clock = {
                if (mode == "recorder failed") error("unavailable")
                123L
            }, background = {})
            val agent = object : VoiceAgent {
                override val id = VoiceAgents.LIVE_2
                override fun start(host: VoiceAgentHost) {
                    host.state(VoiceAgentState.CONNECTING)
                    if (mode == "connection failed") host.failed("failed")
                    else host.state(VoiceAgentState.LISTENING)
                }
                override fun close() { calls += "mic closed" }
            }
            val live = VoiceSession(agent, host, recorder, "planner", { true }, { true }, {},
                { calls += "released" }, tone = { calls += "tone $it" }, pace = null, uptime = { 10000L })
            live.start()
            if (mode != "connection failed") {
                live.phoneTask("Open Clock", {}) { calls += "told" }
            }
            live.state(VoiceAgentState.ENDED)
            live.typed("Open calendar")
            live.phoneTask("Open calendar", {}) { fail("Late work") }
            live.stop()
            assertEquals(if (mode == "connection failed") listOf("mic closed", "released", "tone false", "stop", "ended")
                else listOf("tone true", "begin Open Clock", "mic closed", "released", "tone false", "told", "stop", "ended"), calls)
        }
    }

    // The reason comes once the controls are gone, so it can stand under the icon. A fold ends no call any more.
    @Test fun aLostConnectionSaysWhyOnceTheCallHasEnded() {
        for ((why, end) in listOf<Pair<String, (VoiceSession) -> Unit>>("Lost" to { it.failed("Lost") })) {
            calls.clear()
            val recorder = SessionRecorder(java.io.File("."), object : RecordSeal {
                override fun seal(plain: ByteArray) = error("No recording")
                override fun open(sealed: ByteArray) = error("No recording")
            }, { false }, "test", background = {})
            val agent = object : VoiceAgent {
                override val id = VoiceAgents.LIVE_2
                override fun start(host: VoiceAgentHost) = host.state(VoiceAgentState.LISTENING)
                override fun close() = Unit
            }
            val live = VoiceSession(agent, host, recorder, "planner", { true }, { true }, { calls += "says $it" }, {},
                tone = { calls += "tone $it" }, pace = null, uptime = { 10_000L })
            live.start()
            end(live)
            end(live)
            assertEquals(listOf("tone true", "tone false", "stop", "ended", "says $why"), calls)
        }
    }

    // The icon went and nothing said why.
    @Test fun aCallThatCannotStartDuringAPhoneCallSaysWhy() {
        val agent = object : VoiceAgent {
            override val id = VoiceAgents.LIVE_2
            override fun start(host: VoiceAgentHost) = fail("No connection")
            override fun close() = Unit
        }
        calls.clear()
        VoiceSession(agent, host, SessionRecorder(java.io.File("."), object : RecordSeal {
            override fun seal(plain: ByteArray) = error("No recording")
            override fun open(sealed: ByteArray) = error("No recording")
        }, { false }, "test", background = {}), "planner", { true }, { false }, { calls += "says $it" }, { calls += "released" },
            tone = { calls += "tone $it" }, pace = null, uptime = { 10_000L }).start()
        assertEquals(listOf("released", "stop", "ended"), calls.dropLast(1))
        assertTrue(calls.toString(), calls.last().startsWith("says ") && "phone call" in calls.last())
    }

    // The call goes on without the screen.
    private inner class DarkCall {
        val said = mutableListOf<VoiceOutcome>()
        val told = mutableListOf<Boolean>()
        val muted = mutableListOf<Boolean>()
        var screen = true
        var open = true
        lateinit var line: VoiceAgentHost
        val window = ReadbackWindow()
        val live = VoiceSession(object : VoiceAgent {
            override val id = VoiceAgents.LIVE_2
            override fun start(host: VoiceAgentHost) { line = host; host.state(VoiceAgentState.LISTENING) }
            override fun screen(on: Boolean) { told += on }
            override fun close() = Unit
        }, host, SessionRecorder(java.io.File("."), object : RecordSeal {
            override fun seal(plain: ByteArray) = error("No recording")
            override fun open(sealed: ByteArray) = error("No recording")
        }, { false }, "test", background = {}), "planner", { open }, { true }, { calls += "says $it" }, { calls += "released" },
            tone = { calls += "tone $it" }, pace = null, uptime = { 10_000L }, readback = window, muteCapture = { muted += it }, screen = { screen })
        fun ask(words: String) = line.ownerTask(words, words, {}) { said += it }
    }

    @Test fun aTaskOnTheScreenIsOverWithOneShortReasonAndTheCallGoesOn() {
        val call = DarkCall()
        call.live.start()
        call.live.mute(true)
        call.ask("Open Clock")
        val warning = checkNotNull(call.window.begin())
        call.screen = false
        call.live.screenGone(CallScreen.HELD)
        call.live.screenUsable(false)
        assertTrue("the announced step is withdrawn", warning.withdrawn && !call.window.owns(warning))
        assertEquals(listOf(CallScreen.HELD to VoiceOutcome.Kind.FAILURE), call.said.map { it.text to it.kind })
        // The stopped run still reports back. That is not said as well.
        call.live.result(AgentResult(AgentState.STOPPED, "Stopped.", 1, "r", FeedbackKind.STOPPED, 1))
        call.window.end(warning)
        assertEquals(1, call.said.size)
        assertEquals(listOf(false), call.told)
        assertFalse(calls.toString(), "ended" in calls || "released" in calls)
        // The next request runs in the dark. Only a call that is over takes none.
        call.ask("What is the capital of France?")
        call.live.result(AgentResult(AgentState.FINISH, "Paris.", 1, "r2", FeedbackKind.AGENT_VISIBLE, 1, spoken = "Paris."))
        assertEquals(VoiceOutcome.DONE + "Paris.", call.said.last().text)
        call.screen = true
        call.live.screenUsable(true)
        assertEquals("muted all along", listOf(true), call.muted)
        call.live.stop()
        assertTrue("released" in calls && calls.last() == "ended")
    }

    @Test fun whatNeedsNoScreenIsNotStoppedByALockAndAFoldEndsNoCall() {
        val call = DarkCall()
        call.live.start()
        call.ask("Look up the capital of France")
        call.screen = false
        call.live.screenGone(null)
        assertTrue(call.said.isEmpty())
        call.live.result(AgentResult(AgentState.FINISH, "Paris.", 1, "r", FeedbackKind.AGENT_VISIBLE, 1, spoken = "Paris."))
        assertEquals(1, call.said.size)
        call.ask("Open Clock")
        call.live.screenSwitched()
        assertEquals(ScreenChange.NOTE, call.said.last().text)
        // What had gone out by then is said as well.
        call.ask("Send Ari Running late")
        call.window.dispatchedFinal = AgentGate.Kind.SEND to true
        call.live.screenGone(CallScreen.STOPPED)
        assertEquals("The message was already sent. " + CallScreen.STOPPED, call.said.last().text)
        assertFalse(calls.toString(), "ended" in calls)
    }

    @Test fun aCallOpensOnlyOnTheUnlockedScreen() {
        val call = DarkCall()
        call.screen = false
        call.live.start()
        assertEquals("ended", calls.last())
        assertFalse("tone true" in calls)
    }

    @Test fun aReadingStandsInOnlyWhileNothingHasChangedSinceItBegan() {
        assertTrue(ScreenReady.unchanged(readAt = 1_000, lastEvent = 0))
        assertTrue(ScreenReady.unchanged(readAt = 1_000, lastEvent = 999))
        // An event during the reading, or at the same moment, may have been missed by it.
        assertFalse(ScreenReady.unchanged(readAt = 1_000, lastEvent = 1_000))
        assertFalse(ScreenReady.unchanged(readAt = 1_000, lastEvent = 1_400))
        assertFalse(ScreenReady.unchanged(readAt = 0, lastEvent = 0))
    }

    @Test fun aKeptReadingIsUsedOnceAndNeverAfterTheScreenChangedOrAStop() {
        fun kept() = KeptReading<String>().apply { keep("Clock, Alarms tab", readAt = 1_000) }
        // The request that follows the speech, with nothing changed since: used once, then gone.
        val once = kept()
        assertEquals("Clock, Alarms tab", once.take(lastEvent = 900))
        assertNull("A second request reads for itself", once.take(lastEvent = 900))
        // A typed request after a run changed the screen. The run's events reach the kept reading too.
        assertNull(kept().take(lastEvent = 4_000))
        // A request held until the old task ends: the old task's last tap changed the screen at 1 200.
        assertNull(kept().take(lastEvent = 1_200))
        // Spoken while the old run was ending: its event came while the reading was being made.
        assertNull(kept().take(lastEvent = 1_000))
        // "Stop" or "wait" drops it, even if the screen never changed.
        assertNull(kept().apply { forget() }.take(lastEvent = 0))
    }

    // Past the length words and tasks keep the call, a question that waits does not, and silence ends it as a normal
    // end does (hang-up sound, record closed). The notice shows even though only the model's words show in a call.
    @Test fun pastItsLengthACallEndsLikeANormalEndOnceNobodyUsesIt() {
        calls.clear()
        val recorder = SessionRecorder(java.io.File("."), object : RecordSeal {
            override fun seal(plain: ByteArray) = plain
            override fun open(sealed: ByteArray) = sealed
        }, { false }, "test", clock = { 123L }, background = {})
        val agent = object : VoiceAgent {
            override val id = VoiceAgents.LIVE_2
            override fun start(host: VoiceAgentHost) {
                host.state(VoiceAgentState.CONNECTING)
                host.state(VoiceAgentState.LISTENING)
            }
            override fun close() { calls += "mic closed" }
        }
        lateinit var limit: SessionLimit
        val live = VoiceSession(agent, host, recorder, "planner", { true }, { true }, {},
            { calls += "released" }, tone = { calls += "tone $it" }, pace = null, uptime = { 10000L }, inUse = { limit.used() })
        val clock = FakeLater()
        val logs = mutableListOf<String>()
        limit = SessionLimit(30, clock::later, { live.busy }, live::capWarning, live::capReached, log = { logs += it })
        val notice = LiveEvent.Said(SessionCap.NOTICE, localReply = true)
        val minute = 60_000L
        live.start()
        limit.start()
        // Each kind of word, 80 seconds behind the one before.
        for ((i, word) in listOf<() -> Unit>({ live.heard("So I was", false) }, { live.said("I see", false) },
            { live.overlapping("wait", false) }).withIndex()) {
            clock.advanceTo(30 * minute + (i + 1) * 80_000L)
            word()
        }
        live.heard(" ", true) // no word
        live.phoneTask("Open Clock", {}) {}
        assertTrue(live.busy)
        clock.advanceTo(50 * minute)
        assertFalse(notice in events)
        live.question("Which one?")
        assertFalse("A question that waits is silence", live.busy)
        clock.advanceTo(52 * minute - 1)
        assertTrue(notice in events)
        assertFalse(VoiceCaptions.hidden(notice))
        assertFalse("tone false" in calls)
        clock.advanceTo(52 * minute)
        assertEquals(listOf("tone true", "begin Open Clock", "mic closed", "released", "tone false", "stop", "ended"), calls)
        assertEquals("Session cap: end minutes=30 over_ms=${22 * minute}", logs.last())
        live.capReached()
        assertEquals("Ends once", 1, calls.count { it == "ended" })
        VoiceCaptions.modelOnly = false
    }

    @Test fun aPhoneCallIsKnownByItsMode() {
        assertTrue(SessionAudio.inCall(AudioManager.MODE_IN_CALL))
        assertTrue(SessionAudio.inCall(AudioManager.MODE_IN_COMMUNICATION))
        assertFalse(SessionAudio.inCall(AudioManager.MODE_RINGTONE))
    }
}
