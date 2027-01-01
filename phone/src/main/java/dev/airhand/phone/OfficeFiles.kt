package dev.airhand.phone

import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.math.BigDecimal
import java.math.MathContext
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** Bytes that can be read at any place: an open file on the phone. */
internal interface FileSource {
    val size: Long
    /** Fills [to] from [at] on, as far as there is something. Returns how much. */
    fun read(at: Long, to: ByteArray, from: Int = 0, count: Int = to.size): Int
    fun bytes(at: Long, count: Int): ByteArray = ByteArray(count).also { out ->
        var done = 0
        while (done < count) { val n = read(at + done, out, done, count - done); if (n <= 0) throw IOException("Ends early"); done += n }
    }
}

/**
 * The parts of a ZIP file by name, for the newer Office files. A small reader of its own: it unpacks only the parts that are asked for,
 * never writes a file, and gives up at limits that no honest document comes near.
 */
internal class ZipParts(private val source: FileSource, private val limit: Long = UNPACKED) {
    private class Entry(val method: Int, val packed: Long, val at: Long, val locked: Boolean)
    private val entries = HashMap<String, Entry>()
    private var unpacked = 0L
    val names: Set<String> get() = entries.keys

    init {
        val tail = source.bytes(maxOf(0, source.size - TAIL), minOf(source.size, TAIL.toLong()).toInt())
        val end = (tail.size - 22 downTo 0).firstOrNull { number(tail, it, 4) == 0x06054b50L } ?: throw IOException("No list of parts")
        val count = number(tail, end + 10, 2).toInt()
        val size = number(tail, end + 12, 4)
        val start = number(tail, end + 16, 4)
        // Files of more than 4 GB have another form. None of them is within the limit.
        if (count > ENTRIES || size > LIST || start + size > source.size) throw IOException("Too many parts")
        val list = source.bytes(start, size.toInt())
        var at = 0
        repeat(count) {
            if (at + 46 > list.size || number(list, at, 4) != 0x02014b50L) throw IOException("Broken list")
            val name = number(list, at + 28, 2).toInt()
            if (at + 46 + name > list.size) throw IOException("Broken list")
            entries[String(list, at + 46, name).removePrefix("/")] = Entry(number(list, at + 10, 2).toInt(), number(list, at + 20, 4), number(list, at + 42, 4), number(list, at + 8, 2).toInt() and 1 == 1)
            at += 46 + name + number(list, at + 30, 2).toInt() + number(list, at + 32, 2).toInt()
        }
    }

    private fun number(from: ByteArray, at: Int, count: Int) = (0 until count).fold(0L) { sum, i -> sum or ((from[at + i].toLong() and 0xff) shl (8 * i)) }

    /** The part's text as XML, or null when there is none. */
    fun xml(name: String): Xml? {
        val entry = entries[name] ?: return null
        if (entry.locked) throw FileRefused(FileRefusal.PASSWORD)
        val head = source.bytes(entry.at, 30)
        if (number(head, 0, 4) != 0x04034b50L) throw IOException("Broken part")
        val begin = entry.at + 30 + number(head, 26, 2) + number(head, 28, 2)
        if (begin + entry.packed > source.size) throw IOException("Broken part")
        val packed = object : InputStream() {
            var at = begin
            override fun read() = ByteArray(1).let { if (read(it, 0, 1) < 1) -1 else it[0].toInt() and 0xff }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val room = minOf(len.toLong(), begin + entry.packed - at).toInt()
                if (room <= 0) return -1
                return source.read(at, b, off, room).also { if (it > 0) at += it }
            }
        }
        val plain = when (entry.method) { 0 -> packed; 8 -> InflaterInputStream(packed, Inflater(true), 16_384); else -> throw IOException("Unknown packing") }
        return Xml(object : InputStream() {
            override fun read() = plain.read().also { if (it >= 0) count(1) }
            override fun read(b: ByteArray, off: Int, len: Int) = plain.read(b, off, len).also { if (it > 0) count(it) }
            private fun count(n: Int) { unpacked += n; if (unpacked > limit) throw IOException("Too large unpacked") }
        })
    }

    companion object {
        /** All that is unpacked of one file. */
        const val UNPACKED = 200_000_000L
        private const val ENTRIES = 20_000
        private const val LIST = 8_000_000L
        private const val TAIL = 65_557
    }
}

