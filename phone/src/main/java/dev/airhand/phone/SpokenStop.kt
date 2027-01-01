package dev.airhand.phone

import java.text.Normalizer

/**
 * What counts as a spoken stop while a final action's warning or its Stop window is open: any
 * sentence with "stop" or "cancel" in it, such as "No, stop". Outside that window only the bare word does
 * ([LiveVoiceTurns.brake]) and the voice model reads the rest.
 *
 * Two uses of the word are not a stop: a negated one ("don't stop"), and the warning's own words picked up by the
 * microphone. Where that cannot be told apart, it is a stop: a needless stop costs a repeat, a missed one a message sent.
 */
internal object SpokenStop {
    private val STOPS = setOf("stop", "cancel")
    private val NEGATORS = setOf("not", "never", "dont", "cannot", "cant", "wont", "wouldnt", "shouldnt", "didnt", "doesnt", "without")
    /** Words that may stand between the negation and its verb: "don't ever stop", "not going to cancel". */
    private val BETWEEN = setOf("you", "ever", "going", "to", "want", "need", "have")
    /** How many words on either side are compared with the warning. */
    private const val NEAR = 6

    private val apostrophes = Regex("['\u2019`]")
    private val separators = Regex("""[^\p{L}\p{N}]+""")
    private fun words(text: String) = Normalizer.normalize(Languages.now.plain(text), Normalizer.Form.NFKC).lowercase()
        .replace(apostrophes, "").split(separators).filter { it.isNotEmpty() }

    /** The bare word, also with the assistant's name before or behind it. A name such as "Never" is no name in "Never stop". */
    fun alone(heard: String) = bare(heard) || named(heard).any(::bare)
    private fun bare(heard: String) = Route.words(Languages.now.plain(heard)) in STOPS
    private fun named(heard: String) = if (words(OwnName.given).lastOrNull() in NEGATORS) emptyList() else OwnName.bare(heard).map { it.rest }

    /** [heard] is the owner's sentence so far, [warning] what Airhand itself is saying aloud. [begun]: "stop" may also be the start of
     *  a longer word of the warning, for a listener that hears sounds before whole words ([StopEar]). */
    fun heard(heard: String, warning: String, begun: Boolean = false): Boolean {
        val said = words(heard)
        // The bare word always stops, whatever the warning says.
        if (said.size == 1) return said[0] in STOPS
        if (alone(heard)) return true
        val own = words(warning)
        return said.indices.any { said[it] in STOPS && !negated(said, it) && !echo(said, it, own, begun) }
    }

    /** The warning itself says such a word, or one that begins like it, such as a name. */
    fun within(warning: String) = words(warning).any { word -> STOPS.any(word::startsWith) }

    /** Nothing follows the stop: the sentence asks for no more than that. */
    fun last(heard: String) = words(heard).lastOrNull() in STOPS || named(heard).any { words(it).lastOrNull() in STOPS }

    private fun negated(said: List<String>, at: Int): Boolean {
        var i = at - 1
        while (i >= 0 && said[i] in BETWEEN) i--
        return i >= 0 && said[i] in NEGATORS
    }

    /** The word stands where the warning has it: next to the same neighbour, among the same words. */
    private fun echo(said: List<String>, at: Int, own: List<String>, begun: Boolean) = own.indices.any { p ->
        if (own[p] != said[at] && !(begun && own[p].startsWith(said[at]))) return@any false
        val before = said.subList(maxOf(0, at - NEAR), at)
        val after = said.subList(at + 1, minOf(said.size, at + 1 + NEAR))
        val ownBefore = own.subList(maxOf(0, p - NEAR), p)
        val ownAfter = own.subList(p + 1, minOf(own.size, p + 1 + NEAR))
        // The start of the warning, word for word: "Deleting stop" of "Deleting Stop signs list."
        if (at > 0 && at == p && before == ownBefore) return@any true
        val beside = before.isNotEmpty() && before.last() == ownBefore.lastOrNull() ||
            after.isNotEmpty() && after.first() == ownAfter.firstOrNull()
        beside && common(before, ownBefore) + common(after, ownAfter) >= 2
    }

    /** How many words two short lists share in the same order. */
    private fun common(a: List<String>, b: List<String>): Int {
        val best = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices) for (j in b.indices)
            best[i + 1][j + 1] = if (a[i] == b[j]) best[i][j] + 1 else maxOf(best[i][j + 1], best[i + 1][j])
        return best[a.size][b.size]
    }
}
