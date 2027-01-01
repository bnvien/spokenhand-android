package dev.airhand.phone

/** Only settled owner turns. No listing, planner output or guessed preference enters this list. */
internal data class ComparisonUpdates(val turns: List<String> = emptyList()) {
    fun append(words: String): ComparisonUpdates? {
        val turn = words.trim()
        if (words.length > 400 || turn.isEmpty() || words.any(Char::isISOControl)) return null
        // Keep the existing local shortcut for resuming an unchanged search.
        if (resume.matches(turn)) return this
        // Never silently discard an earlier constraint to fit a new turn.
        if (turns.size >= 6 || turns.sumOf { it.length } + turn.length > 900) return null
        return ComparisonUpdates(turns + turn)
    }

    companion object {
        private val resume = Regex("""(?i)(?:please\s+)?keep\s+looking(?:,?\s+please)?[.!?]?""")
    }
}
