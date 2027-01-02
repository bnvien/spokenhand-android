package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Real ticket, playback timing and word decisions. Only platform callbacks, clock
 * and dispatch are synthetic. No Android service, provider, call or message. */
class StopWordTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private class Trial {
        var now = 0L
        var drained = 0L
        var actions = 0
        var starts = 0
        var closed = 0
        var frames = 0
        val marks = mutableListOf<String>()
        val window = ReadbackWindow()
        lateinit var results: StopResults
        lateinit var listener: StopListener
        var playing: () -> Unit = {}
        var waiting: (Long) -> Unit = {}
        var atDrain = {}

        init {
            window.flush = {}
            window.listen = { ticket ->
                object : StopListener {
                    override var available = true
                    init {
                        results = StopResults(ticket.timing, ::unavailable, { ticket.speech(it, now) }, window::hearsStop) { window.recognized(ticket, "recognizer") }
                    }
                    override fun audio(samples: ShortArray, rate: Int) { frames++ }
                    override fun unavailable(cause: String) {
                        ticket.timing("recognizer_unavailable cause=$cause")
                        available = false
                    }
                    override fun close() { closed++ }
                }.also { listener = it }
            }
        }

        private val gate = SpokenFinal(window, { now }, {
            now += it
            waiting(now - drained)
        }, { true }, { _, ticket, valid ->
            starts++
            ticket.playing = true
            playing()
            now += 700
            drained = now
            atDrain()
            valid()
        }, timing = { marks += it })