/**
 * Reads XML from front to back. It knows no document types, so there are no entities of a file's own, inside or outside of it: a file that
 * brings some is refused. No Office program writes them.
 */
internal class Xml(from: InputStream) {
    enum class Event { START, END, TEXT, DONE }
    private val input: Reader
    private val buffer = CharArray(16_384)
    private var have = 0
    private var at = 0
    var name = ""
        private set
    var text = ""
        private set
    private val fields = HashMap<String, String>()
    var depth = 0
        private set
    private var closing = false

    init {
        val start = java.io.PushbackInputStream(from.buffered(), 4)
        val mark = ByteArray(2)
        val n = start.readNBytes(mark, 0, 2)
        val set = when { n < 2 -> Charsets.UTF_8; mark[0] == (-1).toByte() && mark[1] == (-2).toByte() -> Charsets.UTF_16LE
            mark[0] == (-2).toByte() && mark[1] == (-1).toByte() -> Charsets.UTF_16BE; else -> { start.unread(mark); Charsets.UTF_8 } }
        input = InputStreamReader(start, set)
    }

    /** By its name without the prefix. For ids of other parts ask with it. */
    fun field(key: String) = fields[key]

    private fun next(): Int {
        if (at == have) { have = input.read(buffer); at = 0; if (have <= 0) { have = 0; return -1 } }
        return buffer[at++].code
    }
    private fun need() = next().also { if (it < 0) throw IOException("Ends early") }.toChar()

    fun step(): Event {
        if (closing) { closing = false; depth--; return Event.END }
        while (true) {
            val c = next()
            if (c < 0) return if (depth == 0) Event.DONE else throw IOException("Ends early")
            if (c != '<'.code) {
                val out = StringBuilder()
                var d = c
                while (d >= 0 && d != '<'.code) { if (d == '&'.code) out.append(entity()) else out.append(d.toChar()); if (out.length > MOST) throw IOException("Too long"); d = next() }
                if (d == '<'.code) at--
                if (depth == 0) continue
                text = out.toString()
                return Event.TEXT
            }
            when (val first = need()) {
                '?' -> until("?>")
                '!' -> when (need()) {
                    '-' -> { need(); until("-->") }
                    '[' -> { repeat(6) { need() }; text = until("]]>"); return Event.TEXT }
                    else -> throw IOException("A document type")
                }
                '/' -> { name = local(until(">").trim()); if (--depth < 0) throw IOException("Closes too much"); return Event.END }
                else -> { tag(first); return Event.START }
            }
        }
    }

    private fun until(end: String): String {
        val out = StringBuilder()
        while (!out.endsWith(end)) { out.append(need()); if (out.length > MOST) throw IOException("Too long") }
        out.setLength(out.length - end.length)
        return out.toString()
    }

    private fun local(full: String) = full.substringAfter(':')

    private fun tag(first: Char) {
        if (++depth > DEPTH) throw IOException("Too deep")
        fields.clear()
        val out = StringBuilder().append(first)
        var c = need()
        while (!c.isWhitespace() && c != '>' && c != '/') { out.append(c); if (out.length > 1_000) throw IOException("Too long"); c = need() }
        name = local(out.toString())
        while (true) {
            while (c.isWhitespace()) c = need()
            if (c == '>') return
            if (c == '/') { if (need() != '>') throw IOException("Broken tag"); closing = true; return }
            out.setLength(0)
            while (c != '=' && !c.isWhitespace()) { out.append(c); if (out.length > 1_000) throw IOException("Too long"); c = need() }
            while (c != '=') c = need().also { if (!it.isWhitespace() && it != '=') throw IOException("Broken tag") }
            val key = out.toString()
            do c = need() while (c.isWhitespace())
            if (c != '"' && c != '\'') throw IOException("Broken tag")
            val quote = c
            out.setLength(0)
            c = need()
            while (c != quote) { if (c == '&') out.append(entity()) else out.append(c); if (out.length > MOST) throw IOException("Too long"); c = need() }
            if (fields.size < 200) { fields[key] = out.toString(); fields.putIfAbsent(local(key), out.toString()) }
            c = need()
        }
    }

