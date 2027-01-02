package dev.airhand.phone

import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import kotlin.math.abs

/** The phone listens along during a call: a copy of the call's sound goes to Android's own recognizer, and what it writes goes to [HeadStart].
 * Only while nothing else is going on: Android gives an app one recognizer, and the warning before a final action needs it ([AndroidStopListener]). */
internal class EarlyStart(context: Context, stage: HeadStart.Stage, private val audio: PlaybackPosition, private val wanted: () -> Boolean) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val start = HeadStart(stage, SystemClock::elapsedRealtime, { ms, step -> main.postDelayed(step, ms) }, ::log, ::saying)
    val silence = ShortcutSilence(SystemClock::elapsedRealtime) { since -> audio.sounding || voiceAt >= since - TAIL_MS }
    private val ears = EarlyEars(context, silence, start::heard, ::log)
    /** SpokenHand's caption that is over, and the one that is being spoken. */
    private var said = ""
    private var says = ""
    /** When SpokenHand could last be heard, and for how long while the phone listened along, in ms. */
    @Volatile private var voiceAt = Long.MIN_VALUE / 2
    @Volatile private var spoke = 0L
    @Volatile private var closed = false
    private var opened = 0

    private val look = object : Runnable {
        override fun run() {
            if (closed) return
            follow()
            main.postDelayed(this, LOOK_MS)
        }
    }

    fun begin() { main.post(look) }

    private fun follow() {
        if (ears.gone) return
        if (wanted()) { if (!ears.on) { opened++; ears.open() } } else letGo("busy")
    }

    private fun letGo(why: String) {
        if (!ears.on) return
        ears.release()
        letGone(why)
        start.quiet()
    }

    /** On the thread of the microphone, with each piece of the call's sound. Never waits and changes nothing. */
    fun sound(samples: ShortArray, rate: Int) {
        if (closed || rate != VoiceSound.RATE) return
        if (ears.on && audio.sounding) {
            voiceAt = SystemClock.elapsedRealtime()
            spoke += 1000L * samples.size / rate
        }
        ears.audio(samples)
    }

    /** SpokenHand's words, which come before their sound. [final]: this caption is over. */
    fun said(words: String, final: Boolean) {
        if (final) { said = words; says = "" } else says = words
        start.said()
    }

    /** The owner said stop, or the phone was locked. The recognizer goes with the words it still has, and [look] begins with a new one. */
    fun stop() {
        start.stop()
        if (!ears.on) return
        ears.release()
        letGone("stop")
    }

    /** What SpokenHand is saying or has just said, if it can be heard. */
    private fun saying() = if (SystemClock.elapsedRealtime() - voiceAt > TAIL_MS) "" else "$said $says".trim().split(' ').takeLast(OWN_WORDS).joinToString(" ")

    /** A request begins: the ears are free before anything of it can need them. */
    fun request() {
        ears.release()
        letGone("request")
        start.request()
    }

    /** All of the call so far: how often the owner spoke over SpokenHand and that opened an app, and how often the phone heard SpokenHand itself. */
    private fun letGone(why: String) =
        log("ears let_go=$why times=$opened spoke_ms=$spoke over_voice=${start.overVoice} opened_over=${start.openedOver} own_words=${start.ownWords}")

    override fun close() {
        if (closed) return
        start.stop()
        letGo("end")
        closed = true
        main.removeCallbacks(look)
        ears.release()
    }

    private fun log(line: String) = TimingLog.i("AirhandTiming", "Head start $line")

    private companion object {
        const val LOOK_MS = 100L
        /** The recognizer writes a word down so long after it could be heard. */
        const val TAIL_MS = 400L
        /** About the last ten seconds of its words. */
        const val OWN_WORDS = 30
    }
}

/** Android dates its results by arrival. Live dates the words by the microphone. Keep both times for the current
 * utterance only. A partial repeated at the end of a segment is still the same observation. */
