package dev.airhand.phone

/**
 * What the owner hears before a final action that is not a message or a call: the planner's own words for its
 * commit step (what it is about to do) and, when it named one, what the step acts on. The phone does not classify
 * the action. Every final action gets the same spoken warning, Stop window and Stop.
 */
internal object FinalWarning {
    /** At most this many characters are spoken, so the Stop window comes promptly. */
    private const val LIMIT = 160

    fun words(step: Decision, fallback: String = ""): String {
        val what = step.note.trim().trimEnd('.', '…', ' ', ':')
        val target = step.recipient.trim().trimEnd('.', ' ')
        val sentence = when {
            what.isEmpty() -> target.ifEmpty { fallback.trim().trimEnd('.', ' ') }
            target.isEmpty() || Regex("""(?<![\p{L}\p{M}\p{N}])${Regex.escape(target)}(?![\p{L}\p{M}\p{N}])""", RegexOption.IGNORE_CASE).containsMatchIn(what) -> what
            else -> "$what: $target"
        }.ifEmpty { "Taking the final step" }
        val spoken = if (sentence.length <= LIMIT) sentence else sentence.take(LIMIT).substringBeforeLast(' ') + "…"
        return if (spoken.endsWith("…")) spoken else "$spoken."
    }
}
