package dev.airhand.phone

import android.media.AudioFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognitionPart
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Lab only. What the on-device recogniser returns for audio the app feeds it: partials,
 *  finals, word timing parts, their reference point and latency. Synthetic speech only. */
internal class WordTimingProbe(private val host: PhoneProbe, private val report: Bundle) {
    private val main = Handler(Looper.getMainLooper())
    private val rate = 16_000

    private fun samples(bytes: ByteArray): ShortArray {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(b.remaining()).also { b.get(it) }
    }
    private fun rms(s: ShortArray, from: Int, n: Int): Double {
        var sum = 0.0; var k = 0
        for (i in from until minOf(s.size, from + n)) { sum += s[i].toDouble() * s[i]; k++ }
        return if (k == 0) 0.0 else Math.sqrt(sum / k)
    }
    /** Voiced span by 10 ms energy, threshold 400. */
    private fun trim(s: ShortArray): ShortArray {
        val f = rate / 100
        var a = 0; var b = s.size
        while (a < s.size && rms(s, a, f) < 400) a += f
        while (b > a && rms(s, maxOf(a, b - f), f) < 400) b -= f
        return s.copyOfRange(a, b)
    }
    private fun silence(ms: Int) = ShortArray(rate * ms / 1000)
    private fun word(text: String) = trim(samples(FixtureSpeech(host).render(text, pad = false)))

    private class Clip(val name: String, val pcm: ShortArray, val marks: JSONObject)

    private fun clips(): List<Clip> {
        val lead = silence(500)
        val calling = word("Calling")
        val mom = word("Mom")
        val callingMom = word("Calling Mom.")
        val extra = word("and it is six p.m. right now.")
        val stop = word("Stop.")
        fun join(vararg parts: ShortArray) = ShortArray(parts.sumOf { it.size }).also { out ->
            var p = 0; for (x in parts) { x.copyInto(out, p); p += x.size } }
        fun ms(n: Int) = n * 1000L / rate
        val out = mutableListOf<Clip>()
        out += Clip("plain", join(lead, callingMom, silence(1500)), JSONObject()
            .put("speech_start_ms", ms(lead.size)).put("speech_end_ms", ms(lead.size + callingMom.size)))
        out += Clip("pause", join(lead, calling, silence(700), mom, silence(1500)), JSONObject()
            .put("calling_start_ms", ms(lead.size)).put("calling_end_ms", ms(lead.size + calling.size))
            .put("mom_start_ms", ms(lead.size + calling.size + 700 * rate / 1000))
            .put("mom_end_ms", ms(lead.size + calling.size + 700 * rate / 1000 + mom.size)))
        out += Clip("extra", join(lead, callingMom, silence(150), extra, silence(1500)), JSONObject()
            .put("phrase_end_ms", ms(lead.size + callingMom.size))
            .put("extra_end_ms", ms(lead.size + callingMom.size + rate * 150 / 1000 + extra.size)))
        out += Clip("late_start", join(silence(2500), callingMom, silence(1500)), JSONObject()
            .put("speech_start_ms", 2500).put("speech_end_ms", 2500 + ms(callingMom.size)))
        out += Clip("stop", join(lead, stop, silence(1500)), JSONObject()
            .put("speech_start_ms", ms(lead.size)).put("speech_end_ms", ms(lead.size + stop.size)))
        return out
    }

    private inner class Session(val label: String, val clip: Clip, val segmented: Boolean, val timing: Boolean,
        val stopOn: String? = null, val onDevice: Boolean = true) : RecognitionListener {
        var stopSent = false
        val events = JSONArray()
        val done = CountDownLatch(1)
        var t0 = 0L
        var recognizer: SpeechRecognizer? = null
        val pipe = ParcelFileDescriptor.createPipe()
        var fedMs = 0L

        fun t() = SystemClock.elapsedRealtime() - t0
        fun start() {
            main.post {
                val r = if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(host.targetContext)
                    else SpeechRecognizer.createSpeechRecognizer(host.targetContext)
                recognizer = r
                r.setRecognitionListener(this)
                val intent = android.content.Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(RecognizerIntent.EXTRA_REQUEST_WORD_TIMING, timing)
                    .putExtra(RecognizerIntent.EXTRA_REQUEST_WORD_CONFIDENCE, timing)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, rate)
                if (segmented) intent.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                t0 = SystemClock.elapsedRealtime()
                r.startListening(intent)
            }
        }
        var speed = 1.0
        var backlogMs = 0
        fun feed(pace: Boolean) = Thread {
            runCatching {
                ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { out ->
                    val pcm = clip.pcm
                    val frame = rate / 50
                    val bytes = ByteArray(frame * 2)
                    var i = 0
                    val begin = SystemClock.elapsedRealtime()
                    var n = 0
                    while (i < pcm.size + rate * 3 && done.count > 0) {
                        for (k in 0 until frame) {
                            val v = if (i + k < pcm.size) pcm[i + k].toInt() else 0
                            bytes[2 * k] = v.toByte(); bytes[2 * k + 1] = (v shr 8).toByte()
                        }
                        out.write(bytes)
                        i += frame; n++
                        fedMs = i * 1000L / rate
                        if (pace) {
                            // A backlog goes in at [speed], then real time from the point it caught up.
                            val audioMs = n * 20L
                            val wall = if (speed > 1.0 && audioMs <= backlogMs * speed / (speed - 1))
                                (audioMs / speed).toLong() else audioMs - backlogMs.toLong()
                            val due = begin + maxOf(0L, if (speed > 1.0) wall else audioMs) - SystemClock.elapsedRealtime()
                            if (due > 0) Thread.sleep(due)
                        }
                    }
                }
            }.onFailure { synchronized(events) { events.put(JSONObject().put("k", "feed_error").put("e", it.javaClass.simpleName)) } }
        }.apply { start() }

