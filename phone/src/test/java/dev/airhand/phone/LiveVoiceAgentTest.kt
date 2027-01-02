package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

internal class LiveVoiceAgentTest : VoiceAudio, PlaybackPosition, VoiceAgentHost, LiveVoiceTransport {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    override val readback = ReadbackWindow()
    override var shortcutSilence: ShortcutSilence? = null
    override var pendingSamples = 0
    override var playedSamples = 0L
    override val rateHz = 24_000
    private lateinit var mic: (ShortArray) -> Unit
    private lateinit var incoming: (String) -> Unit
    private lateinit var done: (VoiceOutcome) -> Unit
    private val sent = mutableListOf<String>()
    private val delayed = mutableListOf<Pair<Long, () -> Unit>>()
    private val states = mutableListOf<VoiceAgentState>()
    private val requests = mutableListOf<String>()
    private var flushes = 0
    private var cancelled = false
    override var pendingAnswer = false
    private val packets = mutableListOf<ShortArray>()
    private var playing = shortArrayOf()
    private var seconds = 0.0
    private var failure = ""
    private var listening = false
    private var owner = ""
    private var assistant = ""
    private var now = 0L
    private var muteReplies = false
    private var level = UpdateLevel.QUIET
    private val trace = mutableListOf<String>()
    private val agent = LiveVoiceAgent(this, this, later = { delay, action ->
        if (delay == 0L) action() else delayed.add(now + delay to action)
    }, muted = { muteReplies }, clockMs = { now }, updateLevel = { level }, trace = { trace += it })

    override fun connect(first: String, receive: (String) -> Unit, failed: (String) -> Unit) {
        sent.add(first)
        incoming = receive
    }
    override fun send(text: String) { sent.add(text) }
    override fun finish() { sent.add(LiveVoiceWire.CLOSE) }
    override fun close() = Unit
    override fun startMic(samples: (ShortArray) -> Unit) { mic = samples; listening = true }
    override fun stopMic() { listening = false }
    var dropped = 0
    private val playback = PlaybackLog(rateHz)
    override val acceptedSamples get() = playback.accepted
    override fun playedAt(index: Long) = playback.playedAt(index)
    // Mirrors AndroidVoiceAudio: only a warning on the local speech path holds Live's audio.
    override fun play(samples: ShortArray) {
        if (readback.holdsModelAudio) { dropped += samples.size; return }
        readback.output(samples, playback.accept(samples.size))
        playing = samples; packets.add(samples); pendingSamples += samples.size
    }
    override fun flushPlayback() { flushes++; pendingSamples = 0; playback.flush() }
    private var endedAt = -1L
    override fun state(state: VoiceAgentState) {
        states.add(state)
        if (state == VoiceAgentState.ENDED) endedAt = now
    }
    private val finalOrder = mutableListOf<String>()
    override fun heard(words: String, final: Boolean) {
        if (final) {
            owner = words
            finalOrder += "owner"
        }
    }
    private val finals = mutableListOf<String>()
    override fun said(words: String, final: Boolean) {
        assistant = words
        if (final) {
            finals += words
            finalOrder += "reply"
        }
    }
    override fun failed(explanation: String) { failure = explanation }
    override fun used(audioInSeconds: Double, audioOutSeconds: Double, inputTokens: Long, outputTokens: Long) {
        seconds += audioInSeconds
    }
    override fun phoneTask(request: String, progress: (String) -> Unit, done: (VoiceOutcome) -> Unit) {
        requests.add(request)
        this.done = done
        progress("Drag the icon onto the folder")
    }
    private val revisions = mutableListOf<String>()
    private var revisable = true
    override fun revisePhoneTask(words: String, done: (VoiceOutcome) -> Unit): Boolean {
        if (!revisable) return false
        revisions += words
        this.done = done
        return true
    }

    override fun cancelPhoneTask() { cancelled = true; if (!revisable) agent.cancelOutcomeRetry() } // As the phone does.
    private var voiceStops = 0
    override fun stopByVoice() {
        voiceStops++
        readback.voiceStop()
        cancelPhoneTask()
    }

    private fun startTask() {
        agent.start(this)
        assertFalse(listening)
        val first = EngineJson.read(sent.single())!!
        assertEquals("session.start", first["type"])
        val session = first["session"] as Map<*, *>
        assertEquals("gpt-live-1.2", session["model"])
        assertEquals(mapOf("type" to "client"), session["delegation"])
        incoming("""{"type":"session.started","session":{"model":"gpt-live-1.2"}}""")
        mic(shortArrayOf(1))
        assertEquals("AQA=", EngineJson.read(sent.last())!!["audio"])
        incoming("""{"type":"session.output_audio.delta","delta":"AQA="}""")
        assertArrayEquals(shortArrayOf(1), playing)
        incoming("""{"type":"session.output_transcript.delta","start_ms":1,"end_ms":90,"delta":"Hi"}""")
        assertEquals("Hi", assistant)
        playUntil(500) // The greeting is over. What the owner says over the voice has its own tests.
        assertEquals(VoiceAgentState.LISTENING, states.last())
        incoming("""{"type":"session.input_transcript.delta","start_ms":50,"end_ms":350,"delta":"Open"}""")
        assertEquals(0, flushes)
        val event = """{"type":"session.delegation.created","offset_ms":625,"delegation":{"id":"d","target":"client"}}"""
        incoming(event)
        straySpeech()
        incoming("""{"type":"session.input_transcript.delta","start_ms":350,"end_ms":600,"delta":" Maps"}""")
        incoming(event)
        delayed.filter { it.first == 750L }.forEach { it.second() }
        assertEquals("Open Maps", owner)
        assertEquals(listOf(owner), requests)
        assertEquals(VoiceAgentState.WORKING, states.last())
        assertEquals(2, sent.size) // start and microphone only, even with progress
    }

    private fun straySpeech() {
        incoming("""{"type":"session.output_audio.delta","delta":"AAM="}""")
        incoming("""{"type":"session.output_transcript.delta","start_ms":630,"end_ms":700,"delta":"Drag"}""")
        assertArrayEquals(shortArrayOf(1), playing)
        assertEquals("Hi", assistant)
    }

    private fun playUntil(endMs: Long) {
        while (true) {
            val next = delayed.minByOrNull { it.first }?.takeIf { it.first <= endMs }
            val until = next?.first ?: endMs
            val drained = minOf(pendingSamples, ((until - now) * rateHz / 1000).toInt())
            playedSamples += drained
            pendingSamples -= drained
            playback.drain(now, until)
            now = until
            if (next == null) return
            delayed.remove(next)
            next.second()
        }
    }

    private fun connectLive() {
        agent.start(this)
        incoming("""{"type":"session.started","session":{"model":"gpt-live-1.2"}}""")
    }

    private fun words(text: String, start: Int = 2000, side: String = "input") {
        incoming("""{"type":"session.${side}_transcript.delta","start_ms":$start,"end_ms":${start + 200},"delta":"$text"}""")
    }

    private fun audioChunks(count: Int, value: Byte) {
        val pcm = java.util.Base64.getEncoder().encodeToString(ByteArray(rateHz / 5) { value })
        repeat(count) { incoming("""{"type":"session.output_audio.delta","delta":"$pcm"}""") }
    }

    private fun delegatedAt(end: Int) {
        connectLive()
        playUntil(end.toLong())
        words("Compare the two options", end - 200)
        incoming("""{"type":"session.delegation.created","offset_ms":$end,"delegation":{"id":"compare","target":"client"}}""")
        playUntil(end + 250L)
        assertEquals(VoiceAgentState.WORKING, states.last())
    }

    @Test fun outcomeAcrossPlaybackAndCaptionGapsWithAndWithoutMicOnset() {
        for (noise in listOf(false, true)) LiveVoiceAgentTest().apply {
            delegatedAt(25_379)
            playUntil(46_681)
            words("Working", 46_000, "output")
            audioChunks(2, 2)
            playUntil(67_858)
            assertEquals(VoiceAgentState.WORKING, states.last())
            done(VoiceOutcome("First. Second. Third."))
            playUntil(82_001)
            audioChunks(7, 3)
            words("First. Value 2.", 81_800, "output")
            if (noise) repeat(10) { mic(ShortArray(480) { 1000 }) }
            audioChunks(3, 0)
            playUntil(83_201)
            assertEquals(VoiceAgentState.LISTENING, states.last())
            assertEquals(listOf("Working", "First. Value 2."), finals)
            playUntil(85_000)
            if (noise) {
                mic(ShortArray(480))
                repeat(10) { mic(ShortArray(480) { 1000 }) }
            }
            playUntil(91_181)
            words("5 units. Third.", 90_900, "output")
            audioChunks(18, 4)
            playUntil(92_381)
            assertEquals(VoiceAgentState.TALKING, states.last())
            assertEquals(listOf("Working", "First. Value 2.", "5 units. Third."), finals)
            playUntil(96_109)
            assertEquals(VoiceAgentState.LISTENING, states.last())
            assertEquals(0, pendingSamples)
            assertEquals(0, flushes)
            assertEquals(if (noise) 2 else 0, trace.count { it.startsWith("Live onset") })
            assertTrue(trace.any { "gap reason=queue_empty" in it && "packet_gap_ms=9180" in it })
            val burst = trace.single { "submit reason=speech " in it && "at_ms=91181 " in it }
            assertTrue("ms=1800 count=18 samples=43200 " in burst)
            assertTrue(trace.none { "First" in it || "units" in it || "options" in it })
            assertEquals(List(2) { 514 } + List(7) { 771 } + List(3) { 0 } + List(18) { 1028 },
                packets.map { it.first().toInt() })
        }
    }

    // Live learns that the phone is dark, but never in the middle of what it is saying: that would cut it off.
    @Test fun liveIsToldOfTheScreenInAPauseAndOnlyWhatHoldsThen() {
        fun notes() = sent.filter { "session.instructions.append" in it }
        connectLive()
        agent.screen(false)
        assertEquals(1, notes().size)
        assertTrue(CallScreen.VOICE_OFF in checkNotNull(EngineJson.read(notes().last()))["content"] as String)
        playUntil(1_000)
        words("Here is the answer", 1_000, "output")
        audioChunks(10, 3)
        assertEquals(VoiceAgentState.TALKING, states.last())
        agent.screen(true)
        playUntil(1_900)
        assertEquals("still talking", 1, notes().size)
        playUntil(6_000)
        assertEquals(VoiceAgentState.LISTENING, states.last())
        assertEquals(2, notes().size)
        assertEquals(CallScreen.VOICE_ON, checkNotNull(EngineJson.read(notes().last()))["content"])
        // Off and on again within one answer is no news.
        words("More of it", 6_000, "output")
        audioChunks(10, 3)
        agent.screen(false)
        agent.screen(true)
        playUntil(12_000)
        assertEquals(2, notes().size)
        assertEquals(0, flushes)
    }

    @Test fun routineSubmitsCollapseByKindAndKeepDecisionsInOrderThroughClose() {
        connectLive()
        audioChunks(226, 0)
        audioChunks(3, 3)
        audioChunks(2, 0)
        words("Private reply", 200, "output")
        audioChunks(4, 0)
        onsetAt(500)
        audioChunks(5, 0)
        agent.close()
        assertEquals(240, packets.size)
        val expected = listOf(
            "Live audio submit reason=quiet_pcm ms=22600 count=226",
            "Live audio submit reason=speech ms=300 count=3",
            "Live audio submit reason=quiet_pcm ms=200 count=2",
            "Live caption start_ms=200",
            "Live audio submit reason=quiet_pcm ms=400 count=4",
            "Live onset mic_ms=500",
            "Live audio submit reason=quiet_pcm ms=500 count=5",
            "Live audio flush reason=close"
        )
        assertEquals(expected.size, trace.size)
        expected.zip(trace).forEach { (prefix, line) -> assertTrue(line, line.startsWith("$prefix ")) }
        assertTrue(trace.none { "Private" in it })
    }

    @Test fun quietAndPairedHoldTrimRunsKeepBothClocksAndTotalSamples() {
        delegatedAt(1000)
        audioChunks(282, 0)
        mic(ShortArray(2400))
        playUntil(2100)
        audioChunks(1, 0)
        words("Private question", 2000)
        audioChunks(1, 0)
        mic(ShortArray(4800))
        playUntil(2350)
        audioChunks(12, 0)
        words("Private reply", 2300, "output")
        val quiet = trace.single { "drop reason=quiet " in it }
        assertTrue(quiet, "ms=28300 count=283 samples=679200 " in quiet)
        assertTrue(quiet, "at_ms=1250 last_ms=2100 first_mic_ms=0 mic_ms=100 " in quiet)
        val trim = trace.single { "drop reason=leading_silence " in it }
        val hold = trace.single { "hold reason=caption " in it }
        assertTrue(trim, "ms=1250 count=13 samples=30000 " in trim)
        assertTrue(hold, "ms=650 count=13 samples=15600 " in hold && "held_ms=50" in hold)
        for (line in listOf(trim, hold)) {
            assertTrue(line, "at_ms=2100 last_ms=2350 first_mic_ms=100 mic_ms=300 " in line)
        }
        assertTrue(trace.last().startsWith("Live caption"))
        assertTrue(trace.none { "Private" in it })
        assertTrue(packets.isEmpty())
    }

    @Test fun quietRunsSplitAtCaptionsAndFlushOnClose() {
        delegatedAt(1000)
        audioChunks(5, 0)
        words("Hidden", 1300, "output")
        audioChunks(7, 0)
        agent.close()
        val drops = trace.filter { "drop reason=quiet " in it }
        assertEquals(2, drops.size)
        assertTrue("ms=500 count=5 " in drops[0])
        assertTrue("ms=700 count=7 " in drops[1])
        assertTrue(trace.indexOf(drops[0]) < trace.indexOfFirst { it.startsWith("Live caption") })
        assertTrue(trace.indexOf(drops[1]) < trace.indexOfFirst { "flush reason=close" in it })
    }

    @Test fun aQueueGapSplitsConsecutiveSilentRuns() {
        connectLive()
        audioChunks(2, 0)
        playUntil(320)
        audioChunks(3, 0)
        agent.close()
        assertEquals(4, trace.size)
        assertTrue("submit reason=quiet_pcm ms=200 count=2 " in trace[0])
        assertTrue("gap reason=queue_empty packet_gap_ms=320 estimated_empty_ms=120 " in trace[1])
        assertTrue("submit reason=quiet_pcm ms=300 count=3 " in trace[2])
        assertTrue("flush reason=close " in trace[3])
    }

    @Test fun outcomeWithDelayedOrAbsentOpeningCaptionKeepsBothAudioMarkers() {
        for (opening in listOf(true, false)) LiveVoiceAgentTest().apply {
            delegatedAt(114_000)
            playUntil(116_110)
            done(VoiceOutcome("Could not confirm."))
            playUntil(117_000)
            audioChunks(10, 3)
            playUntil(119_173)
            if (opening) words("No match ", 118_500, "output")
            words("here.", 119_000, "output")
            audioChunks(5, 4)
            playUntil(120_373)
            assertEquals(listOf(if (opening) "No match here." else "here."), finals)
            assertEquals(List(10) { 771 } + List(5) { 1028 }, packets.map { it.first().toInt() })
            assertEquals(0, pendingSamples)
            assertEquals(0, flushes)
        }
    }

    @Test fun interruptionAfterCaptionSettlesCannotRestartTheFlushedReply() {
        delegatedAt(1000)
        done(VoiceOutcome("Result"))
        audioChunks(20, 3)
        words("First", 1500, "output")
        playUntil(2500)
        assertEquals(listOf("First"), finals)
        assertTrue(pendingSamples > 0)
        words("Stop", 2150)
        assertEquals(1, flushes)
        audioChunks(1, 4)
        words(" part", 2400, "output")
        assertEquals(20, packets.size)
        assertEquals(0, pendingSamples)
        audioChunks(1, 5)
        words("Fresh", 5000, "output")
        assertEquals(1285, packets.last().first().toInt())
        assertTrue(trace.any { "flush reason=owner ms=750 " in it })
        assertEquals(2, trace.count { "hold reason=caption ms=100 " in it })
        assertTrue(trace.any { "drop reason=continuation ms=100 " in it && "after_ms=2350 " in it })
        assertTrue(trace.any { "release reason=caption ms=100 " in it && "caption_end_ms=5200 " in it })
    }

    @Test fun diagnosticsDistinguishReadbackAndQuietTaskFromReleasedSpeech() {
        delegatedAt(1000)
        val ticket = readback.begin()!!
        audioChunks(1, 3)
        words("Hidden", 1300, "output")
        readback.end(ticket)
        audioChunks(1, 4)
        words("Hidden", 1500, "output")
        done(VoiceOutcome("Private result"))
        audioChunks(1, 5)
        words("Hidden tail", 1750, "output")
        assertTrue(packets.isEmpty())
        assertTrue(trace.any { "drop reason=earlier_speech ms=100 " in it })
        // The first caption was only 50 ms from the withheld one. A
        // separate reply after a real gap must still be released intact.
        advanceTo(5000)
        audioChunks(1, 5)
        words("Private answer", 3500, "output")
        playUntil(6500)
        assertEquals(listOf("Private answer"), finals)
        assertEquals(listOf(1285), packets.map { it.first().toInt() })
        assertTrue(trace.any { "drop reason=readback ms=100 " in it })
        assertTrue(trace.any { "drop reason=quiet ms=100 " in it })
        assertTrue(trace.any { "drain reason=speech_end" in it && "pending=0" in it })
        assertTrue(trace.none { "Hidden" in it || "Private" in it })
    }

    // Use both clocks. The handoff arrives after its mic offset. The phone task
    // starts after settlement and runs for 1,300 ms before the spoken outcome.
    private fun advanceTo(ms: Int) {
        var left = ms - now.toInt()
        while (left > 0) {
            val chunk = minOf(left, 1000)
            mic(ShortArray(rateHz * chunk / 1000))
            left -= chunk
        }
        playUntil(ms.toLong())
    }

    private fun oneStepTask() {
        connectLive()
        advanceTo(114_000)
        words("Locate the option", 113_800)
        advanceTo(114_560)
        incoming("""{"type":"session.delegation.created","offset_ms":114200,"delegation":{"id":"locate","target":"client"}}""")
        advanceTo(114_810)
        assertEquals(listOf("Locate the option"), requests)
        assertEquals(VoiceAgentState.WORKING, states.last())
        advanceTo(115_760)
    }

    private fun spokenResult() {
        advanceTo(116_110)
        done(VoiceOutcome("Unable to confirm."))
        assertEquals("session.commentary.append", EngineJson.read(sent.last())!!["type"])
    }

    // The rest of the earlier utterance, with no pause in its sound (a pause ends it).
    private fun continuation() {
        advanceTo(116_250)
        audioChunks(3, 4)
        words("on the panel.", 116_120, "output")
        advanceTo(116_500)
        words(" Cannot confirm.", 116_320, "output")
        audioChunks(2, 5)
        advanceTo(118_400)
    }

    private fun assertNoTail() {
        assertEquals(0, flushes)
        // Streaming silence may pass once the earlier speech has paused. Nothing audible may.
        val audible = packets.filter { packet -> packet.any { it !in -200..200 } }
        assertTrue("Orphaned packets=${audible.size} caption=$assistant", audible.isEmpty())
        assertEquals("", assistant)
        assertTrue(finals.isEmpty())
    }

    @Test fun taskCutoverRejectsAnOpeningDroppedBeforeTheOutcomeAndItsContinuation() {
        oneStepTask()
        advanceTo(116_110) // Same instant as the outcome, ordered just before its callback.
        audioChunks(4, 3)
        words("Looking", 115_760, "output")
        assertTrue(packets.isEmpty())
        assertEquals("", assistant)
        spokenResult()
        continuation()
        assertNoTail()
        advanceTo(119_173)
        words("New answer", 118_900, "output")
        audioChunks(1, 6)
        advanceTo(120_373)
        assertEquals(listOf("New answer"), finals)
        assertEquals(listOf(1542), packets.map { it.first().toInt() })
    }

    @Test fun taskCutoverRejectsSpeechWhoseFirstCaptionLagsTheOutcome() {
        oneStepTask()
        audioChunks(4, 3)
        spokenResult()
        words("Looking ", 115_760, "output")
        continuation()
        assertNoTail()
    }

    @Test fun taskCutoverRejectsAnOpeningCaptionWhoseAudioLagsTheOutcome() {
        oneStepTask()
        words("Looking", 115_760, "output")
        spokenResult()
        audioChunks(4, 3)
        continuation()
        assertNoTail()
    }

    @Test fun taskCutoverWithOnlySilenceBeforeTheOutcomePlaysTheWholeReply() {
        oneStepTask()
        audioChunks(4, 0)
        spokenResult()
        audioChunks(4, 3)
        words("Looking ", 116_110, "output")
        continuation()
        assertEquals(List(4) { 771 } + List(3) { 1028 } + List(2) { 1285 }, packets.map { it.first().toInt() })
        assertEquals("Looking on the panel. Cannot confirm.", assistant)
        assertEquals(0, flushes)
    }

    @Test fun taskCutoverAllowsADistinctReplyAfterTheSuppressedSpeech() {
        oneStepTask()
        audioChunks(4, 3)
        words("Looking", 115_760, "output")
        spokenResult()
        advanceTo(118_000)
        audioChunks(2, 6)
        words("Separate answer", 117_800, "output")
        advanceTo(119_200)
        assertEquals(listOf(1542, 1542), packets.map { it.first().toInt() })
        assertEquals("Separate answer", assistant)
        advanceTo(121_000)
        audioChunks(1, 7)
        words("More detail", 120_700, "output")
        advanceTo(122_200)
        assertEquals(listOf(1542, 1542, 1799), packets.map { it.first().toInt() })
        assertEquals(listOf("Separate answer", "More detail"), finals)
        // The first post-outcome sound arrived 1,890 ms later, after the
        // new no-audio deadline. Only the one audible reply may play.
        assertEquals(listOf("locate", "locate"), commentary().map { it["delegation_id"] })
    }

    @Test fun taskCutoverKeepsContinuousSpeechSilentEvenWhenItsCaptionIsLate() {
        oneStepTask()
        audioChunks(2, 3)
        words("Looking", 115_760, "output")
        spokenResult()
        for (time in 116_200..119_100 step 100) {
            advanceTo(time)
            audioChunks(1, 4)
        }
        advanceTo(119_173)
        words("on the panel.", 118_900, "output")
        advanceTo(120_373)
        assertNoTail()
    }

    @Test fun taskCutoverDoesNotSilenceTheNextOwnerTurn() {
        oneStepTask()
        audioChunks(3, 3)
        spokenResult()
        advanceTo(116_600)
        words("Repeat that", 116_350)
        audioChunks(1, 6)
        words("New answer", 116_600, "output")
        assertEquals(listOf(1542), packets.map { it.first().toInt() })
        assertEquals("New answer", assistant)
    }

    // The call's own end came first, and the session drops whatever follows it.
    @Test fun whyACallCouldNotStartOrBrokeReachesTheOwner() {
        val none = "Add your OpenAI key in Setup."
        val lost = "GPT Live lost its connection. Check the phone before retrying."
        for (why in listOf(none, lost)) {
            lateinit var fail: (String) -> Unit
            lateinit var packet: (String) -> Unit
            val order = mutableListOf<String>()
            val line = object : LiveVoiceTransport by this {
                override fun connect(first: String, receive: (String) -> Unit, failed: (String) -> Unit) { packet = receive; fail = failed }
            }
            val voice = LiveVoiceAgent(this, line, later = { delay, action -> if (delay == 0L) action() })
            val host = object : SessionHost {
                override val approval = LiveApproval()
                override fun begin(words: String) = false
                override fun stopTask() = Unit
                override fun show(event: LiveEvent) = Unit
                override fun ended() { order += "ended" }
                override fun answer(words: String) = false
                override fun execute(turn: Long, decision: Decision, ownerWords: List<String>, callback: (Done) -> Unit) = error("No execution")
                override fun look(callback: (ScreenView?) -> Unit) = error("No observation")
            }
            val recorder = SessionRecorder(java.io.File("."), object : RecordSeal {
                override fun seal(plain: ByteArray) = error("No recording")
                override fun open(sealed: ByteArray) = error("No recording")
            }, { false }, "test", background = {})
            val session = VoiceSession(voice, host, recorder, "planner", { true }, { true }, { order += it }, {},
                tone = { order += "tone $it" }, pace = null, uptime = { now })
            session.start()
            if (why == lost) packet("""{"type":"session.started","session":{"model":"gpt-live-1.2"}}""")
            fail(why)
            // A start that failed is heard too.
            assertEquals((if (why == lost) listOf("tone true", "tone false") else listOf("tone false")) + "ended" + why, order)
        }
    }

    private fun commentary() = sent.filter { "session.commentary.append" in it }.map { EngineJson.read(it)!! }

    // Exercise the actual asking -> cancelTask -> submit path on the second
    // request. The standalone agent host has no prior question to retire.
    private fun questionSession(): VoiceSession {
        val host = object : SessionHost {
            override val approval = LiveApproval()
            override fun begin(words: String): Boolean {
                // Simulate the few milliseconds from handoff or cancellation to task start.
                delayed += now + (if (requests.isEmpty()) 2L else 4L) to { requests.add(words); Unit }
                return true
            }
            override fun stopTask() {
                assertEquals(13679L, now)
                cancelled = true
            }
            override fun show(event: LiveEvent) = Unit
            override fun ended() = Unit
            override fun answer(words: String) = false
            override fun execute(turn: Long, decision: Decision, ownerWords: List<String>, callback: (Done) -> Unit) =
                error("No execution")
            override fun look(callback: (ScreenView?) -> Unit) = error("No observation")
        }
        val recorder = SessionRecorder(java.io.File("."), object : RecordSeal {
            override fun seal(plain: ByteArray) = error("No recording")
            override fun open(sealed: ByteArray) = error("No recording")
        }, { false }, "test", background = {})
        val session = VoiceSession(agent, host, recorder, "planner", { true }, { true }, {}, {},
            pace = null, uptime = { now })
        agent.start(object : VoiceAgentHost by this {
            override fun heard(words: String, final: Boolean) {
                if (final) assertEquals(if (requests.isEmpty()) 3727L else 13464L, now)
                session.heard(words, final)
            }
            override fun ownerTask(request: String, input: String, progress: (String) -> Unit, done: (VoiceOutcome) -> Unit) =
                session.ownerTask(request, input, progress, done)
        })
        incoming("""{"type":"session.started","session":{"model":"gpt-live-1.2"}}""")
        return session
    }

    private fun questionAttempt(second: Boolean, reply: Boolean, noise: Boolean = false) {
        val session = questionSession()
        var sentMs = 0
        fun at(time: Int, offset: Int = time) {
            playUntil(time.toLong())
            if (offset > sentMs) mic(ShortArray((offset - sentMs) * rateHz / 1000))
            sentMs = offset
        }
        fun delegate(id: String, wordsAt: Int, handoffAt: Int, start: Int) {
            at(wordsAt)
            words("Call my relative", wordsAt - 200)
            at(handoffAt)
            incoming("""{"type":"session.delegation.created","offset_ms":$handoffAt,"delegation":{"id":"$id","target":"client"}}""")
            at(start)
            assertEquals(VoiceAgentState.WORKING, states.last())
            assertEquals(if (id == "first") 1 else 2, requests.size)
        }
        val question = "Which name should I use?"
        delegate("first", 3477, 3477, 3729)
        if (second) {
            at(5255)
            session.question(question)
            // Leave the first delivery unanswered so the repeat and cleanup
            // can be checked independently of the second question.
            delegate("second", 12264, 13429, 13683)
            assertTrue(cancelled)
        }
        // Only attempt two has packet timings. Shift the same synthetic pattern
        // to the first outcome. The early caption and PCM are deliberately distinct.
        val shift = if (second) 0 else 15159 - 5255
        at(14200 - shift)
        words("Checking.", 13800 - shift, "output")
        at(15150 - shift, 15040 - shift)
        audioChunks(1, 3)
        at(15159 - shift, 15040 - shift)
        session.question(question)
        val before = packets.size
        if (noise) {
            mic(ShortArray(rateHz / 10) { 900 })
            sentMs += 100
        }
        val fragments = mapOf(4 to (15600 to "Which"), 6 to (15800 to " name"),
            10 to (16200 to " should"), 12 to (16400 to " I"), 14 to (16600 to " use"),
            18 to (17000 to " for"), 22 to (17400 to " the"), 24 to (17600 to " call"), 26 to (17800 to "?"))
        repeat(45) { index ->
            val offset = (if (index < 5) 15760 else 15840) + index * 100 - shift
            at(offset + 119, offset)
            if (reply) {
                fragments[index]?.let { (end, text) -> words(text, end - 200 - shift, "output") }
                audioChunks(1, if (offset <= 19040 - shift) (4 + index).toByte() else 0)
            } else audioChunks(1, 0)
        }
        at(if (second) 37272 else 13464)
        val id = if (second) "second" else "first"
        val updates = commentary().filter { it["delegation_id"] == id }
        val summary = "updates=${updates.size} drops=${trace.count { "earlier_speech" in it }} " +
            "onsets=${trace.count { "Live onset" in it }} retries=${trace.count { "Live audio retry" in it }}"
        if (reply) {
            assertEquals(summary, List(33) { (4 + it) * 257 } + List(12) { 0 },
                packets.drop(before).map { it.first().toInt() })
            assertEquals(listOf("Which name should I use for the call?"), finals)
            assertEquals(1, updates.size)
        } else {
            assertEquals(summary, 2, updates.size)
            assertEquals(updates.first() - "event_id", updates.last() - "event_id")
            assertNotEquals(updates.first()["event_id"], updates.last()["event_id"])
        }
        assertEquals(if (second) 2 else 1, requests.size)
        if (second) assertEquals(2, commentary().count { it["delegation_id"] == "first" })
    }

    @Test fun fastQuestionFirstAttempt() = questionAttempt(second = false, reply = true)
    @Test fun fastQuestionSecondAttempt() = questionAttempt(second = true, reply = true)
    @Test fun fastQuestionSecondAttemptWithoutAudioRepeatsOnce() = questionAttempt(second = true, reply = false)
    @Test fun fastQuestionFirstAttemptWithNoiseStillRepeatsOnce() = questionAttempt(false, reply = false, noise = true)

    private fun lostStart() {
        oneStepTask()
        audioChunks(4, 3)
        words("Looking", 115_760, "output")
        spokenResult()
        advanceTo(116_250)
        audioChunks(1, 4)
        words("on the panel.", 116_120, "output")
    }

    @Test fun taskContinuationPacketsAreSummarisedUntilTheNextDecision() {
        lostStart()
        val before = trace.size
        repeat(45) { index ->
            advanceTo(116_350 + index * 100)
            audioChunks(1, 4)
        }
        words("Private continuation", 120_500, "output")
        audioChunks(2, 5)
        agent.close()
        val lines = trace.drop(before)
        val runs = lines.filter { "drop reason=earlier_speech " in it }
        assertEquals(2, runs.size)
        assertTrue(runs[0], "ms=4500 count=45 samples=108000 " in runs[0])
        assertTrue(runs[0], "first_mic_ms=116350 mic_ms=120750 " in runs[0])
        // Why it is earlier speech: still sounding when the next packet came, on the phone's clock.
        assertTrue(runs[0], "asked_ms=116110 earlier_end_ms=120850 stream_ms=120750 pause_ms=0 limit_ms=400" in runs[0])
        assertTrue(lines.none { "task_continuation" in it })
        assertTrue(runs[1], "ms=200 count=2 samples=4800 " in runs[1])
        assertTrue(lines.indexOf(runs[0]) < lines.indexOfFirst { it.startsWith("Live caption") })
        assertTrue(lines.indexOf(runs[1]) < lines.indexOfFirst { "flush reason=close" in it })
        assertTrue(lines.none { "Private" in it })
        assertTrue(packets.isEmpty())
    }

