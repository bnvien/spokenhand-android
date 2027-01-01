package dev.airhand.phone

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/**
 * Fewer sounds. Google's on-device recognizer plays a start and stop chime on the
 * notification stream each time listening restarts. Mute that stream briefly around each start and stop,
 * and unmute it only if Airhand muted it.
 */
internal object Chimes {
    private val handler = Handler(Looper.getMainLooper())
    private var mutedByUs = false
    private var audio: AudioManager? = null
    private val unmute = Runnable {
        if (mutedByUs) runCatching {
            audio?.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0)
        }
        mutedByUs = false
    }

    fun hush(context: Context) {
        if (Looper.myLooper() == Looper.getMainLooper()) now(context) else handler.post { now(context) }
    }

    private fun now(context: Context) {
        run {
            val manager = audio ?: (context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.also { audio = it }
                ?: return@run
            if (!mutedByUs && !manager.isStreamMute(AudioManager.STREAM_NOTIFICATION)) runCatching {
                manager.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0)
                mutedByUs = true
            }
            handler.removeCallbacks(unmute)
            handler.postDelayed(unmute, 1_500)
        }
    }
}
