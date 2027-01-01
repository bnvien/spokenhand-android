package dev.airhand.phone

import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlin.math.ln

/**
 * Words for the remembered-conversation index: lower case, no diacritics, split on anything that is not a
 * letter or digit, with a plural or possessive ending dropped. The same rule for saving and for the planner's words.
 */
internal object MemoryWords {
    private val split = Regex("[^\\p{L}\\p{N}]+")

    fun terms(text: String): List<String> {
        val folded = Normalizer.normalize(text.replace('đ', 'd').replace('Đ', 'D'), Normalizer.Form.NFKD)
            .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }.lowercase()
        return folded.split(split).filter { it.isNotEmpty() }.map(::stem).filter { it.length >= 2 || it.all(Char::isDigit) }
    }

    fun stem(word: String) = when {
        word.length > 4 && word.endsWith("ies") -> word.dropLast(3) + "y"
        word.length > 3 && word.endsWith("s") && !word.endsWith("ss") && !word.endsWith("us") -> word.dropLast(1)
        else -> word
    }
}

/**
 * The store's own key: the first half seals text with AES-GCM, the second half makes the blind index's keyed word
 * hashes. Held in memory only while the phone is unlocked: [wipe] overwrites it when the phone locks, and any use
 * after that throws instead of sealing or hashing with zeros. The caller overwrites its own copy of [raw].
 */
internal class MemoryKey(raw: ByteArray) {
    init { require(raw.size == SIZE) }
    private val aes = Part(raw.copyOfRange(0, 32), "AES")
    private val mac = Part(raw.copyOfRange(32, 64), "HmacSHA256")
    /** One hasher, used under its own lock: a copy per thread could not be reached to clear it. */
    private val hasher = Mac.getInstance("HmacSHA256").apply { init(mac) }

    /** A key whose bytes this file owns. A cipher gets a copy: some providers overwrite what they were given. */
    private class Part(private val bytes: ByteArray, private val name: String) : SecretKey {
        private var wiped = false
        override fun getAlgorithm() = name
        override fun getFormat() = "RAW"
        @Synchronized override fun getEncoded(): ByteArray { check(!wiped) { "key dropped" }; return bytes.clone() }
        @Synchronized override fun isDestroyed() = wiped
        @Synchronized fun wipe() { wiped = true; bytes.fill(0) }
        /** For the tests: the bytes as they are now. */
        @Synchronized fun blank() = bytes.all { it.toInt() == 0 }
    }

    /** Overwrites the key here and in the hasher. Copies a cipher made stay until the memory is reused. */
    fun wipe() {
        aes.wipe()
        synchronized(hasher) {
            mac.wipe()
            hasher.init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
        }
    }
    val wiped get() = aes.isDestroyed && mac.isDestroyed && aes.blank() && mac.blank()

    fun seal(text: String): ByteArray = AesGcm.seal(aes, AAD, text.toByteArray())
    fun open(sealed: ByteArray): String = String(AesGcm.open(aes, AAD, sealed))

    /** One word as the index holds it: a keyed hash, never the word. */
    fun word(term: String): String {
        val digest = synchronized(hasher) {
            check(!mac.isDestroyed) { "key dropped" }
            hasher.doFinal(term.toByteArray())
        }
        val out = StringBuilder("w")
        var bits = 0
        var value = 0
        // 50 bits: ten base-32 letters. Two different words of one owner sharing a hash is about one in 10^6 at 50,000 words.
        for (i in 0 until 7) {
            value = ((value shl 8) or (digest[i].toInt() and 0xff)) and 0xffff
            bits += 8
            while (bits >= 5 && out.length < 11) { out.append(ALPHABET[(value shr (bits - 5)) and 31]); bits -= 5 }
        }
        return out.toString()
    }

    fun doc(text: String) = MemoryWords.terms(text).joinToString(" ", transform = ::word)
    /** An entry's index document: its words and those of a saved full answer. Rebuilt the same way to delete it. */
    fun entryDoc(text: String, full: String?) = doc(text) + (full?.let { " " + doc(it) } ?: "")
    fun query(words: List<String>) = words.flatMap(MemoryWords::terms).distinct().map(::word)

    companion object {
        const val SIZE = 64
        private val AAD = "dev.airhand/conversation-memory/v1".toByteArray()
        private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz234567"
        /** Sealed into the store when it is made: a key that does not open it is not the store's key. */
        const val CHECK = "airhand-conversation-memory-v1"
    }
}

internal class StoredSession(val id: Long, val key: String, val started: Long, val ended: Long, val summary: ByteArray?, val entries: Int,
                             /** How long the call was open. Null for one saved before 4.1.0: then its first and last words tell. */
                             val seconds: Long? = null)
/** One item of the chat. [body] is the sealed [ChatItem]. */
internal class StoredChat(val key: String, val at: Long, val owner: Boolean, val kind: String, val body: ByteArray)
internal class NewChat(val key: String, val at: Long, val owner: Boolean, val kind: String, val body: ByteArray, val doc: String)
internal class ChatHit(val row: StoredChat, val info: IntArray)
internal class StoredEntry(val session: Long, val n: Int, val at: Long, val owner: Boolean, val kind: String, val typed: Boolean,
                           val body: ByteArray, val full: ByteArray?)
internal class NewEntry(val n: Int, val at: Long, val owner: Boolean, val kind: String, val typed: Boolean, val sig: String,
                        val body: ByteArray, val full: ByteArray?, val doc: String)
/** One full-text match with FTS4 matchinfo 'pcnalx' for one column. [id] is the entry's or the session's row. */
internal class Hit(val id: Long, val session: Long, val n: Int, val at: Long, val info: IntArray)

