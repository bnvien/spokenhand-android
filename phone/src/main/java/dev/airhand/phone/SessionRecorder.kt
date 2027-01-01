package dev.airhand.phone

import dev.airhand.phone.SessionRecorder.Companion.masked
import java.io.File
import java.security.KeyStore
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Seals one recording. The phone uses an Android Keystore key; tests use a reversible stand-in. */
internal interface RecordSeal {
    fun seal(plain: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
}

/** AES-GCM with a non-exportable Android Keystore key, the 12-byte IV first. */
internal class KeystoreRecordSeal(private val alias: String = ALIAS) : RecordSeal {
    companion object { const val ALIAS = "airhand.recordings.v1" }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(android.security.keystore.KeyGenParameterSpec.Builder(alias,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return generator.generateKey()
    }

    override fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return cipher.iv + cipher.doFinal(plain)
    }

    override fun open(sealed: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, 12))
        return cipher.doFinal(sealed, 12, sealed.size - 12)
    }
}

/** Where an export goes: Download/Airhand/ through MediaStore on the phone, a folder in tests. */
internal interface ExportShelf {
    /** Recheck just before publication, including after slow I/O. */
    fun write(name: String, bytes: ByteArray, permitted: () -> Boolean): String?
    /** This app's earlier exports. */
    fun mine(): List<Shelved>
    fun delete(item: Shelved)
}

internal data class Shelved(val id: Long, val name: String, val addedMillis: Long)

/** As much of what was said or done as one request may hold. */
private const val WORDS = ChatScreen.MOST

/**
 * One planner run, or a conversation-wide voice timeline. Screen rows are the full sanitized view.
 * A fitted reference list, when present, identifies the last planner encoding separately.
 */
