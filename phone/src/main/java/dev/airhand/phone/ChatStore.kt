package dev.airhand.phone

import java.io.File

/** One bubble of the chat that is not a call: what was typed, an answer to it, a text asked for in a call, or a failure. */
internal data class ChatItem(val key: String, val at: Long, val kind: Kind, val text: String, val quote: Quote? = null,
                             /** Its photo's file in [ChatPhotos], or empty. */
                             val photo: String = "",
                             /** The typed message this answers. */
                             val to: String = "",
                             /** The whole answer from a web search. */
                             val webAnswer: Boolean = false,
                             /** The earlier messages that this one answer takes in, or did not reach: [to] changed them. The oldest first. */
                             val also: List<String> = emptyList(),
                             /** Found on the web for an answer: one stands in the bubble, several in a row below it. */
                             val pictures: List<Picture> = emptyList(),
                             /** More photos of a message, after [photo]. */
                             val photos: List<String> = emptyList(),
                             /** The files of a message. */
                             val files: List<FileRef> = emptyList(),
                             /** It rests on a file or a saved detail, so it stays private, also after a restart. */
                             val private: Boolean = false) {
    /** [photo]: its file in [ChatPhotos]. [page]: where it was found. [about]: that page's words for it, clipped. */
    data class Picture(val photo: String, val page: String, val about: String, val width: Int, val height: Int) {
        val site get() = webAddress(page)?.host?.let(FoundPicture::site).orEmpty()
        override fun toString() = "Picture"
    }
    /** A file in [ChatFiles]. [count]: its pages, sheets or slides, 0 when they are not known. */
    data class FileRef(val id: String, val name: String, val kind: FileKind, val size: Long, val count: Int = 0) {
        /** What stands below its name. */
        val detail get() = if (count > 0) "$count ${kind.unit}${if (count == 1) "" else "s"}" else if (size < 1_000_000) "${maxOf(1, size / 1_000)} KB" else "%.1f MB".format(java.util.Locale.ROOT, size / 1e6)
        /** As the planner reads of it. The name is a file's, so it is data. */
        fun told() = "“${SessionThread.clip(unquoted(name), 120)}” (${kind.said}${if (count > 0) ", $detail" else ""}), id $id"
        fun map() = mapOf("id" to id, "name" to name, "kind" to kind.name, "size" to size, "count" to count)
        override fun toString() = "FileRef(${kind.name})"
        companion object {
            fun read(map: Map<*, *>) = FileRef((map["id"] as String).also { require(NAME.matches(it)) }, map["name"] as String, FileKind.valueOf(map["kind"] as String),
                (map["size"] as Number).toLong(), (map["count"] as Number).toInt())
        }
    }
    /** All of a message's own photos. */
    val allPhotos get() = listOf(photo).filter { it.isNotEmpty() } + photos
    val plain get() = ChatText.plain(text, owner)
    /** A message as one line: its words, or what it consists of. */
    val line get() = text.ifBlank { files.joinToString(", ") { it.name } }
    /** CANCELLED: the owner took back the message [to] before it was answered. The chat marks that message and shows no bubble. */
    enum class Kind { TYPED, ANSWER, FROM_CALL, FAILED, CANCELLED }
    /** What a message replies to, word for word: a part or the whole of the bubble [key]. [private]: whether that was private when the reply was sent, since the
     * bubble can be deleted later. Null in replies from before 4.16.5. */
    data class Quote(val who: String, val text: String, val key: String = "", val photo: String = "", val photos: List<String> = emptyList(), val files: List<FileRef> = emptyList(), val private: Boolean? = null) {
        val allPhotos get() = listOf(photo).filter { it.isNotEmpty() } + photos
        override fun toString() = "Quote"
        fun map() = mapOf("who" to who, "text" to text, "key" to key, "photo" to photo) +
            (if (photos.isEmpty()) emptyMap() else mapOf("photos" to photos)) + (if (files.isEmpty()) emptyMap() else mapOf("files" to files.map { it.map() })) + if (private == null) emptyMap() else mapOf("private" to private)
        companion object {
            fun read(q: Map<*, *>) = Quote(OwnName.stored(q["who"] as String), q["text"] as String, q["key"] as String, q["photo"] as String, names(q["photos"]), files(q["files"]), q["private"] as? Boolean)
        }
    }

    val owner get() = kind == Kind.TYPED
    /** What the planner reads of it later: the sentence, then each picture with its id and its page's words, which are data. */
    val told get() = told { false }
    /** [gone]: what the owner deleted while the message stayed. */
    fun told(gone: (String) -> Boolean) = (listOf(text) + pictures.map { p -> "[picture ${p.photo} from ${p.site.ifEmpty { "the web" }}" + (if (p.about.isEmpty()) "" else ", its page says “${p.about}”") + (if (gone(p.photo)) DELETED else "") + "]" })
        .filter { it.isNotBlank() }.joinToString(" ")
    /** Every photo, picture and file of its own, by its id. */
    val things get() = allPhotos + pictures.map { it.photo } + files.map { it.id }
    // The words never reach a log through a data class.
    override fun toString() = "ChatItem(${kind.name})"

    fun write(): String = EngineJson.write(linkedMapOf<String, Any?>("key" to key, "at" to at, "kind" to kind.name, "text" to text).apply {
        quote?.let { put("quote", it.map()) }
        if (photo.isNotEmpty()) put("photo", photo)
        if (to.isNotEmpty()) put("to", to)
        if (webAnswer) put("web_answer", true)
        if (also.isNotEmpty()) put("also", also)
        if (pictures.isNotEmpty()) put("pictures", pictures.map { mapOf("photo" to it.photo, "page" to it.page, "about" to it.about, "width" to it.width, "height" to it.height) })
        if (photos.isNotEmpty()) put("photos", photos)
        if (files.isNotEmpty()) put("files", files.map { it.map() })
        if (private) put("private", true)
    })

    companion object {
        /** What the planner reads after a thing that is gone while its message stayed. */
        const val DELETED = ", deleted by the owner: it cannot be read or seen any more"
        /** For words that stand between “ and ”: nothing in them can end the quotation. */
        fun unquoted(text: String) = text.replace('”', ' ').replace('“', ' ')
        fun fresh() = java.util.UUID.randomUUID().toString()
        /** A message is taken back once, so its mark has a key that follows from its own. */
        fun cancelledKey(of: String) = java.util.UUID.nameUUIDFromBytes("cancelled:$of".toByteArray()).toString()
        fun cancelled(item: ChatItem, at: Long) = ChatItem(cancelledKey(item.key), at, Kind.CANCELLED, "", to = item.key)
        val NAME = Regex("[0-9a-f-]{36}")
        private fun names(raw: Any?) = (raw as? List<*>).orEmpty().map { one -> (one as String).also { require(NAME.matches(it)) } }
        private fun files(raw: Any?) = (raw as? List<*>).orEmpty().map { FileRef.read(it as Map<*, *>) }

        fun read(json: String): ChatItem {
            val map = checkNotNull(EngineJson.read(json))
            fun words(name: String) = map[name] as? String ?: ""
            return ChatItem(words("key").also { require(NAME.matches(it)) }, (map.getValue("at") as Number).toLong(), Kind.valueOf(words("kind")), words("text"),
                (map["quote"] as? Map<*, *>)?.let(Quote::read),
                words("photo").also { require(it.isEmpty() || NAME.matches(it)) }, words("to"), map["web_answer"] == true || map["research"] == true,
                (map["also"] as? List<*>).orEmpty().filterIsInstance<String>(),
                (map["pictures"] as? List<*>).orEmpty().map { one ->
                    val p = one as Map<*, *>
                    Picture((p["photo"] as String).also { require(NAME.matches(it)) }, p["page"] as String, p["about"] as String, (p["width"] as Number).toInt(), (p["height"] as Number).toInt())
                }, names(map["photos"]), files(map["files"]), map["private"] == true)
        }
    }
}

