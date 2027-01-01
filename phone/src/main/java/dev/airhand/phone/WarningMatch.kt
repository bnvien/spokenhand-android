package dev.airhand.phone

import java.text.Normalizer

/** What a warning must say: Airhand's own words for the action and the recipient as the screen shows it. */
internal class WantedWarning(val fixed: List<String>, val recipient: List<String>, val spelled: List<String> = emptyList()) {
    /** Words of three letters or more carry the action; shorter ones ("a", "to") may change in speech. */
    val action = fixed.filter { it.length >= 3 }
    /** A purchase, post, delete or other final action: what the whole phrase says ([SpokenFacts]). */
    var facts: SpokenFacts.Wanted? = null
        private set

    companion object {
        /** Splits Airhand's own announcement at its lead ([SpokenFinal.LEADS]); no lead means every word is fixed. */
        fun of(phrase: String): WantedWarning {
            for (lead in SpokenFinal.LEADS) {
                if (!phrase.startsWith(lead)) continue
                val name = phrase.substring(lead.length)
                val recipient = SoundMatch.tokens(name)
                if (recipient.isNotEmpty()) return WantedWarning(SoundMatch.tokens(lead), recipient, SoundMatch.tokens(name, folded = false))
            }
            return WantedWarning(SoundMatch.tokens(phrase), emptyList()).also { it.facts = SpokenFacts.wanted(phrase) }
        }
    }
}

/** How close the heard recipient must be. Data, not code: tuned on lab 5586 with GPT Live's own voice. */
internal data class MatchSettings(
    /** Whole-recipient sound distance when the phone's recogniser is the only witness. Zero: the same letters
     *  only (accents, digits and word breaks aside). Lab 5586: any tolerance let a one-sound-different name pass. */
    val spanLimit: Double = 0.0,
    /** The worst single recipient word, same case. */
    val wordLimit: Double = 0.0,
    /** With the provider's transcript naming the recipient exactly: whole-recipient distance. */
    val witnessSpanLimit: Double = 0.6,
    /** With that transcript: the worst single word. */
    val witnessWordLimit: Double = 1.0,
    /** The recipient begins within this many words after the action's first word. */
    val follow: Int = 2,
    /** The action's other words lie within this many words of the recipient, on either side. */
    val window: Int = 4
)

/** The best recipient span found in what the phone's recogniser heard. Token indices are into [SoundMatch.flat]. */
internal class SpanMatch(val first: Int, val last: Int, val end: Int, val distance: Double, val worstWord: Double,
                         /** The same letters as the recipient, ignoring accents and word breaks. */
                         val letters: Boolean = false)

/**
 * Compares what the recogniser heard with the wanted warning by sound, not spelling. The action words must be heard
 * exactly; the recipient is compared as a sound skeleton (letters folded, digits read as English words, vowel runs
 * and alike consonants merged), because an on-device English recogniser writes an unfamiliar name its own way.
 */
internal object SoundMatch {
    private val special = mapOf('đ' to "d", 'ł' to "l", 'ø' to "o", 'æ' to "ae", 'œ' to "oe", 'ß' to "ss", 'þ' to "th",
        'ð' to "d", 'ı' to "i")
    private val ones = ("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen " +
        "sixteen seventeen eighteen nineteen").split(' ')
    private val tens = "_ _ twenty thirty forty fifty sixty seventy eighty ninety".split(' ')
    private val ordinals = mapOf("one" to "first", "two" to "second", "three" to "third", "five" to "fifth",
        "eight" to "eighth", "nine" to "ninth", "twelve" to "twelfth")
    // An ordinal suffix only when the word ends there; other letters after digits start a new spoken word ("7weed").
    private val numberRegex = Regex("""(\d+)((?:st|nd|rd|th)(?!\p{L}))?""")
    private val separators = Regex("""[^\p{L}\p{N}]+""")

    private fun number(n: Long): String = when {
        n < 20 -> ones[n.toInt()]
        n < 100 -> tens[(n / 10).toInt()] + if (n % 10 == 0L) "" else " " + ones[(n % 10).toInt()]
        else -> n.toString().map { ones[it - '0'] }.joinToString(" ")
    }

    private fun ordinal(words: String): String {
        val parts = words.split(' ')
        val last = parts.last()
        val o = ordinals[last] ?: if (last.endsWith("y")) last.dropLast(1) + "ieth" else last + "th"
        return (parts.dropLast(1) + o).joinToString(" ")
    }