internal class ShortcutSilence(private val clock: () -> Long, private val echo: (Long) -> Boolean) {
    enum class Why { AGREED, OFF, SILENT, DIFFERENT, CHANGED, EARLIER, SOUND, ECHO, CLOCK, CONTINUATION, BUSY }
    class Check(val why: Why, val quiet: Long = 0)

    private var mic = -1L
    private var loud = -1L
    private var began = -1L
    /** Elapsed time corresponding to zero on Live's microphone clock, estimated at speech onset. */
    private var origin = 0L
    private var words = ""
    private var heardAt = 0L
    private var heardMic = 0L

    /** Each frame, including sound too short to count as a new sentence. */
    @Synchronized fun frame(offset: Long, voiced: Boolean) {
        mic = offset
        if (voiced) loud = offset
    }

    @Synchronized fun clear() { began = -1; words = "" }

    @Synchronized fun begin() {
        clear()
        began = mic
        origin = clock() - mic
    }

    @Synchronized fun heard(text: String) {
        if (began < 0) return
        val plain = Route.words(text)
        if (plain == words) return
        words = plain
        heardAt = clock()
        heardMic = mic
    }

    @Synchronized fun check(plain: String, from: Int, end: Int): Check {
        val now = clock()
        return when {
            began < 0 || words.isEmpty() -> Check(Why.SILENT)
            words != plain -> Check(Why.DIFFERENT)
            from < 0 || end <= from || end > mic || now < heardAt ||
                abs(heardAt - heardMic - origin) > SKEW_MS || abs(now - mic - origin) > SKEW_MS -> Check(Why.CLOCK)
            echo(origin + minOf(began, from.toLong())) -> Check(Why.ECHO)
            loud > heardMic || loud == mic || loud > end -> Check(Why.SOUND)
            began < from - TICK_MS || loud < began || loud < from || heardMic > end + RESULT_MS ||
                now - heardAt > LiveVoiceTurns.GAP_MS -> Check(Why.EARLIER)
            else -> Check(Why.AGREED, now - heardAt)
        }
    }

    private companion object {
        /** Three microphone frames. Backlogged or stalled capture cannot establish silence. */
        const val SKEW_MS = 60L
        /** Allow one observed Live timestamp step for the start, but require sound inside the caption. */
        const val TICK_MS = 200L
        /** Allow for the time it takes Android to write a word down. */
        const val RESULT_MS = 300L
    }
}

/** One contiguous 24 kHz capture. Average over each 1.5 input samples, carrying
 * fractional samples across short reads. Little endian mono PCM16 for AndroidEars. */
internal class StopPcm {
    private var units = 0
    private var sum = 0

    fun convert(samples: ShortArray): ByteArray {
        val bytes = ByteArray((samples.size * 2 + units) / 3 * 2)
        var pos = 0
        for (sample in samples) {
            val take = minOf(3 - units, 2)
            sum += sample * take
            units += take
            if (units == 3) {
                val value = sum / 3
                bytes[pos++] = value.toByte()
                bytes[pos++] = (value shr 8).toByte()
                units = 2 - take
                sum = sample * units
            }
        }
        return bytes
    }
}

