package dev.airhand.phone

import android.os.Bundle
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Lab only, free: the real warning flow on the real recogniser with made sounds in the microphone and a fake action. Each case
 * is a warning (clipNNN.pcm), what the microphone hears from its first sample on (micNNN.pcm) and a line in cases.json, made by
 * tools/stop_ear/lab_sounds.py and copied to files/stop-bench. [both]: with the second listener ([SmallStopListener]).
 */
internal class StopBench(private val host: PhoneProbe, private val report: Bundle, private val both: Boolean) {
    private val rate = 24_000
    private val dir = File(host.targetContext.filesDir, "stop-bench")
    private fun pcm(name: String) = File(dir, name).readBytes().let { b -> ShortArray(b.size / 2).also { ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) } }

    fun run(from: Int, to: Int) {
        val cases = JSONArray(File(dir, "cases.json").readText())
        val loading = SystemClock.elapsedRealtime()
        val model = if (both) StopModel(host.targetContext) else null
        report.putString("stop_model_ms", (SystemClock.elapsedRealtime() - loading).toString())
        val out = File(dir, if (both) "both.jsonl" else "present.jsonl")
        for (i in from until minOf(to, cases.length())) out.appendText(one(cases.getJSONObject(i), model).toString() + "\n")
        model?.close()
        report.putString("stop_bench", "done")
    }

    /** What the second listener costs, alone on the device: loading, one look at 320 ms for both streams, and memory (PSS). */
    fun cost() {
        fun memory(): Int { Runtime.getRuntime().gc(); Thread.sleep(300); return android.os.Debug.MemoryInfo().also { android.os.Debug.getMemoryInfo(it) }.totalPss / 1024 }
        val out = JSONObject().put("mb_before", memory())
        var at = System.nanoTime()
        val model = StopModel(host.targetContext)
        out.put("load_ms", (System.nanoTime() - at) / 1_000_000).put("mb_loaded", memory())
        val took = ArrayList<Long>()
        val cpu = ArrayList<Long>()
        for (warning in 0 until 5) {
            val ears = listOf(0, StopEar.STEP / 2 * SoundBands.HOP).map { StopEar(checkNotNull(model.stream()), { false }, ahead = it) }
            val sound = StopPcm().convert(pcm("mic%03d.pcm".format(warning)))
            val look = StopEar.STEP * SoundBands.HOP
            var from = 0
            while ((from + look) * 2 <= sound.size) {
                val part = FloatArray(look) { i -> val k = 2 * (from + i); ((sound[k].toInt() and 0xff) or (sound[k + 1].toInt() shl 8)) / 32768f }
                at = System.nanoTime()
                val cpuAt = android.os.Debug.threadCpuTimeNanos()
                ears.forEach { it.hear(part) }
                took += (System.nanoTime() - at) / 1_000
                cpu += (android.os.Debug.threadCpuTimeNanos() - cpuAt) / 1_000
                from += look
            }
            if (warning == 4) out.put("mb_listening", memory())
            ears.forEach { it.close() }
        }
        out.put("mb_between_warnings", memory())
        model.close()
        out.put("mb_closed", memory())
        for ((name, all) in listOf("wall" to took.sorted(), "cpu" to cpu.sorted()))
            out.put("both_streams_us_$name", JSONArray(listOf(all.size, all[all.size / 2], all[all.size * 9 / 10], all.last())))
        report.putString("stop_cost", out.toString())
    }

    private fun one(case: JSONObject, model: StopModel?): JSONObject {
        val ctx = host.targetContext
        val id = "%03d".format(case.getInt("id"))
        val clip = pcm("clip$id.pcm")
        val sound = pcm("mic$id.pcm")
        val window = ReadbackWindow()
        val audio = AndroidVoiceAudio({}, muted = { false }, readback = window)
        val began = java.util.concurrent.atomic.AtomicLong(-1)
        val over = java.util.concurrent.atomic.AtomicBoolean(false)
        val lines = JSONArray()
        fun t(line: String) = synchronized(lines) { lines.put("${if (began.get() < 0) -1 else SystemClock.elapsedRealtime() - began.get()} $line") }
        val texts = LinkedHashSet<String>()
        window.listen = { ticket ->
            ticket.timing = { t(it) }
            AndroidStopListener(ctx, window, ticket, hears = { synchronized(texts) { texts += it }; window.hearsStop(it) })
        }
        if (model != null) window.listenToo = { ticket ->
            ticket.timing = { t(it) }
            SmallStopListener(window, ticket, SystemClock::elapsedRealtime) { SmallStopListener.ears(model, ticket, window) }
        }
        window.flush = { audio.flushPlayback() }
        val warning = ModelWarning(window, audio, rate, SystemClock::elapsedRealtime, Thread::sleep, { e -> AndroidPhraseListener(ctx, e) {} }, timing = { t(it) })
        val start = SystemClock.elapsedRealtime()
        val mic = Thread {
            var n = 0L
            val noise = java.util.Random(3)
            while (!over.get()) {
                val at = began.get()
                val first = if (at < 0) -1 else ((SystemClock.elapsedRealtime() - at) / 20 * 20 * rate / 1000).toInt()
                position = if (first < 0) -1 else if (position < 0) first else position + FRAME
                window.microphone(ShortArray(FRAME) { if (position >= 0 && position + it < sound.size) sound[position + it] else (noise.nextInt(31) - 15).toShort() }, rate)
                n++
                val due = start + n * 20 - SystemClock.elapsedRealtime()
                if (due > 0) Thread.sleep(due)
            }
        }
        position = -1
        mic.isDaemon = true
        mic.start()
        var sent = -1L
        val gate = SpokenFinal(window, SystemClock::elapsedRealtime, Thread::sleep, { true }, audible = { words, ticket, valid ->
            warning.speak(words, ticket, valid) {
                Thread {
                    Thread.sleep(250)
                    began.set(SystemClock.elapsedRealtime())
                    window.caption(words)
                    var i = 0
                    while (!over.get()) {
                        audio.play(if (i < clip.size) clip.copyOfRange(i, minOf(clip.size, i + rate / 10)) else ShortArray(rate / 10))
                        i += rate / 10
                        Thread.sleep(maxOf(0, began.get() + i * 1000L / rate - 60 - SystemClock.elapsedRealtime()))
                    }
                }.apply { isDaemon = true; start() }
                true
            }
        }, modelVoice = { true }, timing = { t(it) }, localFallback = false)
        val words = case.getString("warning")
        gate.run(words, { true }, if (words.startsWith("Sending")) AgentGate.Kind.SEND else AgentGate.Kind.CALL) { _ ->
            sent = SystemClock.elapsedRealtime() - began.get()
            Done.Changed(ScreenView("example.dialer", "Dialer", emptyList()))
        }
        over.set(true)
        mic.join(500)
        Thread.sleep(350)
        audio.close()
        return JSONObject().put("id", case.getInt("id")).put("sent", sent).put("texts", JSONArray(synchronized(texts) { texts.toList() })).put("lines", lines)
    }
    @Volatile private var position = -1

    private companion object { const val FRAME = 480 }
}