internal class Recording internal constructor(val id: String, private val startedAt: Long, engines: Map<String, String>,
                                             version: String, private val diagnostic: (String) -> Unit = {},
                                             private val elapsed: () -> Long) {
    private val began = elapsed()
    private fun now() = maxOf(0L, elapsed() - began)
    // Captions and replies can cross turns, even after the planner detects personal evidence. The conversation-wide
    // timeline keeps timings, event kinds and measured usage, and its words only while the owner's readable copy is
    // on (a voice session whose every heard and said text was empty could not be debugged). Even then a
    // private request's words are left out ([privateTurn]) and saved people's names are masked ([names]).
    private var voiceTimeline = false
    /** Saved people's names, read once when the voice timeline starts; masked in its words. */
    var names: List<String> = emptyList()
    private var privateSpan = false
    private var awaitOwner = false

    private fun voiceWords(text: String): String {
        if (!canCopy() || privateSpan) return ""
        var shown = text
        for (name in names) if (name.isNotBlank()) shown = shown.replace(name, SessionRecorder.SAVED_PERSON, ignoreCase = true)
        return masked(shown).take(WORDS)
    }

    /**
     * The planner used a saved person: from the owner's words before the current phone task, through its outcome and
     * until the owner speaks again, the voice timeline keeps no words. Earlier words of that span are blanked now.
     */
    @Synchronized fun privateTurn() {
        if (!voiceTimeline || finished) return
        val task = events.indexOfLast { it["kind"] == "phone_task" }
        val since = events.take(maxOf(task, 0)).lastOrNull { it["kind"] == "said" || it["kind"] == "phone_task_outcome" }
            ?.let { it["t_ms"] as Long } ?: -1L
        for (i in heard.indices) if ((heard[i]["t_ms"] as Long) > since) heard[i] = heard[i] + ("text" to "")
        if (task >= 0) for (i in task until events.size)
            if (events[i]["kind"] != "voice_usage") events[i] = events[i] + ("text" to "")
        privateSpan = true
        awaitOwner = false
    }
    var canCopy: () -> Boolean = { false }
        private set
    /** The lines about times, kept beside this record. Null for a run inside a call: they are in the call's. */
    var times: Times? = null

    fun configure(voice: Boolean, allowed: () -> Boolean) {
        voiceTimeline = voice
        canCopy = allowed
    }

    private val heard = mutableListOf<Map<String, Any?>>()
    private val steps = mutableListOf<MutableMap<String, Any?>>()
    /** Retain only the bytes and their revocable check, never a copy of the screen text or the crop. */
    private class Shot(val step: Int, val bytes: ByteArray, val ticket: PictureGuard.Ticket)
    private val shots = mutableListOf<Shot>()
    @Volatile private var approved: ((PictureGuard.Ticket) -> Boolean)? = null

    /** Final release to the mirror queue happens on the worker while the request can still read windows.
     * The background writer may reject a changed screen, but must never start a new read while idle. */
    fun prepareMirror(unchanged: () -> Boolean) {
        if (!canCopy()) return
        val tickets = synchronized(this) { shots.map { it.ticket }.distinct() }
        val checked = tickets.filter { it.check() }
        approved = { ticket -> ticket in checked && unchanged() }
    }

    fun writeShots(write: (Int, ByteArray, () -> Boolean) -> Unit) {
        for (shot in synchronized(this) { shots.toList() }) {
            fun permitted() = canCopy() && Pictures.allowed && shot.ticket.blocked == null &&
                approved?.invoke(shot.ticket) == true
            if (permitted()) write(shot.step, shot.bytes, ::permitted)
        }
    }
    private val events = mutableListOf<Map<String, Any?>>()
    private val head = mapOf("id" to id, "started_at" to startedAt, "app_version" to version, "engines" to engines)
    private var outcome: Map<String, Any?>? = null
    @Volatile var finished = false
        private set

    @Synchronized fun heard(text: String, final: Boolean) {
        if (finished || text.isBlank()) return
        val last = heard.lastOrNull()
        // Partial words replace the partial before them; a final one closes the utterance.
        if (last != null && last["final"] == false) heard.removeAt(heard.size - 1)
        // The owner's first words after a private request's outcome end its span.
        if (voiceTimeline && awaitOwner && final) { privateSpan = false; awaitOwner = false }
        heard += mapOf("t_ms" to now(), "text" to if (voiceTimeline) voiceWords(text) else masked(text).take(WORDS), "final" to final)
    }

    /** One planned step, before the executor checks it. [decideMs] is how long planning took. */
    fun step(decision: Decision, view: ScreenView, decideMs: Long,
             visible: List<ScreenItem> = view.items.takeIf { it.size <= 10 }.orEmpty()) {
        if (finished || voiceTimeline) return
        // A window read may block. Keep the lock available to Stop and other recorder events.
        // Exclude the planner overview as well as the fresh research capture.
        val researchPicture = (decision.act as? Act.AskDeepResearcher)?.picture
        val picture = if (canCopy() && researchPicture == null && synchronized(this) { shots.size < 30 }) view.picture else null
        recordStep(decision, view, decideMs, visible, picture)
    }

    @Synchronized private fun recordStep(decision: Decision, view: ScreenView, decideMs: Long,
                                         visible: List<ScreenItem>, picture: ByteArray?) {
        if (finished) return
        val act = decision.act
        val shared = view.copy(items = visible)
        val ticket = view.frame?.ticket
        if (ticket != null && picture != null && picture.isNotEmpty() && shots.size < 30 && view.samePicture(picture))
            shots += Shot(steps.size + 1, picture, ticket)
        val target = SessionRecorder.target(act, shared)
        steps += mutableMapOf("operation" to act.javaClass.simpleName, "target" to target,
            "note" to if ("[hidden]" in target) "[hidden]" else masked(decision.note).take(160), "effect" to decision.effect.name, "decide_ms" to decideMs,
            "planner_fitted_refs" to null,
            "start_ms" to now(), "app" to masked(view.appName), "screen" to SessionRecorder.screen(shared))
        runCatching { diagnostic("step ${steps.size} ${act.javaClass.simpleName} effect=${decision.effect.name} decide=${decideMs}ms") }
    }

    /** The executor's answer to the previous step, as the planner's history reports it. */
    @Synchronized fun result(text: String, terminal: Boolean = false) {
        if (finished) return
        val last = steps.lastOrNull() ?: return
        if (last.containsKey("result")) return
        last["result"] = masked(text).take(300)
        val end = now()
        last["end_ms"] = end
        runCatching { diagnostic("result ${steps.size} terminal=$terminal at_ms=$end") }
    }

    @Synchronized fun event(kind: String, text: String = "") {
        if (finished) return
        if (voiceTimeline && privateSpan && kind == "phone_task_outcome") awaitOwner = true
        events += mapOf("t_ms" to now(), "kind" to kind, "text" to if (voiceTimeline) voiceWords(text) else masked(text).take(WORDS))
    }

    @Synchronized fun usage(inputSeconds: Double, outputSeconds: Double, inputTokens: Long, outputTokens: Long) {
        if (finished) return
        events += mapOf("t_ms" to now(), "kind" to "voice_usage",
            "text" to "audio_in_s=$inputSeconds audio_out_s=$outputSeconds input_tokens=$inputTokens output_tokens=$outputTokens")
    }

    /** The planner's conversation began anew: counts only. */
    @Synchronized fun tidied(counts: Tidied) {
        events += mapOf("t_ms" to now(), "kind" to "planner_tidied", "text" to counts.toString())
    }

    /** What a planner answer took: numbers only, so a private request keeps them like its times. */
    @Synchronized fun answered(numbers: AnswerNumbers) {
        if (finished) return
        events += mapOf("t_ms" to now(), "kind" to "planner_answer", "text" to numbers.toString())
    }

    /** New words made the app drop a question to the planner that was already on its way, after [ms]. */
    @Synchronized fun questionDropped(ms: Long) {
        if (finished) return
        events += mapOf("t_ms" to now(), "kind" to "question_dropped", "text" to "lost_ms=$ms")
    }

    /** Stop observers before the first private step. Nothing from this run will be stored or mirrored. */
    @Synchronized fun discard() {
        finished = true
        shots.clear()
        heard.clear()
        steps.clear()
        events.clear()
    }

    @Synchronized fun finish(state: String, summary: String) {
        if (finished) return
        result(summary, terminal = true)
        outcome = mapOf("t_ms" to now(), "state" to state, "summary" to masked(summary).take(600))
        finished = true
    }

    @Synchronized fun json(): Map<String, Any?> = head + mapOf("heard" to heard.toList(),
        "steps" to steps.map { it.toMap() }, "events" to events.toList(), "outcome" to outcome,
        "flagged" to false, "note" to null)
}

