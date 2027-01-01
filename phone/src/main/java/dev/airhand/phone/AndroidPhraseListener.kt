package dev.airhand.phone

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognitionPart
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The model's outgoing audio, fed to Android's on-device recogniser with word timing
 * (RecognizerIntent.EXTRA_REQUEST_WORD_TIMING and SpeechRecognizer.RECOGNITION_PARTS, API 34).
 * One nonblocking pipe per warning. A feeder thread paces network bursts to at most
 * [SPEED] times real time: on lab 5586 unpaced bursts lost words. Reports words only.
 */
internal class AndroidPhraseListener(private val context: Context, private val events: PhraseEvents,
                                     /** Words the recogniser should prefer (RecognizerIntent.EXTRA_BIASING_STRINGS). */
                                     private val bias: List<String> = emptyList(),
                                     private val timing: (String) -> Unit) : PhraseListener, RecognitionListener {
    private val main = Handler(Looper.getMainLooper())
    private val pcm = StopPcm()
    private val pipe = ParcelFileDescriptor.createPipe()
    private val queue = ArrayDeque<ByteArray>()
    private var feeder: Thread? = null
    private var recognizer: SpeechRecognizer? = null
    private val started = SystemClock.elapsedRealtime()
    @Volatile private var open = true
    @Volatile private var ready = false
    // Content-free counts for the warning's diagnosis: callbacks, parts, and audio queued and written.
    @Volatile private var partials = 0
    @Volatile private var partialText = 0
    @Volatile private var segments = 0
    @Volatile private var finals = 0
    @Volatile private var parts = 0
    @Volatile private var blank = 0
    @Volatile private var untimed = 0
    @Volatile private var queuedBytes = 0L
    @Volatile private var writtenBytes = 0L
    @Volatile private var waitedMs = 0L
    @Volatile private var firstResult = -1L

    init {
        try {
            Os.fcntlInt(pipe[1].fileDescriptor, OsConstants.F_SETFL, OsConstants.O_NONBLOCK)
            main.post { start() }
        } catch (_: Exception) { fail("pipe") }
    }

    private fun start() {
        if (!open) return
        try {
            if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return fail("absent")
            val service = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            recognizer = service
            service.setRecognitionListener(this)
            Chimes.hush(context)
            val intent = AndroidEars.suppliedRequest(AndroidEars.request(), pipe[0])
                .putExtra(RecognizerIntent.EXTRA_REQUEST_WORD_TIMING, true)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SEGMENT_SILENCE_MS)
            if (bias.isNotEmpty()) intent.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(bias))
            service.startListening(intent)
            timing("phrase_recognizer_started")
        } catch (_: Exception) { fail("start") }
    }

    @Synchronized override fun audio(samples: ShortArray) {
        if (!open || samples.isEmpty()) return
        // Paced in 20 ms frames: a network chunk can hold seconds of speech.
        val bytes = pcm.convert(samples)
        queuedBytes += bytes.size
        var at = 0
        while (at < bytes.size) {
            queue.addLast(bytes.copyOfRange(at, minOf(bytes.size, at + FRAME_BYTES)))
            at += FRAME_BYTES
        }
        if (feeder == null) feeder = Thread({ feed() }, "Airhand phrase feed").apply { isDaemon = true; start() }
    }

    private fun feed() {
        val fd = pipe[1].fileDescriptor
        // Audio written before the service is listening was not heard in the lab self-test.
        val wait = SystemClock.elapsedRealtime() + READY_WAIT_MS
        while (open && !ready && SystemClock.elapsedRealtime() < wait) Thread.sleep(5)
        var budget = BURST_MS.toDouble()
        var last = SystemClock.elapsedRealtime()
        while (true) {
            val bytes = synchronized(this) {
                if (!open) return
                queue.removeFirstOrNull() ?: run { feeder = null; null }
            } ?: return
            val ms = bytes.size / 32.0
            while (true) {
                val t = SystemClock.elapsedRealtime()
                budget = minOf(BURST_MS.toDouble(), budget + (t - last) * SPEED)
                last = t
                if (budget >= ms) break
                Thread.sleep(((ms - budget) / SPEED).toLong().coerceAtLeast(1))
            }
            budget -= ms
            var offset = 0
            try {
                while (offset < bytes.size) {
                    try {
                        val n = Os.write(fd, bytes, offset, bytes.size - offset)
                        offset += n
                        writtenBytes += n
                    } catch (e: ErrnoException) {
                        if (e.errno != OsConstants.EAGAIN) throw e
                        // The recogniser is not reading: time spent here shows a stalled session.
                        waitedMs += 5
                        Thread.sleep(5)
                    }
                    if (!open) return
                }
            } catch (_: Exception) { return fail("pipe_write") }
        }
    }

    private fun results(bundle: Bundle?, kind: String) {
        if (!open) return
        if (firstResult < 0) firstResult = SystemClock.elapsedRealtime() - started
        val text = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
        val parts = bundle?.getParcelableArrayList(SpeechRecognizer.RECOGNITION_PARTS, RecognitionPart::class.java)
        val count = parts?.size ?: 0
        val said = if (text.isNotBlank()) "yes" else "no"
        // Word starts are on the fed stream: compare them with what was written to the recogniser.
        timing("phrase_segment kind=$kind parts=$count text=$said first_start_ms=${parts?.firstOrNull()?.timestampMillis ?: -1} " +
            "last_start_ms=${parts?.lastOrNull()?.timestampMillis ?: -1} written_ms=${writtenBytes / BYTES_PER_MS}")
        this.parts += count
        if (parts.isNullOrEmpty()) {
            if (text.isBlank()) blank++ else untimed++
            if (text.isNotBlank()) {
                WarningCapability.observed(false, "no_word_timing", timing)
                fail("no_word_timing")
            }
            return
        }
        WarningCapability.observed(true, "parts", timing)
        events.words(parts.map { HeardWord(it.rawText.ifEmpty { it.formattedText.orEmpty() }, it.timestampMillis, it.formattedText.orEmpty()) })
    }

    override fun onReadyForSpeech(params: Bundle?) {
        ready = true
        if (open) timing("phrase_recognizer_ready latency_ms=${SystemClock.elapsedRealtime() - started}")
    }
    override fun onBeginningOfSpeech() = Unit
    override fun onRmsChanged(rmsdB: Float) = Unit
    override fun onBufferReceived(buffer: ByteArray?) = Unit
    override fun onEndOfSpeech() = Unit
    override fun onEvent(eventType: Int, params: Bundle?) = Unit
    // Ordinary partials carry no word times; only closed segments do.
    override fun onPartialResults(partialResults: Bundle?) {
        partials++
        val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        if (!text.isNullOrBlank()) partialText++
        if (partialResults?.containsKey(SpeechRecognizer.RECOGNITION_PARTS) == true) results(partialResults, "partial")
        // Text only, never logged: it can only make the phone close the segment sooner (PhraseSession.partial).
        else if (open && !text.isNullOrBlank()) events.partial(text)
    }
    override fun onSegmentResults(segmentResults: Bundle) {
        segments++
        results(segmentResults, "segment")
    }
    override fun onResults(results: Bundle?) {
        finals++
        results(results, "final")
        fail("ended")
    }
    override fun onEndOfSegmentedSession() = fail("ended")
    override fun onError(error: Int) = fail("android_" + error)

    private fun fail(cause: String) {
        if (!open) return
        timing("phrase_recognizer_unavailable cause=$cause")
        events.failed(cause)
        close()
    }

    override fun close() {
        synchronized(this) {
            if (!open) return
            open = false
            queue.clear()
        }
        timing("phrase_recognizer_summary partials=$partials partial_text=$partialText segments=$segments finals=$finals " +
            "parts=$parts blank=$blank untimed=$untimed queued_ms=${queuedBytes / BYTES_PER_MS} " +
            "written_ms=${writtenBytes / BYTES_PER_MS} waited_ms=$waitedMs first_result_ms=$firstResult")
        runCatching { pipe[1].close() }
        runCatching { pipe[0].close() }
        main.post {
            recognizer?.let { service ->
                Chimes.hush(context)
                runCatching { service.cancel() }
                recognizer = null
                // Lab 5586: destroying at once made the next session (the microphone's Stop
                // listener) fail with ERROR_SERVER_DISCONNECTED. Unbind after it has started.
                main.postDelayed({ runCatching { service.destroy() } }, DESTROY_DELAY_MS)
            }
        }
    }

    companion object {
        const val DESTROY_DELAY_MS = 1_500L
        const val READY_WAIT_MS = 1_000L
        const val SPEED = 3.0
        /** 20 ms of 16 kHz PCM16. */
        const val FRAME_BYTES = 640
        const val BYTES_PER_MS = 32
        const val BURST_MS = 200L
        /** Shorter than the microphone's 800 ms: the model's speech has no hesitations. */
        const val SEGMENT_SILENCE_MS = 400L
    }
}