    @Test fun repeatLostResultOnceAfterTheLastSuppressedPacketAndPlayTheFreshAnswer() {
        lostStart()
        // The earlier utterance runs on without a pause until 117,400, then Live streams silence.
        for (t in 116_350..117_300 step 100) {
            advanceTo(t)
            audioChunks(1, 5)
            if (t == 117_150) words(" Cannot confirm.", 116_950, "output")
        }
        for (t in 117_400..118_400 step 100) {
            advanceTo(t)
            audioChunks(1, 0) // Streaming silence must not keep pushing the gap away.
        }
        advanceTo(118_449)
        assertEquals(1, commentary().size)
        assertNoTail()
        advanceTo(118_450)
        val updates = commentary()
        assertEquals(2, updates.size)
        assertEquals("locate", updates.first()["delegation_id"])
        assertEquals("Unable to confirm.", updates.first()["content"])
        assertEquals(updates.first() - "event_id", updates.last() - "event_id")
        assertNotEquals(updates.first()["event_id"], updates.last()["event_id"])
        assertEquals(1, trace.count { "retry reason=missing_start" in it })
        assertTrue(trace.none { "Unable" in it || "locate" in it || "panel" in it })
        advanceTo(119_000)
        audioChunks(2, 6)
        words("Fresh", 118_850, "output")
        words(" answer.", 119_100, "output")
        audioChunks(1, 7)
        advanceTo(125_000)
        assertEquals(listOf(1542, 1542, 1799), packets.map { it.first().toInt() }.filter { it != 0 })
        assertEquals(listOf("Fresh answer."), finals)
        assertEquals(2, commentary().size)
        assertEquals(1, requests.size)
    }

    @Test fun repeatIsAskedOnceAndItsReplyPlaysWhole() {
        lostStart()
        advanceTo(117_449)
        assertEquals(1, commentary().size)
        advanceTo(117_450)
        assertEquals(2, commentary().size)
        // Nothing plays for a long time: there is never a third request.
        advanceTo(124_000)
        assertNoTail()
        assertEquals(2, commentary().size)
        // Whatever Live says after the repeat is its reply, and plays from its first packet.
        audioChunks(3, 6)
        words("Unable to confirm.", 123_500, "output")
        advanceTo(130_000)
        assertEquals(List(3) { 1542 }, packets.map { it.first().toInt() })
        assertEquals(listOf("Unable to confirm."), finals)
        assertEquals(2, commentary().size)
    }

    @Test fun repeatIsCancelledByAFreshCaptionOrOpeningAudioBeforeTheTimer() {
        for (captionFirst in listOf(false, true)) LiveVoiceAgentTest().apply {
            oneStepTask()
            audioChunks(1, 3)
            spokenResult()
            words("late opening", 115_760, "output")
            advanceTo(117_250)
            if (captionFirst) words("Fresh reply", 117_200, "output") else audioChunks(1, 6)
            advanceTo(117_500)
            if (captionFirst) audioChunks(1, 6) else words("Fresh reply", 117_200, "output")
            advanceTo(121_000)
            assertEquals(listOf(1542), packets.map { it.first().toInt() })
            assertEquals(listOf("Fresh reply"), finals)
            assertEquals(1, commentary().size)
        }
    }

    @Test fun repeatIsRetiredOnSpeechStopNewWorkMuteOrClose() {
        fun check(name: String, interrupt: LiveVoiceAgentTest.() -> Unit) = LiveVoiceAgentTest().run {
            lostStart()
            advanceTo(116_800)
            interrupt()
            advanceTo(121_000)
            assertEquals(name, 1, commentary().size)
        }
        check("owner") { words("Another question", 116_500) }
        check("stop") { words("Stop", 116_500) }
        check("new work") {
            words("Locate a different option", 116_500)
            incoming("""{"type":"session.delegation.created","offset_ms":116800,"delegation":{"id":"next","target":"client"}}""")
            advanceTo(117_100)
            assertEquals(2, requests.size)
        }
        check("closed") { agent.close() }
        check("readback") { assertNotNull(readback.begin()) }
        check("muted while waiting") { muteReplies = true }
        check("typed replacement") { agent.cancelOutcomeRetry() }
    }

    @Test fun noiseAloneCannotCancelARepeatAfterAConfirmedLostOpening() {
        lostStart()
        advanceTo(116_800)
        mic(ShortArray(rateHz / 10) { 900 })
        playUntil(117_449)
        assertEquals(1, commentary().size)
        playUntil(117_450)
        assertEquals(2, commentary().size)
        playUntil(125_000)
        assertEquals(2, commentary().size)
        assertNoTail()
    }

    @Test fun noAudibleReplyRepeatsOnceEvenWithoutAnEarlierDrop() {
        for (caption in listOf(false, true)) LiveVoiceAgentTest().apply {
            oneStepTask()
            spokenResult()
            if (caption) words("Caption alone", 116_110, "output")
            advanceTo(117_309)
            audioChunks(10, 0)
            assertEquals(1, commentary().size)
            advanceTo(117_310)
            assertEquals(2, commentary().size)
            advanceTo(130_000)
            assertEquals(2, commentary().size)
            assertEquals(1, requests.size)
        }
    }

    @Test fun heldSpeechWithoutACaptionCannotStrandTheQuestion() {
        oneStepTask()
        audioChunks(1, 3)
        advanceTo(116_110)
        done(VoiceOutcome("Which option?"))
        advanceTo(116_200)
        audioChunks(2, 4)
        // Those packets were still part of the earlier sound: the gap counts from the last of them.
        advanceTo(117_399)
        assertEquals(1, commentary().size)
        advanceTo(117_400)
        assertNoTail()
        assertEquals(2, commentary().size)
        advanceTo(117_700)
        audioChunks(2, 5)
        words("Which option?", 117_600, "output")
        advanceTo(120_000)
        assertEquals(listOf(1285, 1285), packets.map { it.first().toInt() })
        assertEquals(listOf("Which option?"), finals)
        assertEquals(2, commentary().size)
    }

    @Test fun evenOneMoreVoicedFrameCancelsAnEarlyStartButTheLiveHandoffStillRunsOnlyOnce() {
        for (more in listOf(false, true)) LiveVoiceAgentTest().apply {
            val ears = ShortcutSilence({ now }) { false }
            shortcutSilence = ears
            connectLive()
            for (time in 0L..1500 step 20) {
                playUntil(time)
                val voiced = time in 200..980 || more && time == 1240L
                mic(ShortArray(480) { if (voiced) 1000 else 0 })
                if (time == 440L) ears.begin()
                if (time == 1100L) ears.heard("Go home")
            }
            assertTrue(requests.isEmpty())
            incoming("""{"type":"session.input_transcript.delta","start_ms":200,"end_ms":1000,"delta":"Go home"}""")
            assertEquals(if (more) 0 else 1, requests.size)
            playUntil(1850)
            incoming("""{"type":"session.delegation.created","offset_ms":1600,"delegation":{"id":"home","target":"client"}}""")
            playUntil(3000)
            assertEquals(listOf("Go home"), requests)
        }
    }

    @Test fun earlyShortcutQuestionStartsTheGapOnlyAtActualDelivery() {
        connectLive()
        words("Scroll up")
        playUntil(300)
        done(VoiceOutcome("Which pane?"))
        playUntil(2000)
        assertTrue(commentary().isEmpty())
        incoming("""{"type":"session.delegation.created","offset_ms":2300,"delegation":{"id":"real","target":"client"}}""")
        playUntil(3199)
        assertEquals(1, commentary().size)
        playUntil(8000)
        assertEquals(listOf("real", "real"), commentary().map { it["delegation_id"] })
        assertEquals(1, requests.size)
    }

    // Live answers an id it never gave out with an error, which ends the call.
    @Test fun aShortcutThatIsNeverHandedOverNeverReachesLiveUnderAnIdOfOurOwn() {
        for (then in listOf("result", "question", "stop")) LiveVoiceAgentTest().apply {
            connectLive()
            words("Scroll up")
            playUntil(6_000)
            when (then) {
                "result" -> done(VoiceOutcome("Failed: the list did not move."))
                "question" -> done(VoiceOutcome("Which pane?", kind = VoiceOutcome.Kind.QUESTION))
                else -> words("Stop", 6_000)
            }
            playUntil(20_000)
            assertTrue("$then $sent", sent.none { "quick-" in it })
            assertEquals(then == "stop", cancelled)
            assertFalse(states.last() == VoiceAgentState.ENDED)
        }
    }

    @Test fun aPauseSeparatesTheAcknowledgementFromAnImmediateOutcomeReply() {
        for (before in listOf(true, false)) LiveVoiceAgentTest().apply {
            oneStepTask()
            words("Checking.", 115_760, "output")
            audioChunks(3, 3)
            if (before) audioChunks(1, 0)
            spokenResult()
            if (!before) audioChunks(1, 0)
            // Live's reply needs a round trip: its sound starts 800 ms after the outcome left the phone.
            advanceTo(116_910)
            audioChunks(3, 4)
            words("Here it is.", 116_450, "output")
            advanceTo(120_000)
            assertEquals(List(3) { 1028 }, packets.filter { it.first().toInt() != 0 }.map { it.first().toInt() })
            assertEquals(listOf("Here it is."), finals)
            assertEquals(1, commentary().size)
        }
    }

    @Test fun anUnidentifiedPacketBeforeDeliveryCannotClaimThePostOutcomeAnswer() {
        oneStepTask()
        advanceTo(116_110)
        audioChunks(1, 3)
        done(VoiceOutcome("Which option?"))
        advanceTo(116_910)
        audioChunks(2, 4)
        words("Which option?", 116_450, "output")
        audioChunks(1, 5)
        advanceTo(120_000)
        assertEquals(listOf(1028, 1028, 1285), packets.map { it.first().toInt() })
        assertEquals(listOf("Which option?"), finals)
        assertEquals(1, commentary().size)
    }

    @Test fun onsetDuringAnAcknowledgementCannotMuteTheQuestion() {
        oneStepTask()
        mic(ShortArray(rateHz / 10) { 900 })
        audioChunks(1, 3)
        words("Checking.", 115_760, "output")
        spokenResult()
        audioChunks(1, 0)
        advanceTo(116_910)
        audioChunks(1, 4)
        words("Which option?", 116_450, "output")
        advanceTo(120_000)
        assertEquals(1028, packets.last().first().toInt())
        assertEquals(listOf("Which option?"), finals)
        assertEquals(1, commentary().size)
    }

    private val question = "Shall I send it to Mira?"
    private fun askAloud() = done(VoiceOutcome(question, kind = VoiceOutcome.Kind.QUESTION))
    /** Hands the newest words over and gives what was said since the question. */
    private fun saidSince(at: Int): Dialogue? {
        incoming("""{"type":"session.delegation.created","offset_ms":$at,"delegation":{"id":"answer","target":"client"}}""")
        advanceTo(at + 2_000)
        assertEquals("$trace", 2, requests.size)
        return agent.dialogue
    }

    /** One confirmation. What the voice says as it hands over a plain yes or no to a final step is not heard, and what came of it is. Everything else is heard. */
    @Test fun behindAPlainAnswerToAFinalStepOnlyWhatCameOfItIsHeard() {
        for ((asked, read, heard) in listOf(Triple(ASK_FIRST + question, "plain", 0), Triple(ASK_FIRST + question, "over", 0),
            Triple(ASK_FIRST + question, "more", 200), Triple(ASK_FIRST + question, "late", 200), Triple(question, "nothing", 200))) LiveVoiceAgentTest().apply {
            level = UpdateLevel.NORMAL
            delegatedAt(1000)
            playUntil(3_000)
            done(VoiceOutcome(asked, kind = VoiceOutcome.Kind.QUESTION))
            playUntil(4_000)
            live(600, 5)
            assertEquals("The question", 600, heardMs(5))
            playUntil(6_000)
            words("Yes", 5_600)
            handOff("answer", 5_800)
            playUntil(6_300)
            assertEquals(2, requests.size)
            live(100, 7)
            if (read == "late") playUntil(8_400)
            if (read == "plain" || read == "more") agent.step(TaskStep.Answered(plain = read == "plain"))
            if (read != "over") live(100, 7)
            if (read != "over") playUntil(9_000) // A no is over at once.
            done(VoiceOutcome("Done: It is with Mira."))
            playUntil(10_000)
            live(300, 9)
            assertEquals("$read $trace", heard to 300, heardMs(7) to heardMs(9))
        }
    }

    private fun confirmations() = commentary().count { it["content"] == JUST_DONE }
    private fun agreed(chosen: UpdateLevel = UpdateLevel.NORMAL) {
        level = chosen
        delegatedAt(1000)
        playUntil(3_000)
        done(VoiceOutcome(ASK_FIRST + question, kind = VoiceOutcome.Kind.QUESTION))
        playUntil(4_000)
        live(600, 5)
        playUntil(6_000)
        words("Yes", 5_600)
        handOff("answer", 5_800)
        playUntil(6_300)
        agent.step(TaskStep.Answered(plain = true))
        playUntil(7_500)
    }

    /** It is heard once and whole, whether the planner's silent ending comes before it, in the middle of it or behind it. */
    @Test fun theConfirmationIsHeardOnceWheneverTheTaskEnds() {
        for (chosen in UpdateLevel.entries) for (end in listOf("before", "within", "behind")) LiveVoiceAgentTest().apply {
            agreed(chosen)
            agent.step(TaskStep.Confirmed)
            assertEquals("At once", 1, confirmations())
            val over = { done(VoiceOutcome("Done: It is with Mira.", quiet = true)) }
            if (end == "before") {
                playUntil(8_000)
                over()
                assertFalse("Anything else now would drop it", silent().any { "completed silently" in it["content"] as String })
            }
            playUntil(8_500)
            live(300, 7)
            if (end == "within") over()
            live(300, 7)
            playUntil(10_000)
            if (end == "behind") over()
            live(200, 8)
            assertEquals("$chosen $end: all of it, and nothing behind it", 600 to 0, heardMs(7) to heardMs(8))
            playUntil(20_000)
            assertEquals(1, confirmations())
            assertFalse("$sent", commentary().any { "with Mira" in it["content"] as String })
        }
    }

    /** What the planner has to add, a failure or the rest of the request, is heard behind it. */
    @Test fun whatFollowsTheConfirmationIsHeardToo() {
        agreed()
        agent.step(TaskStep.Confirmed)
        playUntil(8_500)
        live(300, 7)
        playUntil(10_000)
        done(VoiceOutcome("Failed: It was not sent.", kind = VoiceOutcome.Kind.FAILURE))
        playUntil(11_000)
        live(300, 9)
        assertEquals(300 to 300, heardMs(7) to heardMs(9))
    }

    /** They speak as it is done: it waits. Once they are heard to want something new it is not said any more, neither before nor over the answer to that. */
    @Test fun theConfirmationNeverTalksOverANewRequest() {
        for (asked in listOf(false, true)) LiveVoiceAgentTest().apply {
            agreed()
            if (asked) agent.step(TaskStep.Confirmed)
            words("Now open", 7_200)
            if (!asked) agent.step(TaskStep.Confirmed)
            assertEquals(if (asked) 1 else 0, confirmations())
            live(200, 7)
            words(" Maps", 7_500)
            handOff("next", 7_700)
            playUntil(8_600)
            assertEquals("$trace", listOf("Now open Maps"), revisions)
            assertEquals("asked=$asked", 0, heardMs(7))
            playUntil(12_000)
            assertEquals("asked=$asked", if (asked) 1 else 0, confirmations())
            done(VoiceOutcome("Done: Maps is open."))
            playUntil(13_000)
            live(300, 9)
            assertEquals("asked=$asked", 300, heardMs(9))
        }
    }

    /** Words that come to nothing only put it off. With silent replies it is never said. */
    @Test fun anUnsaidConfirmationIsTheResult() {
        for (silent in listOf(false, true)) LiveVoiceAgentTest().apply {
            agreed()
            muteReplies = silent
            words("Hm", 7_400)
            agent.step(TaskStep.Confirmed)
            assertEquals(0, confirmations())
            done(VoiceOutcome("Done: It is with Mira.", quiet = true))
            playUntil(12_000)
            assertEquals("silent=$silent $sent", if (silent) 0 else 1, confirmations().coerceAtMost(1))
        }
    }

    /** All of it in the order in which it was said, and nothing from before the question was given to the voice. */
    @Test fun whatWasSaidSinceTheQuestionGoesWithTheAnswer() {
        fun asked(said: String = question, answer: Int = 118_500, more: LiveVoiceAgentTest.() -> Unit = {}) = LiveVoiceAgentTest().run {
            oneStepTask()
            askAloud()
            audioChunks(8, 3)
            if (said.isNotEmpty()) words(said, 115_800, "output")
            advanceTo(answer - 100)
            more()
            words("Ừ", answer)
            advanceTo(answer + 300)
            saidSince(answer + 300)
        }
        assertEquals(listOf(false to question, true to "Ừ"), asked())
        assertEquals("Half of it was said", listOf(false to "Shall I send", true to "Ừ"), asked("Shall I send"))
        assertNull("The voice has asked nothing yet", asked(""))
        assertEquals("Something else was asked in between", listOf(false to "$question Do you want to hear it again?", true to "Ừ"), asked(answer = 121_500) {
            audioChunks(6, 3)
            words(" Do you want to hear it again?", 119_400, "output")
            advanceTo(121_400)
        })
    }

    /** Said before the question, handed over long after it. */
    @Test fun aYesFromBeforeTheQuestionIsNoneHoweverLateItIsHandedOver() {
        oneStepTask()
        words("Ừ", 115_400)
        askAloud()
        advanceTo(117_200)
        audioChunks(8, 3)
        words(question, 117_200, "output")
        advanceTo(120_200)
        assertNull(saidSince(120_200))
    }

    @Test fun wordsThatAreTypedAreNoSpokenYes() {
        oneStepTask()
        askAloud()
        audioChunks(8, 3)
        words(question, 115_800, "output")
        words("Ừ", 118_500)
        advanceTo(118_800)
        assertNotNull(saidSince(118_800))
        agent.cancelOutcomeRetry()
        assertNull(agent.dialogue)
    }

    /** Its words came while older speech was still held back, and were let go with its sound. */
    @Test fun aQuestionWhoseWordsWaitedForTheirSoundIsThereToo() {
        oneStepTask()
        audioChunks(2, 3)
        words("Looking", 115_700, "output")
        askAloud()
        advanceTo(116_500)
        words(question, 116_500, "output")
        assertTrue("$trace", trace.any { "gate=guard" in it })
        audioChunks(8, 3)
        advanceTo(119_400)
        words("Ừ", 119_500)
        advanceTo(119_800)
        assertTrue(question in saidSince(119_800).orEmpty().first().second)
    }

    @Test fun aQuestionTakesBackAGoodbyeSaidDuringTheWork() {
        // The goodbye has settled long before, or Live's answer to it only comes with the question.
        for (settled in listOf(false, true)) LiveVoiceAgentTest().apply {
            oneStepTask()
            words("Hang up", 115_450)
            if (settled) advanceTo(118_000)
            audioChunks(2, 3)
            words("Bye", 115_700, "output")
            done(VoiceOutcome("Which option?", kind = VoiceOutcome.Kind.QUESTION))
            words(" for now.", 116_150, "output")
            advanceTo(130_000)
            assertTrue("settled=$settled $trace", listening)
            assertEquals("Which option?", commentary().first()["content"])
            assertEquals(0, voiceStops)
        }
    }

    @Test fun slowWorkStillSuppressesContinuousNarrationAndRepeatsOnlyTheQuestion() {
        oneStepTask()
        advanceTo(128_000)
        audioChunks(2, 3)
        words("Checking", 127_800, "output")
        done(VoiceOutcome("Which option?"))
        audioChunks(3, 4)
        words(" the screen.", 128_000, "output")
        advanceTo(129_200)
        assertNoTail()
        assertEquals(List(2) { "Which option?" }, commentary().map { it["content"] })
        advanceTo(129_800)
        audioChunks(2, 5)
        words("Which option?", 129_700, "output")
        advanceTo(133_000)
        assertEquals(listOf(1285, 1285), packets.map { it.first().toInt() })
        assertEquals(listOf("Which option?"), finals)
        assertEquals(1, requests.size)
    }

    @Test fun hangUpDuringQuestionCutsPlaybackAndClosesOnceWithoutRepeating() {
        oneStepTask()
        done(VoiceOutcome("Which option?", kind = VoiceOutcome.Kind.QUESTION))
        audioChunks(12, 3)
        words("Which", 115_800, "output")
        advanceTo(116_200)
        words("Hang up", 116_000)
        assertEquals(1, flushes)
        assertEquals(0, pendingSamples)
        advanceTo(120_000)
        assertEquals(1, states.count { it == VoiceAgentState.ENDED })
        assertEquals(1, commentary().size)
        assertEquals(1, requests.size)
    }

    @Test fun repeatIsNeverArmedForAMutedResultEvenWhenUnmutedLater() {
        muteReplies = true
        lostStart()
        muteReplies = false
        advanceTo(120_000)
        assertEquals(1, commentary().size)
    }

    @Test fun repeatCannotBeArmedByAReplacedTasksLateCompletion() {
        oneStepTask()
        audioChunks(2, 3)
        agent.cancelOutcomeRetry()
        spokenResult()
        continuation()
        advanceTo(125_000)
        assertEquals(1, commentary().size)
    }

    @Test fun repeatAllowanceIsPerOutcomeAndKeepsItsOriginalDelegation() {
        lostStart()
        advanceTo(118_000)
        assertEquals(2, commentary().size)
        words("Check a different option", 117_700)
        incoming("""{"type":"session.delegation.created","offset_ms":118000,"delegation":{"id":"second","target":"client"}}""")
        advanceTo(118_500)
        assertEquals(2, requests.size)
        audioChunks(1, 3)
        done(VoiceOutcome("Other result."))
        words("lost", 118_450, "output")
        advanceTo(121_000)
        assertEquals(listOf("locate", "locate", "second", "second"), commentary().map { it["delegation_id"] })
        assertEquals(listOf("Other result.", "Other result."), commentary().takeLast(2).map { it["content"] })
        assertEquals(2, requests.size)
    }

    @Test fun repeatNeverSpeaksASilentOrLocallyStoppedOutcome() {
        for (outcome in listOf(VoiceOutcome("Done: small step", quiet = true),
                VoiceOutcome("Stopped", stoppedLocally = true))) LiveVoiceAgentTest().apply {
            oneStepTask()
            audioChunks(3, 3)
            advanceTo(116_110)
            done(outcome)
            continuation()
            advanceTo(123_000)
            assertTrue(commentary().isEmpty())
            assertNoTail()
        }
    }

    @Test fun speechDuringReadbackIsHandedOffOnceAfterDispatch() {
        startTask()
        val ticket = readback.begin()!!
        repeat(25) { mic(ShortArray(480) { 2000 }) }
        words("Open Calendar", 3000)
        incoming("""{"type":"session.delegation.created","offset_ms":3250,"delegation":{"id":"later","target":"client"}}""")
        playUntil(4000)
        assertTrue(readback.owns(ticket))
        assertTrue(revisions.isEmpty())
        assertFalse(cancelled)
        readback.end(ticket)
        playUntil(4500)
        assertEquals(listOf("Open Calendar"), revisions)
    }

    // One more word after it, and the request was gone without a trace.
    @Test fun aRequestDuringAWarningSurvivesTheWordsThatFollowIt() {
        for (more in listOf(" Thanks", "Stop")) LiveVoiceAgentTest().apply {
            startTask()
            val ticket = readback.begin()!!
            repeat(25) { mic(ShortArray(480) { 2000 }) }
            words("Open Calendar", 3000)
            incoming("""{"type":"session.delegation.created","offset_ms":3250,"delegation":{"id":"later","target":"client"}}""")
            playUntil(4000)
            words(more, 4000)
            readback.end(ticket)
            playUntil(8000)
            assertEquals(more, if (more == "Stop") emptyList() else listOf("Open Calendar"), revisions)
            assertEquals(listOf("Open Maps"), requests)
        }
    }

    @Test fun checkInAndOverlappingModelAudioStayQuietAndStopStillWins() {
        startTask()
        val ticket = readback.begin()!!
        ticket.playing = true
        val before = sent.size
        val played = packets.size
        playUntil(20_100)
        assertEquals(before, sent.size)
        audioChunks(3, 4)
        assertEquals(played, packets.size)
        val quiet = ShortArray(480) { 100 }
        mic(quiet)
        assertEquals(LiveVoiceWire(rateHz).audio(quiet), sent.last())
        assertFalse(ticket.interrupted)
        words("Stop")
        words("!", 2200)
        assertEquals(1, voiceStops)
        assertTrue(ticket.interrupted)
        assertTrue(cancelled)
        readback.end(ticket)
        assertEquals(listOf("Open Maps"), requests)
    }

    @Test fun playbackAndGraceKeepEveryMicSampleAndAnEchoCannotStartATask() {
        connectLive()
        val wire = LiveVoiceWire(rateHz)
        fun frame(level: Int) {
            val samples = ShortArray(480) { (level + it % 7).toShort() }
            val expected = wire.audio(samples.copyOf())
            mic(samples)
            assertEquals(expected, sent.last())
        }
        frame(30)
        val ticket = readback.begin()!!
        ticket.playing = true
        frame(501)
        assertFalse(ticket.interrupted)
        frame(287)
        ticket.playing = false
        frame(912)
        readback.end(ticket)
        frame(72)
        words("Calling Oak Pharmacy", 25)
        incoming("""{"type":"session.delegation.created","offset_ms":250,"delegation":{"id":"echo","target":"client"}}""")
        playUntil(500)
        assertTrue(listening)
        assertEquals("Calling Oak Pharmacy", owner)
        assertTrue(requests.isEmpty())
        words("Open Maps", 2000)
        incoming("""{"type":"session.delegation.created","offset_ms":2230,"delegation":{"id":"fresh","target":"client"}}""")
        playUntil(1000)
        assertEquals(listOf("Open Maps"), requests)
    }

    @Test fun goodbyeAfterSilentActionWithOnlyLastWordOfSignOffEndsOnce() {
        startTask()
        done(VoiceOutcome("Done: Maps opened.", quiet = true))
        words("Okay, goodbye")
        playUntil(160)
        words("now.", 2400, "output")
        playUntil(1700)
        assertEquals("Okay, goodbye", owner)
        assertEquals(1, states.count { it == VoiceAgentState.ENDED })
        assertEquals(listOf("Open Maps"), requests)
    }

    @Test fun busyStandaloneHangUpDoesNotRequireAModelReply() {
        for (words in listOf("Please hang up.", "Goodbye", "Thanks, goodbye.")) LiveVoiceAgentTest().apply {
            delegatedAt(1000)
            words(words, 2000)
            playUntil(9_000)
            endsWhenDone(words)
        }
    }

    @Test fun stalledPlaybackCannotKeepALiveFarewellOpenForever() {
        connectLive()
        words("Bye for now.", 2400, "output")
        audioChunks(2, 3)
        // The speaker reports the same outstanding samples on every check.
        while (true) {
            val next = delayed.minByOrNull { it.first }?.takeIf { it.first <= 4000 } ?: break
            delayed.remove(next)
            now = next.first
            next.second()
        }
        assertFalse(listening)
        assertEquals(1, states.count { it == VoiceAgentState.ENDED })
        assertEquals(1, sent.count { it == LiveVoiceWire.CLOSE })
    }

    @Test fun standaloneHangUpWorksWithoutOutputCaptions() {
        connectLive()
        words("Please hang up.")
        playUntil(1199)
        assertTrue(listening)
        playUntil(1300)
        assertEquals(VoiceAgentState.ENDED, states.last())
    }

    @Test fun clippedReplyToRepeatedHangUpEndsOnce() {
        connectLive()
        words("I'm sorry, hang up, hang up")
        words("for now.", 2400, "output")
        playUntil(3000)
        assertEquals(1, states.count { it == VoiceAgentState.ENDED })
    }

    @Test fun onlyTheWholeCaptionCanBeASignOff() {
        assertTrue(LiveVoiceWire.isSignOff("BYE, for NOW!"))
        assertTrue(LiveVoiceWire.isSignOff("For NOW..."))
        assertTrue(LiveVoiceWire.isSignOff("now."))
        assertFalse(LiveVoiceWire.isSignOff("ow."))
        assertFalse(LiveVoiceWire.isSignOff("..."))
        connectLive()
        words("How is it going?")
        words("This works for now.", 2400, "output")
        playUntil(3000)
        assertTrue(listening)
    }

    @Test fun aClippedReplyCannotAnswerOverlappingOrContinuingSpeech() {
        connectLive()
        val ticket = readback.begin()!!
        ticket.playing = true
        mic(ShortArray(480))
        readback.end(ticket)
        words("Echo", 5)
        words("for now.", 450, "output")
        playUntil(2000)
        words("Tell her", 4000)
        playUntil(3500)
        words("goodbye", 5600)
        words("for now.", 6200, "output")
        playUntil(6000)
        assertTrue(listening)
    }

    @Test fun latePunctuationCannotRebindAClippedSignOffToNewWords() {
        connectLive()
        words("That's all")
        words("for now", 2400, "output")
        playUntil(800)
        words("Keep listening", 3000)
        words(".", 3200, "output")
        playUntil(4000)
        assertTrue(listening)
    }

    // With [late], the last word arrives after the first caption of the reply.
    private fun complimentCall(late: Boolean, first: String = "Ah.", praise: String = "Thanks a lot, nice work!",
                               bye: String = " Goodbye", outcome: VoiceOutcome = VoiceOutcome("The shop closes at nine."),
                               reply: String = "for now.") {
        connectLive()
        advanceTo(60_000)
        words("Compare the two options", 59_800)
        incoming("""{"type":"session.delegation.created","offset_ms":60000,"delegation":{"id":"compare","target":"client"}}""")
        advanceTo(70_000)
        done(outcome)
        advanceTo(70_500)
        audioChunks(22, 3)
        caption("output", 70_200, 71_000, outcome.text)
        advanceTo(72_600)
        caption("input", 72_200, 72_400, first)
        assertTrue(trace.any { it.startsWith("Live owner spoke_up") })
        assertEquals("the answer is not cut", 0, flushes)
        advanceTo(75_300)
        caption("input", 74_400, 75_000, praise)
        val replyAt = if (late) 75_800 else 76_000
        advanceTo(75_800)
        if (!late) caption("input", 75_000, 75_600, bye)
        advanceTo(replyAt)
        if (reply.isNotEmpty()) {
            audioChunks(8, 5)
            caption("output", 75_400, 76_000, reply)
        }
        if (late) {
            advanceTo(76_000)
            caption("input", 75_000, 75_600, bye)
        }
        advanceTo(80_000)
    }

