package dev.airhand.phone

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import java.io.Closeable
import java.util.concurrent.Executors

/**
 * Does the work of Setup › Export and import, apart from the page: that is built anew when the phone is turned or folded. One thing at a time, off
 * the main thread. All that the page reads belongs to the main thread.
 */
internal class DataDesk(private val phone: PhoneApp) {
    /** How the last thing ended. */
    class Note(val title: String, val words: String, val good: Boolean = false)
    class Work(val words: String) {
        @Volatile var over = false
        @Volatile var share = 0
        /** Closed to end a read or a write that waits for the web. */
        @Volatile var line: Closeable? = null
    }
    /** A file that was checked and can be imported. */
    class Incoming(val name: String, val found: DataCopy.Found, val held: DataHeld) { val without = none() }

    var note: Note? = null
    var work: Work? = null
        private set
    var incoming: Incoming? = null
        private set
    /** What there is to export. Null until it was read. */
    var own: DataCopy.Own? = null
        private set
    /** What the owner unticked for the export. */
    val without = none()
    var changed: () -> Unit = {}

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "airhand-data") }
    private val resolver get() = phone.contentResolver
    private val copy by lazy {
        DataCopy(phone.conversations, phone.chat, phone.chatPhotos, phone.fileDesk.files, phone.personalMemory, live = { if (phone.call.open) phone.thread.transcript.storeKey() else null },
            known = { phone.thread.transcript.storeKeys() }, opens = ::opens)
    }

    /** The page was opened anew. */
    fun fresh() { without.values.forEach { it.clear() }; if (work == null) forget() }
    /** The page goes for good. How a cancelled thing ended is told when it opens again. */
    fun leave() { changed = {}; note = null; cancel(); if (work == null) forget() }
    /** Just after an unlock the lock can still read as on for a moment, so what cannot be read is tried again. */
    fun look(again: Int = 20) { main.removeCallbacksAndMessages(LOOK); worker.execute { val now = copy.own(); main.post { own = now; changed(); if (now.talks == null && again > 0) main.postDelayed({ look(again - 1) }, LOOK, 400) } } }

    /** The owner goes back, or away from the page. What runs leaves nothing behind. */
    fun cancel() { work?.let { it.over = true; it.line?.let { line -> kotlin.concurrent.thread { runCatching { line.close() } } } } }
    fun forget() { incoming?.let { old -> worker.execute { old.held.close() } }; incoming = null }

    private fun begin(words: String, job: (Work) -> () -> Unit) {
        if (work != null) return
        val now = Work(words)
        work = now
        note = null
        changed()
        worker.execute {
            val then = job(now)
            main.post { work = null; then(); changed(); look() }
        }
    }

    // ---- Out

    fun export(to: Uri) {
        val own = own
        begin("Exporting…") { work ->
            val began = System.nanoTime()
            // Should the app be closed in the middle, its next start removes what lies there.
            mark(to)
            var missing = 0
            val problem = runCatching {
                // Not every app that keeps files knows how to empty one first. This one is new.
                val out = checkNotNull(runCatching { resolver.openOutputStream(to, "wt") }.getOrNull() ?: resolver.openOutputStream(to)).also { work.line = it }
                out.use { missing = copy.write(it, own ?: copy.own(), without, { !work.over }) { share -> tell(work, share) } }
            }.exceptionOrNull()
            // It is whole, also when Cancel came a moment too late.
            if (problem != null) remove(to)
            mark(null)
            Log.i("AirhandData", "Data export good=${problem == null} ms=${(System.nanoTime() - began) / 1_000_000} reason=${problem?.javaClass?.simpleName}")
            val name = if (problem == null) name(to) else "";
            { note = if (problem == null) exported(name, missing) else if (work.over) Note("Export cancelled", NO_FILE) else Note("Couldn’t export", reason(problem) + NO_FILE) }
        }
    }

    private fun remove(uri: Uri) {
        if (!runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)) runCatching { resolver.openOutputStream(uri, "wt")?.close() }
    }

    private val notes by lazy { phone.getSharedPreferences("options", 0) }
    private fun mark(uri: Uri?) {
        val grant = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if (uri != null) runCatching { resolver.takePersistableUriPermission(uri, grant) }
        else notes.getString(UNFINISHED, null)?.let { old -> runCatching { resolver.releasePersistableUriPermission(Uri.parse(old), grant) } }
        notes.edit().apply { if (uri == null) remove(UNFINISHED) else putString(UNFINISHED, uri.toString()) }.commit()
    }
    /** At the app's start. */
    fun tidy() {
        val left = notes.getString(UNFINISHED, null) ?: return
        remove(Uri.parse(left))
        mark(null)
        main.post { if (work == null) { note = Note("Couldn’t export", "$APP_NAME was closed. $NO_FILE"); changed() } }
    }
    /** The page that chose what to export is gone, and the new one does not know it. */
    fun lost(to: Uri) = begin("Exporting…") { remove(to); { note = Note("Couldn’t export", "$APP_NAME was closed. $NO_FILE") } }

    // ---- In

    fun open(from: Uri) = begin("Checking the file…") { work ->
        val began = System.nanoTime()
        var held: DataHeld? = null
        val result = runCatching {
            // Whoever holds the file may be slow or change it. What is checked has to be what is imported.
            held = checkNotNull(resolver.openInputStream(from)).also { work.line = it }.use { DataHeld.take(it, phone.cacheDir, DataFile.Limits().file) { !work.over } }
            copy.check(held!!.open()) { !work.over }
        }
        val problem = result.exceptionOrNull()
        Log.i("AirhandData", "Data check good=${problem == null} ms=${(System.nanoTime() - began) / 1_000_000} reason=${(problem as? BadData)?.why ?: problem?.javaClass?.simpleName}")
        val found = result.getOrNull()
        val name = name(from)
        if (found == null) held?.close();
        {
            forget()
            if (found != null) incoming = Incoming(name, found, held!!)
            else if (!work.over) note = if (problem is BadData) Note("This file can’t be imported", "It isn’t a $APP_NAME export, or it is damaged.") else Note("Couldn’t open the file", reason(problem) + NOTHING)
        }
    }

    fun bring() {
        val file = incoming ?: return
        val count = DataKind.entries.sumOf { kind -> file.found.rows(kind).count { it.free && it.id !in file.without.getValue(kind) } }
        begin("Importing…") { work ->
            val began = System.nanoTime()
            // What the app's start still tidies up must not meet pictures that no message names yet.
            phone.io.submit {}.get()
            val problem = runCatching { copy.bring(file.held::open, file.found, file.without, { !work.over }) { share -> tell(work, share) } }.exceptionOrNull()
            Log.i("AirhandData", "Data import good=${problem == null} rows=$count ms=${(System.nanoTime() - began) / 1_000_000} reason=${problem?.javaClass?.simpleName}");
            {
                forget()
                if (problem == null) phone.chatPage?.get()?.anew()
                note = if (problem == null) Note("Imported", "$count added.", good = true) else if (work.over) Note("Import cancelled", NOTHING) else Note("Couldn’t import", reason(problem) + NOTHING)
            }
        }
    }

    private fun tell(work: Work, share: Int) { if (share.coerceIn(0, 100) != work.share) { work.share = share.coerceIn(0, 100); main.post { if (this.work === work) changed() } } }

    private fun reason(problem: Throwable?) = when {
        problem is PersonalMemory.Full -> if (problem.photos) "Memory has no room for these photos. " else "Memory has no room for all of these. Untick some, or delete some first. "
        problem is ChatPhotos.Full -> "There is no room for all of these pictures. "
        phone.conversations.phoneLocked -> "The phone was locked. "
        problem is DataClosed -> "Not everything could be read. "
        generateSequence(problem) { it.cause }.any { it is android.database.sqlite.SQLiteFullException || (it as? android.system.ErrnoException)?.errno == android.system.OsConstants.ENOSPC } -> "The storage is full. "
        else -> ""
    }

    private fun name(uri: Uri) = runCatching { resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()?.ifBlank { null } ?: "The file"

    companion object {
        /** Names the next look among what waits. */
        private const val LOOK = "look"
        private const val UNFINISHED = "export_unfinished"
        private const val NO_FILE = "No file was saved."
        private const val NOTHING = "Nothing was changed."
        private const val PIXELS = 50_000_000L
        fun exported(name: String, missing: Int) = if (missing == 0) Note("Exported", "$name is where you saved it.", good = true)
            else if (missing == 1) Note("Exported, but 1 picture is missing", "It couldn’t be read.") else Note("Exported, but $missing pictures are missing", "They couldn’t be read.")
        fun none(): Map<DataKind, MutableSet<String>> = DataKind.entries.associateWith { HashSet() }

        /** Its size is known before any of it is opened, and then a small one is made of it. */
        fun opens(bytes: ByteArray): Boolean {
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }
            if (size.outWidth <= 0 || size.outHeight <= 0 || size.outWidth.toLong() * size.outHeight > PIXELS) return false
            val part = BitmapFactory.Options().apply { inSampleSize = 8; inPreferredConfig = android.graphics.Bitmap.Config.RGB_565 }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, part)?.recycle() != null
        }
    }
}