/**
 * Where everything for the chat goes first: one sealed file for each item, on the disk before [put] returns true, on a
 * locked phone too. [take] moves them into the conversation store once the phone is unlocked. An item is removed here only after
 * the store holds it, and the store knows its key, so a crash in between neither loses nor doubles it.
 */
internal class ChatOutbox(private val folder: File, private val seal: Sealer) {
    private fun file(key: String) = File(folder, "$key.sealed")

    @Synchronized fun put(item: ChatItem): Boolean = runCatching {
        check(folder.isDirectory || folder.mkdirs())
        DurableFile.write(file(item.key), seal.seal(item.write().toByteArray()))
    }.onFailure { runCatching { android.util.Log.w("AirhandMemory", "Chat item not stored reason=${it.javaClass.simpleName}") } }.isSuccess

    fun waiting(): Int = files().size
    fun has(key: String) = file(key).isFile
    private fun files() = folder.listFiles().orEmpty().filter { it.name.endsWith(".sealed") }

    /** Hands every item that can be opened to [store], and removes those it took. What cannot be opened stays where it is. */
    @Synchronized fun take(store: (List<ChatItem>) -> Boolean): Int {
        val opened = files().mapNotNull { file ->
            runCatching { file to ChatItem.read(String(seal.open(file.readBytes()))) }
                .onFailure { runCatching { android.util.Log.w("AirhandMemory", "Chat item not opened reason=${it.javaClass.simpleName}") } }.getOrNull()
        }
        if (opened.isEmpty() || !store(opened.map { it.second })) return 0
        opened.forEach { it.first.delete() }
        return opened.size
    }