    private fun entity(): String {
        val out = StringBuilder()
        while (true) { val c = need(); if (c == ';') break; out.append(c); if (out.length > 10) throw IOException("Unknown entity") }
        return when (val key = out.toString()) {
            "lt" -> "<"; "gt" -> ">"; "amp" -> "&"; "quot" -> "\""; "apos" -> "'"
            else -> {
                if (!key.startsWith("#")) throw IOException("Unknown entity")
                val code = if (key.startsWith("#x")) key.drop(2).toInt(16) else key.drop(1).toInt()
                String(Character.toChars(code))
            }
        }
    }

    /** Goes past the element that has just begun. */
    fun skip() { val from = depth; while (!(step() == Event.END && depth == from - 1)) Unit }

    private companion object {
        const val DEPTH = 256
        const val MOST = 8_000_000
    }
}

/** Word, Excel and PowerPoint files since 2007: their text in its order. Macros, links and pictures in them are not touched. */
internal class OfficeFiles private constructor(private val zip: ZipParts) {
    /** What a part refers to, by its id. */
    private fun links(part: String): Map<String, Pair<String, String>> {
        val folder = part.substringBeforeLast('/', "")
        val xml = zip.xml((if (folder.isEmpty()) "" else "$folder/") + "_rels/" + part.substringAfterLast('/') + ".rels") ?: return emptyMap()
        val out = HashMap<String, Pair<String, String>>()
        while (true) when (xml.step()) {
            Xml.Event.START -> if (xml.name == "Relationship" && xml.field("TargetMode") != "External") {
                val to = xml.field("Target").orEmpty()
                out[xml.field("Id").orEmpty()] = xml.field("Type").orEmpty().substringAfterLast('/') to path(folder, to)
            }
            Xml.Event.DONE -> return out
            else -> Unit
        }
    }

    private fun path(folder: String, to: String): String {
        if (to.startsWith("/")) return to.drop(1)
        val out = ArrayDeque(folder.split('/').filter { it.isNotEmpty() })
        for (piece in to.split('/')) if (piece == "..") out.removeLastOrNull() else if (piece != "." && piece.isNotEmpty()) out += piece
        return out.joinToString("/")
    }

    // ---- Word

    private class Level(val start: Int, val form: String, val text: String)
    /** Word numbers sections itself, and the numbers stand in no text. "See section 4" needs them. */
    private inner class Numbers {
        private val levels = HashMap<String, Map<Int, Level>>()
        private val lists = HashMap<String, String>()
        private val counts = HashMap<String, IntArray>()
        init { zip.xml("word/numbering.xml")?.let { xml ->
            var abstract = ""
            var num = ""
            var level = -1
            var start = 1; var form = "decimal"; var text = ""
            val own = HashMap<Int, Level>()
            while (true) when (xml.step()) {
                Xml.Event.START -> when (xml.name) {
                    "abstractNum" -> { abstract = xml.field("abstractNumId").orEmpty(); own.clear() }
                    "lvl" -> { level = xml.field("ilvl")?.toIntOrNull() ?: -1; start = 1; form = "decimal"; text = "" }
                    "start" -> start = xml.field("val")?.toIntOrNull() ?: 1
                    "numFmt" -> form = xml.field("val").orEmpty()
                    "lvlText" -> text = xml.field("val").orEmpty()
                    "num" -> num = xml.field("numId").orEmpty()
                    "abstractNumId" -> lists[num] = xml.field("val").orEmpty()
                }
                Xml.Event.END -> when (xml.name) { "lvl" -> if (num.isEmpty()) own[level] = Level(start, form, text); "abstractNum" -> levels[abstract] = own.toMap() }
                Xml.Event.DONE -> break
                else -> Unit
            }
        } }

        fun next(list: String, level: Int): String {
            val abstract = lists[list] ?: return ""
            val all = levels[abstract] ?: return ""
            val own = all[level] ?: return ""
            if (level !in 0..8 || own.form == "bullet") return if (own.form == "bullet") "- " else ""
            val now = counts.getOrPut(abstract) { IntArray(9) { -1 } }
            now[level] = if (now[level] < 0) own.start else now[level] + 1
            for (deeper in level + 1..8) now[deeper] = -1
            if (own.form == "none") return ""
            return Regex("%([1-9])").replace(own.text) { m ->
                val n = m.groupValues[1].toInt() - 1
                val value = if (now[n] < 0) all[n]?.start ?: 1 else now[n]
                form(value, all[n]?.form ?: "decimal")
            }.trim().let { if (it.isEmpty()) "" else "$it " }
        }

        private fun form(n: Int, form: String) = when (form) {
            "lowerLetter", "upperLetter" -> if (n < 1) "$n" else String(CharArray((n - 1) / 26 + 1) { 'a' + (n - 1) % 26 }).let { if (form == "upperLetter") it.uppercase() else it }
            "lowerRoman", "upperRoman" -> roman(n).let { if (form == "lowerRoman") it.lowercase() else it }
            else -> "$n"
        }
        private fun roman(n: Int): String {
            if (n !in 1..3999) return "$n"
            var left = n
            return buildString { for ((v, s) in ROMAN) while (left >= v) { append(s); left -= v } }
        }
    }

