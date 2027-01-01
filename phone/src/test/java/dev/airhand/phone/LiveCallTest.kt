package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** One connection with video: what is sent to start it, whose sound goes where, and what the planner gets from the camera. */
class LiveCallTest {
    private fun answer(text: String) = runCatching { LiveCallRequest.answer(text.byteInputStream()) }.getOrNull()
    private val sdp = """{"session":{"id":"s"},"transport":{"type":"webrtc","sdp":"v=0\r\n"}}"""

    @Test fun theRequestCarriesTheSameSessionWithoutASoundFormat() {
        val body = checkNotNull(EngineJson.read(LiveCallRequest.body(LiveVoiceWire(24_000).start("cedar", " memory", "high"), "v=0 offer").decodeToString()))
        assertEquals(setOf("session", "transport"), body.keys)
        assertEquals(mapOf("type" to "webrtc", "sdp" to "v=0 offer"), body["transport"])
        val session = body["session"] as Map<*, *>
        assertEquals(mapOf("output" to mapOf("voice" to "cedar")), session["audio"])
        assertEquals("gpt-live-1.2", session["model"])
        assertEquals("high", session["speech_eagerness"])
        assertEquals(false, session["store"])
        assertEquals(mapOf("type" to "client"), session["delegation"])
        assertTrue((session["instructions"] as String).endsWith(" memory"))
    }

    @Test fun theAnswerIsReadWholeOrNotAtAll() {
        assertEquals("v=0\r\n", answer("HTTP/1.1 201 Created\r\nContent-Length: ${sdp.length}\r\n\r\n$sdp"))
        val half = sdp.length / 2
        assertEquals("v=0\r\n", answer("HTTP/1.1 201 Created\r\nTransfer-Encoding: chunked\r\n\r\n" +
            "${half.toString(16)}\r\n${sdp.take(half)}\r\n${(sdp.length - half).toString(16)};x=1\r\n${sdp.drop(half)}\r\n0\r\n\r\n"))
        assertNull(answer("HTTP/1.1 401 Unauthorized\r\nContent-Length: ${sdp.length}\r\n\r\n$sdp"))
        assertNull(answer("HTTP/1.1 201 Created\r\nContent-Length: ${sdp.length + 1}\r\n\r\n$sdp"))
        assertNull(answer("HTTP/1.1 201 Created\r\nContent-Length: 999999999\r\n\r\n$sdp"))
        assertNull(answer("HTTP/1.1 201 Created\r\nContent-Length: 2\r\n\r\n{}"))
    }

    @Test fun theCameraNotesAreSilentAndHaveTheirOwnIds() {
        val wire = LiveVoiceWire(24_000)
        val on = checkNotNull(EngineJson.read(wire.camera(true)))
        val off = checkNotNull(EngineJson.read(wire.camera(false)))
        for (note in listOf(on, off)) {
            assertEquals("session.instructions.append", note["type"])
            assertTrue(note.containsKey("delegation_id") && note["delegation_id"] == null)
            assertTrue((note["content"] as String).let { "Don't announce this change" in it && LiveVoiceWire.fits(it) })
        }
        assertNotEquals(on["event_id"], off["event_id"])
    }

    @Test fun theConnectionThatCarriesTheCameraIsTheDefault() = assertTrue(LiveConnection.webRtc)

    /** The microphone and the far end's sound on lines of their own: nothing of either goes through messages. */
    @Test fun soundOnItsOwnLineReachesTheAgentOnlyOnceTheSessionIsOpen() {
        val sent = mutableListOf<String>()
        val spoken = mutableListOf<ShortArray>()
        val played = mutableListOf<ShortArray>()
        lateinit var incoming: (String) -> Unit
        lateinit var hear: (ShortArray) -> Unit
        lateinit var mic: (ShortArray) -> Unit
        val failures = mutableListOf<String>()
        val line = object : LiveVoiceTransport {
            override fun connect(first: String, receive: (String) -> Unit, failed: (String) -> Unit) { incoming = receive }
            override fun send(text: String) { sent += text }
            override fun finish() = Unit
            override fun close() = Unit
            override fun microphone(samples: ShortArray): Boolean { spoken += samples; return true }
            override fun hear(sound: (ShortArray) -> Unit) { hear = sound }
        }
        val audio = object : VoiceAudio {
            override val rateHz = 24_000
            override fun startMic(samples: (ShortArray) -> Unit) { mic = samples }
            override fun stopMic() = Unit
            override fun play(samples: ShortArray) { played += samples }
            override fun flushPlayback() = Unit
            override fun close() = Unit
        }
        val host = object : VoiceAgentHost {
            override fun phoneTask(request: String, progress: (String) -> Unit, done: (VoiceOutcome) -> Unit) = Unit
            override fun cancelPhoneTask() = Unit
            override fun heard(words: String, final: Boolean) = Unit
            override fun said(words: String, final: Boolean) = Unit
            override fun state(state: VoiceAgentState) = Unit
            override fun failed(explanation: String) { failures += explanation }
        }
        val agent = LiveVoiceAgent(audio, line, later = { delay, job -> if (delay == 0L) job() }, clockMs = { 0L }, trace = {})
        agent.start(host)
        hear(ShortArray(480))
        assertTrue("Silence before the session is open is no failure", failures.isEmpty() && played.isEmpty())
        incoming("""{"type":"session.started","session":{"model":"gpt-live-1.2","audio":{"output":{"voice":"marin"}}}}""")
        mic(shortArrayOf(1, 2))
        hear(ShortArray(480) { 900 })
        assertEquals(listOf(1.toShort(), 2.toShort()), spoken.single().toList())
        assertTrue(sent.none { "input_audio" in it })
        assertEquals(480, played.sumOf { it.size })
        agent.close()
    }

