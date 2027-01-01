package dev.airhand.phone

/** Only the unfinished exchange. Unlike SessionThread this carries no past tasks, outcomes, plans or screen notes.
 * A voice answer may start a new run. Only an outstanding question connects that run to its predecessor. */
internal data class ReviewExchange private constructor(
    private val lines: List<Line>, private val overflow: Boolean = false
) {
    private data class Line(val role: String, val text: String)

    constructor() : this(emptyList())

    fun owner(words: String) = add(Line("owner", words))
    fun owners(words: List<String>) = words.fold(this) { exchange, word -> exchange.owner(word) }
    fun ask(question: String) = add(Line("untrusted_question", question))

    /** Private requests omit the session thread. Keep the unfinished question and answer available to the planner. */
    fun clarification(): String? = if (lines.none { it.role == "untrusted_question" }) null else
        runCatching { EngineJson.write(wire()) }.getOrNull()

    /**
     * Whether these are the owner's own words in this exchange: a run of them, in order, that may go on from one of their turns to
     * the next. The live transcript cuts a request in pieces and sets its commas and spaces oddly, so only the words count. What
     * stands between two turns, such as a question of the planner, is never the owner's.
     */
    fun said(words: String): Boolean {
        val wanted = words(words)
        val sought = joined(wanted)
        if (sought.isEmpty()) return false
        val turns = wire().mapNotNull { it["owner"] }.map(::words)
        // A whole turn counts however short it is, such as the "yes" to a question.
        if (turns.any { joined(it) == sought }) return true
        if (wanted.size < 2 || sought.length < FRAGMENT) return false
        val all = turns.flatten()
        return all.indices.any { start ->
            val run = StringBuilder()
            var next = start
            while (next < all.size && run.length < sought.length) link(run, all[next++])
            run.contentEquals(sought)
        }
    }

    private fun add(line: Line): ReviewExchange = when {
        overflow -> this
        lines.size >= 64 -> ReviewExchange(emptyList(), true)
        else -> ReviewExchange(lines + line)
    }

    // Never silently drop a correction, substitute a model hand-off for a missing transcript, or use a suffix alone.
    fun wire(): List<Map<String, String>> {
        check(!overflow)
        val entries = lines.map { mapOf(it.role to it.text) }
        check(EngineJson.write(entries).toByteArray().size <= BYTES)
        return entries
    }

    private companion object {
        /** Five texts as long as a request may be, in a script of three bytes a letter. */
        const val BYTES = 16 * ChatScreen.MOST
        /** A shorter part of a turn, such as "of the", says nothing. */
        const val FRAGMENT = 8
        val gap = Regex("[^\\p{L}\\p{M}\\p{N}]+")
        fun words(text: String) = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFC).lowercase(java.util.Locale.ROOT)
            .split(gap).filter { it.isNotEmpty() }
        /** "SpokenHand" is "spoken hand", but 12.50 is never 1250. */
        fun link(run: StringBuilder, word: String) {
            if (run.isNotEmpty() && run.last().isDigit() && word.first().isDigit()) run.append(' ')
            run.append(word)
        }
        fun joined(words: List<String>) = StringBuilder().also { run -> words.forEach { link(run, it) } }.toString()
    }
}
