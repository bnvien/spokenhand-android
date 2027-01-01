package dev.airhand.phone

import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.LinkedBlockingQueue
import android.os.Bundle
import android.util.Base64

/** Replay only synthetic input deltas and client delegations on the real voice
 * queue. Synthesize the permitted speech locally to memory on a muted emulator. */
internal class ResearchSpeechProbe(private val host: PhoneProbe, nonce: String, loop: MilestoneLoop) :
    VoiceAudio, LiveVoiceTransport {
    override val rateHz = 24000
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var receive: (String) -> Unit
    private val agent = LiveVoiceAgent(this, this, later = { delay, action -> handler.postDelayed(action, delay) })
    private val speech = Executors.newSingleThreadExecutor()
    private val rendered = LinkedBlockingQueue<java.util.concurrent.Future<Pair<String, Int>>>()
    private val voice = ResearchVoice(loop, {}, { words ->
        rendered.add(speech.submit<Pair<String, Int>> {
            val pcm = FixtureSpeech(host).render(words, pad = false, maxSeconds = 240)
            check(pcm.any { it != 0.toByte() })
            words to pcm.size
        })
    }) { action -> handler.post(action) }
    private val questions: List<*>
    private val turns: List<*>

    init {
        val file = File(host.targetContext.cacheDir, "comparison-$nonce-speech-0.json")
        try {
            check(file.length() in 1..32000)
            val trace = checkNotNull(EngineJson.read(file.readText()))
            turns = trace["turns"] as List<*>
            questions = trace["questions"] as? List<*> ?: emptyList<Any>()
            check(questions.size <= 3)
        } finally { file.delete() }
        host.runOnMainSync { agent.start(voice) }
    }

    override fun connect(first: String, receive: (String) -> Unit, failed: (String) -> Unit) {
        this.receive = receive
        check(first.contains(ResearchVoice.CONTEXT))
        receive("""{"type":"session.started","session":{"model":"gpt-live-1.2"}}""")
    }

    fun inject(index: Int) = replay(turns[index] as List<*>)

    private fun replay(turn: List<*>) {
        val first = (turn.first() as Map<*, *>)["ms"] as Int
        val started = CountDownLatch(1)
        for (row in turn) {
            row as Map<*, *>
            val delay = (row["ms"] as Int) - first
            check(delay in 0..15000)
            val packet = row["packet"] as Map<*, *>
            check(packet["type"] in setOf("session.input_transcript.delta", "session.delegation.created"))
            val raw = EngineJson.write(packet)
            handler.postDelayed({
                receive(raw)
                // Exercise transport redelivery and unrelated model audio.
                if (packet["type"] == "session.delegation.created") receive(raw)
                if (delay == 0) {
                    receive("""{"type":"session.output_audio.delta","delta":"AAM="}""")
                    handler.post { started.countDown() }
                }
            }, delay.toLong())
        }
        check(started.await(3, TimeUnit.SECONDS))
    }

    private fun clip() = checkNotNull(rendered.poll(85, TimeUnit.SECONDS)).get(45, TimeUnit.SECONDS)

    fun verify(result: MilestoneLoop.Result, edits: Int, report: Bundle): String {
        host.runOnMainSync {
            voice.publish(result)
            voice.publish(result)
        }
        check(rendered.size == edits + 1)
        repeat(edits) { check(clip().first == "Got it. I’ll update the plan.") }
        val summary = clip()
        check(summary.first != result.text)
        val spoken = mutableListOf(summary.first)
        val durations = mutableListOf(summary.second / 32)
        for (turn in questions) {
            replay(turn as List<*>)
            val answer = clip()
            spoken += answer.first
            durations += answer.second / 32
        }
        check(rendered.isEmpty())
        report.putString("utterances", Base64.encodeToString(EngineJson.write(spoken).toByteArray(), Base64.NO_WRAP))
        return "acks=$edits verified_answers=${spoken.size} milliseconds=${durations.joinToString(",")}"
    }

    fun finishProbe() {
        host.runOnMainSync { agent.close() }
        speech.shutdownNow()
    }
    override fun startMic(samples: (ShortArray) -> Unit) = Unit
    override fun stopMic() = Unit
    override fun flushPlayback() = Unit
    override fun play(samples: ShortArray) = error("Autonomous model audio reached playback")
    override fun send(text: String) = error("Unexpected outgoing message")
    override fun finish() = Unit
    override fun close() = Unit
}
