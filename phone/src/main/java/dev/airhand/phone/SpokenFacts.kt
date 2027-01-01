package dev.airhand.phone

import java.math.BigDecimal

/**
 * What a warning without a recipient says ("Paying $31.50 to Lab Shop for two tickets"), whichever way the recogniser
 * writes it: amounts, times and dates as values, words by their letters without accents or word breaks, and small words
 * such as "the" left out ("from" and "to" stay: they say which way). Everything else must be there, in order, with nothing between: another amount, item, seller,
 * place or thing to delete does not match, and neither does a warning cut off before one.
 */
internal object SpokenFacts {
    /** [text] holds letters, or a value between angle brackets. [word] is the heard word it ends in. */
    internal class Part(val text: String, val word: Int, val value: BigDecimal? = null)

    /** [small] is false when a name in the phrase holds a small word itself ("The Garden Club"): then none may be missing. */
    class Wanted(internal val text: String, internal val small: Boolean, internal val parts: List<Part> = emptyList())

    private val SMALL = "a an the of your my our and at in on".split(' ').toSet()
    private val DOLLARS = setOf("dollar", "dollars", "buck", "bucks")
    private val CENTS = setOf("cent", "cents")
    private val SIGNS = mapOf("€" to "euros", "£" to "pounds", "¥" to "yen", "%" to "percent")
    /** Written short on a page, said in full. */
    private val UNITS = mapOf("mg" to "milligrams", "milligram" to "milligrams", "ml" to "milliliters", "milliliter" to "milliliters",
        "kg" to "kilograms", "kilogram" to "kilograms", "oz" to "ounces", "ounce" to "ounces", "lb" to "pounds", "lbs" to "pounds",
        "ct" to "count")
    /** How different one word may sound in [sounds], as a share of the wanted word. */
    private const val WORD_LIMIT = 0.25
    private val ONES = ("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen " +
        "sixteen seventeen eighteen nineteen").split(' ').withIndex().associate { (i, w) -> w to i }
    private val TENS = "twenty thirty forty fifty sixty seventy eighty ninety".split(' ').withIndex().associate { (i, w) -> w to (i + 2) * 10 }
    private val ORDINALS = ("first second third fourth fifth sixth seventh eighth ninth tenth eleventh twelfth thirteenth " +
        "fourteenth fifteenth sixteenth seventeenth eighteenth nineteenth twentieth").split(' ').withIndex().associate { (i, w) -> w to i + 1 } +
        ("thirtieth" to 30)
    private val SCALES = mapOf("hundred" to 100, "thousand" to 1000, "million" to 1_000_000)
    private val halfDay = Regex("""\b([ap])\.\s?m\b\.?""")
    private val piece = Regex("""(\d{1,2}):(\d{2})|(\d{1,3}(?:,\d{3})++|\d++)(\.\d++)?(?:st|nd|rd|th)?(?!\p{L})|\d++|[€£¥%]|\p{L}+(?:['’]\p{L}+)*""")
    /** "Cancelling" and "canceling" are one word. */
    private val doubled = Regex("""([aeiou][^aeiou]+[aeiou]l)l(ing|ed)$""")

    fun wanted(phrase: String): Wanted? {
        val names = Regex("""\p{L}+""").findAll(phrase).drop(1).any { it.value[0].isUpperCase() && it.value.lowercase() in SMALL }
        val parts = parts(listOf(phrase), !names)
        // An action alone, or a phrase of small words, says too little to be compared loosely.
        return if (parts.size < 2) null else Wanted(parts.joinToString("") { it.text }, !names, parts)
    }

    /** The first and last heard word of the wanted warning, or null. */
    fun find(wanted: Wanted, heard: List<String>): IntRange? {
        val parts = parts(heard, wanted.small)
        for (from in parts.indices) {
            var at = 0
            for (k in from until parts.size) {
                if (!wanted.text.startsWith(parts[k].text, at)) break
                at += parts[k].text.length
                if (at < wanted.text.length) continue
                // "39" with "99" after it is not the wanted 39.
                if (parts[k].value != null && parts.getOrNull(k + 1)?.value != null) break
                return parts[from].word..parts[k].word
            }
        }
        return null
    }

