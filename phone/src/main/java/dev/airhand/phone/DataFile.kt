package dev.airhand.phone

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.Reader
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** A conversation as an export has it: one call of History, or what was written in the chat on one day. */
internal sealed class Talk {
    abstract val title: String
    abstract val at: Long
    /** What it is known by in the store: the key of the call, or those of the messages. */
    abstract val keys: List<String>

    class Line(val n: Int, val at: Long, val owner: Boolean, val kind: String, val typed: Boolean, val text: String, val full: String?)
    /** [summary]: as the store keeps it. */
    class Call(val key: String, val started: Long, val ended: Long, val seconds: Long?, val summary: Map<String, Any?>?, val lines: List<Line>) : Talk() {
        val narrative get() = (summary?.get("narrative") as? String)?.takeIf { it.isNotBlank() }
        override val title get() = ConversationArchive.title(narrative?.let { ChatText.plain(it) } ?: lines.firstOrNull()?.let { ChatText.plain(it.text, it.owner) }.orEmpty())
        override val at get() = started
        override val keys get() = listOf(key)
    }
    class Chat(val items: List<ChatItem>) : Talk() {
        override val title get() = title(items)
        override val at get() = (items.firstOrNull { it.owner } ?: items.first()).at
        override val keys get() = items.map { it.key }
    }
    override fun toString() = "Talk"

    fun map(): Map<String, Any?> = when (this) {
        is Call -> linkedMapOf("kind" to "call", "key" to key, "started" to started, "ended" to ended, "seconds" to seconds, "summary" to summary,
            "entries" to lines.map { linkedMapOf<String, Any?>("n" to it.n, "at" to it.at, "owner" to it.owner, "kind" to it.kind, "typed" to it.typed, "text" to it.text).apply { if (it.full != null) put("full", it.full) } })
        is Chat -> linkedMapOf("kind" to "chat", "messages" to items.map { EngineJson.read(it.write()) })
    }

    companion object {
        /** The owner's first words of the day. A day without any has the first thing that was said. */
        fun title(items: List<ChatItem>) = ConversationArchive.title((items.firstOrNull { it.owner && it.line.isNotBlank() } ?: items.firstOrNull { it.line.isNotBlank() })?.let { it.plain.ifBlank { it.line } } ?: "Photo")

        private val KEY = Regex("[0-9a-f-]{36}(?::\\d{1,6})?")
        private const val LATEST = 4_102_444_800_000
        fun time(raw: Any?) = (raw as Number).toLong().also { require(it in 1..LATEST) }

        /** From a file, so nothing is taken as it comes. Throws when it is not whole. */
        fun read(map: Map<String, Any?>): Talk = when (map["kind"]) {
            "call" -> {
                val lines = (map["entries"] as List<*>).map { raw ->
                    val e = raw as Map<*, *>
                    Line((e["n"] as Int).also { require(it > 0) }, time(e["at"]), e["owner"] as Boolean, SessionTranscript.Kind.valueOf(e["kind"] as String).name, e["typed"] as Boolean, e["text"] as String, e["full"] as String?)
                }
                require(lines.isNotEmpty() && lines.zipWithNext().all { (a, b) -> a.n < b.n })
                val (started, ended) = time(map["started"]) to time(map["ended"])
                require(started <= ended)
                Call((map["key"] as String).also { require(KEY.matches(it)) }, started, ended, (map["seconds"] as Number?)?.toLong()?.also { require(it in 0..10_000_000) },
                    (map["summary"] as Map<*, *>?)?.let { s -> linkedMapOf("narrative" to s["narrative"] as String, "carried" to (s["carried"] as List<*>).map { it as String }, "through" to s["through"] as Int) }, lines)
            }
            "chat" -> Chat((map["messages"] as List<*>).map { raw -> require((raw as Map<*, *>)["text"] is String); ChatItem.read(EngineJson.write(raw)).also { item ->
                time(item.at)
                require(item.pictures.all { it.width in 0..PIXELS && it.height in 0..PIXELS } && (item.files + item.quote?.files.orEmpty()).all { it.size >= 0 && it.count >= 0 && it.name.length <= 1_000 })
            } }.also { require(it.isNotEmpty()) })
            else -> error("Unknown kind")
        }
        private const val PIXELS = 100_000
    }
}

/** Why a file is refused. For the log only: the owner reads one sentence for all of them. */
internal class BadData(val why: Why) : Exception() {
    enum class Why { SIZE, ENTRIES, NAME, PICTURE, FORMAT, MISSING, TWICE, BROKEN }
}

/** The owner cancelled, or left the page. */
internal class DataStopped : Exception()