    private class Style(val heading: Int, val list: String?, val level: Int, val base: String)
    private fun styles(): Map<String, Style> {
        val xml = zip.xml("word/styles.xml") ?: return emptyMap()
        val out = HashMap<String, Style>()
        var id = ""; var title = ""; var list: String? = null; var level = 0; var base = ""; var outline = -1
        while (true) when (xml.step()) {
            Xml.Event.START -> when (xml.name) {
                "style" -> { id = xml.field("styleId").orEmpty(); title = ""; list = null; level = 0; base = ""; outline = -1 }
                "name" -> title = xml.field("val").orEmpty()
                "numId" -> list = xml.field("val")
                "ilvl" -> level = xml.field("val")?.toIntOrNull() ?: 0
                "basedOn" -> base = xml.field("val").orEmpty()
                "outlineLvl" -> outline = xml.field("val")?.toIntOrNull() ?: -1
            }
            Xml.Event.END -> if (xml.name == "style" && id.isNotEmpty()) out[id] = Style(if (title.equals("title", true)) 1 else if (outline in 0..5) outline + 1 else 0, list, level, base)
            Xml.Event.DONE -> return out
            else -> Unit
        }
    }

    private fun word(main: String): FileText {
        val styles = styles()
        val numbers = Numbers()
        fun <T> from(style: String?, get: (Style) -> T?): T? {
            var now = style
            repeat(10) { val s = styles[now ?: return null] ?: return null; get(s)?.let { return it }; now = s.base }
            return null
        }
        val pages = ArrayList<ArrayList<String>>().apply { add(ArrayList()) }
        var chars = 0
        var cut = false
        fun put(line: String) {
            if (line.isBlank() || cut) return
            chars += line.length
            if (chars > FileText.MOST_CHARS) { cut = true; return }
            pages.last() += line
        }
        fun walk(xml: Xml, paged: Boolean) {
            val line = StringBuilder()
            /** Each open table's cells of the row that is being read. */
            val rows = ArrayDeque<ArrayList<String>>()
            val cells = ArrayDeque<StringBuilder>()
            var style: String? = null; var list: String? = null; var level: Int? = null
            // Pages that began since the last words, one for each picture alone on its page too.
            var turns = 0
            // A break was asked for, and Word's note of the same one is still to come.
            var asked = false
            // A row that goes over the end of a page has the note in each of its cells.
            var noted = false
            var said = false
            fun begin() { repeat(turns) { if (pages.size < FileText.MOST_PARTS) pages += ArrayList<String>() }; turns = 0 }
            fun paragraph() {
                val words = line.toString().trim()
                line.setLength(0)
                val own = list ?: from(style) { it.list }
                // An empty paragraph of a list has a number, too.
                val number = if (own != null && own != "0") numbers.next(own, level ?: from(style) { s -> s.level.takeIf { s.list != null } } ?: 0) else ""
                val heading = from(style) { it.heading.takeIf { n -> n > 0 } } ?: 0
                if (cells.isNotEmpty()) { if (words.isNotEmpty()) cells.last().append(if (cells.last().isEmpty()) "" else " ").append(number + words) }
                else if (words.isNotEmpty()) put((if (heading > 0) "#".repeat(heading) + " " else "") + number + words)
            }
            while (true) when (xml.step()) {
                Xml.Event.START -> when (xml.name) {
                    "p" -> { style = null; list = null; level = null }
                    "pStyle" -> style = xml.field("val")
                    "numId" -> list = xml.field("val")
                    "ilvl" -> level = xml.field("val")?.toIntOrNull()
                    "t" -> said = true
                    "tab" -> if (line.isNotEmpty()) line.append('\t')
                    "br", "cr" -> if (xml.field("type") == "page") { if (paged) { turns++; asked = true } } else line.append(if (cells.isEmpty()) '\n' else ' ')
                    // Word notes where its last page began, also after a break that was asked for.
                    "lastRenderedPageBreak" -> if (paged) { if (asked) asked = false else if (cells.isEmpty() || !noted) { turns++; noted = cells.isNotEmpty() } }
                    "noBreakHyphen" -> line.append('-')
                    "Fallback", "del", "moveFrom", "instrText" -> xml.skip()
                    "tbl" -> { if (line.isNotBlank()) paragraph(); rows += ArrayList<String>() }
                    "tr" -> { if (rows.isNotEmpty()) rows.last().clear(); if (cells.isEmpty()) noted = false }
                    "tc" -> cells += StringBuilder()
                }
                Xml.Event.TEXT -> if (said) {
                    if (xml.text.isNotBlank()) asked = false
                    if (turns > 0) {
                        // The words before the break stay on their page.
                        if (cells.isEmpty() && line.isNotBlank()) { put(line.toString().trim()); line.setLength(0) }
                        begin()
                    }
                    line.append(xml.text)
                }
                Xml.Event.END -> when (xml.name) {
                    "t" -> said = false
                    "p" -> paragraph()
                    "tc" -> cells.removeLastOrNull()?.let { rows.lastOrNull()?.add(it.toString()) }
                    "tr" -> rows.lastOrNull()?.let { row -> val words = row.joinToString(" | ")
                        if (row.any { it.isNotBlank() }) if (cells.isEmpty()) put(words) else cells.last().append(" [").append(words).append("]") }
                    "tbl" -> rows.removeLastOrNull()
                }
                Xml.Event.DONE -> return begin()
            }
        }
        walk(zip.xml(main) ?: throw FileRefused(FileRefusal.BROKEN), paged = true)
        val counted = pages.size > 1
        val notes = ArrayList<String>()
        for (name in listOf("footnotes", "endnotes")) zip.xml(main.substringBeforeLast('/') + "/$name.xml")?.let { xml ->
            pages += ArrayList<String>()
            walk(xml, paged = false)
            notes += pages.removeAt(pages.lastIndex)
        }
        val said = zip.xml("docProps/app.xml")?.let { app(it) } ?: 0
        if (!counted) {
            val maker = PartMaker { a, b -> if (said == 1) "page 1" else "paragraphs $a–$b" }
            for (line in pages.first() + notes.map { "Note: $it" }) if (!maker.line(line)) break
            return done(FileKind.DOC, maker.done(), if (said == 1) 1 else 0, cut || maker.cut)
        }
        val parts = pages.mapIndexed { i, lines -> FileText.Part("page ${i + 1}", lines.joinToString("\n")) } +
            if (notes.isEmpty()) emptyList() else listOf(FileText.Part("footnotes", notes.joinToString("\n")))
        return done(FileKind.DOC, parts, pages.size, cut)
    }

