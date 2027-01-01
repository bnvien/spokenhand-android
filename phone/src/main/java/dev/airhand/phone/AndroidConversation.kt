package dev.airhand.phone

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import dev.airhand.screenAvailable
import kotlinx.coroutines.flow.MutableStateFlow

/** The platform service owns capture. No fallback to a network recognizer. Each recognition
 * request ends before another starts. Callbacks from a cancelled request lose their lease. */
internal class AndroidEars(
    private val context: Context,
    /** "Final words from OpenAI": the session's own capture, a fresh stream for each recognition request. */
    private val supply: (() -> android.os.ParcelFileDescriptor?)? = null,
    /** Called if the recognizer fails on supplied audio before it was ever ready. */
    private val refused: (() -> Unit)? = null,
    /** Android's end of speech, for supplied audio: nothing after it belongs to the sentence. */
    private val ended: (() -> Unit)? = null,
    /** Debug-only comparison with denied microphone permission. */
    private val replay: (() -> android.os.ParcelFileDescriptor)? = null
) : Ears {
    override val info get() = description
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var emit: ((Hearing) -> Unit)? = null
    private val retry = SpeechRetry()
    private val restart = Runnable { listen() }
    private var readyOnce = false
    // Our copy of the request's read end, closed once the request is released.
    private var suppliedRead: android.os.ParcelFileDescriptor? = null
    private val deadline = Runnable { finishTurn() }
    private val stalled = Runnable {
        release()
        emit?.invoke(Hearing.Lost)
        recover(SpeechRecognizer.ERROR_CLIENT)
    }

    override fun start(rateHz: Int, emit: (Hearing) -> Unit) {
        check(this.emit == null)
        this.emit = emit
        emit(Hearing.Restarting)
        listen()
    }

    private fun listen() {
        val send = emit ?: return
        if (!context.screenAvailable()) return send(Hearing.Failed("Unlock the phone to listen."))
        val permitted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        // Only the synthetic comparison runs with a denied microphone. Never let a provider
        // that ignores EXTRA_AUDIO_SOURCE silently record the room instead.
        if (replay == null && !permitted || replay != null && (!BuildConfig.DEBUG || permitted))
            return send(Hearing.Failed("Allow microphone access in Setup."))
        try {
            if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context))
                return send(Hearing.Failed("On-device speech recognition is unavailable."))
            // The shared capture, or in lab tests only, synthetic speech instead of the microphone.
            val supplied = when {
                replay != null -> replay.invoke()
                supply != null -> supply.invoke() ?: return send(Hearing.Failed("The microphone stopped."))
                else -> testSource?.invoke()
            }
            val current = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            recognizer = current
            // A pause split requests because each sentence ended the session and the restart lost
            // the next words. On the microphone, run one segmented session: a pause gives a segment, not an end.
            val micSegments = supplied == null && segmentsWork
            current.setRecognitionListener(Listener(current, supplied != null, micSegments))
            suppliedRead = supplied
            Chimes.hush(context)
            current.startListening(request().also { intent ->
                if (micSegments) intent
                    .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION,
                        RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS)
                    .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
                supplied?.let { audio ->
                    suppliedRequest(intent, audio)
                }
            })
            handler.postDelayed(deadline, 22_000)
        } catch (_: RuntimeException) {
            release()
            if (refusedShared()) return
            recover(SpeechRecognizer.ERROR_CLIENT)
        }
    }

    private fun refusedShared(): Boolean {
        val give = refused ?: return false
        if (readyOnce) return false
        give()
        return true
    }

    private fun recover(error: Int) {
        val send = emit ?: return
        val delay = retry.delay(error)
        if (delay != null) handler.postDelayed(restart, delay)
        else send(Hearing.Failed(when (error) {
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Microphone busy."
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ->
                if (Languages.now.isEnglish) "Check US English in Setup." else "Setup › Language has the download for ${Languages.now.name}."
            else -> "On-device speech stopped ($error)."
        }))
    }

    private fun release() {
        handler.removeCallbacks(deadline)
        handler.removeCallbacks(stalled)
        handler.removeCallbacks(restart)
        val old = recognizer
        recognizer = null
        emit?.invoke(Hearing.Restarting)
        if (old != null) Chimes.hush(context)
        runCatching { old?.cancel() }
        runCatching { old?.destroy() }
        if (supply != null) runCatching { suppliedRead?.close() }
        suppliedRead = null
    }

    override fun finishTurn() {
        val source = recognizer ?: return
        handler.postDelayed(stalled, 2_000)
        Chimes.hush(context)
        runCatching { source.stopListening() }
    }

    override fun audio(samples: ShortArray) = error("The on-device recognizer owns capture")
    override fun close() {
        emit = null
        release()
    }

    private inner class Listener(private val source: SpeechRecognizer, private val segmented: Boolean,
                                 private val micSegments: Boolean = false) : RecognitionListener {
        private var began = false
        private var readyHere = false
        // For measuring how long Android takes to give the final words. Times only, never words.
        private var lastPartial = ""
        private var partialAt = 0L
        private var endedAt = 0L
        private val current get() = recognizer === source
        private fun begin() {
            if (!current || began) return
            began = true
            emit?.invoke(Hearing.SpeechStarted)
        }

        private fun words(data: Bundle?) = data?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()?.trim().orEmpty()

        override fun onBeginningOfSpeech() = begin()
        override fun onPartialResults(partialResults: Bundle?) {
            if (!current) return
            val text = words(partialResults)
            if (text.isBlank()) return
            begin()
            if (!current) return
            if (text.length > 600 || text.any(LocalDraft::unsafeCharacter)) {
                release()
                emit?.invoke(Hearing.Rejected)
                if (emit != null) handler.post(restart)
            } else {
                if (text != lastPartial) { lastPartial = text; partialAt = android.os.SystemClock.uptimeMillis() }
                emit?.invoke(Hearing.Partial(text))
            }
        }
        // Supplied audio (the shared capture, or testSource in lab tests) runs a segmented session, which reports each sentence here.
        override fun onSegmentResults(segmentResults: Bundle) {
            if (segmented && words(segmentResults).isNotBlank()) onResults(segmentResults)
            else if (micSegments && current) {
                // One sentence of a session that keeps listening: report it and wait for the next one.
                val text = words(segmentResults)
                began = false
                lastPartial = ""
                partialAt = 0L
                if (text.isBlank()) return
                retry.success()
                if (text.length > 600 || text.any(LocalDraft::unsafeCharacter)) emit?.invoke(Hearing.Rejected)
                else emit?.invoke(Hearing.Final(text))
            }
        }
        override fun onEndOfSegmentedSession() {
            if ((segmented || micSegments) && current) { release(); if (emit != null) handler.post(restart) }
        }
        override fun onResults(results: Bundle?) {
            if (!current) return
            val at = android.os.SystemClock.uptimeMillis()
            if (partialAt > 0) TimingLog.i("AirhandTiming",
                "speech final afterPartial=${at - partialAt} afterEnd=${if (endedAt > 0) at - endedAt else -1}")
            val text = words(results)
            if (text.isNotBlank()) begin()
            if (!current) return
            retry.success()
            release()
            if (text.length > 600 || text.any(LocalDraft::unsafeCharacter)) emit?.invoke(Hearing.Rejected)
            else emit?.invoke(Hearing.Final(text))
            if (emit != null) handler.post(restart)
        }
        override fun onError(error: Int) {
            if (!current) return
            // This recognizer refused a segmented microphone session: fall back to one session per sentence.
            if (micSegments && !readyHere) segmentsWork = false
            release()
            if (began) emit?.invoke(Hearing.Lost)
            if (refusedShared()) return
            recover(error)
        }
        override fun onReadyForSpeech(params: Bundle?) {
            if (!current) return
            readyHere = true
            retry.ready()
            readyOnce = true
            emit?.invoke(Hearing.Ready)
        }
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() {
            if (!current) return
            endedAt = android.os.SystemClock.uptimeMillis()
            ended?.invoke()
        }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    companion object {
        val description = EngineInfo(Part.EARS, "android-ears", "Android recognition", Runs.PHONE)
        /** Lab tests only: a fresh 16 kHz PCM stream for each listening turn. Null in normal use. */
        /** False once the recognizer refuses a segmented microphone session. */
        // Off: on a real phone a segmented microphone session never detected speech.
        @Volatile var segmentsWork = false
        @Volatile internal var testSource: (() -> android.os.ParcelFileDescriptor?)? = null
            get() = if (BuildConfig.DEBUG) field else null
        // A supplied stream ends its own session, so results arrive as segments.
        fun suppliedRequest(intent: Intent, audio: android.os.ParcelFileDescriptor) =
            intent.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, audio)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000)

        fun request() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Languages.now.speech)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 800L)
    }
}

internal class SpeechRetry {
    private var busy = 0
    private var faults = 0
    fun ready() { busy = 0 }
    fun success() { ready(); faults = 0 }

    fun delay(error: Int): Long? = when (error) {
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> { success(); 150L }
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> if (++busy <= 2) 350L * busy else null
        SpeechRecognizer.ERROR_AUDIO, SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_SERVER,
        SpeechRecognizer.ERROR_SERVER_DISCONNECTED, SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
        SpeechRecognizer.ERROR_NETWORK -> if (++faults <= 2) 500L * faults else null
        else -> null
    }
}
