package dev.airhand.phone

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** One testbed session. Synthetic 20 ms input frames go through Live's real mic
 * callback. Android's normal playback writer runs at zero volume. No AudioRecord. */
internal class ContinuousSpeechProbe(private val host: PhoneProbe, private val nonce: String,
    private val loop: MilestoneLoop, private val noise: Boolean, private val early: String?,
    private val draftStarts: LongArray) : VoiceAudio, LiveVoiceTransport {
    private val handler = Handler(Looper.getMainLooper())
    private val failure = AtomicReference<Throwable>()
    private val audio = AndroidVoiceAudio({ failure.set(IllegalStateException("Audio failed")) }, muted = { true })
    override val rateHz = audio.rateHz
    private val agent = LiveVoiceAgent(this, this, later = { delay, action -> handler.postDelayed(action, delay) })
    private val utterances = LinkedBlockingQueue<String>()
    private val schedule: ((Long, () -> Unit) -> Unit)? = if (early == "stable") {
        { delay, action -> handler.postDelayed(action, delay) }
    } else null
    private val played = LinkedBlockingQueue<Pair<String, Int>>()
    private val voice = ResearchVoice(loop, ::interrupt, { utterances.add(it) }, ::pause,
        timing = ResearchVoice.Timing.valueOf(early?.uppercase() ?: "SETTLED"), scheduleDraft = schedule,
        speech = ResearchVoice.Speech( ::renderReply, ::playReply, ::answered, ::settled)) { action ->
        handler.post(action)
    }
    private lateinit var receive: (String) -> Unit
    @Volatile private var mic: ((ShortArray) -> Unit)? = null
    private var outbound: String? = null
    @Volatile private var trigger = 0
    @Volatile private var stopped = false
    @Volatile private var onset = 0L
    private class Timing {
        @Volatile var lastSound = 0L
        @Volatile var handoff = 0L
        @Volatile var lastWord = 0L
        @Volatile var settledAt = 0L
        @Volatile var answerAt = 0L
        @Volatile var renderAt = 0L
        @Volatile var readyAt = 0L
        var playAt = 0L
        var text = ""
        var replyAt = 0L
    }
    private val turns = List(2) { Timing() }
    @Volatile private var paused = 0L
    @Volatile private var pauseHead = 0L
    @Volatile private var resumed = 0
    @Volatile private var cut = 0L
    @Volatile private var cutHead = 0L
    private val clock get() = SystemClock.elapsedRealtime()

    override fun connect(first: String, receive: (String) -> Unit, failed: (String) -> Unit) {
        check(first.contains(ResearchVoice.CONTEXT))
        this.receive = receive
    }
    override fun send(text: String) {
        val item = checkNotNull(EngineJson.read(text))
        check(item["type"] == "session.input_audio.append")
        outbound = item["audio"] as String
    }
    override fun startMic(samples: (ShortArray) -> Unit) { mic = samples }
    override fun stopMic() { mic = null }
    override fun play(samples: ShortArray) = error("Unverified audio")
    override fun flushPlayback() = audio.flushPlayback()
    override fun finish() = Unit
    override fun close() = Unit

    private fun pause(): (() -> Unit)? {
        val resume = audio.pauseForSpeech() ?: return null
        paused = clock
        pauseHead = audio.playedSamples
        return {
            resume()
            resumed++
        }
    }

    private fun interrupt() {
        audio.flushPlayback()
        if (cut == 0L) {
            cutHead = audio.playedSamples
            cut = clock
        }
    }

    private fun pump(socket: LocalSocket) {
        socket.soTimeout = 10000
        val reader = socket.inputStream.bufferedReader()
        val writer = socket.outputStream.bufferedWriter()
        fun emit(line: String) { writer.write(line); writer.newLine(); writer.flush() }
        emit(nonce)
        receive("""{"type":"session.started","session":{"model":"gpt-live-1.2"}}""")
        await(3000) { mic != null }
        emit("ready")
        while (!stopped) {
            val line = checkNotNull(reader.readLine())
            val turn = turns.getOrNull(trigger - 1)
            if (line.startsWith("{")) {
                if (turn != null) {
                    val receivedAt = clock
                    val packet = checkNotNull(EngineJson.read(line))
                    when (packet["type"]) {
                        "session.delegation.created" -> if (turn.handoff == 0L) turn.handoff = receivedAt
                        "session.input_transcript.delta" -> if ((packet["delta"] as String).any(Char::isLetterOrDigit))
                            turn.lastWord = receivedAt
                    }
                }
                receive(line)
                continue
            }
            val bytes = Base64.decode(line, Base64.NO_WRAP)
            check(bytes.size == 960)
            val samples = ShortArray(480)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
            if (turn != null && samples.any { it !in -400..400 }) {
                if (onset == 0L) onset = clock
                turn.lastSound = clock
            }
            outbound = null
            checkNotNull(mic).invoke(samples)
            emit(if (stopped) "end" else "$trigger ${checkNotNull(outbound)}")
        }
    }

    private fun await(timeout: Long, predicate: () -> Boolean) {
        val end = clock + timeout
        while (!predicate()) {
            failure.get()?.let { throw it }
            check(clock < end) { "Timed out waiting for audio" }
            SystemClock.sleep(5)
        }
    }

    private fun synthesize(text: String): ShortArray {
        val pcm = FixtureSpeech(host).render(text, pad = false, maxSeconds = 60)
        val input = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        check(rateHz == 24000)
        return ShortArray(input.limit() * 3 / 2) { i -> input[i * 2 / 3] }.also {
            check(it.any { sample -> sample !in -400..400 })
        }
    }

    private fun settled() {
        val t = turns[trigger - 1]
        check(t.settledAt == 0L)
        t.settledAt = clock
    }

    private fun answered() {
        val t = turns[trigger - 1]
        check(t.answerAt == 0L)
        t.answerAt = clock
    }

    private fun renderReply(text: String): ShortArray {
        val t = turns[trigger - 1]
        check(t.renderAt == 0L)
        t.renderAt = clock
        t.text = text
        return synthesize(text).also { t.readyAt = clock }
    }

    @Volatile private var expected = 0L
    private fun playReply(text: String, samples: ShortArray) {
        try {
            val t = turns[trigger - 1]
            check(Looper.myLooper() == Looper.getMainLooper())
            check(t.answerAt > 0 && t.readyAt > 0 && t.text == text && t.playAt == 0L)
            check(audio.playedSamples == expected && audio.pendingSamples == 0)
            t.playAt = clock
            audio.play(samples)
            played.add(text to samples.size)
        } catch (e: Exception) { failure.set(e) }
    }

    fun verify(result: MilestoneLoop.Result, report: Bundle): String {
        val server = LocalServerSocket("airhand-$nonce")
        val socket = AtomicReference<LocalSocket>()
        host.runOnMainSync { agent.start(voice) }
        val reader = thread(isDaemon = true, name = "Synthetic speech link") {
            try {
                val link = server.accept()
                socket.set(link)
                pump(link)
            } catch (e: Exception) { if (!stopped) failure.set(e) }
        }
        try {
            host.sendStatus(1, Bundle().apply { putString("duplex", "ready") })
            await(20000) { mic != null }
            host.runOnMainSync { voice.publish(result) }
            val words = mutableListOf(utterances.remove())
            val summary = synthesize(words.single())
            audio.play(summary)
            if (noise) {
                await(15000) { audio.playedSamples >= summary.size / 4 }
                trigger = -1
                // First inject 120 ms without any caption. The head must
                // continue to advance. Then check recovery from a longer burst.
                val before = audio.playedSamples
                SystemClock.sleep(400)
                check(paused == 0L && audio.playedSamples > before)
                trigger = -2
                await(4000) { resumed == 1 }
                check(cut == 0L && audio.pendingSamples > 0)
                paused = 0L
            }
            await(25000) { audio.playedSamples >= summary.size / 2 }
            trigger = 1
            await(10000) { cut != 0L }
            check(onset > 0 && cut >= onset && cutHead in 1L until summary.size.toLong())
            if (noise) host.sendStatus(1, Bundle().apply {
                putString("pausecheck", "pause_ms=${paused-onset} cut_ms=${cut-onset} " +
                    "drift_ms=${(cutHead-pauseHead)/24} resumes=$resumed")
            })
            check(paused in onset..cut && cutHead - pauseHead in 0..rateHz / 10)
            expected = cutHead
            repeat(2) { i ->
                await(25000) { played.isNotEmpty() || utterances.isNotEmpty() }
                check(utterances.isEmpty()) { "Expected settled PCM playback" }
                val (text, count) = played.remove()
                words += text
                await(3000) { audio.playedSamples > expected }
                turns[i].replyAt = clock
                expected += count
                await(30000) { audio.pendingSamples == 0 }
                check(audio.playedSamples == expected)
                if (i == 0) trigger = 2
            }
            check(utterances.isEmpty() && played.isEmpty())
            val timings = turns.mapIndexed { i, t ->
                check(t.lastSound >= onset && t.handoff >= t.lastSound && t.answerAt >= t.handoff &&
                    t.replyAt > t.answerAt && draftStarts[i] > 0)
                check(t.renderAt in t.handoff..t.readyAt && t.playAt in maxOf(t.answerAt, t.readyAt)..t.replyAt)
                check(t.lastWord > 0 && t.settledAt in maxOf(t.handoff, t.lastWord)..t.answerAt)
                if (early == null) check(draftStarts[i] >= t.settledAt)
                if (early == "handoff") check(draftStarts[i] >= t.handoff)
                check(t.renderAt >= t.answerAt)
                val prefix = if (i == 0) "" else "second_"
                "${prefix}handoff_ms=${t.handoff-t.lastSound} ${prefix}draft_lead_ms=${t.handoff-draftStarts[i]} " +
                    "${prefix}word_ms=${t.lastWord-t.lastSound} ${prefix}settle_ms=${t.settledAt-t.handoff} " +
                    "${prefix}answer_ms=${t.answerAt-t.handoff} ${prefix}tts_ms=${t.replyAt-t.answerAt} " +
                    "${prefix}render_ms=${t.readyAt-t.renderAt} ${prefix}ready_lead_ms=${t.answerAt-t.readyAt} " +
                    "${prefix}startup_ms=${t.replyAt-t.playAt} ${prefix}reply_after_speech_ms=${t.replyAt-t.lastSound}"
            }.joinToString(" ")
            check(resumed == if (noise) 1 else 0)
            report.putString("utterances", Base64.encodeToString(EngineJson.write(words).toByteArray(), Base64.NO_WRAP))
            return "pause_ms=${paused-onset} cut_ms=${cut-onset} tail_ms=${(summary.size-cutHead)/24} " +
                "pause_drift_ms=${(cutHead-pauseHead)/24} resumed=$resumed early=${early ?: "off"} $timings " +
                "played=${audio.playedSamples} answers=2"
        } finally {
            stopped = true
            reader.join(350)
            socket.get()?.close()
            server.close()
            host.runOnMainSync { agent.close() }
            audio.close()
        }
    }
}
