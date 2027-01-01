package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Exercise the Live socket boundary, turn assembly, correction gate and final speech together. */
internal class ResearchVoiceTest : VoiceAudio, LiveVoiceTransport, MilestoneLoop.Sources {
    override val rateHz = 24000
    private lateinit var receive: (String) -> Unit
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private val spoken = mutableListOf<String>()
    private var interrupts = 0
    private val permit = AccessWindow.agent({ 0 }, { true })
    private val agent = LiveVoiceAgent(this, this, later = { delay, action ->
        if (delay == 0L) action() else timers.add(delay to action)
    })
    private val seen = mutableListOf<Map<String, Any?>>()
    private val paused = CountDownLatch(1)
    private val resume = CountDownLatch(1)
    private val loop = MilestoneLoop(this, { input ->
        seen += checkNotNull(EngineJson.read(input))
        when {
            seen.size == 1 -> """{"summary":"","action":"read","milestones":[{"source":"room","purpose":"Size"}],"answer":""}"""
            seen.size == 2 -> {
                paused.countDown()
                check(resume.await(3, TimeUnit.SECONDS))
                """{"action":"draft","milestones":[],"answer":"Obsolete","summary":"Old speech"}"""
            }
            else -> """{"action":"draft","milestones":[],"answer":"Latest","summary":"Short answer"}"""
        }
    }, permit.child(), conversation = ResearchConversation(permit) { error("Unexpected question") })
    private val voice = ResearchVoice(loop, { interrupts++ }, spoken::add) { it() }
    private val task = FutureTask { loop.run("Find a room") }

    override fun index() = mapOf("room" to "Room")
    override fun read(key: String) = "20 seats"
    override fun connect(first: String, receive: (String) -> Unit, failed: (String) -> Unit) {
        this.receive = receive
        receive("""{"type":"session.started","session":{"model":"gpt-live-1.2"}}""")
    }
    override fun send(text: String) = error("Unexpected outgoing voice event")
    override fun finish() = Unit
    override fun close() = Unit
    override fun startMic(samples: (ShortArray) -> Unit) = Unit
    override fun stopMic() = Unit
    override fun flushPlayback() = Unit
    override fun play(samples: ShortArray) = error("Unverified playback")

    private fun begin() {
        Thread(task).start()
        assertTrue(paused.await(2, TimeUnit.SECONDS))
        agent.start(voice)
    }

    private fun words(text: String) = receive(EngineJson.write(mapOf("type" to "session.input_transcript.delta",
        "start_ms" to 100, "end_ms" to 600, "delta" to text)))
    private fun delegate() = receive("""{"type":"session.delegation.created","offset_ms":800,"delegation":{"id":"a","target":"client"}}""")
    private fun fire(ms: Long) = timers.toList().filter { it.first == ms }.forEach { it.second() }
    private fun waiting() {
        resume.countDown()
        assertThrows(java.util.concurrent.TimeoutException::class.java) { task.get(100, TimeUnit.MILLISECONDS) }
    }
    private fun done(): MilestoneLoop.Result {
        resume.countDown()
        val result = task.get(2, TimeUnit.SECONDS)
        voice.publish(result)
        voice.publish(result)
        return result
    }

    @Test fun earlyWordsHoldApprovalAndDuplicateDeliveryDoesNotRestartTask() {
        begin()
        words("Actually ")
        waiting()
        words("make it twelve")
        delegate()
        delegate()
        receive("""{"type":"session.output_audio.delta","delta":"AAM="}""")
        receive("""{"type":"session.output_transcript.delta","delta":"Obsolete","start_ms":600,"end_ms":800}""")
        fire(250)
        delegate()
        words("duplicate")
        fire(1200)
        assertEquals("Latest", done().text)
        assertEquals(listOf("Actually make it twelve"), seen.last()["user_updates"])
        assertEquals(listOf("Got it. I’ll update the plan.", "Short answer"), spoken)
        assertEquals(1, interrupts)
    }

    @Test fun earlyDelegationHoldsApprovalUntilLateWordsArrive() {
        begin()
        delegate()
        waiting()
        words("Instead make it fifteen")
        fire(250)
        assertEquals("Latest", done().text)
        assertEquals(listOf("Instead make it fifteen"), seen.last()["user_updates"])
    }

    @Test fun standaloneStopWinsOverApproval() {
        begin()
        words("Stop")
        assertEquals(MilestoneLoop.State.STOPPED, done().state)
        assertTrue(spoken.isEmpty())
    }

    @Test fun missingTranscriptWithholdsOldResult() {
        begin()
        delegate()
        waiting()
        fire(1200)
        assertEquals(MilestoneLoop.State.STOPPED, done().state)
        assertTrue(spoken.isEmpty())
    }

    @Test fun shortcutCannotEscapeResearch() {
        begin()
        words("scroll down")
        timers.toList().filter { it.first < 1000 }.forEach { it.second() }
        assertTrue(spoken.isEmpty())
        delegate()
        fire(0)
        fire(250)
        assertEquals("Latest", done().text)
        assertEquals(listOf("scroll down"), seen.last()["user_updates"])
    }

    @Test fun closingDuringPartialWordsReleasesWorkerWithoutPlayback() {
        begin()
        words("wait")
        waiting()
        agent.close()
        assertEquals(MilestoneLoop.State.STOPPED, done().state)
        assertTrue(spoken.isEmpty())
    }

    @Test fun overlongSpokenEditCannotBeTruncatedIntoADifferentRequest() {
        begin()
        words("Please do not " + "x".repeat(4_000))
        delegate()
        fire(250)
        assertEquals(MilestoneLoop.State.STOPPED, done().state)
        assertTrue(spoken.isEmpty())
    }
}
