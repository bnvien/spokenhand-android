package dev.airhand.phone

/** ACTION_SET_TEXT replaces everything, even in an editor that autosaves before Save is tapped. */
internal object FieldEdit {
    fun sameValue(item: ScreenItem, actual: String, showingHint: Boolean) =
        !item.truncated && item.text == (if (showingHint || actual == item.hint) "" else actual)

    /** On focus the field offers all of its text to be replaced: every character is selected, and typing takes its place. */
    fun offersAll(item: ScreenItem, actual: String, start: Int, end: Int) =
        !item.secret && !item.truncated && actual.isNotEmpty() && start == 0 && end == actual.length

    /** A browser takes a lone line break from a keyboard for the Enter key, and in many web chats Enter sends the message. There it goes in with
     * the whole text, which presses nothing. */
    fun byKeyboard(text: String, web: () -> Boolean) = text != "\n" || !web()
}