    /** Lower case without accents: what an English recogniser can write. */
    fun fold(text: String): String = buildString {
        for (ch in Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)) {
            if (Character.getType(ch) == Character.NON_SPACING_MARK.toInt()) continue
            append(special[ch] ?: ch.toString())
        }
    }

    /** Words as spoken: digits become English words ("3rd" is "third"), symbols are dropped. Accents are kept
     *  unless [folded]: a provider transcript keeps the spelling it was given. */
    fun tokens(text: String, folded: Boolean = true): List<String> {
        val base = if (folded) fold(text) else Normalizer.normalize(text.lowercase(), Normalizer.Form.NFC)
        val spoken = numberRegex.replace(base) { m ->
            val n = m.groupValues[1].take(9).toLongOrNull() ?: return@replace " "
            val words = number(n)
            " " + (if (m.groupValues[2].isNotEmpty()) ordinal(words) else words) + " "
        }
        return spoken.split(separators).filter { it.isNotEmpty() }
    }

    private val digraphs = listOf("tch" to "j", "sch" to "s", "ph" to "f", "ck" to "k", "qu" to "kw", "x" to "ks",
        "sh" to "s", "ch" to "j", "zh" to "j", "th" to "t", "dh" to "d", "kh" to "k", "gh" to "g", "bh" to "b",
        "wh" to "w", "ng" to "n")
    private val silentH = Regex("""h(?![aeiouy])""")
    private val nonLetter = Regex("""[^a-z]""")
    private const val VOWELS = "aeiou"
    private val vowelOf = mapOf('a' to 'a', 'e' to 'e', 'i' to 'i', 'y' to 'i', 'o' to 'o', 'u' to 'u', 'w' to 'u')
    private val consonantOf = mapOf('h' to 'h', 'b' to 'b', 'p' to 'p', 'd' to 'd', 't' to 't', 'g' to 'g', 'k' to 'k',
        'c' to 'k', 'q' to 'k', 'j' to 'j', 's' to 's', 'z' to 'z', 'f' to 'f', 'v' to 'v', 'm' to 'm', 'n' to 'n',
        'l' to 'l', 'r' to 'r')
    /** Consonants that sound alike (voicing or place): substituting one costs half. */
    private val near = listOf("bp", "dt", "gk", "sz", "fv", "mn", "jzs", "lr")

    /** Sound skeleton of folded words: digraphs to one sound, an h only before a vowel, each vowel run to its first vowel. */
    fun key(words: List<String>): String = buildString {
        for (word in words) {
            var w = word.replace(nonLetter, "")
            for ((from, to) in digraphs) w = w.replace(from, to)
            w = w.replace(silentH, "")
            var last: Char? = null
            for (ch in w) {
                val c = vowelOf[ch] ?: consonantOf[ch] ?: continue
                if (last != null && (last == c || c in VOWELS && last in VOWELS)) continue
                append(c)
                last = c
            }
        }
    }

    private fun cost(x: Char, y: Char) = when {
        x == y -> 0.0
        x in VOWELS && y in VOWELS -> 0.4
        x == 'h' || y == 'h' -> 0.7
        near.any { x in it && y in it } -> 0.5
        else -> 1.0
    }

    private fun indel(x: Char) = if (x in VOWELS || x == 'h') 0.5 else 1.0
    fun size(key: String) = key.sumOf { indel(it) }

    /** Weighted edit distance from [heard] to [wanted], over the wanted size; and the worst wanted word's own share. */
    fun distance(heard: String, words: List<String>): Pair<Double, Double> {
        val keys = words.map { key(listOf(it)) }
        val target = keys.joinToString("")
        val owner = keys.flatMapIndexed { i, k -> List(k.length) { i } }
        val n = heard.length
        val m = target.length
        val d = Array(n + 1) { DoubleArray(m + 1) { Double.MAX_VALUE } }
        d[0][0] = 0.0
        for (i in 0..n) for (j in 0..m) {
            if (i > 0) d[i][j] = minOf(d[i][j], d[i - 1][j] + indel(heard[i - 1]))
            if (j > 0) d[i][j] = minOf(d[i][j], d[i][j - 1] + indel(target[j - 1]))
            if (i > 0 && j > 0) d[i][j] = minOf(d[i][j], d[i - 1][j - 1] + cost(heard[i - 1], target[j - 1]))
        }
        // Charge each edit to the wanted word it touches; extra heard sounds go to the nearest one.
        val share = DoubleArray(keys.size)
        var i = n
        var j = m
        while (i > 0 || j > 0) {
            if (i > 0 && j > 0 && Math.abs(d[i][j] - (d[i - 1][j - 1] + cost(heard[i - 1], target[j - 1]))) < 1e-9) {
                share[owner[j - 1]] += cost(heard[i - 1], target[j - 1]); i--; j--
            } else if (j > 0 && Math.abs(d[i][j] - (d[i][j - 1] + indel(target[j - 1]))) < 1e-9) {
                share[owner[j - 1]] += indel(target[j - 1]); j--
            } else {
                if (m > 0) share[owner[(j - 1).coerceIn(0, m - 1)]] += indel(heard[i - 1])
                i--
            }
        }
        val whole = d[n][m] / maxOf(1.0, size(target))
        val worst = keys.indices.maxOfOrNull { share[it] / maxOf(1.0, size(keys[it])) } ?: 0.0
        return whole to worst
    }

    /** The heard words as spoken tokens, each with the index of the heard word it came from. */
    fun flat(heard: List<HeardWord>): List<Pair<String, Int>> =
        heard.flatMapIndexed { i, w -> tokens(w.text.ifEmpty { w.formatted }).map { it to i } }

    /**
     * The closest recipient span with every action word heard exactly around it: the action's first word before it
     * (within [MatchSettings.follow] words after the fixed words' own length), the rest on either side. Null when
     * no span has the action words. [SpanMatch.end] is the token where the evidence ends.
     */
    fun best(wanted: WantedWarning, toks: List<String>, settings: MatchSettings): SpanMatch? {
        if (wanted.recipient.isEmpty()) {
            val n = wanted.fixed.size
            if (n == 0) return null
            for (from in 0..toks.size - n) if ((0 until n).all { toks[from + it] == wanted.fixed[it] })
                return SpanMatch(from, from + n - 1, from + n - 1, 0.0, 0.0, true)
            return null
        }
        val action = wanted.action
        val reach = wanted.fixed.size + settings.follow
        var best: SpanMatch? = null
        for (i in toks.indices) {
            val lead = action.firstOrNull()
            if (lead != null && toks.subList(maxOf(0, i - reach), i).none { it == lead }) continue
            for (k in i until minOf(toks.size, i + wanted.recipient.size + 3)) {
                if (toks[k] in action) break
                val before = toks.subList(maxOf(0, i - reach - settings.window), i)
                val afterRange = (k + 1) until minOf(toks.size, k + 1 + settings.window)
                var end = k
                val all = action.all { word ->
                    if (word in before) true
                    else afterRange.firstOrNull { toks[it] == word }?.also { end = maxOf(end, it) } != null
                }
                if (!all) continue
                val (whole, worst) = distance(key(toks.subList(i, k + 1)), wanted.recipient)
                val letters = toks.subList(i, k + 1).joinToString("") == wanted.recipient.joinToString("")
                if (best == null || letters && !best.letters || letters == best.letters &&
                    (whole < best.distance || whole == best.distance && worst < best.worstWord))
                    best = SpanMatch(i, k, end, whole, worst, letters)
            }
        }
        return best
    }

    /** The phone's own recogniser alone is enough. */
    fun strict(m: SpanMatch, s: MatchSettings) = m.letters || s.spanLimit > 0 && m.distance <= s.spanLimit && m.worstWord <= s.wordLimit
    /** Enough when the provider's transcript names the recipient exactly. */
    fun witnessed(m: SpanMatch, s: MatchSettings) = m.distance <= s.witnessSpanLimit && m.worstWord <= s.witnessWordLimit

    /** The transcript announces the recipient word for word, accents kept: right behind the action, so the text of a message never counts. */
    fun captionNames(wanted: WantedWarning, captionWords: List<String>): Boolean {
        val lead = wanted.fixed + wanted.spelled
        return wanted.spelled.isNotEmpty() && captionWords.windowed(lead.size).any { it == lead }
    }

    /** One sentence of the transcript is the action and the recipient and nothing else: no longer name, no "not". Accents,
     *  word breaks and punctuation inside a name do not matter. Asked once the voice has ended, so the last sentence needs no full stop. */
    fun announces(wanted: WantedWarning, caption: String): Boolean {
        if (wanted.recipient.isEmpty()) return false
        val text = fold(caption)
        val lead = (wanted.fixed + wanted.recipient).joinToString("")
        val starts = listOf(0) + text.indices.filter { text[it] in ".,!?…:\n" }.map { it + 1 }
        // A full stop can stand in a name too ("J. Smith"), so each one may be the end.
        val ends = text.indices.filter { text[it] in ".!…" } + text.length
        return starts.any { from -> ends.any { it > from && tokens(text.substring(from, it)).joinToString("") == lead } }
    }

    /** The heard word that holds the last action word, when the recogniser wrote them all in order. */
    fun actionAt(wanted: WantedWarning, heard: List<Pair<String, Int>>): Int? {
        var at = -1
        for (word in wanted.action) at = (at + 1 until heard.size).firstOrNull { heard[it].first == word } ?: return null
        return heard.getOrNull(at)?.second
    }
}