/** Android's recognizer on a pipe. It never opens a microphone: if the recognizer does not take the pipe, it would open one of its own, and then it is ended for good. */
internal class EarlyEars(private val context: Context, private val silence: ShortcutSilence, private val heard: (String, Boolean) -> Unit, private val log: (String) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val recordings = context.getSystemService(AudioManager::class.java)
    private var recognizer: SpeechRecognizer? = null
    private val pcm = StopPcm()
    private var pipe: Array<ParcelFileDescriptor>? = null
    private var input: ParcelFileDescriptor.AutoCloseInputStream? = null
    private var openedAt = 0L
    private var frames = 0
    /** It has taken something out of the pipe. */
    @Volatile private var takes = false
    private var written = 0L
    private var faults = 0
    /** Set on the main thread. Whether it listens or is about to. */
    @Volatile var on = false
        private set
    /** It does not work on this phone or not any more. The rest of the call goes on without it. */
    @Volatile var gone = false
        private set

    fun open() {
        if (on || gone) return
        on = true
        listen()
    }

    private fun listen() {
        if (!on || gone) return
        try {
            if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return giveUp("absent")
            val made = ParcelFileDescriptor.createPipe()
            // Known from the first moment, so that [shut] closes both ends whatever fails after this.
            synchronized(this) {
                pipe = made
                input = ParcelFileDescriptor.AutoCloseInputStream(made[0])
                openedAt = SystemClock.elapsedRealtime()
                frames = 0; written = 0; takes = false
                Os.fcntlInt(made[1].fileDescriptor, OsConstants.F_SETFL, OsConstants.O_NONBLOCK)
            }
            val mine = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            recognizer = mine
            mine.setRecognitionListener(Ear(mine))
            mine.startListening(if (testDeaf) AndroidEars.request() else AndroidEars.suppliedRequest(AndroidEars.request(), made[0]))
            log("ears open")
        } catch (e: Exception) { giveUp("start") }
    }

    /** On the thread of the microphone. A pipe that is not emptied means that the recognizer hears something else, or stands still. */
    fun audio(samples: ShortArray): Unit = synchronized(this) {
        val out = pipe ?: return
        val why = try {
            val bytes = pcm.convert(samples)
            written += Os.write(out[1].fileDescriptor, bytes, 0, bytes.size)
            val waits = if (++frames % LOOK_FRAMES == 0) checkNotNull(input).available() else 0
            if (frames % LOOK_FRAMES == 0 && waits < written) takes = true
            val young = SystemClock.elapsedRealtime() - openedAt < START_MS
            when {
                waits > WAITS && (takes || !young) -> "waits"
                // Its own microphone would be a second one beside the call's.
                young && frames % LOOK_FRAMES == 0 && recordings.activeRecordingConfigurations.size > 1 -> "microphone"
                else -> null
            }
        } catch (e: ErrnoException) { "full" } catch (e: Exception) { "pipe" }
        if (why != null) { shut(); main.post { giveUp(why) } }
    }

    @Synchronized private fun shut() {
        takes = false
        silence.clear()
        pipe?.let { runCatching { it[1].close() } }
        runCatching { input?.close() }
        pipe = null
        input = null
    }

    private fun giveUp(why: String) {
        if (gone) return
        gone = true
        release()
        log("ears gone=$why")
    }

    /** Main thread. The recognizer is free for others after this. */
    fun release() {
        on = false
        end()
    }

    private fun end() {
        shut()
        val old = recognizer ?: return
        recognizer = null
        runCatching { old.cancel() }
        runCatching { old.destroy() }
    }

    private inner class Ear(private val source: SpeechRecognizer) : RecognitionListener {
        private val current get() = recognizer === source
        private fun words(data: Bundle?) = data?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
        private fun again(ms: Long) { end(); main.postDelayed({ if (on && recognizer == null) listen() }, ms) }
        override fun onPartialResults(partialResults: Bundle?) {
            if (!current) return
            val text = words(partialResults)
            silence.heard(text)
            if (text.isNotEmpty()) { faults = 0; heard(text, false) }
        }
        override fun onSegmentResults(segmentResults: Bundle) {
            if (!current) return
            val text = words(segmentResults)
            silence.heard(text)
            heard(text, true)
        }
        override fun onResults(results: Bundle?) { if (current) { heard(words(results), true); again(0) } }
        override fun onEndOfSegmentedSession() { if (current) again(0) }
        override fun onError(error: Int) {
            if (!current) return
            log("ears error=$error")
            if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) again(150)
            else if (++faults <= FAULTS) again(500L * faults) else giveUp("error")
        }
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() { if (current && takes) silence.begin() }
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    companion object {
        /** Lab tests only: a recognizer that does not take the pipe. */
        @Volatile internal var testDeaf = false
            get() = BuildConfig.DEBUG && field
        /** 0.3 s of sound at 16 kHz. */
        private const val WAITS = 9_600
        /** So long it may take to begin. */
        private const val START_MS = 1_500L
        /** Every 100 ms. */
        private const val LOOK_FRAMES = 5
        private const val FAULTS = 4
    }
}