    /** How many pages Word counted. */
    private fun app(xml: Xml): Int {
        var pages = false
        while (true) when (xml.step()) {
            Xml.Event.START -> pages = xml.name == "Pages"
            Xml.Event.TEXT -> if (pages) return xml.text.trim().toIntOrNull()?.takeIf { it in 1..100_000 } ?: 0
            Xml.Event.END -> pages = false
            Xml.Event.DONE -> return 0
        }
    }

    // ---- Excel

    private fun strings(name: String): List<String> {
        val xml = zip.xml(name) ?: return emptyList()
        val out = ArrayList<String>()
        val now = StringBuilder()
        var said = false
        var chars = 0
        while (true) when (xml.step()) {
            Xml.Event.START -> when (xml.name) { "si" -> now.setLength(0); "t" -> said = true; "rPh" -> xml.skip() }
            Xml.Event.TEXT -> if (said) now.append(xml.text)
            Xml.Event.END -> when (xml.name) { "t" -> said = false; "si" -> { chars += now.length; if (chars > 4 * FileText.MOST_CHARS) return out; out += now.toString() } }
            Xml.Event.DONE -> return out
        }
    }

    private enum class Look { PLAIN, DATE, TIME, BOTH, PART }
    /** How each cell style shows a number. */
    private fun looks(name: String): List<Look> {
        val xml = zip.xml(name) ?: return emptyList()
        val own = HashMap<Int, String>()
        val out = ArrayList<Look>()
        var cells = false
        while (true) when (xml.step()) {
            Xml.Event.START -> when (xml.name) {
                "numFmt" -> xml.field("numFmtId")?.toIntOrNull()?.let { own[it] = xml.field("formatCode").orEmpty() }
                "cellXfs" -> cells = true
                "xf" -> if (cells) { val id = xml.field("numFmtId")?.toIntOrNull() ?: 0; out += own[id]?.let(::look) ?: when (id) { in 14..17 -> Look.DATE; in 18..21, in 45..47 -> Look.TIME; 22 -> Look.BOTH; 9, 10 -> Look.PART; else -> Look.PLAIN } }
            }
            Xml.Event.END -> if (xml.name == "cellXfs") cells = false
            Xml.Event.DONE -> return out
            else -> Unit
        }
    }
    private fun look(code: String): Look {
        val bare = code.substringBefore(';').replace(Regex("\"[^\"]*\"|\\\\.|_.|\\*.|\\[(?!h+]|m+]|s+])[^\\]]*]"), "").lowercase()
        val day = 'd' in bare || 'y' in bare
        val hour = 'h' in bare || 's' in bare
        return if (day && hour) Look.BOTH else if (day || 'm' in bare && !hour) Look.DATE else if (hour) Look.TIME else if ('%' in bare) Look.PART else Look.PLAIN
    }