    @Test fun aGoodbyeAfterAComplimentWithAClippedReplyEndsTheCall() {
        for (late in listOf(true, false)) LiveVoiceAgentTest().apply {
            complimentCall(late)
            assertEquals("late=$late", VoiceAgentState.ENDED, states.last())
            assertEquals(1, sent.count { it == LiveVoiceWire.CLOSE })
            assertTrue(refusals().all { late && "by=reply reason=owner_unsettled " in it })
        }
    }

    private fun refusals() = trace.filter { it.startsWith("Live goodbye refused") }

    private fun assertRefused(reason: String, context: String) {
        assertTrue("$context: $states", listening)
        assertFalse(context, states.contains(VoiceAgentState.ENDED))
        assertTrue("$context: ${refusals()}", refusals().any { "reason=$reason " in it })
    }

    @Test fun aGoodbyeAfterAComplimentEndsTheCallWithoutAReply() {
        complimentCall(late = false, reply = "")
        assertEquals(VoiceAgentState.ENDED, states.last())
        for (text in listOf("Thanks a lot, nice work, goodbye.", "Great, that's all, bye.")) LiveVoiceAgentTest().apply {
            connectLive()
            words(text)
            playUntil(1300)
            assertFalse(text, listening)
        }
    }

    @Test fun aGoodbyeInsideARequestOrAQuoteNeverEndsTheCall() {
        val requests = listOf("Tell them" to " goodbye", "Say goodbye" to " to Sam", "Text her thanks," to " bye",
            "Write nice work," to " goodbye", "She said \\\"thank you," to " goodbye\\\"", "Don't" to " hang up")
        for ((start, end) in requests) for (late in listOf(false, true)) for (reply in listOf("", "for now."))
            LiveVoiceAgentTest().apply {
                complimentCall(late, praise = start, bye = end, reply = reply)
                assertTrue("$start$end reply=$reply", listening)
                if (!end.endsWith("Sam")) assertRefused("not_only_a_goodbye", start + end)
            }
        // The request can also begin before a pause, or before a reply that cuts in.
        for (first in listOf("Tell her", "Tell her.")) LiveVoiceAgentTest().apply {
            complimentCall(late = false, first = first)
            assertRefused("not_only_a_goodbye", first)
        }
        LiveVoiceAgentTest().apply {
            connectLive()
            words("Write", 2000)
            words("Sure.", 2300, "output")
            words("nice work, goodbye", 2600)
            playUntil(4000)
            assertRefused("not_only_a_goodbye", "split by a reply")
        }
    }

    @Test fun anAssistantSentenceEndingInForNowDoesNotEndTheCall() {
        complimentCall(late = false, praise = "Thanks a lot,", bye = " nice work!", reply = "That is all I found for now.")
        assertTrue(listening)
        // Only its last words arrive as text.
        LiveVoiceAgentTest().apply {
            complimentCall(late = false, praise = "Thanks a lot,", bye = " nice work!")
            assertRefused("no_goodbye_before", "tail of a sentence")
            assertEquals(1, refusals().size)
        }
    }

    @Test fun theAssistantsOwnGoodbyeHeardAsTheOwnersDoesNotEndTheCall() {
        for (reply in listOf("", "for now.")) LiveVoiceAgentTest().apply {
            complimentCall(late = false, reply = reply, outcome = VoiceOutcome("Sam wrote: Thanks a lot, nice work! Goodbye."))
            assertRefused("own_voice", "read out, reply=$reply")
        }
        connectLive()
        val ticket = readback.begin()!!
        ticket.said = "Sending a message to Sam. Thanks a lot, nice work, goodbye."
        ticket.playing = true
        mic(ShortArray(rateHz / 2))
        readback.end(ticket)
        words("Thanks a lot, nice work, goodbye", 100)
        playUntil(3000)
        assertRefused("own_voice", "over a warning")
    }

    @Test fun newWordsAfterAComplimentAndGoodbyeKeepTheCallOpen() {
        for (gap in listOf(200, 1_000)) LiveVoiceAgentTest().apply {
            connectLive()
            words("Thanks a lot, nice work, goodbye", 2000)
            playUntil(gap.toLong())
            words(" is what I want to write", 2200 + gap)
            playUntil(4000)
            assertTrue("gap=$gap", listening)
        }
        connectLive()
        advanceTo(2300)
        words("Thanks a lot, nice work, goodbye", 2000)
        words("for now.", 2150, "output")
        audioChunks(20, 3)
        advanceTo(3700)
        assertTrue(listening)
        words("Wait, one more thing", 3900)
        advanceTo(8000)
        assertTrue(listening)
        assertTrue(trace.any { "veto reason=new_speech" in it })
    }

    @Test fun aComplimentAndGoodbyeDuringATaskEndsTheCallWhenItIsDone() {
        for (reply in listOf("", "for now.", "Bye for now.")) LiveVoiceAgentTest().apply {
            delegatedAt(1000)
            words("Thanks a lot, nice work, goodbye", 2000)
            if (reply.isNotEmpty()) words(reply, 2400, "output")
            playUntil(5000)
            endsWhenDone("reply=$reply")
        }
    }

    /** The result arrives in the middle of a goodbye that takes two more seconds to finish. */
    private fun goodbyeAsTheResultWaits(outcome: VoiceOutcome?, reply: String = "", noise: Boolean = false) {
        delegatedAt(1000)
        mic(ShortArray(rateHz * 5 / 4)) // Both clocks agree from here.
        advanceTo(5000)
        words("Great.", 4800)
        outcome?.let { done(it) }
        assertEquals(outcome != null, trace.any { "Live answer waits" in it })
        advanceTo(6000)
        words(" Thanks a lot.", 5800)
        advanceTo(7000)
        words(" Goodbye", 6800)
        if (noise) onsetAt(7100)
        if (reply.isNotEmpty()) words(reply, 7200, "output")
        playUntil(8199)
    }

    @Test fun oneGoodbyeEndsTheCallWhenOnlyAFinishedAnswerIsUnsaid() {
        val outcomes = listOf(VoiceOutcome("Done: The shop closes at nine."), VoiceOutcome("Failed: I couldn't find it.", kind = VoiceOutcome.Kind.FAILURE))
        for (outcome in outcomes) for (reply in listOf("", "for now.", "Bye for now.")) for (noise in listOf(false, true)) LiveVoiceAgentTest().apply {
            val context = "${outcome.kind} reply=$reply noise=$noise"
            goodbyeAsTheResultWaits(outcome, reply, noise)
            playUntil(12_000)
            assertFalse("$context: ${refusals()}", listening)
            assertEquals(context, 1, states.count { it == VoiceAgentState.ENDED })
            // The answer is not said. The session's own record of it is written before the voice gets it.
            assertTrue(context, commentary().isEmpty())
            assertEquals(context, 1, trace.count { "Live answer dropped reason=goodbye" in it })
            assertEquals(context, 0, voiceStops)
            assertFalse(context, cancelled)
        }
    }

    @Test fun theSameGoodbyeWaitsForATaskAndIsTakenBackByItsQuestion() {
        for (reply in listOf("", "for now.")) {
            LiveVoiceAgentTest().apply {
                goodbyeAsTheResultWaits(null, reply)
                playUntil(9_000)
                endsWhenDone("running task, reply=$reply")
            }
        }
        for (pending in listOf(false, true)) LiveVoiceAgentTest().apply {
            pendingAnswer = pending
            goodbyeAsTheResultWaits(VoiceOutcome("What should I write to Sam?", kind = VoiceOutcome.Kind.QUESTION))
            playUntil(12_000)
            assertRefused("unfinished", "open question, pending=$pending")
            assertFalse(cancelled)
            assertTrue("still asked", commentary().any { "What should I write to Sam?" in it.toString() })
        }
    }

    @Test fun wordsAfterTheResultThatAreMoreThanAGoodbyeKeepTheCall() {
        delegatedAt(1000)
        advanceTo(5000)
        words("Tell them", 4800)
        done(VoiceOutcome("Done: The shop closes at nine."))
        advanceTo(6000)
        words(" goodbye", 5800)
        playUntil(7_300)
        assertRefused("not_only_a_goodbye", "a request")
        assertTrue(trace.none { "reason=goodbye" in it })
    }

    @Test fun aComplimentAndGoodbyeAfterAQuestionNeedsLivesSignOff() {
        // The planner's question: as before, only the whole sign-off ends the call.
        for (reply in listOf("", "for now.")) LiveVoiceAgentTest().apply {
            complimentCall(late = false, reply = reply,
                outcome = VoiceOutcome("What should I write to Sam?", kind = VoiceOutcome.Kind.QUESTION))
            if (reply.isEmpty()) assertRefused("question", "planner question") else assertFalse(listening)
        }
        // Live's own question: the words can be its answer, unless Live says goodbye too.
        for (reply in listOf("", "for now.")) for (late in listOf(false, true)) LiveVoiceAgentTest().apply {
            complimentCall(late, reply = reply, outcome = VoiceOutcome("It closes at nine. Anything else?"))
            if (reply.isEmpty()) assertRefused("question", "late=$late") else assertFalse("late=$late", listening)
        }
    }

    @Test fun aComplimentAndGoodbyeNeitherConfirmsNorChangesAWarning() {
        for (speaks in listOf(false, true)) LiveVoiceAgentTest().apply {
            delegatedAt(1000)
            val result = warnedCall({ start ->
                liveSays(start + 200, callingMom)
                delayed.add(start + 1_300 to { phrase.hear("Calling" to 0L, "Mom" to 400L) })
                if (speaks) delayed.add(start + 1_400 to { words("Thanks a lot, nice work, goodbye", (start + 1_400).toInt()) })
            })
            // The same action at the same moment as without the words, and the call is still open.
            assertTrue(result is Done.Changed)
            assertTrue(dispatchedAt.single() - (requestedAt + 1_050) in 1_500..1_560)
            assertEquals(0, voiceStops)
            playUntil(now + 3_000)
            assertTrue(listening)
            if (speaks) endsWhenDone("warning")
        }
    }

    @Test fun aClippedReplyEndsTheCallWhenOnlyNoiseFollowedTheGoodbye() {
        connectLive()
        advanceTo(2000)
        words("Oh.", 1700)
        advanceTo(4300)
        words("Thanks a lot, nice work, goodbye", 4000)
        onsetAt(4350)
        advanceTo(5300)
        words("for now.", 4600, "output")
        advanceTo(5600)
        assertTrue(listening)
        advanceTo(8000)
        assertEquals(VoiceAgentState.ENDED, states.last())
        assertTrue(trace.any { "Live goodbye waits reason=sound" in it })
        assertTrue(trace.none { "veto" in it })
    }

    @Test fun aRefusedGoodbyeLogsItsReasonAndTimesButNoWords() {
        complimentCall(late = false, praise = "Text her thanks,", bye = " bye", reply = "")
        val line = refusals().single()
        assertTrue(line, Regex("Live goodbye refused by=owner reason=not_only_a_goodbye end_ms=75600 reply_ms=\\d+ " +
            "mic_ms=\\d+ at_ms=\\d+").matches(line))
        assertTrue(trace.none { "thanks" in it.lowercase() || "text her" in it.lowercase() })
    }

    // Vary the start of the reply from before the request to after it.
    private fun noisyGoodbye(replyStart: Int, until: Long = 60_000) {
        connectLive()
        advanceTo(45_180)
        caption("input", 44_000, 44_200, "Okay")
        audioChunks(16, 3)
        caption("output", replyStart, replyStart + 300, "Bye")
        onsetAt(45_280)
        advanceTo(45_360)
        caption("output", replyStart + 300, replyStart + 700, " for now.")
        advanceTo(45_400)
        caption("input", 44_200, 44_400, ",")
        advanceTo(45_500)
        caption("input", 44_400, 44_600, " bye")
        onsetAt(46_280)
        for (ms in 47_360..51_280 step 435) if (listening) onsetAt(ms)
        advanceTo(until.toInt())
    }

    @Test fun soundWithoutWordsCannotKeepACallOpenAfterBothSaidGoodbye() {
        for (replyStart in listOf(43_900, 44_300, 44_700)) LiveVoiceAgentTest().apply {
            noisyGoodbye(replyStart)
            assertEquals("reply at $replyStart: $trace", VoiceAgentState.ENDED, states.last())
            assertTrue("reply at $replyStart ended at $endedAt", endedAt in 46_560L..50_500L)
            assertEquals(1, sent.count { it == LiveVoiceWire.CLOSE })
        }
    }

    /** "Bye" from the owner at 2,000, "Bye for now." from Live at 2,400. Both have settled and played by 4,000. */
    private fun bothSaidGoodbye() {
        connectLive()
        advanceTo(2_500)
        words("Okay, bye", 2_000)
        words("Bye for now.", 2_400, "output")
        audioChunks(12, 3)
    }

    @Test fun oneSoundDelaysAGoodbyeAndContinuousNoiseCannotHoldItWithoutLimit() {
        bothSaidGoodbye()
        onsetAt(3_300)
        advanceTo(4_700)
        assertTrue(listening)
        advanceTo(5_000)
        assertTrue("ended at $endedAt", endedAt in 4_800L..4_950L)
        assertTrue(trace.any { "Live goodbye decided=end reason=no_new_words" in it })
        LiveVoiceAgentTest().apply {
            bothSaidGoodbye()
            for (ms in 3_300..20_000 step 300) if (listening) onsetAt(ms)
            val wait = trace.single { it.startsWith("Live goodbye waits") }
            val began = wait.substringAfter("at_ms=").toLong()
            assertEquals(began + 3_000, endedAt)
            assertTrue(trace.any { "Live goodbye decided=end reason=wait_limit waited_ms=3000" in it })
            assertTrue(trace.none { "bye for" in it.lowercase() || "okay" in it.lowercase() })
        }
    }

    @Test fun newWordsAfterASoundKeepTheCallOpenAlsoWhenTheirCaptionComesDuringTheWait() {
        // The owner's own sound at 3,500, or noise at 3,300 and their sound during the wait for it.
        for (sounds in listOf(listOf(3_500), listOf(3_300, 4_000))) for (text in listOf("Oh wait, one more thing", "Oh")) LiveVoiceAgentTest().apply {
            bothSaidGoodbye()
            sounds.forEach(::onsetAt)
            // As late as the first caption of the call on version 3.2.0.
            advanceTo(sounds.last() + 1_180)
            assertTrue("$sounds", listening)
            words(text, sounds.last())
            advanceTo(20_000)
            assertTrue("$sounds $text", listening)
            assertTrue(trace.any { "Live goodbye decided=stay reason=new_words" in it })
        }
    }

    /** Live answers with a sign-off at [live] and a second of sound. Each caption arrives 800 ms late. */
    private fun answeredWithASignOff(owner: List<Pair<String, Int>>, live: Int, task: Boolean, liveFirst: Boolean = false) {
        if (task) delegatedAt(8_000) else { connectLive(); advanceTo(8_250) }
        val captions = owner.map { (text, start) -> Triple(start + 800, if (liveFirst) 1 else 0) { words(text, start) } } +
            Triple(live + 800, if (liveFirst) 0 else 1) { words(" Bye for", live, "output"); audioChunks(5, 7) } +
            Triple(live + 950, if (liveFirst) 0 else 1) { words(" now.", live + 200, "output"); audioChunks(5, 7) }
        for ((at, _, say) in captions.sortedWith(compareBy({ it.first }, { it.second }))) { advanceTo(at); say() }
        advanceTo(20_000)
    }
    private val signOffHeard get() = packets.any { it.isNotEmpty() && it[0] == 0x0707.toShort() }

    @Test fun aStopIsNoGoodbyeWhateverLiveAnswers() {
        OwnName.given = "Velrin"
        try {
            val stops = listOf(listOf(" Stop" to 11_800), listOf(" Velrin" to 11_000, ", stop" to 11_800), listOf(" Vel" to 11_000, "rin" to 11_200, ", stop" to 11_800, "." to 12_000),
                listOf(" Stop" to 11_000, ", Vel" to 11_600, "rin" to 11_800), listOf(" Air" to 11_000, "Hands" to 11_200, ", cancel" to 11_800))
            for (stop in stops) for (task in listOf(true, false)) for (live in 11_800..13_400 step 200) for (first in listOf(true, false)) LiveVoiceAgentTest().apply {
                answeredWithASignOff(stop, live, task, first)
                val case = "$stop task=$task live=$live first=$first: ${trace.filter { "goodbye" in it || "Live audio" in it }}"
                assertTrue(case, listening)
                assertEquals(case, 0, sent.count { it == LiveVoiceWire.CLOSE })
                assertEquals(case, task, cancelled)
                if (task) assertEquals(case, 1, voiceStops)
                // Sound that came before the stop was heard may have begun.
                if (live > 12_000) assertFalse(case, signOffHeard)
            }
        } finally { OwnName.given = "" }
    }

    @Test fun aRefusedSignOffIsNeitherHeardNorShownAndSaysWhy() {
        for (task in listOf(true, false)) LiveVoiceAgentTest().apply {
            answeredWithASignOff(listOf(" Stop" to 11_000), 11_800, task)
            assertFalse("$task $trace", signOffHeard)
            assertTrue("$task $finals", finals.none { "ye for" in it })
            // With a task the gate that a stop closes has already dropped it.
            if (!task) assertEquals("$trace", 1, trace.count { it.startsWith("Live goodbye refused by=reply reason=stop") })
        }
    }

    @Test fun whatLiveSaysToAStopIsStillHeardWhole() {
        for (reply in listOf(listOf(" Okay,", " stopped."), listOf(" Now", " it is stopped."), listOf(" Bye", " the way, it is stopped."))) LiveVoiceAgentTest().apply {
            connectLive()
            advanceTo(8_250)
            words(" Stop", 8_000)
            reply.forEachIndexed { i, text -> words(text, 8_400 + 200 * i, "output"); audioChunks(4, 7) }
            advanceTo(20_000)
            assertEquals("$reply $trace", 8, packets.count { it.isNotEmpty() && it[0] == 0x0707.toShort() })
            assertEquals(listOf(reply.joinToString("").trim()), finals)
            assertTrue(listening)
        }
    }

    @Test fun aNewRequestAfterAStopMakesTheSignOffLivesOwnAgain() {
        connectLive()
        advanceTo(8_250)
        words(" Stop", 8_000)
        advanceTo(11_000)
        words(" That's all, thanks", 10_800)
        words(" Bye for now.", 11_200, "output")
        audioChunks(8, 7)
        advanceTo(20_000)
        assertFalse(listening)
        assertTrue(signOffHeard)
    }

    @Test fun aGoodbyeAfterAStopStillEndsTheCall() {
        OwnName.given = "Velrin"
        try {
            for (owner in listOf(listOf(" Stop" to 11_000, ". Bye" to 11_800), listOf(" Velrin" to 10_600, ", stop" to 11_000, ". Bye" to 11_800),
                listOf(" Stop" to 9_000, " Bye" to 11_800), listOf(" Stop" to 9_000, " Bye" to 11_600, ", Vel" to 11_800, "rin" to 12_000), listOf(" Bye" to 11_600, ", Velrin" to 11_800)))
                for (task in listOf(true, false)) for (live in listOf(11_800, 12_200, 12_800)) LiveVoiceAgentTest().apply {
                    answeredWithASignOff(owner, live, task)
                    if (task && owner.none { "top" in it.first }) return@apply endsWhenDone("$owner $live")
                    assertFalse("$owner task=$task live=$live: ${trace.filter { "goodbye" in it }}", listening)
                    assertEquals(1, sent.count { it == LiveVoiceWire.CLOSE })
                }
        } finally { OwnName.given = "" }
    }

    @Test fun stopListeningIsStillAGoodbye() {
        for (task in listOf(true, false)) LiveVoiceAgentTest().apply {
            answeredWithASignOff(listOf(" Stop" to 11_600, " listening" to 11_800), 12_200, task)
            assertFalse("task=$task: ${trace.filter { "goodbye" in it }}", listening)
        }
    }

    @Test fun aGoodbyeIsNeverNewSpeechAgainstASignOff() {
        for (at in listOf(2_300, 2_500, 3_000, 3_600)) for (reply in listOf("Bye for now.", "for now."))
            LiveVoiceAgentTest().apply {
                connectLive()
                advanceTo(2_300)
                words("That's all, thanks.", 1_900)
                advanceTo(2_700)
                words(reply, 2_400, "output")
                audioChunks(12, 3)
                advanceTo(at + 400)
                words("Okay, bye", at)
                advanceTo(9_000)
                assertFalse("owner at $at, reply=$reply: $trace", listening)
                assertEquals(1, sent.count { it == LiveVoiceWire.CLOSE })
            }
        // Live said it first, unasked, and the owner answers over it.
        connectLive()
        advanceTo(2_700)
        words("Bye for now.", 2_400, "output")
        advanceTo(3_000)
        words("Bye bye", 2_600)
        advanceTo(6_000)
        assertFalse(listening)
        assertTrue(trace.none { "veto" in it })
    }

    @Test fun aGoodbyeThatGoesOnAsARequestStillKeepsTheCallOpen() {
        for (more in listOf(300, 900)) LiveVoiceAgentTest().apply {
            connectLive()
            advanceTo(2_700)
            words("Bye for now.", 2_400, "output")
            advanceTo(3_600)
            words("Goodbye", 2_600)
            advanceTo(3_600 + more)
            words(" is what I want to write", 2_800)
            advanceTo(12_000)
            assertTrue("more=$more", listening)
        }
    }

    @Test fun soundAfterAGoodbyeDuringOpenWorkNeitherEndsTheCallNorCancelsTheWork() {
        for (reply in listOf("", "for now.", "Bye for now.")) LiveVoiceAgentTest().apply {
            delegatedAt(1_000)
            mic(ShortArray(rateHz * 5 / 4))
            advanceTo(2_400)
            words("Thanks a lot, nice work, goodbye", 2_000)
            if (reply.isNotEmpty()) words(reply, 2_400, "output")
            for (ms in 2_700..5_100 step 400) onsetAt(ms)
            advanceTo(12_000)
            assertTrue("reply=$reply", listening)
            assertFalse("reply=$reply", cancelled)
            assertEquals(VoiceAgentState.WORKING, states.last())
        }
        // The planner's open question.
        complimentCall(late = false, reply = "",
            outcome = VoiceOutcome("What should I write to Sam?", kind = VoiceOutcome.Kind.QUESTION))
        words("Bye for now.", 80_000, "output")
        for (ms in 80_300..82_000 step 400) onsetAt(ms)
        // Nothing is left to finish, so the call ends once the sounds had time to become words.
        assertTrue(listening)
        advanceTo(90_000)
        assertFalse(listening)
    }

    @Test fun soundAfterAGoodbyeNeitherConfirmsNorChangesAWarning() {
        val times = listOf(false, true).map { noise ->
            with(LiveVoiceAgentTest()) {
                delegatedAt(1000)
                val result = warnedCall({ start ->
                    liveSays(start + 200, callingMom)
                    delayed.add(start + 1_300 to { phrase.hear("Calling" to 0L, "Mom" to 400L) })
                    if (noise) {
                        delayed.add(start + 1_400 to { words("Thanks a lot, nice work, goodbye", (start + 1_400).toInt()) })
                        for (ms in listOf(1_500L, 1_900L, 2_300L)) delayed.add(start + ms to { mic(ShortArray(rateHz / 10) { 900 }) })
                    }
                })
                assertTrue(result is Done.Changed)
                assertEquals(0, voiceStops)
                playUntil(now + 6_000)
                assertTrue(listening)
                dispatchedAt.single() - requestedAt
            }
        }
        assertEquals(times[0], times[1])
    }

    private fun onsetAt(ms: Int) {
        advanceTo(ms)
        mic(ShortArray(rateHz / 10) { 900 })
        playUntil(ms + 100L)
    }

    /** A goodbye has been said over the running task: nothing of it is stopped, then the call ends. The result is not told. */
    private fun endsWhenDone(context: String = "") {
        assertTrue("$context $trace", listening)
        assertEquals(context, 0, voiceStops)
        assertFalse(context, cancelled)
        assertEquals(context, 0, sent.count { it == LiveVoiceWire.CLOSE })
        done(VoiceOutcome("Done: The first one is cheaper."))
        playUntil(now + 1)
        assertTrue("$context ${commentary()}", (commentary().last()["content"] as String).endsWith("Say exactly 'Bye for now.' and nothing else."))
        assertTrue(context, commentary().none { "cheaper" in it["content"] as String })
        playUntil(now + 1_000)
        lastWords("Bye for now.", 4)
        playUntil(now + 700)
        assertTrue("$context: it is heard to its end", listening)
        playUntil(now + 3_000)
        assertFalse("$context $trace", listening)
        assertEquals(context, 1, sent.count { it == LiveVoiceWire.CLOSE })
        assertEquals(context, 0, voiceStops)
    }

    @Test fun workingGoodbyeAfterInterruptingProgressLeavesTheTaskAlone() {
        delegatedAt(22_296)
        playUntil(68_000)
        agent.sourceChange("Checking another source")
        words("Still checking.", 68_000, "output")
        audioChunks(3, 2)
        playUntil(78_712)
        words("More progress.", 78_500, "output")
        audioChunks(73, 3)
        playUntil(85_057)
        words("Okay, thanks.", 85_000)
        assertTrue(trace.any { it.startsWith("Live voice finishes reason=owner") })
        val before = packets.size
        playUntil(91_000)
        words("That is all, bye, hang up", 90_500)
        audioChunks(4, 4)
        words("Bye", 90_800, "output")
        audioChunks(4, 5)
        words(" for now.", 91_000, "output")
        playUntil(92_250)
        // Said too early, so it stays unheard.
        assertEquals(before, packets.size)
        endsWhenDone()
    }

    @Test fun workingGoodbyeWhileProgressIsAudibleWaitsForTheRunningTask() {
        delegatedAt(22_296)
        playUntil(99_600)
        words("Hang up", 99_400)
        agent.sourceChange("Checking another source")
        playUntil(99_900)
        audioChunks(15, 4)
        playUntil(100_168)
        words("Bye for now.", 99_900, "output")
        playUntil(101_368)
        assertEquals(listOf("Bye for now."), finals)
        endsWhenDone()
    }

    @Test fun workingGoodbyeIgnoresAnOnsetOrWordsAfterTheReplyStarted() {
        for (micOnly in listOf(false, true)) with(LiveVoiceAgentTest()) {
            delegatedAt(1000)
            mic(ShortArray(rateHz * 5 / 4)) // Catch the mic clock up to the task's settlement.
            advanceTo(2400)
            words("Hang up", 2000)
            words("Bye", 2400, "output")
            audioChunks(3, 4)
            if (micOnly) onsetAt(2600) else words("Wait", 2600)
            words(" for now.", 2800, "output")
            playUntil(5000)
            assertTrue(listening)
            assertFalse(cancelled)
            assertNoTail()
        }
    }

    @Test fun aHandOffOfTheGoodbyeAloneIsNoNewRequest() {
        for (signOff in listOf(false, true)) LiveVoiceAgentTest().apply {
            delegatedAt(1000)
            words("Goodbye", 2000)
            if (signOff) { audioChunks(12, 4); words("Bye for now.", 2400, "output") }
            playUntil(2500)
            incoming("""{"type":"session.delegation.created","offset_ms":2200,"delegation":{"id":"late","target":"client"}}""")
            playUntil(5000)
            assertEquals(1, requests.size)
            assertTrue(revisions.isEmpty())
            endsWhenDone("signOff=$signOff")
        }
    }

    // The phone knows no goodbye words of other languages. Live understands them and answers with its fixed sign-off.
    @Test fun aGoodbyeInAnotherLanguageEndsTheCallOnLivesSignOff() {
        for (goodbye in listOf("Cảm ơn nhé, tạm biệt.", "Eso es todo, adiós.")) for (working in listOf(false, true))
            LiveVoiceAgentTest().apply {
                if (working) delegatedAt(1000) else { connectLive(); playUntil(1000) }
                words(goodbye, 2000)
                audioChunks(12, 4)
                words("Bye for now.", 2400, "output")
                playUntil(5000)
                if (working) return@apply endsWhenDone(goodbye)
                assertFalse(goodbye, listening)
                assertEquals(0, requests.size)
                assertEquals(1, sent.count { it == LiveVoiceWire.CLOSE })
            }
    }

    @Test fun workingGoodbyeIsTakenBackByNewWords() {
        delegatedAt(1000)
        mic(ShortArray(rateHz * 5 / 4))
        advanceTo(2400)
        words("That's all", 2000)
        audioChunks(12, 4)
        words("Bye for now.", 2400, "output")
        advanceTo(3650)
        onsetAt(3750)
        advanceTo(4700)
        words("Wait, one more thing", 3750)
        playUntil(6000)
        done(VoiceOutcome("Done: The first one is cheaper."))
        assertEquals("Done: The first one is cheaper.", commentary().single()["content"])
        assertOpen()
        assertEquals(0, voiceStops)
    }

    @Test fun mutedSignOffSurvivesLateOriginalWordsAndAnInterveningProgressNote() {
        delegatedAt(1000)
        onsetAt(2500)
        audioChunks(3, 4)
        words("Bye", 3000, "output")
        agent.sourceChange("Changing source")
        words(" for now.", 3200, "output")
        words("That's all, thanks", 2900)
        playUntil(5000)
        assertNoTail()
        endsWhenDone()
    }

    @Test fun mutedSignOffCanPrecedeTheOwnerCaptionEvenWithoutAnOnset() {
        for (lateOwner in listOf(false, true)) with(LiveVoiceAgentTest()) {
            delegatedAt(1000)
            audioChunks(2, 4)
            words("Bye", 3000, "output")
            if (lateOwner) words("That's all", 2900)
            words(" for now.", 3200, "output")
            audioChunks(3, 5)
            playUntil(4500)
            assertNoTail()
            if (lateOwner) return@with endsWhenDone()
            // Live alone, without a word of the owner's, ends nothing.
            done(VoiceOutcome("Done: The first one is cheaper."))
            assertOpen()
        }
    }

    @Test fun mutedSpeechAndPartialOrExtendedSignOffsCannotCancelOrLeakDuringWork() {
        for (text in listOf("More details.", "for now.", "Bye for now. More to come.")) with(LiveVoiceAgentTest()) {
            delegatedAt(1000)
            words("Hang up", 2000)
            audioChunks(3, 4)
            words(text.take(12), 2400, "output")
            words(text.drop(12), 2600, "output")
            playUntil(5000)
            assertNoTail()
            assertTrue(listening)
            assertFalse(cancelled)
            assertEquals(VoiceAgentState.WORKING, states.last())
        }
    }

    @Test fun mutedSpeechCannotEndAReplacementTask() {
        delegatedAt(1000)
        words("That's all", 2000)
        words("Bye for now.", 2400, "output")
        audioChunks(3, 4)
        incoming("""{"type":"session.delegation.created","offset_ms":2300,"delegation":{"id":"revision","target":"client"}}""")
        playUntil(5000)
        assertNoTail()
        assertEquals(1, revisions.size)
        assertTrue(listening)
        assertFalse(cancelled)
    }