/** The few operations the archive needs from its database: the platform SQLite on the phone, a fake in tests. */
internal interface ArchiveStore : AutoCloseable {
    fun <T> transaction(block: () -> T): T
    fun session(key: String): StoredSession?
    /** Insert or update by key. A null [summary] removes the saved one and its index row. Returns the session's row. */
    fun saveSession(key: String, started: Long, ended: Long, summary: ByteArray?, summaryDoc: String?): Long
    fun signatures(session: Long): Map<Int, String>
    fun putEntries(session: Long, entries: List<NewEntry>)
    /** Rows removed, index rows included. */
    fun deleteEntries(session: Long, numbers: Collection<Int>): Int
    fun sessions(): List<StoredSession>
    fun entries(session: Long, from: Int, to: Int): List<StoredEntry>
    fun deleteSession(id: Long): Int
    fun deleteAll(): Int
    /** A session's first [count] entries by number. Its numbers start where its session began in the conversation. */
    fun first(session: Long, count: Int): List<StoredEntry> = entries(session, Int.MIN_VALUE, Int.MAX_VALUE).take(count)
    /** The newest [limit] with one of [words], or with [every] one of them. */
    fun searchEntries(words: List<String>, from: Long?, to: Long?, limit: Int, every: Boolean = false): List<Hit>
    fun searchSessions(words: List<String>, from: Long?, to: Long?): List<Hit>
    fun length(session: Long, seconds: Long)
    /** Sessions in which the owner said something, that ended before [before], newest first. */
    fun calls(before: Long, limit: Int): List<StoredSession>
    /** Adds items of the chat. One that is there already stays as it is. */
    fun putChat(items: List<NewChat>)
    fun chat(before: Long, limit: Int): List<StoredChat>
    fun chatItem(key: String): StoredChat?
    fun deleteChat(key: String): Int
    fun searchChat(words: List<String>, from: Long?, to: Long?, limit: Int, every: Boolean = false): List<ChatHit>
    /** Index rows of the conversations' two full-text tables, for proof after a deletion. */
    fun indexRows(): Int
    fun bytes(): Long
}

/** What opening the store gave: ready, or unavailable with a reason code and whether a later try may succeed. */
internal sealed interface ArchiveOpen {
    data class Ready(val store: ArchiveStore, val key: MemoryKey) : ArchiveOpen
    class Unavailable(val reason: String, val retry: Boolean) : ArchiveOpen
}

/** Whether the phone is locked, asked at every use. The phone's own is [DeviceLock]; tests set theirs. */
internal interface PhoneLock {
    /** The device needs its lock code, so the Keystore refuses too. */
    fun locked(): Boolean
    /** Whether the opened key may stay in memory between uses. False when locked, or about to be. */
    fun keep(): Boolean

    object Never : PhoneLock {
        override fun locked() = false
        override fun keep() = true
    }
}

/**
 * Entry numbers retracted while the store could not be opened, by session key, kept until the next open deletes their
 * rows. Session keys and numbers only, which the database holds unsealed too: writing them needs no key.
 */
internal interface Retractions {
    fun read(): Map<String, Set<Int>>
    fun add(key: String, numbers: Set<Int>)
    fun clear()

    /** Kept by the archive alone, for as long as the process lives. */
    object None : Retractions {
        override fun read() = emptyMap<String, Set<Int>>()
        override fun add(key: String, numbers: Set<Int>) = Unit
        override fun clear() = Unit
    }
}

/**
 * Remembered conversations. The conversation transcript is saved word for word, at intervals while it
 * grows and when the voice session ends, with its summary; a recall searches summaries and entries and returns a
 * bounded, untrusted block for the next planner call only. Nothing here rides along with an ordinary call.
 *
 * One remembered conversation per voice session: a session started soon after the last one
 * carries its words to the planner ([SessionThread.resume]), but each session is saved under its own key
 * ([SessionTranscript.storeKey]) with its own entries, times and summary, and is listed, opened and deleted on its own.
 * Entries keep their number in the carried conversation, so a session's numbers need not start at 1. Conversations saved
 * before this as one merged entry stay as they are: their rows do not record where one session ended.
 *
 * Never saved: the work log, pictures or screen text. A private request is retracted from the transcript before it
 * can be saved, and an entry retracted after a save is deleted with its index row at the next save. An unreadable
 * store is never replaced by an empty one: it stays unavailable until the owner deletes it.
 *
 * Locked with the phone: when the phone locks, what is unsaved is saved with the key still open, then the store
 * is closed and the key overwritten ([lockChanged]). A use already running finishes first. Until the phone is unlocked
 * every use is refused as unavailable; what arrives waits in memory ([waiting]) and is saved after the next open, and a
 * retraction is also noted on disk ([Retractions]) and applied by the next open before anything can be read.
 */
