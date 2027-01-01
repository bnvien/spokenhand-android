package dev.airhand.phone

import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The three groups of Setup › Export and import, in their order. */
internal enum class DataKind(val title: String) { TALKS("Conversations"), FACTS("Memories"), WORDS("Shortcuts") }

/** One row of a list. [id]: its name while the page is open. It never leaves the process. */
internal class DataRow(val id: String, val title: String, private val under: String, val state: State = State.NEW) {
    enum class State(val words: String) { NEW(""), HERE("Already here"), OTHER("Different on this phone"), REFUSED("Can’t be added"), OFF("Memory is off") }
    val free get() = state == State.NEW
    val detail get() = if (free) under else state.words
    override fun toString() = "DataRow(${state.name})"
}

/** The saved things cannot be read or written now, as on a phone that was locked. */
internal class DataClosed : Exception()

/**
 * What an export takes out of the app and how an import gets into it. It works on the stores themselves and starts nothing: an
 * imported message is in the chat as one that was answered long ago. Off the main thread.
 *
 * A conversation is what the owner knows as one: each call that History lists, and of the chat each day on which something was written.
 */
internal class DataCopy(private val archive: ConversationArchive, private val chat: ChatStore, private val photos: ChatPhotos, private val files: ChatFiles?, private val book: PersonalMemory,
                        /** The call going on: it is not over, so it is not saved whole. */
                        private val live: () -> String? = { null },
                        /** The calls the running app still knows, saved or not. */
                        private val known: () -> Set<String> = { emptySet() },
                        /** A picture can really be opened, and is not too large to be. */
                        private val opens: (ByteArray) -> Boolean, private val zone: () -> ZoneId = ZoneId::systemDefault, private val now: () -> Long = System::currentTimeMillis,
                        private val limits: DataFile.Limits = DataFile.Limits()) {
    private val memory = MemoryConversation(book)

    // ---- What is here

    /** A conversation without its words. [call]: its key. [items]: the keys of its messages, the oldest first. */
    class Kept(val id: String, val at: Long, val title: String, val call: String?, val items: List<String>)
    /** [talks] and [facts] null: they cannot be read. The newest first. */
    class Own(val talks: List<Kept>?, val facts: List<PersonalFact>?, val words: List<Shortcuts.Custom>, private val day: (Long) -> String) {
        fun rows(kind: DataKind): List<DataRow>? = when (kind) {
            DataKind.TALKS -> talks?.map { DataRow(it.id, it.title, day(it.at)) }
            DataKind.FACTS -> facts?.map { DataRow(it.description, it.description, term(it)) }
            DataKind.WORDS -> words.map { DataRow(it.phrase, "“${it.phrase}”", it.description) }
        }
        val whole get() = talks != null && facts != null
        /** What could not be read, from [again]. The rest stays as the owner saw it. */
        fun filled(again: Own) = Own(talks ?: again.talks, facts ?: again.facts, words, day)
    }

    fun own() = Own(runCatching(::talks).getOrNull(), runCatching { book.list().asReversed().sortedByDescending { it.at } }.getOrNull(), Shortcuts.custom, ::day)

    private fun day(at: Long): String {
        val today = Instant.ofEpochMilli(now()).atZone(zone()).toLocalDate()
        return when (date(at)) { today -> "Today"; today.minusDays(1) -> "Yesterday"; else -> ListDate.day(at, now(), zone()) }
    }
    private fun date(at: Long): LocalDate = Instant.ofEpochMilli(at).atZone(zone()).toLocalDate()

    /** A message without its words, but for the beginning of the line. */
    private class Mark(val key: String, val at: Long, val to: String, val item: ChatItem)

    private fun talks(): List<Kept> {
        val open = live()
        val calls = (archive.list() ?: throw DataClosed()).filter { it.key != open && it.entries > 0 }.map { Kept("c" + it.id, it.started, it.firstLine.ifBlank { "Call" }, it.key, emptyList()) }
        chat.collect()
        val marks = use { store, key ->
            val all = ArrayList<Mark>()
            var before = Long.MAX_VALUE
            var part = PART
            while (true) {
                val rows = store.chat(before, part)
                // Those of one moment stay together: the last moment of a full part is read again with the next.
                val whole = if (rows.size < part) rows else rows.filter { it.at > rows.last().at }
                if (whole.isEmpty() && rows.isNotEmpty()) { part *= 2; continue }
                for (row in whole) ChatItem.read(key.open(row.body)).let { all += Mark(row.key, row.at, it.to, brief(it)) }
                if (rows.size < part) break
                before = whole.last().at
                part = PART
            }
            all.apply { reverse() }
        }
        // An answer, and the mark of a message that was taken back, belong to the day of the question, also after midnight.
        val days = HashMap<String, LocalDate>()
        val groups = sortedMapOf<LocalDate, MutableList<Mark>>()
        for (mark in marks) (days[mark.to] ?: date(mark.at)).let { days[mark.key] = it; groups.getOrPut(it) { mutableListOf() } += mark }
        return (calls + groups.values.filter { g -> g.any { it.item.kind != ChatItem.Kind.CANCELLED } }.map { g ->
            val first = g.firstOrNull { it.item.owner } ?: g.first()
            Kept("d" + first.key, first.at, Talk.title(g.map { it.item }), null, g.map { it.key })
        }).sortedByDescending { it.at }
    }
    /** For the title only. */
    private fun brief(item: ChatItem) = ChatItem(item.key, item.at, item.kind, SessionThread.clip(item.text, 400), files = item.files)

    private fun <T> use(write: Boolean = false, block: (ArchiveStore, MemoryKey) -> T): T {
        class Box(val value: T)
        return (archive.chat(if (write) "import" else "export", write) { store, key -> Box(block(store, key)) } ?: throw DataClosed()).value
    }

    // ---- Out

    /** Null: it was deleted meanwhile. [inside]: what the file has, by the ids of the chat's bubbles. */
    private fun talk(kept: Kept, inside: Set<String>): Talk? = use { store, key ->
        if (kept.call != null) store.session(kept.call)?.let { s ->
            val lines = store.entries(s.id, Int.MIN_VALUE, Int.MAX_VALUE).map { Talk.Line(it.n, it.at, it.owner, it.kind, it.typed, key.open(it.body), it.full?.let(key::open)) }
            if (lines.isEmpty()) null else Talk.Call(s.key, s.started, s.ended, s.seconds, s.summary?.let { sealed -> runCatching { EngineJson.read(key.open(sealed)) }.getOrNull() }, lines)
        } else {
            fun item(of: String) = store.chatItem(of)?.let { ChatItem.read(key.open(it.body)) }
            // What keeps a message from researchers can lie in another one that is not in the file, so it is written down with each.
            // After that a quote goes when its own message is not in the file: the owner left those words out, or deleted them.
            fun stays(q: ChatItem.Quote) = q.key in inside && (store.chatItem(q.key) != null || store.session(q.key.removePrefix(CALL)) != null)
            kept.items.mapNotNull(::item).map { it.copy(private = ChatScreen.private(it, of = ::item), quote = it.quote?.takeIf(::stays)?.let { q -> ChatScreen.marked(q, ::item) }) }
                .takeIf { it.isNotEmpty() }?.let { Talk.Chat(it) }
        }
    }

    /** Writes all of [seen] but what [without] names, and closes nothing. [share]: how much is done, of 100. Returns how many pictures are missing, because they are
     * on the phone and could not be read. */
    fun write(to: OutputStream, seen: Own, without: Map<DataKind, Set<String>>, alive: () -> Boolean, share: (Int) -> Unit): Int {
        // A list that could not be read when the page opened must not be left out in silence.
        val own = if (seen.whole) seen else seen.filled(own())
        if (!own.whole) throw DataClosed()
        fun <T> left(kind: DataKind, all: List<T>?) = all.orEmpty().zip(own.rows(kind).orEmpty()).filter { (_, row) -> row.id !in without[kind].orEmpty() }.map { it.first }
        // As they came: an import then puts what belongs to one moment in the same order.
        val talks = left(DataKind.TALKS, own.talks).asReversed()
        val facts = left(DataKind.FACTS, own.facts).let { some -> if (some.isEmpty()) some else runCatching { book.list() }.getOrElse { throw DataClosed() }.filter { it in some } }
        val words = left(DataKind.WORDS, own.words)
        val steps = maxOf(1, talks.size * 10)
        var done = 0
        fun step(by: Int) { done += by; share(done * 100 / steps) }
        fun live() { if (!alive()) throw DataStopped() }
        val inside = talks.flatMap { if (it.call != null) listOf(CALL + it.call) else it.items }.toSet()
        fun all(list: List<Kept>, by: Int) = list.asSequence().mapNotNull { live(); talk(it, inside).also { step(by) } }
        val missing = HashSet<String>()
        val out = DataWriter(to)
        for (talk in all(talks, 8)) if (talk is Talk.Chat) for (name in talk.items.flatMap { it.allPhotos + it.pictures.map { p -> p.photo } }) {
            live()
            // Gone because the owner deleted it, or not readable because the phone was locked just now.
            val bytes = photos.read(name)
            if (bytes == null && archive.phoneLocked) throw DataClosed()
            if (if (bytes == null) photos.size(name) != null else !out.picture(name, bytes)) missing += name
        }
        for (fact in facts) if (fact.photo.isNotEmpty()) {
            live()
            val photo = book.photo(fact)
            if (photo == null && archive.phoneLocked) throw DataClosed()
            if (photo == null || !out.picture(fact.photo, photo.bytes)) missing += fact.photo
        }
        val made = now()
        out.data(made, all(talks, 1), facts, words)
        out.page { DataPage(it, out.pictures, missing, zone()).write(made, all(talks.asReversed(), 1), facts.asReversed().sortedByDescending { f -> f.at }, words, chat::gone) }
        live()
        out.end()
        return missing.size
    }

    // ---- In

    /** A conversation of the file. [fresh]: what of it is not here yet. [things]: the pictures of that. */
    class FoundTalk(val title: String, val at: Long, val fresh: Set<String>, val things: List<String>)
    /** [fact]: as this phone would keep it. */
    class FoundFact(val fact: PersonalFact, val state: DataRow.State)
    class FoundWord(val word: Shortcuts.Custom, val state: DataRow.State)
    class Found(val talks: List<FoundTalk>, val facts: List<FoundFact>, val words: List<FoundWord>, internal val sizes: Map<String, Int>, private val day: (Long) -> String) {
        private val lists = mapOf(
            DataKind.TALKS to talks.mapIndexed { i, it -> it.at to DataRow("$i", it.title, day(it.at), if (it.fresh.isEmpty()) DataRow.State.HERE else DataRow.State.NEW) }.sortedByDescending { it.first }.map { it.second },
            DataKind.FACTS to facts.mapIndexed { i, it -> it.fact.at to DataRow("$i", it.fact.description, term(it.fact), it.state) }.asReversed().sortedByDescending { it.first }.map { it.second },
            DataKind.WORDS to words.mapIndexed { i, it -> DataRow("$i", "“${it.word.phrase}”", it.word.description, it.state) })
        fun rows(kind: DataKind): List<DataRow> = lists.getValue(kind)
    }

    /** Goes through the whole file and changes nothing. Throws [BadData] when it cannot be imported. */
    fun check(from: InputStream, alive: () -> Boolean): Found {
        chat.collect()
        val talks = mutableListOf<FoundTalk>()
        val facts = mutableListOf<FoundFact>()
        val words = mutableListOf<FoundWord>()
        val sizes = HashMap<String, Int>()
        val here = runCatching { book.list() }.getOrElse { throw DataClosed() }
        val running = known()
        DataReader(limits, alive).read(from, object : DataReader.Sight {
            override fun picture(name: String, bytes: ByteArray) { if (!opens(bytes)) throw BadData(BadData.Why.PICTURE); sizes[name] = bytes.size }
            override fun talk(place: Int, talk: Talk) {
                val new = use { store, _ -> talk.keys.filter { if (talk is Talk.Call) it !in running && store.session(it) == null else store.chatItem(it) == null }.toSet() }
                // A message that is here stays as it is: nothing from outside marks it as taken back.
                val fresh = if (talk is Talk.Chat) new - talk.items.filter { it.kind == ChatItem.Kind.CANCELLED && it.to !in new }.map { it.key }.toSet() else new
                val things = if (talk is Talk.Chat) talk.items.filter { it.key in fresh }.flatMap { it.things } else emptyList()
                // Made by hand: deleting that message would delete a picture of another one.
                if (things.any { !chat.gone(it) }) throw BadData(BadData.Why.TWICE)
                talks += FoundTalk(talk.title, talk.at, fresh, things.filter(sizes::containsKey))
            }
            override fun fact(place: Int, fact: PersonalFact) {
                val own = memory.imported(fact)?.takeIf { fact.photo.isEmpty() || sizes.getValue(fact.photo) <= PersonalMemory.PHOTO_BYTES }
                facts += FoundFact(own ?: fact, when {
                    own == null -> DataRow.State.REFUSED
                    book.beside(own, here) == PersonalMemory.Beside.SAME -> DataRow.State.HERE
                    book.beside(own, here + facts.filter { it.state == DataRow.State.NEW }.map { it.fact }) != null -> DataRow.State.OTHER
                    !book.enabled() -> DataRow.State.OFF
                    else -> DataRow.State.NEW
                })
            }
            override fun word(place: Int, word: Shortcuts.Custom) {
                words += FoundWord(word, if (Shortcuts.has(word.phrase)) DataRow.State.HERE else if (word.phrase.length > MOST || word.app.length > MOST || Shortcuts.refusal(word.phrase, word.action, word.app) != null) DataRow.State.REFUSED else DataRow.State.NEW)
            }
        })
        return Found(talks, facts, words, sizes, ::day)
    }

    /**
     * Adds what of [found] is new and not in [without], all or nothing. The pictures come first, as files that no message names yet. The rest is one
     * step of the database, with Memory and the shortcuts at its end: whatever fails before leaves everything as it was. [open]: the same file again.
     */
    fun bring(open: () -> InputStream, found: Found, without: Map<DataKind, Set<String>>, alive: () -> Boolean, share: (Int) -> Unit) {
        fun chosen(kind: DataKind) = found.rows(kind).filter { it.free && it.id !in without[kind].orEmpty() }.map { it.id.toInt() }.toSet()
        val (talks, facts, words) = DataKind.entries.map(::chosen)
        val wanted = talks.flatMap { found.talks[it].things }.toSet()
        val seen = facts.mapNotNull { i -> found.facts[i].fact.photo.ifEmpty { null } }.toSet()
        photos.room(wanted.sumOf { found.sizes.getValue(it) + SEALED })
        if (seen.sumOf { found.sizes.getValue(it).toLong() } > PersonalMemory.PHOTOS_BYTES) throw PersonalMemory.Full(photos = true)
        fun live() { if (!alive()) throw DataStopped() }
        val placed = mutableListOf<String>()
        val pictures = HashMap<String, ByteArray>()
        var remembered = emptyList<PersonalFact>()
        var added = emptyList<Shortcuts.Custom>()
        try {
            if (wanted.isNotEmpty() || seen.isNotEmpty()) DataReader(limits, alive).read(open(), object : DataReader.Sight {
                override fun picture(name: String, bytes: ByteArray) {
                    if (name in wanted) { placed += name; photos.bring(name, bytes); share(placed.size * 80 / wanted.size) }
                    if (name in seen) pictures[name] = bytes
                }
            })
            use(write = true) { store, key -> runCatching { store.transaction {
                var done = 0
                DataReader(limits, alive).read(open(), object : DataReader.Sight {
                    override fun talk(place: Int, talk: Talk) {
                        if (place !in talks) return
                        when (talk) {
                            is Talk.Call -> if (store.session(talk.key) == null) call(talk, store, key)
                            is Talk.Chat -> store.putChat(talk.items.filter { it.key in found.talks[place].fresh }.map { chat.sealed(it, key) })
                        }
                        share(80 + ++done * 20 / talks.size)
                    }
                })
                live()
                if (facts.isNotEmpty()) remembered = book.bring(facts.sorted().map { i -> found.facts[i].fact.let { it to pictures[it.photo] } })
                if (words.isNotEmpty()) added = Shortcuts.bring(words.sorted().map { found.words[it].word })
                Unit
            } } }.getOrThrow()
        } catch (problem: Throwable) {
            // The files as well: no message names them.
            placed.forEach { runCatching { photos.remove(it) } }
            if (added.isNotEmpty()) runCatching { Shortcuts.remove(added) }
            if (remembered.isNotEmpty()) runCatching { book.remove(remembered) }
            throw problem
        }
    }

    private fun call(talk: Talk.Call, store: ArchiveStore, key: MemoryKey) {
        val said = talk.summary?.let { s -> (listOf(s["narrative"]) + (s["carried"] as List<*>).map { FROM.replace(it as String, "") }).joinToString(" ") }
        val id = store.saveSession(talk.key, talk.started, talk.ended, talk.summary?.let { key.seal(EngineJson.write(it)) }, said?.let(key::doc))
        talk.seconds?.let { store.length(id, it) }
        store.putEntries(id, talk.lines.map { NewEntry(it.n, it.at, it.owner, it.kind, it.typed, "${it.kind}|${it.typed}|0", key.seal(it.text), it.full?.let(key::seal), key.entryDoc(it.text, it.full)) })
    }

    private companion object {
        const val PART = 500
        /** What the id of a call's bubble begins with ([Bubble.id]). */
        const val CALL = "call:"
        /** What sealing adds to a picture. */
        const val SEALED = 29L
        /** Of a phrase and of an app's name. */
        const val MOST = 300
        val FROM = Regex(" \\(from #\\d+\\)$")
        fun term(fact: PersonalFact) = (if (fact.short) "Short term" else "Long term") + if (fact.photo.isEmpty()) "" else " · photo"
    }
}
