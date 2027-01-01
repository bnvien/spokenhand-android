package dev.airhand.phone

/** Positions in the visible text, shared by the chat, answer card and page of an export. */
internal object ChatText {
    class Shown(val text: String, val bold: List<IntRange> = emptyList(), val links: List<Pair<IntRange, String>> = emptyList(),
                val items: List<Pair<IntRange, Int>> = emptyList(), val numbers: Map<Int, String> = emptyMap(),
                val italic: List<IntRange> = emptyList(), val headings: List<Pair<IntRange, Float>> = emptyList(),
                val code: List<IntRange> = emptyList()) {
        fun literal(from: Int, to: Int) = code.any { it.first < to && from <= it.last }
    }

    private val mark = Regex("""^(\s*)([-*•]|\d{1,9}[.)])\s+(?=\S)""")
    private val heading = Regex("""^(#{1,6}) +(?=\S)""")
    private val separator = Regex(""":?-{3,}:?""")
    private val fence = Regex(""" *```[^`]*""")
    // Consume code and named links as units. Never search past the next opening bracket for a missing label end.
    private val token = Regex("""(?<![*_])\b(?:https?://|www\.)[^\s<>`]++|(?<!`)`([^`]++)`(?!`)|\[([^\[\]]++)]\((https?://[^\s()]++(?:\([^\s()]*+\)[^\s()]*+)*+)\)|(?<!\*)\*{1,3}(?!\*)|(?<!_)_(?!_)|[\[`]""")

    /** Only for fresh web answers. Keep words in the sentence and any formatting around them. */
    fun withoutCitations(text: String): String {
        if ("](" !in text) return text
        val words = StringBuilder(text)
        for (match in token.findAll(text).toList().asReversed()) {
            val url = match.groups[3]?.value ?: continue
            val host = HostedSearch.link(url)?.host
            val label = match.groupValues[2]
            var start = match.range.first
            var end = match.range.last + 1
            if (text.getOrNull(start - 1) == '(' && text.getOrNull(end) == ')') { start--; end++ }
            else if (!(start >= 2 && text[start - 1] == ' ' && text[start - 2] in ".?!" && text.substring(end).isBlank()) &&
                !label.removePrefix("www.").equals(host?.removePrefix("www."), true) && !label.all(Char::isDigit)) {
                words.replace(start, end, if (host == null) url else label)
                continue
            }
            if (text.getOrNull(start - 1) == ' ') start--
            words.delete(start, end)
        }
        return words.toString().trim()
    }

    /** A plain copy keeps list markers and link destinations. */
    fun plain(written: String, typed: Boolean = false) = if (typed) written else of(written, plain = true).text

