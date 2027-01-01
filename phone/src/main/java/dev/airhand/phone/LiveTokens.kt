package dev.airhand.phone

/**
 * How much one message to GPT Live may hold. OpenAI allows 500 tokens and refuses 501, counted as its public o200k_base does (tried at the
 * real API). The phone does not carry that table of 200,000 parts. This estimate reads every
 * language alike: a short word is one token, digits go by three, a mark is one, and letters beyond ASCII weigh by their bytes. In cuts of
 * 24 kinds of text, from prose in twelve languages to lists of names, prices and codes, it never went past 500. A message is then about
 * 1,900 bytes in English. What Live still refuses goes
 * out again in parts ([LiveVoiceAgent]).
 */
internal object LiveTokens {
    const val MOST = 490

    fun fits(text: String, most: Int = MOST) = text.length <= most / 4 || count(text) <= most

    fun count(text: String): Double {
        var sum = 0.0
        var i = 0
        while (i < text.length) {
            val from = i
            val first = text.codePointAt(i)
            if (Character.isWhitespace(first)) {
                while (i < text.length && Character.isWhitespace(text.codePointAt(i))) i++
                // One blank belongs to the word behind it, but not to a number.
                sum += if (i - from == 1 && first == ' '.code && text.getOrNull(i)?.isDigit() != true) 0.0 else 1.0
            } else if (Character.isLetterOrDigit(first)) {
                var digits = 0
                var ascii = 0
                var signs = 0
                while (i < text.length) {
                    val sign = text.codePointAt(i)
                    if (!Character.isLetterOrDigit(sign)) break
                    if (Character.isDigit(sign)) digits++
                    if (sign < 128) ascii++
                    signs++
                    i += Character.charCount(sign)
                }
                val bytes = text.substring(from, i).toByteArray().size
                sum += when {
                    digits == signs -> ((signs + 2) / 3).toDouble()
                    // Codes and addresses.
                    digits > 0 -> bytes / 1.4
                    // A name is seldom a word the table has.
                    else -> maxOf(1.0, if (bytes == ascii) 1 + maxOf(0, ascii - 5) / 4.0 else ascii / 5.0 + (bytes - ascii) / 3.0) +
                        if (signs >= 5 && Character.isUpperCase(first)) 1.1 else 0.0
                }
            } else {
                i += Character.charCount(first)
                sum += maxOf(1.0, text.substring(from, i).toByteArray().size / 2.0)
            }
        }
        return sum
    }

    /** [text] in parts that fit once [wrap] has put them into their message, cut between words where there are any. */
    fun parts(text: String, most: Int = MOST, wrap: (String) -> String = { it }): List<String> {
        val parts = mutableListOf<String>()
        var from = 0
        while (from < text.length) {
            var end = minOf(text.length, from + most * 5)
            while (true) {
                if (end < text.length) {
                    if (text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
                    text.lastIndexOf(' ', end - 1).takeIf { it > from + (end - from) / 2 }?.let { end = it + 1 }
                }
                val part = wrap(text.substring(from, end))
                if (fits(part, most) || end - from <= 2) { parts += part; break }
                end = from + (end - from) * 9 / 10
            }
            from = end
        }
        return parts
    }
}