        private fun add(kind: String, b: Bundle?) {
            val o = JSONObject().put("k", kind).put("t", t()).put("fed", fedMs)
            b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { o.put("text", it) }
            val parts = b?.getParcelableArrayList(SpeechRecognizer.RECOGNITION_PARTS, RecognitionPart::class.java)
            if (parts != null) o.put("parts", JSONArray(parts.map {
                JSONObject().put("raw", it.rawText).put("fmt", it.formattedText ?: "").put("ts", it.timestampMillis)
                    .put("conf", it.confidenceLevel) }))
            b?.keySet()?.let { o.put("keys", JSONArray(it.toList())) }
            synchronized(events) { events.put(o) }
        }
        override fun onReadyForSpeech(params: Bundle?) = add("ready", null)
        override fun onBeginningOfSpeech() = add("begin", null)
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = add("end_speech", null)
        override fun onError(error: Int) { add("error_$error", null); done.countDown() }
        override fun onResults(results: Bundle?) { add("final", results); done.countDown() }
        override fun onPartialResults(partialResults: Bundle?) {
            add("partial", partialResults)
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (stopOn != null && !stopSent && text.lowercase().contains(stopOn)) {
                stopSent = true
                add("stop_listening", null)
                recognizer?.stopListening()
            }
        }
        override fun onSegmentResults(segmentResults: Bundle) = add("segment", segmentResults)
        override fun onEndOfSegmentedSession() { add("end_session", null); done.countDown() }
        override fun onEvent(eventType: Int, params: Bundle?) = add("event_$eventType", params)
        fun close() {
            val c = CountDownLatch(1)
            main.post { runCatching { recognizer?.cancel(); recognizer?.destroy() }; c.countDown() }
            c.await(3, TimeUnit.SECONDS)
            runCatching { pipe[0].close() }
        }
        fun json() = JSONObject().put("label", label).put("clip", clip.name).put("segmented", segmented)
            .put("timing", timing).put("marks", clip.marks).put("events", events)
    }

    private fun run(clip: Clip, label: String, segmented: Boolean, timing: Boolean = true, pace: Boolean = true,
                    stopOn: String? = null, onDevice: Boolean = true): JSONObject {
        val s = Session(label, clip, segmented, timing, stopOn, onDevice)
        s.start(); Thread.sleep(150); s.feed(pace)
        s.done.await(15, TimeUnit.SECONDS)
        Thread.sleep(300)
        s.close()
        return s.json()
    }

    fun run() {
        val support = JSONObject()
        support.put("services", JSONArray(host.targetContext.packageManager.queryIntentServices(
            android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE), 0).map {
                it.serviceInfo.packageName + "/" + it.serviceInfo.name }))
        if (host.arguments2 == "second") return second(support)
        if (host.arguments2 == "burst") return burst(support)
        if (host.arguments2 == "replay") return replay(support)
        support.put("on_device", SpeechRecognizer.isOnDeviceRecognitionAvailable(host.targetContext))
        support.put("sdk", android.os.Build.VERSION.SDK_INT)
        val clips = clips().associateBy { it.name }
        val all = JSONArray()
        for (seg in listOf(false, true)) for (name in listOf("plain", "pause", "extra", "late_start"))
            all.put(run(clips.getValue(name), "single", seg))
        // Repeat the plain clip to see the spread.
        repeat(3) { all.put(run(clips.getValue("plain"), "repeat", false)) }
        // Two sessions at once: warning on one recogniser, "stop" on another.
        val a = Session("concurrent_a", clips.getValue("extra"), false, true)
        val b = Session("concurrent_b", clips.getValue("stop"), true, false)
        a.start(); b.start(); Thread.sleep(150); a.feed(true); b.feed(true)
        a.done.await(15, TimeUnit.SECONDS); b.done.await(15, TimeUnit.SECONDS)
        Thread.sleep(300); a.close(); b.close()
        all.put(a.json()); all.put(b.json())
        val out = JSONObject().put("support", support).put("runs", all).toString()
        report.putString("word_timing", android.util.Base64.encodeToString(out.toByteArray(),
            android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE))
    }

    private fun second(support: JSONObject) {
        val clips = clips().associateBy { it.name }
        val all = JSONArray()
        // Force a final as soon as a partial holds the phrase.
        for (name in listOf("plain", "extra", "pause")) all.put(run(clips.getValue(name), "stop_on_phrase", false, stopOn = "calling mom"))
        all.put(run(clips.getValue("extra"), "stop_on_phrase_seg", true, stopOn = "calling mom"))
        // Default (not on-device) service with fed audio.
        all.put(run(clips.getValue("extra"), "default_service", false, onDevice = false))
        // Staggered on-device pair: second starts after the first is ready.
        val a = Session("stagger_a", clips.getValue("extra"), false, true)
        a.start(); Thread.sleep(400); a.feed(true)
        val b = Session("stagger_b", clips.getValue("stop"), true, false)
        b.start(); Thread.sleep(150); b.feed(true)
        a.done.await(15, TimeUnit.SECONDS); b.done.await(15, TimeUnit.SECONDS)
        Thread.sleep(300); a.close(); b.close()
        all.put(a.json()); all.put(b.json())
        // On-device for the warning plus default service for the microphone at once.
        val c = Session("mixed_ondevice", clips.getValue("extra"), false, true)
        val d = Session("mixed_default", clips.getValue("stop"), true, false, onDevice = false)
        c.start(); d.start(); Thread.sleep(150); c.feed(true); d.feed(true)
        c.done.await(15, TimeUnit.SECONDS); d.done.await(15, TimeUnit.SECONDS)
        Thread.sleep(300); c.close(); d.close()
        all.put(c.json()); all.put(d.json())
        val out = JSONObject().put("support", support).put("runs", all).toString()
        report.putString("word_timing", android.util.Base64.encodeToString(out.toByteArray(),
            android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE))
    }

    /** A backlog of microphone audio fed as fast as the pipe takes it, then paced. */
    private fun burst(support: JSONObject) {
        val stop = word("Stop.")
        val all = JSONArray()
        for (lead in listOf(1000, 4000, 8000)) {
            val pcm = ShortArray(rate * lead / 1000 + stop.size + rate * 2)
            stop.copyInto(pcm, rate * lead / 1000)
            val clip = Clip("backlog_$lead", pcm, JSONObject().put("speech_start_ms", lead)
                .put("speech_end_ms", lead + stop.size * 1000L / rate))
            all.put(run(clip, "burst", true, timing = true, pace = false))
            all.put(run(clip, "burst_nonseg", false, timing = true, pace = false))
        }
        val out = JSONObject().put("support", support).put("runs", all).toString()
        report.putString("word_timing", android.util.Base64.encodeToString(out.toByteArray(),
            android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE))
    }

    /** A microphone backlog replayed faster than real time until it catches up. */
    private fun replay(support: JSONObject) {
        val stop = samples(FixtureSpeech(host).render("Stop, stop.", pad = false))
        val all = JSONArray()
        for (speed in listOf(1.0, 1.5, 2.0, 3.0)) for (backlog in listOf(1000, 2500)) repeat(2) {
            // "Stop" starts 300 ms before the backlog ends: spoken while the other session held the recogniser.
            val at = backlog - 300
            val pcm = ShortArray(rate * at / 1000 + stop.size + rate * 2)
            stop.copyInto(pcm, rate * at / 1000)
            val clip = Clip("replay", pcm, JSONObject().put("speed", speed).put("backlog_ms", backlog)
                .put("speech_start_ms", at).put("speech_end_ms", at + stop.size * 1000L / rate))
            val s = Session("replay", clip, true, true)
            s.speed = speed; s.backlogMs = backlog
            s.start(); Thread.sleep(150); s.feed(true)
            s.done.await(15, TimeUnit.SECONDS); Thread.sleep(200); s.close()
            all.put(s.json())
        }
        val out = JSONObject().put("support", support).put("runs", all).toString()
        report.putString("word_timing", android.util.Base64.encodeToString(out.toByteArray(),
            android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE))
    }
}
