package dev.airhand.phone

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import android.system.Os
import android.system.OsConstants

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

/** A ready callback is not evidence of source support. Only the service can drain
 * this pipe. A service ignoring the source never earns the right to veto a tap. */
internal class StopResults(
    private val timing: (String) -> Unit,
    private val unavailable: (String) -> Unit,
    private val speech: (Boolean) -> Unit,
    /** The warning's window decides what counts as a stop while it is open ([ReadbackWindow.hearsStop]). */
    private val hears: (String) -> Boolean = { false },
    private val stop: () -> Unit
) {
    private var partial = false
    private var matched = false

    fun beginning() = speech(true)

    fun accept(words: String?, isPartial: Boolean, elapsed: Long, consumed: Boolean) {
        if (matched) return
        if (words.isNullOrBlank()) {
            if (!isPartial) speech(false)
            return
        }
        if (!consumed) return unavailable("source_ignored")
        if (isPartial) beginning()
        if (isPartial && !partial) {
            partial = true
            timing("recognizer_first_partial latency_ms=$elapsed")
        }
        if (LiveVoiceTurns.brake(words) || hears(words)) {
            matched = true
            stop()
        }
        // Publish a brake before releasing a waiter on another thread.
        if (!isPartial) speech(false)
    }
}

/** When the speech that is recognised now was said. While a backlog is replayed that is the time of the sound just fed, afterwards the present,
 * whether there ever was a backlog or not. */
internal class HeardClock(private val now: () -> Long) {
    @Volatile private var fed: Long? = null
    val at get() = fed ?: now()
    fun replaying(at: Long) { fed = at }
    fun live() { fed = null }
}

/** One nonblocking pipe per announcement. No AudioRecord, network fallback or restart.
 * SpeechRecognizer calls run on main. The capture thread never waits for a reader. */
