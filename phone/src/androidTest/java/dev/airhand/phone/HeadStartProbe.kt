package dev.airhand.phone

import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import org.json.JSONObject
import org.webrtc.LabEncoders
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.zip.CRC32

/** Lab only, free: the phone's own recognizer follows a copy of the call's sound through a pipe. It never opens a microphone.
 * A session that ends for any reason is followed by the next one with a new pipe. */
internal class Follower(private val context: Context, private val name: String, private val bias: List<String>,
                        /** False: the pipe is filled but the recognizer is not told of it, as one that ignores it would behave. */
                        private val told: Boolean, private val segmented: Boolean, private val log: (JSONObject) -> Unit) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val pcm = StopPcm()
    private var pipe: Array<ParcelFileDescriptor>? = null
    private var recognizer: SpeechRecognizer? = null
    private var sessions = 0
    @Volatile private var closed = false
    private var dropped = 0
    private var written = 0L

    fun note(kind: String, more: JSONObject.() -> Unit = {}) =
        log(JSONObject().put("who", name).put("k", kind).put("t", SystemClock.elapsedRealtime()).put("session", sessions).apply(more))

    fun start() { main.post(::open) }

    private fun open() {
        if (closed) return
        val made = ParcelFileDescriptor.createPipe()
        Os.fcntlInt(made[1].fileDescriptor, OsConstants.F_SETFL, OsConstants.O_NONBLOCK)
        sessions++
        val mine = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        recognizer = mine
        mine.setRecognitionListener(Ear(mine))
        val intent = if (told) AndroidEars.suppliedRequest(AndroidEars.request(), made[0]) else AndroidEars.request()
        if (!segmented) intent.removeExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION)
        if (bias.isNotEmpty()) intent.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(bias))
        mine.startListening(intent)
        synchronized(this) { pipe = made; written = 0 }
        note("start")
    }

    /** On the capture thread. Never waits: a full pipe drops the frame and says so. */
    fun audio(samples: ShortArray) = synchronized(this) {
        val bytes = pcm.convert(samples)
        val out = pipe ?: return@synchronized
        try { written += Os.write(out[1].fileDescriptor, bytes, 0, bytes.size) } catch (e: ErrnoException) {
            if (dropped++ % 50 == 0) note("full") { put("errno", OsConstants.errnoName(e.errno)).put("dropped", dropped).put("written", written) }
        }
    }

    /** Bytes the recognizer has not taken yet. */
    fun waiting(): Int = synchronized(this) {
        val fd = pipe?.get(0) ?: return@synchronized -1
        runCatching { ParcelFileDescriptor.AutoCloseInputStream(fd.dup()).use { it.available() } }.getOrDefault(-1)
    }

    private fun release() {
        synchronized(this) { pipe?.forEach { runCatching { it.close() } }; pipe = null }
        runCatching { recognizer?.cancel(); recognizer?.destroy() }
        recognizer = null
    }

    override fun close() {
        closed = true
        val done = CountDownLatch(1)
        main.post { release(); done.countDown() }
        done.await()
    }

    private inner class Ear(private val source: SpeechRecognizer) : RecognitionListener {
        private fun add(kind: String, data: Bundle?) = note(kind) {
            data?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { put("text", it) }
        }
        private fun again(delay: Long) { if (recognizer === source) { release(); main.postDelayed(::open, delay) } }
        override fun onReadyForSpeech(params: Bundle?) = add("ready", null)
        override fun onBeginningOfSpeech() = add("begin", null)
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = add("end", null)
        override fun onPartialResults(partialResults: Bundle?) = add("partial", partialResults)
        override fun onSegmentResults(segmentResults: Bundle) = add("segment", segmentResults)
        override fun onResults(results: Bundle?) { add("final", results); again(0) }
        override fun onEndOfSegmentedSession() { add("over", null); again(0) }
        override fun onError(error: Int) { add("error_$error", null); again(350) }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}