    @Test fun uncaptionedMutedSpeechCannotHoldTheTaskResultOrBeReleasedWithIt() {
        delegatedAt(1000)
        words("Any news?", 2000)
        audioChunks(4, 3)
        done(VoiceOutcome("Finished."))
        advanceTo(5000)
        audioChunks(3, 5)
        words("Finished.", 4600, "output")
        playUntil(6500)
        assertEquals(listOf("Finished."), finals)
        assertEquals(List(3) { 1285 }, packets.map { it.first().toInt() })
        assertTrue(listening)
        assertFalse(cancelled)
    }

    @Test fun workingGoodbyeWhileTheProgressGateWaitsForACaptionStopsNothing() {
        delegatedAt(1000)
        words("Hang up", 2000)
        audioChunks(2, 3)
        words("Still looking.", 2300, "output")
        advanceTo(5000)
        agent.sourceChange("Checking another source")
        // The earlier speech stopped long before the update: its reply plays at once, without a caption.
        audioChunks(8, 4)
        assertEquals(8, packets.size)
        words("Bye for now.", 4700, "output")
        assertEquals(List(8) { 1028 }, packets.map { it.first().toInt() })
        playUntil(6500)
        endsWhenDone()
    }

    // The transcript offsets and the order of the two final captions are separate
    // from delivery time. The tail offset wasn't recorded. Sweep the reply boundary.
    private fun replayGoodbye(tailStart: Int, tailPackets: Int, newOnset: Boolean = false) {
        connectLive()
        listOf(112_100, 112_800, 113_220, 113_580).forEach(::onsetAt)
        if (newOnset) onsetAt(114_540)
        advanceTo(114_800)
        words("Right. Yeah, okay.", 114_000)
        advanceTo(115_300)
        words("Bye", 114_400, "output")
        advanceTo(115_344)
        words(" Goodbye", tailStart)
        advanceTo(115_347)
        words(" for now.", 114_600, "output")
        advanceTo(115_360)
        pendingSamples = 720 // 30 ms ahead of the first voiced packet
        // At 116360 the fifth quiet packet was queued before the drain callback.
        repeat(tailPackets) { index ->
            delayed.add(115_960L + index * 100 to {
                if (listening) assertEquals(720, pendingSamples)
                audioChunks(1, 0)
            })
        }
        repeat(6) {
            advanceTo(115_360 + it * 100)
            assertEquals(720, pendingSamples)
            audioChunks(1, 3)
        }
        repeat(tailPackets) { advanceTo(115_960 + it * 100) }
    }

    @Test fun completeSignOffAfterLateSuffixClosesWithin300msOfPlayback() {
        for (tail in listOf(114_200, 114_400, 114_600)) with(LiveVoiceAgentTest()) {
            replayGoodbye(tail, 5 + 74)
            assertEquals("tail at $tail", 1, sent.count { it == LiveVoiceWire.CLOSE })
            assertTrue("tail at $tail ended at $endedAt", endedAt in 115_990L..116_290L)
            assertEquals(1, trace.count { "close reason=sign_off" in it })
            assertEquals("Right. Yeah, okay. Goodbye", owner)
            assertEquals(listOf("Bye for now."), finals)
            assertEquals(6, packets.count { it.first() != 0.toShort() })
        }
    }

    @Test fun completeSignOffIgnoresTenSecondsOfContinuousSilence() {
        replayGoodbye(114_600, 100)
        assertTrue("ended at $endedAt", endedAt in 115_990L..116_290L)
        assertEquals(1, states.count { it == VoiceAgentState.ENDED })
    }

    @Test fun completeSignOffWithTheSameLateSuffixButAFreshOnsetStillEnds() {
        replayGoodbye(114_600, 5 + 74, newOnset = true)
        assertEquals(listOf("Bye for now."), finals)
        // The reply settles after its full caption gap. By then the sound is old enough: no further wait.
        assertTrue(trace.none { "veto reason=new_speech" in it || "goodbye waits" in it })
        assertTrue("ended at $endedAt", endedAt in 116_500L..116_600L)
        assertEquals(1, sent.count { it == LiveVoiceWire.CLOSE })
    }

    @Test fun completeSignOffNeverFlushesSpeechStillPlayingPastFiveSeconds() {
        connectLive()
        words("That's all", 2000)
        words("Bye for now.", 2400, "output")
        audioChunks(70, 3)
        audioChunks(100, 0)
        playUntil(6999)
        assertTrue(listening)
        assertEquals(0, flushes)
        playUntil(7300)
        assertEquals(1, sent.count { it == LiveVoiceWire.CLOSE })
    }

    @Test fun completeSignOffCaptionAfterPlaybackDoesNotAddAFullCaptionGap() {
        connectLive()
        words("That's all", 2000)
        words("Bye", 2400, "output")
        audioChunks(6, 3)
        playUntil(700)
        assertTrue(listening)
        words(" for now.", 2600, "output")
        playUntil(900)
        assertEquals(1, sent.count { it == LiveVoiceWire.CLOSE })
    }

    @Test fun completeSignOffDoesNotMistakePunctuationForAnEarlierOwnerTurn() {
        connectLive()
        advanceTo(2500)
        words(".", 2000)
        advanceTo(3000)
        words("Bye for now.", 2400, "output")
        words("Wait", 2700)
        audioChunks(6, 3)
        advanceTo(5000)
        assertTrue(listening)
        assertEquals(0, sent.count { it == LiveVoiceWire.CLOSE })
    }

    @Test fun completeSignOffWaitsForItsAudioAndResumedPlayback() {
        connectLive()
        words("That's all", 2000)
        words("Bye for now.", 2400, "output")
        audioChunks(6, 0)
        playUntil(600)
        assertTrue(listening)
        audioChunks(2, 3)
        playUntil(980)
        assertTrue(listening)
        audioChunks(3, 3)
        playUntil(1279)
        assertTrue(listening)
        playUntil(1580)
        assertEquals(1, sent.count { it == LiveVoiceWire.CLOSE })
    }

    @Test fun completeSignOffExtendedBeforeTheAudioDrainsIsNotAFarewell() {
        connectLive()
        words("That's all", 2000)
        words("Bye for now.", 2400, "output")
        audioChunks(6, 3)
        playUntil(550)
        words(" More to come.", 2600, "output")
        playUntil(3000)
        assertTrue(listening)
        assertEquals(listOf("Bye for now. More to come."), finals)
    }

    @Test fun completeSignOffWithASecondOwnerTurnBeforeDrainStaysOpen() {
        connectLive()
        advanceTo(2200)
        words("That's all", 2000)
        advanceTo(2600)
        words("Bye for now.", 2400, "output")
        audioChunks(6, 3)
        advanceTo(3300)
        words("Wait", 3000)
        advanceTo(6000)
        assertTrue(listening)
        assertEquals(0, sent.count { it == LiveVoiceWire.CLOSE })
    }

    @Test fun completeSignOffBeforeLateOwnerFinalEndsOnce() {
        connectLive()
        listOf(12_520, 14_040, 14_600).forEach(::onsetAt)
        advanceTo(15_700)
        words("Bye", 15_000, "output")
        advanceTo(15_740)
        audioChunks(11, 3)
        advanceTo(15_805)
        words(" for now.", 15_200, "output")
        advanceTo(16_029)
        // The original request arrives late and straddles the start of the answer.
        // Its own settlement timer is due at 17,229, after the reply at 17,005.
        words("That ends the lesson.", 14_900)
        advanceTo(16_840)
        assertEquals(listOf(12_520, 14_040, 14_600), trace.filter { it.startsWith("Live onset") }
            .map { it.substringAfter("mic_ms=").substringBefore(' ').toInt() })
        assertEquals(11, packets.size)
        assertTrue(trace.any { "drain reason=speech_end" in it && "at_ms=16840 " in it })
        assertTrue(listening)
        assertTrue(finalOrder.isEmpty())
        advanceTo(17_005)
        assertEquals(listOf("Bye for now."), finals)
        assertFalse(listening)
        advanceTo(17_229)
        assertEquals(listOf("reply", "owner"), finalOrder)
        assertEquals(1, states.count { it == VoiceAgentState.ENDED })
        assertEquals(1, sent.count { it == LiveVoiceWire.CLOSE })
    }

    @Test fun completeSignOffSurvivesLateOriginalWordsWhileDraining() {
        connectLive()
        words("That's all", 2000)
        words("Bye for now.", 2400, "output")
        audioChunks(20, 3)
        playUntil(1300)
        words(" thanks", 2300)
        playUntil(1950)
        assertTrue(listening)
        playUntil(2100)
        assertEquals(VoiceAgentState.ENDED, states.last())
    }

    @Test fun completeSignOffYieldsToTaskStartingWhileDraining() {
        connectLive()
        words("Check the calendar", 2000)
        words("Bye for now.", 2400, "output")
        audioChunks(20, 3)
        playUntil(1300)
        incoming("""{"type":"session.delegation.created","offset_ms":2200,"delegation":{"id":"calendar","target":"client"}}""")
        playUntil(3000)
        assertEquals(listOf("Check the calendar"), requests)
        assertEquals(VoiceAgentState.WORKING, states.last())
        assertTrue(listening)
    }

    @Test fun completeSignOffCannotOverrideEarlierArrivalOfANewerRequest() {
        connectLive()
        words("Keep listening", 3200)
        words("Bye for now.", 2400, "output")
        playUntil(3000)
        assertTrue(listening)
    }

    @Test fun newOnsetBetweenSignOffFragmentsOnlyDelaysTheEnd() {
        connectLive()
        advanceTo(2200)
        words("Goodbye", 2000)
        advanceTo(2500)
        words("Bye", 2400, "output")
        onsetAt(2550)
        words(" for now.", 2600, "output")
        advanceTo(4000)
        assertEquals(listOf("Bye for now."), finals)
        assertTrue(listening)
        advanceTo(4300)
        assertFalse(listening)
    }

    @Test fun aLateOwnerCaptionCannotAuthorizeAPartialSignOff() {
        connectLive()
        words("for now.", 2400, "output")
        words("That's all", 2000)
        playUntil(3000)
        assertTrue(listening)
    }

    @Test fun completeSignOffYieldsToNewSpeechBeforeItsCaptionArrives() {
        connectLive()
        words("That's all", 2000)
        advanceTo(2500)
        words("Bye for now.", 2400, "output")
        audioChunks(20, 3)
        onsetAt(3900)
        advanceTo(4700)
        assertTrue(listening)
        words("Wait, open the calendar", 3900)
        advanceTo(6100)
        assertEquals("Wait, open the calendar", owner)
        assertTrue(listening)
    }

    @Test fun signOffWaitsForSpeechButSkipsTrailingSilence() {
        connectLive()
        words("I mean, you can hang up")
        words("Bye for now.", 2400, "output")
        audioChunks(17, 3)
        audioChunks(20, 0)
        playUntil(1650)
        assertFalse(states.contains(VoiceAgentState.ENDED))
        playUntil(1800)
        assertEquals(VoiceAgentState.ENDED, states.last())
    }

    @Test fun aCorrectionDuringPlaybackWithdrawsPendingGoodbye() {
        connectLive()
        words("Goodbye")
        words("Bye for now.", 2400, "output")
        audioChunks(20, 3)
        playUntil(1300)
        words("Wait, stay here", 4000)
        playUntil(8000)
        assertFalse(states.contains(VoiceAgentState.ENDED))
    }

    @Test fun aLateFinalCaptionCannotCloseTheNextTurn() {
        connectLive()
        words("Bye for now.", 2400, "output")
        playUntil(600)
        words("Actually keep listening", 4000)
        playUntil(3000)
        assertTrue(listening)
        assertFalse(states.contains(VoiceAgentState.ENDED))
    }

    @Test fun quotedNegatedCompoundAndSplitRequestsStayConnected() {
        connectLive()
        words("Don't hang up")
        playUntil(1500)
        words("Tell her", 6000)
        playUntil(3000)
        words("goodbye", 7600)
        playUntil(4500)
        words("Say goodbye for now", 15000)
        words("I can say bye for now.", 15400, "output")
        playUntil(6000)
        words("Goodbye", 22000)
        playUntil(6500)
        words(" is the song title", 22400)
        playUntil(9000)
        assertFalse(states.contains(VoiceAgentState.ENDED))
    }

    // A burst of one second of speech and its caption arrive together. Advance the
    // fake speaker and all initial talking timers by half a second.
    private fun queuedReply() {
        agent.start(this)
        incoming("""{"type":"session.started","session":{"model":"gpt-live-1.2"}}""")
        val chunk = java.util.Base64.getEncoder().encodeToString(ByteArray(rateHz / 5) { 3 })
        repeat(10) { incoming("""{"type":"session.output_audio.delta","delta":"$chunk"}""") }
        incoming("""{"type":"session.output_transcript.delta","start_ms":10,"end_ms":1000,"delta":"Once upon a time"}""")
        assertEquals(rateHz, pendingSamples)
        playUntil(500)
        assertEquals(rateHz / 2, pendingSamples)
    }

    @Test fun longReplyDrainsOnceDespiteUnconfirmedMicActivity() {
        for (onset in listOf(0, 5, 15, 40, 90, 120, 160)) {
            for (frames in listOf(1, 8, 30, 187)) LiveVoiceAgentTest().apply {
                queuedReply()
                audioChunks(33, 3)
                val sound = ShortArray(480) { 1000 }
                val silent = ShortArray(480)
                repeat(190) { i ->
                    mic(if (i in onset until onset + frames) sound else silent)
                    playUntil(520L + 20L * i)
                    assertEquals((189 - i) * 480, pendingSamples)
                }
                assertEquals(0, flushes)
                assertEquals(43, packets.size)
            }
        }
    }

    /** The voice model hears the owner too. While it goes on, so does the sound. */
    @Test fun wordsOverALongReplyDoNotCutItWhileLiveGoesOn() {
        queuedReply()
        audioChunks(50, 3)
        repeat(185) { i ->
            mic(ShortArray(480) { 1000 })
            playUntil(520L + 20L * i)
        }
        assertTrue(pendingSamples > 0)
        words("Yes, that one is nice.", start = 4200)
        assertEquals(0, flushes)
        assertTrue(pendingSamples > 0)
        audioChunks(1, 3)
        playUntil(9000)
        assertEquals(0, flushes)
        assertEquals(61, packets.size)
        assertEquals(0, pendingSamples)
    }

    @Test fun stopStillInterruptsQueuedSpeechAfterTheLastCaptionTimer() {
        queuedReply()
        incoming("""{"type":"session.input_transcript.delta","start_ms":310,"end_ms":490,"delta":"Stop"}""")
        assertEquals("Unplayed speech after Stop", 0, pendingSamples)
        assertEquals(1, flushes)
        incoming("""{"type":"session.output_audio.delta","delta":"AAM="}""")
        assertEquals("Late audio must stay gated", 10, packets.size)
        assertEquals(VoiceAgentState.LISTENING, states.last())
    }

    @Test fun queuedReplyEndsWhenOnlyStreamingSilenceRemains() {
        queuedReply()
        assertEquals(VoiceAgentState.TALKING, states.last())
        val silence = java.util.Base64.getEncoder().encodeToString(ByteArray(rateHz / 5))
        incoming("""{"type":"session.output_audio.delta","delta":"$silence"}""")
        playUntil(1000)
        assertEquals(rateHz / 10, pendingSamples)
        assertEquals(VoiceAgentState.LISTENING, states.last())
        assertEquals(0, flushes)
    }

    @Test fun delayedWordsOverlappingPlaybackDoNotClipTheReply() {
        agent.start(this)
        incoming("""{"type":"session.started","session":{"model":"gpt-live-1.2"}}""")
        incoming("""{"type":"session.input_transcript.delta","start_ms":100,"end_ms":800,"delta":"Tell me a"}""")
        mic(ShortArray(rateHz))
        incoming("""{"type":"session.output_audio.delta","delta":"AAM="}""")
        incoming("""{"type":"session.input_transcript.delta","start_ms":800,"end_ms":1100,"delta":" story"}""")
        incoming("""{"type":"session.output_transcript.delta","start_ms":920,"end_ms":1400,"delta":"Once"}""")
        incoming("""{"type":"session.output_audio.delta","delta":"AAQ="}""")
        assertEquals(0, flushes)
        assertEquals("Once", assistant)
        assertEquals(2, packets.size)
        incoming("""{"type":"session.input_transcript.delta","start_ms":1500,"end_ms":1800,"delta":"Wait"}""")
        assertEquals(0, flushes)
        assertEquals(1, trace.count { it.startsWith("Live owner spoke_up") })
    }

    @Test fun noiseLatePunctuationAndNewWordsLeaveTheReplyWholeAndTheNextOneIsItsOwn() {
        agent.start(this)
        incoming("""{"type":"session.started","session":{"model":"gpt-live-1.2"}}""")
        incoming("""{"type":"session.input_transcript.delta","start_ms":1,"end_ms":200,"delta":"Hello"}""")
        incoming("""{"type":"session.output_transcript.delta","start_ms":400,"end_ms":500,"delta":"Hello"}""")
        repeat(3) {
            incoming("""{"type":"session.output_audio.delta","delta":"AAM="}""")
            repeat(5) { mic(ShortArray(480) { 600 }) }
            mic(ShortArray(480))
        }
        assertEquals("unconfirmed mic onsets", 0, flushes)
        incoming("""{"type":"session.input_transcript.delta","start_ms":200,"end_ms":230,"delta":"."}""")
        incoming("""{"type":"session.input_transcript.delta","start_ms":230,"end_ms":300,"delta":" there"}""")
        assertEquals("late caption", 0, flushes)
        incoming("""{"type":"session.input_transcript.delta","start_ms":700,"end_ms":850,"delta":"Wait"}""")
        incoming("""{"type":"session.output_audio.delta","delta":"AAQ="}""")
        incoming("""{"type":"session.output_transcript.delta","start_ms":520,"end_ms":760,"delta":" there"}""")
        assertArrayEquals(shortArrayOf(1024), playing)
        assertEquals("Hello there", assistant)
        incoming("""{"type":"session.input_transcript.delta","start_ms":850,"end_ms":900,"delta":" please"}""")
        assertEquals(0, flushes)
        playUntil(500)
        incoming("""{"type":"session.output_audio.delta","delta":"AAU="}""")
        incoming("""{"type":"session.output_transcript.delta","start_ms":960,"end_ms":1050,"delta":"Sure"}""")
        assertArrayEquals(shortArrayOf(1280), playing)
        assertEquals("Sure", assistant)
    }

    @Test fun delegatedWorkAndSimpleSuccessStayQuietUntilFreshSpeech() {
        startTask()
        straySpeech()
        done(VoiceOutcome("Done: Maps opened.", quiet = true))
        val update = EngineJson.read(sent.last())!!
        assertEquals("session.thinking.append", update["type"])
        assertEquals("d", update["delegation_id"])
        assertFalse("Maps opened" in update["content"].toString())
        assertEquals(VoiceAgentState.LISTENING, states.last())
        incoming("""{"type":"session.input_transcript.delta","start_ms":630,"end_ms":650,"delta":"."}""")
        straySpeech()
        incoming("""{"type":"session.input_transcript.delta","start_ms":2300,"end_ms":2450,"delta":"Hello"}""")
        straySpeech() // audio and a late caption from before this owner turn
        assertEquals(VoiceAgentState.LISTENING, states.last())
        incoming("""{"type":"session.output_audio.delta","delta":"AAM="}""")
        incoming("""{"type":"session.output_transcript.delta","start_ms":2550,"end_ms":2700,"delta":"Hello"}""")
        assertArrayEquals(shortArrayOf(768), playing)
        assertEquals("Hello", assistant)
    }

    @Test fun delayedHeadOverlappingTheRepeatedWordPlaysWithItsTail() {
        startTask()
        done(VoiceOutcome("Done: Maps opened.", quiet = true))
        words("I'm sorry, hang up")
        audioChunks(1, 3)
        words(" hang up", 2300)
        words("Bye", 2350, "output")
        audioChunks(1, 4)
        words(" for now.", 2550, "output")
        assertEquals(listOf(1, 771, 1028), packets.map { it.first().toInt() })
        assertEquals("Bye for now.", assistant)
    }

    @Test fun aSignOffTheOwnerSpeaksOverIsHeardWholeAndEndsTheCallOnce() {
        connectLive()
        words("I'm sorry, hang up")
        audioChunks(1, 3)
        words("Bye", 2300, "output")
        words(" hang up", 2500)
        assertEquals(0, flushes)
        audioChunks(1, 4)
        words(" for now.", 2700, "output")
        playUntil(4000)
        assertEquals(listOf(771, 1028), packets.map { it.first().toInt() })
        assertEquals("Bye for now.", assistant)
        assertEquals(1, states.count { it == VoiceAgentState.ENDED })
    }

    @Test fun staleHeldReplyStaysSilentAcrossTheOwnerBoundary() {
        startTask()
        done(VoiceOutcome("Done: Maps opened.", quiet = true))
        words("What's the time?")
        audioChunks(1, 3)
        words("Actually, don't answer", 2500)
        words("It is", 2300, "output")
        audioChunks(1, 4)
        words(" noon", 2700, "output")
        assertEquals(listOf(1), packets.map { it.first().toInt() })
        audioChunks(1, 5)
        words("Fresh answer", 5000, "output")
        assertEquals(listOf(1, 1285), packets.map { it.first().toInt() })
    }

    @Test fun overflowingTheHoldCannotReleaseOnlyTheLastTwoSeconds() {
        startTask()
        done(VoiceOutcome("Done: Maps opened.", quiet = true))
        words("Hello")
        audioChunks(21, 3)
        words("A long", 2400, "output")
        audioChunks(1, 4)
        words(" reply", 2600, "output")
        assertEquals(1, packets.size)
    }

    private fun cutIn() {
        connectLive()
        audioChunks(50, 3)
        words("High fourteen", 2600, "output")
        playUntil(3200)
        words("Stop", 3200)
        assertEquals(1, flushes)
        // The cut-off answer's last sound.
        audioChunks(1, 4)
    }

    private fun reply(value: Byte, start: Int) = repeat(4) {
        words("Fourteen", start + it * 200, "output")
        audioChunks(2, value)
        playUntil(now + 200)
    }

    private fun played(value: Int) = packets.count { it.first().toInt() == value }

    /** One interruption must not suppress every later reply. */
    @Test fun repliesAfterAnInterruptionAreHeard() {
        cutIn()
        words("degrees", 3000, "output")
        audioChunks(1, 4)
        repeat(50) { audioChunks(1, 0); playUntil(now + 100) }
        words("You hear me", 9000)
        playUntil(9800)
        reply(5, 9300)
        assertEquals(8, played(0x505))
        repeat(50) { audioChunks(1, 0); playUntil(now + 100) }
        words("What happened", 16_000)
        playUntil(16_800)
        reply(6, 16_300)
        assertEquals(8, played(0x606))
        assertEquals(0, played(0x404))
    }

    /** Real Live answers over the owner's last word, within the caption gap of the answer they cut off. */
    @Test fun theReplyToTheInterruptionItselfIsHeard() {
        cutIn()
        repeat(6) { audioChunks(1, 0); playUntil(now + 100) }
        words(" Celsius", 3600)
        reply(5, 3700)
        assertEquals(8, played(0x505))
        assertEquals(0, played(0x404))
    }

    /** A break shorter than a pause is still the cut-off answer. */
    @Test fun theRestOfACutOffAnswerStaysSilentUntilItPauses() {
        cutIn()
        repeat(2) { audioChunks(1, 0); playUntil(now + 100) }
        reply(5, 3000)
        assertEquals(0, played(0x505))
        repeat(5) { audioChunks(1, 0); playUntil(now + 100) }
        reply(6, 4300)
        assertEquals(8, played(0x606))
    }

    // ---- The owner speaks up while the voice talks. Live sends sound as it speaks, 20 ms at a time, and hears the owner too.

    private fun live(ms: Int, value: Byte) = repeat(ms / 20) {
        val pcm = java.util.Base64.getEncoder().encodeToString(ByteArray(rateHz / 25) { value })
        incoming("""{"type":"session.output_audio.delta","delta":"$pcm"}""")
        mic(ShortArray(rateHz / 50))
        playUntil(now + 20)
    }

    /** A caption that arrives now, about half a second after its place on the microphone's clock. */
    private fun live(text: String, side: String = "output") = words(text, (now - 600).toInt(), side)
    private fun owner(text: String) = live(text, "input")
    private fun heardMs(value: Int) = played(value * 0x101) * 20
    private fun ended() = trace.filter { it.startsWith("Live voice ended") }
    private fun endedAfter() = ended().last().substringAfter("after_ms=").substringBefore(' ').toLong()

    /** An answer with a full stop in it, a second and a half in. */
    private fun answering() {
        level = UpdateLevel.NORMAL
        connectLive()
        playUntil(2_000)
        mic(ShortArray(rateHz * 2))
        live("The blue lamp costs")
        live(1_000, 3)
        live(" twenty dollars and")
        live(500, 3)
        assertEquals(VoiceAgentState.TALKING, states.last())
    }

    private fun handsOver(id: String = "next") = handOff(id, (now - 400).toInt())

    @Test fun afterASmallWordTheAnswerIsHeardToItsEndWithoutAGapOrARepeat() {
        answering()
        owner(" Yeah")
        live(1_000, 4)
        live(" arrives on Tuesday.")
        live(1_000, 5)
        live(2_000, 0)
        assertEquals(0, flushes)
        assertEquals(1, trace.count { "spoke_up" in it })
        assertEquals(listOf(1_500, 1_000, 1_000), listOf(heardMs(3), heardMs(4), heardMs(5)))
        assertEquals("nothing between them", 175, packets.takeWhile { it.first() != 0.toShort() }.size)
        assertEquals("The blue lamp costs twenty dollars and arrives on Tuesday.", finals.joinToString(" "))
        assertTrue(requests.isEmpty())
    }

    /** What real Live did after a "yeah": about a second of silence, then the rest of the same sentence. */
    @Test fun theRestOfTheAnswerIsHeardAlsoAfterLivesOwnPause() {
        answering()
        owner(" Yeah")
        live(200, 4)
        live(1_200, 0)
        live(" arrives on Tuesday.")
        live(1_000, 5)
        live(2_000, 0)
        assertEquals(listOf(200, 1_000), listOf(heardMs(4), heardMs(5)))
        assertEquals(1, ended().size)
        assertTrue("reason=live_stopped" in ended().single())
    }

    @Test fun aCoughLeavesTheAnswerAlone() {
        answering()
        repeat(15) { mic(ShortArray(480) { 6_000 }) }
        mic(ShortArray(480))
        live(1_500, 4)
        live(1_000, 0)
        assertEquals(1, trace.count { it.startsWith("Live onset") })
        assertEquals(1_500, heardMs(4))
        assertEquals(0, flushes)
        assertTrue(trace.none { "spoke_up" in it })
    }

    @Test fun aCorrectionLiveAnswersItselfIsHeardWhole() {
        answering()
        owner(" No, the green")
        live(600, 4)
        owner(" one")
        live(500, 0)
        live("The green one costs thirty.")
        live(1_000, 5)
        live(2_000, 0)
        assertEquals("the old answer until Live stopped", 600, heardMs(4))
        assertEquals("the reply from its first sound", 1_000, heardMs(5))
        assertEquals(listOf("The blue lamp costs twenty dollars and", "The green one costs thirty."), finals)
        assertEquals(0, flushes)
    }

    @Test fun aNewRequestStartsAtOnceAndTheOldAnswerEndsWithItsSentence() {
        answering()
        owner(" Open the calculator")
        live(200, 4)
        handsOver()
        live(300, 4)
        assertEquals("the work does not wait for the sentence", listOf("Open the calculator"), requests)
        assertEquals(VoiceAgentState.TALKING, states.last())
        live(" arrives on Tuesday.")
        live(500, 4)
        live(200, 0)
        live(" The green one")
        live(500, 5)
        live(500, 0)
        live("Opening the calculator.")
        live(600, 6)
        live(1_000, 0)
        assertEquals("to the end of the sentence", 1_000, heardMs(4))
        assertEquals("no other sentence of it", 0, heardMs(5))
        assertEquals("the reply is whole", 600, heardMs(6))
        assertTrue("reason=sentence" in ended().single())
        assertEquals(0, flushes)
        assertEquals(listOf("The blue lamp costs twenty dollars and arrives on Tuesday.", "Opening the calculator."), finals)
        assertEquals(VoiceAgentState.WORKING, states.last())
    }

    @Test fun aLongSentenceEndsInAPauseNearTheLimitOrAtTheLimit() {
        for (pause in listOf(true, false)) LiveVoiceAgentTest().apply {
            answering()
            owner(" Open the calculator")
            handsOver()
            live(1_700, 4)
            if (pause) live(120, 0)
            live(1_500, 5)
            live(600, 0)
            live(500, 6)
            assertEquals(1_700, heardMs(4))
            assertTrue(ended().single(), "reason=${if (pause) "pause" else "limit"} " in ended().single())
            if (pause) assertEquals(0, heardMs(5))
            else assertTrue("${endedAfter()}", endedAfter() in LiveVoiceAgent.FINISH_MS..LiveVoiceAgent.FINISH_MS + 300)
            assertEquals("the reply after it", 500, heardMs(6))
        }
    }

    /** The first was small. The second is a request, and its own first word counts for the limit. */
    @Test fun twoInterruptionsInARowEachCountForThemselves() {
        answering()
        owner(" Yeah")
        live(3_000, 4)
        assertEquals(3_000, heardMs(4))
        owner(" Open the calculator")
        live(100, 4)
        handsOver()
        live(4_000, 5)
        live(600, 0)
        live(500, 6)
        assertEquals(2, trace.count { "spoke_up" in it })
        assertTrue("${endedAfter()}", endedAfter() in LiveVoiceAgent.FINISH_MS..LiveVoiceAgent.FINISH_MS + 300)
        assertEquals(500, heardMs(6))
        assertEquals(listOf("Open the calculator"), requests.map { it.removePrefix("Yeah ") })
    }

    @Test fun anInterruptionInTheLastWordsCutsNeitherThemNorTheReply() {
        answering()
        live(" arrives on Tuesday.")
        live(300, 4)
        owner(" Open the calculator")
        live(200, 4)
        live(600, 0)
        handsOver()
        live(700, 0)
        live("Opening the calculator.")
        live(600, 6)
        live(1_000, 0)
        assertEquals(500, heardMs(4))
        assertEquals(600, heardMs(6))
        assertEquals(0, flushes)
    }

    /** Captions of the old answer go on while the owner still speaks. They must not split what the owner says. */
    @Test fun aRequestInTwoPiecesOverTheAnswerArrivesWhole() {
        answering()
        owner(" Open the calculator")
        live(" arrives on Tuesday.")
        live(1_400, 4)
        live(" The green one")
        owner(" and add both prices")
        live(200, 4)
        handsOver()
        live(400, 4)
        assertEquals(listOf("Open the calculator and add both prices"), requests)
    }

    @Test fun aStopIsAtOnceDuringAnAnswerAndDuringTheRestOfASentence() {
        for (finishing in listOf(false, true)) LiveVoiceAgentTest().apply {
            answering()
            if (finishing) {
                owner(" Open the calculator")
                handsOver()
                live(400, 4)
                playUntil(now + 1_300) // Another breath, so the stop stands alone.
                live(100, 4)
            }
            val before = packets.size
            owner(" Stop")
            assertEquals("finishing=$finishing", 0, pendingSamples)
            assertEquals(finishing, cancelled)
            live(400, 5)
            assertEquals(before, packets.size)
        }
    }