internal class ConversationArchive(
    private val opener: () -> ArchiveOpen,
    val enabled: () -> Boolean,
    private val summarise: ((SessionTranscript.Fold) -> SessionTranscript.FoldReply)?,
    private val background: (() -> Unit) -> Unit,
    private val erase: () -> Boolean = { false },
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val log: (String) -> Unit = { runCatching { android.util.Log.i("AirhandMemory", it) } },
    private val ticks: () -> Long = { System.nanoTime() / 1_000_000 },
    /** The owner deleted the conversation saved under this key: a live conversation still carrying it forgets it. */
    private val deleted: (String) -> Unit = {},
    private val lock: PhoneLock = PhoneLock.Never,
    private val retractions: Retractions = Retractions.None,
    /** The conversation going on now, saved once more just before the key goes. */
    private val live: () -> SessionTranscript? = { null },
    /** A saved conversation is new, changed or gone. From any thread and possibly inside this object's lock: only pass it on. */
    private val changed: () -> Unit = {}
) {
    /** How long an ended call was open, by its key, until it is saved with it. */
    private val lengths = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** The opened store, with the uses running on it. Its key goes when the last one ends, never under one. */
    private class Held(val ready: ArchiveOpen.Ready) {
        var users = 0
        var closing = false
    }
    private class Refusal(val reason: String, val phoneLocked: Boolean, val retry: Boolean)

    /** Guards [held], its count, [unsettled] and opening. Taken after this object's own lock, never before it. */
    private val gate = Any()
    private var held: Held? = null
    /** Retractions no open has applied yet; also on disk when [retractions] could write them. */
    private val unsettled = HashMap<String, Set<Int>>()

    /** A session's newest words not saved yet. [read]: the entries [summary] was made from. */
    private class Waiting(val snapshot: SessionTranscript.Snapshot, val summary: SessionTranscript.Summary?,
                          val read: Set<Int>, val existingOnly: Boolean)
    /** Unsaved sessions by key. Its own lock only, so the main thread never waits for a save to register one. */
    private val waiting = LinkedHashMap<String, Waiting>()
    /** Ended sessions whose final summary the lock prevented, by key. */
    private val unfinished = LinkedHashMap<String, Pair<SessionTranscript, Int>>()
    /** The newest snapshot saved, by key: an older one arriving later must not undo it. */
    private val written = HashMap<String, Long>()
    /** What that snapshot held, as a hash: the lock doesn't open a closed store to save the same words again. */
    private val content = HashMap<String, Int>()
    /** A reason code while the store cannot be used; null when it can or has not been tried. */
    @Volatile var unavailable: String? = null
        private set
    /** The store can never be opened again: its key or its database is gone or spoiled. False for anything that may pass. */
    @Volatile var broken = false
        private set
    private val lastSave = HashMap<String, Long>()
    /** The final summary made this process, with the entry numbers it read, by conversation key. */
    private val finals = HashMap<String, Pair<Set<Int>, SessionTranscript.Summary>>()
    /** Keys the owner deleted this process: never written again, also by a save that read its snapshot before. */
    private val gone = HashSet<String>()

    /**
     * Joins the opened store, opening it when needed. A locked phone refuses, except that a [write] may still use a
     * store that is open: the words are saved with it, and it closes right after ([leave]).
     */
    private fun enter(write: Boolean): Pair<Held?, Refusal?> = synchronized(gate) {
        val locked = lock.locked()
        val h = held
        if (locked && (h == null || !write)) {
            unavailable = LOCKED
            broken = false
            log("Conversation memory unavailable reason=phone_locked")
            return@synchronized null to Refusal(LOCKED, true, true)
        }
        if (h != null) {
            if (unsettled.isNotEmpty() && !settled(h.ready)) {
                h.closing = true
                if (h.users == 0) shut(h)
                return@synchronized null to Refusal(RETRACTION, false, !broken)
            }
            h.users++
            return@synchronized h to null
        }
        when (val opened = runCatching(opener).getOrElse { ArchiveOpen.Unavailable("open_failed", true) }) {
            is ArchiveOpen.Ready -> {
                val fresh = Held(opened)
                if (!settled(opened)) {
                    shut(fresh)
                    return@synchronized null to Refusal(RETRACTION, false, !broken)
                }
                fresh.users = 1
                held = fresh
                broken = false
                unavailable = null
                fresh to null
            }
            is ArchiveOpen.Unavailable -> {
                unavailable = opened.reason
                broken = !opened.retry
                log("Conversation memory unavailable reason=${opened.reason} retry=${opened.retry}")
                null to Refusal(opened.reason, false, opened.retry)
            }
        }
    }

    private fun leave(h: Held, failed: Boolean) = synchronized(gate) {
        h.users--
        if (failed) {
            h.closing = true
            if (held === h) held = null
            unavailable = "failed"
        }
        if (h.users == 0 && (h.closing || !lock.keep())) shut(h)
    }

    /** Closes the store, then overwrites its key: what still points at either finds nothing. */
    private fun shut(h: Held) {
        if (held === h) held = null
        runCatching { h.ready.store.close() }
        h.ready.key.wipe()
        log("Conversation memory key dropped")
    }

    /** Deletes what was retracted while the store was closed. False: not done, so nothing may be read. */
    private fun settled(r: ArchiveOpen.Ready): Boolean = try {
        val due = HashMap(unsettled)
        for ((key, numbers) in retractions.read()) due[key] = due[key].orEmpty() + numbers
        var rows = 0
        for ((key, numbers) in due) {
            val session = r.store.session(key) ?: continue
            val there = r.store.signatures(session.id).keys
            val going = there.intersect(numbers)
            if (going.isEmpty()) continue
            rows += r.store.transaction {
                if (going.size == there.size) r.store.deleteSession(session.id) else {
                    // A saved summary may have read what was retracted: it goes too.
                    r.store.saveSession(key, session.started, session.ended, null, null)
                    r.store.deleteEntries(session.id, going)
                }
            }
        }
        unsettled.clear()
        // Notes that stay behind only name rows that are gone.
        if (due.isNotEmpty()) runCatching { retractions.clear() }
        if (rows > 0) log("Conversation memory deleted rows=$rows reason=retracted_while_locked")
        true
    } catch (e: Exception) {
        unavailable = RETRACTION
        broken = e is android.database.sqlite.SQLiteDatabaseCorruptException
        log("Conversation memory failed action=retract reason=${e.javaClass.simpleName}")
        false
    }

    /** These rows must go although the store cannot be opened now: the next open deletes them before any use. */
    private fun note(snapshot: SessionTranscript.Snapshot) {
        if (snapshot.withheld.isEmpty()) return
        synchronized(gate) {
            unsettled[snapshot.key] = unsettled[snapshot.key].orEmpty() + snapshot.withheld
            runCatching { retractions.add(snapshot.key, snapshot.withheld) }
                .onFailure { log("Conversation memory failed action=note reason=${it.javaClass.simpleName}") }
        }
    }

    private inline fun <T> use(what: String, write: Boolean = false, refused: (Refusal) -> Unit = {},
                               block: (ArchiveOpen.Ready) -> T): T? {
        val (h, refusal) = enter(write)
        if (h == null) {
            // A read refused while the key is still open: the lock's own signal is late, so the key goes now.
            if (refusal!!.phoneLocked && synchronized(gate) { held != null }) lockChanged()
            refused(refusal)
            return null
        }
        var failed = false
        return try {
            block(h.ready)
        } catch (e: Exception) {
            // A failing store is closed and reported; it is never deleted or replaced here.
            log("Conversation memory failed action=$what reason=${e.javaClass.simpleName}")
            failed = true
            null
        } finally { leave(h, failed) }
    }

    val phoneLocked get() = lock.locked()

    /** One use of the store for the chat, which is kept also while conversations are not remembered. */
    fun <T : Any> chat(what: String, write: Boolean = false, block: (ArchiveStore, MemoryKey) -> T?): T? =
        use("chat_$what", write && !lock.locked()) { (store, key) -> block(store, key) }

    /** The owner deleted an item of the chat. A live conversation that still knows it is replaced, as for a deleted conversation. */
    fun forgetChat(key: String) { runCatching { deleted(key) } }

    // ---- The phone's lock

    /**
     * The screen went on or off, or the phone was unlocked. Not on the main thread. Going to sleep or locked: saves
     * what is unsaved if the store is or can still be opened, then drops the key. Otherwise: saves what waited.
     */
    fun lockChanged() {
        if (lock.keep()) return settle()
        synchronized(this) {
            owed().forEach { save(it.snapshot, existingOnly = it.existingOnly) }
            live()?.snapshot()?.let { if (it.entries.isNotEmpty() && content[it.key] != it.entries.hashCode()) save(it) }
            synchronized(gate) { held?.let { it.closing = true; if (it.users == 0) shut(it) } }
        }
    }

    /** Saves what waited for the phone to be unlocked, and makes the summaries it prevented. */
    private fun settle() {
        if (lock.locked()) return
        val late = synchronized(this) {
            owed().forEach { save(it.snapshot, existingOnly = it.existingOnly) }
            (if (enabled()) unfinished.toList() else emptyList()).also { unfinished.clear() }
        }
        late.forEach { (key, of) -> background { finish(of.first, of.second, key) } }
    }

    /** Something is waiting for the phone to be unlocked. */
    fun waits() = synchronized(waiting) { waiting.isNotEmpty() } || synchronized(this) { unfinished.isNotEmpty() }

    private fun owed() = synchronized(waiting) { waiting.values.toList() }

    /** Keeps the newest unsaved words of a session, with a summary that read nothing retracted since. */
    private fun owe(snapshot: SessionTranscript.Snapshot, existingOnly: Boolean = false,
                    summary: SessionTranscript.Summary? = null, read: Set<Int> = emptySet()) = synchronized(waiting) {
        val old = waiting[snapshot.key]
        val newest = if (old != null && old.snapshot.serial > snapshot.serial) old.snapshot else snapshot
        val numbers = newest.entries.map { it.n }.toSet()
        val made = listOf(summary to read, old?.summary to old?.read.orEmpty())
            .firstOrNull { (s, from) -> s != null && numbers.containsAll(from) }
        // Nothing to save waits for nothing. What has to go is noted apart ([note]).
        if (newest.entries.isEmpty()) waiting.remove(snapshot.key)
        else waiting[snapshot.key] = Waiting(newest, made?.first, made?.second.orEmpty(), existingOnly && old?.existingOnly != false)
    }

    // ---- Saving

    /** The switch is off, and nothing was said while it was on. What was said then is still saved: a snapshot holds nothing else ([SessionTranscript.Entry.saved]). */
    private fun idle(snapshot: SessionTranscript.Snapshot) = !enabled() && snapshot.entries.isEmpty()

    /** Called as the transcript grows: saves at most once per interval, in the background. */
    fun grew(transcript: SessionTranscript) {
        // The session the new words belong to, read now: a save that runs after the next session began still saves this one.
        val session = transcript.session()
        if (!enabled()) return
        val key = transcript.storeKey(session)
        val due = synchronized(lastSave) {
            val last = lastSave[key]
            val t = ticks()
            if (last != null && t - last < MemorySettings.saving.intervalMs) false else { lastSave[key] = t; true }
        }
        if (due) background { save(transcript.snapshot(session)) }
    }

    /**
     * The voice session ended: save now, then make the final summary with one background call (never in the path
     * of a request). If that call fails the conversation stays saved with its transcript and any rolling summary.
     */
    /** Saves at once, outside the interval: the conversation is being replaced. */
    fun now(snapshot: SessionTranscript.Snapshot) {
        if (idle(snapshot)) return
        owe(snapshot)
        background { save(snapshot) }
    }

    /**
     * A request was made private. Its saved rows go at once, even with the switch off (off stops saving, and a row
     * saved while it was on must still lose what was retracted). Nothing new is written when off.
     */
    fun retracted(snapshot: SessionTranscript.Snapshot) = retracted(listOf(snapshot))

    /**
     * The same for every session of a carried conversation ([SessionTranscript.snapshots], current last): the owner's
     * words just before a private request can close the previous session. An earlier session is only corrected where
     * it was saved; the current one is saved as usual.
     */
    fun retracted(snapshots: List<SessionTranscript.Snapshot>) {
        // At once, so words waiting to be saved lose it before anything can save them.
        snapshots.forEachIndexed { i, s -> if (enabled() || synchronized(waiting) { s.key in waiting }) owe(s, existingOnly = i < snapshots.lastIndex) }
        background {
            for ((i, s) in snapshots.withIndex()) {
                val done = if (!enabled()) forget(s) else save(s, existingOnly = i < snapshots.lastIndex)
                if (done == null) note(s)
            }
        }
    }

    /** Deletes saved entries of this conversation that are no longer in [snapshot]; writes nothing. */
    @Synchronized fun forget(snapshot: SessionTranscript.Snapshot): Int? = use("forget", write = true) { (store, _) ->
        val existing = store.session(snapshot.key) ?: return@use 0
        val gone = store.signatures(existing.id).keys - snapshot.entries.map { it.n }.toSet()
        val rows = if (gone.isEmpty()) 0 else store.transaction {
            if (snapshot.entries.isEmpty()) store.deleteSession(existing.id) else {
                // A saved summary may have read what was retracted: it goes too.
                store.saveSession(existing.key, existing.started, existing.ended, null, null)
                store.deleteEntries(existing.id, gone)
            }
        }
        if (rows > 0) log("Conversation memory deleted rows=$rows reason=retracted")
        rows
    }

    /** What is still unsaved of this session is not to be saved: the owner chose to forget. */
    fun discard(key: String) { synchronized(waiting) { waiting.remove(key) } }

    /** [seconds]: how long the call was open. */
    fun ended(transcript: SessionTranscript, seconds: Long? = null) {
        // The session that ended, read now: the next one may begin before this job runs.
        val session = transcript.session()
        val ended = transcript.snapshot(session)
        if (idle(ended)) return
        seconds?.let { lengths[ended.key] = it }
        owe(ended)
        background { finish(transcript, session, ended.key) }
    }

    /** Saves an ended session, then makes its summary, on a locked phone too: then both wait in memory ([owe]) for the unlock. */
    private fun finish(transcript: SessionTranscript, session: Int, key: String) {
        val snapshot = synchronized(this) {
            val s = transcript.snapshot(session)
            if (s.key != key) {
                // Another conversation began in the meantime: the ended session is saved as it was, without a summary.
                synchronized(waiting) { waiting[key] }?.let { save(it.snapshot, existingOnly = it.existingOnly) }
                return
            }
            val saved = save(s)
            if (saved == false || saved == null && lock.keep()) return
            s
        }
        finalSummary(transcript, snapshot)
    }

    /**
     * The ended session's own summary: its words only, never the carried conversation's. It extends the rolling
     * summary only when that one read nothing but this session ([SessionTranscript.snapshot]); otherwise it starts
     * from the session's first entry, in parts of at most the verbatim budget, so a long session takes a few calls.
     */
    private fun finalSummary(transcript: SessionTranscript, snapshot: SessionTranscript.Snapshot) {
        val call = summarise ?: return
        if (ConversationSettings.summariser.model == null) return
        val previous = snapshot.summary
        var rest = snapshot.entries.filter { it.n > (previous?.through ?: 0) }
        if (rest.isEmpty()) return
        val room = ConversationSettings.budget.verbatimBytes
        var summary = previous
        var folded = 0
        val began = ticks()
        while (rest.isNotEmpty()) {
            // Deleted or made private meanwhile: none of it goes out any more.
            current(transcript, snapshot) ?: return log("Conversation memory summary dropped reason=retracted")
            var size = 0
            var count = 0
            while (count < rest.size) {
                val cost = SessionTranscript.bytes(SessionTranscript.line(rest[count]))
                if (count > 0 && size + cost > room) break
                size += cost
                count++
            }
            val fold = SessionTranscript.Fold(summary, rest.take(count), rest[count - 1].n, bubble = true, stands = { current(transcript, snapshot) != null })
            val reply = try { call(fold) } catch (e: Exception) {
                log("Conversation memory summary failed ms=${ticks() - began} reason=${e.javaClass.simpleName}")
                // On a locked phone the credential was missing or refused: after the unlock it gets its turn.
                if (!lock.keep()) synchronized(this) { unfinished[snapshot.key] = transcript to snapshot.session }
                return
            }
            summary = SessionTranscript.merge(summary, reply, fold.through)
            folded += count
            rest = rest.drop(count)
        }
        // A request made private (or a session deleted) while the calls ran must not survive in the summary.
        synchronized(this) {
            val now = current(transcript, snapshot) ?: return log("Conversation memory summary dropped reason=retracted")
            save(now, summary)
        }
        log("Conversation memory summary finished ms=${ticks() - began} entries=$folded")
    }

    /** The session of [snapshot] as it is now, or null when anything of it was deleted or made private since, or nothing is to be saved any more. */
    @Synchronized private fun current(transcript: SessionTranscript, snapshot: SessionTranscript.Snapshot): SessionTranscript.Snapshot? {
        if (!enabled() || snapshot.key in gone) return null
        val now = transcript.snapshot(snapshot.session).takeIf { it.key == snapshot.key } ?: return null
        val present = now.entries.map { it.n }.toSet()
        return now.takeIf { snapshot.entries.all { it.n in present } }
    }

    /** Saves the snapshot: new and relabelled entries, deletions of retracted ones, the session's times and summary. */
    @Synchronized fun save(snapshot: SessionTranscript.Snapshot, summary: SessionTranscript.Summary? = null,
                           existingOnly: Boolean = false): Boolean? {
        if (idle(snapshot)) return null
        if (snapshot.key in gone) { synchronized(waiting) { waiting.remove(snapshot.key) }; return false }
        // Newer words of this session are saved already, without what was retracted since this was read.
        val newest = written[snapshot.key] ?: 0
        if (newest > snapshot.serial) {
            synchronized(waiting) { waiting[snapshot.key]?.let { if (it.snapshot.serial <= newest) waiting.remove(snapshot.key) } }
            return true
        }
        val numbers = snapshot.entries.map { it.n }.toSet()
        val earlier = synchronized(waiting) { waiting[snapshot.key] }
        val late = earlier?.takeIf { summary == null && it.summary != null && numbers.containsAll(it.read) }
        val done = write(snapshot, summary ?: late?.summary, late?.read ?: numbers,
            existingOnly && earlier?.existingOnly != false)
        if (done != null) {
            written[snapshot.key] = snapshot.serial
            content[snapshot.key] = snapshot.entries.hashCode()
            synchronized(waiting) {
                waiting[snapshot.key]?.let { if (it.snapshot.serial <= snapshot.serial) waiting.remove(snapshot.key) }
            }
            runCatching(changed)
        }
        return done
    }

    /** [read]: the entries [summary] was made from. A refused save waits for the next open, when there can be one. */
    private fun write(snapshot: SessionTranscript.Snapshot, summary: SessionTranscript.Summary?, read: Set<Int>,
                      existingOnly: Boolean): Boolean? {
        val began = ticks()
        return use("save", write = true, refused = {
            if (it.retry) owe(snapshot, existingOnly, summary, read)
            else synchronized(waiting) { waiting.remove(snapshot.key) }
        }) { (store, key) ->
            val existing = store.session(snapshot.key)
            if (existingOnly && existing == null) return@use false
            // Entry times count from the conversation's start; the session starts at its own first saved entry.
            val origin = snapshot.origin
            val start = snapshot.startedAt
            if (snapshot.entries.isEmpty() || start == null || origin == null) {
                // Everything was retracted or nothing was said: nothing of it stays.
                val rows = existing?.let { store.transaction { store.deleteSession(it.id) } } ?: 0
                if (rows > 0) log("Conversation memory deleted rows=$rows reason=empty")
                return@use false
            }
            // The final summary stays while the saved entries it read are all still there, also before an earlier rolling one; a retraction removes it.
            lengths[snapshot.key]?.let { if (existing != null && existing.seconds != it) store.length(existing.id, it) }
            val shown = summary ?: existing?.takeIf { it.summary != null && it.key == snapshot.key }
                ?.let { kept -> finals[snapshot.key]?.takeIf { f -> snapshot.entries.map { it.n }.containsAll(f.first) }?.second } ?: snapshot.summary
            if (summary != null) finals[snapshot.key] = read to summary
            val saved = if (existing == null) emptyMap() else store.signatures(existing.id)
            val current = snapshot.entries.associateBy { it.n }
            val retracted = saved.keys - current.keys
            val changed = snapshot.entries.filter { saved[it.n] != signature(it) }
            // Nothing new and no summary to write: what is saved stays, its summary included (an ended session keeps
            // the summary it was saved with after the carried conversation's rolling summary moved past it).
            if (existing != null && retracted.isEmpty() && changed.isEmpty() && shown == null) return@use true
            val sealedSummary = shown?.let { key.seal(summaryJson(it)) }
            val summaryDoc = shown?.let { s -> key.doc(s.narrative + " " + s.carried.joinToString(" ") { it.item }) }
            var bytes = 0L
            var written = 0
            var deleted = 0
            store.transaction {
                val ended = origin + snapshot.entries.last().atMs
                val id = store.saveSession(snapshot.key, start, maxOf(ended, existing?.ended ?: 0), sealedSummary, summaryDoc)
                lengths[snapshot.key]?.let { store.length(id, it) }
                if (retracted.isNotEmpty()) deleted = store.deleteEntries(id, retracted)
                val fresh = changed.map { e ->
                    val body = key.seal(e.text)
                    val full = e.full?.let(key::seal)
                    bytes += body.size + (full?.size ?: 0)
                    NewEntry(e.n, origin + e.atMs, e.owner, e.kind.name, e.typed, signature(e), body, full,
                        key.entryDoc(e.text, e.full))
                }
                if (fresh.isNotEmpty()) store.putEntries(id, fresh)
                written = fresh.size
            }
            prune(store)
            log("Conversation memory saved rows=$written deleted=$deleted bytes=$bytes ms=${ticks() - began} " +
                "final=${summary != null}")
            true
        }
    }

    private fun prune(store: ArchiveStore) {
        val keep = MemorySettings.retention
        if (keep.keepDays == null && keep.keepSessions == null) return
        val all = store.sessions().sortedByDescending { it.ended }
        val old = all.filterIndexed { i, s ->
            keep.keepSessions?.let { i >= it } == true || keep.keepDays?.let { s.ended < now() - it * 86_400_000L } == true
        }
        if (old.isEmpty()) return
        val rows = store.transaction { old.sumOf { store.deleteSession(it.id) } }
        log("Conversation memory deleted rows=$rows reason=retention")
    }

    // ---- Recall

    /** What one recall gives the planner: [block] for its next call only, and a short status for the step history. */
    class Recalled(val status: String, val block: String?, val sessions: Int = 0, val entries: Int = 0)

    /**
     * Searches remembered conversations, and the older part of [current] that is no longer in the call, for the
     * planner's [words] within the optional [from]..[to] dates (YYYY-MM-DD, the phone's time zone).
     */
    fun recall(words: List<String>, from: String?, to: String?, current: SessionTranscript?): Recalled {
        if (!enabled()) return Recalled("Saving conversations is off. Nothing was searched.", null)
        val began = ticks()
        val settings = MemorySettings.recall
        // Every session of the carried conversation, so an ended one whose own save is still queued is found too.
        settle()
        current?.let { t -> if (t.size() > 0) synchronized(this) {
            t.snapshots().filter { it.entries.isNotEmpty() }.forEach { save(it) }
        } }
        var phoneLocked = false
        val result = use("recall", refused = { phoneLocked = it.phoneLocked }) { (store, key) ->
            val terms = key.query(words.take(settings.maxWords))
            val range = range(from, to)
            if (terms.isEmpty()) return@use Recalled("Recall needs words to search for.", null)
            // Every saved session of the carried conversation: what its planner call already carries word for word
            // (entries from [sentFrom] on) is not returned again; what was folded out of it is.
            val chain = current?.storeKeys().orEmpty().mapNotNull { store.session(it)?.id }.toSet()
            val sentFrom = current?.sentFrom() ?: Int.MAX_VALUE
            fun inBlock(session: Long, n: Int) = session in chain && n >= sentFrom
            val entryHits = store.searchEntries(terms, range.first, range.second, settings.candidates)
                .filter { h -> !inBlock(h.session, h.n) }
            val sessionHits = store.searchSessions(terms, range.first, range.second)
            val entryScore = entryHits.associateWith { bm25(it.info) }
            val sessions = store.sessions().associateBy { it.id }
            val bySession = entryHits.groupBy { it.session }
            val score = HashMap<Long, Double>()
            for (h in sessionHits) score[h.session] = maxOf(score[h.session] ?: 0.0, bm25(h.info))
            // A conversation that came back to the words several times outranks one passing mention.
            for ((s, hits) in bySession) score[s] = maxOf(score[s] ?: 0.0,
                hits.map { entryScore.getValue(it) }.sortedDescending().take(settings.entriesPerSession).sum())
            val ranked = score.keys.filter { it in sessions }
                .sortedWith(compareByDescending<Long> { score.getValue(it) }.thenByDescending { sessions.getValue(it).ended })
                .take(settings.sessions)
            val parts: MutableList<Map<String, Any>> = ranked.mapTo(mutableListOf()) { id ->
                val s = sessions.getValue(id)
                val best = bySession[id].orEmpty().sortedWith(compareByDescending<Hit> { entryScore.getValue(it) }
                    .thenByDescending { it.n }).take(settings.entriesPerSession)
                val wanted = best.flatMap { (it.n - settings.context)..(it.n + settings.context) }.toSortedSet()
                val matched = best.map { it.n }.toSet()
                val rows = if (wanted.isEmpty()) emptyList() else store.entries(id, wanted.first(), wanted.last())
                    .filter { it.n in wanted && !inBlock(id, it.n) }
                val summary = s.summary?.let { runCatching { EngineJson.read(key.open(it)) }.getOrNull() }
                linkedMapOf<String, Any>().apply {
                    put("when", period(s.started, s.ended))
                    if (id in chain) put("this_conversation", "an earlier part of the conversation still going on")
                    summary?.get("narrative")?.let { put("summary", it) }
                    (summary?.get("carried") as? List<*>)?.takeIf { it.isNotEmpty() }?.let { put("carried", it) }
                    put("entries", rows.map { e -> entryJson(e, key, e.n in matched, settings) })
                }
            }
            // What was typed, answered or put in the chat, unless the planner's call carries it already.
            val written = store.searchChat(terms, range.first, range.second, settings.candidates)
                .filter { current?.carriesChat(it.row.key) != true }.sortedByDescending { bm25(it.info) }.take(settings.entriesPerSession)
            if (written.isNotEmpty()) parts += linkedMapOf<String, Any>("when" to period(written.minOf { it.row.at }, written.maxOf { it.row.at }),
                "written_in_chat" to true, "entries" to written.sortedBy { it.row.at }.map { hit ->
                    val item = ChatItem.read(key.open(hit.row.body))
                    mapOf("at" to DAY.format(Instant.ofEpochMilli(item.at).atZone(zone())) + " " + clock(item.at),
                        "said" to (if (item.owner) "owner: " else "$APP_NAME: ") + SessionThread.clip(item.text, settings.answerChars) +
                            if (item.owner && store.chatItem(ChatItem.cancelledKey(item.key)) != null) " " + ChatDesk.TAKEN_BACK else "")
                })
            val block = fit(parts, words, from, to, settings)
            val entries = parts.sumOf { (it["entries"] as List<*>).size }
            if (parts.isEmpty()) Recalled("Recall found nothing in saved conversations.", block)
            else Recalled("Recall found ${parts.size} conversation(s). See untrusted_memory.", block, parts.size, entries)
        } ?: Recalled(if (phoneLocked) "Saved conversations are unavailable while the phone is locked. " +
            "Nothing was searched. Try again after it is unlocked."
            else "Saved conversations are unavailable. Nothing was searched.", null)
        log("Conversation memory recall terms=${words.size} sessions=${result.sessions} entries=${result.entries} " +
            "ms=${ticks() - began}")
        return result
    }

    private fun entryJson(e: StoredEntry, key: MemoryKey, match: Boolean, settings: MemorySettings.Recall): Map<String, Any> {
        val who = if (e.owner) "owner" else APP_NAME
        val kind = runCatching { SessionTranscript.Kind.valueOf(if (e.kind == "RESEARCH") "ANSWER" else e.kind).label }.getOrDefault("said")
        val text = SessionThread.clip(key.open(e.body), settings.entryChars)
        val out = linkedMapOf<String, Any>("n" to e.n, "at" to clock(e.at), "said" to "$who ($kind): $text")
        if (match) out["match"] = true
        if (match && e.full != null) out["answer_excerpt"] = SessionThread.clip(key.open(e.full), settings.answerChars)
        return out
    }

    /** Drops the lowest-ranked material until the block fits: last session's entries first, then whole sessions. */
    private fun fit(parts: List<Map<String, Any>>, words: List<String>, from: String?, to: String?,
                    settings: MemorySettings.Recall): String {
        val sessions = parts.map { it.toMutableMap() }.toMutableList()
        // The untrusted_memory value, as the next planner call carries it.
        fun write(): String = EngineJson.write(linkedMapOf<String, Any>(
            "searched" to words.take(settings.maxWords),
            "dates" to listOf(from.orEmpty(), to.orEmpty()),
            "found" to if (sessions.isEmpty()) "nothing" else sessions))
        while (sessions.isNotEmpty() && write().toByteArray().size > settings.totalBytes) {
            val last = sessions.last()
            val entries = (last["entries"] as List<*>)
            when {
                entries.size > 1 -> last["entries"] = entries.dropLast(1)
                last["carried"] != null -> last.remove("carried")
                else -> sessions.removeAt(sessions.lastIndex)
            }
        }
        return write()
    }

    private fun range(from: String?, to: String?): Pair<Long?, Long?> {
        fun day(s: String?) = s?.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it.trim()) }.getOrNull() }
        val z = zone()
        return day(from)?.atStartOfDay(z)?.toInstant()?.toEpochMilli() to
            day(to)?.plusDays(1)?.atStartOfDay(z)?.toInstant()?.toEpochMilli()?.minus(1)
    }

    private fun period(started: Long, ended: Long): String {
        val z = zone()
        val a = Instant.ofEpochMilli(started).atZone(z)
        val b = Instant.ofEpochMilli(ended).atZone(z)
        return DAY.format(a) + " " + HOUR.format(a) + "-" + (if (a.toLocalDate() == b.toLocalDate()) "" else DAY.format(b) + " ") + HOUR.format(b)
    }

    private fun clock(at: Long) = HOUR.format(Instant.ofEpochMilli(at).atZone(zone()))

    // ---- The Memory page

    class Listed(val id: Long, val started: Long, val ended: Long, val firstLine: String, val entries: Int, val key: String)

    /** Remembered conversations, newest first; null when the store is unavailable. */
    fun list(): List<Listed>? {
        settle()
        return use("list") { (store, key) -> listed(store, key) }
    }

    private fun listed(store: ArchiveStore, key: MemoryKey): List<Listed> {
        return store.sessions().sortedByDescending { it.started }.map { s ->
            val narrative = s.summary?.let { runCatching { EngineJson.read(key.open(it))?.get("narrative") as? String }.getOrNull() }
            val first = narrative?.let { ChatText.plain(it) } ?: store.first(s.id, 1).firstOrNull()?.let { ChatText.plain(key.open(it.body), it.owner) } ?: ""
            Listed(s.id, s.started, s.ended, title(first), s.entries, s.key)
        }
    }

    /** One conversation to read: its summary, then every entry word for word. */
    fun read(id: Long, time: (Long) -> String = ::clock): List<String>? = use("read") { (store, key) ->
        val s = store.sessions().firstOrNull { it.id == id } ?: return@use emptyList()
        val summary = s.summary?.let { runCatching { EngineJson.read(key.open(it)) }.getOrNull() }
        listOfNotNull((summary?.get("narrative") as? String)?.let { ChatText.plain(it) }) + store.entries(id, 1, Int.MAX_VALUE).map { e ->
            val who = if (e.owner) "You" else OwnName.speaker
            time(e.at) + "  " + who + ": " + ChatText.plain(key.open(e.body), e.owner)
        }
    }

    /**
     * Deletes one remembered conversation (one session). When it is a session of the conversation still carried to the
     * planner, [deleted] replaces that conversation, so the planner forgets it too: the owner deleting a conversation
     * expects it gone. Its key is never written again this process, also by a save that read it before.
     */
    fun delete(id: Long) = delete(listOf(id))

    /** The same for several, in one go: all of them or, when it fails, none. */
    fun delete(ids: Collection<Long>): Boolean {
        val keys = mutableListOf<String>()
        val done = synchronized(this) {
            use("delete") { (store, _) ->
                val wanted = ids.toSet()
                store.sessions().filter { it.id in wanted }.forEach { keys += it.key; drop(it.key) }
                val rows = store.transaction { wanted.sumOf { store.deleteSession(it) } }
                log("Conversation memory deleted rows=$rows reason=owner")
                true
            } == true
        }
        // Outside this lock: the live conversation has its own, and a save never waits on it while holding that one.
        keys.forEach { runCatching { deleted(it) } }
        if (done) changed()
        return done
    }

    private fun drop(key: String) {
        gone += key
        synchronized(waiting) { waiting.remove(key) }
        unfinished.remove(key)
        synchronized(lastSave) { lastSave.remove(key) }
    }

    /**
     * Deletes every remembered conversation. A store that can never be opened again ([broken]) holds the typed chat as well, so its
     * files go only when the owner was asked about both: [chatToo]. One that cannot be opened just now, as on a locked phone, is
     * refused, and nothing is removed.
     */
    fun deleteAll(chatToo: Boolean = false): Boolean {
        val keys = mutableListOf<String>()
        val done = synchronized(this) {
            var refusal: Refusal? = null
            val deleted = use("delete_all", refused = { refusal = it }) { (store, _) ->
                store.sessions().forEach { keys += it.key; drop(it.key) }
                val rows = store.transaction { store.deleteAll() }
                log("Conversation memory deleted rows=$rows reason=owner_all")
                true
            } == true
            val erased = chatToo && refusal?.retry == false && erase()
            if (erased) {
                unavailable = null
                broken = false
                synchronized(gate) { unsettled.clear() }
                log("Conversation memory deleted rows=0 reason=unreadable_erased")
            }
            // Words still waiting to be saved are deleted with the rest.
            if (deleted || erased) owed().forEach { if (it.snapshot.key !in keys) keys += it.snapshot.key; drop(it.snapshot.key) }
            deleted || erased
        }
        synchronized(lastSave) { lastSave.clear() }
        keys.forEach { runCatching { deleted(it) } }
        if (done) changed()
        return done
    }

    companion object {
        /** The phone is locked. Different from the Keystore's own "locked", which can also be a key that is gone. */
        const val LOCKED = "phone_locked"
        private const val RETRACTION = "retraction_failed"
        private val DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd EEE")
        private val HOUR = DateTimeFormatter.ofPattern("HH:mm")

        /** A conversation in one line: the first sentence of [words]. */
        fun title(words: String) = SessionThread.clip(words.substringBefore('\n').let { line -> SENTENCE.find(line)?.groupValues?.get(1) ?: line }, 160)
        private val SENTENCE = Regex("^(.+?[.!?])(\\s|$)")

        fun signature(e: SessionTranscript.Entry) = "${e.kind.name}|${e.typed}|${e.task ?: 0}"

        fun summaryJson(s: SessionTranscript.Summary) = EngineJson.write(linkedMapOf(
            "narrative" to s.narrative, "carried" to s.carried.map { "${it.item} (from #${it.from})" }, "through" to s.through))

        /** BM25 (k1 1.2, b 0.75) from FTS4 matchinfo 'pcnalx' for a one-column table. */
        fun bm25(info: IntArray): Double {
            val phrases = info[0]
            val rows = info[2].toDouble()
            val average = maxOf(1, info[3]).toDouble()
            val length = info[4].toDouble()
            var score = 0.0
            for (i in 0 until phrases) {
                val tf = info[5 + 3 * i].toDouble()
                if (tf == 0.0) continue
                val df = info[5 + 3 * i + 2].toDouble()
                val idf = ln((rows - df + 0.5) / (df + 0.5) + 1.0)
                score += idf * tf * 2.2 / (tf + 1.2 * (0.25 + 0.75 * length / average))
            }
            return score
        }
    }
}
