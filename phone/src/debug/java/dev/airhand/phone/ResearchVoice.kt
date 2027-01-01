package dev.airhand.phone

import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** One read-only task in a dedicated Live session. Calls arrive on the voice
 * queue. The research loop runs on a separate worker and posts its result here. */
internal class ResearchVoice(
    private val loop: MilestoneLoop,
    private val interrupt: () -> Unit,
    private val speak: (String) -> Unit,
    private val pause: () -> (() -> Unit)? = { null },
    private val timing: Timing = Timing.SETTLED,
    private val scheduleDraft: ((Long, () -> Unit) -> Unit)? = null,
    private val speech: Speech? = null,
    private val post: (() -> Unit) -> Unit
) : SpokenResearch {
    override val context get() = CONTEXT
    enum class Timing { SETTLED, PUNCTUATION, STABLE, HANDOFF }

    /** Rendering must be offline, in memory and silent. Only play may submit samples. */
    class Speech(val render: (String) -> ShortArray,
                 val play: (String, ShortArray) -> Unit, val answered: () -> Unit = {},
                 val settled: () -> Unit = {})

    private val renderer = speech?.let { Executors.newSingleThreadExecutor() }
    private var preparing: CompletableFuture<ShortArray?>? = null

    private fun discard(audio: CompletableFuture<ShortArray?>?) {
        if (audio != null && !audio.complete(null)) audio.getNow(null)?.fill(0)
    }

    private fun prepare(audio: CompletableFuture<ShortArray?>, text: String, turn: Long) {
        try {
            checkNotNull(renderer).execute {
                if (audio.isDone || turn != generation || !conversation.active()) return@execute discard(audio)
                val samples = try {
                    checkNotNull(speech).render(text).takeIf { it.isNotEmpty() }
                } catch (_: Exception) { null }
                // A rejected or interrupted turn may have finished while TTS was running.
                if (turn != generation || !conversation.active() || !audio.complete(samples)) {
                    samples?.fill(0)
                    discard(audio)
                }
            }
        } catch (_: RejectedExecutionException) { discard(audio) }
    }

    private val conversation = checkNotNull(loop.conversation)
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var generation = 0L
    private var stopped = false
    private var pending = false
    private var released = false
    private var awaitingReply: String? = null

    override fun canExtend(): Boolean = !stopped && released && awaitingReply != null && conversation.active()
    // Only the serial worker reads and writes the result. The voice queue owns the handle.
    private class Attempt { var draft: ResearchConversation.Draft? = null }
    private var attempt: Attempt? = null
    private var revision = 0L

    // A follow-up can arrive between a new speech onset and its first caption.
    // Both the gate and the deferred delivery belong to the voice queue.
    private var hold: Any? = null
    private var deferred: (() -> Unit)? = null

    private fun invalidateReply() {
        generation++
        hold = null
        deferred = null
        discard(preparing)
        preparing = null
    }

    override fun possibleRepeat(grace: Long, later: (Long, () -> Unit) -> Unit) {
        // Never shorten a microphone pause that is already in progress.
        val duration = if (hold == null) grace else CAPTION_GRACE_MS
        onset { _, release -> later(duration, release) }
    }

    /** The detector is only an early hint. It never edits the task or clears speech. */
    override fun onset(later: (Long, () -> Unit) -> Unit) {
        if (!released || stopped) return
        if (hold == null && awaitingReply == null &&
            !(pending && attempt != null && timing == Timing.HANDOFF)) {
            if (pending) return
            deferred = pause() ?: return
        }
        // A second onset renews the same pause. Never resume audio through an
        // older timer, even if the audio track was already paused.
        val hint = Any()
        hold = hint
        later(CAPTION_GRACE_MS) {
            if (hold === hint) {
                hold = null
                val release = deferred
                deferred = null
                if (conversation.active()) release?.invoke() else cancelPhoneTask()
            }
        }
    }

    override fun heard(words: String, final: Boolean) {
        if (final || stopped || words.none(Char::isLetterOrDigit)) return
        hearing()
        if (stopped || !released || attempt != null || timing == Timing.SETTLED || timing == Timing.HANDOFF) return
        val turn = generation
        val caption = ++revision
        if (words.endsWith('?')) startDraft(words, turn)
        else if (timing == Timing.STABLE) scheduleDraft?.invoke(450) {
            if (!stopped && pending && generation == turn && caption == revision && attempt == null)
                startDraft(words, turn)
        }
    }

    override fun handoff(words: String) {
        if (timing == Timing.HANDOFF && !stopped && pending && released && attempt == null)
            startDraft(words, generation)
    }

    private fun startDraft(words: String, turn: Long) {
        val pendingDraft = Attempt()
        attempt = pendingDraft
        worker.execute {
            pendingDraft.draft = conversation.draft(words) { generation == turn }
        }
    }

    override fun hearing() {
        if (stopped || pending) return
        pending = true
        invalidateReply()
        val unanswered = awaitingReply
        awaitingReply = null
        if (unanswered != null && !conversation.interrupted(unanswered)) return cancelPhoneTask()
        if (conversation.active() && (released || loop.hearing())) interrupt() else cancelPhoneTask()
    }

    override fun correction(words: String) {
        if (stopped) return
        if (!pending || !conversation.active()) return cancelPhoneTask()
        pending = false
        if (!released) {
            if (!loop.correct(words)) return cancelPhoneTask()
            speak("Got it. I’ll update the plan.")
            return
        }
        val turn = generation
        awaitingReply = words
        speech?.settled?.invoke()
        val candidate = attempt
        attempt = null
        val audio = speech?.let { CompletableFuture<ShortArray?>() }
        preparing = audio
        worker.execute {
            val reply = conversation.answer(words, candidate?.draft) { generation == turn }

            fun deliver(samples: ShortArray?) {
                if (stopped || turn != generation || !conversation.active()) {
                    samples?.fill(0)
                } else {
                    preparing = null
                    awaitingReply = null
                    if (reply != null) conversation.remember(words, reply)
                    else conversation.clearInterrupted()
                    if (reply != null && samples != null) checkNotNull(speech).play(reply, samples)
                    else speak(reply ?: "I couldn’t answer that from this research.")
                }
            }

            fun release(samples: ShortArray?) = post {
                if (turn == generation && hold != null) deferred = { deliver(samples) }
                else deliver(samples)
            }

            if (reply == null || audio == null || speech == null) {
                discard(audio)
                release(null)
            } else {
                speech.answered()
                prepare(audio, reply, turn)
                audio.thenAccept { release(it) }
            }
        }
    }

    fun publish(result: MilestoneLoop.Result) {
        if (stopped || pending || released) return
        val summary = conversation.summary()
        if (summary == null || result.state != MilestoneLoop.State.COMPLETE) return cancelPhoneTask()
        released = true
        speak(summary)
    }

    override fun cancelPhoneTask() {
        if (stopped) return
        stopped = true
        awaitingReply = null
        attempt = null
        invalidateReply()
        renderer?.shutdown()
        conversation.close()
        worker.shutdownNow()
        interrupt()
        loop.stop()
    }

    // A research session must never start ordinary phone actions or relay
    // autonomous speech. Only a released answer and acknowledgements may play.
    override fun phoneTask(request: String, progress: (String) -> Unit, done: (VoiceOutcome) -> Unit) =
        cancelPhoneTask()
    override fun said(words: String, final: Boolean) = Unit
    override fun failed(explanation: String) = cancelPhoneTask()
    override fun state(state: VoiceAgentState) {
        if (state == VoiceAgentState.ENDED) cancelPhoneTask()
    }

    companion object {
        // Only for sustained audio with no caption. Confirmed words invalidate immediately.
        private const val CAPTION_GRACE_MS = 3_500L
        const val CONTEXT = " A read-only research task is already running on the phone. " +
            "Silently delegate each complete correction and follow-up question to the client, even after the answer. " +
            "The app handles all speech. Never respond with audio."
    }
}
