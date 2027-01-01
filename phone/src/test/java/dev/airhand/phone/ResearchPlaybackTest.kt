package dev.airhand.phone

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Invalidate a settled answer at each playback boundary. */
class ResearchPlaybackTest : MilestoneLoop.Sources {
    override fun index() = error("Unexpected search")
    override fun read(key: String) = error("Unexpected read")
    private val rendering = CountDownLatch(1)
    private val finishRender = CountDownLatch(1)
    private val rendered = CountDownLatch(1)
    private val answered = CountDownLatch(1)
    private val queue = LinkedBlockingQueue<() -> Unit>()
    private val spoken = mutableListOf<String>()
    private val playback = mutableListOf<Pair<String, ShortArray>>()
    private val samples = shortArrayOf(1, 2, 3)
    private val permit = AccessWindow.agent({ 0 }) { true }
    private var broken = false
    private val proposed = "Twenty dollars."
    private var synthesized = ""
    private lateinit var voice: ResearchVoice

    private fun CountDownLatch.waitFor() = assertTrue(await(3, TimeUnit.SECONDS))

    private val conversation = ResearchConversation(permit) { """{"spoken":"Twenty dollars."}""" }

    private fun begin(handoff: Boolean = false) {
        val loop = MilestoneLoop(this, { error("No planning") }, permit.child(), conversation = conversation)
        val output = ResearchVoice.Speech({ text ->
            synthesized = text
            rendering.countDown()
            finishRender.waitFor()
            rendered.countDown()
            if (broken) error("TTS failure")
            samples
        }, { text, pcm -> playback.add(text to pcm) }, answered::countDown)
        val timing = if (handoff) ResearchVoice.Timing.HANDOFF else ResearchVoice.Timing.SETTLED
        voice = ResearchVoice(loop, {}, spoken::add, timing = timing, speech = output) { queue.add(it) }
        conversation.retain("Goal", emptyList(), emptyMap(), MilestoneLoop.State.COMPLETE, "Report", "Summary")
        voice.publish(MilestoneLoop.Result(MilestoneLoop.State.COMPLETE, "Report", 2, 0, 0))
        voice.heard("How much?", false)
        if (handoff) voice.handoff("How much?")
        voice.correction("How much?")
        rendering.waitFor()
    }

    private fun next() = checkNotNull(queue.poll(3, TimeUnit.SECONDS))

    @After fun cancel() {
        finishRender.countDown()
        if (::voice.isInitialized) voice.cancelPhoneTask()
    }

    private fun verifyPlayed() {
        next()()
        assertEquals("Twenty dollars.", synthesized)
        assertEquals(proposed, synthesized)
        assertEquals(proposed, playback.single().first)
        assertSame(samples, playback.single().second)
        assertArrayEquals(shortArrayOf(1, 2, 3), samples)
        assertEquals(listOf("Summary"), spoken)
        assertTrue(queue.isEmpty())
    }

    @Test fun answerWaitsForRender() {
        begin()
        assertNull(queue.poll(100, TimeUnit.MILLISECONDS))
        finishRender.countDown()
        verifyPlayed()
    }

    @Test fun newQuestionAfterAnswerDiscardsQueuedPlayback() {
        begin()
        finishRender.countDown()
        val delivery = next()
        voice.heard("Wait", false)
        delivery()
        assertTrue(playback.isEmpty())
        assertArrayEquals(ShortArray(3), samples)
        assertEquals(listOf("Summary"), spoken)
    }

    @Test fun lockAfterAnswerBlocksPreparedAudio() {
        begin()
        finishRender.countDown()
        val delivery = next()
        permit.close()
        delivery()
        assertTrue(playback.isEmpty())
        assertArrayEquals(ShortArray(3), samples)
        assertEquals(listOf("Summary"), spoken)
    }

    @Test fun stopDuringRenderingDropsLateSamples() {
        begin()
        answered.waitFor()
        voice.cancelPhoneTask()
        finishRender.countDown()
        rendered.waitFor()
        queue.poll(200, TimeUnit.MILLISECONDS)?.invoke()
        assertTrue(playback.isEmpty())
        assertEquals(listOf("Summary"), spoken)
    }

    @Test fun renderFailureCanOnlyFallBackToSettledText() {
        broken = true
        begin()
        finishRender.countDown()
        rendered.waitFor()
        next()()
        assertTrue(playback.isEmpty())
        assertEquals(listOf("Summary", "Twenty dollars."), spoken)
    }

    @Test fun resumedSpeechAfterSettlementHoldsAudioUntilTheDelayedCorrectionArrives() {
        begin(handoff = true)
        val timers = mutableListOf<() -> Unit>()
        // Live can delegate before a pause ends. A new onset can precede its caption.
        voice.onset { _, action -> timers.add(action) }
        finishRender.countDown()
        next()()
        assertTrue(playback.isEmpty())
        voice.heard("Actually, compare both flights including fees.", false)
        timers.forEach { it() }
        assertTrue(playback.isEmpty())
        assertArrayEquals(ShortArray(3), samples)
        assertEquals(listOf("Summary"), spoken)
    }

    @Test fun onlyLatestUnconfirmedOnsetMayReleaseTheHeldReplyOnce() {
        begin(handoff = true)
        val timers = mutableListOf<() -> Unit>()
        repeat(2) { voice.onset { delay, action ->
            assertEquals(3500L, delay)
            timers.add(action)
        } }
        finishRender.countDown()
        next()()
        timers.first()()
        assertTrue(playback.isEmpty())
        timers.last()()
        timers.last()()
        assertEquals(proposed, playback.single().first)
        assertSame(samples, playback.single().second)
    }

    @Test fun lockDuringUnconfirmedOnsetPreventsTimeoutPlayback() {
        begin(handoff = true)
        lateinit var expire: () -> Unit
        voice.onset { _, action -> expire = action }
        finishRender.countDown()
        next()()
        permit.close()
        expire()
        assertTrue(playback.isEmpty())
        assertArrayEquals(ShortArray(3), samples)
    }
}
