package dev.airhand.phone

internal class FieldContents private constructor(private val drafts: MutableList<Own>) {
    constructor() : this(mutableListOf())

    /** The session shares ownership of whole drafts across runs. */
    class Drafts {
        private val values = mutableListOf<Own>()
        fun newFields() = FieldContents(values)
    }

    /** [whole]: Airhand wrote the whole value, into an empty field or over its own text, not after the owner's. */
    private class Own(window: RawWindow, field: RawNode, val value: String, val whole: Boolean) {
        private val app = window.app
        private val windowId = window.id
        private val key = field.key
        private val id = field.id
        private val role = field.role
        private val hint = field.hint
        fun matches(window: RawWindow, field: RawNode) = window.app == app && window.id == windowId &&
            field.key == key && field.id == id && field.role == role && field.hint == hint
    }

    private val runOnly = mutableListOf<Own>()

    /** After a successful edit, when the field has been read back and holds exactly [value]. */
    @Synchronized fun typed(window: RawWindow, field: RawNode, value: String) = synchronized(drafts) {
        val fromEmpty = field.showingHint || field.text.isEmpty() || field.text == field.hint || mayRewrite(window, field)
        runOnly.removeAll { it.matches(window, field) }
        drafts.removeAll { it.matches(window, field) }
        val keep = if (field.key != null && fromEmpty) drafts else runOnly
        keep += Own(window, field, value, fromEmpty)
    }

    // Reading back an append proves the edit succeeded, but does not turn the
    // pre-existing prefix into our text. Require identity, not equal strings.
    fun mayRewrite(window: RawWindow, field: RawNode): Boolean = synchronized(drafts) {
        drafts.any { it.matches(window, field) && it.value == field.text }
    }

    /** The field holds exactly what Airhand wrote into it, in this run or as a kept draft, and all of it is Airhand's:
     * an append after the owner’s text still holds the owner’s text. */
    @Synchronized fun own(window: RawWindow, field: RawNode): Boolean =
        mayRewrite(window, field) || runOnly.any { it.whole && it.matches(window, field) && it.value == field.text }
}
