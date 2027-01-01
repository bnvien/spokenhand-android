package dev.airhand.phone

import android.os.Bundle
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Lab only. The real warning flow on the real recogniser and AudioTrack, with a scripted
 *  model, a synthetic microphone and a fake dispatch. Never calls or sends anything. */
internal class ModelWarningProbe(private val host: PhoneProbe, private val report: Bundle,
                                 /** Measurements: early close of the lead-in's segment, and the Stop replay speed. */
                                 private val earlyClose: Boolean = true,
                                 private val replaySpeed: Double = AndroidStopListener.REPLAY_SPEED,
                                 /** What the owner says on the microphone in Stop scenarios. */
                                 private val stopWords: String = "Stop, stop.",
                                 /** Peak of the synthetic microphone's background noise; 0 is digital silence. */
                                 private val micNoise: Int = 0) {
    private val rate = 24_000
    private val log = mutableListOf<String>()
    private fun mark(line: String) = synchronized(log) { log += (SystemClock.elapsedRealtime() % 1_000_000).toString() + " " + line }

    private fun render(text: String): ShortArray {
        val b = ByteBuffer.wrap(FixtureSpeech(host).render(text, pad = false)).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val s16 = ShortArray(b.remaining()).also { b.get(it) }
        // Trim to the voice, then 16 kHz -> 24 kHz.
        val f = 160
        fun rms(at: Int): Double { var sum = 0.0; for (i in at until minOf(s16.size, at + f)) sum += s16[i].toDouble() * s16[i]; return Math.sqrt(sum / f) }
        var a = 0; var z = s16.size
        while (a < s16.size && rms(a) < 400) a += f
        while (z > a && rms(maxOf(a, z - f)) < 400) z -= f
        val v = s16.copyOfRange(a, z)
        return ShortArray(v.size * 3 / 2) { i ->
            val pos = i * 2.0 / 3; val lo = pos.toInt().coerceAtMost(v.size - 1); val hi = minOf(v.size - 1, lo + 1)
            (v[lo] + (pos - lo) * (v[hi] - v[lo])).toInt().toShort()
        }
    }
    private fun silence(ms: Int) = ShortArray(rate * ms / 1000)
    /** The near-silence Live streams while it says nothing: low noise, never past ±200. */
    private val noise = java.util.Random(7)
    private fun hush(ms: Int) = ShortArray(rate * ms / 1000) { (noise.nextInt(121) - 60).toShort() }
    private fun join(vararg p: ShortArray) = ShortArray(p.sumOf { it.size }).also { o -> var k = 0; for (x in p) { x.copyInto(o, k); k += x.size } }

    /** [liveTailMs]: stream like Live on a phone, in real time, then near-silence until the gate ends.
     *  [fallback]: an unverified warning is spoken once by the real local speech path. */
    private class Scenario(val name: String, val clip: ShortArray, val phraseEnd: Int?, val flushAfterMs: Long? = null,
                           val micStopAtMs: Long? = null, val expectDispatch: Boolean, val liveTailMs: Int = 0,
                           val fallback: Boolean = false, val words: String = "Calling Mom.",
                           /** The provider's transcript as it arrived: ms after the clip's first packet, text. */
                           val captions: List<Pair<Long, String>> = emptyList(), val packetMs: Long = 100,
                           /** Whether Bluetooth earbuds are there at the start, and when that changes, after the clip's first packet. */
                           val earbuds: Boolean? = null, val earbudsChangeMs: Long? = null, val mediaVolume: Int = 5)

    /** Earbuds that come or go in the middle of the warning, and earbuds whose volume is off. */
    fun earbuds() {
        val clip = join(hush(300), render("Calling Mom."))
        val sound = host.targetContext.getSystemService(android.media.AudioManager::class.java)!!
        val music = android.media.AudioManager.STREAM_MUSIC
        val old = sound.getStreamVolume(music)
        val out = JSONArray()
        try {
            for (s in listOf(
                Scenario("earbuds", clip, clip.size, expectDispatch = true, liveTailMs = 15_000, earbuds = true),
                Scenario("earbuds_come", clip, clip.size, expectDispatch = false, liveTailMs = 15_000, earbuds = false, earbudsChangeMs = 600),
                Scenario("earbuds_go", clip, clip.size, expectDispatch = false, liveTailMs = 15_000, earbuds = true, earbudsChangeMs = 600),
                Scenario("earbuds_volume_off", clip, null, expectDispatch = false, liveTailMs = 15_000, earbuds = true, mediaVolume = 0),
                Scenario("loudspeaker_media_off", clip, clip.size, expectDispatch = true, liveTailMs = 15_000, earbuds = false, mediaVolume = 0))) {
                sound.setStreamVolume(music, s.mediaVolume, 0)
                Thread.sleep(500)
                val run = scenario(s)
                val lines = run.getJSONArray("lines")
                out.put(s.name + ": dispatched=" + run.getBoolean("dispatched") + " expected=" + s.expectDispatch + " phrase_heard=" + (run.opt("truth_played_at")) +
                    " after_phrase_ms=" + run.opt("dispatch_after_truth_ms") + " " + (0 until lines.length()).map { lines.getString(it) }.filter { "refused" in it })
            }
        } finally { sound.setStreamVolume(music, maxOf(old, 5), 0); VoiceVolume.testEarbuds = null }
        report.putString("rows", (0 until out.length()).joinToString("\n") { out.getString(it) })
    }

    /** GPT Live's own recorded warnings for invented names (copy their clips.json and sound files to files/warning-match),
     *  with the captions Live sent, through the real flow. [picks]: clip index, then ":wrong" to send another name's caption,
     *  or ":stop=MS" for the owner's "Stop, stop." on the microphone MS after the clip's first packet. */
    fun recorded(picks: List<String>) {
        val dir = java.io.File(host.targetContext.filesDir, "warning-match")
        val clips = JSONArray(java.io.File(dir, "clips.json").readText())
        val out = JSONArray()
        for (pick in picks) {
            val index = pick.substringBefore(':').toInt()
            val wrong = pick.endsWith(":wrong")
            val stopAt = pick.substringAfter(":stop=", "").toLongOrNull()
            val clip = clips.getJSONObject(index)
            val bytes = java.io.File(dir, clip.getString("file")).readBytes()
            val pcm = ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
            val tr = clip.getJSONArray("transcript")
            val firstPacket = clip.getJSONArray("packets").getJSONArray(0).getLong(0)
            val other = clips.getJSONObject((index + 1) % clips.length()).getString("text")
            val captions = (0 until tr.length()).map { tr.getJSONArray(it) }.map { (it.getLong(0) - firstPacket) to it.getString(1) }
                .let { if (wrong) listOf(0L to other) else it }
            out.put(scenario(Scenario("recorded_" + pick, pcm, null, micStopAtMs = stopAt, expectDispatch = !wrong && stopAt == null,
                liveTailMs = 6_000, words = clip.getString("text"), captions = captions)))
        }
        report.putString("model_warning", android.util.Base64.encodeToString(JSONObject().put("runs", out)
            .put("log", JSONArray(synchronized(log) { log.toList() })).toString().toByteArray(),
            android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE))
    }

    fun run() {
        val ctx = host.targetContext
        ctx.getSharedPreferences("warning_capability", 0).edit().clear().commit()
        val capWindow = ReadbackWindow()
        WarningCapability.check(ctx, capWindow) { mark(it) }
        val capDeadline = SystemClock.elapsedRealtime() + 20_000
        while (WarningCapability.state == WarningCapability.State.UNKNOWN && SystemClock.elapsedRealtime() < capDeadline &&
            synchronized(log) { log.none { "state=unknown" in it } }) Thread.sleep(100)
        report.putString("capability", WarningCapability.state.name)

        val callingMom = render("Calling Mom.")
        val calling = render("Calling")
        val mom = render("Mom.")
        val callingMomComma = render("Calling Mom,")
        val extra = render("and it is six p.m. right now.")
        val dad = render("Calling Dad.")
        val stopWord = render("Stop.")
        val ownerStop = render("Stop, stop.")
        val lead = silence(300)
        val scenarios = listOf(
            Scenario("plain", join(lead, callingMom, silence(200)), lead.size + callingMom.size, expectDispatch = true),
            Scenario("pause", join(lead, calling, silence(700), mom, silence(200)), lead.size + calling.size + rate * 7 / 10 + mom.size, expectDispatch = true),
            Scenario("extra", join(lead, callingMomComma, silence(120), extra, silence(200)), lead.size + callingMomComma.size, expectDispatch = true),
            Scenario("model_says_stop", join(lead, stopWord, silence(300), callingMom, silence(200)),
                lead.size + stopWord.size + rate * 3 / 10 + callingMom.size, expectDispatch = true),
            Scenario("wrong", join(lead, dad, silence(200)), null, expectDispatch = false),
            Scenario("clipped", join(lead, callingMom, silence(200)), null, flushAfterMs = 500, expectDispatch = false),
            Scenario("stop_before_phrase", join(lead, callingMom, silence(200)), lead.size + callingMom.size, micStopAtMs = 100, expectDispatch = false),
            Scenario("stop_in_countdown", join(lead, callingMom, silence(200)), lead.size + callingMom.size, micStopAtMs = 1_700, expectDispatch = false),
            // Live's near-silence before and after the reply, never stopping while the gate waits.
            Scenario("live_plain", join(hush(1_000), callingMom), rate + callingMom.size, expectDispatch = true, liveTailMs = 15_000),
            Scenario("live_wrong", join(hush(1_000), dad), null, expectDispatch = false, liveTailMs = 15_000),
            Scenario("live_wrong_fallback", join(hush(1_000), dad), null, expectDispatch = true, liveTailMs = 15_000, fallback = true),
        )
        val out = JSONArray()
        for (s in scenarios) out.put(scenario(s))
        report.putString("model_warning", android.util.Base64.encodeToString(JSONObject().put("capability",
            WarningCapability.state.name).put("runs", out).put("log", JSONArray(synchronized(log) { log.toList() })).toString()
            .toByteArray(), android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE))
    }

    private fun scenario(s: Scenario): JSONObject {
        val ctx = host.targetContext
        val window = ReadbackWindow()
        VoiceVolume.testEarbuds = s.earbuds
        val audio = AndroidVoiceAudio({ mark("audio_failed") }, muted = { false }, readback = window, volume = s.earbuds?.let { VoiceVolume(ctx) })
        window.listen = { t -> AndroidStopListener(ctx, window, t, replaySpeed) }
        window.flush = { audio.flushPlayback() }
        val gateDone = java.util.concurrent.atomic.AtomicBoolean(false)
        var localAt = -1L
        val lines = mutableListOf<String>()
        fun t(line: String) { synchronized(lines) { lines += line }; mark(s.name + " " + line) }
        val warning = ModelWarning(window, audio, rate, SystemClock::elapsedRealtime, Thread::sleep,
            { e -> AndroidPhraseListener(ctx, e) { t(it) } }, timing = { t(it) }, record = { t("words " + it) }, earlyClose = earlyClose)
        val clipStartRef = java.util.concurrent.atomic.AtomicLong(-1)
        val clipStartAtRef = java.util.concurrent.atomic.AtomicLong(-1)
        val stopMicRef = java.util.concurrent.atomic.AtomicBoolean(false)
        val micStart = SystemClock.elapsedRealtime()
        // Synthetic microphone: 20 ms frames, silence except the owner's "Stop".
        val mic = Thread {
            var n = 0L
            while (!stopMicRef.get()) {
                val clipStartAt = clipStartAtRef.get()
                val at = n * 20
                val frame = if (micNoise > 0) ShortArray(rate / 50) { (micRandom.nextInt(2 * micNoise + 1) - micNoise).toShort() }
                    else ShortArray(rate / 50)
                val stopAt = s.micStopAtMs
                if (stopAt != null && clipStartAt >= 0) {
                    val rel = SystemClock.elapsedRealtime() - clipStartAt - stopAt
                    if (rel >= 0) {
                        val from = (rel * rate / 1000).toInt()
                        for (i in frame.indices) if (from + i < ownerStopPcm.size) frame[i] = (frame[i] + ownerStopPcm[from + i]).coerceIn(-32768, 32767).toShort()
                    }
                }
                window.microphone(frame, rate)
                n++
                val due = micStart + (n * 20) - SystemClock.elapsedRealtime()
                if (due > 0) Thread.sleep(due)
            }
        }.apply { isDaemon = true; start() }
        val phraseEndRef = java.util.concurrent.atomic.AtomicLong(-1)
        val liveTruth = java.util.concurrent.atomic.AtomicLong(-1)
        val headRate = java.util.concurrent.atomic.AtomicLong(-1)
        val gate = SpokenFinal(window, SystemClock::elapsedRealtime, Thread::sleep, { true },
            audible = { words, ticket, valid ->
                if (!ticket.modelVoice) {
                    // The real 1.6.0 local speech path, after an unverified model-voice warning.
                    localAt = SystemClock.elapsedRealtime()
                    AndroidReadback(ctx.applicationContext as PhoneApp, false, java.util.concurrent.atomic.AtomicReference(null))
                        .play(words, ticket, valid)
                } else warning.speak(words, ticket, valid) {
                    // Watch the true phrase end play, at the moment it plays.
                    val target = s.phraseEnd
                    if (target != null) Thread {
                        val deadline = SystemClock.elapsedRealtime() + 15_000
                        while (SystemClock.elapsedRealtime() < deadline && liveTruth.get() < 0) {
                            val start = clipStartRef.get()
                            if (start >= 0) audio.playedAt(start + target)?.let { liveTruth.set(it) }
                            Thread.sleep(2)
                        }
                    }.apply { isDaemon = true; start() }
                    // How fast this device's playback consumes frames: played samples per wall second.
                    Thread {
                        Thread.sleep(400)
                        val p0 = audio.playedSamples; val t0 = SystemClock.elapsedRealtime()
                        Thread.sleep(1000)
                        headRate.set((audio.playedSamples - p0) * 1000 / maxOf(1, SystemClock.elapsedRealtime() - t0))
                    }.apply { isDaemon = true; start() }
                    // The scripted model: 250 ms of network delay, then bursts ahead of playback.
                    Thread {
                        Thread.sleep(250)
                        clipStartRef.set(audio.acceptedSamples)
                        clipStartAtRef.set(SystemClock.elapsedRealtime())
                        val clipStartAt = clipStartAtRef.get()
                        s.earbudsChangeMs?.let { ms -> Thread {
                            Thread.sleep(ms)
                            VoiceVolume.testEarbuds = s.earbuds != true
                            audio.follow()
                        }.apply { isDaemon = true; start() } }
                        for ((at, text) in s.captions) Thread {
                            Thread.sleep(maxOf(0L, clipStartAt + at - SystemClock.elapsedRealtime()))
                            window.caption(text)
                        }.apply { isDaemon = true; start() }
                        var i = 0
                        while (i < s.clip.size) {
                            audio.play(s.clip.copyOfRange(i, minOf(s.clip.size, i + rate / 10)))
                            i += rate / 10
                            Thread.sleep(if (s.liveTailMs > 0) 100 else 50)
                            val flush = s.flushAfterMs
                            if (flush != null && SystemClock.elapsedRealtime() - clipStartAt >= flush) { audio.flushPlayback(); break }
                        }
                        val tailEnd = SystemClock.elapsedRealtime() + s.liveTailMs
                        while (s.liveTailMs > 0 && !gateDone.get() && SystemClock.elapsedRealtime() < tailEnd) {
                            audio.play(hush(100))
                            Thread.sleep(100)
                        }
                    }.apply { isDaemon = true; start() }
                    true
                }.also { phraseEndRef.set(ticket.phraseEnd ?: -1) }
            }, modelVoice = { true }, timing = { t(it) }, localFallback = s.fallback)
        var dispatchedAt = -1L
        val started = SystemClock.elapsedRealtime()
        val result = try {
            gate.run(s.words, { true }, if (s.words.startsWith("Sending")) AgentGate.Kind.SEND else AgentGate.Kind.CALL) { _ ->
                dispatchedAt = SystemClock.elapsedRealtime()
                Done.Changed(ScreenView("example.dialer", "Dialer", emptyList()))
            }
        } finally {
            gateDone.set(true)
            stopMicRef.set(true)
            mic.join(500)
        }
        // Ground truth: when the clip's phrase end actually played.
        val clipStart = clipStartRef.get()
        val truth = s.phraseEnd?.let { if (clipStart >= 0) audio.playedAt(clipStart + it) else null }
        // When the model's last voiced sample of the clip played: the end of the whole warning.
        val lastVoiced = s.clip.indexOfLast { it > PhraseSession.AUDIBLE || it < -PhraseSession.AUDIBLE }
        val voiceEnd = if (clipStart >= 0 && lastVoiced >= 0) audio.playedAt(clipStart + lastVoiced) else null
        Thread.sleep(300)
        audio.close()
        val phraseLine = synchronized(lines) { lines.firstOrNull { it.startsWith("countdown_start") } }
        return JSONObject().put("name", s.name).put("expect_dispatch", s.expectDispatch)
            .put("truth_offset_ms", s.phraseEnd?.let { it * 1000L / rate } ?: JSONObject.NULL)
            .put("dispatch_after_phrase_end_ms", if (dispatchedAt >= 0 && phraseEndRef.get() > 0) dispatchedAt - phraseEndRef.get() else JSONObject.NULL)
            .put("phrase_end_minus_live_truth_ms", if (phraseEndRef.get() > 0 && liveTruth.get() > 0) phraseEndRef.get() - liveTruth.get() else JSONObject.NULL)
            .put("head_rate_per_s", headRate.get())
            .put("dispatched", dispatchedAt >= 0).put("result", result.javaClass.simpleName)
            .put("dispatch_after_truth_ms", if (dispatchedAt >= 0 && truth != null && truth > 0) dispatchedAt - truth else JSONObject.NULL)
            .put("dispatch_after_start_ms", if (dispatchedAt >= 0) dispatchedAt - started else JSONObject.NULL)
            .put("local_after_start_ms", if (localAt >= 0) localAt - started else JSONObject.NULL)
            .put("ended_after_start_ms", SystemClock.elapsedRealtime() - started)
            .put("truth_played_at", truth ?: JSONObject.NULL)
            .put("phrase_end_at", phraseEndRef.get())
            .put("voice_end_at", voiceEnd ?: JSONObject.NULL)
            .put("dispatched_at", dispatchedAt)
            .put("dispatch_after_voice_end_ms", if (dispatchedAt >= 0 && voiceEnd != null && voiceEnd > 0) dispatchedAt - voiceEnd else JSONObject.NULL)
            .put("phrase_end_before_voice_end_ms", if (phraseEndRef.get() > 0 && voiceEnd != null && voiceEnd > 0) voiceEnd - phraseEndRef.get() else JSONObject.NULL)
            .put("countdown", phraseLine ?: JSONObject.NULL)
            .put("lines", JSONArray(synchronized(lines) { lines.toList() }))
    }

    private val ownerStopPcm by lazy { render(stopWords) }
    private val micRandom = java.util.Random(11)
}