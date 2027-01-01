package dev.airhand.phone

import android.app.Instrumentation
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.util.Random

/** Conversation memory on the lab: the platform SQLite's full-text support, then the store itself. */
internal class MemoryStoreProbe(private val host: Instrumentation, private val report: Bundle) {
    fun fts() {
        val db = SQLiteDatabase.create(null)
        try {
            report.putString("sqlite_version", db.stringFor("select sqlite_version()"))
            for (v in listOf("fts3", "fts4", "fts5")) {
                val ok = runCatching { db.execSQL("create virtual table t_$v using $v(x)") }.isSuccess
                report.putString(v, if (ok) "yes" else "no")
            }
        } finally { db.close() }
    }

    private val context get() = host.targetContext
    private val root get() = File(context.noBackupFilesDir, "memory-probe")
    private val sealer get() = DeviceSealer.conversationMemory(context)
    private fun folder(name: String) = File(root, name)
    private fun opened(dir: File) = SqliteArchiveStore.open(dir, sealer)
    private fun ready(dir: File) = opened(dir) as ArchiveOpen.Ready
    private fun archive(dir: File): ConversationArchive =
        ConversationArchive({ opened(dir) }, { true }, null, { it() }, erase = { SqliteArchiveStore.erase(dir) },
            log = { if ("failed" in it || "unavailable" in it) report.putString("log_" + report.size(), it) })
    private fun check(name: String, ok: Boolean) {
        report.putString("check_$name", if (ok) "ok" else "FAILED")
        if (!ok) error("check $name failed")
    }

    /** Opening, saving, retraction after a save, deletion in step with the index, and unreadable stores. */
    fun checks() {
        root.deleteRecursively()
        val dir = folder("checks")
        // Upgrade from an install with no store: the first use makes one.
        val first = opened(dir)
        check("fresh_creates", first is ArchiveOpen.Ready && File(dir, "conversations.db").exists())
        (first as ArchiveOpen.Ready).store.close()
        val a = archive(dir)
        val wall = System.currentTimeMillis()
        val t = SessionTranscript(wall = { wall })
        t.owner("Which museum should we visit in Lisbon")
        t.airhand("The Lisbon Harbor Museum is close")
        t.request("call the bank about my card", 4)
        check("save", a.save(t.snapshot()) == true)
        val r = ready(dir)
        fun hits(word: String) = r.store.searchEntries(r.key.query(listOf(word)), null, null, 100).size
        check("search_finds", hits("museum") == 2 && hits("bank") == 1)
        t.markPrivate(4)
        a.save(t.snapshot())
        val raw = r.store as SqliteArchiveStore
        fun indexed(word: String) = raw.rawMatches(r.key.query(listOf(word)))
        check("retraction_after_save", hits("bank") == 0 && hits("museum") == 2 && indexed("bank") == 0 && indexed("museum") == 2)
        check("integrity_after_retraction", runCatching { raw.verify() }.isSuccess)
        val plain = File(dir, "conversations.db").readBytes().toString(Charsets.ISO_8859_1).lowercase()
        check("no_plain_words_on_disk", "museum" !in plain && "lisbon" !in plain && "bank" !in plain)
        val before = r.store.indexRows()
        val id = r.store.sessions().single().id
        check("delete_one", a.delete(id) && r.store.indexRows() == before - 2 && hits("museum") == 0 && indexed("museum") == 0)
        check("integrity_after_delete", runCatching { raw.verify() }.isSuccess)
        a.save(SessionTranscript(wall = { wall }).apply { owner("museum again") }.snapshot())
        check("delete_all", a.deleteAll() && r.store.indexRows() == 0 && hits("museum") == 0 && indexed("museum") == 0 &&
            r.store.sessions().isEmpty())
        check("integrity_after_delete_all", runCatching { raw.verify() }.isSuccess)
        r.store.close()
        // A corrupt file, a missing database or key: unavailable, and the files stay as they were.
        val other = folder("corrupt")
        ready(other).store.close()
        val db = File(other, "conversations.db")
        db.writeBytes(ByteArray(8192) { (it * 31).toByte() })
        val garbage = db.readBytes()
        val corrupt = opened(other)
        check("corrupt_unavailable", corrupt is ArchiveOpen.Unavailable && corrupt.reason == "unreadable" &&
            db.readBytes().contentEquals(garbage))
        val gone = folder("missing")
        ready(gone).store.close()
        File(gone, "conversations.db").delete()
        val missing = opened(gone)
        check("missing_unavailable", missing is ArchiveOpen.Unavailable && missing.reason == "missing" &&
            !File(gone, "conversations.db").exists())
        val keyless = folder("keyless")
        ready(keyless).store.close()
        File(keyless, "conversations.key").delete()
        val noKey = opened(keyless)
        check("key_missing_unavailable", noKey is ArchiveOpen.Unavailable && noKey.reason == "key_missing" &&
            File(keyless, "conversations.db").exists())
        val unreadable = archive(other)
        check("unreadable_reports", unreadable.list() == null && unreadable.unavailable == "unreadable" &&
            unreadable.recall(listOf("museum"), "", "", null).block == null)
        check("delete_all_leaves_the_chat", unreadable.broken && !unreadable.deleteAll() && other.exists())
        check("owner_delete_all_erases", unreadable.deleteAll(chatToo = true) && !other.exists())
        // The Keystore refuses for a moment, or for good.
        val whole = folder("refused")
        ready(whole).store.close()
        fun refusing(problem: Exception) = SqliteArchiveStore.open(whole, object : Sealer by sealer { override fun open(sealed: ByteArray): ByteArray = throw problem }) as ArchiveOpen.Unavailable
        check("a_refusal_may_pass", refusing(java.security.ProviderException("busy")).retry && refusing(java.security.InvalidKeyException()).retry &&
            !refusing(javax.crypto.AEADBadTagException()).retry && !refusing(android.security.keystore.KeyPermanentlyInvalidatedException()).retry)
        check("opens_again", opened(whole).let { it is ArchiveOpen.Ready && it.store.sessions().isEmpty().also { _ -> (it as ArchiveOpen.Ready).store.close() } })
        root.deleteRecursively()
    }