        fun run(): Done = gate.run("Calling Oak Pharmacy.", { true }) { valid ->
            assertTrue(valid())
            actions++
            Done.Changed(ScreenView("test", "Phone", emptyList()))
        }.also { assertFalse(window.active) }
    }

    @Test fun outsideAWindowOnlyWholeBrakeWordsCountAndOnlyWhenThePipeWasRead() {
        val marks = mutableListOf<String>()
        var stops = 0
        val results = StopResults({ marks += it }, { marks += it }, {}) { stops++ }
        for (text in listOf(null, "", "Calling Oak Pharmacy.", "Don't stop", "Stop by the store",
                "Cancel it", "stopped", "cancellation", "Wait", "No", "stop cancel"))
            results.accept(text, true, 324, true)
        results.accept("Stop!", false, 500, false)
        assertEquals(0, stops)
        assertEquals(listOf("recognizer_first_partial latency_ms=324", "source_ignored"), marks)
    }

    // Until then only the bare word stopped and "No, stop" was sent.
    @Test fun aSentenceWithStopInItStopsDuringTheWarningAndInTheWindow() {
        for (text in listOf("No, stop", "Wait, stop", "Please stop", "Airhand stop", "Oh no, cancel"))
            for (partial in listOf(false, true)) for (during in listOf(false, true)) with(Trial()) {
                fun speak() = results.accept(text, partial, now, true)
                if (during) playing = ::speak else waiting = { if (it == 700L) speak() }
                assertTrue(text, run() is Done.Refused)
                assertEquals(0, actions)
                assertTrue("stop_recognized source=recognizer" in marks)
                assertFalse(marks.any { text in it })
            }
        for (text in listOf("Don't stop", "Please don't cancel", "Calling Oak Pharmacy", "Go ahead")) with(Trial()) {
            waiting = { if (it == 700L) results.accept(text, false, now, true) }
            assertTrue(text, run() is Done.Changed)
            assertEquals(1, actions)
        }
    }

    @Test fun loudNoiseCoughContinuousSpeechAndPlaybackEchoAllAllowOneAction() {
        for (mode in listOf("noise", "cough", "conversation", "echo")) with(Trial()) {
            val frame = ShortArray(480) { if (it % 2 == 0) Short.MAX_VALUE else Short.MIN_VALUE }
            val original = frame.copyOf()
            playing = {
                repeat(35) { window.microphone(frame) }
                if (mode == "echo") results.accept("Calling Oak Pharmacy.", true, 300, true)
            }
            waiting = { ms ->
                if (mode != "cough" || ms in 420..560) window.microphone(frame)
                if (mode == "conversation") results.accept("The bus is here", ms < 1400, ms, true)
                if (mode == "echo") results.accept("Calling Oak Pharmacy.", false, ms, true)
            }
            assertTrue(run() is Done.Changed)
            assertArrayEquals(original, frame)
            assertTrue(frames > 35)
            assertEquals(1, actions)
            assertEquals(1, closed)
            assertEquals(1_500L, now - drained)
            assertEquals(1, marks.count { it == "window_end grace_used=false" })
            assertFalse(marks.any { "Pharmacy" in it || "bus" in it })
        }
    }

    @Test fun partialOrFinalAtPlaybackStartMiddleEndOrInGraceStopsOnce() {
        for (word in listOf("STOP!", "Cancel.")) for (partial in listOf(false, true))
            for (at in listOf(-1L, 0L, 20L, 760L, 1_500L, 1_520L, 2_280L, 2_350L)) with(Trial()) {
                fun speak() {
                    results.accept(word, partial, now, true)
                    results.accept(word, false, now, true)
                    window.voiceStop() // second source for the same word
                }
                when (at) {
                    -1L -> playing = ::speak
                    0L -> atDrain = ::speak
                    else -> waiting = {
                        if (at > 1_500L && it == 1_480L) results.beginning()
                        if (it == at) speak()
                    }
                }
                assertTrue(run() is Done.Refused)
                assertEquals(0, actions)
                assertEquals(1, closed)
                assertEquals(1, marks.count { it.startsWith("stop_recognized") })
                assertTrue("stop_recognized source=recognizer" in marks)
                assertEquals("outcome=stopped", marks.last())
            }
    }

    @Test fun silencePlaybackOnlyOrAResolvedSegmentNeverAddsGrace() {
        for (mode in listOf("silence", "playback", "resolved", "empty", "lost")) with(Trial()) {
            if (mode == "playback") playing = {
                results.beginning()
                results.accept("Calling", true, now, true)
            }
            waiting = { ms ->
                if (ms == 1_200L && mode in listOf("resolved", "empty", "lost")) results.beginning()
                if (ms == 1_480L) when (mode) {
                    "resolved" -> results.accept("Hello", false, ms, true)
                    "empty" -> results.accept(null, false, ms, true)
                    "lost" -> listener.unavailable("capture")
                }
            }
            assertTrue(run() is Done.Changed)
            assertEquals(mode, 1_500L, now - drained)
            assertTrue("window_end grace_used=false" in marks)
            assertEquals(1, actions)
        }
    }

    @Test fun graceEndsAtResolutionFailureOrTheOriginalCapForEitherSignal() {
        for (partial in listOf(false, true)) for (mode in listOf("speech", "lost", "timeout", "stop")) with(Trial()) {
            waiting = { ms ->
                if (ms == 1_480L) {
                    if (partial) results.accept("s", true, ms, true) else results.beginning()
                }
                if (ms == 1_580L) when (mode) {
                    "speech" -> {
                        results.accept("station", false, ms, true)
                        results.beginning() // a new utterance outside the window cannot extend the first
                    }
                    "lost" -> listener.unavailable("capture")
                    "timeout" -> results.accept("st", true, ms, true)
                    "stop" -> results.accept("stop", false, ms, true)
                }
            }
            assertEquals(mode == "stop", run() is Done.Refused)
            assertEquals(if (mode == "stop") 0 else 1, actions)
            assertEquals(if (mode == "timeout") 1_500 + SpokenFinal.GRACE_MS else 1_580L, now - drained)
            assertTrue("window_end grace_used=true" in marks)
            assertEquals(1, closed)
        }
    }

    @Test fun ignoredMissingAndBrokenRecognizersNeverBlockOrFallBackToSound() {
        for (mode in listOf("source_ignored", "capture", "start", "absent")) with(Trial()) {
            if (mode == "start") window.listen = { error("no service") }
            playing = {
                when (mode) {
                    "capture" -> window.captureUnavailable()
                    "source_ignored" -> results.accept("stop", true, 200, false)
                    "absent" -> listener.unavailable("absent")
                }
                window.microphone(ShortArray(480) { 20000 })
            }
            assertTrue(run() is Done.Changed)
            assertEquals(1_500L, now - drained)
            assertEquals(1, actions)
            assertTrue("recognizer_unavailable cause=$mode" in marks)
        }
    }

    @Test fun cancellationThenImmediateRetryAndNineSecondGapDoNotRequireAFreshMicFrame() = with(Trial()) {
        playing = { results.accept("stop", true, 400, true) }
        assertTrue(run() is Done.Refused)
        val cancelled = results
        playing = { cancelled.accept("stop", false, 1000, true) }
        assertTrue(run() is Done.Changed)
        val silent = results
        now += 9000
        // Even a late first result from the previous, silent recognizer cannot cross tickets.
        playing = { silent.accept("cancel", true, 9000, true) }
        assertTrue(run() is Done.Changed)
        assertEquals(3, starts)
        assertEquals(3, closed)
        assertEquals(2, actions)
        assertEquals(1, marks.count { it == "outcome=stopped" })
        assertEquals(2, marks.count { it == "outcome=acted" })
    }

    @Test fun threeLoudWindowsThenAStaleMicrophoneAllReachDispatch() = with(Trial()) {
        waiting = { if (it == 420L) window.microphone(ShortArray(480) { 900 }) }
        repeat(3) { assertTrue(run() is Done.Changed) }
        now += 9_000
        waiting = { if (it == 300L) listener.unavailable("no_audio") }
        assertTrue(run() is Done.Changed)
        assertEquals(4, starts)
        assertEquals(4, actions)
        assertEquals(4, closed)
        assertEquals(1_500L, now - drained)
        assertTrue("recognizer_unavailable cause=no_audio" in marks)
    }

    @Test fun explicitControlsAndReplacementsStillCancelInGrace() {
        for (mode in listOf("stop", "typed", "transcript")) with(Trial()) {
            waiting = { ms ->
                if (ms == 1_480L) results.accept("ca", true, ms, true)
                if (ms == 2_000L) when (mode) {
                    "typed" -> assertFalse(window.typedStop("Open Calendar"))
                    "stop" -> window.interrupt()
                    "transcript" -> window.voiceStop()
                }
            }
            assertTrue(run() is Done.Refused)
            assertEquals(0, actions)
            assertEquals(1, closed)
            assertEquals(mode == "transcript", "stop_recognized source=transcript" in marks)
        }
    }

    @Test fun partialFramesPreserveRateSignAndByteOrderWithoutChangingCapture() {
        val input = ShortArray(480) { (it * 100 - 24000).toShort() }
        val pcm = StopPcm()
        val whole = pcm.convert(input)
        assertEquals(640, whole.size)
        val split = StopPcm()
        assertArrayEquals(whole, split.convert(input.copyOfRange(0, 7)) + split.convert(input.copyOfRange(7, 480)))
        assertArrayEquals(byteArrayOf(0xff.toByte(), 0x7f, 0xff.toByte(), 0x7f),
            pcm.convert(ShortArray(3) { Short.MAX_VALUE }))
        assertArrayEquals(byteArrayOf(0, 0x80.toByte(), 0, 0x80.toByte()),
            pcm.convert(ShortArray(3) { Short.MIN_VALUE }))
    }

    @Test fun failedAnnouncementsReportOnlyTheGateThatFailed() {
        assertEquals("mute", AndroidReadback.outputFailure(false, true, 1, false, false))
        assertEquals("volume", AndroidReadback.outputFailure(false, false, 0, false, false))
        assertEquals("focus", AndroidReadback.outputFailure(false, false, 1, true, false))
        assertEquals("interruption_filter", AndroidReadback.outputFailure(false, false, 1, false, true))
        for (cause in listOf("mute", "volume", "route", "engine", "empty_audio", "focus", "stop_control")) {
            val marks = mutableListOf<String>()
            val gate = SpokenFinal(ReadbackWindow(), { 0L }, { fail() }, { cause != "stop_control" },
                { _, ticket, _ -> ticket.failure = cause; false }, timing = { marks += it })
            assertTrue(gate.run("private", { true }) { error("dispatch") } is Done.Refused)
            assertEquals(listOf("announcement_failure cause=$cause", "outcome=announcement_failed reason=$cause"), marks.takeLast(2))
            assertFalse(marks.any { "private" in it })
        }
    }
}
