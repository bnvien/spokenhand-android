package dev.airhand.phone

/**
 * The words Android says for an answer: the answer as shown, cut to its first one or two sentences, with
 * signs, units and symbols spelled out so speech reads them as the screen means them. Nothing is added except
 * "The rest is on screen." Only [AgentResult.spoken] reaches here, which only a confirmed answer carries.
 */
internal object SpokenAnswer {
    const val REST = "The rest is on screen."
    private const val MAX_CHARS = 220

    fun words(answer: String): String? {
        val shown = ChatText.of(answer).text.replace('\n', ' ').trim()
        if (shown.isEmpty() || shown.any(LocalDraft::unsafeCharacter)) return null
        val sentences = sentences(shown)
        var kept = sentences.take(2)
        while (kept.size > 1 && kept.joinToString(" ").length > MAX_CHARS) kept = kept.dropLast(1)
        var text = kept.joinToString(" ")
        val cut = kept.size < sentences.size || text.length > MAX_CHARS
        if (text.length > MAX_CHARS) {
            // A number is said whole or not at all: "202 555 0142" never becomes "202 555".
            val words = text.take(MAX_CHARS + 1).split(' ').dropLast(1).toMutableList()
            while (words.isNotEmpty() && words.last().any(Char::isDigit)) words.removeAt(words.lastIndex)
            text = words.joinToString(" ").trimEnd(',', ';', ':', '-', '–') + "."
        }
        return read(text) + if (cut) " $REST" else ""
    }

    /** Ends at ., ! or ? followed by a space, except after a.m./p.m., common titles and single initials. */
    fun sentences(text: String): List<String> {
        val out = mutableListOf<String>()
        var start = 0
        for (match in Regex("""[.!?]["”’)]?\s+""").findAll(text)) {
            val before = text.substring(start, match.range.first + 1)
            val last = before.substringAfterLast(' ').lowercase()
            if (last in setOf("a.m.", "p.m.", "dr.", "mr.", "mrs.", "ms.", "st.", "vs.", "e.g.", "i.e.", "no.") ||
                Regex("""^\p{L}\.$""").matches(last)) continue
            out += text.substring(start, match.range.last + 1).trim()
            start = match.range.last + 1
        }
        if (start < text.length) out += text.substring(start).trim()
        return out.filter(String::isNotEmpty)
    }

    private val units = linkedMapOf(
        "km/h" to "kilometers per hour", "mph" to "miles per hour", "km" to "kilometers", "mi" to "miles",
        "kg" to "kilograms", "lbs" to "pounds", "lb" to "pounds", "GB" to "gigabytes", "MB" to "megabytes",
        "TB" to "terabytes", "KB" to "kilobytes", "mAh" to "milliamp hours", "cm" to "centimeters",
        "mm" to "millimeters", "ml" to "milliliters", "hPa" to "hectopascals",
        "°C" to "degrees Celsius", "°F" to "degrees Fahrenheit", "°" to "degrees", "%" to "percent")

    private val unit = units.keys.joinToString("|") { Regex.escape(it) }
    /** One plain number, with at most a sign and a unit. Anything more, such as "4−2=2", "202-555" or a range, is
     * left exactly as shown: changing part of an expression could change what it means. */
    private val number = Regex("""^(\(?)([-−+]?)(\d+(?:[.,]\d+)?)(""" + unit + """)?([.,;:!?)]*)$""")
    private val alone = Regex("""^(""" + unit + """)([.,;:!?)]*)$""")

    /** Spell out the sign and unit of a plain number. Every other word and number stays as shown. */
    fun read(text: String): String {
        val tokens = text.replace('\u00A0', ' ').split(' ').filter(String::isNotEmpty)
        val out = mutableListOf<String>()
        var afterNumber = false
        for (token in tokens) {
            val plain = number.matchEntire(token)
            if (plain != null) {
                val (open, sign, digits, sized, close) = plain.destructured
                val said = when (sign) { "-", "−" -> "minus "; "+" -> "plus "; else -> "" }
                out += open + said + digits + (units[sized]?.let { " " + it } ?: "") + close
                afterNumber = sized.isEmpty() && close.isEmpty()
                continue
            }
            val single = alone.matchEntire(token)?.takeIf { afterNumber }
            out += if (single != null) units.getValue(single.groupValues[1]) + single.groupValues[2] else token
            afterNumber = false
        }
        return out.joinToString(" ")
    }
}