    /**
     * One SQLite conversation per session. Check two sessions sharing context alongside a legacy single-key record.
     * Verify the list, first entry, recall dates, recall beside the live block, deletion and the surviving legacy record.
     */
    fun split() {
        root.deleteRecursively()
        val dir = folder("split")
        val a = archive(dir)
        val zone = java.time.ZoneId.systemDefault()
        val minute = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd EEE HH:mm")
        fun at(ms: Long) = minute.format(java.time.Instant.ofEpochMilli(ms).atZone(zone))
        // Whole minutes, so each session's start falls in its own minute.
        val wall = (System.currentTimeMillis() - 3_600_000L) / 60_000L * 60_000L
        var clock = 0L
        val t = SessionTranscript(clock = { clock }, wall = { wall })
        t.owner("Which museum opens early in Lisbon")
        t.airhand("The Harbor Museum opens at 8:30")
        a.ended(t)
        clock += 4 * 60_000L
        t.newSession()
        t.owner("Book a table near the museum")
        t.airhand("Done, a table at seven")
        a.ended(t)
        // Saved before the split (1.7.0 to 1.7.3): both sessions of a conversation under its bare key.
        val oldWall = wall - 2 * 86_400_000L
        var oldClock = 0L
        val old = SessionTranscript(clock = { oldClock }, wall = { oldWall })
        old.owner("museum notes from before the split")
        oldClock += 4 * 60_000L
        old.newSession()
        old.owner("second session before the split")
        check("old_saved", a.save(SessionTranscript.Snapshot(old.key, oldWall, old.all(), null)) == true)
        val r = ready(dir)
        val raw = r.store as SqliteArchiveStore
        val first = r.store.session(t.storeKey(0))
        val second = r.store.session(t.storeKey(1))
        check("split_own_keys", first != null && second != null && first.entries == 2 && second.entries == 2 &&
            r.store.session(t.key) == null)
        first!!
        second!!
        check("split_own_starts", first.started == wall && second.started == wall + 4 * 60_000L)
        val head = raw.first(second.id, 1).single()
        check("first_query", head.n == 3 && r.key.open(head.body) == "Book a table near the museum" &&
            raw.first(first.id, 5).map { it.n } == listOf(1, 2))
        val list = checkNotNull(a.list())
        report.putString("split_list", list.joinToString(" | ") { at(it.started) + " " + it.entries })
        check("list_newest_first", list.map { it.firstLine } ==
            listOf("Book a table near the museum", "Which museum opens early in Lisbon", "museum notes from before the split") &&
            list.map { it.started } == listOf(wall + 4 * 60_000L, wall, oldWall))
        val found = a.recall(listOf("museum"), "", "", null)
        val whens = ((EngineJson.read(checkNotNull(found.block))?.get("found") as List<*>).map { (it as Map<*, *>)["when"] as String })
        report.putString("split_recall_when", whens.joinToString(" | "))
        check("recall_own_dates", found.sessions == 3 && whens.any { it.startsWith(at(wall) + "-") } &&
            whens.any { it.startsWith(at(wall + 4 * 60_000L) + "-") } && whens.any { it.startsWith(at(oldWall) + "-") })
        // Beside the live conversation: both of its sessions are in the planner's block, so only the old one comes back.
        val beside = a.recall(listOf("museum"), "", "", t)
        check("recall_no_repeat_of_block", beside.sessions == 1 && "before the split" in checkNotNull(beside.block) &&
            "Lisbon" !in beside.block!! && "Book a table" !in beside.block!!)
        val rows = r.store.indexRows()
        check("delete_one_session", a.delete(first.id) && r.store.session(t.storeKey(0)) == null)
        check("delete_other_untouched", r.store.session(t.storeKey(1))?.entries == 2 && r.store.session(old.key)?.entries == 2)
        check("delete_index_rows", r.store.indexRows() == rows - 2 && raw.rawMatches(r.key.query(listOf("lisbon"))) == 0 &&
            raw.rawMatches(r.key.query(listOf("table"))) == 2)
        check("deleted_never_rewritten", a.save(t.snapshot(0)) == false && r.store.session(t.storeKey(0)) == null)
        check("integrity_after_split_delete", runCatching { raw.verify() }.isSuccess)
        val oldId = checkNotNull(r.store.session(old.key)).id
        val text = checkNotNull(a.read(oldId))
        check("old_single_key_readable", text.size == 2 && text[0].endsWith("You: museum notes from before the split") &&
            text[1].endsWith("You: second session before the split") && a.list()?.size == 2)
        r.store.close()
        root.deleteRecursively()
    }

