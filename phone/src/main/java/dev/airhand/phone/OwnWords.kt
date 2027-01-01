package dev.airhand.phone

/**
 * Setup › Shortcuts › In your own words: what the decision model recognizes and the phone then does by itself ([QuickChoice], [LocalMoves]). Each
 * move of its list has its word here, so the page can neither leave one out nor name one that is not there (OwnWordsTest).
 */
internal object OwnWords {
    const val TITLE = "In your own words"
    const val ABOUT = "Say these any way you like. The decision model recognizes them, and your phone does them right away. If it isn't sure, the planner takes over."

    class Row(val title: String, vararg moves: Pair<String, String>) {
        val moves = moves.toMap()
        /** A move without a word of its own goes with the others of its row. */
        val words = moves.map { it.second }.filter { it.isNotEmpty() }.joinToString(", ")
    }

    val ROWS = listOf(
        Row("Open an app", "open_app" to "By its name"),
        Row("Get around", "home" to "Home", "back" to "back", "recents" to "recent apps", "notifications" to "notifications"),
        Row("Scroll", "scroll_up" to "Up", "scroll_down" to "down", "scroll_left" to "left", "scroll_right" to "right", "to_top" to "", "to_bottom" to ""),
        Row("What's open", "next" to "Next", "previous" to "previous", "close" to "close", "repeat" to "repeat the last move"),
        Row("Music and video", "play" to "Play", "pause" to "pause", "next_track" to "next song", "previous_track" to "previous song"),
        Row("Volume", "volume_up" to "Up", "volume_down" to "down", "volume_max" to "maximum", "mute" to "mute"),
        Row("Brightness", "bright_up" to "Up", "bright_down" to "down"),
        Row("Flashlight", "flash_on" to "On", "flash_off" to "off"),
        Row("Zoom", "zoom_in" to "In", "zoom_out" to "out"),
        Row("Phone", "screenshot" to "Take a screenshot", "lock" to "lock the phone"),
        Row("Pages of Android's settings", "settings:about" to "About phone", "settings:accessibility" to "Accessibility", "settings:airplane" to "Airplane mode",
            "settings:alarms" to "Alarms", "settings:apps" to "Apps", "settings:battery" to "Battery", "settings:date" to "Date and time", "settings:display" to "Display",
            "settings:language" to "Language", "settings:location" to "Location", "settings:network" to "Network", "settings:nfc" to "NFC", "settings:sound" to "Sound",
            "settings:storage" to "Storage", "settings:timers" to "Timers", "settings:wifi" to "Wi-Fi"))
}
