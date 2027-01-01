package dev.airhand.phone

/** The existing Airhand colors. Every pair that carries text or a control is checked in LiveLookTest. */
internal object LiveLook {
    const val PINE = 0xFF0B3B36.toInt()
    /** The running icon's ring: green while on, orange while paused. */
    const val ON = 0xFF22C55E.toInt()
    const val PAUSED = 0xFFFF9F43.toInt()
    /** Inactive ring, the same grey as the floating button's ring. */
    const val OFF = 0xFF9CA3AF.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()
    const val SOFT = 0xFFCDF6E3.toInt()
    const val MINT = 0xFFC6F7DE.toInt()
    const val PEACH = 0xFFFFDED2.toInt()
    const val INK = 0xFF133A34.toInt()
    const val PAPER = 0xFFF1F7F3.toInt()
    /** The ring around what is opened next while an app is mapped, and the button in its line with its words. */
    const val RING = 0xFF0B7A64.toInt()
    const val CHIP = 0xFF0B1412.toInt()
    const val CHIP_BUTTON = 0xFF1F5A4E.toInt()
    const val CHIP_WORDS = 0xFFD3F7E6.toInt()
    const val QUIET = 0xFF41605B.toInt()
    /** Lines and the pointer, always with a white edge outside and a pine edge inside. */
    const val ACCENT = 0xFF25D69C.toInt()
    /** The light line of the mark. Keeps the dark pill visible over a dark app. */
    const val EDGE = 0xFFB8F5DB.toInt()

    fun alpha(color: Int, amount: Float) = (color and 0xFFFFFF) or
        (((color ushr 24) * amount.coerceIn(0f, 1f)).toInt() shl 24)
}
