package dev.airhand.phone

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom

/**
 * The remembered-conversation database on the phone: the platform SQLite with FTS4 (lab 5586 has SQLite 3.50.6
 * with FTS3 and FTS4, no FTS5). Text columns hold AES-GCM sealed bytes; the full-text tables hold keyed word hashes.
 * The entry index keeps no copy of its documents (FTS4 external content): a document is rebuilt from the sealed text
 * with [key] to delete it, which saved 40% of the disk at 200,000 entries.
 * Android's default handler deletes a corrupt database; this one is opened with a handler that leaves it alone.
 */
internal class SqliteArchiveStore private constructor(private val db: SQLiteDatabase, private val file: File,
                                                     private val key: MemoryKey) : ArchiveStore {
    /** Removes one entry's words from the index, before its row goes: FTS4 reads the document back through entry_docs. */
    private fun unindex(id: Long) = db.execSQL("delete from entry_index where rowid = ?", arrayOf(id))

    override fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        try {
            return block().also { db.setTransactionSuccessful() }
        } finally { db.endTransaction() }
    }

    override fun session(key: String) = db.rawQuery("$SESSION where key = ?", arrayOf(key)).use { c ->
        if (c.moveToFirst()) stored(c) else null
    }

    override fun saveSession(key: String, started: Long, ended: Long, summary: ByteArray?, summaryDoc: String?): Long {
        val existing = session(key)
        val values = ContentValues().apply {
            put("key", key); put("started", started); put("ended", ended)
            if (summary != null) put("summary", summary) else putNull("summary")
        }
        val id = if (existing == null) db.insertOrThrow("sessions", null, values) else {
            db.update("sessions", values, "id = ?", arrayOf(existing.id.toString())); existing.id
        }
        db.execSQL("delete from summary_index where rowid = ?", arrayOf(id))
        if (summaryDoc != null) db.execSQL("insert into summary_index(rowid, doc) values (?, ?)", arrayOf(id, summaryDoc))
        return id
    }

    override fun signatures(session: Long) = db.rawQuery("select n, sig from entries where session = ?",
        arrayOf(session.toString())).use { c -> buildMap { while (c.moveToNext()) put(c.getInt(0), c.getString(1)) } }

    override fun putEntries(session: Long, entries: List<NewEntry>) {
        val find = db.compileStatement("select id from entries where session = ? and n = ?")
        val insert = db.compileStatement("insert or replace into entries(session, n, at, owner, kind, typed, sig, body, full) " +
            "values (?, ?, ?, ?, ?, ?, ?, ?, ?)")
        val index = db.compileStatement("insert into entry_index(rowid, body) values (?, ?)")
        for (e in entries) {
            find.bindLong(1, session); find.bindLong(2, e.n.toLong())
            runCatching { find.simpleQueryForLong() }.getOrNull()?.let(::unindex)
            insert.clearBindings()
            insert.bindLong(1, session); insert.bindLong(2, e.n.toLong()); insert.bindLong(3, e.at)
            insert.bindLong(4, if (e.owner) 1 else 0); insert.bindString(5, e.kind); insert.bindLong(6, if (e.typed) 1 else 0)
            insert.bindString(7, e.sig); insert.bindBlob(8, e.body)
            if (e.full != null) insert.bindBlob(9, e.full) else insert.bindNull(9)
            val id = insert.executeInsert()
            index.bindLong(1, id); index.bindString(2, e.doc); index.executeInsert()
        }
        listOf(find, insert, index).forEach { it.close() }
        db.execSQL("update sessions set entries = (select count(*) from entries where session = ?) where id = ?", arrayOf(session, session))
    }

    override fun deleteEntries(session: Long, numbers: Collection<Int>): Int {
        var rows = 0
        for (n in numbers) {
            val id = db.rawQuery("select id from entries where session = ? and n = ?", arrayOf(session.toString(), n.toString()))
                .use { if (it.moveToFirst()) it.getLong(0) else null } ?: continue
            unindex(id)
            rows += db.delete("entries", "id = ?", arrayOf(id.toString()))
        }
        db.execSQL("update sessions set entries = (select count(*) from entries where session = ?) where id = ?", arrayOf(session, session))
        return rows
    }

    override fun sessions() = db.rawQuery(SESSION, null).use { c -> buildList { while (c.moveToNext()) add(stored(c)) } }

    override fun entries(session: Long, from: Int, to: Int) = db.rawQuery(
        "select session, n, at, owner, kind, typed, body, full from entries where session = ? and n between ? and ? order by n",
        arrayOf(session.toString(), from.toString(), to.toString())).use { c ->
        buildList {
            while (c.moveToNext()) add(StoredEntry(c.getLong(0), c.getInt(1), c.getLong(2), c.getInt(3) == 1, c.getString(4),
                c.getInt(5) == 1, c.getBlob(6), if (c.isNull(7)) null else c.getBlob(7)))
        }
    }

    override fun first(session: Long, count: Int) = db.rawQuery(
        "select session, n, at, owner, kind, typed, body, full from entries where session = ? order by n limit ?",
        arrayOf(session.toString(), count.toString())).use { c ->
        buildList {
            while (c.moveToNext()) add(StoredEntry(c.getLong(0), c.getInt(1), c.getLong(2), c.getInt(3) == 1, c.getString(4),
                c.getInt(5) == 1, c.getBlob(6), if (c.isNull(7)) null else c.getBlob(7)))
        }
    }

    override fun deleteSession(id: Long): Int {
        val ids = db.rawQuery("select id from entries where session = ?", arrayOf(id.toString())).use { c ->
            buildList { while (c.moveToNext()) add(c.getLong(0)) } }
        for (e in ids) unindex(e)
        db.execSQL("delete from summary_index where rowid = ?", arrayOf(id))
        val rows = db.delete("entries", "session = ?", arrayOf(id.toString()))
        return rows + db.delete("sessions", "id = ?", arrayOf(id.toString()))
    }

    override fun deleteAll(): Int {
        // A fresh, empty index: nothing of the old one stays (secure_delete overwrites its pages).
        db.execSQL("drop table entry_index")
        db.execSQL(ENTRY_INDEX)
        val rows = db.delete("entries", null, null) + db.delete("sessions", null, null)
        db.execSQL("delete from summary_index")
        // Merges the index so no deleted word hash stays in its segments.
        db.execSQL("insert into summary_index(summary_index) values('optimize')")
        return rows
    }

    /** Words side by side must all be there. */
    private fun match(words: List<String>, every: Boolean = false) = words.joinToString(if (every) " " else " OR ")

    override fun searchEntries(words: List<String>, from: Long?, to: Long?, limit: Int, every: Boolean) = db.rawQuery(
        "select e.id, e.session, e.n, e.at, matchinfo(entry_index, 'pcnalx') from entry_index join entries e " +
            "on e.id = entry_index.rowid where entry_index match ? and e.at between ? and ? order by e.at desc limit ?",
        arrayOf(match(words, every), (from ?: Long.MIN_VALUE).toString(), (to ?: Long.MAX_VALUE).toString(), limit.toString())
    ).use { c -> buildList { while (c.moveToNext()) add(Hit(c.getLong(0), c.getLong(1), c.getInt(2), c.getLong(3), ints(c.getBlob(4)))) } }

    override fun searchSessions(words: List<String>, from: Long?, to: Long?) = db.rawQuery(
        "select s.id, s.id, 0, s.ended, matchinfo(summary_index, 'pcnalx') from summary_index join sessions s " +
            "on s.id = summary_index.rowid where summary_index match ? and s.ended >= ? and s.started <= ?",
        arrayOf(match(words), (from ?: Long.MIN_VALUE).toString(), (to ?: Long.MAX_VALUE).toString())
    ).use { c -> buildList { while (c.moveToNext()) add(Hit(c.getLong(0), c.getLong(1), c.getInt(2), c.getLong(3), ints(c.getBlob(4)))) } }

    override fun length(session: Long, seconds: Long) = db.execSQL("update sessions set seconds = ? where id = ?", arrayOf(seconds, session))

    override fun calls(before: Long, limit: Int) = db.rawQuery("$SESSION where ended < ? and exists(select 1 from entries " +
        "where session = sessions.id and owner = 1) order by ended desc limit ?", arrayOf(before.toString(), limit.toString())).use { c ->
        buildList { while (c.moveToNext()) add(stored(c)) } }

    override fun putChat(items: List<NewChat>) {
        for (e in items) {
            val id = db.insertWithOnConflict("chat", null, ContentValues().apply {
                put("key", e.key); put("at", e.at); put("owner", if (e.owner) 1 else 0); put("kind", e.kind); put("body", e.body)
            }, SQLiteDatabase.CONFLICT_IGNORE)
            if (id > 0) db.execSQL("insert into chat_index(rowid, doc) values (?, ?)", arrayOf<Any>(id, e.doc))
        }
    }

    override fun chat(before: Long, limit: Int) = db.rawQuery("$CHAT where at < ? order by at desc, id desc limit ?",
        arrayOf(before.toString(), limit.toString())).use { c -> buildList { while (c.moveToNext()) add(item(c)) } }

    override fun chatItem(key: String) = db.rawQuery("$CHAT where key = ?", arrayOf(key)).use { if (it.moveToFirst()) item(it) else null }

    override fun deleteChat(key: String): Int {
        val id = db.rawQuery("select id from chat where key = ?", arrayOf(key)).use { if (it.moveToFirst()) it.getLong(0) else null } ?: return 0
        db.execSQL("delete from chat_index where rowid = ?", arrayOf(id))
        // Merges the index so no deleted word hash stays in its segments.
        db.execSQL("insert into chat_index(chat_index) values('optimize')")
        return db.delete("chat", "id = ?", arrayOf(id.toString()))
    }

    override fun searchChat(words: List<String>, from: Long?, to: Long?, limit: Int, every: Boolean) = db.rawQuery(
        "select c.key, c.at, c.owner, c.kind, c.body, matchinfo(chat_index, 'pcnalx') from chat_index join chat c on c.id = chat_index.rowid " +
            "where chat_index match ? and c.at between ? and ? order by c.at desc limit ?",
        arrayOf(match(words, every), (from ?: Long.MIN_VALUE).toString(), (to ?: Long.MAX_VALUE).toString(), limit.toString())
    ).use { c -> buildList { while (c.moveToNext()) add(ChatHit(item(c), ints(c.getBlob(5)))) } }

    private fun item(c: android.database.Cursor) = StoredChat(c.getString(0), c.getLong(1), c.getInt(2) == 1, c.getString(3), c.getBlob(4))

    /** Documents the two indexes hold, counted in their own size tables (not the entries table). */
    override fun indexRows() = listOf("entry_index_docsize", "summary_index_docsize").sumOf { t ->
        db.rawQuery("select count(*) from $t", null).use { it.moveToFirst(); it.getInt(0) } }

    override fun bytes() = file.length() + File(file.path + "-wal").length()

    override fun close() = db.close()

    /** For the lab proof: index rows matching [words] read from the index alone, and FTS4's own integrity check. */
    fun rawMatches(words: List<String>) = db.rawQuery("select count(*) from entry_index where entry_index match ?",
        arrayOf(words.joinToString(" OR "))).use { it.moveToFirst(); it.getInt(0) }
    fun verify() = db.execSQL("insert into entry_index(entry_index) values ('integrity-check')")

    private fun stored(c: android.database.Cursor) =
        StoredSession(c.getLong(0), c.getString(1), c.getLong(2), c.getLong(3), if (c.isNull(4)) null else c.getBlob(4), c.getInt(5),
            if (c.isNull(6)) null else c.getLong(6))

    companion object {
        private const val SESSION = "select id, key, started, ended, summary, entries, seconds from sessions"
        private const val CHAT = "select key, at, owner, kind, body from chat"
        const val FOLDER = "conversation-memory"
        private const val DATABASE = "conversations.db"
        private const val KEY = "conversations.key"

        private fun ints(blob: ByteArray): IntArray {
            val buffer = ByteBuffer.wrap(blob).order(ByteOrder.nativeOrder())
            return IntArray(blob.size / 4) { buffer.getInt() }
        }

        /**
         * The entry index keeps no copy of its documents (FTS4 external content). FTS4 reads a document back only to
         * delete it, through this view, which rebuilds it from the sealed text with the store's key.
         */
        private const val ENTRY_INDEX = "create virtual table entry_index using fts4(content=\"entry_docs\", body, tokenize=simple)"
        private const val ENTRY_DOCS = "create view entry_docs as select id as rowid, " +
            "memory_doc(hex(body) || ':' || coalesce(hex(full), '')) as body from entries"

        private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

        private fun connect(file: File, create: Boolean, key: MemoryKey): SQLiteDatabase = connect(file, create).also { db ->
            db.setCustomScalarFunction("memory_doc") { both ->
                val body = both.substringBefore(':')
                val full = both.substringAfter(':')
                key.entryDoc(key.open(unhex(body)).toString(), if (full.isEmpty()) null else key.open(unhex(full)))
            }
        }

        private fun connect(file: File, create: Boolean): SQLiteDatabase = SQLiteDatabase.openDatabase(file,
            SQLiteDatabase.OpenParams.Builder()
                .setOpenFlags(if (create) SQLiteDatabase.CREATE_IF_NECESSARY else SQLiteDatabase.OPEN_READWRITE)
                .setErrorHandler { }
                .build()).also { db ->
            // Deleted rows are overwritten, not left in free pages.
            db.rawQuery("pragma secure_delete = on", null).use { it.moveToFirst() }
        }

        private fun schema(db: SQLiteDatabase) {
            db.execSQL("create table meta(name text primary key, value blob not null)")
            db.execSQL("create table sessions(id integer primary key, key text not null unique, started integer not null, " +
                "ended integer not null, summary blob, entries integer not null default 0)")
            db.execSQL("create index sessions_time on sessions(ended)")
            db.execSQL("create table entries(id integer primary key, session integer not null references sessions(id), " +
                "n integer not null, at integer not null, owner integer not null, kind text not null, typed integer not null, " +
                "sig text not null, body blob not null, full blob, unique(session, n))")
            db.execSQL("create index entries_time on entries(at)")
            db.execSQL(ENTRY_DOCS)
            db.execSQL(ENTRY_INDEX)
            db.execSQL("create virtual table summary_index using fts4(doc, tokenize=simple)")
            db.execSQL("pragma user_version = 1")
            chat(db)
        }

        /** Version 2: how long a call was, and the chat. Version 1's rows stay as they are. */
        private fun chat(db: SQLiteDatabase) {
            db.beginTransaction()
            try {
                db.execSQL("alter table sessions add column seconds integer")
                db.execSQL("create table chat(id integer primary key, key text not null unique, at integer not null, " +
                    "owner integer not null, kind text not null, body blob not null)")
                db.execSQL("create index chat_time on chat(at)")
                db.execSQL("create virtual table chat_index using fts4(doc, tokenize=simple)")
                db.execSQL("pragma user_version = 2")
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }

        /**
         * Opens the store under [folder]. First use (no folder) makes a new one in a side folder and moves it into
         * place in one rename. A database without its key, a key without its database, an unreadable database or a key
         * that does not open it is reported and left untouched: only the owner's Delete all removes it ([erase]).
         */
        fun open(folder: File, sealer: Sealer): ArchiveOpen {
            val file = File(folder, DATABASE)
            val keyFile = File(folder, KEY)
            if (!folder.exists()) return create(folder, sealer)
            if (!keyFile.exists()) return ArchiveOpen.Unavailable(if (file.exists()) "key_missing" else "missing", false)
            if (!file.exists()) return ArchiveOpen.Unavailable("missing", false)
            val raw = try { sealer.open(keyFile.readBytes()) } catch (e: Exception) {
                // Lost for good: the phone's key is another one now or was withdrawn, or the file is no key. Whatever else the Keystore says may pass.
                val lost = e is android.security.keystore.KeyPermanentlyInvalidatedException || e is javax.crypto.AEADBadTagException ||
                    e is IllegalArgumentException
                return ArchiveOpen.Unavailable(if (lost) "key_unreadable" else "locked", !lost)
            }
            val key = try { MemoryKey(raw) } catch (e: Exception) { return ArchiveOpen.Unavailable("key_unreadable", false) }
                finally { raw.fill(0) }
            val db = try { connect(file, false, key) } catch (e: SQLiteException) {
                key.wipe()
                return refused(e)
            }
            val ok = try {
                check(db.version in 1..2)
                val check = db.rawQuery("select value from meta where name = 'check'", null).use { it.moveToFirst(); it.getBlob(0) }
                (key.open(check) == MemoryKey.CHECK).also { if (it && db.version == 1) chat(db) }
            } catch (e: SQLiteException) {
                db.close()
                key.wipe()
                return refused(e)
            } catch (_: Exception) { false }
            if (!ok) { db.close(); key.wipe(); return ArchiveOpen.Unavailable("unreadable", false) }
            return ArchiveOpen.Ready(SqliteArchiveStore(db, file, key), key)
        }

        /** Only a database that is spoiled stays so. A full disk or a file in use does not. */
        private fun refused(e: SQLiteException) = (e is android.database.sqlite.SQLiteDatabaseCorruptException).let { spoiled ->
            ArchiveOpen.Unavailable(if (spoiled) "unreadable" else "busy", !spoiled) }

        private fun create(folder: File, sealer: Sealer): ArchiveOpen {
            val side = File(folder.parentFile, FOLDER + ".new")
            side.deleteRecursively()
            check(side.mkdirs())
            val raw = ByteArray(MemoryKey.SIZE).also(SecureRandom()::nextBytes)
            val sealed = try { sealer.seal(raw) } catch (e: Exception) {
                raw.fill(0)
                side.deleteRecursively()
                return ArchiveOpen.Unavailable("locked", true)
            }
            val key = MemoryKey(raw)
            raw.fill(0)
            File(side, KEY).writeBytes(sealed)
            connect(File(side, DATABASE), true, key).use { db ->
                schema(db)
                db.execSQL("insert into meta(name, value) values ('check', ?)", arrayOf(key.seal(MemoryKey.CHECK)))
            }
            check(side.renameTo(folder))
            val db = connect(File(folder, DATABASE), false, key)
            return ArchiveOpen.Ready(SqliteArchiveStore(db, File(folder, DATABASE), key), key)
        }

        /** The owner chose Delete all on an unreadable store: its files go, and the next use makes a new one. */
        fun erase(folder: File): Boolean = folder.deleteRecursively()

        fun folder(context: Context) = File(context.noBackupFilesDir, FOLDER)

        fun opener(context: Context): () -> ArchiveOpen {
            val sealer = DeviceSealer.conversationMemory(context)
            return { open(folder(context), sealer) }
        }
    }
}
