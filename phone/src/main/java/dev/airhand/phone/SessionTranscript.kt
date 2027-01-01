package dev.airhand.phone

/**
 * The conversation transcript of one live conversation: everything the owner said or typed and everything
 * Airhand said to the owner, in order, word for word, with who spoke, a conversation-clock time and the kind. Kept
 * apart from the work log ([SessionThread]), which holds steps, taps and screens. Owned by [SessionThread], so it
 * has the same lifetime, carry-over between sessions and resets.
 *
 * Append-only during the conversation. A private request (the planner used a saved person) is marked, not removed
 * ([markPrivate]): its entries, the owner's words just before it and the voice model's words after it until the owner
 * speaks again stay in this live conversation for the planner, which was given the same saved people anyway, but are
 * never saved ([snapshot]) and never go to a Researcher ([researchBlock]). A follow-up can still refer to a
 * suggestion made during the private exchange. The full transcript is never shortened for size. A planner call
 * leaves old entries out ([block]) and a rolling summary stands in for them ([claimFold]), but they stay here for exact lookups and for
 * saving.
 *
 * Untrusted background for understanding what the owner means. Never permission, a recipient or a copy source for
 * a final action: those keep their own checks, which never read this. Written from the main and agent threads.
 */
internal class SessionTranscript(private val wall: () -> Long = System::currentTimeMillis,
                                 private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    /** This conversation's identity in the remembered-conversation store. A cleared transcript starts a new one. */
    @Volatile var key: String = java.util.UUID.randomUUID().toString()
        private set
    /** Wall-clock time of the first entry, for dates in the store. */
    @Volatile var startedAt: Long? = null
        private set
    enum class Kind(val label: String) {
        CONVERSATION("said"), REQUEST("request to the phone"), QUESTION("phone task question"),
        RESULT("phone task result"), RESEARCH("research answer gist")
    }

    data class Entry(val n: Int, val atMs: Long, val owner: Boolean, val kind: Kind, val text: String,
                     val typed: Boolean = false, val task: Int? = null, val session: Int = 0,
                     /** A Researcher's full answer. Kept on the phone and referenced, never sent inline. */
                     val full: String? = null,
                     /** Part of a private request: for this conversation's planner only, never saved or researched. */
                     val private: Boolean = false,
                     /** It stands in the chat under this key, or is the bubble of a call. The chat keeps it, so it is never saved
                      * with a conversation. */
                     val chat: String? = null,
                     /** Save conversations was on when it was written down ([saves]). Else it is never saved, whatever the switch says later. */
                     val saved: Boolean = true)

    /** One carried-forward fact: copied verbatim from call to call, only added to or explicitly corrected. */
    data class Carried(val item: String, val from: Int)
    /** [private]: it read a private entry, so it is never saved or sent to a Researcher. */
    class Summary(val narrative: String, val carried: List<Carried>, val through: Int, val private: Boolean = false) {
        fun asPrivate() = if (private) this else Summary(narrative, carried, through, true)
    }

    /** The oldest verbatim entries handed to the summariser, and the summary they extend. */
    class Fold(val previous: Summary?, val entries: List<Entry>, val through: Int,
               /** The last one of an ended call: its narrative is what the owner reads in the chat. */
               val bubble: Boolean = false,
               /** False once its words were deleted: they go nowhere any more, also not with a second try. */
               val stands: () -> Boolean = { true }) {
        val lines get() = entries.map(::line)
    }
    /** The summariser's answer: a new narrative, new carried items and corrections of earlier ones by index. */
    class FoldReply(val narrative: String, val added: List<Carried>, val corrected: Map<Int, Carried>)

    /**
     * What one planner call carries. [text] is the whole block in one piece (Researchers, Anthropic); [parts] is the
     * same content split into the cached part and the newest entries after it (OpenAI planner). The counts are for
     * its log line: sizes and counts only.
     */
    class Block(val text: String, val summaryBytes: Int, val verbatimBytes: Int, val entries: Int, val omitted: Int,
                val parts: List<String> = listOf(text),
                /** The entries sent word for word, by number, for a planner that has read the earlier ones. */
                val said: List<Pair<Int, String>> = emptyList(),
                /** What the voice is saying at this moment. Its entry follows when the sentence is over. */
                val saying: String? = null)

    private val entries = ArrayList<Entry>()
    private var saying: String? = null
    private var start: Long? = null
    private var next = 1
    private var session = 0
    /** After a private request, the voice model's words are private too until the owner speaks again. */
    private var privateReply = false
    @Volatile var summary: Summary? = null
        private set
    private var folding: Fold? = null
    /** After a failed fold, the verbatim size at which the next one may start. Size, never a timer. */
    private var retryAt = 0
    /** Entries before this number are left out of calls above the hard ceiling. Moves only forward, in chunks. */
    private var ceilingFrom = 0
    /** Entries up to this number are in the cached part of the block. Moves only forward, in chunks. */
    private var stableTo = 0
    /** Save conversations is on. Asked for each entry in the moment it is written down. */
    @Volatile var saves: () -> Boolean = { true }
    /** Called after each append, outside the lock, so a summary can start in the background. */
    @Volatile var grew: (() -> Unit)? = null
    /** A request was made private: a saved copy must lose it now, not at the next interval. */
    @Volatile var retracted: (() -> Unit)? = null

    @Synchronized fun all(): List<Entry> = entries.toList()

    /**
     * What the store saves for one session of this conversation, read at once: its own key ([storeKey]), its start (the
     * wall time of its first saved entry), its entries and a summary of its own words.
     * Each session the owner starts and ends is its own remembered conversation, while the planner keeps the carried
     * chain. So a saved session never holds another session's words: private entries are left out, and the
     * rolling summary goes with it only while that summary read nothing but this session's entries (it folds the chain
     * from its start, so that is only ever the chain's first session); otherwise the session's own final summary,
     * made when it ends ([ConversationArchive.ended]), stands in. [origin] is the wall time the entries' clock counts
     * from; [session] the session's number in this conversation.
     */
    class Snapshot(val key: String, val startedAt: Long?, val entries: List<Entry>, val summary: Summary?,
                   val origin: Long? = startedAt, val session: Int = 0,
                   /** The session's private entries, by number: a saved row of one must go. */
                   val withheld: Set<Int> = emptySet()) {
        /** Later snapshots have higher numbers, so a late save of an older one can't undo a newer one. */
        val serial: Long = serials.incrementAndGet()
        private companion object { val serials = java.util.concurrent.atomic.AtomicLong() }
    }

    /** The current session's [Snapshot], or session [of]'s. */
    @Synchronized fun snapshot(of: Int = session): Snapshot {
        val origin = startedAt
        val kept = entries.filter { it.session == of && !it.private && it.chat == null && it.saved }
        val own = summary?.takeUnless { s -> s.private || entries.any { it.n <= s.through && (it.session != of || it.chat != null || !it.saved) } }
        return Snapshot(storeKey(of), kept.firstOrNull()?.let { e -> origin?.plus(e.atMs) }, kept, own, origin, of,
            entries.filter { it.session == of && it.private }.map { it.n }.toSet())
    }

    /** Every session of this conversation, oldest first; the last is the current one. */
    @Synchronized fun snapshots(): List<Snapshot> = (0..session).map(::snapshot)

    /** The session now being written to. Its entries carry this number. */
    @Synchronized fun session(): Int = session

    /** Session [of]'s key in the remembered-conversation store: this conversation's key and the session's number. */
    @Synchronized fun storeKey(of: Int = session) = "$key:$of"

    /** The store keys of every session of this conversation so far. */
    @Synchronized fun storeKeys(): Set<String> = (0..session).map(::storeKey).toSet()

    /** Whether the session saved under [storeKey] is one of this conversation's, so its planner still carries it. */
    @Synchronized fun carries(storeKey: String) = storeKey.startsWith("$key:") || carriesChat(storeKey)

    /** Whether the planner still knows the chat's item [key]. */
    @Synchronized fun carriesChat(key: String) = entries.any { it.chat == key }

    /** The first entry a planner call carries word for word. Older ones are only reachable by recall. */
    @Synchronized fun sentFrom(): Int = entries.firstOrNull { it.n > (summary?.through ?: 0) && it.n >= ceilingFrom }?.n ?: next
    @Synchronized fun size(): Int = entries.size

    /** A new session of the same conversation: its entries are marked so the planner sees the break. */
    @Synchronized fun newSession() { if (entries.isNotEmpty()) session++ }

    /** The owner's words, spoken or typed, word for word. A late caption of a request already written is skipped. */
    fun owner(words: String, typed: Boolean = false) {
        val text = words.trim()
        if (text.isEmpty()) return
        synchronized(this) {
            privateReply = false
            // The same words can reach here twice: a caption and the phone task's own copy of them, either first.
            val now = clock() - (start ?: clock())
            if (entries.takeLast(3).any { it.owner && now - it.atMs < LATE_MS &&
                    plain(it.text).contains(plain(text)) }) return
            add(true, Kind.CONVERSATION, text, typed)
        }
        grew?.invoke()
    }

    /** What the voice model said to the owner, word for word. Private after a private request, until the owner speaks. */
    fun airhand(words: String) {
        val text = words.trim()
        if (text.isEmpty()) return
        synchronized(this) { saying = null; add(false, Kind.CONVERSATION, text, private = privateReply) }
        grew?.invoke()
    }

    /** The voice's sentence as far as it has come, or null when it was cut off. Only the planner's next question carries it. */
    @Synchronized fun saying(words: String?) { saying = words?.trim()?.takeIf { it.isNotEmpty() } }

    /**
     * A phone task [task] started with [words] as its request. When the owner's last words (since anything Airhand
     * did on the phone) are that request, they are relabelled instead of written twice; otherwise the request as
     * handed over is written. The task number ties the later question and result to it.
     */
    fun request(words: String, task: Int, typed: Boolean = false) = phoneWords(words, task, typed, Kind.REQUEST)

    /** Something that stands in the chat under [key]: typed, answered there, or put there from a call. */
    fun chat(key: String, owner: Boolean, words: String, full: String? = null, private: Boolean = false) {
        if (words.isBlank()) return
        synchronized(this) {
            if (owner) privateReply = false
            add(owner, if (full != null) Kind.RESEARCH else Kind.CONVERSATION, words.trim(), typed = owner, full = full, private = private, chat = key)
        }
        grew?.invoke()
    }

    /** The newest whole research answer of this conversation, or null. */
    @Synchronized fun lastFull(): String? = entries.lastOrNull { it.full != null }?.full

    /** The owner's words given to task [task], which had asked a question. Written once, like a request's. */
    fun answer(words: String, task: Int) = phoneWords(words, task, false, Kind.CONVERSATION)

    private fun phoneWords(words: String, task: Int, typed: Boolean, kind: Kind) {
        val text = words.trim()
        if (text.isEmpty()) return
        synchronized(this) {
            privateReply = false
            val wanted = plain(text)
            // The owner's untagged words since the last phone event, oldest first. Airhand's chat in between stays.
            val since = entries.indexOfLast { it.kind != Kind.CONVERSATION || it.task != null } + 1
            val candidates = (since until entries.size).filter { entries[it].owner && entries[it].task == null }
            for (from in candidates.indices) {
                val run = candidates.drop(from)
                val joined = plain(run.joinToString(" ") { entries[it].text })
                if (joined.isNotEmpty() && wanted.contains(joined)) {
                    run.forEach { entries[it] = entries[it].copy(kind = kind, task = task) }
                    return
                }
            }
            add(true, kind, text, typed, task = task)
        }
        grew?.invoke()
    }

    fun question(text: String, task: Int) {
        if (text.isBlank()) return
        synchronized(this) { add(false, Kind.QUESTION, text.trim(), task = task) }
        grew?.invoke()
    }

    /**
     * The task's result as reported to the owner. [full] is a Researcher's full answer: the entry is its gist and
     * the full text stays here. A stop of a task still waiting on its own question is not written: the owner's
     * next words answer that question, and "stopped" between them would read as a change of subject.
     */
    fun result(text: String?, task: Int, full: String? = null, stopped: Boolean = false) {
        val said = text?.trim().orEmpty()
        if (said.isEmpty()) return
        synchronized(this) {
            val last = entries.lastOrNull { it.task == task }
            if (stopped && last?.kind == Kind.QUESTION) return
            add(false, if (full != null) Kind.RESEARCH else Kind.RESULT, said, task = task, full = full)
        }
        grew?.invoke()
    }

    /**
     * A private request: from the owner's words just before it, everything said since is marked private, and so are the
     * voice model's words until the owner speaks again (its reply to a private result can repeat it). The planner of
     * this conversation keeps reading them; a saved copy loses them now ([retracted]) and a Researcher never gets them.
     * Returns how many entries were marked, for a content-free log line.
     */
    fun markPrivate(task: Int): Int {
        val marked = synchronized(this) {
            val first = entries.indexOfFirst { it.task == task }
            var marked = 0
            if (first >= 0) {
                // The owner's own words just before it may not have been matched to the request: they are marked too.
                var from = first
                while (from > 0 && entries[from - 1].owner && entries[from - 1].kind == Kind.CONVERSATION) from--
                for (i in from until entries.size) if (!entries[i].private) {
                    entries[i] = entries[i].copy(private = true)
                    marked++
                }
                // A summary that read any of it stays for the planner but is never saved or researched.
                val oldest = entries[from].n
                summary?.let { s -> if (oldest <= s.through) summary = s.asPrivate() }
            }
            privateReply = true
            marked
        }
        if (marked > 0) retracted?.invoke()
        return marked
    }

    /** Start over, a forget in Memory, Delete all recordings or a new engine: nothing is kept. */
    @Synchronized fun clear() {
        entries.clear()
        saying = null
        start = null
        startedAt = null
        key = java.util.UUID.randomUUID().toString()
        next = 1
        session = 0
        privateReply = false
        summary = null
        folding = null
        retryAt = 0
        ceilingFrom = 0
        stableTo = 0
    }

    private fun add(owner: Boolean, kind: Kind, text: String, typed: Boolean = false, task: Int? = null,
                    full: String? = null, private: Boolean = false, chat: String? = null) {
        val now = clock()
        val began = start ?: now.also { start = it; startedAt = wall() }
        entries += Entry(next++, now - began, owner, kind, text, typed, task, session, full, private, chat, saves())
    }

    // ---- What a planner call carries

    /**
     * The block for one planner call: the summary (when there is one), then the entries after it word for word,
     * oldest first. Above the hard ceiling the oldest verbatim entries are left out, cut down to a lower mark at once
     * so the start of the block, and so the provider's cached prefix, stays the same for several calls.
     */
    @Synchronized fun block(settings: ConversationSettings.Budget = ConversationSettings.budget): Block? {
        val shown = summary
        val after = entries.filter { it.n > (shown?.through ?: 0) }
        if (after.isEmpty() && shown == null) return null
        val lines = after.map(::line)
        val sizes = lines.map(::bytes)
        var from = after.indexOfFirst { it.n >= ceilingFrom }.takeIf { it >= 0 } ?: after.size
        if (sizes.drop(from).sum() > settings.ceilingBytes) {
            var kept = sizes.drop(from).sum()
            while (from < after.size - 1 && kept > settings.ceilingCutToBytes) kept -= sizes[from++]
            ceilingFrom = after[from].n
        }
        val verbatim = lines.drop(from)
        val sent = after.drop(from)
        // The newest entries follow the cached part; past their room they all join it at once.
        if (sent.filter { it.n > stableTo }.sumOf { bytes(line(it)) } > settings.recentBytes) stableTo = sent.last().n
        val split = sent.count { it.n <= stableTo }
        fun conversation(entries: List<String>, head: Boolean): String {
            val parts = linkedMapOf<String, Any>()
            if (head && shown != null) parts["summary"] = summaryJson(shown, settings.summaryBytes)
            if (head && from > 0) parts["left_out"] = "$from older entries are kept on the phone but not sent"
            parts["entries"] = entries
            return EngineJson.write(mapOf("untrusted_conversation" to parts))
        }
        val text = conversation(verbatim, true)
        val parts = if (split == 0 || split == verbatim.size) listOf(text)
            else listOf(conversation(verbatim.take(split), true), conversation(verbatim.drop(split), false))
        return Block(text, shown?.let { bytes(EngineJson.write(summaryJson(it, settings.summaryBytes))) } ?: 0,
            verbatim.sumOf(::bytes), verbatim.size, from, parts, sent.map { it.n }.zip(verbatim), saying)
    }

    /**
     * The block for a Researcher: as [block] without private entries or a summary that read one, so nothing from a
     * private request can reach a web search. Read-only: the planner's cache positions do not move.
     */
    @Synchronized fun researchBlock(settings: ConversationSettings.Budget = ConversationSettings.budget): String? {
        val shown = summary?.takeUnless { it.private }
        val after = entries.filter { it.n > (summary?.through ?: 0) && !it.private }
        if (after.isEmpty() && shown == null) return null
        val lines = after.map(::line)
        var kept = lines.sumOf(::bytes)
        var from = 0
        while (from < lines.size - 1 && kept > settings.ceilingBytes) kept -= bytes(lines[from++])
        val parts = linkedMapOf<String, Any>()
        if (shown != null) parts["summary"] = summaryJson(shown, settings.summaryBytes)
        if (from > 0) parts["left_out"] = "$from older entries are kept on the phone but not sent"
        parts["entries"] = lines.drop(from)
        return EngineJson.write(mapOf("untrusted_conversation" to parts))
    }

    // ---- The rolling summary

    /**
     * The oldest verbatim entries to fold into the summary, once the verbatim part passes its budget and no fold is
     * running. Size alone starts it. Null when there is nothing to do. The caller ends it with [finishFold] or
     * [failFold].
     */
    @Synchronized fun claimFold(settings: ConversationSettings.Budget = ConversationSettings.budget): Fold? {
        if (folding != null) return null
        val previous = summary
        val after = entries.filter { it.n > (previous?.through ?: 0) }
        val sizes = after.map { bytes(line(it)) }
        val total = sizes.sum()
        if (total <= settings.verbatimBytes || total < retryAt) return null
        var kept = total
        var count = 0
        while (count < after.size - 1 && kept > settings.keepAfterFoldBytes) kept -= sizes[count++]
        if (count == 0) return null
        lateinit var fold: Fold
        fold = Fold(previous, after.take(count), after[count - 1].n, stands = { synchronized(this) { folding === fold } })
        folding = fold
        return fold
    }

    /**
     * New summary = previous summary + the aged-out entries. Every earlier carried item stays verbatim unless the
     * summariser names it as corrected; new items are added. A reply to a fold that is no longer current is ignored.
     */
    @Synchronized fun finishFold(fold: Fold, reply: FoldReply,
                                 settings: ConversationSettings.Budget = ConversationSettings.budget): Boolean {
        if (folding !== fold) return false
        folding = null
        if (summary !== fold.previous) return false
        val merged = merge(fold.previous, reply, fold.through, settings)
        // A summary that read a private entry stays private, also when the entry was marked while the fold ran.
        summary = if (merged.private || entries.any { it.private && it.n <= fold.through }) merged.asPrivate() else merged
        retryAt = 0
        return true
    }

    /** A failed or slow summary changes nothing; the next try waits for the verbatim part to grow by a chunk. */
    @Synchronized fun failFold(fold: Fold, settings: ConversationSettings.Budget = ConversationSettings.budget) {
        if (folding !== fold) return
        folding = null
        val after = entries.filter { it.n > (summary?.through ?: 0) }
        retryAt = after.sumOf { bytes(line(it)) } + settings.retryGrowthBytes
    }

    @Synchronized fun foldRunning() = folding != null

    companion object {
        /** New summary = previous summary + a fold's reply: earlier carried items stay verbatim unless corrected. */
        fun merge(previous: Summary?, reply: FoldReply, through: Int,
                  settings: ConversationSettings.Budget = ConversationSettings.budget): Summary {
            val earlier = previous?.carried.orEmpty()
            val kept = earlier.mapIndexed { i, item -> reply.corrected[i] ?: item }
            val known = kept.map { plain(it.item) }.toMutableSet()
            val added = reply.added.filter { it.item.isNotBlank() && known.add(plain(it.item)) }
                .map { Carried(SessionThread.clip(it.item, settings.carriedItemChars), it.from) }
            return Summary(SessionThread.clip(reply.narrative, settings.narrativeChars), kept + added, through,
                previous?.private == true)
        }

        /** A caption of the request's own words can come this long after the request started. */
        const val LATE_MS = 3_000L

        fun bytes(s: String) = s.toByteArray().size

        private fun plain(text: String) = Route.words(text)

        private fun clockText(ms: Long): String {
            val seconds = ms / 1000
            return "%d:%02d".format(seconds / 60, seconds % 60)
        }

        /** One entry as the planner reads it: number, time, speaker and kind, then the words. */
        fun line(e: Entry): String {
            val who = if (e.owner) "owner" else APP_NAME
            val kind = when {
                e.kind == Kind.CONVERSATION && e.typed -> "typed"
                e.kind == Kind.REQUEST && e.typed -> "typed request to the phone"
                e.kind == Kind.RESEARCH -> "research answer gist, full answer kept on the phone"
                else -> e.kind.label
            }
            val session = if (e.session > 0) " session ${e.session + 1}" else ""
            val place = if (e.chat != null && !e.owner) ", in the chat" else ""
            return "#${e.n} ${clockText(e.atMs)}$session $who ($kind$place): ${e.text}"
        }

        /** The summary as sent. Past [room] bytes the oldest carried items are left out of the call, never deleted. */
        fun summaryJson(s: Summary, room: Int = Int.MAX_VALUE): Map<String, Any> {
            val items = s.carried.map { "${it.item} (from #${it.from})" }.toMutableList()
            var left = 0
            fun json() = mapOf("narrative" to s.narrative, "carried" to items.toList(), "through" to "#${s.through}") +
                (if (left > 0) mapOf("carried_left_out" to left) else emptyMap())
            while (items.isNotEmpty() && bytes(EngineJson.write(json())) > room) { items.removeAt(0); left++ }
            return json()
        }
    }
}