    @Test fun aCameraReadFinishingAfterLockHasNoPicture() {
        val clock = CameraSight.clock
        try {
            CameraSight.clock = { 400L }
            val copying = java.util.concurrent.CountDownLatch(1)
            val finish = java.util.concurrent.CountDownLatch(1)
            CameraSight.source = {
                copying.countDown()
                check(finish.await(2, java.util.concurrent.TimeUnit.SECONDS))
                byteArrayOf(1, 2, 3)
            }
            val read = java.util.concurrent.FutureTask { CameraSight.now() }
            kotlin.concurrent.thread { read.run() }
            check(copying.await(2, java.util.concurrent.TimeUnit.SECONDS))
            CameraSight.source = null
            CameraSight.forget()
            finish.countDown()
            assertNull(read.get()?.picture)
        } finally {
            CameraSight.source = null
            CameraSight.forget()
            CameraSight.clock = clock
        }
    }

    @Test fun aStillFromBeforeALockIsNotStoredAfterIt() {
        val clock = CameraSight.clock
        try {
            CameraSight.clock = { 400L }
            CameraSight.source = null
            CameraSight.forget()
            val before = CameraSight.wipes
            CameraSight.forget()
            CameraSight.keep(byteArrayOf(1, 2, 3), 1L, before)
            assertNull(CameraSight.now())
            CameraSight.keep(byteArrayOf(1, 2, 3), 1L, CameraSight.wipes)
            assertEquals(3, CameraSight.now()?.picture?.size)
        } finally {
            CameraSight.forget()
            CameraSight.clock = clock
        }
    }

    @Test fun aPictureReadAfterALockIsWholeAgain() {
        val clock = CameraSight.clock
        try {
            CameraSight.clock = { 400L }
            CameraSight.forget()
            CameraSight.source = { byteArrayOf(1, 2, 3) }
            val view = checkNotNull(CameraSight.now())
            assertEquals(3, view.picture?.size)
            CameraSight.forget()
            assertNull(view.picture)
            assertEquals(3, CameraSight.now()?.picture?.size)
        } finally {
            CameraSight.source = null
            CameraSight.forget()
            CameraSight.clock = clock
        }
    }

    @Test fun theNewestClearPictureIsChosen() {
        assertEquals(-1, CameraStills.choose(emptyList()))
        assertEquals(2, CameraStills.choose(listOf(5.0, 6.0, 5.5)))
        // The last ones are blurred by a movement.
        assertEquals(1, CameraStills.choose(listOf(9.0, 10.0, 3.0, 2.0)))
        assertEquals(0, CameraStills.choose(listOf(0.0)))
    }

    @Test fun aCameraPictureIsMarkedAndNeverTheScreen() {
        val screen = "SCREEN".toByteArray()
        val seen = "CAMERA".toByteArray()
        val view = ScreenView("app", "Home", emptyList(), id = 1)
        fun texts(body: Map<String, Any?>) = EngineJson.write(body)
        fun code(bytes: ByteArray) = java.util.Base64.getEncoder().encodeToString(bytes)
        val open = texts(LineWire.question(OpenAiProfile.SOL_LOW_ULTRAFAST, view, "{}", screen, camera = CameraSight.View(seen), set = Skills.now()))
        assertTrue(open.indexOf(code(screen)) in 1 until open.indexOf("NOT the phone's screen") && open.indexOf("NOT the phone's screen") < open.indexOf(code(seen)))
        val without = texts(LineWire.question(OpenAiProfile.SOL_LOW_ULTRAFAST, view, "{}", screen, set = Skills.now()))
        assertFalse("NOT the phone's screen" in without)
        assertFalse("camera" in texts(LineWire.question(OpenAiProfile.SOL_LOW_ULTRAFAST, view, "{}", screen, previous = "one", set = Skills.now())))
    }
}
