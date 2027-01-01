package dev.airhand.phone

/** What the planner reads of one contact's numbers or email addresses. Pure, so it can be tested without a phone. */
internal object ContactDetails {
    /** How many of one contact's numbers, and how many of its addresses, an answer holds. */
    const val MOST = 10

    /** A saved entry: what it is called ("mobile", "work") and the number or address. */
    data class Entry(val kind: String, val value: String)

    /** The uncut lookup must identify just one person and one plain number. Never infer either from the report. */
    class Match(val name: String, val number: String)

    private val WORD = Regex("""[\p{L}\p{M}\p{N}]+""")
    private fun words(name: String) = WORD.findAll(java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFC).lowercase())
        .map { it.value }.toSet()

    fun match(query: String, count: Int, name: String, numbers: List<Entry>): Match? {
        if (count != 1 || name.any(LocalDraft::unsafeCharacter)) return null
        val sought = words(query)
        if (sought.isEmpty() || !words(name).containsAll(sought)) return null
        // Compare against the fullest spelling. Two different country codes can both match the same local digits.
        val value = numbers.maxByOrNull { it.value.count(Char::isDigit) }?.value ?: return null
        if (!PLAIN.matches(value) || numbers.any { !same(value, it.value) }) return null
        val digits = value.filter { it.isDigit() || it == '+' }
        return Match(name.trim(), digits).takeIf { digits.count(Char::isDigit) in 2..20 }
    }

    /** Without doubles, as a contact kept in several accounts has them. The first entry keeps its name. */
    fun distinct(entries: List<Entry>): List<Entry> = entries.fold(emptyList()) { kept, entry ->
        if (kept.any { same(it.value, entry.value) }) kept else kept + entry }

    /** The same number however it is written, also with and without its country code. Short numbers, and any with letters or a
     *  pause in them, must be written the same. */
    fun same(a: String, b: String): Boolean {
        if (a.equals(b, ignoreCase = true)) return true
        val (one, two) = listOf(a, b).map { number(it) ?: return false }
        return one == two || minOf(one.length, two.length) >= 9 && (one.endsWith(two) || two.endsWith(one))
    }

    private val PLAIN = Regex("""\+?[\d ()./\u00a0\u2010-\u2015-]+""")
    private fun number(value: String) = value.takeIf(PLAIN::matches)?.filter(Char::isDigit)?.trimStart('0')?.takeIf { it.length >= 5 }

    /** Every entry as "mobile 555-0142". When there are too many it ends with how many are left out. */
    fun lines(entries: List<Entry>, one: String, more: String): List<String> {
        val all = distinct(entries)
        val left = all.size - MOST
        return all.take(MOST).map { "${it.kind} ${it.value}" } +
            if (left > 0) listOf("$left more ${if (left == 1) one else more} left out") else emptyList()
    }
}