    private fun shown(raw: String, look: Look, since1904: Boolean): String {
        val n = raw.toBigDecimalOrNull() ?: return raw
        // What the file keeps of 0.1 + 0.2 has more digits than anybody typed.
        fun plain(v: BigDecimal) = v.round(MathContext(15)).stripTrailingZeros().toPlainString()
        if (look == Look.PLAIN || n.abs() > BigDecimal(3_000_000)) return plain(n)
        if (look == Look.PART) return plain(n.movePointRight(2)) + "%"
        val seconds = n.multiply(BigDecimal(86_400)).setScale(0, java.math.RoundingMode.HALF_UP).toLong()
        // The first two months of 1900 are a day off in Excel itself.
        val at = (if (since1904) java.time.LocalDate.of(1904, 1, 1) else if (n < BigDecimal(60)) java.time.LocalDate.of(1899, 12, 31) else java.time.LocalDate.of(1899, 12, 30)).atStartOfDay().plusSeconds(seconds)
        val time = "%02d:%02d".format(java.util.Locale.ROOT, at.hour, at.minute) + if (at.second > 0) ":%02d".format(java.util.Locale.ROOT, at.second) else ""
        return when (look) { Look.DATE -> "${at.toLocalDate()}"; Look.TIME -> if (n >= BigDecimal.ONE) "${seconds / 3600}:%02d h".format(java.util.Locale.ROOT, seconds % 3600 / 60) else time; else -> "${at.toLocalDate()} $time" }
    }

