package dev.airhand.phone

import android.service.voice.VoiceInteractionSession.*

/** Main thread. Keep only the time of the last accepted gesture, across Android session instances. */
internal class AssistantButton {
    enum class Action { IGNORE, START, END }

    private var last = -DUPLICATE_MS

    fun press(now: Long, unlocked: Boolean, live: Boolean, disabled: Int, source: Int): Action {
        if (!unlocked || source and (SHOW_SOURCE_ASSIST_GESTURE or SHOW_SOURCE_PUSH_TO_TALK) == 0 ||
            source and (SHOW_SOURCE_APPLICATION or SHOW_SOURCE_ACTIVITY or SHOW_SOURCE_NOTIFICATION) != 0 ||
            disabled and NO_CONTEXT != NO_CONTEXT) return Action.IGNORE
        // Two callbacks in less than a long press are one hold, even if the first already opened the mic.
        if (now - last < DUPLICATE_MS) return Action.IGNORE
        last = now
        return if (live) Action.END else Action.START
    }

    companion object {
        private const val DUPLICATE_MS = 300L

        // SHOW_WITH_ASSIST covers text, structure and content, including on Android 15 and 16.
        const val NO_CONTEXT = SHOW_WITH_ASSIST or SHOW_WITH_SCREENSHOT
    }
}

/** Setup checks saved choices before enabling the orb. A direct hold can arrive without that step. */
internal fun liveSetupIssue(controls: Boolean, mic: Boolean, mode: String?, share: Boolean,
                            planner: String? = null, saved: (KeySlot) -> Boolean): String? {
    if (!controls) return "Enable $APP_NAME controls in Permissions."
    if (!mic) return "Allow the microphone in Permissions."
    val choice = mode?.let { runCatching { Engines.choice(it, planner) }.getOrNull() }
        ?: return "Voice setup is unavailable."
    if (!share) return "Allow screen sharing in Permissions."
    EngineCopy.slots(choice).firstOrNull { !saved(it) }?.let { slot ->
        return "Save your ${slot.provider} key in Setup › AI Models."
    }
    return null
}