    /** Whether it was here. */
    @Synchronized fun remove(key: String) = file(key).delete()
}

/** The chat's photos, each a sealed file of its own, one as large as a picture in Memory, or as a saved drawing may be, and all together with the
 * room of the chat's files. They open only on an unlocked phone. */
internal class ChatPhotos(private val folder: File, private val sealer: Sealer,
                          /** Seals on a locked phone too, for a picture that an answer brings meanwhile. */
                          private val locked: Sealer? = null, private val most: Long = PHOTOS_BYTES) {
    class Full : Exception()
    companion object {
        /** All photos of the chat together. Memory has its own, smaller room. */
        const val PHOTOS_BYTES = ChatFiles.FILES_BYTES
        /** One page with a drawing on it, in the screen's own pixels. A planner gets it smaller ([ChatPictures.lent]). */
        const val DRAWING_BYTES = 3 * 1024 * 1024
        const val NO_ROOM = "There is no room for more photos. Delete some in Setup › History."
        /** The first byte of a file that [locked] sealed. The others begin with [AesGcm]'s version. */
        private const val LOCKED: Byte = 76
    }

    /** Returns the photo's name. */
    @Synchronized fun add(bytes: ByteArray, limit: Int = PersonalMemory.PHOTO_BYTES): String {
        require(bytes.size in 1..limit)
        val sealed = try { sealer.seal(bytes) } catch (problem: Exception) { byteArrayOf(LOCKED) + (locked ?: throw problem).seal(bytes) }
        room(sealed.size.toLong())
        check(folder.isDirectory || folder.mkdirs())
        return ChatItem.fresh().also { DurableFile.write(File(folder, it), sealed) }
    }

    /** Throws [Full] when so many more bytes have no place here. */
    @Synchronized fun room(bytes: Long) { if (folder.listFiles().orEmpty().sumOf { it.length() } + bytes > most) throw Full() }

    /** A picture of an import, under the name its message knows. Whoever brings many asks for their [room] first. */
    @Synchronized fun bring(name: String, bytes: ByteArray) {
        require(ChatItem.NAME.matches(name) && bytes.size in 1..DRAWING_BYTES)
        check(folder.isDirectory || folder.mkdirs())
        check(!File(folder, name).exists())
        DurableFile.write(File(folder, name), sealer.seal(bytes))
    }

    @Synchronized fun read(name: String): ByteArray? = if (name.isEmpty()) null else runCatching {
        val sealed = File(folder, name).readBytes()
        if (locked != null && sealed.firstOrNull() == LOCKED) locked.open(sealed.copyOfRange(1, sealed.size)) else sealer.open(sealed)
    }.getOrNull()
    @Synchronized fun remove(name: String) { if (name.isNotEmpty()) File(folder, name).delete() }
    /** The bytes it takes, or null when it is gone. Also on a locked phone. */
    fun size(name: String): Long? = if (!ChatItem.NAME.matches(name)) null else File(folder, name).takeIf { it.isFile }?.length()
    /** A photo that no message names was left by a crash or a message that was never sent. */
    @Synchronized fun sweep(named: Set<String>) { folder.listFiles().orEmpty().filter { it.name !in named }.forEach { it.delete() } }
}

