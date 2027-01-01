package dev.airhand.phone

internal object LocalDraft {
    /** Control and format characters and line separators: never in words that are shown, typed or sent on. */
    fun unsafeCharacter(ch: Char): Boolean = ch.isISOControl() || when (ch.category) {
        CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR -> true
        else -> false
    }
}