    private fun sheets(main: String): FileText {
        val links = links(main)
        val sheets = ArrayList<Triple<String, String, Boolean>>()
        var since1904 = false
        val book = zip.xml(main) ?: throw FileRefused(FileRefusal.BROKEN)
        while (true) when (book.step()) {
            Xml.Event.START -> when (book.name) {
                "workbookPr" -> since1904 = book.field("date1904").let { it == "1" || it == "true" }
                "sheet" -> links[book.field("r:id") ?: book.field("id")]?.takeIf { it.first == "worksheet" }?.let { sheets += Triple(book.field("name").orEmpty(), it.second, book.field("state").orEmpty().contains("idden")) }
            }
            Xml.Event.DONE -> break
            else -> Unit
        }
        val strings = links.values.firstOrNull { it.first == "sharedStrings" }?.let { strings(it.second) }.orEmpty()
        val looks = links.values.firstOrNull { it.first == "styles" }?.let { looks(it.second) }.orEmpty()
        val parts = ArrayList<FileText.Part>()
        var cut = false
        var chars = 0
        for ((name, path, hidden) in sheets.take(1_000)) {
            val sheet = "sheet “${SessionThread.clip(name, 60)}”" + if (hidden) " (hidden)" else ""
            // The rows as Excel counts them, not the lines here.
            val lines = ArrayList<Int>()
            val maker = PartMaker { a, b -> "$sheet, rows ${lines.getOrElse(a - 1) { a }}–${lines.getOrElse(b - 1) { b }}" }
            val sums = java.util.TreeMap<Int, Pair<BigDecimal, Int>>()
            val xml = zip.xml(path) ?: continue
            var row = 0; var column = 0; var type = ""; var look = Look.PLAIN; var value = StringBuilder(); var formula = StringBuilder(); var part = ""
            val cells = StringBuilder()
            while (!cut) when (xml.step()) {
                Xml.Event.START -> when (xml.name) {
                    "row" -> { row = xml.field("r")?.toIntOrNull() ?: (row + 1); column = 0; cells.setLength(0) }
                    "c" -> {
                        column = xml.field("r")?.takeWhile { it.isLetter() }?.takeIf { it.length in 1..3 }?.fold(0) { n, c -> n * 26 + (c.uppercaseChar() - 'A' + 1) } ?: (column + 1)
                        type = xml.field("t").orEmpty(); look = looks.getOrElse(xml.field("s")?.toIntOrNull() ?: 0) { Look.PLAIN }
                        value.setLength(0); formula.setLength(0)
                    }
                    "v", "f", "t" -> part = xml.name
                    "rPh" -> xml.skip()
                }
                Xml.Event.TEXT -> when (part) { "v", "t" -> value.append(xml.text); "f" -> formula.append(xml.text) }
                Xml.Event.END -> when (xml.name) {
                    "v", "f", "t" -> part = ""
                    "c" -> {
                        val raw = value.toString()
                        val words = when (type) {
                            "s" -> raw.trim().toIntOrNull()?.let(strings::getOrNull).orEmpty()
                            "b" -> if (raw.trim() == "1") "TRUE" else "FALSE"
                            "str", "inlineStr", "e", "d" -> raw
                            else -> if (raw.isBlank()) "" else {
                                if (look == Look.PLAIN) raw.trim().toBigDecimalOrNull()?.let { n -> val (sum, count) = sums[column] ?: (BigDecimal.ZERO to 0); sums[column] = sum + n to count + 1 }
                                shown(raw.trim(), look, since1904)
                            }
                        }.ifBlank { if (formula.isNotBlank()) "=${formula} (not calculated in the file)" else "" }.trim().replace('\n', ' ')
                        if (words.isNotEmpty()) cells.append(if (cells.isEmpty()) "" else " | ").append(letters(column)).append(row).append(": ").append(words)
                    }
                    "row" -> if (cells.isNotEmpty()) { lines += row; chars += cells.length; if (chars > FileText.MOST_CHARS || !maker.line(cells.toString())) cut = true }
                }
                Xml.Event.DONE -> break
            }
            val made = maker.done()
            if (made.isEmpty()) { parts += FileText.Part(sheet, "[empty]"); continue }
            val added = sums.filter { it.value.second > 1 }.entries.take(40).joinToString("; ") { (c, sum) -> "${letters(c)} = ${sum.first.round(MathContext(15)).stripTrailingZeros().toPlainString()} (${sum.second} numbers)" }
            parts += if (made.size == 1) listOf(FileText.Part(sheet, made[0].text)) else made
            if (added.isNotEmpty()) parts += parts.removeAt(parts.lastIndex).let { FileText.Part(it.label, it.text + "\n[Added up by the phone, all numbers of a column, rows with totals too: $added]") }
            if (cut) break
        }
        if (parts.all { it.text == "[empty]" }) throw FileRefused(FileRefusal.EMPTY)
        return done(FileKind.XLS, parts, sheets.size, cut)
    }

    private fun letters(column: Int): String { var n = column; return buildString { while (n > 0) { insert(0, 'A' + (n - 1) % 26); n = (n - 1) / 26 } } }

    // ---- PowerPoint

    private fun slides(main: String): FileText {
        val links = links(main)
        val order = ArrayList<String>()
        val show = zip.xml(main) ?: throw FileRefused(FileRefusal.BROKEN)
        while (true) when (show.step()) {
            Xml.Event.START -> if (show.name == "sldId") links[show.field("r:id")]?.let { order += it.second }
            Xml.Event.DONE -> break
            else -> Unit
        }
        var chars = 0
        var cut = false
        var read = false
        val parts = ArrayList<FileText.Part>()
        for ((i, path) in order.withIndex()) {
            if (parts.size >= FileText.MOST_PARTS || chars > FileText.MOST_CHARS) { cut = true; break }
            val (words, hidden) = slide(zip.xml(path) ?: continue)
            val notes = links(path).values.firstOrNull { it.first == "notesSlide" }?.let { zip.xml(it.second) }?.let { slide(it).first }.orEmpty()
            val all = words + if (notes.isEmpty()) "" else "\nSpeaker notes: $notes"
            chars += all.length
            if (all.isNotBlank()) read = true
            parts += FileText.Part("slide ${i + 1}" + if (hidden) " (hidden)" else "", all.trim().ifEmpty { "[no text on this slide]" })
        }
        if (!read) throw FileRefused(FileRefusal.EMPTY)
        return done(FileKind.PPT, parts, order.size, cut)
    }