internal class HeadStartProbe(private val host: PhoneProbe, private val report: Bundle, private val options: Bundle) {
    private val rate = VoiceSound.RATE
    private val frame = rate / 50
    private val dir = File(host.targetContext.filesDir, "head-start")
    private val audio = host.targetContext.getSystemService(AudioManager::class.java)!!
    private fun pcm(name: String) = File(dir, "$name.pcm").readBytes().let { b ->
        ShortArray(b.size / 2).also { ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) } }
    private fun yes(name: String) = options.getString(name) == "yes"
    private val out = File(dir, checkNotNull(options.getString("out")) + ".jsonl").also { it.delete() }
    private val log: (JSONObject) -> Unit = { synchronized(out) { out.appendText(it.toString() + "\n") } }
    private fun follower(name: String) = Follower(host.targetContext, name, options.getString("bias").orEmpty().split("_").filter { it.isNotEmpty() },
        !yes("ignore"), options.getString("segmented") != "no", log)

    private fun recordings() = audio.activeRecordingConfigurations.let { all ->
        JSONObject().put("n", all.size).put("sources", all.joinToString(",") { "${it.clientAudioSource}${if (it.isClientSilenced) "-silenced" else ""}" }) }

    /** The stream in real time, 20 ms at a time as the microphone gives it, into the copy. */
    fun follow() {
        val sound = pcm(checkNotNull(options.getString("stream")))
        val ear = follower("main")
        ear.start()
        Thread.sleep(1_000)
        val second = if (yes("second")) follower("second") else null
        val mic = if (yes("mic")) AndroidVoiceAudio({ log(JSONObject().put("k", "mic_failed")) }) else null
        mic?.startMic { }
        val began = SystemClock.elapsedRealtime()
        log(JSONObject().put("k", "feed").put("t", began).put("samples", sound.size))
        var n = 0
        while ((n + 1) * frame <= sound.size) {
            val due = began + (n + 1) * 20L - SystemClock.elapsedRealtime()
            if (due > 0) Thread.sleep(due)
            val piece = sound.copyOfRange(n * frame, (n + 1) * frame)
            ear.audio(piece)
            if (second != null && n == 750) second.start()
            if (n in 750..1500) second?.audio(piece)
            if (n == 1500) second?.close()
            if (n % 250 == 0) ear.note("look") { put("waiting", ear.waiting()).put("recordings", recordings()) }
            n++
        }
        Thread.sleep(3_000)
        ear.close()
        mic?.close()
        report.putString("head_start", "done")
    }

    /** A call to a far end in the same process, with the real capture as its clock and the stream as its sound. With and without the copy. */
    fun call() {
        val sound = pcm(checkNotNull(options.getString("stream")))
        val seconds = options.getString("seconds")?.toInt() ?: 90
        val ear = if (yes("copy")) follower("main") else null
        val end = LoopEnd(host, rate, {}) {}
        val failures = CopyOnWriteArrayList<String>()
        val call = LiveCall(host.targetContext, rate, {}, {}, { failures += it }, LabEncoders())
        val mic = AndroidVoiceAudio({ failures += "mic" })
        val took = LongArray(seconds * 50)
        val gaps = LongArray(seconds * 50)
        val crc = CRC32()
        val done = CountDownLatch(1)
        var n = 0
        var last = 0L
        try {
            call.open(end::answer)
            check(end.ready(10_000)) { "no channel" }
            ear?.start()
            Thread.sleep(1_000)
            log(JSONObject().put("k", "feed").put("t", SystemClock.elapsedRealtime()))
            mic.startMic { heard ->
                if (n < took.size) {
                    val now = System.nanoTime()
                    gaps[n] = if (last == 0L) 0 else now - last
                    last = now
                    val samples = ShortArray(heard.size) { sound[(n * frame + it) % sound.size] }
                    val at = System.nanoTime()
                    ear?.audio(samples)
                    took[n] = System.nanoTime() - at
                    // What goes to the call, after the copy was made.
                    for (s in samples) { crc.update(s.toInt() and 0xff); crc.update(s.toInt() shr 8 and 0xff) }
                    call.microphone(samples)
                    if (++n == took.size) done.countDown()
                }
            }
            done.await()
            val memory = Debug.MemoryInfo().also(Debug::getMemoryInfo)
            fun spread(all: LongArray) = all.sorted().let { "median=${it[it.size / 2] / 1000} p99=${it[it.size * 99 / 100] / 1000} max=${it.last() / 1000}" }
            val row = JSONObject().put("k", "call").put("copy", ear != null).put("frames", n).put("crc", crc.value.toString(16))
                .put("filled", call.filled).put("copy_us", spread(took)).put("gap_us", spread(gaps)).put("app_pss_mb", memory.totalPss / 1024)
                .put("failures", failures.joinToString()).put("recordings", recordings())
            log(row)
            report.putString("head_start", row.toString())
        } finally {
            ear?.close()
            mic.close()
            call.close()
            Thread.sleep(300)
            end.close()
        }
    }
}