/**
 * The file of Setup › Export and import: a zip with the pictures first, then data.json, then a page for people. Written and read as a
 * stream, so that a large one never stands in the memory. A reader takes nothing on trust: every size is bounded while it is
 * unpacked, only the names that [DataWriter] gives are known, and what is not whole is refused.
 */
internal object DataFile {
    const val FORMAT = 1
    const val PAGE = "SpokenHand.html"
    /** Its name in a file that was written when the app was called AirHands. */
    const val OLD_PAGE = "AirHands.html"
    const val DATA = "data.json"
    const val FOLDER = "pictures/"

    /** Above anything the app can hold: the chat's pictures may take 500 MB. */
    class Limits(val file: Long = 1_200_000_000, val whole: Long = 2_000_000_000, val entries: Int = 100_000, val picture: Int = ChatPhotos.DRAWING_BYTES,
                 /** The characters of one conversation. */
                 val piece: Int = 16_000_000)

    /** What the first bytes say it is. Null: no picture of a kind the app keeps. */
    fun ending(bytes: ByteArray): String? {
        fun at(from: Int, vararg wanted: Int) = bytes.size >= from + wanted.size && wanted.indices.all { bytes[from + it].toInt() and 0xff == wanted[it] }
        return when {
            at(0, 0xff, 0xd8, 0xff) -> "jpg"
            at(0, 0x89, 0x50, 0x4e, 0x47) -> "png"
            at(0, 0x52, 0x49, 0x46, 0x46) && at(8, 0x57, 0x45, 0x42, 0x50) -> "webp"
            at(0, 0x47, 0x49, 0x46, 0x38) -> "gif"
            else -> null
        }
    }
}

/** Writes the parts in their order: every [picture], then [data], then [page], then [end]. */
internal class DataWriter(to: OutputStream) {
    private val zip = ZipOutputStream(to.buffered(1 shl 16))
    /** The pictures that are in the file, by the names the app has for them, with those they have here. */
    val pictures = LinkedHashMap<String, String>()

    /** False: it is no picture. */
    fun picture(name: String, bytes: ByteArray): Boolean {
        val file = "$name.${DataFile.ending(bytes) ?: return false}"
        if (pictures.put(name, file) != null) return true
        // They are packed already.
        zip.setLevel(Deflater.NO_COMPRESSION)
        zip.putNextEntry(ZipEntry(DataFile.FOLDER + file))
        zip.write(bytes)
        zip.closeEntry()
        return true
    }

    private fun entry(name: String, write: (java.io.Writer) -> Unit) {
        zip.setLevel(Deflater.DEFAULT_COMPRESSION)
        zip.putNextEntry(ZipEntry(name))
        zip.writer().buffered(1 shl 16).let { write(it); it.flush() }
        zip.closeEntry()
    }

    fun data(made: Long, talks: Sequence<Talk>, facts: List<PersonalFact>, words: List<Shortcuts.Custom>) = entry(DataFile.DATA) { out ->
        fun list(name: String, all: Sequence<Any?>) {
            out.write(",\n${ScreenJson.quote(name)}:[")
            all.forEachIndexed { i, one -> out.write(if (i == 0) "\n" else ",\n"); out.write(EngineJson.write(one)) }
            out.write("]")
        }
        out.write("{\"app\":${ScreenJson.quote(APP_NAME)},\"format\":${DataFile.FORMAT},\"made\":$made")
        list("pictures", pictures.keys.asSequence())
        list("conversations", talks.map { it.map() })
        // Without the contact's key and number: the phone that reads it asks its own contacts.
        list("memories", facts.asSequence().map { mapOf("key" to it.key, "value" to it.value, "short" to it.short, "at" to it.at, "photo" to it.photo.takeIf(pictures::containsKey).orEmpty()) })
        list("own_shortcuts", words.asSequence().map { mapOf("phrase" to it.phrase, "action" to it.action.name, "app" to it.app) })
        out.write("}\n")
    }

    fun page(write: (java.io.Writer) -> Unit) = entry(DataFile.PAGE, write)
    /** Only now is it a whole zip. */
    fun end() { zip.finish(); zip.flush() }
}

/** [alive] is asked all the time and ends the work with [DataStopped]. */
internal class DataReader(private val limits: DataFile.Limits = DataFile.Limits(), private val alive: () -> Boolean = { true }) {
    /** Gets what the file has, in its order. A talk is known by its place among the talks. */
    interface Sight {
        fun picture(name: String, bytes: ByteArray) {}
        fun talk(place: Int, talk: Talk) {}
        fun fact(place: Int, fact: PersonalFact) {}
        fun word(place: Int, word: Shortcuts.Custom) {}
    }
    /** What went wrong in a [Sight] is no fault of the file. */
    private class Theirs(override val cause: Exception) : Exception()
    private fun bad(why: BadData.Why): Nothing = throw BadData(why)
    private fun told(tell: () -> Unit) = try { tell() } catch (problem: Exception) { throw Theirs(problem) }

