package dev.airhand.phone

import android.Manifest

/**
 * Everything the owner can allow, in the order of Setup › Permissions. That page and the count of what is
 * [Missing] both go through this list. [use]: what stands below its name while it is not allowed. [needed]: without it nothing works.
 * [permission]: the one that Android asks for in a window of its own.
 */
internal enum class Grant(val title: String, val icon: Int, val use: String = "", val needed: Boolean = false, val permission: String? = null) {
    CONTROLS("$APP_NAME controls", R.drawable.setup_access, needed = true),
    MICROPHONE("Microphone", R.drawable.setup_mic, "Allow live audio to OpenAI", needed = true, permission = Manifest.permission.RECORD_AUDIO),
    CAMERA("Camera", R.drawable.chat_camera, "Optional · Lets $APP_NAME see through your camera", permission = Manifest.permission.CAMERA),
    // Contacts is asked for here, with the other permissions, not on the Memory page.
    CONTACTS("Contacts", R.drawable.setup_memory, "Lets the AI look up the people you name", permission = Manifest.permission.READ_CONTACTS),
    // Direct calls, which the owner grants here by hand.
    PHONE_CALLS("Phone calls", R.drawable.setup_person, "Optional · Place a call without the dial pad, after the spoken warning", permission = Manifest.permission.CALL_PHONE),
    NOTIFICATIONS("Notifications", R.drawable.setup_voice, "Optional · Tells you when an answer in the chat is ready"),
    BRIGHTNESS("Brightness", R.drawable.setup_screen, "Optional · Lets $APP_NAME change the screen brightness"),
    MEDIA("Media controls", R.drawable.setup_voice, "Optional · Play and pause when controls are hidden"),
    ASSISTANT("Default assistant", R.drawable.setup_power, "Use $APP_NAME with the power button"),
    READ_NOTIFICATIONS("Read notifications", R.drawable.setup_voice),
    SCREEN("Screen sharing", R.drawable.setup_screen, needed = true)
}