    private fun slide(xml: Xml): Pair<String, Boolean> {
        val out = StringBuilder()
        val line = StringBuilder()
        var title = false; var cell = false; var said = false; var hidden = false; var pictures = 0; var charts = 0
        while (true) when (xml.step()) {
            Xml.Event.START -> when (xml.name) {
                "sld" -> hidden = xml.field("show") == "0"
                "sp" -> title = false
                "ph" -> title = xml.field("type").orEmpty().lowercase().endsWith("title")
                // The slide's own number, the date and the like.
                "fld", "Fallback" -> xml.skip()
                "t" -> said = true
                "br" -> line.append(' ')
                "tc" -> cell = true
                "pic" -> pictures++
                "chart" -> charts++
            }
            Xml.Event.TEXT -> if (said) line.append(xml.text)
            Xml.Event.END -> when (xml.name) {
                "t" -> said = false
                "p" -> if (cell) line.append(' ') else { if (line.isNotBlank()) out.append(if (title) "# " else "").append(line.toString().trim()).append('\n'); line.setLength(0) }
                "tc" -> { cell = false; line.append("| ") }
                "tr" -> { out.append(line.toString().trim().trimEnd('|').trim()).append('\n'); line.setLength(0) }
            }
            Xml.Event.DONE -> {
                val unseen = listOfNotNull(pictures.takeIf { it > 0 }?.let { "$it pictures" }, charts.takeIf { it > 0 }?.let { "$it charts" })
                if (unseen.isNotEmpty() && out.isNotBlank()) out.append("[also on it, and not readable here: ${unseen.joinToString(" and ")}]")
                return out.toString().trim() to hidden
            }
        }
    }

    private fun done(kind: FileKind, parts: List<FileText.Part>, count: Int, cut: Boolean): FileText {
        if (parts.none { it.text.isNotBlank() }) throw FileRefused(FileRefusal.EMPTY)
        return FileText(kind, parts.map { if (it.text.isBlank()) FileText.Part(it.label, "[empty]") else it }, count, cut)
    }

    companion object {
        private val ROMAN = listOf(1000 to "M", 900 to "CM", 500 to "D", 400 to "CD", 100 to "C", 90 to "XC", 50 to "L", 40 to "XL", 10 to "X", 9 to "IX", 5 to "V", 4 to "IV", 1 to "I")

        /** The text of a ZIP file, or a refusal. */
        fun read(source: FileSource, limit: Long = ZipParts.UNPACKED): FileText = try {
            val zip = ZipParts(source, limit)
            val office = OfficeFiles(zip)
            // A ZIP file without this list is something else.
            if ("[Content_Types].xml" !in zip.names) throw FileRefused(FileRefusal.KIND)
            val main = office.links("").values.firstOrNull { it.first == "officeDocument" }?.second
            when (main?.substringBefore('/')) {
                "word" -> office.word(main)
                "xl" -> if (main.endsWith(".bin")) throw FileRefused(FileRefusal.KIND) else office.sheets(main)
                "ppt" -> office.slides(main)
                else -> throw FileRefused(FileRefusal.KIND)
            }
        } catch (problem: FileRefused) { throw problem } catch (_: Exception) { throw FileRefused(FileRefusal.BROKEN) }

        /** Office files with a password and those from before 2007 begin alike. Only the first name a part of theirs so. */
        fun older(source: FileSource): FileRefusal {
            val word = "EncryptedPackage".toByteArray(Charsets.UTF_16LE)
            val part = ByteArray(1 shl 20)
            var at = 0L
            while (at < source.size) {
                val n = source.read(at, part)
                if (n <= 0) break
                if ((0..n - word.size).any { i -> part[i] == word[0] && word.indices.all { part[i + it] == word[it] } }) return FileRefusal.PASSWORD
                at += maxOf(1, n - word.size)
            }
            return FileRefusal.OLD
        }
    }
}
