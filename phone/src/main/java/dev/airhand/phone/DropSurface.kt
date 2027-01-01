package dev.airhand.phone

/** Why a drag was not made, in words for the owner, and the box its finger stays in. */
internal object DropSurface {
    enum class Block(val reason: String) {
        SOURCE("The item changed or is no longer visible."),
        WINDOW("The active window changed."),
        DISPLAY("The screen layout changed."),
        TARGET("The drop target changed."),
        OCCUPIED("Another control covers the drop spot."),
        INTERRUPTED("The action was interrupted."),
        ANDROID("Android declined the gesture.")
    }

    data class Box(val l: Int, val t: Int, val r: Int, val b: Int) {
        fun contains(x: Int, y: Int, dx: Int = 0, dy: Int = 0) =
            x >= l - dx && x < r + dx && y >= t - dy && y < b + dy
    }
}