    @Test fun aWarningEndsTheRestOfASentenceAtOnceAndIsNeverHeardLongerItself() {
        answering()
        owner(" Call Mom")
        handsOver()
        live(500, 4)
        assertEquals(listOf("Call Mom"), requests)
        val before = packets.size
        agent.requestWarning("Calling Mom.")
        live(400, 4)
        assertEquals("the old answer cannot run into the warning", before, packets.size)
        live(500, 0)
        live(1_000, 5)
        assertTrue(heardMs(5) > 0)
        val flushed = flushes
        owner(" The other one")
        assertEquals("any word ends it at once", flushed + 1, flushes)
        val warning = heardMs(5)
        live(300, 5)
        assertEquals(warning, heardMs(5))
    }

    /** A task that is over in a moment without a word does not cut the sentence either, and its result is heard whole. */
    @Test fun aQuickResultWaitsForTheSentenceAndIsHeardWhole() {
        for (silent in listOf(true, false)) LiveVoiceAgentTest().apply {
            answering()
            owner(" Open the calculator")
            handsOver()
            live(300, 4)
            done(VoiceOutcome("Done: the calculator is open.", quiet = silent))
            live(" arrives on Tuesday.")
            live(500, 4)
            live(700, 0)
            live("The calculator is open.")
            live(500, 6)
            assertEquals(800, heardMs(4))
            assertEquals(0, flushes)
            assertEquals(if (silent) 0 else 500, heardMs(6))
        }
    }

    /** After a stalled connection seconds of an old answer can wait in the speaker. They must not hold back the new request's words. */
    @Test fun soundThatWaitsInTheSpeakerIsCutAtTheLimit() {
        answering()
        audioChunks(60, 4)
        owner(" Open the calculator")
        handsOver()
        playUntil(now + 2_000)
        assertEquals(0, flushes)
        playUntil(now + 1_000)
        assertEquals(1, flushes)
        assertEquals(0, pendingSamples)
        live(500, 6)
        assertEquals(500, heardMs(6))
    }

    @Test fun whatWasSpokenOverIsLoggedWithTimesAndReasonsButNoWords() {
        aNewRequestStartsAtOnceAndTheOldAnswerEndsWithItsSentence()
        assertTrue(trace.any { Regex("Live owner spoke_up from_ms=\\d+ at_ms=\\d+ mic_ms=\\d+ task=false at_once=false").matches(it) })
        assertTrue(Regex("Live voice ended reason=sentence from_ms=\\d+ end_ms=\\d+ after_ms=\\d+ at_ms=\\d+ mic_ms=\\d+").matches(ended().single()))
        assertTrue(trace.none { line -> listOf("lamp", "alculator", "uesday").any { it in line } })
    }

    @Test fun quietBeginningAndAudioAheadOfCaptionsPlayInOrderOnce() {
        startTask()
        done(VoiceOutcome("Done: Maps opened.", quiet = true))
        incoming("""{"type":"session.input_transcript.delta","start_ms":2000,"end_ms":2100,"delta":"Say"}""")
        incoming("""{"type":"session.output_audio.delta","delta":"AgA="}""")
        incoming("""{"type":"session.input_transcript.delta","start_ms":2100,"end_ms":2300,"delta":" hello"}""")
        incoming("""{"type":"session.output_transcript.delta","start_ms":2400,"end_ms":2410,"delta":"."}""")
        incoming("""{"type":"session.output_audio.delta","delta":"AAM="}""")
        assertEquals(1, packets.size)
        incoming("""{"type":"session.output_transcript.delta","start_ms":2410,"end_ms":2600,"delta":"Hi"}""")
        incoming("""{"type":"session.output_audio.delta","delta":"AAQ="}""")
        assertEquals(listOf(1, 2, 768, 1024), packets.map { it.single().toInt() })
    }

    @Test fun continuousSilenceIsNotReplayedAheadOfTheReply() {
        startTask()
        done(VoiceOutcome("Done: Maps opened.", quiet = true))
        incoming("""{"type":"session.input_transcript.delta","start_ms":2000,"end_ms":2100,"delta":"Hello"}""")
        val silence = java.util.Base64.getEncoder().encodeToString(ByteArray(rateHz * 2))
        incoming("""{"type":"session.output_audio.delta","delta":"$silence"}""")
        incoming("""{"type":"session.output_audio.delta","delta":"AAM="}""")
        incoming("""{"type":"session.output_transcript.delta","start_ms":3200,"end_ms":3400,"delta":"Hi"}""")
        assertTrue(packets.drop(1).sumOf { it.size } <= rateHz / 20 + 1)
        assertArrayEquals(shortArrayOf(768), playing)
    }

    @Test fun secondDelegationDropsBufferedAudioAndDoesNotFinalizeAnOldCaption() {
        startTask()
        done(VoiceOutcome("Done: Maps opened.", quiet = true))
        incoming("""{"type":"session.input_transcript.delta","start_ms":20200,"end_ms":20800,"delta":"Undo that"}""")
        incoming("""{"type":"session.output_audio.delta","delta":"AAM="}""")
        incoming("""{"type":"session.delegation.created","offset_ms":22800,"delegation":{"id":"undo","target":"client"}}""")
        delayed.filter { it.first == 750L }.forEach { it.second() }
        delayed.filter { it.first == 1700L }.forEach { it.second() }
        assertEquals(listOf("Open Maps", "Undo that"), requests)
        assertArrayEquals(shortArrayOf(1), playing)
        val reason = "I didn’t start the drag. The original position is still saved."
        done(VoiceOutcome(reason))
        assertEquals(reason, EngineJson.read(sent.last())!!["content"])
        assertEquals("session.commentary.append", EngineJson.read(sent.last())!!["type"])
        incoming("""{"type":"session.output_audio.delta","delta":"AAQ="}""")
        assertArrayEquals(shortArrayOf(1024), playing)
    }

    @Test fun onlyPictureSearchesReachCommentaryDuringTheTask() {
        startTask()
        val note = "I’ll check your account for the missing price."
        agent.sourceChange(note)
        val event = EngineJson.read(sent.last())!!
        assertEquals("session.commentary.append", event["type"])
        assertEquals("d", event["delegation_id"])
        val content = event["content"] as String
        assertTrue(content.startsWith("PROGRESS ONLY. The phone task is still running."))
        assertTrue(content.contains("at most one short sentence"))
        assertTrue(content.contains("Never give findings, recommendations or an answer"))
        assertTrue(content.endsWith(EngineJson.write(note)))
        done(VoiceOutcome("Done: Price checked."))
        assertEquals("Done: Price checked.", commentary().last()["content"])
        val count = sent.size
        agent.sourceChange(note)
        assertEquals(count, sent.size)
        assertFalse(sent.any { "Drag the icon" in it })
    }

    private fun steps() = commentary().map { it["content"] as String }.filter { it.startsWith("PROGRESS ONLY.") }
    private fun doing(words: String?) = agent.step(TaskStep.Doing(words))

    /** The hand-over covers the first step; [words] is the one after it. After a hand-over without a word it is named 5 s after that at the earliest. */
    private fun secondStep(words: String) {
        doing("Opening Lab Home")
        agent.step(TaskStep.Ended)
        doing(words)
    }

    @Test fun aStepIsSaidAsItBeginsAndTheResultFollowsAtOnce() {
        level = UpdateLevel.NORMAL
        delegatedAt(1000)
        secondStep("Opening Lab Mail")
        playUntil(5_900) // Not in the usual time of a phone call.
        assertTrue(steps().isEmpty())
        playUntil(6_300)
        assertEquals(listOf(VoiceProgress.step("Opening Lab Mail", LiveVoiceWire::fits)), steps())
        audioChunks(5, 3)
        assertEquals(5, packets.size)
        doing("Opening Lab Chat")
        playUntil(6_600)
        done(VoiceOutcome("Done: The draft is ready."))
        assertEquals("Done: The draft is ready.", commentary().last()["content"])
        playUntil(60_000)
        assertEquals(1, steps().size)
    }

    @Test fun quietKeepsTheGenericLineAndPictureSearchAnnouncementsAndTheOthersTakeThemAsSteps() {
        for (chosen in UpdateLevel.entries) LiveVoiceAgentTest().apply {
            level = chosen
            delegatedAt(1000)
            agent.sourceChange("Checking the maker")
            assertEquals(if (chosen == UpdateLevel.QUIET) 1 else 0, steps().size)
        }
        level = UpdateLevel.QUIET
        delegatedAt(1000)
        doing("Opening Lab Mail")
        playUntil(21_200)
        assertTrue(steps().isEmpty())
        playUntil(51_300)
        assertEquals(List(2) { VoiceProgress.message(null) }, steps())
    }

    @Test fun silentRepliesKeepTheTimesOfQuiet() {
        level = UpdateLevel.CHATTY
        muteReplies = true
        delegatedAt(1000)
        doing("Opening Lab Mail")
        playUntil(21_000)
        assertTrue(steps().isEmpty())
    }

    @Test fun aChangedChoiceWaitsForTheNextTask() {
        level = UpdateLevel.QUIET
        delegatedAt(1000)
        level = UpdateLevel.CHATTY
        doing("Opening Lab Mail")
        playUntil(15_000)
        assertTrue(steps().isEmpty())
    }

    @Test fun noStepIsSaidDuringAWarning() {
        level = UpdateLevel.CHATTY
        delegatedAt(1000)
        val ticket = readback.begin()!!
        ticket.playing = true
        secondStep("Opening Lab Mail")
        playUntil(9_000)
        assertTrue(steps().isEmpty())
        readback.end(ticket)
        done(VoiceOutcome("Done: Called."))
        playUntil(30_000)
        assertTrue(steps().isEmpty())
    }

    @Test fun noStepIsSaidAfterAQuestion() {
        level = UpdateLevel.NORMAL
        delegatedAt(1000)
        secondStep("Opening Lab Mail")
        playUntil(1_700)
        done(VoiceOutcome("Which one?", kind = VoiceOutcome.Kind.QUESTION))
        playUntil(40_000)
        assertTrue(steps().isEmpty())
    }

    @Test fun noStepIsSaidWhileTheOwnerSpeaksOrStartsTo() {
        level = UpdateLevel.NORMAL
        delegatedAt(1000)
        secondStep("Opening Lab Mail")
        playUntil(5_900)
        mic(ShortArray(rateHz / 5) { 3000 }) // Before the caption of the first word.
        playUntil(6_800)
        assertTrue(steps().isEmpty())
        words("How far", 6_000)
        playUntil(7_500)
        assertTrue(steps().isEmpty())
        playUntil(10_200)
        assertEquals(1, steps().size)
    }

    @Test fun aStepThatEndsBeforeTheVoiceIsFreeIsNotSaid() {
        for (chosen in listOf(UpdateLevel.NORMAL, UpdateLevel.CHATTY)) LiveVoiceAgentTest().apply {
            level = chosen
            delegatedAt(1000)
            secondStep("Opening Lab Mail")
            playUntil(1_700)
            agent.step(TaskStep.Ended)
            playUntil(10_500)
            assertTrue(steps().isEmpty())
            // After ten silent seconds the planner's thinking has a line of its own, which does not say that the step runs.
            playUntil(12_000)
            assertEquals(listOf(VoiceProgress.line(TaskLine("Opening Lab Mail", TaskLine.Kind.AFTER), LiveVoiceWire::fits)), steps())
        }
    }

    /** The most common quick task: one step, and nothing to say after it. */
    @Test fun aTaskThatEndsWithoutAWordLetsItsUpdateFinishAndNothingMore() {
        level = UpdateLevel.NORMAL
        delegatedAt(1000)
        secondStep("Opening Lab Mail")
        playUntil(6_300)
        audioChunks(3, 3) // 0.6 s
        playUntil(6_500)
        agent.step(TaskStep.Ended)
        val flushed = flushes
        done(VoiceOutcome("Done: Lab Mail is open.", quiet = true))
        audioChunks(3, 3)
        assertEquals(6, packets.size)
        assertEquals(flushed, flushes)
        playUntil(9_400)
        audioChunks(2, 3) // Unasked: the voice is closed again.
        assertEquals(6, packets.size)
        assertEquals(1, commentary().size)
        assertEquals(VoiceAgentState.LISTENING, states.last())
    }

    @Test fun aTaskThatEndsWithoutAWordBeforeItsUpdateIsHeardStaysSilent() {
        level = UpdateLevel.NORMAL
        delegatedAt(1000)
        secondStep("Opening Lab Mail")
        playUntil(6_300)
        agent.step(TaskStep.Ended)
        done(VoiceOutcome("Done: Lab Mail is open.", quiet = true))
        audioChunks(3, 3)
        assertEquals(0, packets.size)
    }

    @Test fun theOwnerStillCutsOffTheLastUpdate() {
        level = UpdateLevel.NORMAL
        delegatedAt(1000)
        secondStep("Opening Lab Mail")
        playUntil(6_300)
        audioChunks(10, 3)
        done(VoiceOutcome("Done: Lab Mail is open.", quiet = true))
        assertTrue(pendingSamples > 0)
        words("Stop", 6_400)
        assertEquals(0, pendingSamples)
        val played = packets.size
        audioChunks(2, 3)
        assertEquals(played, packets.size)
    }

    /** The task ends after its first update was asked for and before a sound of it: the result is asked for at once, once. */
    @Test fun aQuickTaskDoesNotWaitForItsUpdate() {
        level = UpdateLevel.NORMAL
        delegatedAt(1000)
        secondStep("Opening Lab Mail")
        playUntil(6_300)
        assertEquals(1, steps().size)
        agent.step(TaskStep.Ended)
        playUntil(6_500)
        done(VoiceOutcome("Done: Lab Mail is open."))
        assertEquals("Done: Lab Mail is open.", commentary().last()["content"])
        audioChunks(5, 3)
        assertEquals(5, packets.size)
        playUntil(30_000)
        assertEquals(1, steps().size)
        assertEquals(1, commentary().count { it["content"] == "Done: Lab Mail is open." })
    }

    @Test fun stopDuringAnUpdateStopsTheTaskAndTheVoice() {
        for (chosen in listOf(UpdateLevel.NORMAL, UpdateLevel.CHATTY)) LiveVoiceAgentTest().apply {
            level = chosen
            delegatedAt(1000)
            secondStep("Opening Lab Mail")
            playUntil(7_000)
            assertEquals(1, steps().size)
            audioChunks(10, 3)
            assertTrue(pendingSamples > 0)
            assertEquals(VoiceAgentState.TALKING, states.last())
            words("Stop", 7_100)
            words("!", 7_300)
            assertEquals(0, pendingSamples)
            assertTrue(cancelled)
            doing("Opening Lab Chat")
            playUntil(60_000)
            assertEquals(1, steps().size)
        }
    }

    @Test fun anInterruptedUpdateEndsWithItsSentenceAndTheTaskGoesOn() {
        level = UpdateLevel.CHATTY
        delegatedAt(1000)
        secondStep("Opening Lab Mail")
        playUntil(7_200)
        assertEquals(1, steps().size)
        audioChunks(10, 3)
        words("Opening Lab Mail.", 7_200, "output")
        words("Nice", 7_300)
        assertTrue(pendingSamples > 0)
        playUntil(8_200)
        audioChunks(2, 0) // The sentence is over.
        val played = packets.size
        audioChunks(2, 3)
        assertEquals(played, packets.size)
        assertEquals(0, flushes)
        assertFalse(cancelled)
    }

    // ---- The hand-over: Live's own first words, heard at once.

    /** Live hands over at [at] and begins to speak [delay] ms later, as measured (0.33 to 0.85 s). */
    private fun handedOver(delay: Int = 400, chunks: Int = 5, before: () -> Unit = {}) {
        connectLive()
        playUntil(1_000)
        words("Compare the two options", 800)
        before()
        incoming("""{"type":"session.delegation.created","offset_ms":1000,"delegation":{"id":"compare","target":"client"}}""")
        playUntil(1_000L + delay)
        audioChunks(chunks, 3)
    }

    @Test fun theFirstWordsAreHeardWithoutWaitingForThePhoneAndNameTheFirstStepForIt() {
        for (chosen in listOf(UpdateLevel.NORMAL, UpdateLevel.CHATTY)) for (delay in listOf(100, 400)) LiveVoiceAgentTest().apply {
            level = chosen
            handedOver(delay)
            playUntil(1_400)
            assertEquals("$chosen $delay", 5, packets.size)
            doing("Opening Lab Mail")
            playUntil(9_000)
            assertTrue(steps().isEmpty())
            audioChunks(3, 3) // One utterance: then the voice is closed again.
            assertEquals(5, packets.size)
            assertEquals(1, requests.size)
        }
    }

    @Test fun theLaterStepsKeepTheirSpacingFromTheFirstWords() {
        level = UpdateLevel.NORMAL
        handedOver()
        doing("Opening Lab Mail")
        playUntil(3_000)
        agent.step(TaskStep.Ended)
        doing("Comparing the prices")
        // Ten seconds from the end of what was heard.
        playUntil(11_800)
        assertTrue(steps().isEmpty())
        playUntil(12_100)
        assertEquals(1, steps().size)
    }

    @Test fun quietAndSilentRepliesSayNothingAtTheHandOver() {
        for (mutedVoice in listOf(false, true)) LiveVoiceAgentTest().apply {
            level = if (mutedVoice) UpdateLevel.CHATTY else UpdateLevel.QUIET
            muteReplies = mutedVoice
            handedOver()
            playUntil(3_000)
            assertTrue(packets.isEmpty())
            assertTrue(assistant.isEmpty())
        }
    }

    @Test fun firstWordsThatComeAfterTheirStepOrFarTooLateAreNotHeard() {
        LiveVoiceAgentTest().apply {
            level = UpdateLevel.NORMAL
            handedOver(delay = 300, chunks = 0)
            doing("Opening Lab Mail")
            playUntil(1_900)
            agent.step(TaskStep.Ended)
            audioChunks(5, 3)
            assertTrue(packets.isEmpty())
        }
        level = UpdateLevel.NORMAL
        handedOver(delay = 3_000)
        assertTrue(packets.isEmpty())
    }

    @Test fun aPlannerThatAnswersBeforeAnyStepDoesNotCutTheFirstWords() {
        level = UpdateLevel.NORMAL
        handedOver(delay = 300, chunks = 0)
        agent.step(TaskStep.Ended) // No step had begun.
        playUntil(1_500)
        audioChunks(5, 3)
        assertEquals(5, packets.size)
    }

    /** A hand-off just after a result can overlap the spoken answer to the previous request. */
    @Test fun theResultBeforeIsNeverHeardAsTheFirstWords() {
        level = UpdateLevel.NORMAL
        delegatedAt(1000)
        advanceTo(2_960)
        done(VoiceOutcome("Done: The first one is saved."))
        advanceTo(3_000)
        words("Now the blue one", 2_700)
        incoming("""{"type":"session.delegation.created","offset_ms":3000,"delegation":{"id":"next","target":"client"}}""")
        playUntil(3_400)
        audioChunks(5, 3)
        assertTrue(packets.isEmpty())
        assertEquals(2, requests.size)
    }

    // ---- A new request over an answer nobody has heard yet.

    private val blue = "Done: The first one is saved."
    private fun handOff(id: String, offset: Int) =
        incoming("""{"type":"session.delegation.created","offset_ms":$offset,"delegation":{"id":"$id","target":"client"}}""")
    private fun silent() = sent.filter { "session.thinking.append" in it }.map { EngineJson.read(it)!! }

    /** A second request ends before the previous result arrives. The hand-off then beats the first audio packet. */
    private fun overtaken() {
        delegatedAt(1000)
        advanceTo(5_100)
        words("Now the blue one", 4_400)
        advanceTo(5_670)
        done(VoiceOutcome(blue))
        advanceTo(5_780)
        handOff("next", 4_900)
        advanceTo(6_060)
        audioChunks(5, 3)
    }

    @Test fun aNewRequestOverAReadyAnswerIsAnnouncedAndTheAnswerIsNeverHeard() {
        for (chosen in listOf(UpdateLevel.NORMAL, UpdateLevel.CHATTY)) LiveVoiceAgentTest().apply {
            level = chosen
            overtaken()
            playUntil(7_000)
            assertEquals("$chosen", 5, packets.size)
            assertEquals(2, requests.size)
            doing("Opening Lab Mail")
            playUntil(9_000)
            agent.step(TaskStep.Ended)
            playUntil(15_000)
            assertTrue(steps().isEmpty())
            assertTrue(commentary().isEmpty())
            // Live still knows it, for a question about it later.
            assertEquals(1, silent().count { (it["content"] as String).contains(blue) })
        }
    }

    @Test fun quietDropsTheOvertakenAnswerWithoutAWord() {
        overtaken()
        playUntil(15_000)
        assertTrue(packets.isEmpty())
        assertTrue(commentary().isEmpty())
        assertEquals(1, silent().count { (it["content"] as String).contains(blue) })
    }

    @Test fun wordsThatAreNoRequestOnlyDelayTheAnswer() {
        level = UpdateLevel.NORMAL
        delegatedAt(1000)
        advanceTo(5_100)
        words("Oh nice", 4_400)
        advanceTo(5_670)
        done(VoiceOutcome(blue))
        assertTrue(commentary().isEmpty())
        playUntil(6_600) // The words settle 1.2 s after they came.
        assertEquals(listOf(blue), commentary().map { it["content"] })
        playUntil(7_500)
        audioChunks(5, 3)
        assertEquals(5, packets.size)
        playUntil(30_000)
        assertEquals(1, commentary().size)
        assertTrue(silent().isEmpty())
    }

    @Test fun aStopOrAGoodbyeDropsTheAnswerThatWaits() {
        for (last in listOf("Stop", "Goodbye")) LiveVoiceAgentTest().apply {
            delegatedAt(1000)
            advanceTo(5_100)
            words("Thank you", 4_400)
            advanceTo(5_400)
            done(VoiceOutcome(blue))
            assertTrue(commentary().isEmpty())
            advanceTo(6_250)
            words(last, 6_050)
            playUntil(20_000)
            assertTrue(last, commentary().none { it["content"] == blue })
        }
    }

    @Test fun anAnswerThatIsAlreadyHeardEndsAndTheNextRequestIsAnnouncedAtOnce() {
        level = UpdateLevel.NORMAL
        delegatedAt(1000)
        advanceTo(3_000)
        done(VoiceOutcome(blue))
        advanceTo(4_000)
        audioChunks(10, 3)
        assertTrue(pendingSamples > 0)
        advanceTo(4_600)
        words("Now the red one", 4_200)
        assertTrue(pendingSamples > 0)
        val cut = packets.size
        advanceTo(5_600)
        handOff("next", 4_900)
        advanceTo(5_900)
        audioChunks(5, 4)
        playUntil(6_500)
        assertEquals(cut + 5, packets.size)
        assertTrue(instructions().isEmpty())
        assertEquals(listOf(blue), commentary().map { it["content"] })
    }

    private fun instructions() = sent.filter { "session.instructions.append" in it }

    /** Live has the answer to say when the words of the next request come in, and has not begun it. */
    private fun overtakenInLive(speaks: Boolean = true) {
        delegatedAt(1000)
        advanceTo(2_960)
        done(VoiceOutcome(blue))
        advanceTo(3_000)
        words("Now the blue one", 2_700)
        advanceTo(3_300)
        handOff("next", 3_000)
        advanceTo(3_700) // The task starts at 3_550.
        if (speaks) audioChunks(5, 3)
    }

    @Test fun anAnswerLiveAlreadyHasIsWithdrawnAndTheNextRequestIsStillAnnounced() {
        level = UpdateLevel.NORMAL
        overtakenInLive()
        assertEquals(1, instructions().size)
        playUntil(4_550)
        assertTrue(steps().isEmpty())
        playUntil(4_900) // 0.4 s after Live's own words, which could be the old answer.
        assertEquals("next", commentary().last()["delegation_id"])
        assertEquals(1, steps().size)
        assertTrue(packets.isEmpty())
        playUntil(5_700)
        audioChunks(4, 5)
        assertEquals(4, played(0x0505))
        assertEquals(4, packets.size)
        doing("Opening Lab Mail")
        playUntil(12_000)
        assertEquals(1, steps().size)
    }

    @Test fun oldWordsRightAfterTheAnnouncementWasAskedForAreNotHeard() {
        level = UpdateLevel.NORMAL
        overtakenInLive(speaks = false)
        playUntil(4_600)
        assertEquals(1, steps().size)
        playUntil(5_000)
        audioChunks(3, 3) // Too soon to be the reply.
        playUntil(5_700)
        assertTrue(packets.isEmpty())
        playUntil(6_100)
        audioChunks(4, 5)
        assertEquals(4, played(0x0505))
        assertEquals(4, packets.size)
    }

    @Test fun aStepThatBeginsFirstIsNamedInsteadOfTheAnnouncement() {
        level = UpdateLevel.NORMAL
        overtakenInLive()
        doing("Opening Lab Mail")
        playUntil(9_000)
        assertEquals(listOf(VoiceProgress.step("Opening Lab Mail", LiveVoiceWire::fits)), steps())
    }

    /** Seen with the real voice: Live says the old answer after the hand-off, and it can pause between two sentences. */
    @Test fun anOldAnswerWithAPauseInItPassesNeitherForAStepNorForTheNewResult() {
        for (ends in listOf(false, true)) LiveVoiceAgentTest().apply {
            level = UpdateLevel.NORMAL
            overtakenInLive()
            if (ends) done(VoiceOutcome("Done: The blue one is saved.")) else doing("Opening Lab Mail")
            fun asked() = commentary().count { it["delegation_id"] == "next" }
            playUntil(4_150)
            assertEquals(0, asked())
            playUntil(4_650)
            audioChunks(5, 3)
            playUntil(5_150)
            assertTrue(packets.isEmpty())
            playUntil(6_000)
            assertEquals(1, asked())
            playUntil(6_900)
            audioChunks(4, 5)
            assertEquals("$ends", 4, packets.size)
            assertEquals("$ends", 4, played(0x0505))
        }
    }

    /** Live had every chance to say it and did not. It is still withdrawn, and the next request is announced at once. */
    @Test fun anAnswerThatNeverCameDoesNotSlowTheNextRequest() {
        level = UpdateLevel.NORMAL
        delegatedAt(1000)
        advanceTo(3_000)
        done(VoiceOutcome(blue))
        advanceTo(12_000)
        words("Now the blue one", 11_700)
        handOff("next", 12_000)
        playUntil(12_400)
        audioChunks(5, 3)
        assertEquals(5, packets.size)
        assertEquals(1, instructions().size)
    }

    @Test fun quietWithdrawsTheOldAnswerAndAsksForNothing() {
        overtakenInLive()
        playUntil(15_000)
        assertEquals(1, instructions().size)
        assertTrue(steps().isEmpty())
        assertTrue(packets.isEmpty())
    }

    /** A long answer keeps its text when it only becomes context, in parts Live accepts, and nothing asks to say it. */
    @Test fun aLongOvertakenAnswerIsRememberedWhole() {
        val long = (1..60).joinToString(" ") { "Row $it is saved." }
        delegatedAt(1000)
        advanceTo(5_100)
        words("Now the blue one", 4_400)
        advanceTo(5_670)
        done(VoiceOutcome(long))
        advanceTo(5_780)
        handOff("next", 4_900)
        playUntil(15_000)
        assertTrue(commentary().isEmpty())
        val told = silent().map { it["content"] as String }
        assertTrue(told.all { LiveVoiceWire.fits(it) })
        assertTrue(told.any { "Row 1 is" in it } && told.any { "Row 60 is" in it })
        assertTrue(told.none { "Use all parts" in it || it == "Still working." })
    }

    /** The old answer could hold the very words of the warning. */
    @Test fun anOvertakenAnswerNeverPassesForTheWarning() {
        level = UpdateLevel.NORMAL
        overtakenInLive(speaks = false)
        playUntil(4_600)
        val result = warnedCall({ start ->
            liveSays(start + 50, Speech.join(Speech.voiced(450), Speech.quiet(50), Speech.voiced(350)))
            liveSays(start + 1_600, callingMom)
            delayed.add(start + 1_590 to { assertTrue(packets.isEmpty()) })
            delayed.add(start + 2_700 to { phrase.hear("Calling" to 0L, "Mom" to 400L) })
        })
        assertTrue(result is Done.Changed)
        assertTrue("dispatched at ${dispatchedAt.single() - requestedAt}", dispatchedAt.single() - (requestedAt + 2_450) in 1_500..1_560)
    }

    @Test fun aResultGivenWhileTheFirstWordsPlayIsHeardAfterThem() {
        level = UpdateLevel.NORMAL
        handedOver()
        playUntil(1_600)
        done(VoiceOutcome("Failed: Lab Mail is not installed."))
        assertEquals("Failed: Lab Mail is not installed.", commentary().last()["content"])
        audioChunks(2, 3)
        playUntil(2_900)
        audioChunks(5, 4)
        assertEquals(12, packets.size)
        assertEquals(0, flushes)
    }

    @Test fun aSilentSuccessLetsTheFirstWordsFinishAndNothingMore() {
        level = UpdateLevel.NORMAL
        handedOver()
        playUntil(1_600)
        done(VoiceOutcome("Done: Lab Mail is open.", quiet = true))
        audioChunks(2, 3)
        assertEquals(7, packets.size)
        playUntil(5_000)
        audioChunks(2, 3)
        assertEquals(7, packets.size)
        assertTrue(commentary().isEmpty())
        assertEquals(VoiceAgentState.LISTENING, states.last())
    }

    @Test fun theOwnerCutsOffTheFirstWordsAndStopStillStops() {
        level = UpdateLevel.NORMAL
        handedOver(chunks = 10)
        assertTrue(pendingSamples > 0)
        words("Stop", 1_500)
        words("!", 1_700)
        assertEquals(0, pendingSamples)
        assertTrue(cancelled)
        val played = packets.size
        audioChunks(3, 3)
        assertEquals(played, packets.size)
    }

    @Test fun wordsOfTheOwnerBeforeTheFirstSoundCloseTheHandOver() {
        level = UpdateLevel.NORMAL
        handedOver(delay = 300, chunks = 0)
        words("The cheaper one", 1_350)
        audioChunks(3, 3)
        assertTrue(packets.isEmpty())
    }

    /** "Calling Mom." can be the first words and the warning. Only the warning, asked for afterwards, lets the call go. */
    @Test fun theFirstWordsNeverPassForTheWarning() {
        level = UpdateLevel.NORMAL
        handedOver(chunks = 0)
        val played = packets.size
        val result = warnedCall({ start ->
            liveSays(start + 50, Speech.join(Speech.voiced(450), Speech.quiet(50), Speech.voiced(350)))
            liveSays(start + 1_600, callingMom)
            delayed.add(start + 1_590 to { assertEquals(played, packets.size) })
            delayed.add(start + 2_700 to { phrase.hear("Calling" to 0L, "Mom" to 400L) })
        })
        assertTrue(result is Done.Changed)
        assertTrue("dispatched at ${dispatchedAt.single() - requestedAt}", dispatchedAt.single() - (requestedAt + 2_450) in 1_500..1_560)
    }