/** One bubble of the page: an [item] or a [call]. [gone]: which of its photos and files were deleted while it stayed. */
internal class Bubble(val at: Long, val item: ChatItem? = null, val call: Call? = null, val gone: Set<String> = emptySet()) {
    /** [row]: its place in the conversation store, for its transcript. [text]: its summary, or its first words without one. */
    data class Call(val row: Long, val key: String, val seconds: Long, val text: String, val owner: Boolean = false)
    val plain get() = item?.plain ?: ChatText.plain(call!!.text, call.owner)
    val id get() = item?.key ?: "call:" + checkNotNull(call).key
}

/** The chat as the page shows it: items and calls in one order. Off the main thread. */
internal class ChatStore(private val archive: ConversationArchive, private val outbox: ChatOutbox, private val photos: ChatPhotos,
                         /** The conversation of a call that is still open. It has no bubble yet. */
                         private val live: () -> String? = { null }, private val files: ChatFiles? = null,
                         /** Something was deleted: whatever else of it lies on the phone goes too. */
                         private val erased: (String) -> Unit = {}) {
    /** Something is new, changed or gone. From any thread. */
    @Volatile var changed: () -> Unit = {}

    /** True once [item] is sealed on the disk. On an unlocked phone it joins the store at once. */
    fun add(item: ChatItem): Boolean {
        if (!outbox.put(item)) return false
        collect()
        changed()
        return true
    }

    fun waits() = outbox.waiting() > 0

    /** Moves what waits in the outbox into the store. Does nothing on a locked phone. */
    fun collect() {
        if (outbox.waiting() == 0 || archive.phoneLocked) return
        val taken = archive.chat("collect", write = true) { store, key ->
            outbox.take { items ->
                store.transaction {
                    store.putChat(items.map { sealed(it, key) })
                }
                true
            }
        }
        if (taken != null && taken > 0) changed()
    }

    /** An item as the store keeps it. */
    internal fun sealed(item: ChatItem, key: MemoryKey) = NewChat(item.key, item.at, item.owner, item.kind.name, key.seal(item.write()), key.doc(words(item)))

    /** What the search finds a bubble by. A file is found by its name. */
    private fun words(item: ChatItem) = item.plain + (item.quote?.let { " " + it.text } ?: "") + item.files.joinToString("") { " " + it.name }
    private fun read(row: StoredChat, key: MemoryKey) = ChatItem.read(key.open(row.body))

    /** The newest [count] bubbles before [before], oldest first. Null while the store cannot be read. */
    fun page(before: Long = Long.MAX_VALUE, count: Int = PAGE): List<Bubble>? {
        collect()
        return archive.chat("page") { store, key ->
            val items = store.chat(before, count + 8).map { row -> read(row, key).let { item -> Bubble(row.at, item = item, gone = item.things.filter(::gone).toSet()) } }
            val open = live()
            val calls = store.calls(before, count + 8).filter { it.key != open }.map { Bubble(it.ended, call = call(it, store, key)) }
            val all = (items + calls).sortedByDescending { it.at }
            // Bubbles of one moment stay together: the next part begins before that moment.
            val edge = all.getOrNull(count - 1)?.at ?: Long.MIN_VALUE
            all.takeWhile { it.at >= edge }.reversed()
        }
    }

    /** Everything from [from] on, for a jump to an older bubble. */
    fun since(from: Long, before: Long): List<Bubble>? {
        val all = ArrayDeque<Bubble>()
        var at = before
        while (true) {
            val part = page(at) ?: return null
            part.asReversed().forEach(all::addFirst)
            if (part.size < PAGE || part.first().at < from) return all.toList()
            at = part.first().at
        }
    }

    /** What the page shows already, from its oldest bubble at [from] on, with what is new since. Nothing older, or the page would get
     * longer with every look. */
    fun onward(from: Long): List<Bubble>? = since(from, Long.MAX_VALUE)?.dropWhile { it.at < from }

    private fun call(s: StoredSession, store: ArchiveStore, key: MemoryKey): Bubble.Call {
        val summary = s.summary?.let { runCatching { EngineJson.read(key.open(it))?.get("narrative") as? String }.getOrNull() }?.takeIf { it.isNotBlank() }
        val text = summary ?: store.first(s.id, 8).firstOrNull { it.owner }?.let { SessionThread.clip(key.open(it.body), 160) } ?: ""
        return Bubble.Call(s.id, s.key, s.seconds ?: ((s.ended - s.started) / 1000), text, owner = summary == null)
    }

    /** The newest items and calls as words, for a planner that knows nothing of them yet. Oldest first. With Save conversations off no
     * planner is told of a saved call, as the switch says. The page still shows it. */
    fun recent(bytes: Int = RECENT_BYTES): List<Bubble> {
        var room = bytes
        return page(count = RECENT).orEmpty().filter { it.call == null || archive.enabled() }.asReversed().takeWhile { b ->
            room -= SessionTranscript.bytes(b.item?.text ?: b.call!!.text)
            room >= 0
        }.reversed()
    }

    /** The owner took back the message [key] before it was answered. */
    fun cancelled(key: String) = item(ChatItem.cancelledKey(key)) != null

    fun item(key: String): ChatItem? = archive.chat("item") { store, memory -> store.chatItem(key)?.let { read(it, memory) } }
    /** Those of [keys] that are no longer in the chat. While it cannot be read, none is known to be. */
    fun missing(keys: Collection<String>): Set<String> {
        if (keys.isEmpty()) return emptySet()
        collect()
        return archive.chat("missing") { store, _ -> keys.filter { !outbox.has(it) && store.chatItem(it) == null }.toSet() }.orEmpty()
    }
    fun photo(name: String) = photos.read(name)

    /** At the app's start, before a message can be sent: removes photos and files that a crash left without one. */
    fun sweepPhotos() {
        collect()
        // What still waits may name a photo that the store does not know yet.
        if (outbox.waiting() > 0) return
        val items = archive.chat("photos") { store, key -> store.chat(Long.MAX_VALUE, Int.MAX_VALUE).map { row -> read(row, key) } } ?: return
        photos.sweep(items.flatMap { item -> item.pictures.map { it.photo } + item.allPhotos }.toSet())
        files?.sweep(items.flatMap { item -> item.files.map { it.id } }.toSet())
    }

    /** Deletes one bubble with its photo and its words in the search, and the mark of a message that was taken back, which has no bubble. */
    fun delete(item: ChatItem): Boolean {
        val keys = listOf(item.key, ChatItem.cancelledKey(item.key))
        val gone = linkedSetOf(item.key)
        val done = archive.chat("delete", write = true) { store, _ ->
            // First here: what is on its way into the store at this moment is in it afterwards, and goes with the rest.
            keys.forEach { if (outbox.remove(it)) gone += it }
            store.transaction { keys.forEach { if (store.deleteChat(it) > 0) gone += it } }
            true
        } == true
        if (done) {
            item.things.forEach(::erase)
            gone.forEach(archive::forgetChat)
            changed()
        }
        return done
    }

    /** Deletes one picture of a row. The others and the sentence stay. */
    fun delete(item: ChatItem, picture: ChatItem.Picture): Boolean {
        val rest = item.copy(pictures = item.pictures - picture)
        if (rest.pictures.size == item.pictures.size) return true
        val done = archive.chat("delete", write = true) { store, key ->
            store.transaction {
                if (store.deleteChat(item.key) > 0) store.putChat(listOf(sealed(rest, key)))
            }
            true
        } == true
        if (done) {
            erase(picture.photo)
            archive.forgetChat(item.key)
            changed()
        }
        return done
    }

    // ---- Everything that takes room

    /** Deleted, though the message that names it may have stayed. */
    fun gone(id: String) = photos.size(id) == null && files?.has(id) != true
    private fun erase(id: String) { photos.remove(id); files?.remove(id); erased(id) }

    enum class Sort { FILE, PHOTO, WEB }
    /** One photo, picture or file that is kept. [size]: the bytes it takes on the phone. [message]: the key of its bubble. [file]: for a file, what it is. */
    class Kept(val id: String, val sort: Sort, val name: String, val size: Long, val at: Long, val message: String, val file: ChatItem.FileRef? = null) {
        override fun toString() = "Kept(${sort.name})"
    }

    /** All that is kept, the newest first. Their sizes together are the total. Null while the store cannot be read. */
    fun kept(): List<Kept>? {
        collect()
        return archive.chat("kept") { store, key ->
            store.chat(Long.MAX_VALUE, Int.MAX_VALUE).map { read(it, key) }.flatMap { item ->
                item.files.mapNotNull { f -> files?.size(f.id)?.let { Kept(f.id, Sort.FILE, f.name, it, item.at, item.key, f) } } +
                    item.allPhotos.mapNotNull { id -> photos.size(id)?.let { Kept(id, Sort.PHOTO, "Photo", it, item.at, item.key) } } +
                    item.pictures.mapNotNull { p -> photos.size(p.photo)?.let { Kept(p.photo, Sort.WEB, if (p.site.isEmpty()) "Picture from the web" else "Picture from ${p.site}", it, item.at, item.key) } }
            }.sortedByDescending { it.at }
        }
    }

    /** How many conversations are saved. Null while the store cannot be read. */
    fun conversations(): Int? = archive.chat("count") { store, _ -> store.sessions().size }

    /** Deletes these and leaves their messages, which then say so. */
    fun deleteKept(ids: Collection<String>) {
        ids.forEach(::erase)
        changed()
    }

    /** One line of the search page. [item]: the bubble to go to. [call]: the call whose transcript has it. */
    class Found(val at: Long, val who: String, val text: String, val item: String? = null, val call: Long? = null)

    /** Bubbles and transcripts that hold every one of [words], newest first. */
    fun find(words: String): List<Found>? {
        collect()
        return archive.chat("find") { store, key ->
            val terms = key.query(listOf(words))
            if (terms.isEmpty()) return@chat emptyList()
            fun all(info: IntArray) = (0 until info[0]).all { info[5 + 3 * it] > 0 }
            // Asked for every word at once: else the newest with only a common one of them would hide an older one that has them all.
            val items = store.searchChat(terms, null, null, FOUND, every = true).filter { all(it.info) }.map { hit ->
                val item = read(hit.row, key)
                Found(item.at, if (item.owner) "You" else OwnName.speaker, listOf(item.files.joinToString(", ") { it.name }, item.plain).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { item.quote?.text.orEmpty() }, item = item.key)
            }
            val sessions = store.sessions().associateBy { it.id }
            val spoken = store.searchEntries(terms, null, null, FOUND, every = true).filter { all(it.info) }.groupBy { it.session }.mapNotNull { (id, hits) ->
                val hit = hits.maxBy { it.n }
                store.entries(id, hit.n, hit.n).firstOrNull()?.let { e -> Found(e.at, "Call", ChatText.plain(key.open(e.body), e.owner), call = id) }
            }
            val summed = store.searchSessions(terms, null, null).filter { hit -> all(hit.info) && spoken.none { it.call == hit.session } }.mapNotNull { hit ->
                sessions[hit.session]?.let { s -> Found(s.ended, "Call", ChatText.plain(call(s, store, key).text), call = s.id) }
            }
            (items + spoken + summed).sortedByDescending { it.at }.take(FOUND)
        }
    }

    companion object {
        /** Bubbles loaded at once. */
        const val PAGE = 40
        private const val FOUND = 100
        private const val RECENT = 16
        private const val RECENT_BYTES = 6_000
    }
}