    /**
     * The phone's real lock: the app's own lock signal and watcher on a store of the probe's own, with a lock
     * code set by the host. [cycle] sleeps, locks and unlocks the phone. Then the time to reopen after an unlock.
     */
    fun lock(sleep: () -> Unit, wakeAndUnlock: () -> Unit) {
        root.deleteRecursively()
        val dir = folder("lock")
        val phone = DeviceLock(context)
        val guard = context.getSystemService(android.app.KeyguardManager::class.java)
        check("lock_code_set", guard.isDeviceSecure && !phone.locked() && phone.keep())
        val keys = mutableListOf<MemoryKey>()
        val times = mutableListOf<Double>()
        val signals = mutableListOf<String>()
        val live = SessionTranscript()
        val archive = ConversationArchive({
            val began = SystemClock.elapsedRealtimeNanos()
            opened(dir).also { o ->
                if (o is ArchiveOpen.Ready) { keys += o.key; times += (SystemClock.elapsedRealtimeNanos() - began) / 1e6 }
            }
        }, { true }, null, { it() }, lock = phone, retractions = RetractionFile(dir), live = { live },
            log = { if ("failed" in it) report.putString("log_" + report.size(), it) })
        val worker = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
        val power = context.getSystemService(android.os.PowerManager::class.java)
        val watch = LockWatch({ worker.execute(it) },
            { ms, look -> worker.schedule(look, ms, java.util.concurrent.TimeUnit.MILLISECONDS) },
            { phone.locked() && power.isInteractive && archive.waits() }) { archive.lockChanged() }.start(context)
        // The same broadcasts with their names and what the phone said when each arrived.
        val began = SystemClock.elapsedRealtime()
        val names = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, intent: android.content.Intent) {
                synchronized(signals) { signals += "${SystemClock.elapsedRealtime() - began} ${intent.action!!.substringAfterLast('.')} locked=${phone.locked()}" }
            }
        }
        context.registerReceiver(names, android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF).apply {
            addAction(android.content.Intent.ACTION_SCREEN_ON)
            addAction(android.content.Intent.ACTION_USER_PRESENT)
        }, android.content.Context.RECEIVER_NOT_EXPORTED)
        fun await(what: String, ms: Long = 15_000, done: () -> Boolean) {
            val end = SystemClock.elapsedRealtime() + ms
            while (!done() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(20)
            check(what, done())
        }
        try {
            live.owner("Which museum should we visit")
            live.airhand("The Harbor Museum")
            live.request("call the bank", 4)
            check("lock_saved", archive.save(live.snapshot()) == true)
            live.airhand("said just before the lock")
            sleep()
            await("lock_key_wiped") { keys.all { it.wiped } }
            await("lock_device_locked") { phone.locked() }
            check("lock_list_refused", archive.list() == null && archive.unavailable == ConversationArchive.LOCKED)
            val direct = opened(dir)
            report.putString("lock_keystore_says", (direct as? ArchiveOpen.Unavailable)?.let { it.reason + " retry=" + it.retry } ?: "OPENED")
            (direct as? ArchiveOpen.Ready)?.let { it.store.close(); it.key.wipe() }
            check("lock_keystore_refuses", direct is ArchiveOpen.Unavailable && direct.retry)
            live.markPrivate(4)
            archive.retracted(live.snapshots())
            check("lock_retraction_noted", File(dir, "conversations.retracted").exists())
            live.owner("said while locked")
            archive.ended(live)
            wakeAndUnlock()
            await("lock_waiting_saved_unasked") { !phone.locked() && !archive.waits() }
            await("lock_reopened") { !phone.locked() && archive.list()?.size == 1 }
            val text = checkNotNull(archive.read(archive.list()!!.single().id)).joinToString("|")
            check("lock_words_kept", "Fine Arts" in text && "said while locked" in text && "bank" !in text)
            check("lock_not_recalled", archive.recall(listOf("bank"), "", "", null).entries == 0)
            repeat(10) {
                // Time for the unlock's own broadcast.
                SystemClock.sleep(1_500)
                sleep()
                await("lock_again_wiped") { keys.all { it.wiped } && phone.locked() }
                wakeAndUnlock()
                await("lock_again_open") { !phone.locked() && archive.list()?.size == 1 }
            }
            ready(dir).let { r ->
                check("lock_integrity", runCatching { (r.store as SqliteArchiveStore).verify() }.isSuccess)
                r.store.close()
            }
        } finally {
            context.unregisterReceiver(watch)
            context.unregisterReceiver(names)
            worker.shutdown()
            report.putString("lock_signals", synchronized(signals) { signals.toList() }.take(12).joinToString(" | "))
            report.putString("lock_reopen_ms", stats(times.drop(1)))
            root.deleteRecursively()
        }
    }

    /** The app's own wiring and its Conversations page across a real lock. Reads the page; writes no conversation. */
    fun lockPage(sleep: () -> Unit, wakeAndUnlock: () -> Unit) {
        val app = context.applicationContext as PhoneApp
        val field = ConversationArchive::class.java.getDeclaredField("held").apply { isAccessible = true }
        fun await(what: String, done: () -> Boolean) {
            val end = SystemClock.elapsedRealtime() + 15_000
            while (!done() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(50)
            check(what, done())
        }
        val page = host.startActivitySync(android.content.Intent(context, ConversationsActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) as ConversationsActivity
        fun words(): String {
            val out = StringBuilder()
            fun walk(v: android.view.View) {
                if (v is android.widget.TextView) out.append(v.text).append('\n')
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            host.runOnMainSync { walk(page.window.decorView) }
            return out.toString()
        }
        fun listed() = words().let { ("No conversations saved yet" in it || Regex("\\d+ conversations?\\n").containsMatchIn(it)) && "unavailable" !in it && "locked" !in it }
        try {
            await("page_shows") { listed() && field.get(app.conversations) != null }
            report.putString("page_conversations", app.conversations.list()?.size.toString())
            repeat(3) {
                sleep()
                await("page_key_dropped") { field.get(app.conversations) == null && DeviceLock(context).locked() }
                check("page_refused_locked", app.conversations.list() == null && field.get(app.conversations) == null)
                wakeAndUnlock()
                report.putString("page_after_unlock", "resumed=" + page.hasWindowFocus() + " locked=" + DeviceLock(context).locked())
                await("page_works_after_unlock") { listed() && field.get(app.conversations) != null }
            }
        } finally { host.runOnMainSync { page.finish() } }
    }

    /** [sessions] conversations of [perSession] entries, then lookups. Everything through the app's own save path. */
    fun bench(sessions: Int, perSession: Int) {
        root.deleteRecursively()
        val dir = folder("bench")
        val random = Random(181)
        val syllables = listOf("ba", "co", "di", "fu", "ga", "he", "ki", "lo", "mu", "na", "pe", "qui", "ro", "sa", "tu",
            "va", "we", "xo", "yi", "zu", "an", "em", "ir", "ol", "un")
        val vocabulary = List(6000) { i -> (0..(1 + i % 3)).joinToString("") { syllables[(i * 7 + it * 13 + i / 25) % syllables.size] } + "x" + i }
        fun word(): String {
            // Zipf-like: common words often, rare words seldom.
            val u = random.nextDouble()
            return vocabulary[((Math.pow(vocabulary.size.toDouble(), u) - 1).toInt()).coerceIn(0, vocabulary.size - 1)]
        }
        fun sentence() = List(6 + random.nextInt(14)) { word() }.joinToString(" ")
        val t0 = SystemClock.elapsedRealtimeNanos()
        val opened = ready(dir)
        val openMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
        opened.store.close()
        val a = archive(dir)
        val start = System.currentTimeMillis() - sessions * 8 * 3_600_000L
        val insert = mutableListOf<Double>()
        var entries = 0L
        for (s in 0 until sessions) {
            val at = start + s * 8 * 3_600_000L
            var clock = 0L
            val t = SessionTranscript(clock = { clock }, wall = { at })
            repeat(perSession) { i ->
                clock += 4_000
                if (i % 2 == 0) t.owner(sentence() + " q$s") else t.airhand(sentence())
            }
            entries += t.size()
            val began = SystemClock.elapsedRealtimeNanos()
            a.save(t.snapshot())
            insert += (SystemClock.elapsedRealtimeNanos() - began) / 1e6
        }
        report.putString("bench_sessions", sessions.toString())
        report.putString("bench_entries", entries.toString())
        report.putString("open_new_ms", "%.1f".format(openMs))
        val reopen = SystemClock.elapsedRealtimeNanos()
        val r = ready(dir)
        report.putString("open_existing_ms", "%.1f".format((SystemClock.elapsedRealtimeNanos() - reopen) / 1e6))
        report.putString("insert_session_ms", stats(insert))
        SQLiteDatabase.openDatabase(File(dir, "conversations.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            fun long(sql: String) = db.rawQuery(sql, null).use { it.moveToFirst(); it.getLong(0) }
            report.putString("bytes_sealed_text", long("select sum(length(body)) + coalesce(sum(length(full)), 0) from entries").toString())
            report.putString("bytes_index_segments", (long("select coalesce(sum(length(block)), 0) from entry_index_segments") +
                long("select coalesce(sum(length(root)), 0) from entry_index_segdir")).toString())
            report.putString("page_count", long("pragma page_count").toString())
        }
        val files = dir.listFiles().orEmpty()
        report.putString("disk_bytes", files.sumOf { it.length() }.toString())
        report.putString("disk_files", files.joinToString(",") { it.name + "=" + it.length() })
        fun day(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
        val cases = linkedMapOf<String, () -> Triple<List<String>, String, String>>(
            "one_common" to { Triple(listOf(vocabulary[random.nextInt(30)]), "", "") },
            "one_rare" to { Triple(listOf(vocabulary[2000 + random.nextInt(4000)]), "", "") },
            "several" to { Triple(List(5) { vocabulary[random.nextInt(3000)] }, "", "") },
            "dated_month" to {
                val from = start + random.nextInt(sessions - 100) * 8 * 3_600_000L
                Triple(List(3) { vocabulary[random.nextInt(3000)] }, day(from), day(from + 30 * 86_400_000L))
            })
        for ((name, make) in cases) {
            val total = mutableListOf<Double>()
            val search = mutableListOf<Double>()
            val size = mutableListOf<Double>()
            repeat(40) {
                val (words, from, to) = make()
                val b0 = SystemClock.elapsedRealtimeNanos()
                r.store.searchEntries(r.key.query(words), null, null, MemorySettings.recall.candidates)
                search += (SystemClock.elapsedRealtimeNanos() - b0) / 1e6
                val t1 = SystemClock.elapsedRealtimeNanos()
                val found = a.recall(words, from, to, null)
                total += (SystemClock.elapsedRealtimeNanos() - t1) / 1e6
                size += (found.block?.length ?: 0).toDouble()
            }
            report.putString("recall_${name}_ms", stats(total))
            report.putString("search_${name}_ms", stats(search))
            report.putString("recall_${name}_chars", stats(size))
        }
        val raw = r.store as SqliteArchiveStore
        val v0 = SystemClock.elapsedRealtimeNanos()
        raw.verify()
        report.putString("integrity_check_ms", "%.0f".format((SystemClock.elapsedRealtimeNanos() - v0) / 1e6))
        val d0 = SystemClock.elapsedRealtimeNanos()
        a.delete(r.store.sessions().first().id)
        report.putString("delete_session_ms", "%.1f".format((SystemClock.elapsedRealtimeNanos() - d0) / 1e6))
        r.store.close()
        root.deleteRecursively()
    }

    /** Two synthetic conversations saved through the app's own archive, to look at the Conversations page. */
    fun seed() {
        val archive = (context.applicationContext as PhoneApp).conversations
        val day = 86_400_000L
        for ((ago, lines) in listOf(6 * day to listOf("Which museum should we visit in Porto?", "The Casa Verde Museum is a good choice."),
                1 * day to listOf("Add oat milk to the shopping list.", "Added oat milk."))) {
            val at = System.currentTimeMillis() - ago
            val t = SessionTranscript(wall = { at })
            lines.forEachIndexed { i, s -> if (i % 2 == 0) t.owner(s) else t.airhand(s) }
            check(archive.save(t.snapshot()) == true)
        }
        report.putString("seeded", archive.list()?.size.toString())
    }

    private fun stats(values: List<Double>): String {
        val s = values.sorted()
        fun at(p: Double) = s[((s.size - 1) * p).toInt()]
        return "median=%.1f p95=%.1f max=%.1f n=%d".format(at(0.5), at(0.95), s.last(), s.size)
    }

    private fun SQLiteDatabase.stringFor(sql: String) = rawQuery(sql, null).use { it.moveToFirst(); it.getString(0) }
}