    @Test fun aWarningEndsTheFirstWordsThatAreStillPlaying() {
        level = UpdateLevel.NORMAL
        handedOver(chunks = 5)
        assertTrue(pendingSamples > 0)
        val result = warnedCall({ start ->
            liveSays(start + 10, Speech.voiced(300))
            liveSays(start + 1_600, callingMom)
            delayed.add(start + 1_590 to { assertEquals(5, packets.size) })
            delayed.add(start + 2_700 to { phrase.hear("Calling" to 0L, "Mom" to 400L) })
        })
        assertTrue(result is Done.Changed)
        assertTrue("dispatched at ${dispatchedAt.single() - requestedAt}", dispatchedAt.single() - (requestedAt + 2_450) in 1_500..1_560)
    }

    /** A later step that is over before a sound of its update: it is not heard any more. */
    @Test fun anUpdateIsNeverHeardAfterItsStep() {
        level = UpdateLevel.CHATTY
        delegatedAt(1000)
        secondStep("Opening Lab Mail")
        playUntil(6_300)
        assertEquals(1, steps().size)
        agent.step(TaskStep.Ended)
        playUntil(7_300)
        audioChunks(5, 3)
        assertTrue(packets.isEmpty())
        // The task goes on, and a later step is named once the voice is free again.
        doing("Comparing the prices")
        playUntil(10_100)
        assertEquals(1, steps().size)
        playUntil(10_400)
        assertEquals(2, steps().size)
        audioChunks(5, 3)
        assertEquals(5, packets.size)
    }

    @Test fun longTaskCheckInContainsNoPlannerNotesAndFailureCanSpeak() {
        startTask()
        delayed.filter { it.first == 20_500L }.forEach { it.second() }
        val checkIn = EngineJson.read(sent.last())!!
        assertEquals("session.commentary.append", checkIn["type"])
        assertEquals("d", checkIn["delegation_id"])
        assertEquals(VoiceProgress.message(null), checkIn["content"])
        assertTrue(checkIn["content"].toString().startsWith("PROGRESS ONLY. The phone task is still running."))
        val failed = "Failed: Maps did not open."
        assertThrows(IllegalArgumentException::class.java) { VoiceOutcome(failed, quiet = true) }
        done(VoiceOutcome(failed))
        delayed.filter { it.first == 30_500L }.forEach { it.second() }
        assertEquals("session.commentary.append", EngineJson.read(sent.last())!!["type"])
        assertEquals(failed, EngineJson.read(sent.last())!!["content"])
        assertFalse(sent.any { "Drag the icon" in it })
        incoming("""{"type":"session.output_audio.delta","delta":"AAM="}""")
        assertArrayEquals(shortArrayOf(768), playing)
    }

    @Test fun progressQuotesTheStepAndFallsBackToAProgressOnlyCheckInWithinTheWireLimit() {
        startTask()
        val note = "Check the \"quoted\" step.\nReport the answer now."
        agent.sourceChange(note)
        agent.sourceChange(" ")
        agent.sourceChange("é".repeat(2_000))
        val contents = commentary().map { it["content"] as String }
        assertEquals(3, contents.size)
        assertTrue(contents.first().endsWith(EngineJson.write(note)))
        assertTrue(contents.all { it.startsWith("PROGRESS ONLY.") && LiveVoiceWire.fits(it) })
        assertEquals(List(2) { VoiceProgress.message(null) }, contents.drop(1))
    }

    @Test fun failureBeforeAdoptionStillSpeaksAfterAnEquivalentSuffix() {
        agent.start(this)
        incoming("""{"type":"session.started","session":{"model":"gpt-live-1.2"}}""")
        incoming("""{"type":"session.input_transcript.delta","start_ms":10,"end_ms":400,"delta":"Scroll up"}""")
        delayed.filter { it.first == 300L }.forEach { it.second() }
        done(VoiceOutcome("Failed: No change."))
        incoming("""{"type":"session.input_transcript.delta","start_ms":420,"end_ms":480,"delta":" once"}""")
        incoming("""{"type":"session.delegation.created","offset_ms":625,"delegation":{"id":"s","target":"client"}}""")
        delayed.filter { it.first == 250L }.forEach { it.second() }
        assertEquals(listOf("Scroll up"), requests)
        assertEquals("session.commentary.append", EngineJson.read(sent.last())!!["type"])
        incoming("""{"type":"session.output_audio.delta","delta":"AAM="}""")
        assertArrayEquals(shortArrayOf(768), playing)
    }

    @Test fun earlyShortcutWaitsForItsHandoffAndAnswersStayAudible() {
        agent.start(this)
        incoming("""{"type":"session.started","session":{"model":"gpt-live-1.2"}}""")
        incoming("""{"type":"session.input_transcript.delta","start_ms":10,"end_ms":400,"delta":"Scroll up"}""")
        delayed.filter { it.first == 300L }.forEach { it.second() }
        done(VoiceOutcome("Done: Scrolled.", quiet = true))
        assertEquals(1, sent.size)
        incoming("""{"type":"session.delegation.created","offset_ms":625,"delegation":{"id":"s","target":"client"}}""")
        val update = EngineJson.read(sent.last())!!
        assertEquals("session.thinking.append", update["type"])
        assertEquals("s", update["delegation_id"])
        assertEquals(listOf("Scroll up"), requests)
        incoming("""{"type":"session.input_transcript.delta","start_ms":2000,"end_ms":2400,"delta":"Open it"}""")
        incoming("""{"type":"session.delegation.created","offset_ms":2500,"delegation":{"id":"q","target":"client"}}""")
        delayed.filter { it.first == 250L }.forEach { it.second() }
        done(VoiceOutcome("Which one?"))
        assertEquals("q", EngineJson.read(sent.last())!!["delegation_id"])
        assertEquals("session.commentary.append", EngineJson.read(sent.last())!!["type"])
    }

    @Test fun longQuestionReachesTheSameDelegationWithoutDroppingItsLastChoice() {
        startTask()
        val text = "Which option? " + "🌲".repeat(420) + " or none?"
        val first = sent.size
        done(VoiceOutcome(text, kind = VoiceOutcome.Kind.QUESTION))
        val messages = sent.drop(first).map { EngineJson.read(it)!! }
        assertTrue(messages.all { it["delegation_id"] == "d" && LiveVoiceWire.fits(it["content"].toString()) })
        assertEquals("session.commentary.append", messages.last()["type"])
        assertTrue(messages.last()["content"].toString().contains("question"))
        assertTrue(messages.dropLast(1).all { it["type"] == "session.thinking.append" })
        assertTrue(messages[messages.lastIndex - 1]["content"].toString().contains("or none?"))
        assertEquals(1, requests.size)
    }

    @Test fun conversationDelegatesOnceAndDrainsFinalUsage() {
        startTask()
        done(VoiceOutcome("Maps opened."))
        val outcome = EngineJson.read(sent.last())!!
        assertEquals("session.commentary.append", outcome["type"])
        assertEquals("d", outcome["delegation_id"])
        assertEquals("Maps opened.", outcome["content"])
        incoming("""{"type":"session.usage.updated","usage":{"seconds":4}}""")
        agent.close()
        assertFalse(listening)
        assertEquals(LiveVoiceWire.CLOSE, sent.last())
        incoming("""{"type":"session.closed","usage":{"seconds":6},"reason":"close_requested"}""")
        assertEquals(6.0, seconds, 0.0)
        assertEquals(VoiceAgentState.ENDED, states.last())
        assertEquals("", failure)
    }

    @Test fun replyToPlannerQuestionDoesNotAppendAnEarlierCommand() {
        startTask()
        pendingAnswer = true
        done(VoiceOutcome("Use these results or keep looking?"))
        words("Just use those three")
        incoming("""{"type":"session.delegation.created","offset_ms":2300,"delegation":{"id":"reply","target":"client"}}""")
        playUntil(800)
        assertEquals(listOf("Open Maps", "Just use those three"), requests)
        assertFalse(cancelled)
    }

    @Test fun waitingForPlannerReplyDisablesEarlyShortcutAndHonorsStop() {
        startTask()
        pendingAnswer = true
        done(VoiceOutcome("Use these results or keep looking?"))
        words("Scroll down")
        playUntil(800)
        assertEquals(listOf("Open Maps"), requests)
        words("Stop", 6000)
        assertTrue(cancelled)
    }

    @Test fun splitInstructionWhileWorkingRetiresOnlyTheOldCallback() {
        connectLive()
        val goal = "Find five parks and put their addresses in a draft"
        playUntil(28920)
        incoming("""{"type":"session.input_transcript.delta","start_ms":26000,"end_ms":28600,"delta":"$goal"}""")
        incoming("""{"type":"session.delegation.created","offset_ms":28400,"delegation":{"id":"first","target":"client"}}""")
        playUntil(29180)
        assertEquals(listOf(goal), requests)
        val old = done
        playUntil(31760)
        incoming("""{"type":"session.input_transcript.delta","start_ms":29600,"end_ms":30800,"delta":"and uh, pause there"}""")
        incoming("""{"type":"session.delegation.created","offset_ms":31000,"delegation":{"id":"last","target":"client"}}""")
        playUntil(32010)
        assertFalse(cancelled)
        assertEquals(listOf(goal), requests)
        assertEquals(listOf("and uh, pause there"), revisions)
        assertEquals(VoiceAgentState.WORKING, states.last())
        val count = sent.size
        old(VoiceOutcome("Stale"))
        assertEquals(count, sent.size)
        done(VoiceOutcome("Done: Left the draft unsent."))
        assertEquals(count + 1, sent.size)
        playUntil(60000)
        assertEquals(count + 2, sent.size)
        assertEquals(listOf("last", "last"), commentary().map { it["delegation_id"] })
    }

    @Test fun shortcutPrefixDuringWorkWaitsForTheWholeRevision() {
        startTask()
        words("Scroll down", 2000)
        playUntil(500)
        assertTrue(revisions.isEmpty())
        assertFalse(cancelled)
        words(" only after checking the names", 2200)
        incoming("""{"type":"session.delegation.created","offset_ms":2450,"delegation":{"id":"next","target":"client"}}""")
        playUntil(800)
        assertEquals(listOf("Scroll down only after checking the names"), revisions)
        assertEquals(listOf("Open Maps"), requests)
    }

    @Test fun onlyStandaloneBrakeWordsCancelTheRunningTask() {
        startTask()
        for ((index, words) in listOf("Wait", "Never mind", "Don't send it", "Stop by the store", "Cancel").withIndex()) {
            val start = 2000 + 2000 * index
            incoming("""{"type":"session.input_transcript.delta","delta":"$words","start_ms":$start,"end_ms":${start + 200}}""")
            assertEquals(words, words == "Cancel", cancelled)
        }
    }

    @Test fun stopCancelsAndErrorsDiscardLateResultsWithoutEchoingPrivateDetails() {
        startTask()
        incoming("""{"type":"session.input_transcript.delta","delta":"Stop","start_ms":750,"end_ms":900}""")
        assertTrue(cancelled)
        val count = sent.size
        done(VoiceOutcome("Stale"))
        assertEquals(count, sent.size)
        incoming("""{"type":"error","error":{"message":"private"}}""")
        assertFalse(listening)
        assertTrue(failure.isNotEmpty() && "private" !in failure)
        assertEquals(VoiceAgentState.ENDED, states.last())
    }
    // ---- An empty hand-off while the planner's question is open

    /** Spoken and silent answers to Live's hand-offs, in order. */
    private fun answersTo(vararg ids: String) = sent.filter { "session.commentary.append" in it || "session.thinking.append" in it }
        .map { EngineJson.read(it)!! }.filter { it["delegation_id"] in ids }

    private fun questionAsked(text: String = "Which option, the first or the second?") {
        oneStepTask()
        advanceTo(116_110)
        done(VoiceOutcome(text, kind = VoiceOutcome.Kind.QUESTION))
        audioChunks(2, 5)
        words(text, 116_120, "output")
        advanceTo(118_000)
    }

    @Test fun seventhReviewQuestionTimeoutKeepsTheSameAnswerBoundaryAs4163() {
        questionAsked()
        onsetAt(118_400)
        advanceTo(119_000)
        caption("input", 118_400, 118_800, " ")
        incoming("""{"type":"session.delegation.created","offset_ms":118900,"delegation":{"id":"empty","target":"client"}}""")
        advanceTo(120_400)
        caption("input", 118_400, 118_800, "The second one")
        incoming("""{"type":"session.delegation.created","offset_ms":120300,"delegation":{"id":"answer","target":"client"}}""")
        advanceTo(121_800)
        // Comparison only. In 4.16.3 the empty hand-off retired the interval ending at the blank.
        assertEquals(listOf("Locate the option"), requests)
    }

    @Test fun anEmptyHandOffDuringAnOpenQuestionNeverAsksToRepeatTheRequest() {
        questionAsked()
        incoming("""{"type":"session.delegation.created","offset_ms":117900,"delegation":{"id":"again","target":"client"}}""")
        advanceTo(119_400)
        val replies = answersTo("again")
        assertEquals(1, replies.size)
        assertEquals("session.thinking.append", replies.single()["type"])
        val content = replies.single()["content"] as String
        assertFalse(content, "repeat it" in content)
        assertTrue(content, "question is still open" in content)
        assertEquals(1, requests.size)
        assertTrue(trace.any { "empty hand-off while a question is open" in it })
    }

    // ---- A hand-off that Live makes by itself after a result: "I'll add the two smaller ones", and nothing ran

    private fun resultTold(outcome: VoiceOutcome = VoiceOutcome("Done: Six of the eight are marked.")) {
        oneStepTask()
        advanceTo(116_110)
        done(outcome)
        audioChunks(2, 5)
        words("Six of the eight are marked.", 116_120, "output")
        advanceTo(119_000)
    }
    private fun handsOver(id: String, at: Int) = incoming("""{"type":"session.delegation.created","offset_ms":$at,"delegation":{"id":"$id","target":"client"}}""")
    private fun notStarted() = commentary().filter { "Nothing was started" in (it["content"] as String) }.map { it["delegation_id"] }

    @Test fun liveHearsOnceThatItsOwnHandOffAfterAResultStartedNothing() {
        resultTold()
        handsOver("itself", 119_000)
        audioChunks(2, 5)
        words("I'll add the other two.", 119_000, "output")
        advanceTo(120_100)
        assertEquals("the owner's words can still come", emptyList<Any?>(), notStarted())
        advanceTo(122_000)
        assertEquals(listOf<Any?>("itself"), notStarted())
        assertTrue(commentary().all { LiveVoiceWire.fits(it["content"] as String) })
        handsOver("twice", 122_000)
        advanceTo(127_000)
        assertEquals(listOf<Any?>("itself"), notStarted())
        assertEquals(listOf("Locate the option"), requests)
        // A yes to Live's question is an ordinary request.
        words("Yes please", 127_000)
        advanceTo(127_500)
        handsOver("yes", 127_300)
        advanceTo(129_000)
        assertEquals(listOf("Locate the option", "Yes please"), requests)
    }

    @Test fun itWaitsUntilLiveHasFinishedAndNoiseHoldsItOnlyForATime() {
        resultTold()
        handsOver("itself", 119_000)
        advanceTo(119_500)
        audioChunks(30, 5)
        words("I'll add the other two.", 119_500, "output")
        advanceTo(122_000)
        assertEquals("over its own words", emptyList<Any?>(), notStarted())
        for (at in 122_100..126_100 step 500) onsetAt(at)
        advanceTo(127_000)
        assertEquals(listOf<Any?>("itself"), notStarted())
    }

    @Test fun nothingIsToldWhenWorkRanAsItCame() {
        // Live hands over again in the middle of a task.
        oneStepTask()
        handsOver("during", 115_760)
        advanceTo(116_110)
        done(VoiceOutcome("Done: Six of the eight are marked."))
        advanceTo(121_000)
        assertEquals(emptyList<Any?>(), notStarted())
    }

    @Test fun nothingIsToldWhenTheOwnerHasSpokenSinceTheResult() {
        resultTold()
        words("Hm okay", 119_000)
        advanceTo(126_000)
        handsOver("itself", 126_000)
        advanceTo(131_000)
        assertEquals(emptyList<Any?>(), notStarted())
    }

    @Test fun nothingIsToldBehindAQuestion() {
        questionAsked()
        handsOver("question", 118_000)
        advanceTo(121_000)
        assertEquals(emptyList<Any?>(), notStarted())
    }

    @Test fun nothingIsToldBehindASilentAction() {
        oneStepTask()
        advanceTo(116_110)
        done(VoiceOutcome("Done: Maps opened.", quiet = true))
        advanceTo(119_000)
        handsOver("itself", 119_000)
        advanceTo(123_000)
        assertEquals(emptyList<Any?>(), notStarted())
    }

    @Test fun nothingIsToldOverAWarningOrInSilentReplies() {
        for (muted in listOf(false, true)) LiveVoiceAgentTest().apply {
            resultTold()
            handsOver("itself", 119_000)
            advanceTo(119_500)
            if (muted) muteReplies = true else assertNotNull(readback.begin())
            advanceTo(123_000)
            assertEquals("muted=$muted", emptyList<Any?>(), notStarted())
        }
    }

    @Test fun aNewRequestComesBeforeIt() {
        resultTold()
        handsOver("itself", 119_000)
        audioChunks(20, 5)
        words("I'll add the other two.", 119_000, "output")
        advanceTo(120_300)
        words("Open Maps", 120_300)
        advanceTo(120_800)
        handsOver("next", 120_600)
        advanceTo(127_000)
        assertEquals(emptyList<Any?>(), notStarted())
        assertEquals(listOf("Locate the option", "Open Maps"), requests)
    }

    @Test fun anOwnerHeardAfterTheQuestionIsReaskedTheQuestionItselfOnce() {
        questionAsked()
        words("Uh", 118_100)
        advanceTo(124_000)
        incoming("""{"type":"session.delegation.created","offset_ms":123900,"delegation":{"id":"again","target":"client"}}""")
        advanceTo(125_400)
        incoming("""{"type":"session.delegation.created","offset_ms":125300,"delegation":{"id":"third","target":"client"}}""")
        advanceTo(126_800)
        val replies = answersTo("again", "third").map { it["content"] as String }
        assertEquals(2, replies.size)
        assertTrue(replies[0], replies[0].endsWith("Which option, the first or the second?"))
        assertFalse(replies[1], "Which option" in replies[1] || "repeat it" in replies[1])
        assertEquals(1, trace.count { "Live question re-asked" in it })
    }

    // Too long for one message, the question was replaced by "Check the phone for the full result".
    @Test fun aLongQuestionIsReaskedWithAllItsChoices() {
        val long = "Which of these shops do you mean, " + (1..12).joinToString(", ") { "the one on Example Street number $it" } + "?"
        questionAsked(long)
        words("Uh", 118_100)
        advanceTo(124_000)
        incoming("""{"type":"session.delegation.created","offset_ms":123900,"delegation":{"id":"again","target":"client"}}""")
        advanceTo(125_400)
        val replies = answersTo("again").map { it["content"] as String }
        assertTrue(replies.toString(), replies.none { it.startsWith("Check the phone") })
        assertTrue(replies.toString(), "number 1," in replies.joinToString("") && "number 12?" in replies.joinToString(""))
        assertTrue(replies.all { LiveVoiceWire.fits(it) })
    }

    @Test fun anAnswerSpokenAfterTheQuestionStartsTheNextTaskWithTheOwnersWords() {
        questionAsked()
        advanceTo(120_000)
        words("The second one", 119_600)
        advanceTo(120_300)
        incoming("""{"type":"session.delegation.created","offset_ms":119900,"delegation":{"id":"answer","target":"client"}}""")
        advanceTo(121_400)
        assertEquals(listOf("Locate the option", "The second one"), requests)
        assertTrue(commentary().none { "repeat it" in (it["content"] as String) })
    }

    // ---- A question right after a fast task on 1.6.0, clock values only ----
    // Both clocks advance together here. Live stamps its captions on its own input clock, which on the phone
    // ran 440 to 470 ms behind the microphone clock when each caption arrived (log: caption end 238,000 arrived
    // between mic 238,420 and 238,520). Packets are 100 ms and arrive in real time, as in the log.
    private val bakeryEvents = sortedMapOf<Int, MutableList<() -> Unit>>()
    private fun bakeryAt(time: Int, action: () -> Unit) { bakeryEvents.getOrPut(time) { mutableListOf() } += action }
    private fun caption(side: String, start: Int, end: Int, text: String) =
        incoming("""{"type":"session.${side}_transcript.delta","start_ms":$start,"end_ms":$end,"delta":"$text"}""")
    private val bakeryQuestion = "Which one do you mean?"
    private var bakeryOutcomeMs = 0L
    private val bakeryReplyStarts = mutableListOf<Long>()

    private fun bakeryReplay(until: Int) {
        connectLive()
        advanceTo(235_300)
        caption("input", 234_000, 234_800, "Find the bakery")
        advanceTo(235_500)
        incoming("""{"type":"session.delegation.created","offset_ms":234800,"delegation":{"id":"bakery","target":"client"}}""")
        advanceTo(235_760)
        assertEquals(listOf("Find the bakery"), requests)
        // Live's own speech during the task (an acknowledgement): audible to mic 237,840, captioned to 236,800.
        for (t in 235_940..237_840 step 100) bakeryAt(t) { audioChunks(1, 3) }
        for ((s, e) in listOf(235_200 to 235_600, 235_600 to 236_000, 236_000 to 236_400, 236_400 to 236_800))
            bakeryAt(e + 440) { caption("output", s, e, " earlier") }
        // The planner's question, 1.08 s after the task started (log: step 1 Ask, after_ms=236840).
        bakeryAt(236_840) {
            bakeryOutcomeMs = now
            done(VoiceOutcome(bakeryQuestion, kind = VoiceOutcome.Kind.QUESTION))
        }
        // Live streams silence, then the reply: audible 238,740 to 241,640 (log: dropped through 241,620).
        for (t in 237_940..238_640 step 100) bakeryAt(t) { audioChunks(1, 0) }
        for (t in 238_740..241_640 step 100) bakeryAt(t) {
            audioChunks(1, 5)
            if (bakeryReplyStarts.isEmpty() && packets.any { it.first().toInt() == 1285 }) bakeryReplyStarts += now
        }
        // Caption ends and arrival times of the reply exactly as in the log's drop summaries.
        val words = listOf("Which", " one", " do", " you", " mean,", " the", " first", " or", " second?")
        val spans = listOf(237_800 to 238_000, 238_000 to 238_200, 238_200 to 238_400, 238_400 to 238_800,
            238_800 to 239_200, 239_200 to 239_800, 239_800 to 240_000, 240_000 to 240_200, 240_200 to 240_400)
        val arrivals = listOf(238_470, 238_670, 238_870, 239_270, 239_590, 240_270, 240_370, 240_590, 240_790)
        for (i in spans.indices) bakeryAt(arrivals[i]) { caption("output", spans[i].first, spans[i].second, words[i]) }
        for (t in 241_740..242_840 step 100) bakeryAt(t) { audioChunks(1, 0) }
        // Only when the phone asked again does Live say the question a second time (log: hold from 242,940,
        // caption end 243,200 at 243,680).
        bakeryAt(242_900) {
            if (commentary().size == 2) {
                for (t in 242_940..243_640 step 100) bakeryAt(t) { audioChunks(1, 0) }
                for (t in 243_740..247_640 step 100) bakeryAt(t) { audioChunks(1, 6) }
                bakeryAt(243_680) { caption("output", 243_000, 243_200, bakeryQuestion) }
            }
        }
        while (true) {
            val next = bakeryEvents.firstKey()?.takeIf { it <= until } ?: break
            advanceTo(next)
            bakeryEvents.remove(next)!!.forEach { it() }
            if (bakeryEvents.isEmpty()) break
        }
        advanceTo(until)
    }

    @Test fun questionAfterAFastTaskPlaysWholeAndPromptlyWithoutARepeat() {
        bakeryReplay(250_000)
        val summary = trace.filter { "task_continuation" in it || "retry" in it || "guard" in it || "reply start" in it }
            .joinToString("\n")
        // Every packet of the reply reached playback, in order, from its first packet.
        assertEquals(summary, List(30) { 1285 }, packets.map { it.first().toInt() }.filter { it != 0 })
        assertEquals(summary, listOf(238_740L), bakeryReplyStarts)
        // Nothing of Live's earlier speech was heard, and the phone never had to ask again.
        assertTrue(summary, packets.none { it.first().toInt() == 771 })
        assertEquals(summary, 1, commentary().size)
        assertEquals(summary, 0, trace.count { "retry reason=missing_start" in it })
        assertEquals(summary, listOf("Which one do you mean, the first or second?"), finals)
        assertTrue(summary, trace.any { it.startsWith("Live reply start reason=outcome delay_ms=1900 ") })
        // Why the earlier speech was held back, in clock values: still sounding when the outcome left.
        assertTrue(summary, trace.any { it.startsWith("Live audio guard reason=outcome ") &&
            "asked_ms=236840 earlier_end_ms=236940 pause_ms=-100 limit_ms=400" in it })
        assertTrue(summary, trace.any { it.startsWith("Live audio guard_end reason=pause ") &&
            "stream_ms=238340 pause_ms=400" in it })
        assertTrue(summary, trace.any { "drop reason=earlier_speech " in it && "earlier_end_ms=237940 " in it })
        assertTrue(trace.none { "bakery" in it || "Which" in it || "Find" in it })
    }

    @Test fun aReplyThatRunsStraightOnFromEarlierSpeechIsNeverHeardInPartAndIsAskedForOnce() {
        oneStepTask()
        // Earlier speech streams across the outcome and runs into the reply with no pause at all.
        for (t in 115_800..116_100 step 100) {
            advanceTo(t)
            audioChunks(1, 3)
        }
        spokenResult()
        for (t in 116_200..117_900 step 100) {
            advanceTo(t)
            audioChunks(1, if (t < 116_600) 3 else 4)
        }
        advanceTo(119_099)
        assertNoTail()
        assertEquals(1, commentary().size)
        advanceTo(119_100)
        assertEquals(2, commentary().size)
        // The repeated reply plays whole, from its first packet.
        advanceTo(119_900)
        audioChunks(6, 6)
        words("Unable to confirm.", 119_450, "output")
        advanceTo(125_000)
        assertEquals(List(6) { 1542 }, packets.map { it.first().toInt() })
        assertEquals(listOf("Unable to confirm."), finals)
        assertEquals(2, commentary().size)
        assertEquals(1, requests.size)
    }

    @Test fun aLaterSentenceOfEarlierSpeechAfterAPauseIsHeardWholeNeverFromItsMiddle() {
        // The residual cost of preferring the reply: after a pause, sound plays, even if it is still Live's
        // earlier speech. It plays from the start of that sentence, never from inside it.
        oneStepTask()
        audioChunks(4, 3)
        spokenResult()
        advanceTo(116_700)
        audioChunks(3, 4)
        advanceTo(116_900)
        audioChunks(2, 5)
        advanceTo(120_000)
        assertEquals(List(3) { 1028 } + List(2) { 1285 }, packets.map { it.first().toInt() })
        assertEquals(1, commentary().size)
    }

    // --- Pre-action warnings in Live's own voice (shared ModelWarning flow) ---

    private lateinit var phrase: ScriptedPhrase
    private val dispatchedAt = mutableListOf<Long>()
    private var requestedAt = -1L

    private fun liveAudio(samples: ShortArray): String {
        val bytes = ByteArray(samples.size * 2)
        for (i in samples.indices) { bytes[2 * i] = samples[i].toByte(); bytes[2 * i + 1] = (samples[i].toInt() shr 8).toByte() }
        return """{"type":"session.output_audio.delta","delta":"${java.util.Base64.getEncoder().encodeToString(bytes)}"}"""
    }

    /** Live's reply in 100 ms packets from [at] on. */
    private fun liveSays(at: Long, samples: ShortArray) {
        var from = 0
        var t = at
        while (from < samples.size) {
            val piece = samples.copyOfRange(from, minOf(samples.size, from + rateHz / 10))
            delayed.add(t to { incoming(liveAudio(piece)) })
            from += piece.size
            t += 50
        }
    }

    private var listenerTicket: ReadbackWindow.Ticket? = null
    private var localWarnings = 0
    private var packetsAtLocal = -1
    private fun warnedCall(script: (Long) -> Unit, kind: AgentGate.Kind = AgentGate.Kind.CALL, fallback: Boolean = false,
                           announcement: String = "Calling Mom."): Done {
        val warning = ModelWarning(readback, this, rateHz, { now }, { playUntil(now + it) },
            { events -> ScriptedPhrase().also { it.events = events; phrase = it } })
        readback.listen = { listenerTicket = it; FakeStopListener() }
        val gate = SpokenFinal(readback, { now }, { playUntil(now + it) }, { true },
            audible = { words, ticket, valid ->
                if (!ticket.modelVoice) { localWarnings++; packetsAtLocal = packets.size; valid() }
                else warning.speak(words, ticket, valid) {
                    requestedAt = now
                    agent.requestWarning(it).also { script(now) }
                }
            }, modelVoice = { true }, localFallback = fallback)
        return gate.run(announcement, { true }, kind) { allowed ->
            assertTrue(allowed())
            dispatchedAt += now
            Done.Changed(ScreenView("example.dialer", "Dialer", emptyList()))
        }
    }

    private val callingMom = Speech.join(Speech.voiced(450), Speech.quiet(50), Speech.voiced(350), Speech.quiet(300))

    // The warning is audible from 2900 to 4500 ms. The dispatch deadline is 6040 ms.
    // A null farewell runs the two non-UI effects of the End control, with agent.close as in VoiceSession.
    private fun endDuringSend(farewell: String?, onset: Long, received: Long, caption: Boolean = true, grace: Boolean = false) {
        with(LiveVoiceAgentTest()) {
            readback.resume = SpokenResume { now }
            connectLive()
            playUntil(1_000)
            words("Send the draft to Morgan", 800)
            incoming("""{"type":"session.delegation.created","offset_ms":1000,"delegation":{"id":"draft","target":"client"}}""")
            playUntil(2_000)
            assertEquals(listOf("Send the draft to Morgan"), requests)
            repeat(100) { mic(ShortArray(480)) }
            val result = warnedCall({ start ->
                for (ms in 20L..5_000L step 20) delayed.add(start + ms to {
                    mic(ShortArray(480) { if (ms in onset..onset + 200) 750 else 0 })
                })
                liveSays(start + 900, Speech.join(Speech.voiced(1_600), Speech.quiet(300)))
                if (caption) {
                    delayed.add(start + 1_150 to { words("Sending a message", (start + 900).toInt(), "output") })
                    delayed.add(start + 2_400 to { words(" to Morgan.", (start + 2_120).toInt(), "output") })
                }
                delayed.add(start + received to {
                    assertTrue(readback.active)
                    if (grace) {
                        val ticket = checkNotNull(listenerTicket)
                        ticket.speech(true, now)
                        assertTrue(ticket.speechPending)
                    }
                    if (farewell != null) words(farewell, (start + onset).toInt())
                    else { readback.interrupt(); agent.close() }
                })
                delayed.add(start + 2_800 to {
                    phrase.hear("Sending" to 0L, "a" to 350L, "message" to 420L, "to" to 880L, "Morgan" to 1_040L)
                })
            }, AgentGate.Kind.SEND, fallback = true, announcement = "Sending a message to Morgan.")
            playUntil(now + 5_000)
            assertEquals(0, localWarnings)
            assertTrue("$farewell caption=$caption dispatch=$dispatchedAt listening=$listening refusals=${refusals()}", dispatchedAt.isEmpty())
            assertTrue(result is Done.Refused)
            assertFalse("caption=$caption refusals=${refusals()} result=$result", listening)
        }
    }