/**
 * Keeps the last [KEEP] recordings in [dir] (outside backup), each sealed, and the whole folder under [LIMIT] bytes.
 * Writing, flagging and export run on one background thread: a run never waits for them. Nothing here logs.
 * The lines about times stand beside a record in a file of their own, packed and sealed, all of them under [LIMIT] once more.
 */
internal class SessionRecorder(private val dir: File, private val seal: RecordSeal, val enabled: () -> Boolean,
                               private val version: String, private val clock: () -> Long = System::currentTimeMillis,
                               private val elapsed: () -> Long = { System.nanoTime() / 1_000_000 },
                               private val background: (() -> Unit) -> Unit = worker(),
                               private val keep: Int = KEEP, private val limit: Long = LIMIT,
                               private val diagnostic: (String) -> Unit = { TimingLog.i("AirhandRun", it) }) {
    companion object {
        const val KEEP = 50
        const val LIMIT = 8L * 1024 * 1024
        const val ONE = 2 * 1024 * 1024
        const val EXPORT_DAY_MS = 24L * 60 * 60 * 1000
        const val EXPORT_PREFIX = "airhand-recordings-"
        /** Exports made before Dec 18, 2026, still cleaned up after a day. */
        const val OLD_EXPORT_PREFIX = "airhand-flagged-"
        // A distinct prefix keeps pre-upgrade evidence out of the new rotation.
        const val MIRROR_PREFIX = "airhand-run-diagnostic-"
        // Whole names, as this app writes them; Android adds " (1)" to a second file of the same name. DATE_ADDED has whole
        // seconds, so a copy counts from the second it was made in.
        private const val RUN_ID = """\d{13}-[0-9a-f]{8}(-map)?"""
        /** Ends the name of a record of a run that maps an app. They are counted by themselves, so that none pushes out a call or a request. */
        const val MAP = "-map"
        const val KEEP_MAPS = 10
        // The step pictures end in .jpg.bin, so Android and its gallery do not take them for photos. Before 4.1.1 they ended in .jpg.
        const val PICTURE = ".jpg.bin"
        /** Beside the record, and beside its readable copy. */
        const val TIMES = ".timing"
        const val TIMES_TEXT = ".timing.txt"
        /** How long an app that is about to crash waits for the lines of the open call to be written. */
        const val CRASH_MS = 1_500L
        private const val ENDING = """(( \(\d+\))?\.json|\.timing( \(\d+\))?\.txt|-step\d+( \(\d+\))?\.jpg|-step\d+\.jpg( \(\d+\))?\.bin)"""
        private val COPY = Regex(MIRROR_PREFIX + RUN_ID + ENDING)
        /** Copies made before version 1.5.6, when there was no period to choose. Only the owner's own delete takes them. */
        private val OLD_COPY = Regex("airhand-run-$RUN_ID$ENDING")
        /** A step picture the gallery shows, from any version before 4.1.1. */
        private val SHOWN_PICTURE = Regex("""airhand-run-(diagnostic-)?$RUN_ID-step\d+( \(\d+\))?\.jpg""")
        private val EXPORT = Regex("($EXPORT_PREFIX|$OLD_EXPORT_PREFIX)[0-9-]+(( \\(\\d+\\))?\\.json|\\.timing( \\(\\d+\\))?\\.txt)")

        /** Stands in for a saved person's name in a voice timeline's words. */
        const val SAVED_PERSON = "[saved person]"

        private fun worker(): (() -> Unit) -> Unit {
            val pool = Executors.newSingleThreadExecutor { Thread(it, "airhand-recorder").apply { isDaemon = true } }
            return { job -> pool.execute { runCatching(job) } }
        }

        // Recording text can include ordinary digits. This is not a log sanitizer.
        fun masked(text: String) = text

        /** The visible text in the sanitized view, one line per item: secret fields and their values never. */
        fun screen(view: ScreenView): List<String> = view.items.filterNot { it.secret }.map { item ->
            listOf(item.ref.toString(), item.role, masked(item.text.take(200)), masked(item.hint.take(80)))
                .filter(String::isNotEmpty).joinToString(" | ")
        }

        fun target(act: Act, view: ScreenView): String {
            // Never retain text typed into an unknown or secret field.
            fun typed(ref: Int, text: String) = view.items.firstOrNull { it.ref == ref }.let { field ->
                if (field == null || field.secret)
                    "[hidden]" else masked(text.take(200))
            }
            fun label(ref: Int?) = view.items.firstOrNull { it.ref == ref }?.takeUnless { it.secret }
                ?.let { "#" + it.ref + " " + masked(it.text.ifBlank { it.hint }.take(80)) } ?: ref?.let { "#$it" }.orEmpty()
            return when (act) {
                is Act.Tap -> label(act.ref) + act.level?.let { " = " + masked(it.take(40)) }.orEmpty()
                is Act.LongPress -> label(act.ref)
                is Act.Point -> label(act.ref)
                is Act.Draw -> masked(act.text.take(1_200))
                is Act.Type -> label(act.ref) + " ← " + typed(act.ref, act.text)
                is Act.Scroll -> label(act.ref) + " " + act.direction
                is Act.DragDrop -> act.describe(label(act.from), label(act.to))
                is Act.Zoom -> act.direction.name
                is Act.ScrollBy -> "${act.direction} ${act.percent}%"
                is Act.Place -> label(act.ref) + " " + act.alignment
                is Act.ReadText -> label(act.ref) + " " + act.reach + " " + act.part
                is Act.Copy -> (if (act.ref == null) act.file.ifEmpty { "page" } else label(act.ref)) + " ⧉ " + (if (act.from.isEmpty()) "beginning" else "words") + "–" + if (act.to.isEmpty()) "end" else "words"
                is Act.CopyReading -> "⧉ " + act.text.length
                is Act.Paste -> label(act.ref) + " " + act.where
                is Act.OpenApp -> masked(act.name)
                is Act.Later -> act.step.op
                is Act.TapAt -> "" + act.x + "," + act.y
                is Act.Swipe -> with(Swiping) { act.describe() }
                // Direct operations: the whole request as the planner wrote it, in this private copy only.
                is Act.Request -> masked((listOf(act.action, act.uri, "app=" + act.app, "mime=" + act.mime, "screen=" + act.screen) +
                    act.extras.map { it.key + ":" + it.type + "=" + it.value.take(200) }).joinToString(" | ")).take(1200)
                is Act.Control -> act.control.wire + " " + act.value
                is Act.Own -> act.move.name.lowercase() + " " + act.value
                is Act.FindContact -> masked(act.name).take(200)
                is Act.ReadNotices -> masked("app=" + act.app + " | who=" + act.who + " | minutes=" + act.minutes).take(300)
                is Act.ReplyNotice -> masked("id=" + act.id + " | who=" + act.who + " | app=" + act.app + " | " + act.text.take(400)).take(600)
                is Act.MarkNoticeRead -> "id=" + act.id
                is Act.DismissNotice -> "id=" + act.id
                is Act.Ask -> masked(act.question).take(200)
                is Act.Finish -> masked(act.summary).take(200)
                is Act.GiveUp -> masked(act.reason).take(200)
                else -> ""
            }
        }
    }

    private var pendingWords: String? = null
    // Never hold the input monitor during Keystore, filesystem or MediaStore work.
    private val disk = Any()
    @Volatile private var epoch = 0L
    @Volatile var current: Recording? = null
        private set
    /** The last finished recording: the one a thumbs-down flags. */
    @Volatile var last: String? = null
        private set

    /** Words heard before a run begins belong to the next recording. */
    @Synchronized fun heard(text: String, final: Boolean) = safe {
        val open = current
        if (open != null && !open.finished) open.heard(text, final)
        else {
            last = null
            pendingWords = if (enabled() && text.isNotBlank()) masked(text).take(WORDS) else null
        }
    }

    /** A model-voice warning's wanted words, heard words and transcript, in the current run's record only: sealed on
     *  the phone, readable only in the owner's opt-in diagnostic copy, never in logcat. */
    fun warning(text: String) = safe { current?.event("warning_check", text) }

    /** What the pill shows: words heard, answers and questions, results, warnings and progress. */
    fun observe(event: LiveEvent) = safe {
        when (event) {
            is LiveEvent.Heard -> heard(event.text, event.final)
            is LiveEvent.Said -> if (!event.model && event.final && event.text.isNotBlank())
                current?.event(if (event.question) "question" else "said", event.text)
            is LiveEvent.Result -> synchronized(this) {
                pendingWords = null
                if (current == null && event.recordingId != last) last = null
                current?.event(if (event.verified) "result" else "result_unverified", event.text)
            }
            is LiveEvent.Warning -> if (event.text.isNotBlank()) current?.event("warning", event.text)
            is LiveEvent.Working -> if (event.note.isNotBlank()) current?.event("progress", event.note)
            is LiveEvent.Paused -> current?.event("paused", event.why)
            else -> Unit
        }
    }

    // The conversation spans zero or more separately flaggable planner runs. The voice model's
    // spoken outcome arrives after the planner's recording has already closed.
    private var voice: Recording? = null

    /** Saved people's names, masked in a voice timeline's words. Read once per voice session. */
    @Volatile var savedNames: () -> List<String> = { emptyList() }

    @Synchronized fun beginVoice(model: String, planner: String): Recording? = safeOr(null) {
        if (!enabled()) return@safeOr null
        capture(mapOf("speech" to model, "brain" to planner), voice = true).also {
            voice = it
            it.names = runCatching { savedNames() }.getOrDefault(emptyList())
        }
    }

    // A run that maps an app. No request and no call runs beside it, and a thumbs-down does not mean it.
    private var mapping: Recording? = null

    /** [model]: the planner that is asked. Null while logs are off. */
    @Synchronized fun beginMap(model: String): Recording? = safeOr(null) {
        if (!enabled()) null else capture(mapOf("brain" to model), ending = MAP).also { mapping = it }
    }

    private fun capture(engines: Map<String, String>, voice: Boolean = false, ending: String = ""): Recording {
        val allowed = allowed()
        val start = clock()
        return Recording(newId(start) + ending, start, engines, version, diagnostic, elapsed).apply {
            configure(voice, allowed)
            if (voice || this@SessionRecorder.voice == null) times = time(id, start, allowed)
        }
    }

    private fun allowed(): () -> Boolean {
        val grant = copies.active()
        val generation = epoch
        return { grant != null && generation == epoch && enabled() && copies.active() === grant }
    }

    private fun newId(start: Long) = String.format("%013d", start) + "-" + java.util.UUID.randomUUID().toString().take(8)

    // ---- The lines about times

    @Volatile private var timed = emptyList<Times>()

    private fun time(id: String, start: Long, allowed: () -> Boolean) = Times(id, start, elapsed, allowed).also {
        timed = timed + it
        TimingLog.open(it)
    }

    private fun shut(times: Times) {
        TimingLog.shut(times)
        timed = timed - times
    }

    /** A chat answer has no record, so its lines stand alone. Null while logs are off, and in a call, whose lines have them too. */
    @Synchronized fun beginTimes(): Times? = safeOr(null) {
        if (!enabled() || voice != null) null else clock().let { time(newId(it), it, allowed()) }
    }

    @Synchronized fun closeTimes(times: Times?) = safe {
        if (times == null || times !in timed) return@safe
        shut(times)
        val generation = epoch
        background { keepTimes(times, generation) }
    }

    /** The app is about to crash: what the open call has so far is written now, off the thread that failed and for a moment only.
     *  Takes no lock that thread may hold. */
    fun crashed() {
        val open = timed
        if (open.isEmpty()) return
        val generation = epoch
        Thread { for (times in open) runCatching { keepTimes(times, generation, "crash") } }.apply { isDaemon = true; start() }.join(CRASH_MS)
    }

    private fun keepTimes(times: Times, generation: Long, end: String = "closed") {
        val text = times.text(version, end) ?: return
        runCatching { synchronized(disk) { if (generation == epoch && enabled()) writeTimes(times.id, text) } }
        mirror?.takeIf { times.canCopy() }?.write(MIRROR_PREFIX + times.id + TIMES_TEXT, text.toByteArray(), times.canCopy)
    }

    private fun writeTimes(id: String, text: String) {
        dir.mkdirs()
        val next = File(dir, "$id.new")
        try {
            next.writeBytes(seal.seal(Times.pack(text)))
            check(next.renameTo(File(dir, id + TIMES)))
        } finally {
            if (next.exists()) next.delete()
        }
        rotateTimes()
    }

    private fun timeIds() = dir.listFiles { f -> f.name.endsWith(TIMES) }.orEmpty().map { it.name.removeSuffix(TIMES) }.sorted()

    /** They go with the oldest record: none stays that is older than every record kept. */
    private fun rotateTimes() {
        val (maps, runs) = timeIds().partition { it.endsWith(MAP) }
        val all = ids()
        maps.filter { it !in all }.forEach { File(dir, it + TIMES).delete() }
        val oldest = all.firstOrNull { !it.endsWith(MAP) }.orEmpty()
        val files = runs.map { File(dir, it + TIMES) }
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (f.name.removeSuffix(TIMES) >= oldest && total <= limit) break
            val size = f.length()
            if (f.delete()) total -= size
        }
    }

    fun readTimes(id: String): String? = synchronized(disk) { runCatching {
        Times.unpack(seal.open(File(dir, id + TIMES).readBytes()))
    }.getOrNull() }

    /** A new run. Null while recording is off. */
    @Synchronized fun begin(engines: Map<String, String>, request: String? = null, privateRequest: Boolean = false): Recording? = safeOr(null) {
        current?.let { if (!it.finished) close(it, "REPLACED", "") }
        last = null
        val words = request ?: pendingWords
        pendingWords = null
        if (privateRequest) voice?.privateTurn()
        if (privateRequest || !enabled()) return@safeOr null
        capture(engines).also { rec ->
            if (!words.isNullOrBlank()) rec.heard(words, true)
            current = rec
        }
    }

    @Synchronized fun discard(rec: Recording) {
        if (current !== rec) return
        rec.times?.let(::shut)
        rec.discard()
        current = null
        // The voice timeline around this request keeps no words either.
        voice?.privateTurn()
    }

    /** A private run goes on after the owner's reply to its question: the reply and its outcome keep no words either. */
    @Synchronized fun privateReply() { voice?.privateTurn() }

    /** Ends [rec] and stores it in the background. */
    @Synchronized fun close(rec: Recording, state: String, summary: String) = safe {
        if (rec.finished || current !== rec && voice !== rec && mapping !== rec) return@safe
        rec.finish(state, if (voice === rec) "" else summary)
        if (voice === rec) {
            voice = null
            pendingWords = null
        } else if (mapping === rec) mapping = null
        else {
            current = null
            last = rec.id
        }
        val body = rec.json()
        val generation = epoch
        runCatching {
            val status = when (state) {
                "ENDED", "REPLACED" -> state
                else -> AgentState.entries.find { it.name == state }?.name ?: "UNKNOWN"
            }
            diagnostic("end ${rec.id} state=$status")
        }
        val times = rec.times?.also(::shut)
        background {
            synchronized(disk) { if (generation == epoch) store(rec.id, body) }
            times?.let { runCatching { keepTimes(it, generation) } }
            mirror?.takeIf { rec.canCopy() }?.let { shelf -> runCatching { mirrorTo(shelf, rec, body) } }
        }
    }

    // Created on first use, not at construction: a recorder must not call
    // the clock (or persist a choice) just by existing, and PhoneApp
    // replaces this with the persisted instance before any capture.
    @Volatile private var copiesInstance: DiagnosticCopies? = null
    var copies: DiagnosticCopies
        get() = copiesInstance ?: DiagnosticCopies(clock).also { copiesInstance = it }
        set(value) { copiesInstance = value }
    @Volatile var mirror: ExportShelf? = null

    private fun mirrorTo(shelf: ExportShelf, rec: Recording, body: Map<String, Any?>) {
        val doc = mapOf("format" to "airhand-run/1", "app_version" to version, "written_at" to clock()) + body
        val base = MIRROR_PREFIX + rec.id
        shelf.write("$base.json", EngineJson.write(doc).toByteArray(), rec.canCopy) ?: return
        rec.writeShots { n, jpg, permitted ->
            runCatching { shelf.write("$base-step$n$PICTURE", jpg, permitted) }
        }
        if (!rec.canCopy()) return
        // The lines about times do not count, and go with the record they stand beside.
        val (lines, copies) = shelf.mine().filter { it.name.startsWith(MIRROR_PREFIX) }.partition { it.name.endsWith(".txt") }
        val (maps, runs) = copies.sortedByDescending { it.addedMillis }.partition { (MAP + ".json") in it.name }
        for (old in runs.drop(keep * 12) + maps.drop(KEEP_MAPS)) if (rec.canCopy()) {
            runCatching { shelf.delete(old) }
            if (old.name.endsWith(".json")) lines.find { it.name == old.name.removeSuffix(".json") + TIMES_TEXT }?.let { runCatching { shelf.delete(it) } }
        }
    }

    private fun file(id: String) = File(dir, "$id.rec")

    private fun store(id: String, body: Map<String, Any?>) {
        if (!enabled()) return
        dir.mkdirs()
        write(id, body)
    }

    /** Fit the actual sealed bytes, including the IV, authentication tag and
     * later edits such as flag notes. Drop detail before losing the outcome. */
    private fun write(id: String, body: Map<String, Any?>) {
        val next = File(dir, "$id.new")
        var value = body
        fun pack(): ByteArray? {
            val plain = EngineJson.write(value).toByteArray()
            if (plain.size > ONE) return null
            return seal.seal(plain).takeIf { it.size <= ONE }
        }
        val packed = pack() ?: run {
            val steps = (body["steps"] as List<*>).map { step ->
                (step as Map<*, *>).filterKeys { it != "screen" }
            }
            value = value + mapOf("steps" to steps, "cut" to true)
            pack()
        } ?: run {
            value = value + mapOf("steps" to emptyList<Any>(), "events" to emptyList<Any>(),
                "heard" to (body["heard"] as List<*>).takeLast(1))
            pack()
        } ?: return
        try {
            next.writeBytes(packed)
            check(next.renameTo(file(id)))
        } finally {
            if (next.exists()) next.delete()
        }
        rotate()
    }

    fun ids(): List<String> = synchronized(disk) { (dir.listFiles { f -> f.name.endsWith(".rec") }?.map { it.name.removeSuffix(".rec") }
        ?: emptyList()).sorted() }

    private fun rotate() {
        val (maps, runs) = ids().partition { it.endsWith(MAP) }
        maps.dropLast(KEEP_MAPS).forEach { file(it).delete() }
        val files = runs.map(::file)
        var total = files.sumOf { it.length() }
        var count = files.size
        for (f in files) {
            if (count <= keep && total <= limit) break
            val size = f.length()
            if (f.delete()) {
                total -= size
                count--
            }
        }
        rotateTimes()
    }

    @Suppress("UNCHECKED_CAST")
    fun read(id: String): Map<String, Any?>? = synchronized(disk) { runCatching {
        EngineJson.read(String(seal.open(file(id).readBytes())))
    }.getOrNull() }

    /** Queue behind the original write. A note editor closes only after the saved value is readable. */
    fun flag(id: String? = last, note: String? = null, done: ((Boolean) -> Unit)? = null) {
        if (id == null) return
        val generation = epoch
        background {
            val saved = runCatching {
                synchronized(disk) {
                    if (generation != epoch) return@synchronized false
                    val body = read(id) ?: return@synchronized false
                    val edit = if (note.isNullOrBlank()) emptyMap() else mapOf("note" to masked(note).take(600))
                    write(id, body + ("flagged" to true) + edit)
                    done == null || read(id)?.let { it["flagged"] == true && it["note"] == edit["note"] } == true
                }
            }.getOrDefault(false)
            done?.invoke(saved)
        }
    }

    @Synchronized fun stopCapture() {
        copies.disable()
        invalidate()
    }

    private fun invalidate() {
        timed.forEach(::shut)
        current?.discard()
        voice?.discard()
        mapping?.discard()
        pendingWords = null
        last = null
        current = null
        voice = null
        mapping = null
        epoch++
    }

    /** Invalidate the active run and any queued writes before acknowledging deletion. [readable] is the shelf whose copies
     *  and exports go too, when the owner asked for that. */
    @Synchronized fun deleteAll(readable: ExportShelf? = null, failed: () -> Unit = {}, done: () -> Unit = {}) = safe {
        invalidate()
        background {
            val empty = runCatching {
                synchronized(disk) {
                    dir.listFiles()?.forEach { file -> runCatching { file.delete() } }
                    !dir.exists() || dir.listFiles()?.isEmpty() == true
                }
            }.getOrDefault(false)
            val gone = readable == null || runCatching {
                readable.mine().filter { item -> listOf(COPY, OLD_COPY, EXPORT).any { it.matches(item.name) } }
                    .map { runCatching { readable.delete(it) }.isSuccess }.all { it }
            }.getOrDefault(false)
            if (empty && gone) done() else failed()
        }
    }

    /** Exports go after a day, copies when the period the owner chose for them is over.
     *  A revoked permission for one file must not protect other expired files. */
    fun sweep(shelf: ExportShelf) = safe {
        val cutoff = clock() - EXPORT_DAY_MS
        for (item in shelf.mine()) if ((item.name.startsWith(EXPORT_PREFIX) || item.name.startsWith(OLD_EXPORT_PREFIX)) && item.addedMillis <= cutoff ||
            COPY.matches(item.name) && copies.expired(item.addedMillis + 999))
            runCatching { shelf.delete(item) }
    }

    /** Once after the update to 4.1.1: the step pictures that still count as photos go, and nothing else. False: some are left, try again
     *  at the next start. */
    fun clearShownPictures(shelf: ExportShelf): Boolean = runCatching {
        shelf.mine().filter { SHOWN_PICTURE.matches(it.name) }.map { runCatching { shelf.delete(it) }.isSuccess }.all { it }
    }.getOrDefault(false)

    /** Bind both the choice and deletion generation to the tap, before scheduling the work. */
    fun prepareExport(shelf: ExportShelf): (() -> String?)? {
        val grant = copies.active() ?: return null
        val generation = epoch
        return { export(shelf, grant, generation) }
    }

    /** One JSON file with every kept recording. Call off the main thread. */
    fun export(shelf: ExportShelf, grant: DiagnosticCopies.Window? = copies.active(),
               generation: Long = epoch): String? = synchronized(disk) {
        fun permitted() = grant != null && generation == epoch && enabled() && copies.active() === grant
        if (!permitted()) return null
        sweep(shelf)
        val records = ids().mapNotNull(::read)
        if (records.isEmpty()) return null
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date(clock()))
        val body = mapOf("format" to "airhand-sessions/1", "exported_at" to clock(), "app_version" to version,
            "sessions" to records)
        val saved = shelf.write(EXPORT_PREFIX + stamp + ".json", EngineJson.write(body).toByteArray(), ::permitted) ?: return null
        runCatching { newestTimes()?.let { shelf.write(EXPORT_PREFIX + stamp + TIMES_TEXT, it.toByteArray(), ::permitted) } }
        return saved
    }

    /** The lines of the latest calls, the newest first, as many as fit in [LIMIT] characters. */
    private fun newestTimes(): String? {
        val all = StringBuilder()
        for (id in timeIds().reversed()) {
            val text = readTimes(id) ?: continue
            if (all.length + text.length > LIMIT) break
            all.append(text)
        }
        return all.toString().ifEmpty { null }
    }

    private inline fun safe(block: () -> Unit) { try { block() } catch (_: Throwable) { } }
    private inline fun <T> safeOr(fallback: T, block: () -> T): T = try { block() } catch (_: Throwable) { fallback }
}

/** Passes every call through unchanged; records what was planned and what the last step did. */
internal class RecordingBrain(private val inner: Brain, private val rec: Recording,
                              private val elapsed: () -> Long = { System.nanoTime() / 1_000_000 }) : Brain by inner {
    override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                      permit: AccessWindow, run: String): Decision =
        next(goal, view, history, apps, permit, run, BrainProgress.Silent)

    override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                      permit: AccessWindow, run: String, progress: BrainProgress): Decision {
        // A notifications read is other people's words: the recording keeps only that it happened.
        history.lastOrNull()?.let { turn -> runCatching {
            rec.result(if (turn.decision.act is Act.ReadNotices) "Read notifications." else turn.result)
        } }
        val start = elapsed()
        val decision = inner.next(goal, view, history, apps, permit, run, object : BrainProgress by progress {
            override fun answered(numbers: AnswerNumbers) { runCatching { rec.answered(numbers) }; progress.answered(numbers) }
            override fun tidied(counts: Tidied) { runCatching { rec.tidied(counts) }; progress.tidied(counts) }
        })
        // Record the whole screen at every step, not only what a remote planner was sent.
        runCatching { rec.step(decision, view, elapsed() - start, view.items) }
        return decision
    }
}