internal class AndroidStopListener(
    private val context: Context, private val window: ReadbackWindow,
    private val ticket: ReadbackWindow.Ticket,
    /** How many times real time a backlog is replayed ([REPLAY_SPEED]). */
    private val replaySpeed: Double = REPLAY_SPEED,
    private val hears: (String) -> Boolean = window::hearsStop
) : StopListener, RecognitionListener {
    // Cleanup must survive VoiceSession removing its own queued work on hang-up.
    private val main = Handler(Looper.getMainLooper())
    private val started = SystemClock.elapsedRealtime()
    private val pcm = StopPcm()
    @Volatile private var replayed = false
    private val heard = HeardClock(SystemClock::elapsedRealtime)
    private val results = StopResults(ticket.timing, ::unavailable,
        { ticket.speech(it, heard.at) }, hears) { window.recognized(ticket, "recognizer") }
    private val pipe = ParcelFileDescriptor.createPipe()
    private val input = ParcelFileDescriptor.AutoCloseInputStream(pipe[0])
    private val output = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
    private var recognizer: SpeechRecognizer? = null
    private var written = 0L
    @Volatile override var available = true
        private set

    private val watchdog = Runnable {
        synchronized(this) {
            if (available && !consumed()) unavailable(if (written == 0L) "no_audio" else "source_ignored")
        }
    }

    init {
        try {
            Os.fcntlInt(pipe[1].fileDescriptor, OsConstants.F_SETFL, OsConstants.O_NONBLOCK)
            main.post { start() }
            main.postDelayed(watchdog, 1_000)
        } catch (_: Exception) { unavailable("pipe") }
    }

    private fun start() {
        if (!available || !window.owns(ticket)) return
        try {
            if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return unavailable("absent")
            val service = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            recognizer = service
            service.setRecognitionListener(this)
            Chimes.hush(context)
            service.startListening(AndroidEars.suppliedRequest(AndroidEars.request(), pipe[0]))
            ticket.timing("recognizer_started")
        } catch (_: Exception) { unavailable("start") }
    }

    private val queue = ArrayDeque<ByteArray>()
    private var feeder: Thread? = null
    override val caughtUp: Boolean @Synchronized get() = feeder == null

    /** Frames heard while the recogniser listened to the model's warning. Lab 5586: a backlog
     *  fed at 1.5 to 3 times real time was recognised 16 of 16; unpaced bursts lost words. */
    @Synchronized override fun replay(frames: List<ShortArray>, rate: Int) {
        if (!available) return
        if (rate != VoiceSound.RATE) return unavailable("sample_rate")
        if (frames.isEmpty()) return
        replayed = true
        val total = frames.sumOf { it.size } * 1000L / rate
        val from = SystemClock.elapsedRealtime() - total
        heard.replaying(from)
        for (frame in frames) queue.addLast(pcm.convert(frame))
        val fd = pipe[1].fileDescriptor
        feeder = Thread({ feed(fd, from) }, "Airhand stop replay").apply { isDaemon = true; start() }
    }

    private fun feed(fd: java.io.FileDescriptor, from: Long) {
        val begin = SystemClock.elapsedRealtime()
        var fedMs = 0L
        while (true) {
            val bytes = synchronized(this) {
                if (!available) return
                queue.removeFirstOrNull() ?: run { feeder = null; heard.live(); null }
            } ?: return
            var offset = 0
            try {
                while (offset < bytes.size) {
                    try {
                        offset += Os.write(fd, bytes, offset, bytes.size - offset)
                    } catch (e: android.system.ErrnoException) {
                        if (e.errno != OsConstants.EAGAIN) throw e
                        Thread.sleep(5)
                    }
                    if (!available) return
                }
            } catch (_: Exception) {
                return synchronized(this) { unavailable(if (written > 0 && !consumed()) "source_ignored" else "pipe_write") }
            }
            synchronized(this) { written += bytes.size }
            fedMs += bytes.size / 32L
            heard.replaying(from + fedMs)
            val due = begin + (fedMs / replaySpeed).toLong() - SystemClock.elapsedRealtime()
            if (due > 0) Thread.sleep(due)
        }
    }

    @Synchronized override fun audio(samples: ShortArray, rate: Int) {
        if (!available) return
        if (rate != VoiceSound.RATE) return unavailable("sample_rate")
        // Live frames wait behind a backlog still being replayed.
        if (feeder != null) {
            queue.addLast(pcm.convert(samples))
            return
        }
        try {
            val bytes = pcm.convert(samples)
            output.write(bytes)
            written += bytes.size
        } catch (_: Exception) {
            unavailable(if (written > 0 && !consumed()) "source_ignored" else "pipe_write")
        }
    }

    @Synchronized private fun consumed(): Boolean = available && try {
        written > input.available()
    } catch (_: Exception) { unavailable("pipe_read"); false }

    @Synchronized private fun words(bundle: Bundle?, partial: Boolean) {
        if (!available) return
        val best = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        results.accept(best, partial, SystemClock.elapsedRealtime() - started, consumed())
    }

    override fun onReadyForSpeech(params: Bundle?) {
        if (available) ticket.timing("recognizer_ready latency_ms=${SystemClock.elapsedRealtime() - started}")
    }
    override fun onPartialResults(partialResults: Bundle?) = words(partialResults, true)
    override fun onSegmentResults(segmentResults: Bundle) = words(segmentResults, false)
    override fun onResults(results: Bundle?) {
        words(results, false)
        onEndOfSegmentedSession()
    }
    override fun onEndOfSegmentedSession() {
        if (window.owns(ticket)) unavailable("ended")
    }
    private var busyRetries = 0
    override fun onError(error: Int) {
        // Right after the warning's recogniser hands the service back, the service can still
        // report busy (lab 5586). Only then, try again briefly; the backlog waits in the pipe.
        if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY && replayed && available && busyRetries < BUSY_RETRIES) {
            busyRetries++
            ticket.timing("recognizer_busy_retry")
            recognizer?.let { runCatching { it.destroy() } }
            recognizer = null
            main.removeCallbacks(watchdog)
            main.postDelayed(watchdog, 1_000)
            main.postDelayed({ start() }, BUSY_RETRY_MS)
            return
        }
        unavailable("android_$error")
    }
    override fun onBeginningOfSpeech() {
        if (available) results.beginning()
    }
    // The audio ended. The recognizer may still be deciding the word.
    override fun onEndOfSpeech() = Unit
    override fun onRmsChanged(rmsdB: Float) = Unit
    override fun onBufferReceived(buffer: ByteArray?) = Unit
    override fun onEvent(eventType: Int, params: Bundle?) = Unit

    @Synchronized override fun unavailable(cause: String) {
        if (!available) return
        ticket.timing("recognizer_unavailable cause=$cause")
        close()
    }

    @Synchronized override fun close() {
        if (!available) return
        available = false
        queue.clear()
        feeder = null
        runCatching { output.close() }
        runCatching { input.close() }
        main.removeCallbacks(watchdog)
        main.post {
            recognizer?.let { service ->
                Chimes.hush(context)
                runCatching { service.cancel() }
                runCatching { service.destroy() }
                recognizer = null
            }
        }
    }

    companion object {
        const val REPLAY_SPEED = 3.0
        const val BUSY_RETRIES = 5
        const val BUSY_RETRY_MS = 150L
    }
}