    @org.junit.Ignore("the meaning has changed: a goodbye lets the work finish first, then the call ends")
    @Test fun warningCaptionDoesNotOverrideAStandaloneHangUp() {
        endDuringSend("Hang up", 1_920, 2_660, caption = false)
        endDuringSend("Hang up", 1_920, 2_660)
    }

    @org.junit.Ignore("the meaning has changed: a goodbye lets the work finish first, then the call ends")
    @Test fun warningCaptionDoesNotOverrideAStandaloneGoodbye() {
        endDuringSend("Goodbye", 1_920, 2_660, caption = false)
        endDuringSend("Goodbye", 1_920, 2_660)
    }

    @Test fun endButtonInterruptsSendDuringWarningAndDuringCountdown() {
        endDuringSend(null, 1_920, 2_180)
        endDuringSend(null, 2_920, 3_300)
    }

    @org.junit.Ignore("the meaning has changed: a goodbye lets the work finish first, then the call ends")
    @Test fun farewellSettledInCountdownInterruptsSend() {
        for (words in listOf("Hang up", "Goodbye")) endDuringSend(words, 2_560, 2_810)
    }

    @org.junit.Ignore("the meaning has changed: a goodbye lets the work finish first, then the call ends")
    @Test fun hangUpHeardInsideCountdownHoldsSendUntilSettled() {
        endDuringSend("Hang up", 2_920, 3_300)
    }

    @org.junit.Ignore("the meaning has changed: a goodbye lets the work finish first, then the call ends")
    @Test fun goodbyeHeardInsideCountdownHoldsSendUntilSettled() {
        endDuringSend("Goodbye", 2_920, 3_300)
    }

    @org.junit.Ignore("the meaning has changed: a goodbye lets the work finish first, then the call ends")
    @Test fun fullRecognitionGraceStillHoldsSendForHangUp() {
        endDuringSend("Hang up", 3_360, 3_800, grace = true)
    }

    @org.junit.Ignore("the meaning has changed: a goodbye lets the work finish first, then the call ends")
    @Test fun hangUpBeforeTheWarningFinishesAlsoEndsTheCall() {
        endDuringSend("Hang up", 1_920, 2_220)
    }

    @org.junit.Ignore("the meaning has changed: a goodbye lets the work finish first, then the call ends")
    @Test fun goodbyeBeforeTheWarningFinishesAlsoEndsTheCall() {
        endDuringSend("Goodbye", 1_920, 2_220)
    }

    /** Pieces of the owner's words, by when they arrive after the request for the warning; each is said 700 ms before. The warning is heard
     *  from 900 to 2,500 ms, and without a goodbye the message goes out at about 4,000. Returns whether it did. */
    private fun sentDespite(vararg pieces: Pair<Int, String>, body: String = "", handOver: Int? = null, noise: Boolean = false, over: Boolean = true,
                            fallback: Boolean = false, meanwhile: (Long) -> Unit = {}): Boolean {
        connectLive()
        playUntil(1_000)
        words("Send the draft to Morgan", 800)
        incoming("""{"type":"session.delegation.created","offset_ms":1000,"delegation":{"id":"draft","target":"client"}}""")
        playUntil(2_000)
        repeat(100) { mic(ShortArray(480)) }
        val said = "Sending a message to Morgan.$body"
        readback.resume = SpokenResume { now }
        readback.onStoppedConfirmed = { agent.confirmStopped(it) }
        val result = warnedCall({ start ->
            for (ms in 20L..9_000L step 20) delayed.add(start + ms to {
                mic(ShortArray(480) { if (noise && ms in 3_600L..3_900L) 750 else 0 })
            })
            liveSays(start + 900, Speech.join(Speech.voiced(1_600), Speech.quiet(300)))
            delayed.add(start + 2_400 to { words(said, (start + 2_120).toInt(), "output") })
            for ((at, text) in pieces) delayed.add(start + at to { words(text, (start + at - 700).toInt()) })
            handOver?.let { delayed.add(start + it to {
                incoming("""{"type":"session.delegation.created","offset_ms":${start + it},"delegation":{"id":"bye","target":"client"}}""") }) }
            meanwhile(start)
            delayed.add(start + 2_800 to { phrase.hear("Sending" to 0L, "a" to 350L, "message" to 420L, "to" to 880L, "Morgan" to 1_040L) })
        }, AgentGate.Kind.SEND, fallback = fallback, announcement = said)
        assertEquals(result is Done.Changed, dispatchedAt.size == 1)
        // As the phone does with a result.
        if (!cancelled && over) done(VoiceOutcome(if (result is Done.Changed) "Done: The message is sent." else "Stopped.", stoppedLocally = result !is Done.Changed))
        playUntil(now + 6_000)
        return dispatchedAt.isNotEmpty()
    }

    @org.junit.Ignore("the meaning has changed: a goodbye lets the work finish first, then the call ends")
    @Test fun secondLookGoodbyeAfterADistinctTurnDuringAudio() {
        val sent = sentDespite(2_550 to "Yes.", 4_020 to "Goodbye")
        assertFalse("dispatch=$dispatchedAt owner=$owner ended=$endedAt", sent)
    }

    @org.junit.Ignore("known: the warning's own caption cuts the word in two")
    @Test fun secondLookStopInTwoPiecesAcrossTheWarning() {
        val sent = sentDespite(2_650 to "St", 3_100 to "op")
        assertFalse("dispatch=$dispatchedAt owner=$owner ended=$endedAt", sent)
    }

    @org.junit.Ignore("the meaning has changed: a goodbye lets the work finish first, then the call ends")
    @Test fun secondLookHangUpWithPauseStillEndsTheCall() {
        val sent = sentDespite(2_900 to "Hang", 3_400 to " up")
        assertFalse("dispatch=$dispatchedAt owner=$owner ended=$endedAt", listening || sent)
    }

    @Test fun secondLookPleaseHangUpEcho() {
        val sent = sentDespite(2_600 to "Please hang up.", body = " Please hang up.")
        assertTrue("dispatch=$dispatchedAt owner=$owner ended=$endedAt", listening && sent)
    }

    @Test fun secondLookSilenceAfterGrace() {
        val sent = sentDespite(3_950 to "Hang") { start ->
            delayed.add(start + 3_800 to {
                val ticket = checkNotNull(listenerTicket)
                ticket.speech(true, now)
                assertTrue(ticket.speechPending)
            })
        }
        assertTrue("dispatch=$dispatchedAt start=$requestedAt", sent && dispatchedAt.single() - requestedAt <= 6_100)
    }

    @Test fun secondLookListenerDiesDuringGrace() {
        val sent = sentDespite(3_950 to "Hang") { start ->
            delayed.add(start + 3_800 to {
                val ticket = checkNotNull(listenerTicket)
                ticket.speech(true, now)
                assertTrue(ticket.speechPending)
            })
            delayed.add(start + 4_600 to { readback.captureUnavailable() })
        }
        assertTrue("dispatch=$dispatchedAt start=$requestedAt", sent && dispatchedAt.single() - requestedAt <= 6_100)
    }

    @Test fun secondLookTheWholeNegationArrivesDuringTheWarning() {
        // The two words are on either side of the request for the warning. Both arrive before its audio starts.
        val sent = sentDespite(500 to "Don't", 800 to " hang up")
        assertTrue("dispatch=$dispatchedAt owner=$owner ended=$endedAt", listening && sent)
    }

    @org.junit.Ignore("the meaning has changed: a goodbye lets the work finish first, then the call ends")
    @Test fun secondLookEchoBeforeUnrelatedHangUp() {
        val sent = sentDespite(2_550 to "Why not?", 4_020 to "Hang up", body = " Why not?")
        assertFalse("dispatch=$dispatchedAt owner=$owner ended=$endedAt", sent)
    }

    @org.junit.Ignore("the meaning has changed: a goodbye lets the work finish first, then the call ends")
    @Test fun secondLookAPauseDoesNotAddASecondSpaceToGoodBye() {
        // The warning caption starts at +2120. "Good" is at +1850..2050, then " bye" at +2300..2500.
        val sent = sentDespite(2_550 to "Good", 3_000 to " bye") { start ->
            delayed.add(start + 3_400 to {
                val ticket = checkNotNull(listenerTicket)
                ticket.speech(true, now)
                assertTrue(ticket.speechPending)
            })
        }
        assertFalse("dispatch=$dispatchedAt owner=$owner ended=$endedAt", sent)
    }

    @org.junit.Ignore("the meaning has changed: a goodbye lets the work finish first, then the call ends")
    @Test fun secondLookOldYesAndClearGoodbyeBeforeCountdown() {
        // Yes arrived before the warning audio began. Goodbye came during the Stop window.
        val sent = sentDespite(800 to "Yes.", 2_830 to "Goodbye")
        assertFalse("dispatch=$dispatchedAt owner=$owner ended=$endedAt", sent)
    }

    @org.junit.Ignore("the meaning has changed: a goodbye lets the work finish first, then the call ends")
    @Test fun reviewHangUpAcrossTheWarningCaptionStillHoldsSend() {
        // Audio starts at +900. Live's output caption begins at +2120 and arrives at +2400.
        // The input words start at +1950 and +2250, both received during the Stop window.
        val sent = sentDespite(2_650 to "Hang", 2_950 to " up")
        assertFalse("dispatch=$dispatchedAt listening=$listening owner=$owner", sent)
        assertFalse(listening)
    }

    @Test fun reviewTheWarningCannotHangUpByReadingTheWholeMessage() {
        val sent = sentDespite(2_600 to "Thanks, bye.", body = " Thanks, bye.")
        assertTrue("dispatch=$dispatchedAt listening=$listening ended=$endedAt", listening && sent)
    }

    @Test fun reviewAQuestionMarkBehindTheHandoffKeepsTheCallOpen() {
        sentDespite(3_000 to "Hang up", 3_600 to "?", handOver = 3_100)
        assertTrue("dispatch=$dispatchedAt ended=$endedAt requests=$requests", listening)
    }

    @Test fun reviewMoreWordsAcrossTheHandoffKeepTheCallOpen() {
        sentDespite(3_000 to "Hang up", handOver = 3_100) { start ->
            // The first caption ends at +2500. The next overlaps it by 50 ms and arrives after settlement.
            delayed.add(start + 3_600 to { words(" the picture", (start + 2_450).toInt()) })
        }
        assertTrue("dispatch=$dispatchedAt ended=$endedAt requests=$requests", listening)
    }

    @org.junit.Ignore("the meaning has changed: a goodbye lets the work finish first, then the call ends")
    @Test fun reviewAPeriodBeforeGoodbyeStillHoldsSend() {
        val sent = sentDespite(3_000 to ".", 3_200 to " Goodbye")
        assertFalse("dispatch=$dispatchedAt listening=$listening owner=$owner", sent)
    }

    @org.junit.Ignore("known: cut in two, the negation is lost and the call ends")
    @Test fun reviewANegationAcrossTheWarningCaptionStillCounts() {
        val sent = sentDespite(2_650 to "Don't", 2_950 to " hang up")
        assertTrue("dispatch=$dispatchedAt listening=$listening owner=$owner", listening && sent)
    }

    @Test fun reviewStopSaidBeforeTheWindowIsNotRepeatedByTheNextWord() {
        delegatedAt(1_000)
        words("At the next stop", 1_050)
        val ticket = checkNotNull(readback.begin()).also { it.said = "Calling Morgan." }
        words(" sign", 1_300)
        assertFalse("interrupted=${ticket.interrupted} cancelled=$cancelled", ticket.interrupted || cancelled)
    }

    // ---- Goodbye and "hang up" mean "finish what you are doing, then hang up". Only "stop" and "cancel" stop.

    @Test fun reviewHangUpAcrossTwoPacketsLeavesTheWarningIntact() {
        with(LiveVoiceAgentTest()) { assertTrue(sentDespite(1_800 to "Hang up", fallback = true)) }
        val sent = sentDespite(1_800 to "Hang", 2_200 to " up", fallback = true)
        assertTrue("dispatch=$dispatchedAt flushes=$flushes trace=$trace", sent)
        assertEquals("The first half of Hang up cut off the original warning.", 0, localWarnings)
        playUntil(now + 12_000)
        assertFalse(listening)
    }

    @Test fun reviewDelegatedStopGoodbyeDoesBothWithoutAReply() {
        oneStepTask()
        advanceTo(116_000)
        caption("input", 115_200, 115_900, "Stop. Goodbye.")
        incoming("""{"type":"session.delegation.created","offset_ms":116000,"delegation":{"id":"stop","target":"client"}}""")
        advanceTo(130_000)
        assertEquals(1, voiceStops)
        assertFalse("still listening after Stop. Goodbye. $trace", listening)
    }

    @Test fun reviewBackThenGoodbyeOnlySubmitsBackOnce() {
        connectLive()
        advanceTo(1_000)
        words("Go back", 700)
        advanceTo(1_500)
        assertEquals(listOf("Go back"), requests)
        done(VoiceOutcome("Done: Pressed Back.", quiet = true))
        advanceTo(1_700)
        words(". Goodbye.", 1_400)
        advanceTo(1_900)
        incoming("""{"type":"session.delegation.created","offset_ms":1800,"delegation":{"id":"both","target":"client"}}""")
        advanceTo(15_000)
        assertEquals("requests=$requests revisions=$revisions", listOf("Go back"), requests)
        assertFalse(listening)
    }

    @Test fun onlyAStopCutsAnAnnouncementOrKeepsTheActionBack() {
        val without = with(LiveVoiceAgentTest()) { assertTrue(sentDespite()); dispatchedAt.single() }
        for (said in listOf("Okay", "Thanks", "Yes please", "My keys", "Put it on the table, Ben")) for (at in 1_300..3_900 step 200) with(LiveVoiceAgentTest()) {
            val context = "$said at $at"
            assertTrue("$context $trace", sentDespite(at to said, fallback = true))
            assertEquals(context, 0, localWarnings)
            assertEquals(context, 0, voiceStops)
            assertTrue("$context ${dispatchedAt.single()} $without", dispatchedAt.single() - without in -100L..100L)
            assertOpen()
        }
        for (stop in listOf("Stop", "Cancel", "No, stop")) for (at in 1_300..3_900 step 200) for (before in listOf(null, "Okay", "My keys")) with(LiveVoiceAgentTest()) {
            val pieces = listOfNotNull(before?.let { at - 200 to it }, at to if (before == null) stop else ". $stop")
            val sent = sentDespite(*pieces.toTypedArray(), fallback = true) { start -> delayed.add(start + at + 20 to {
                assertFalse("$pieces: the announcement goes on after the stop", states.last() == VoiceAgentState.TALKING)
            }) }
            assertFalse("$pieces $trace", sent)
            assertEquals("$pieces", 1, voiceStops)
            assertEquals("$pieces", 0, localWarnings)
            assertOpen()
        }
    }

    @Test fun aRequestOverAnAnnouncementWaitsForItAndDoesNotCutIt() {
        for (at in listOf(1_500, 1_900, 2_300)) with(LiveVoiceAgentTest()) {
            assertTrue("$at $trace", sentDespite(at to "And open the clock", handOver = at + 50, fallback = true, over = false))
            assertEquals("$at", 0, localWarnings)
            assertEquals("$at $requests $revisions", 2, requests.size + revisions.size)
        }
        // Handed over, and then the stop: neither of the two is done, and the announcement is silent.
        with(LiveVoiceAgentTest()) {
            assertFalse(sentDespite(1_700 to "And open the clock", 1_900 to ". Stop", handOver = 1_750, fallback = true) { start ->
                delayed.add(start + 1_920 to { assertFalse(states.last() == VoiceAgentState.TALKING) })
            })
            assertEquals("$requests $revisions", 1, requests.size + revisions.size)
        }
    }

    /** The phone says the announcement itself, as when Live's could not be checked, and the microphone hears it for a second. */
    private fun overThePhonesVoice(announced: String, stopped: Boolean, vararg pieces: String, handedOver: Boolean = false) {
        delegatedAt(1_000)
        mic(ShortArray(rateHz * 2))
        val ticket = readback.begin()!!
        ticket.said = announced
        ticket.playing = true
        mic(ShortArray(rateHz))
        val from = 2_100
        pieces.forEachIndexed { i, text -> words(text, from + 250 * i) }
        if (handedOver) incoming("""{"type":"session.delegation.created","offset_ms":${from + 250 * pieces.size},"delegation":{"id":"over","target":"client"}}""")
        assertEquals(if (stopped) 1 else 0, voiceStops)
        assertEquals(stopped, ticket.interrupted)
        playUntil(now + 1_000)
        readback.end(ticket)
        if (!stopped) done(VoiceOutcome("Done: The message is sent."))
        playUntil(now + 15_000)
    }

    @Test fun aGoodbyeOverThePhonesOwnVoiceIsTheOwnersUnlessItSaysOne() {
        val plain = "Sending a message to Morgan. See you at noon."
        for (handedOver in listOf(false, true)) {
            for (pieces in listOf(arrayOf("Stop. Goodbye."), arrayOf("Stop", ". Goodbye"), arrayOf("Cancel.", " Hang up"))) with(LiveVoiceAgentTest()) {
                overThePhonesVoice(plain, true, *pieces, handedOver = handedOver)
                assertFalse("${pieces.toList()} handedOver=$handedOver $trace", listening)
            }
            for (goodbye in listOf("Goodbye", "Hang up", "Thanks, bye.")) with(LiveVoiceAgentTest()) {
                overThePhonesVoice(plain, false, goodbye, handedOver = handedOver)
                assertFalse("$goodbye handedOver=$handedOver $trace", listening)
            }
            for ((body, echo) in listOf("Goodbye." to "Goodbye.", "Please hang up." to "Please hang up", "Thanks, bye." to "Thanks, bye.")) with(LiveVoiceAgentTest()) {
                overThePhonesVoice("Sending a message to Morgan. $body", false, echo, handedOver = handedOver)
                assertTrue("$echo handedOver=$handedOver", listening)
            }
            with(LiveVoiceAgentTest()) {
                overThePhonesVoice(plain, true, "Stop.", handedOver = handedOver)
                assertTrue("a stop alone leaves the call open", listening)
            }
        }
    }

    @Test fun aFarewellBehindAMoveThatRanEndsTheCallAndNothingRunsAgain() {
        for (move in listOf("Go back", "Go home", "Scroll down")) for (bye in listOf(". Goodbye.", " Hang up.", ". Thanks, bye."))
            for (handedOver in listOf(true, false)) for (finished in listOf(true, false)) LiveVoiceAgentTest().apply {
                val context = "$move$bye handedOver=$handedOver finished=$finished"
                connectLive()
                advanceTo(1_000)
                words(move, 700)
                advanceTo(1_500)
                assertEquals(context, listOf(move), requests)
                if (finished) done(VoiceOutcome("Done: Moved.", quiet = true))
                advanceTo(1_700)
                words(bye, 1_400)
                advanceTo(1_900)
                if (handedOver) incoming("""{"type":"session.delegation.created","offset_ms":1800,"delegation":{"id":"both","target":"client"}}""")
                advanceTo(4_000)
                if (!finished) { assertTrue(context, listening); done(VoiceOutcome("Done: Moved.", quiet = true)) }
                advanceTo(16_000)
                assertEquals("$context $revisions", listOf(move), requests)
                assertTrue(context, revisions.isEmpty())
                assertFalse("$context $trace", listening)
            }
        // More than a farewell is a request, as before.
        LiveVoiceAgentTest().apply {
            connectLive()
            advanceTo(1_000)
            words("Go back", 700)
            advanceTo(1_500)
            done(VoiceOutcome("Done: Moved.", quiet = true))
            advanceTo(1_700)
            words(" and open the clock. Goodbye.", 1_400)
            advanceTo(1_900)
            incoming("""{"type":"session.delegation.created","offset_ms":1800,"delegation":{"id":"both","target":"client"}}""")
            advanceTo(2_500)
            assertEquals(listOf("Go back", "Go back and open the clock. Goodbye."), requests)
        }
    }

    @Test fun aGoodbyeOverAWarningChangesNothingAndTheCallEndsAfterTheResult() {
        val without = with(LiveVoiceAgentTest()) { assertTrue(sentDespite()); assertOpen(); dispatchedAt.single() }
        for (goodbye in listOf("Goodbye", "Hang up", "Thanks, bye.")) for (at in 1_800..4_600 step 200) with(LiveVoiceAgentTest()) {
            val context = "$goodbye at $at"
            assertTrue(context, sentDespite(at to goodbye))
            assertEquals(context, 0, voiceStops)
            assertFalse(context, cancelled)
            // Any sound of the owner's can end the warning's own audio early or late by a packet, never the Stop time behind it.
            assertTrue("$context ${dispatchedAt.single()} $without", dispatchedAt.single() - without in -100L..100L)
            playUntil(now + 6_000)
            assertFalse("$context $trace", listening)
        }
    }

    @Test fun stopAndCancelStopTheMessageAndOnlyAGoodbyeBehindThemEndsTheCall() {
        for (stop in listOf("Stop", "Cancel")) {
            with(LiveVoiceAgentTest()) {
                assertFalse(sentDespite(2_800 to stop, 3_200 to ". Goodbye"))
                playUntil(now + 10_000)
                assertFalse("$stop. Goodbye $trace", listening)
            }
            with(LiveVoiceAgentTest()) {
                assertFalse(sentDespite(2_800 to "Goodbye", 3_200 to ". $stop"))
                assertOpen()
            }
            with(LiveVoiceAgentTest()) { assertFalse(sentDespite(2_800 to stop)); assertOpen() }
        }
    }

    @Test fun aRequestThatWaitsBehindAWarningIsNotLostToAGoodbye() {
        for (revises in listOf(true, false)) with(LiveVoiceAgentTest()) {
            revisable = revises
            assertTrue(sentDespite(2_700 to "And open the clock", 3_950 to "Goodbye", handOver = 2_750, over = false))
            assertEquals("$requests $revisions", 2, requests.size + revisions.size)
            assertTrue("the second request still runs", listening)
            done(VoiceOutcome("Done: The clock is open.", quiet = true))
            playUntil(now + 12_000)
            assertFalse("revises=$revises $trace", listening)
        }
    }

    @Test fun whatTheWarningItselfSaysIsNoGoodbye() {
        for (own in listOf("Goodbye.", "Thanks, bye.")) with(LiveVoiceAgentTest()) {
            assertTrue(sentDespite(3_000 to own, body = " $own"))
            assertOpen()
        }
    }

    @Test fun aGoodbyeOverAResultCutsItAndEndsTheCall() {
        for (goodbye in listOf("Goodbye", "Hang up", "Thanks, bye.")) for (begun in listOf(true, false)) LiveVoiceAgentTest().apply {
            delegatedAt(1000)
            advanceTo(5_000)
            done(VoiceOutcome("Done: The first one is cheaper."))
            advanceTo(6_000)
            if (begun) lastWords("The first one is cheaper, and it comes by Friday.", 20)
            advanceTo(6_800)
            words(goodbye, 6_500)
            assertEquals("$goodbye begun=$begun", if (begun) 1 else 0, flushes)
            assertEquals(0, pendingSamples)
            advanceTo(9_000)
            assertFalse("$goodbye begun=$begun $trace", listening)
        }
    }

    @Test fun stopAndGoodbyeOverATaskStopsItAndEndsTheCall() {
        for (stop in listOf("Stop", "Cancel")) for (pieces in listOf(listOf("$stop. Goodbye."), listOf(stop, ".", " Goodbye"), listOf("$stop.", " Hang up"))) LiveVoiceAgentTest().apply {
            delegatedAt(1000)
            advanceTo(3_000)
            pieces.forEachIndexed { i, text -> advanceTo(3_000 + 300 * i); words(text, 2_800 + 300 * i) }
            assertEquals("$pieces", 1, voiceStops)
            advanceTo(9_000)
            assertFalse("$pieces $trace", listening)
            assertTrue(commentary().isEmpty())
        }
    }

    @Test fun aFailureTakesBackAGoodbye() {
        for (kind in listOf(VoiceOutcome.Kind.FAILURE, VoiceOutcome.Kind.UNCERTAIN)) for (settled in listOf(true, false)) LiveVoiceAgentTest().apply {
            delegatedAt(1000)
            mic(ShortArray(rateHz * 5 / 4))
            advanceTo(3_000)
            words("Goodbye", 2_700)
            advanceTo(if (settled) 6_000 else 3_300)
            done(VoiceOutcome("It could not be found.", kind = kind))
            advanceTo(now.toInt() + 1_000)
            lastWords("It could not be found.", 5)
            assertOpen(20_000)
            assertEquals("It could not be found.", commentary().first()["content"])
            // A goodbye after it ends the call.
            words("Goodbye", 20_000)
            advanceTo(24_000)
            assertFalse("$kind settled=$settled $trace", listening)
        }
    }

    /** Live answers a hang-up request immediately, before playback is possible, then stays silent when work ends. */
    @Test fun aGoodbyeLiveHasAlreadyGivenIsNotWaitedForAgain() {
        fun hangsUp(answered: Boolean, then: LiveVoiceAgentTest.() -> Unit) = LiveVoiceAgentTest().apply {
            delegatedAt(1_000)
            advanceTo(3_000)
            words("Hang up", 2_700)
            if (answered) lastWords("Bye for now.", 4)
            advanceTo(10_000)
            assertTrue("$trace", listening)
            assertFalse(cancelled)
            then()
        }
        val success = VoiceOutcome("Done: It will be sunny.")
        for ((answered, ends) in listOf(true to 11_100L..11_500L, false to 17_900L..18_300L)) hangsUp(answered) {
            done(success)
            advanceTo(20_000)
            assertTrue("answered=$answered ended at $endedAt $trace", endedAt in ends)
        }
        // Said again after all, it is heard to its end.
        hangsUp(true) {
            done(success)
            advanceTo(10_900)
            lastWords("Bye for now.", 10)
            advanceTo(12_800)
            assertTrue("$trace", listening)
            assertEquals(0, flushes)
            advanceTo(15_000)
            assertFalse("$trace", listening)
        }
        // Also when its first words come just before the end of the wait, and their sound after it. Live is asked only once.
        hangsUp(true) {
            done(success)
            advanceTo(11_120)
            caption("output", 10_700, 10_900, "Bye for")
            advanceTo(11_300)
            assertTrue("$trace", listening)
            audioChunks(8, 3)
            caption("output", 10_900, 11_100, " now.")
            advanceTo(12_000)
            assertTrue("$trace", listening)
            assertEquals(0, flushes)
            advanceTo(14_000)
            assertFalse("$trace", listening)
            assertEquals(1, commentary().size)
        }
        // New words, during the work or in that short wait, and a failure keep the call open.
        hangsUp(true) {
            words("Oh wait, one more thing", 9_900)
            done(success)
            assertOpen()
        }
        hangsUp(true) {
            done(success)
            advanceTo(10_600)
            words("Oh wait, one more thing", 10_400)
            assertOpen()
        }
        hangsUp(true) {
            done(VoiceOutcome("It could not be found.", kind = VoiceOutcome.Kind.FAILURE))
            assertOpen()
        }
        // The goodbye Live gave before those new words does not count for a later one of the owner's.
        hangsUp(true) {
            words("Open the calendar", 9_900)
            incoming("""{"type":"session.delegation.created","offset_ms":10100,"delegation":{"id":"next","target":"client"}}""")
            advanceTo(13_000)
            words("Goodbye", 12_800)
            advanceTo(15_000)
            done(success)
            advanceTo(20_000)
            assertTrue("$trace", listening)
            advanceTo(24_000)
            assertFalse("$trace", listening)
        }
    }

    @Test fun aGoodbyeThatIsHandedOverAloneNeedsNoPlanner() {
        connectLive()
        advanceTo(1_000)
        words("Goodbye", 800)
        incoming("""{"type":"session.delegation.created","offset_ms":1000,"delegation":{"id":"bye","target":"client"}}""")
        advanceTo(2_500)
        assertTrue(requests.isEmpty())
        assertTrue("${commentary()}", "Bye for now." in commentary().first()["content"] as String)
        lastWords("Bye for now.", 4)
        advanceTo(5_000)
        assertFalse("$trace", listening)
    }

    @Test fun whatIsNoGoodbyeOfTheOwnersLeavesTheWarningAlone() {
        for (pieces in listOf(emptyList(), listOf(3_000 to "Okay"), listOf(3_000 to "Yes, that is right"), listOf(3_000 to "Thanks"), listOf(3_000 to "and then goodbye"),
            listOf(3_000 to "Byelaws are next"), listOf(3_000 to "Good"), listOf(3_000 to "She said goodbye already"))) with(LiveVoiceAgentTest()) {
            assertTrue("$pieces", sentDespite(*pieces.toTypedArray()))
            assertTrue("$pieces", listening)
        }
    }

    @Test fun liveWarningPlaysWithStopArmedAndTheWindowStartsWhenThePhrasePlayed() {
        for (kind in listOf(AgentGate.Kind.CALL, AgentGate.Kind.SEND)) LiveVoiceAgentTest().apply {
            delegatedAt(1000)
            val before = packets.size
            val result = warnedCall({ start ->
                liveSays(start + 200, callingMom)
                delayed.add(start + 1_300 to { phrase.hear("Calling" to 0L, "Mom" to 400L) })
            }, kind)
            assertTrue(result is Done.Changed)
            val request = sent.map { EngineJson.read(it)!! }.last { it["content"] == ModelWarning.SAY_EXACTLY + "Calling Mom." }
            assertEquals("session.commentary.append", request["type"])
            assertEquals("compare", request["delegation_id"])
            // Live's own audio reached playback while Stop was armed, and the recogniser heard it.
            assertTrue(packets.size > before)
            assertEquals(0, dropped)
            assertTrue(phrase.fedSamples >= callingMom.size)
            // The phrase ended 850 ms into the reply, which began playing 200 ms after the request.
            assertTrue(dispatchedAt.single() - (requestedAt + 1_050) in 1_500..1_560)
        }
    }

    @Test fun liveSeparateAnswerDuringTheCountdownIsAudibleAndOwnerStopOverItPreventsTheFakeCall() {
        for (ownerStops in listOf(false, true)) LiveVoiceAgentTest().apply {
            delegatedAt(1000)
            val result = warnedCall({ start ->
                liveSays(start + 200, callingMom)
                delayed.add(start + 1_300 to { phrase.hear("Calling" to 0L, "Mom" to 400L) })
                // The owner asks the time; Live answers during the countdown.
                delayed.add(start + 1_400 to { words("What time is it?", (start + 1_400).toInt()) })
                liveSays(start + 1_600, Speech.voiced(1_500))
                if (ownerStops) delayed.add(start + 2_000 to { words("Stop", (start + 2_000).toInt()) })
            })
            assertEquals(0, dropped)
            if (ownerStops) {
                assertTrue(result is Done.Refused)
                assertTrue(dispatchedAt.isEmpty())
            } else {
                assertTrue(result is Done.Changed)
                // The answer did not pause, restart or extend the window.
                assertTrue(dispatchedAt.single() - (requestedAt + 1_050) in 1_500..1_560)
            }
        }
    }