/**
 * Whether this phone's on-device recogniser accepts the app's audio and returns word timings.
 * Detected at run time by a short self-test (local speech "Calling Mom." fed through
 * [AndroidPhraseListener]) and by every real warning; kept per system build. Logs no content.
 */
internal object WarningCapability {
    enum class State { UNKNOWN, PRESENT, ABSENT }
    @Volatile var state = State.UNKNOWN
        private set
    val present get() = state == State.PRESENT
    @Volatile private var store: android.content.SharedPreferences? = null
    @Volatile private var checking = false
    /** The recognizer is not in use for the check. */
    val rests get() = !checking
    private val key get() = "warning_timing_" + android.os.Build.FINGERPRINT.hashCode() + "_" + BuildConfig.VERSION_CODE

    fun observed(present: Boolean, cause: String, timing: (String) -> Unit) {
        val next = if (present) State.PRESENT else State.ABSENT
        if (state == next) return
        state = next
        timing("warning_capability state=${next.name.lowercase()} cause=$cause")
        runCatching { store?.edit()?.putBoolean(key, present)?.apply() }
    }

    /** Once per process, off the main thread, while no ticket holds the recogniser. */
    fun check(context: Context, window: ReadbackWindow, timing: (String) -> Unit = { SpokenFinal.log(it) }) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences("warning_capability", Context.MODE_PRIVATE)
        store = prefs
        if (state != State.UNKNOWN || checking) return
        if (prefs.contains(key)) {
            state = if (prefs.getBoolean(key, false)) State.PRESENT else State.ABSENT
            timing("warning_capability state=${state.name.lowercase()} cause=stored")
            return
        }
        checking = true
        Thread({
            try { selfTest(app, window, timing) } catch (_: Exception) {
                timing("warning_capability state=unknown cause=error")
            } finally { checking = false }
        }, "Airhand warning check").apply { isDaemon = true; start() }
    }

    private fun selfTest(context: Context, window: ReadbackWindow, timing: (String) -> Unit) {
        val begin = SystemClock.elapsedRealtime()
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return observed(false, "no_on_device", timing)
        val samples = synthesize(context, "Calling Mom.") ?: return timing("warning_capability state=unknown cause=speech")
        if (window.active) return timing("warning_capability state=unknown cause=busy")
        val done = CountDownLatch(1)
        var heard: List<HeardWord> = emptyList()
        var failure: String? = null
        val events = object : PhraseEvents {
            override fun words(words: List<HeardWord>) {
                val all = synchronized(this) { (heard + words).also { heard = it } }
                if (PhraseMatch.find(listOf("calling", "mom"), all) != null) done.countDown()
            }
            override fun failed(cause: String) { failure = cause; done.countDown() }
        }
        val listener = AndroidPhraseListener(context, events) { timing("warning_check $it") }
        try {
            val silence = ShortArray(VoiceSound.RATE / 2)
            listener.audio(silence)
            var at = 0
            while (at < samples.size) {
                listener.audio(samples.copyOfRange(at, minOf(samples.size, at + VoiceSound.RATE / 50)))
                at += VoiceSound.RATE / 50
            }
            repeat(4) { listener.audio(silence) }
            done.await(10, TimeUnit.SECONDS)
        } finally { listener.close() }
        val ms = SystemClock.elapsedRealtime() - begin
        val count = synchronized(events) { heard.size }
        timing("warning_capability_check words=$count audio_ms=${samples.size * 1000L / VoiceSound.RATE} " +
            "failure=${failure ?: "none"} ms=$ms")
        val all = synchronized(events) { heard }
        val match = PhraseMatch.find(listOf("calling", "mom"), all)
        when {
            match != null && all.all { it.startMs >= 0 } -> observed(true, "self_test ms=" + ms, timing)
            failure == "no_word_timing" || failure == "absent" -> observed(false, failure ?: "", timing)
            // Another session held the recogniser: decide next time.
            failure == "android_" + SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> timing("warning_capability state=unknown cause=busy")
            // A one-off miss is not proof the capability is absent: decide again next session.
            else -> timing("warning_capability state=unknown cause=${failure ?: "no_match"}")
        }
    }

    /** Local synthesis to memory, resampled to the playback rate. Null when speech is unavailable. */
    internal fun synthesize(context: Context, text: String): ShortArray? {
        val ready = CountDownLatch(1)
        val finished = CountDownLatch(1)
        var engine: TextToSpeech? = null
        Handler(Looper.getMainLooper()).post {
            engine = TextToSpeech(context) { if (it == TextToSpeech.SUCCESS) ready.countDown() }
        }
        try {
            if (!ready.await(8, TimeUnit.SECONDS)) return null
            val speech = engine ?: return null
            if (speech.setLanguage(Locale.US) < 0) return null
            speech.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String) = Unit
                override fun onDone(id: String) { finished.countDown() }
                @Deprecated("Required by TTS")
                override fun onError(id: String) { finished.countDown() }
            })
            val fd = Os.memfd_create("warning_check", 0)
            try {
                ParcelFileDescriptor.dup(fd).use {
                    if (speech.synthesizeToFile(text, Bundle(), it, "check") != TextToSpeech.SUCCESS) return null
                    if (!finished.await(10, TimeUnit.SECONDS)) return null
                }
                val size = Os.fstat(fd).st_size.toInt()
                if (size !in 46..2_000_000) return null
                val bytes = ByteArray(size)
                if (Os.pread(fd, bytes, 0, size, 0L) != size) return null
                val wav = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                if (wav.getShort(20).toInt() != 1 || wav.getShort(22).toInt() != 1 || wav.getShort(34).toInt() != 16) return null
                val rate = wav.getInt(24)
                val length = (size - 44) / 2
                if (rate !in 8000..48000 || length <= 0) return null
                val out = ShortArray((length.toLong() * VoiceSound.RATE / rate).toInt())
                for (i in out.indices) {
                    val pos = i.toDouble() * rate / VoiceSound.RATE
                    val lower = pos.toInt().coerceAtMost(length - 1)
                    val a = wav.getShort(44 + 2 * lower)
                    val b = wav.getShort(44 + 2 * minOf(length - 1, lower + 1))
                    out[i] = (a + (pos - lower) * (b - a)).toInt().toShort()
                }
                return out
            } finally { Os.close(fd) }
        } finally {
            Handler(Looper.getMainLooper()).post { engine?.shutdown() }
        }
    }
}