    fun of(written: String, plain: Boolean = false, pending: Boolean = false): Shown {
        val out = StringBuilder()
        val bold = mutableListOf<IntRange>()
        val italic = mutableListOf<IntRange>()
        val code = mutableListOf<IntRange>()
        val headings = mutableListOf<Pair<IntRange, Float>>()
        val links = mutableListOf<Pair<IntRange, String>>()
        val items = mutableListOf<Pair<IntRange, Int>>()
        val numbers = mutableMapOf<Int, String>()
        fun put(part: String) {
            // Pair before writing. An unmatched marker stays exactly where it was, without a recursive retry.
            if (part.none { it in "*_[`" }) { out.append(part); return }
            val matches = token.findAll(part).toList()
            val open = mutableMapOf<String, Int>()
            val paired = mutableMapOf<Int, Int>()
            for (m in matches) {
                if (part[m.range.first] !in "*_") continue
                val sign = m.value
                val i = m.range.first
                val left = part.getOrNull(i - 1) ?: ' '
                val right = part.getOrNull(m.range.last + 1) ?: ' '
                val ends = right.isWhitespace() || right in ",;:!?)]}”’\"'*_" || right == '.' && part.getOrNull(m.range.last + 2)?.isLetterOrDigit() != true
                if (!left.isWhitespace() && ends && sign in open) {
                    val start = open.remove(sign)!!
                    paired[start] = i
                    paired[i] = start
                } else if (!right.isWhitespace() && (left.isWhitespace() || left in "([{“‘\"'*_" || sign == "**")) open[sign] = i
            }
            // A rolling caption waits at a possible opener. Final text always includes unmatched marks.
            val hold = if (pending) open.values.minOrNull() else null
            val starts = mutableMapOf<Int, Int>()
            var from = 0
            for (m in matches) {
                val i = m.range.first
                out.append(part, from, i)
                if (hold == i || pending && m.range.last == part.lastIndex && i !in paired &&
                    (i == 0 || part[i - 1].isWhitespace()) && m.value.first() in "*_") return
                val at = out.length
                val other = paired[i]
                when {
                    m.value == "[" || m.value == "`" -> if (pending) return else out.append(m.value)
                    part[i] == '`' -> { out.append(m.groupValues[1]); code += at until out.length }
                    part[i] == '[' -> {
                        val url = m.groupValues[3]
                        out.append(m.groupValues[2])
                        links += (at until out.length) to url
                        if (plain) out.append(" ($url)")
                    }
                    other == null -> out.append(m.value)
                    other > i -> starts[other] = at
                    else -> {
                        val range = starts.getValue(i) until at
                        if (m.value.length >= 2) bold += range
                        if (m.value.length != 2) italic += range
                    }
                }
                from = m.range.last + 1
            }
            out.append(part, from, part.length)
        }

        val lines = written.trim('\r', '\n').lines()
        fun cells(n: Int): List<String> {
            val row = lines.getOrNull(n)?.takeIf { '|' in it }?.trim()?.removePrefix("|")?.removeSuffix("|") ?: return emptyList()
            if ('`' !in row) return row.split('|').map { it.trim() }
            val cuts = mutableListOf(-1)
            var literal = false
            for (i in row.indices) if (row[i] == '`') literal = !literal else if (!literal && row[i] == '|') cuts += i
            return (cuts + row.length).zipWithNext { a, b -> row.substring(a + 1, b).trim() }
        }
        var n = 0
        while (n < lines.size) {
            if (n > 0) out.append('\n')
            val line = lines[n++].removePrefix("> ")
            val at = out.length
            if (fence.matches(line)) {
                val end = (n until lines.size).firstOrNull { lines[it].trim() == "```" }
                if (pending && end == null) break
                lines.subList(if (end == null) n - 1 else n, end ?: lines.size).joinTo(out, "\n")
                code += at until out.length
                n = (end ?: lines.size) + 1
                continue
            }
            if (line.trim() == "---") continue
            val head = cells(n - 1)
            if (head.size >= 2 && head.all { it.length in 1..160 } && cells(n).let { it.size == head.size && it.all(separator::matches) }
                && cells(n + 1).size == head.size) {
                n++
                while (n < lines.size) {
                    val row = cells(n)
                    if (row.size != head.size) break
                    if (out.length > at) out.append("\n\n")
                    val first = out.length
                    put(row.first())
                    bold += first until out.length
                    for (j in 1..row.lastIndex) if (row[j].isNotEmpty()) {
                        out.append('\n'); put(head[j]); out.append(": "); put(row[j])
                    }
                    n++
                }
                continue
            }
            val title = heading.find(line)
            val item = mark.find(line)
            if (title != null) {
                put(line.drop(title.value.length))
                bold += at until out.length
                headings += (at until out.length) to if (title.groupValues[1].length <= 2) 1.2f else 1.1f
            } else if (item != null) {
                val (_, indent, sign) = item.groupValues
                if (plain) out.append(indent).append(if (sign == "*") "•" else sign).append(' ')
                else if (sign.first().isDigit()) numbers[at] = "$sign ".also { out.append(it) }
                put(line.drop(item.value.length))
                items += (at until out.length) to minOf(indent.length / 2, 3)
            } else put(line)
        }
        return Shown(out.toString(), bold, links, items, numbers, italic, headings, code)
    }

    /** The part of a found text in which the first of [words] stands, by the same rule as the search. */
    fun around(text: String, words: String, alreadyPlain: Boolean = false): String {
        val wanted = MemoryWords.terms(words).toSet()
        val plain = (if (alreadyPlain) text else plain(text)).replace(Regex("\\s+"), " ")
        val at = Regex("[\\p{L}\\p{N}]+").findAll(plain).firstOrNull { m -> MemoryWords.terms(m.value).any { it in wanted } }?.range?.first ?: 0
        if (at < 60) return plain
        return "… " + plain.substring(plain.indexOf(' ', at - 40).coerceIn(0, at)).trim()
    }

    /** A street address with a house number, a place and a state's letters with a post code. The phone's own classifier finds others. */
    val address = Regex("""\b\d{1,6} [^\n,;()]{3,60}, (?:[^\n,;()]{1,30}, )?[^\n,;()\d]{2,40}, [A-Z]{2} \d{5}(?:-\d{4})?\b""")

    /** "7 min", "45 s", "1 h 5 min": how long a call was. */
    fun length(seconds: Long) = when {
        seconds < 60 -> "${maxOf(seconds, 1)} s"
        seconds < 3600 -> "${(seconds + 30) / 60} min"
        else -> "${seconds / 3600} h" + (seconds % 3600 / 60).let { if (it > 0) " $it min" else "" }
    }
}