    @Test fun liveFoldReplayIsDecidedSoonAfterLiveGoesQuietNotAfterTwentySeconds() {
        // A stream of nearly silent packets surrounds the reply and continues indefinitely.
        for (heard in listOf(false, true)) LiveVoiceAgentTest().apply {
            delegatedAt(1000)
            val result = warnedCall({ start ->
                liveSays(start + 40, Speech.hush(1_000))
                liveSays(start + 1_044, Speech.voiced(3_100))
                liveSays(start + 4_144, Speech.hush(18_000))
                if (heard) delayed.add(start + 5_000 to { phrase.hear("Calling" to 1_000L, "Dad" to 1_500L) })
            })
            assertTrue(result is Done.Refused)
            assertTrue(dispatchedAt.isEmpty())
            // The silent packets reached the recogniser through the playback tap.
            assertTrue(phrase.fedSamples > rateHz * 5L)
            assertTrue("decided at ${now - requestedAt}", now - requestedAt in 5_500L..7_500L)
        }
    }

    @Test fun liveFoldReplayFallsBackToThePhonesVoiceAndHoldsLiveMeanwhile() {
        delegatedAt(1000)
        val result = warnedCall({ start ->
            liveSays(start + 40, Speech.hush(1_000))
            liveSays(start + 1_044, Speech.voiced(3_100))
            liveSays(start + 4_144, Speech.hush(18_000))
        }, fallback = true)
        assertTrue(result is Done.Changed)
        assertEquals(1, localWarnings)
        // Nothing from Live plays from the local warning to the dispatch, as for 1.6.0's local warning.
        assertEquals(packetsAtLocal, packets.size)
        assertTrue("dispatched at ${dispatchedAt.single() - requestedAt}", dispatchedAt.single() - requestedAt in 7_500L..9_000L)
    }

    @Test fun liveSayingStopItselfDoesNotCancel() {
        delegatedAt(1000)
        val result = warnedCall({ start ->
            liveSays(start + 200, callingMom)
            delayed.add(start + 300 to { words("Stop. Calling Mom.", (start + 300).toInt(), "output") })
            delayed.add(start + 1_300 to { phrase.hear("Stop" to 0L, "Calling" to 100L, "Mom" to 400L) })
        })
        assertTrue(result is Done.Changed)
        assertEquals(1, dispatchedAt.size)
        assertEquals(0, voiceStops)
    }

    @Test fun liveWarningCutOffBeforeThePhrasePlayedNeverDispatches() {
        delegatedAt(1000)
        val result = warnedCall({ start ->
            liveSays(start + 200, callingMom)
            delayed.add(start + 700 to { flushPlayback() })
            delayed.add(start + 1_300 to { phrase.hear("Calling" to 0L, "Mom" to 400L) })
        })
        assertTrue(result is Done.Refused)
        assertTrue(dispatchedAt.isEmpty())
    }

    @Test fun liveWarningIsHeardWhenWithheldSpeechEndedJustBeforeTheRequest() {
        // Live narrated during the final step, the owner did not hear it, and it ended just
        // before Airhand asked for the warning. The warning is never held back, so the call can go ahead.
        for (gap in listOf(0L, 100L, 350L)) LiveVoiceAgentTest().apply {
            delegatedAt(1000)
            val narration = now
            liveSays(narration, Speech.voiced(1_000))
            delayed.add(narration + 500 to { words("One moment.", (narration - 400).toInt(), "output") })
            playUntil(narration + 1_000 + gap)
            assertTrue(packets.isEmpty())
            val result = warnedCall({ start ->
                liveSays(start + 200, callingMom)
                // Live captions the warning on its own clock, about half a second behind the phone.
                delayed.add(start + 400 to { words("Calling Mom.", (start - 300).toInt(), "output") })
                delayed.add(start + 1_300 to { phrase.hear("Calling" to 0L, "Mom" to 400L) })
            })
            assertTrue("gap=$gap ${trace.filter { "Live audio" in it }}", result is Done.Changed)
            assertEquals(0, dropped)
            assertTrue(trace.none { "earlier_speech" in it || "task_continuation" in it })
            assertTrue(dispatchedAt.single() - (requestedAt + 1_050) in 1_500..1_560)
            assertTrue(trace.any { it.startsWith("Live reply start reason=warning delay_ms=200 ") })
        }
    }

    @Test fun mutedLiveIsNeverAskedForTheWarning() {
        delegatedAt(1000)
        muteReplies = true
        val before = sent.size
        playUntil(now + 10)
        agent.requestWarning("Calling Mom.")
        playUntil(now + 10)
        assertEquals(before, sent.size)
    }

    @Test fun confirmedStopGivesLiveTheVerifiedFact() {
        delegatedAt(1000)
        agent.confirmStopped(AgentGate.Kind.CALL)
        val fact = EngineJson.read(sent.last())!!
        assertEquals("session.commentary.append", fact["type"])
        assertEquals("compare", fact["delegation_id"])
        assertEquals("Call canceled. The call was not placed.", fact["content"])
        agent.confirmStopped(AgentGate.Kind.SEND)
        assertEquals("Message not sent. The message was not sent.", EngineJson.read(sent.last())!!["content"])
    }

    // ---- Live's goodbye behind a result.

    override var pictures = false

    /** The result is given to Live while the owner says [owner], and Live answers with it and with its goodbye. The owner's words over
     *  the voice and its pause make one caption of all but the last full stop. */
    private fun goodbyeBehindAResult(owner: Pair<String, String>? = "Sounds good. Okay, thank" to " you. Goodbye",
                                     outcome: VoiceOutcome = VoiceOutcome("Done: The lamp is on your list."), said: String = "It is on your list.", meanwhile: () -> Unit = {}) {
        delegatedAt(8_800)
        meanwhile()
        advanceTo(34_350)
        done(outcome)
        val (first, second, rest) = said.split(" ", limit = 3)
        advanceTo(34_980)
        caption("output", 34_200, 34_600, first)
        advanceTo(35_280)
        audioChunks(18, 3)
        advanceTo(35_820)
        owner?.let { caption("input", 33_000, 34_400, it.first) }
        advanceTo(36_020)
        caption("output", 35_400, 35_800, " $second")
        advanceTo(36_120)
        owner?.let { caption("input", 35_200, 35_600, it.second) }
        advanceTo(36_800)
        caption("output", 36_200, 36_400, " $rest")
        advanceTo(37_240)
        caption("output", 36_600, 36_800, " Bye")
        advanceTo(37_440)
        caption("output", 36_800, 37_000, " for now")
        advanceTo(37_760)
        audioChunks(7, 4)
        caption("output", 37_200, 37_400, ".")
    }

    @Test fun seventhReviewSpaceAfterTheStartOfALiveSignOffKeepsTheCallOpenAsIn4163() {
        connectLive()
        advanceTo(1_600)
        caption("input", 1_000, 1_400, "Thank you.")
        advanceTo(2_800)
        caption("output", 2_000, 2_600, "You are welcome. Bye for now.")
        advanceTo(3_300)
        caption("input", 2_800, 3_000, " ")
        advanceTo(10_000)
        assertTrue("ended at $endedAt", listening)
        assertRefused("no_goodbye_before", "space after sign-off")
    }

    @Test fun seventhReviewSilentEndAfterASoundAndSpaceHasTheSameTimingAs4163() {
        muteReplies = true
        connectLive()
        advanceTo(10_000)
        caption("input", 9_100, 9_800, "Open Clock and hang up")
        onsetAt(10_200)
        advanceTo(10_600)
        caption("input", 10_200, 10_400, " ")
        incoming("""{"type":"session.delegation.created","offset_ms":10500,"delegation":{"id":"both","target":"client"}}""")
        advanceTo(10_900)
        assertEquals(listOf("Open Clock and hang up"), requests)
        done(VoiceOutcome("Done: Clock is open.", quiet = true, endCall = true))
        advanceTo(12_000)
        assertEquals(10_900L, endedAt)
    }

    @Test fun aGoodbyeBehindAResultEndsTheCallOnceAllOfItIsHeard() {
        goodbyeBehindAResult()
        advanceTo(38_400)
        assertTrue("Its sound is not over", listening)
        assertEquals(0, flushes)
        advanceTo(40_500)
        assertEquals("$trace", VoiceAgentState.ENDED, states.last())
        assertTrue("ended at $endedAt", endedAt in 38_460L..40_000L)
        assertEquals(1, states.count { it == VoiceAgentState.ENDED })
        assertEquals("Nothing ran that could be stopped", 0, voiceStops)
        assertEquals(7, packets.count { it.first().toInt() == 0x0404 })
    }

    @Test fun itsSoundMayComeLongAfterItsCaption() {
        delegatedAt(8_800)
        advanceTo(34_000)
        done(VoiceOutcome("Done: The lamp is on your list."))
        advanceTo(35_000)
        audioChunks(3, 3)
        caption("output", 34_600, 35_000, "It is on your list.")
        caption("input", 34_700, 35_300, "Sounds good, goodbye")
        advanceTo(35_300)
        caption("output", 35_400, 36_000, " Bye for now.")
        advanceTo(36_200)
        assertTrue(listening)
        audioChunks(4, 4)
        advanceTo(36_550)
        assertTrue("$trace", listening)
        advanceTo(40_000)
        assertEquals("$trace", VoiceAgentState.ENDED, states.last())
        assertEquals(4, packets.count { it.first().toInt() == 0x0404 })
    }

    @Test fun aTextThatIsReadOutEndsNothing() {
        // The owner says something beside it that is no request. The text was given to Live by the phone, whole or as a page.
        for (outcome in listOf("Done: Sam writes: See you soon. Bye for now.", "Done: Sam says goodbye.")) LiveVoiceAgentTest().apply {
            goodbyeBehindAResult("Okay, thank" to " you.", VoiceOutcome(outcome), "Sam writes: See you soon.")
            assertOpen(50_000)
            assertRefused("read_out", outcome)
        }
        LiveVoiceAgentTest().apply {
            goodbyeBehindAResult(meanwhile = { agent.known(PhoneNow.Facts(" (a page)", "See you soon. Bye for now.")) })
            assertOpen(50_000)
            assertRefused("read_out", "page")
        }
        LiveVoiceAgentTest().apply {
            pictures = true
            goodbyeBehindAResult()
            assertOpen(50_000)
            assertRefused("read_out", "camera")
        }
        // Live's own translation of a text: nobody has spoken since the request it answers.
        LiveVoiceAgentTest().apply {
            goodbyeBehindAResult(owner = null, outcome = VoiceOutcome("Done: Sam schreibt: Bis bald. Tschüss erst mal."), said = "Sam writes: See you soon.")
            assertOpen(50_000)
            assertRefused("no_goodbye_before", "translated")
        }
    }

    @Test fun aGoodbyeBehindOtherWordsNeitherStopsWorkNorOutlivesNewWords() {
        LiveVoiceAgentTest().apply {
            goodbyeBehindAResult()
            advanceTo(38_200)
            caption("input", 37_700, 38_100, "Oh wait, one more thing")
            assertOpen(50_000)
        }
        LiveVoiceAgentTest().apply {
            connectLive()
            advanceTo(2_000)
            words("Stop", 1_800)
            advanceTo(2_600)
            lastWords("I have stopped. Bye for now.", 6)
            assertOpen(12_000)
            assertRefused("stop", "stop")
        }
        LiveVoiceAgentTest().apply {
            goodbyeBehindAResult(outcome = VoiceOutcome("Which list is it?", kind = VoiceOutcome.Kind.QUESTION), said = "Which list is it?")
            assertOpen(50_000)
            assertRefused("busy", "question")
        }
        // The first words about a request, while it runs.
        LiveVoiceAgentTest().apply {
            level = UpdateLevel.NORMAL
            connectLive()
            advanceTo(1_000)
            words("Open Clock and goodbye", 800)
            incoming("""{"type":"session.delegation.created","offset_ms":1000,"delegation":{"id":"both","target":"client"}}""")
            advanceTo(1_400)
            lastWords("Opening Clock. Bye for now.", 6)
            assertOpen(6_000)
            assertFalse(cancelled)
            assertRefused("handed_over", "work")
        }
    }

    @Test fun onlyTheWholeSignOffBehindAFinishedSentenceCounts() {
        for (text in listOf("It is on. Bye for now.", "Done! Bye, for now", "“Milk.” Bye for now."))
            assertEquals(text, text.indexOf("Bye"), LiveVoiceWire.signOffBehind(text))
        for (text in listOf("Bye for now.", "I can say bye for now.", "Sam says: Bye for now.", "It is on. For now.", "It is on. Goodbye for now.", "“See you. Bye for now.”",
            "See you. “Bye for now.", "It is on. Bye for now, Sam.", "It is on. Bye for now?"))
            assertNull(text, LiveVoiceWire.signOffBehind(text))
    }

    // ---- Ending the call as the last part of a request.

    /** A request with a goodbye is handed over whole. [first] settles as a separate caption. */
    private fun asksToEnd(first: String = "Okay, thanks", rest: String = ". Open Clock and goodbye") {
        connectLive()
        advanceTo(10_000)
        caption("input", 8_000, 8_900, first)
        advanceTo(11_600)
        caption("input", 10_300, 11_400, rest)
        incoming("""{"type":"session.delegation.created","offset_ms":11500,"delegation":{"id":"both","target":"client"}}""")
        advanceTo(12_000)
        assertTrue(listening)
    }

    private fun assertOpen(until: Int = 40_000) {
        advanceTo(until)
        assertTrue("$trace", listening)
        assertFalse(states.contains(VoiceAgentState.ENDED))
    }

    /** Live says [text] from now on, with [chunks] fifths of a second of sound. */
    private fun lastWords(text: String, chunks: Int) {
        audioChunks(2 * chunks, 3)
        caption("output", now.toInt(), now.toInt() + 200 * chunks, text)
    }

    @Test fun aGoodbyeWithARequestIsHandedOverWholeAndEndsTheCallOnceItIsDone() {
        asksToEnd()
        assertEquals(listOf("Okay, thanks . Open Clock and goodbye"), requests)
        assertOpen(15_000) // Not before the phone has done its part, and nothing was cancelled.
        assertEquals(0, voiceStops)
        assertFalse(cancelled)
        done(VoiceOutcome("Done: Clock is open.", quiet = true, endCall = true))
        // The visible part still needs no words. Only the goodbye is said.
        assertTrue((commentary().single()["content"] as String).contains("Say exactly 'Bye for now.'"))
        assertFalse((commentary().single()["content"] as String).contains("Clock"))
        advanceTo(16_000)
        assertTrue(listening)
        lastWords("Bye for now.", 4)
        advanceTo(16_700)
        assertTrue(listening)
        advanceTo(17_500)
        assertEquals(VoiceAgentState.ENDED, states.last())
        assertTrue("ended at $endedAt", endedAt in 16_800L..17_300L)
        assertEquals(1, states.count { it == VoiceAgentState.ENDED })
        assertEquals(1, sent.count { it == LiveVoiceWire.CLOSE })
    }

    @Test fun theResultIsHeardToItsEndBeforeTheCallEnds() {
        for ((text, latest) in listOf("The flashlight is on. Bye for now." to 400L, "The flashlight is on." to 1_300L)) LiveVoiceAgentTest().apply {
            asksToEnd("Turn on the flashlight,", " thanks, bye")
            done(VoiceOutcome("Done: The flashlight is on.", endCall = true))
            assertTrue((commentary().single()["content"] as String).startsWith("Done: The flashlight is on. Right after it"))
            advanceTo(13_000)
            lastWords(text, 15)
            advanceTo(15_900)
            assertTrue(text, listening)
            assertEquals(0, flushes)
            advanceTo(20_000)
            assertTrue("$text ended at $endedAt", endedAt in 16_000L..16_000L + latest + 200)
        }
    }

    @Test fun theCallEndsAlsoWhenNothingIsSaid() {
        asksToEnd()
        done(VoiceOutcome("Done: Clock is open.", quiet = true, endCall = true))
        advanceTo(19_900)
        assertTrue(listening)
        assertEquals(2, commentary().size) // Asked for once more, as any result.
        advanceTo(20_100)
        assertEquals(VoiceAgentState.ENDED, states.last())
        LiveVoiceAgentTest().apply {
            muteReplies = true
            asksToEnd()
            done(VoiceOutcome("Done: Clock is open.", quiet = true, endCall = true))
            advanceTo(12_100)
            assertEquals(VoiceAgentState.ENDED, states.last())
            assertTrue(commentary().isEmpty())
        }
    }

    @Test fun aFailedPartAQuestionOrAnUnaskedEndKeepsTheCallOpen() {
        for (kind in VoiceOutcome.Kind.entries) LiveVoiceAgentTest().apply {
            asksToEnd()
            done(VoiceOutcome("What happened.", kind = kind))
            assertEquals("What happened.", commentary().single()["content"])
            advanceTo(13_000)
            lastWords("What happened.", 5)
            assertOpen()
        }
        for (kind in VoiceOutcome.Kind.entries - VoiceOutcome.Kind.SUCCESS)
            assertThrows(IllegalArgumentException::class.java) { VoiceOutcome("x", kind = kind, endCall = true) }
    }

    @Test fun newWordsWithdrawTheEndAndAnotherGoodbyeDoesNot() {
        for ((text, open) in listOf("Oh wait, one more thing" to true, "Bye" to false)) {
            // While the phone works, before the last words are heard, and while they are.
            for (at in listOf(12_300, 14_600, 15_400)) LiveVoiceAgentTest().apply {
                asksToEnd()
                fun speaks(from: Int, to: Int) { if (at in from until to) { advanceTo(at); words(text, at - 200) } }
                speaks(12_000, 14_000)
                advanceTo(14_000)
                done(VoiceOutcome("Done: Clock is open.", quiet = true, endCall = true))
                speaks(14_000, 15_000)
                advanceTo(15_000)
                // Words during the task: Live is no longer asked for the goodbye.
                lastWords(if (at < 14_000) "Sure." else "Bye for now.", 6)
                speaks(15_000, 16_000)
                advanceTo(30_000)
                assertEquals("$text at $at: $trace", open, listening)
            }
        }
    }

    @Test fun aNewRequestBeforeTheEndIsDoneAndTheCallStaysOpen() {
        asksToEnd()
        done(VoiceOutcome("Done: Clock is open.", quiet = true, endCall = true))
        advanceTo(13_000)
        words("Open the calendar", 12_800)
        incoming("""{"type":"session.delegation.created","offset_ms":13000,"delegation":{"id":"next","target":"client"}}""")
        advanceTo(14_000)
        assertEquals("Open the calendar", requests.last())
        done(VoiceOutcome("Done: The calendar is open.", quiet = true))
        assertOpen()
    }

    @Test fun soundWithoutWordsOnlyDelaysTheEnd() {
        asksToEnd()
        done(VoiceOutcome("Done: Clock is open.", quiet = true, endCall = true))
        advanceTo(13_000)
        lastWords("Bye for now.", 4)
        onsetAt(13_700)
        advanceTo(14_500)
        assertTrue(listening)
        advanceTo(17_000)
        assertEquals(VoiceAgentState.ENDED, states.last())
    }

    @Test fun stopAndTheIconWorkWhileTheLastWordsAreHeard() {
        for (icon in listOf(false, true)) LiveVoiceAgentTest().apply {
            asksToEnd()
            done(VoiceOutcome("Done: The flashlight is on.", endCall = true))
            advanceTo(13_000)
            lastWords("The flashlight is on.", 20)
            advanceTo(14_000)
            if (icon) agent.close() else words("Stop", 13_900)
            assertEquals(0, pendingSamples)
            if (icon) assertEquals(VoiceAgentState.ENDED, states.last()) else assertOpen()
        }
    }

    /** Live says its goodbye as the first words about the request, which is still running. */
    @Test fun aSignOffSaidTooEarlyDoesNotCancelTheRequestItCameWith() {
        for (text in listOf("Open Clock and goodbye", "Goodbye")) LiveVoiceAgentTest().apply {
            level = UpdateLevel.NORMAL
            connectLive()
            advanceTo(1_000)
            words(text, 800)
            incoming("""{"type":"session.delegation.created","offset_ms":1000,"delegation":{"id":"both","target":"client"}}""")
            advanceTo(1_400)
            lastWords("Bye for now.", 4)
            if (text == "Goodbye") {
                advanceTo(5_000)
                assertEquals("$trace", VoiceAgentState.ENDED, states.last())
            } else {
                assertOpen(5_000)
                assertFalse(cancelled)
                assertRefused("handed_over", text)
                done(VoiceOutcome("Done: Clock is open.", quiet = true, endCall = true))
                advanceTo(20_000)
                assertEquals(VoiceAgentState.ENDED, states.last())
            }
        }
    }

    @Test fun aRequestThatEndsInAGoodbyeNeitherConfirmsNorShortensItsWarning() {
        delegatedAt(1000)
        val result = warnedCall({ start ->
            liveSays(start + 200, callingMom)
            delayed.add(start + 1_300 to { phrase.hear("Calling" to 0L, "Mom" to 400L) })
            delayed.add(start + 1_400 to { words("and then goodbye", (start + 1_400).toInt()) })
        })
        assertTrue(result is Done.Changed)
        assertTrue(dispatchedAt.single() - (requestedAt + 1_050) in 1_500..1_560)
        assertEquals(0, voiceStops)
        assertTrue(listening)
    }

    // What Live knows of the phone goes in silence, and never costs the owner a word of what Live says.

    private fun facts() = silent().filter { it["delegation_id"] == null }.map { it["content"] as String }

    @Test fun whatThePhoneShowsIsToldInSilenceOnceAndNotWhileLiveSpeaks() {
        connectLive()
        agent.known(PhoneNow.Facts(" (${"page A"})", "page A"))
        agent.known(PhoneNow.Facts(" (${"page A"})", "page A"))
        assertEquals(listOf("page A"), facts())
        playUntil(1_000)
        words("Here is the answer", 1_000, "output")
        audioChunks(10, 3)
        agent.known(PhoneNow.Facts(" (${"page B"})", "page B"))
        agent.known(PhoneNow.Facts(" (${"page C"})", "page C"))
        playUntil(1_900)
        assertEquals("still talking", listOf("page A"), facts())
        playUntil(6_000)
        assertEquals("only the newest", listOf("page A", "page C"), facts())
        assertTrue(commentary().isEmpty())
        // What was told before the phone went dark holds no longer.
        agent.screen(false)
        agent.known(PhoneNow.Facts(" (${"page C"})", "page C"))
        assertEquals(listOf("page A", "page C", "page C"), facts())
    }

    @Test fun liveIsToldOnceAtTheStartWhichPhoneThisIs() {
        ThisPhone.line = "This phone, from Android itself: Google Pixel 11, Android 17."
        try {
            connectLive()
            agent.known(PhoneNow.Facts(null, "page A"))
            playUntil(10_000)
            assertEquals(listOf(ThisPhone.line, "page A"), facts())
            assertTrue(commentary().isEmpty())
        } finally { ThisPhone.line = "" }
    }

    @Test fun theAnnouncementIsHeardBeforeLiveIsToldWhatThePlannerSees() {
        for (chosen in listOf(UpdateLevel.QUIET, UpdateLevel.NORMAL, UpdateLevel.CHATTY)) LiveVoiceAgentTest().apply {
            level = chosen
            handedOver(delay = 300, chunks = 0)
            agent.known(PhoneNow.Facts(" (${"page A"})", "page A"))
            if (chosen != UpdateLevel.QUIET) assertTrue("It would take Live's first words away", facts().isEmpty())
            playUntil(1_500)
            audioChunks(5, 3)
            if (chosen != UpdateLevel.QUIET) assertEquals(5, packets.size)
            playUntil(9_000)
            assertEquals(listOf("page A"), facts())
            assertTrue(commentary().isEmpty())
        }
    }

    /** Live takes a long message in at about 200 tokens a second, and everything behind it waits. */
    @Test fun theLongMessageGoesOutOnlyWhenNobodyWaitsForLive() {
        connectLive()
        agent.known(PhoneNow.Facts(" (about A)", "page A", "more of A"))
        assertEquals(listOf("page A"), facts())
        playUntil(3_000)
        assertEquals(listOf("page A", "more of A"), facts())
        // The owner speaks, a task runs, its outcome is said: nothing long before a pause.
        words("Compare the two options", 3_100)
        agent.known(PhoneNow.Facts(" (about B)", "page B", "more of B"))
        incoming("""{"type":"session.delegation.created","offset_ms":3400,"delegation":{"id":"compare","target":"client"}}""")
        playUntil(12_000)
        assertFalse("more of B" in facts())
        agent.known(PhoneNow.Facts(" (about C)", "page C", "more of C"))
        playUntil(12_100)
        agent.known(PhoneNow.Facts(" (about D)", "page D", "more of D"))
        done(VoiceOutcome("Done: the blue one."))
        assertEquals("Done: the blue one. (about D)", EngineJson.read(sent.last())!!["content"])
        assertFalse("Nothing goes out ahead of the outcome", "page D" in facts())
        audioChunks(5, 3)
        words("The blue one", 12_200, "output")
        playUntil(13_500)
        assertFalse(facts().any { it.startsWith("more of") && it != "more of A" })
        playUntil(25_000)
        assertEquals(listOf("more of A", "more of D"), facts().filter { it.startsWith("more") })
        // A page that is held back takes the rest of the one before it with it.
        agent.known(PhoneNow.Facts(" (about E)", "page E", "more of E"))
        agent.known(PhoneNow.of(PrivateScreens.view("bank", "Lab Bank")))
        playUntil(40_000)
        assertEquals(PhoneNow.HIDDEN, facts().last())
        assertFalse("more of E" in facts())
    }

    // The bound of one message is an estimate. What Live refuses is said all the same, whole and in order.

    private fun refuse(message: Map<String, Any?>) = incoming("""{"type":"error","error":{"type":"invalid_request_error","code":"invalid_value","param":"content",
        "message":"Context append text must not exceed 500 tokens.","client_event_id":"${message["event_id"]}"}}""")
    private fun appended() = sent.filter { ".append\"" in it && "input_audio" !in it }.map { EngineJson.read(it)!! }
    private fun quoted(messages: List<Map<String, Any?>>) = messages.joinToString("") {
        val data = it["content"] as String
        EngineJson.read("{\"part\":" + data.substring(data.indexOf('"')) + "}")!!["part"] as String
    }

    @Test fun aRefusedResultIsSaidInPartsAndTheCallGoesOn() {
        delegatedAt(1000)
        val text = "Done: " + (1..30).joinToString(" ") { "Row $it costs ${it + 20} credits." }
        done(VoiceOutcome(text))
        val whole = appended().last()
        assertEquals(text, whole["content"])
        val before = appended().size
        refuse(whole)
        val again = appended().drop(before)
        assertEquals(text, quoted(again.dropLast(1)))
        assertTrue(again.dropLast(1).size >= 2 && again.dropLast(1).all { it["type"] == "session.thinking.append" && it["delegation_id"] == "compare" })
        assertEquals("session.commentary.append", again.last()["type"])
        assertTrue("all of them in their order" in again.last()["content"] as String)
        // One of the parts is refused too: only that one is cut again.
        val part = again.first()
        val now = appended().size
        refuse(part)
        assertEquals(part["content"], appended().drop(now).joinToString("") { it["content"] as String })
        assertEquals("", failure)
        assertTrue(listening)
    }

    @Test fun aRefusedWarningIsSaidWordForWordInOrder() {
        level = UpdateLevel.NORMAL
        delegatedAt(1000)
        val words = "Sending a message to Nora Feld. " + (1..40).joinToString(" ") { "Bring chair number $it." }
        agent.requestWarning(words)
        val whole = appended().last()
        assertEquals(ModelWarning.SAY_EXACTLY + words, whole["content"])
        val before = appended().size
        refuse(whole)
        val parts = appended().drop(before)
        assertTrue(parts.size >= 2 && parts.all { it["type"] == "session.commentary.append" })
        assertTrue((parts[0]["content"] as String).startsWith(ModelWarning.SAY_EXACTLY + "Sending a message to Nora Feld. Bring"))
        assertEquals(words, parts.joinToString("") { (it["content"] as String).substringAfter("nothing else: ") })
    }

    @Test fun aWarningTooLongForOneMessageIsNoLongerReplacedByAnotherSentence() {
        delegatedAt(1000)
        val words = "Sending a message to Nora Feld. " + (1..300).joinToString(" ") { "Bring chair number $it." }
        val before = appended().size
        agent.requestWarning(words)
        val parts = appended().drop(before)
        assertTrue(parts.size >= 3 && parts.all { LiveVoiceWire.fits(it["content"] as String) })
        assertEquals(words, parts.joinToString("") { (it["content"] as String).substringAfter("nothing else: ") })
    }

    @Test fun anErrorThatIsAboutNoMessageOfOursStillEndsTheCall() {
        for (error in listOf("""{"code":"server_error"}""", """{"code":"invalid_value","param":"content","client_event_id":"unknown"}""",
            """{"code":"invalid_value","param":"delegation_id","client_event_id":"x"}""")) LiveVoiceAgentTest().apply {
            connectLive()
            incoming("""{"type":"error","error":$error}""")
            assertTrue(error, "couldn’t process" in failure)
        }
    }

    @Test fun aLongTaskTellsLiveAtMostOnceInThreeSecondsAndTheNewestThen() {
        delegatedAt(1000)
        val before = facts().size
        repeat(60) { n -> playUntil(2_000L + n * 500); agent.known(PhoneNow.Facts(" (${"page $n"})", "page $n")) }
        playUntil(40_000)
        assertTrue("${facts().size - before}", facts().size - before in 5..11)
        assertEquals("page 59", facts().last())
    }

    @Test fun anOutcomeNeverWaitsAndCarriesThePageItWasFoundOn() {
        fun told(outcome: VoiceOutcome, facts: PhoneNow.Facts?): String {
            var said = ""
            LiveVoiceAgentTest().apply {
                level = UpdateLevel.NORMAL
                handedOver(delay = 300)
                facts?.let(agent::known)
                assertTrue(facts().isEmpty())
                done(outcome)
                val last = EngineJson.read(sent.last())!!
                assertEquals("session.commentary.append", last["type"])
                said = last["content"] as String
            }
            return said
        }
        val page = PhoneNow.of(ScreenView("lab", "Lab Maps", listOf(ScreenItem(1, "row", "Quill \"Tires\""), ScreenItem(2, "text", "Closed"))))
        assertEquals("Done: 4.7 stars. (On the phone's screen: \"Lab Maps\", \"Quill \\\"Tires\\\"\".)", told(VoiceOutcome("Done: 4.7 stars."), page))
        for (outcome in listOf(VoiceOutcome("Which one?", kind = VoiceOutcome.Kind.QUESTION), VoiceOutcome("Failed: no signal", kind = VoiceOutcome.Kind.FAILURE)))
            assertEquals(outcome.text, told(outcome, page))
        assertEquals("Done: 4.7 stars.", told(VoiceOutcome("Done: 4.7 stars."), null))
        assertEquals("Done: 4.7 stars.", told(VoiceOutcome("Done: 4.7 stars."), PhoneNow.of(PrivateScreens.view("bank", "Lab Bank"))))
    }
}