    /**
     * The same warning as the recogniser may write it: "seventeen oh six" as 17.6 or 176, "Harbor" as "harper". Only
     * for a reply whose own transcript already says the whole warning exactly ([find]). Every part must still be
     * heard, in order, with nothing between, and other amounts and counts must be equal.
     */
    fun sounds(wanted: Wanted, heard: List<String>): IntRange? {
        val said = parts(heard, wanted.small)
        val want = wanted.parts
        /** The last heard part of the match of want[i..] from said[k], or -1. */
        fun match(i: Int, k: Int): Int {
            if (i == want.size) return if (want.last().value != null && said.getOrNull(k)?.value != null) -1 else k - 1
            if (k >= said.size) return -1
            val value = want[i].value
            if (value != null) {
                if (said[k].text == want[i].text) match(i + 1, k + 1).let { if (it >= 0) return it }
                val cents = amount(value) ?: return -1
                val first = said[k].value?.toPlainString() ?: return -1
                if (first in cents) match(i + 1, k + 1).let { if (it >= 0) return it }
                val next = if (said.getOrNull(k + 1)?.text in setOf("oh", "o")) k + 2 else k + 1
                val second = said.getOrNull(next)?.value?.toPlainString() ?: return -1
                return if (first + second in cents) match(i + 1, next + 1) else -1
            }
            for ((w, h) in JOINS) {
                val a = want.subListOrNull(i, i + w) ?: continue
                val b = said.subListOrNull(k, k + h) ?: continue
                val whole = a.joinToString("") { it.text }
                val written = b.joinToString("") { it.text }
                // Joined words must have the same letters: otherwise a missing last word could hide in a longer one.
                if (whole == written || w == 1 && h == 1 && alike(whole, written)) match(i + w, k + h).let { if (it >= 0) return it }
            }
            return -1
        }
        for (from in said.indices) match(0, from).let { if (it >= 0) return said[from].word..said[it].word }
        return null
    }

    private val JOINS = listOf(1 to 1, 1 to 2, 2 to 1)

    /** Words only: a value never joins a word. */
    private fun List<Part>.subListOrNull(from: Int, to: Int) =
        if (to > size) null else subList(from, to).takeIf { all -> all.none { it.value != null } }

    /** What the recogniser writes for 14.05 besides 14.05 itself: 1405, 14.5 and 145. Never 14.50. Null for a whole number. */
    private fun amount(value: BigDecimal): Set<String>? {
        if (value.stripTrailingZeros().scale() !in 1..2) return null
        val (whole, cents) = value.setScale(2).toPlainString().split('.')
        return if (cents[0] == '0') setOf(whole + cents, whole + "." + cents[1], whole + cents[1]) else setOf(whole + cents)
    }

    private fun alike(wanted: String, heard: String): Boolean {
        if (wanted == heard) return true
        if (minOf(wanted.length, heard.length) < 3 || SoundMatch.key(listOf(wanted)).length < 3) return false
        return SoundMatch.distance(SoundMatch.key(listOf(heard)), listOf(wanted)).first <= WORD_LIMIT
    }

    private fun value(n: BigDecimal, word: Int) = Part("<" + n.stripTrailingZeros().toPlainString() + ">", word, n)

    private fun parts(words: List<String>, small: Boolean): List<Part> {
        val ends = ArrayList<Int>()
        val text = buildString { for (w in words) { append(w.lowercase()).append(' '); ends += length } }
        // Accents go after the split, so every position still belongs to its word.
        val raw = piece.findAll(halfDay.replace(text) { it.groupValues[1] + "m".padEnd(it.value.length - 1) }).map { m ->
            val word = ends.indexOfFirst { m.range.last < it }
            val (hour, minute, whole, fraction) = m.destructured
            when {
                hour.isNotEmpty() -> value(BigDecimal(if (minute == "00") hour else hour + minute), word)
                whole.isNotEmpty() -> value(BigDecimal(whole.replace(",", "") + fraction), word)
                m.value[0].isDigit() -> value(BigDecimal(m.value), word)
                else -> Part(SIGNS[m.value] ?: SoundMatch.fold(m.value).replace(Regex("['’]"), "").replace(doubled, "$1$2").let { UNITS[it] ?: it }, word)
            }
        }.toList()
        return times(money(numbers(raw))).filter { it.text != "oclock" && !(small && it.text in SMALL) }
    }