    /** Everything is checked, also what [sight] does not want. Throws [BadData] for anything that is not as [DataWriter] writes it. */
    fun read(from: InputStream, sight: Sight) {
        try { whole(from, sight) }
        catch (problem: BadData) { throw problem }
        catch (problem: DataStopped) { throw problem }
        catch (problem: Theirs) { throw problem.cause }
        catch (_: Exception) { if (!alive()) throw DataStopped(); bad(BadData.Why.BROKEN) }
    }

    private var unpacked = 0L
    /** One entry, counted while it is unpacked, whatever its header says. */
    private inner class Bounded(private val zip: InputStream) : InputStream() {
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }
        override fun read(to: ByteArray, from: Int, count: Int): Int {
            if (!alive()) throw DataStopped()
            val n = zip.read(to, from, count)
            if (n > 0) unpacked += n
            if (unpacked > limits.whole) bad(BadData.Why.SIZE)
            return n
        }
    }

    private fun whole(from: InputStream, sight: Sight) {
        unpacked = 0
        val source = Ending(from.buffered(1 shl 16))
        val zip = ZipInputStream(source)
        val pictures = HashSet<String>()
        var entries = 0
        var stage = 0
        while (true) {
            val name = (zip.nextEntry ?: break).name
            if (++entries > limits.entries) bad(BadData.Why.ENTRIES)
            val part = Bounded(zip)
            when (name) {
                DataFile.DATA -> { if (stage++ != 0) bad(BadData.Why.MISSING); data(part, pictures, sight) }
                DataFile.PAGE, DataFile.OLD_PAGE -> { if (stage++ != 1) bad(BadData.Why.MISSING); val rest = ByteArray(1 shl 16); while (part.read(rest) >= 0) Unit }
                else -> {
                    val (id, ending) = PICTURE.matchEntire(name)?.destructured ?: bad(BadData.Why.NAME)
                    if (stage != 0) bad(BadData.Why.MISSING)
                    if (!pictures.add(id)) bad(BadData.Why.TWICE)
                    val bytes = part.readNBytes(limits.picture + 1)
                    if (bytes.size > limits.picture) bad(BadData.Why.SIZE)
                    if (DataFile.ending(bytes) != ending) bad(BadData.Why.PICTURE)
                    told { sight.picture(id, bytes) }
                }
            }
        }
        if (stage != 2 || !source.whole()) bad(BadData.Why.MISSING)
    }

    /** Knows whether the file has its end: what was cut off behind the last entry is noticed as well. */
    private inner class Ending(from: InputStream) : java.io.FilterInputStream(from) {
        private var last = ByteArray(0)
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }
        override fun read(to: ByteArray, from: Int, count: Int): Int = super.read(to, from, count).also { n -> if (n > 0) last = (last + to.copyOfRange(maxOf(from, from + n - END), from + n)).let { it.copyOfRange(maxOf(0, it.size - END), it.size) } }
        fun whole(): Boolean {
            val rest = ByteArray(1 shl 16)
            while (read(rest, 0, rest.size) >= 0) if (!alive()) throw DataStopped()
            return last.size == END && last[0] == 'P'.code.toByte() && last[1] == 'K'.code.toByte() && last[2].toInt() == 5 && last[3].toInt() == 6
        }
    }

    private fun data(from: InputStream, pictures: Set<String>, sight: Sight) {
        // A decoder of its own refuses what is no UTF-8, where a plain reader would put other letters.
        val pieces = Pieces(java.io.InputStreamReader(from, Charsets.UTF_8.newDecoder()))
        var format = 0L
        val named = HashSet<String>()
        val keys = HashSet<String>()
        val things = HashSet<String>()
        val places = IntArray(3)
        fun known(once: HashSet<String>, name: String) { if (!once.add(name)) bad(BadData.Why.TWICE) }
        fun map(text: String) = EngineJson.read(text, strict = true) ?: bad(BadData.Why.BROKEN)
        val lists = HashSet<String>()
        pieces.walk({ name -> known(lists, name) }) { name, text, listed ->
            if (name == "format") { format = text.toLong(); if (format != DataFile.FORMAT.toLong()) bad(BadData.Why.FORMAT) }
            else if (name in LISTS) {
                if (!listed || format == 0L) bad(BadData.Why.FORMAT)
                when (name) {
                    "pictures" -> known(named, ScreenJson.parse(text, strict = true) as String)
                    "conversations" -> Talk.read(map(text)).let { talk ->
                        talk.keys.forEach { known(keys, it) }
                        // A picture belongs to one message, as in the app: deleting that deletes it.
                        if (talk is Talk.Chat) talk.items.forEach { item -> item.things.forEach { known(things, it) } }
                        told { sight.talk(places[0]++, talk) }
                    }
                    "memories" -> map(text).let { m ->
                        val fact = PersonalFact(m["key"] as String, m["value"] as String, short = m["short"] as Boolean, photo = m["photo"] as String, at = (m["at"] as Number).toLong().also { if (it != 0L) Talk.time(it) })
                        if (fact.photo.isNotEmpty()) { if (fact.photo !in named) bad(BadData.Why.MISSING); known(things, fact.photo) }
                        told { sight.fact(places[1]++, fact) }
                    }
                    else -> map(text).let { m ->
                        val word = Shortcuts.Custom(m["phrase"] as String, Shortcuts.Action.valueOf(m["action"] as String), m["app"] as String)
                        told { sight.word(places[2]++, word) }
                    }
                }
            }
        }
        if (format == 0L || !lists.containsAll(LISTS) || named != pictures) bad(BadData.Why.MISSING)
    }

    /** Goes through one JSON object and hands on each value, and of a list each element, as it is written, so that only one of them stands in the memory. */
    private inner class Pieces(private val from: Reader) {
        private val room = CharArray(1 shl 15)
        private var end = 0
        private var at = 0
        /** -1 at the end. */
        private fun next(): Int { if (at == end) { end = from.read(room); at = 0; if (end <= 0) { end = 0; return -1 } }; return room[at].code }
        private fun take(): Char { val c = next(); if (c < 0) bad(BadData.Why.BROKEN); at++; return c.toChar() }
        private fun space() { while (next().let { it >= 0 && it.toChar() in " \t\r\n" }) at++ }
        private fun want(c: Char) { space(); if (take() != c) bad(BadData.Why.BROKEN) }
        private fun comes(c: Char): Boolean { space(); return (next() == c.code).also { if (it) at++ } }

        private fun piece(): String {
            space()
            val out = StringBuilder()
            var depth = 0
            var quoted = false
            while (true) {
                if (!quoted && depth == 0 && out.isNotEmpty() && next().let { it < 0 || it.toChar() in ",]} \t\r\n" }) break
                val c = take()
                out.append(c)
                if (out.length > limits.piece) bad(BadData.Why.SIZE)
                if (quoted) { if (c == '\\') out.append(take()) else if (c == '"') quoted = false }
                else when (c) { '"' -> quoted = true; '{', '[' -> depth++; '}', ']' -> if (--depth < 0) bad(BadData.Why.BROKEN) }
                if (!quoted && depth == 0 && c in "\"}]") break
            }
            return out.toString()
        }

        fun walk(begins: (String) -> Unit, one: (name: String, text: String, listed: Boolean) -> Unit) {
            want('{')
            if (!comes('}')) {
                do {
                    val name = ScreenJson.parse(piece(), strict = true) as String
                    begins(name)
                    want(':')
                    if (!comes('[')) one(name, piece(), false)
                    else if (!comes(']')) { do { one(name, piece(), true) } while (comes(',')); want(']') }
                } while (comes(','))
                want('}')
            }
            space()
            if (next() >= 0) bad(BadData.Why.BROKEN)
        }
    }

    private companion object {
        /** The size of a zip's last record. */
        const val END = 22
        val PICTURE = Regex("pictures/([0-9a-f]{8}-[0-9a-f-]{27}|[0-9a-f]{32})\\.(jpg|png|webp|gif)")
        val LISTS = setOf("pictures", "conversations", "memories", "own_shortcuts")
    }
}

/** A file on its way in, without a name on the disk: Android removes it with the app's process, whatever happens. */
internal class DataHeld private constructor(private val file: java.io.RandomAccessFile) : java.io.Closeable {
    fun open(): InputStream = java.nio.channels.Channels.newInputStream(file.channel.position(0))
    override fun close() = file.close()

    companion object {
        fun take(from: InputStream, folder: java.io.File, most: Long, alive: () -> Boolean): DataHeld {
            folder.listFiles { f -> f.name.startsWith(NAME) }.orEmpty().forEach { it.delete() }
            val name = java.io.File.createTempFile(NAME, null, folder)
            val file = java.io.RandomAccessFile(name, "rw")
            try {
                if (!name.delete()) throw IOException()
                val part = ByteArray(1 shl 16)
                var size = 0L
                while (true) {
                    if (!alive()) throw DataStopped()
                    val n = from.read(part)
                    if (n < 0) return DataHeld(file)
                    size += n
                    if (size > most) throw BadData(BadData.Why.SIZE)
                    file.write(part, 0, n)
                }
            } catch (problem: Exception) { file.close(); name.delete(); throw problem }
        }
        private const val NAME = "import"
    }
}
