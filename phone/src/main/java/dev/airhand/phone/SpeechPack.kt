package dev.airhand.phone

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.SpeechRecognizer
import java.util.Locale

/** Whether the phone has what its own recognizer needs for [Languages.now], and the way to get it: Android asks the owner itself. Main thread. */
internal class SpeechPack(private val context: Context, private val told: (State) -> Unit) : AutoCloseable {
    enum class State { THERE, MISSING, COMING, /** This phone has none for the language. */ NONE }
    private val main = Handler(Looper.getMainLooper())
    private var service: SpeechRecognizer? = null

    /** Says how it stands, and again until it is there. */
    fun look() {
        main.removeCallbacksAndMessages(null)
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return told(State.NONE)
        val open = service ?: runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull()?.also { service = it } ?: return told(State.NONE)
        open.checkRecognitionSupport(AndroidEars.request(), context.mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(support: RecognitionSupport) { if (service === open) found(of(Languages.now.speech, support.installedOnDeviceLanguages, support.pendingOnDeviceLanguages, support.supportedOnDeviceLanguages)) }
            // Right after another one was let go, Android can give one that never answers.
            override fun onError(error: Int) { if (service === open) { close(); again(SOON_MS) } }
        })
    }

    private fun found(state: State) {
        told(state)
        if (state != State.THERE && state != State.NONE) again()
    }
    private fun again(ms: Long = AGAIN_MS) { main.postDelayed(::look, ms) }

    fun fetch() {
        runCatching { service?.triggerModelDownload(AndroidEars.request()) }
        look()
    }

    override fun close() {
        main.removeCallbacksAndMessages(null)
        service?.let { runCatching { it.destroy() } }
        service = null
    }

    companion object {
        private const val AGAIN_MS = 2_000L
        private const val SOON_MS = 300L
        fun of(tag: String, installed: List<String>, pending: List<String>, supported: List<String>): State {
            fun List<String>.has() = any { Locale.forLanguageTag(it.replace('_', '-')) == Locale.forLanguageTag(tag) }
            return if (installed.has()) State.THERE else if (pending.has()) State.COMING else if (supported.has()) State.MISSING else State.NONE
        }
    }
}
