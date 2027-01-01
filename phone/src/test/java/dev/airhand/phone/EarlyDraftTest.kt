package dev.airhand.phone

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class EarlyDraftTest : MilestoneLoop.Sources {
    override fun index() = error("No new searches")
    override fun read(key: String) = error("No new reads")
    private val started = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private val permit = AccessWindow.agent({ 0 }, { true })
    private val requests = mutableListOf<Map<String, Any?>>()
    private val spoken = mutableListOf<String>()
    private val queue = LinkedBlockingQueue<() -> Unit>()
    private val conversation = ResearchConversation(permit) { input ->
        requests += checkNotNull(EngineJson.read(input))
        if (requests.size == 1) {
            started.countDown()
            check(release.await(3, TimeUnit.SECONDS))
        }
        """{"spoken":"Draft ${requests.size}"}"""
    }
    private val loop = MilestoneLoop(this, { error("No new plans") }, permit.child(), conversation = conversation)
    private val timers = mutableListOf<() -> Unit>()
    private val voice = ResearchVoice(loop, {}, spoken::add, timing = ResearchVoice.Timing.STABLE, scheduleDraft = { delay, action ->
        assertEquals(450L, delay)
        timers += action
    }) { queue.add(it) }

    private fun begin(words: String = "Why?") {
        conversation.retain("Goal", emptyList(), emptyMap(), MilestoneLoop.State.COMPLETE, "Plan", "Summary")
        voice.publish(MilestoneLoop.Result(MilestoneLoop.State.COMPLETE, "Plan", 2, 0, 0))
        voice.heard(words, false)
    }

    private fun waitForDraft() = assertTrue(started.await(2, TimeUnit.SECONDS))
    private fun deliver() = checkNotNull(queue.poll(2, TimeUnit.SECONDS)).invoke()

    @After fun close() {
        release.countDown()
        voice.cancelPhoneTask()
    }

    @Test fun unchangedCaptionReusesOneDraftOnlyAfterHandoff() {
        begin()
        waitForDraft()
        voice.heard("Why?", false)
        voice.heard("Why?", true)
        release.countDown()
        assertNull(queue.poll(100, TimeUnit.MILLISECONDS))
        assertEquals(listOf("Summary"), spoken)
        voice.correction("Why?")
        deliver()
        assertEquals(1, requests.size)
        assertEquals(listOf("Summary", "Draft 1"), spoken)
    }

    @Test fun correctedQuestionNeverPlaysOrRemembersTheFirstDraft() {
        begin()
        waitForDraft()
        val words = "Why? I meant the other one?"
        voice.heard("Why? I meant?", false)
        voice.heard(words, false)
        voice.correction(words)
        release.countDown()
        deliver()
        assertEquals(listOf("Why?", words), requests.map { it["question"] })
        assertEquals(listOf("Summary", "Draft 2"), spoken)
        voice.heard("Again?", false)
        voice.correction("Again?")
        deliver()
        assertEquals(listOf(mapOf("question" to words, "reply" to "Draft 2")), requests.last()["dialogue"])
    }

    @Test fun changedDialogueInvalidatesAnOtherwiseIdenticalQuestion() {
        begin()
        waitForDraft()
        conversation.remember("Prior", "Answer")
        voice.correction("Why?")
        release.countDown()
        deliver()
        assertEquals(2, requests.size)
    }

    @Test fun lockedBeforeSettlementPreventsPlayback() {
        begin()
        waitForDraft()
        permit.close()
        release.countDown()
        voice.correction("Why?")
        assertNull(queue.poll(100, TimeUnit.MILLISECONDS))
        assertEquals(listOf("Summary"), spoken)
        assertEquals(1, requests.size)
    }

    @Test fun anotherTurnInvalidatesEvenAnAlreadySettledAnswerInTheQueue() {
        begin()
        voice.correction("Why?")
        release.countDown()
        val stale = checkNotNull(queue.poll(2, TimeUnit.SECONDS))
        voice.heard("How much?", false)
        stale()
        voice.correction("How much?")
        deliver()
        assertEquals(emptyList<Any>(), requests.last()["dialogue"])
        assertEquals(listOf("Summary", "Draft 2"), spoken)
    }

    @Test fun onlyLatestUnpunctuatedCaptionCanStartAnEarlyDraft() {
        begin("How")
        voice.heard("How much", false)
        timers.first()()
        assertFalse(started.await(100, TimeUnit.MILLISECONDS))
        timers.last()()
        waitForDraft()
        assertEquals("How much", requests.single()["question"])
        voice.correction("How much")
        release.countDown()
        deliver()
        assertEquals(1, requests.size)
    }

    @Test fun oldTimerCannotDraftDuringANewQuestion() {
        begin("Explain")
        voice.correction("Explain")
        release.countDown()
        deliver()
        voice.heard("Next", false)
        timers.first()()
        timers.last()()
        voice.correction("Next")
        deliver()
        assertEquals(listOf("Explain", "Next"), requests.map { it["question"] })
    }

    @Test fun handoffBeforeTheTimerUsesNormalPath() {
        begin("Explain")
        assertFalse(started.await(100, TimeUnit.MILLISECONDS))
        voice.correction("Explain")
        release.countDown()
        deliver()
        assertEquals(1, requests.size)
        assertEquals(listOf("Summary", "Draft 1"), spoken)
    }
}
