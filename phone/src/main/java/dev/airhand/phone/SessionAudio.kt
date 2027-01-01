package dev.airhand.phone

import android.media.AudioManager

/** Whether the phone is in a call. No call log or phone permission. */
internal object SessionAudio {
    fun inCall(mode: Int) = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION ||
        mode == AudioManager.MODE_CALL_SCREENING || mode == AudioManager.MODE_CALL_REDIRECT ||
        mode == AudioManager.MODE_COMMUNICATION_REDIRECT
}