    /** "one hundred and twenty", "thirty-one" and "2 thousand" as one value. */
    private fun numbers(parts: List<Part>): List<Part> = buildList {
        var i = 0
        while (i < parts.size) {
            var total = 0L; var group = 0L; var last = -1; var k = i
            // What may still follow in the same number: 100 after "hundred", 10 after "twenty".
            var room = Long.MAX_VALUE
            while (k < parts.size) {
                val w = parts[k].text
                val digits = parts[k].value?.takeIf { k == i && it.scale() <= 0 && it.precision() <= 6 }?.toLong()
                val unit = digits ?: ONES[w]?.toLong() ?: TENS[w]?.toLong() ?: ORDINALS[w]?.toLong()
                val scale = SCALES[w]
                when {
                    unit != null && (last < 0 || unit in 1 until room) -> {
                        group += unit
                        room = if (w in TENS) 10 else 0
                        last = k
                        if (w in ORDINALS) { k++; break }
                    }
                    scale != null && last >= 0 && group > 0 -> {
                        if (scale == 100) { group *= 100; room = 100 } else { total += group * scale; group = 0; room = 1000 }
                        last = k
                    }
                    w == "and" && last >= 0 && parts[last].text in SCALES -> Unit
                    else -> break
                }
                k++
            }
            if (last < 0 || last == i && parts[i].value != null) add(parts[i++])
            else { add(value(BigDecimal(total + group), parts[last].word)); i = last + 1 }
        }
    }

    /** "31 dollars and 50 cents" is 31.50. Dollars are the usual case here, so their word and sign are both left out. */
    private fun money(parts: List<Part>): List<Part> = buildList {
        var i = 0
        while (i < parts.size) {
            val n = parts[i].value
            fun text(at: Int) = parts.getOrNull(at)?.text
            if (n != null && text(i + 1) in DOLLARS) {
                val c = if (text(i + 2) == "and") i + 3 else i + 2
                val cents = parts.getOrNull(c)?.value
                if (cents != null && text(c + 1) in CENTS) { add(value(n + cents.movePointLeft(2), parts[c + 1].word)); i = c + 2 }
                else { add(value(n, parts[i + 1].word)); i += 2 }
            } else if (n != null && text(i + 1) == "and" && parts.getOrNull(i + 2)?.value != null && text(i + 3) in CENTS) {
                // The lab recogniser wrote $31.05 as "31 and five cents".
                add(value(n + checkNotNull(parts[i + 2].value).movePointLeft(2), parts[i + 3].word)); i += 4
            } else if (n == null && text(i) in SIGNS.values && parts.getOrNull(i + 1)?.value != null) {
                // "€39" is said "39 euros".
                add(parts[i + 1]); add(Part(parts[i].text, parts[i + 1].word)); i += 2
            } else if (n != null && text(i + 1) in CENTS) { add(value(n.movePointLeft(2), parts[i + 1].word)); i += 2 }
            else add(parts[i++])
        }
    }

    /** "7 30 pm" is 7:30 pm, which is the value 730 as in "the 815 alarm". Only beside am or pm: elsewhere two numbers
     * stay two numbers. */
    private fun times(parts: List<Part>): List<Part> = buildList {
        for (part in parts) {
            if ((part.text == "am" || part.text == "pm") && isNotEmpty()) {
                val minute = last().value?.toPlainString()?.toIntOrNull()
                val hour = getOrNull(size - 2)?.value?.toPlainString()?.toIntOrNull()
                val word = last().word
                if (minute != null && minute in 10..59 && hour != null && hour in 1..12) {
                    removeAt(size - 1); removeAt(size - 1); add(value(BigDecimal(hour * 100 + minute), word))
                } else if (minute != null && minute in 100..1200 && minute % 100 == 0) {
                    removeAt(size - 1); add(value(BigDecimal(minute / 100), word))
                }
            }
            add(part)
        }
    }
}
