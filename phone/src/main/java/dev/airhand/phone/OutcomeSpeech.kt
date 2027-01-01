package dev.airhand.phone

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import dev.airhand.DisplayGuard
import dev.airhand.screenAvailable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/** Opt-in and request ownership are checked by the caller. Call on the main thread. */
internal class OutcomeSpeech(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val state = OutcomeSpeechState()
    private val display = DisplayGuard(app, ::stop)
    private var engine: TextToSpeech? = null
    private var ready = false
    private var closed = false

    /** For instrumentation. Called on main after the current report completes, with a PCM signal flag. */
    var onCompleted: ((FeedbackKind, Boolean) -> Unit)? = null
    /** The session reopens capture after a failed start, timeout or interruption too. */
    var onAborted: (() -> Unit)? = null

    private val watch = object : Runnable {
        override fun run() {
            if (state.current == null) return
            if (canSpeak()) handler.postDelayed(this, 100) else stop()
        }
    }

    fun speak(kind: FeedbackKind) = say(kind, null)

    /** A confirmed answer, already shortened and spelled out by [SpokenAnswer]. */
    fun speakAnswer(words: String) = say(FeedbackKind.AGENT_VISIBLE, words)

    private fun say(kind: FeedbackKind, answer: String?) {
        if (closed) { onAborted?.invoke(); return }
        stop()
        if (!app.screenAvailable() || quiet()) { onAborted?.invoke(); return }
        state.replace(kind, SystemClock.elapsedRealtime(), answer)
        handler.postDelayed(watch, 100)
        if (ready) {
            announce()
        } else if (engine == null) {
            try {
                engine = TextToSpeech(app) { status -> handler.post { initialize(status) } }
            } catch (_: RuntimeException) {
                stop()
            }
        }
    }

    fun stop() {
        val pending = state.current != null
        state.clear()
        handler.removeCallbacks(watch)
        if (ready) runCatching { engine?.stop() }
        if (pending) onAborted?.invoke()
    }

    override fun close() {
        if (closed) return
        closed = true
        stop()
        onCompleted = null
        onAborted = null
        display.close()
        releaseEngine()
    }

    private fun releaseEngine() {
        ready = false
        val previous = engine
        engine = null
        runCatching { previous?.shutdown() }
    }

    private fun initialize(status: Int) {
        val tts = engine ?: return
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
            .build()
        ready = runCatching {
            status == TextToSpeech.SUCCESS && tts.setAudioAttributes(attributes) == TextToSpeech.SUCCESS
        }.getOrDefault(false)
        if (ready) {
            announce()
        } else {
            stop()
            releaseEngine()
        }
    }

    private fun canSpeak(): Boolean {
        val report = state.current ?: return false
        return SystemClock.elapsedRealtime() < report.expires && app.screenAvailable() && !quiet()
    }

    /** Media volume at zero, or Do Not Disturb on in any form: say nothing, and stop if it changes mid-sentence.
     * Assistant speech plays at the media volume. */
    private fun quiet(): Boolean = runCatching {
        val audio = app.getSystemService(AudioManager::class.java)
        val filter = app.getSystemService(NotificationManager::class.java).currentInterruptionFilter
        audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0 ||
            filter != NotificationManager.INTERRUPTION_FILTER_ALL && filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }.getOrDefault(false)

    private fun announce() {
        val tts = engine ?: return
        val report = state.take(SystemClock.elapsedRealtime()) ?: return
        val accepted = runCatching {
            if (!canSpeak()) return@runCatching false
            val voice = tts.voices.orEmpty()
                .filter { it.locale.language == Locale.ENGLISH.language && !it.isNetworkConnectionRequired &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
                .maxWithOrNull(compareBy<Voice> { it.locale == Locale.US }.thenBy { it.quality })
                ?: return@runCatching false
            tts.setVoice(voice) == TextToSpeech.SUCCESS &&
                tts.setOnUtteranceProgressListener(listener(report)) == TextToSpeech.SUCCESS &&
                canSpeak() && tts.speak(report.text, TextToSpeech.QUEUE_FLUSH, null, report.id) ==
                TextToSpeech.SUCCESS
        }.getOrDefault(false)
        if (!accepted) stop()
    }

    private fun listener(report: OutcomeSpeechState.Report) = object : UtteranceProgressListener() {
        @Volatile private var format = AudioFormat.ENCODING_INVALID
        @Volatile private var nonSilent = false

        override fun onBeginSynthesis(id: String, rate: Int, audioFormat: Int, channels: Int) {
            if (id == report.id) format = audioFormat
        }

        override fun onAudioAvailable(id: String, audio: ByteArray) {
            if (id == report.id && !nonSilent && hasPcmSignal(format, audio)) nonSilent = true
        }

        override fun onStart(id: String) {
            handler.post {
                if (state.current?.id == id && !canSpeak()) stop()
            }
        }

        override fun onDone(id: String) = finish(id, true)
        override fun onStop(id: String, interrupted: Boolean) = finish(id, false)
        @Deprecated("Required by UtteranceProgressListener")
        override fun onError(id: String) = finish(id, false)

        private fun finish(id: String, done: Boolean) {
            if (id != report.id) return
            handler.post {
                val reportStillAllowed = canSpeak()
                if (!state.finish(id)) return@post
                handler.removeCallbacks(watch)
                if (done && reportStillAllowed) onCompleted?.invoke(report.kind, nonSilent)
                else onAborted?.invoke()
            }
        }
    }
}

internal fun hasPcmSignal(format: Int, audio: ByteArray): Boolean = when (format) {
    AudioFormat.ENCODING_PCM_8BIT -> audio.any { it != 0x80.toByte() }
    AudioFormat.ENCODING_PCM_16BIT -> audio.any { it != 0.toByte() }
    AudioFormat.ENCODING_PCM_FLOAT -> {
        val samples = ByteBuffer.wrap(audio).order(ByteOrder.nativeOrder()).asFloatBuffer()
        var signal = false
        while (samples.hasRemaining() && !signal) {
            val sample = samples.get()
            signal = sample.isFinite() && sample != 0f
        }
        signal
    }
    else -> false
}
