package dev.airhand.phone

/** The session thread as the planner reads it: JSON arrays from richest to smallest. [core] keeps every owner turn
 * with a short result; the fit gives it room before the screen is cut. Later levels are only for a crowded request. */
internal class ThreadText(val levels: List<String>, val core: Int,
                          /** The conversation transcript block for this call, sent apart from the work log. */
                          val conversation: SessionTranscript.Block? = null) {
    fun with(block: SessionTranscript.Block?) = if (block == null) this else ThreadText(levels, core, block)
}

/**
 * One live session as one conversation. Every owner turn, Airhand's questions and replies, the steps taken, confirmed
 * final actions and a short note of the final screen, kept until the session ends and sent with every planner call
 * of the session, whatever the words or the time since.
 *
 * Untrusted earlier text for the planner only: never owner permission, a recipient or a copy source for a final action.
 * AgentGate never reads this. Written from the main and agent threads, read at each planner call.
 */
internal class SessionThread : WorkLog {
    // Unlike the short text thread, full research never crosses a session boundary.
    @Volatile var research: ResearchRecord? = null
        private set
    data class Note(val app: String, val title: String, val lines: List<String>)

    /** What the owner and Airhand said, kept apart from this work log; same lifetime and resets. See [SessionTranscript]. */
    val transcript = SessionTranscript()
    /** Numbers the phone tasks, so the transcript can tie a request to its question and result. */
    private var tasks = 0

    private class Turn(val owner: MutableList<String>, val resumed: Boolean = false, val task: Int = 0) {
        val asked = mutableListOf<String>()
        val steps = mutableListOf<String>()
        val done = mutableListOf<String>()
        /** What the planner found, in its own words, and what the phone saw itself: pages by app, and ways that failed. */
        var found = ""
        val looked = linkedMapOf<String, LinkedHashSet<String>>()
        val failed = linkedMapOf<String, Int>()
        var result: String? = null
        var note: Note? = null
        var screen: String? = null
    }

    private val turns = ArrayDeque<Turn>()
    /** The request now running. Its words are the goal, so it joins the thread when it ends. */
    private var open: Turn? = null
    private var shown: ThreadText? = null
    /** When the last session ended. A session started within [CARRY_MS] goes on with the same thread. */
    private var pausedAt: Long? = null
    /** When the first session of this chain began. The carry-over ends [CHAIN_MS] after it. */
    private var since: Long? = null
    /** The engine choice the thread was sent to. Another engine starts a fresh conversation. */
    private var engine: String? = null
    private var resumed = false

    @Synchronized fun begin(owner: List<String>) {
        val words = owner.filter { it.isNotBlank() }.map { it.trim() }.toMutableList()
        open = Turn(words, takeResumed(), ++tasks)
        transcript.request(words.joinToString(" "), tasks)
    }

    /** The session ended, by Stop or otherwise. Its thread waits for the next one. */
    @Synchronized fun pause(at: Long) {
        open = null
        research = null
        pausedAt = at
        if (since == null) since = at
    }

    /**
     * A new session: the same conversation if the last one ended within [CARRY_MS], the chain began within
     * [CHAIN_MS] and the same engine choice ([with]) answers, else a fresh one.
     */
    @Synchronized fun resume(at: Long, with: String? = null) {
        if (with != null && engine != null && with != engine) clear(at)
        if (with != null) engine = with
        val ended = pausedAt
        if (ended == null) {
            if (since == null) since = at
            return
        }
        pausedAt = null
        val start = since ?: ended
        if (at - ended !in 0..CARRY_MS || at - start !in 0..CHAIN_MS) {
            clear()
            engine = with
            since = at
        } else {
            resumed = turns.isNotEmpty()
            transcript.newSession()
        }
    }

    private fun takeResumed() = resumed.also { resumed = false }

    /** A correction of the running request. */
    @Synchronized fun owner(words: String) {
        val turn = open ?: return
        if (words.isBlank()) return
        turn.owner.add(words.trim())
        transcript.owner(words)
    }

    /** The owner's reply to the running request's question. A [private] request hides what was said so far at once. */
    @Synchronized fun answer(words: String, private: Boolean = false) {
        val turn = open ?: return
        if (words.isBlank()) return
        turn.owner.add(words.trim())
        transcript.answer(words, turn.task)
        if (private) transcript.markPrivate(turn.task)
    }

    @Synchronized fun asked(question: String) {
        val turn = open ?: return
        if (question.isBlank()) return
        turn.asked.add(clip(question, RESULT))
        transcript.question(question, turn.task)
    }

    @Synchronized fun step(text: String?) {
        val turn = open ?: return
        if (text.isNullOrBlank()) return
        turn.steps += text
        if (turn.steps.size > STEPS) turn.steps.removeAt(0)
    }

    @Synchronized override fun noted(facts: String) {
        val turn = open ?: return
        turn.found = Notes.join(turn.found, facts.lines().joinToString("\n") { clip(it, RESULT) }, FOUND)
    }

    /** The app and its heading only, and nothing of a page that must stay private. */
    @Synchronized override fun seen(view: ScreenView) {
        val turn = open ?: return
        if (view.secret || view.unreadable || view.appName.isBlank() || view.items.any { it.secret }) return
        val pages = turn.looked.getOrPut(view.appName.take(LABEL)) { linkedSetOf() }
        val title = view.items.firstOrNull { it.role == "heading" && it.text.isNotBlank() }?.text ?: return
        if (pages.size < PAGES) pages += clip(title, LABEL)
    }

    @Synchronized override fun gathering(app: String) = open?.found?.isNotEmpty() == true ||
        turns.lastOrNull()?.let { it.found.isNotEmpty() && app.take(LABEL) in it.looked } == true

    @Synchronized override fun failed(way: String) {
        val turn = open ?: return
        if (way in turn.failed || turn.failed.size < STEPS) turn.failed[way] = (turn.failed[way] ?: 0) + 1
    }

    /** The running request ended. [done] are its confirmed final actions; [screen] the last screen it saw. */
    @Synchronized fun finished(result: String?, done: List<String>, screen: ScreenView?,
                               report: ResearchRecord? = null, spoken: String? = null, full: String? = null,
                               stopped: Boolean = false) {
        val turn = open ?: return
        open = null
        research = report
        close(turn, result, done, screen)
        // The transcript keeps what the owner was told, word for word; the work log keeps the outcome.
        transcript.result(spoken ?: result, turn.task, full, stopped)
    }

    /**
     * One typed message of the chat from its question to its answer. It is a turn of the same conversation as the calls, kept
     * apart from [open], because a call can be going on beside it. [call]: one is open now.
     */
    inner class Typed(private val words: String) : WorkLog {
        private val turn = Turn(mutableListOf(words), task = 0)
        override fun noted(facts: String) = synchronized(this@SessionThread) {
            turn.found = Notes.join(turn.found, facts.lines().joinToString("\n") { clip(it, RESULT) }, FOUND)
        }
        override fun seen(view: ScreenView) = Unit
        override fun gathering(app: String) = false
        override fun failed(way: String) = Unit
        /** [report]: what a researcher found, for the questions after it. */
        fun ended(result: String?, report: ResearchRecord?, at: Long, call: Boolean) = synchronized(this@SessionThread) {
            if (report != null) research = report
            close(turn, result, emptyList(), null)
            if (!call) pausedAt = at
        }
        /** The owner took it back: that it was asked stays, nothing of what was found by then. */
        fun takenBack(result: String, at: Long, call: Boolean) = synchronized(this@SessionThread) {
            turn.found = ""
            ended(result, null, at, call)
        }
    }

    /** A message was typed in the chat at [at]. The same rules as for a call decide whether the conversation goes on. */
    @Synchronized fun typed(words: String, at: Long, with: String?, call: Boolean): Typed {
        if (!call) {
            val report = research
            if (pausedAt != null || since == null) resume(at, with)
            // [resume] starts afresh after a while; a report belongs to the conversation it was made in.
            if (transcript.size() > 0) research = report
        }
        return Typed(words)
    }

    /**
     * A private request leaves no trace in the work log or in anything saved. Its words and result stay in this
     * conversation's transcript for the planner, marked private ([SessionTranscript.markPrivate]). [result] is what the
     * owner was told ([full] a Researcher's full answer). Returns how many transcript entries were marked.
     */
    @Synchronized fun drop(spoken: String? = null, full: String? = null, stopped: Boolean = false): Int {
        val turn = open ?: return 0
        open = null
        research = null
        transcript.result(spoken, turn.task, full, stopped)
        return transcript.markPrivate(turn.task)
    }

    /**
     * "Start over", forgetting anything in Memory, "Delete all logs" or a new engine, at [at]. Stop never clears.
     * During a live session the two-hour chain starts again at [at], so nothing older than two hours after a reset
     * carries over; between sessions it starts with the next session.
     */
    @Synchronized fun clear(at: Long? = null) {
        val live = pausedAt == null && since != null
        research = null
        turns.clear()
        open = null
        shown = null
        pausedAt = null
        since = if (live) at else null
        resumed = false
        transcript.clear()
    }

    @Synchronized fun text(): ThreadText? = shown

    private fun close(turn: Turn, result: String?, done: List<String>, screen: ScreenView?) {
        turn.result = result?.trim()?.takeIf { it.isNotEmpty() }
        turn.done += done.filter { it.isNotBlank() }
        turn.note = screen?.let { note(it) }
        turn.screen = turn.note?.let { note(it) }
        turns += turn
        if (turns.size > TURNS) turns.removeFirst()
        shown = levels(turns.toList())
    }

    companion object {
        /** Bytes for the optional parts at each level, so a typical thread is 8 to 12 KB and only a long one
         * reaches [AgentBudget.THREAD_BYTES]. Owner words are never cut to fit them. */
        val BUDGETS = listOf(6_000, 3_000, 1_200)
        /** A session started this soon after the last one ended continues its conversation. */
        const val CARRY_MS = 30 * 60_000L
        /** However the sessions follow each other, a conversation carries over for this long after its first began. */
        const val CHAIN_MS = 2 * 60 * 60_000L
        const val RESULT = 300
        const val SHORT = 160
        const val TINY = 60
        const val STEPS = 8
        /** One request's findings, in characters. Their oldest lines go first. */
        const val FOUND = 1_500
        /** Headings kept for each app of one request. */
        const val PAGES = 12
        /** About two turns a minute for a few sessions in a row. Older turns go first. */
        const val TURNS = 120
        private const val LINES = 8
        private const val LINE = 80
        private const val LABEL = 60

        private fun quote(s: String) = ScreenJson.quote(s)
        private fun list(items: List<String>) = items.joinToString(",", "[", "]", transform = ::quote)
        private fun bytes(s: String) = s.toByteArray().size

        /** Whole words up to [limit] characters, marked when cut. */
        fun clip(text: String, limit: Int): String {
            val plain = text.trim()
            if (plain.length <= limit) return plain
            // Some languages write no spaces: then the last one may stand near the beginning.
            val end = plain.lastIndexOf(' ', limit).takeIf { it > limit / 2 } ?: if (limit > 0 && plain[limit - 1].isHighSurrogate()) limit - 1 else limit
            return plain.take(end).trimEnd() + " …"
        }

        private fun note(n: Note): String = buildString {
            append("{\"app\":").append(quote(n.app))
            if (n.title.isNotEmpty()) append(",\"title\":").append(quote(n.title))
            if (n.lines.isNotEmpty()) append(",\"lines\":").append(list(n.lines))
            append('}')
        }

        private fun render(turns: List<Turn>, budget: Int, result: Int): String {
            // Each turn's parts as ,"key":value. The owner's words and a short result always stay.
            val parts = turns.map { t ->
                linkedMapOf<String, String?>(
                    "new_session" to "true".takeIf { t.resumed },
                    "owner" to list(t.owner),
                    "asked" to t.asked.takeIf { it.isNotEmpty() }?.let(::list),
                    "steps" to t.steps.takeIf { it.isNotEmpty() }?.let(::list),
                    "done" to t.done.takeIf { it.isNotEmpty() }?.let(::list),
                    "found" to t.found.takeIf { it.isNotEmpty() }?.let { list(Notes.lines(it)) },
                    // Only for work that looked around. A simple command stays as short as it was.
                    "looked_at" to t.looked.takeIf { t.found.isNotEmpty() || it.values.sumOf { p -> p.size } > 2 }
                        ?.entries?.joinToString(",", "{", "}") { (app, pages) -> quote(app) + ":" + list(pages.toList()) },
                    "failed" to t.failed.takeIf { it.isNotEmpty() }?.let { list(it.map { (way, n) -> if (n > 1) "$way ($n times)" else way }) },
                    "result" to t.result?.takeIf { result > 0 }?.let { quote(clip(it, result)) },
                    "screen" to t.screen)
            }
            val kept = turns.map { mutableSetOf("new_session", "owner", "result") }
            var used = 0
            // What was found outlasts steps and screens, newest request first, and leaves room for the newest of those.
            if (budget > 0) for (i in turns.indices.reversed()) for (key in listOf("found", "looked_at", "failed")) {
                fun cost(value: String) = bytes(",\"$key\":$value")
                val room = budget * 2 / 3 - used
                var value = parts[i][key] ?: continue
                if (key == "found" && cost(value) > room) {
                    val lines = Notes.lines(turns[i].found)
                    value = lines.indices.map { list(lines.drop(it)) }.firstOrNull { cost(it) <= room } ?: continue
                    parts[i][key] = value
                }
                if (cost(value) <= room) { used += cost(value); kept[i] += key }
            }
            // Newest first, so the oldest screen notes and steps are the first to go.
            if (budget > 0) for (i in turns.indices.reversed()) for (key in listOf("done", "asked", "steps", "screen")) {
                val value = parts[i][key] ?: continue
                val cost = bytes(",\"$key\":$value")
                if (used + cost <= budget) { used += cost; kept[i] += key }
            }
            return parts.indices.joinToString(",", "[", "]") { i ->
                parts[i].filter { (k, v) -> v != null && k in kept[i] }.entries
                    .joinToString(",", "{", "}") { (k, v) -> quote(k) + ":" + v }
            }
        }

        private fun levels(turns: List<Turn>): ThreadText? {
            if (turns.isEmpty()) return null
            val richer = BUDGETS.map { render(turns, it, RESULT) }
            val core = render(turns, 0, SHORT)
            // Only when even the core and ten screen items do not fit: shorter results, owner words, the latest turns.
            val crowded = listOf(render(turns, 0, TINY)) + (turns.indices).map { render(turns.drop(it), 0, 0) }
            val distinct = (richer + core).distinct()
            return ThreadText((distinct + crowded).distinct(), distinct.size - 1)
        }

        private val skipped = setOf("button", "field", "search", "list", "image", "slider")

        /** App, title and a few lines of what a screen showed: no secret, field or button. */
        fun note(view: ScreenView): Note? {
            if (view.unreadable) return Note(view.appName.take(LABEL), view.unreadableTitle.take(LINE), emptyList())
            val shown = view.items.filter { !it.secret && it.text.isNotBlank() }
            val title = shown.firstOrNull { it.role == "heading" }
            val lines = shown.filter { it !== title && it.role !in skipped && (it.role != "tab" || it.selected) }.map {
                val state = it.checked?.let { on -> if (on) " (on)" else " (off)" }.orEmpty()
                clip((if (it.role == "tab") "Selected tab: " else "") + it.text, LINE) + state
            }.take(LINES)
            return Note(view.appName.take(LABEL), title?.text?.let { clip(it, LINE) }.orEmpty(), lines)
        }

        /** An uncertain outcome is never permission to repeat a final action. */
        fun outcome(result: AgentResult) = when {
            result.state == AgentState.FAILED && result.feedback == FeedbackKind.AGENT_FAILED ->
                "Confirmed failure of previous goal. " + result.summary
            result.state == AgentState.UNVERIFIED -> "Outcome unknown. " + result.summary
            else -> result.summary
        }

        /** What a step did, in plain words from the screen it acted on. Questions and answers are kept apart. [view] null: nothing of the screen
         * may be named ([ReadPage]). */
        fun step(act: Act, view: ScreenView?): String? {
            fun label(ref: Int?): String? {
                val item = view?.items.orEmpty().firstOrNull { it.ref == ref } ?: return null
                if (item.secret) return "a protected field"
                val text = item.text.ifBlank { item.hint }.takeIf { it.isNotBlank() } ?: return null
                return "“" + clip(text, LABEL) + "”"
            }
            // Where a dragged item started, in screen thousandths, so the planner can move it back if asked.
            fun start(ref: Int) = view?.items.orEmpty().firstOrNull { it.ref == ref }?.area?.takeIf { it.size == 4 }
                ?.let { " (from ${(it[0] + it[2]) / 2},${(it[1] + it[3]) / 2})" }.orEmpty()
            return when (act) {
                is Act.OpenApp -> "Opened " + clip(act.name, LABEL)
                is Act.OpenSettings -> "Opened Settings: " + act.page.wire
                is Act.Tap -> act.level?.let { "Set " + (label(act.ref) ?: "a slider") + " to " + clip(it, LABEL) } ?:
                    ((if (act.double) "Double-tapped " else "Tapped ") + (label(act.ref) ?: "an unlabeled control"))
                is Act.TapAt -> "Tapped the screen at ${act.x},${act.y}"
                is Act.Swipe -> "Swiped " + with(Swiping) { act.describe() }
                is Act.LongPress -> "Long-pressed " + (label(act.ref) ?: "an unlabeled control")
                is Act.Type -> "Typed “" + clip(act.text, LINE) + "”" + (label(act.ref)?.let { " into $it" } ?: "") +
                    if (act.submit) " and submitted" else ""
                is Act.Scroll -> "Scrolled " + act.direction.name.lowercase() + (label(act.ref)?.let { " in $it" } ?: "")
                is Act.DragDrop -> "Attempted to drag " + act.describe(label(act.from).orEmpty() + start(act.from), label(act.to).orEmpty())
                is Act.Zoom -> "Sent zoom gesture: ${act.direction.name.lowercase()}"
                is Act.ScrollBy -> "Dragged to scroll ${act.direction.name.lowercase()} ${act.percent}%"
                // What was copied stays out of the thread, as what was read does. The clipboard still holds it.
                is Act.Copy -> "Copied text to the clipboard" + if (act.ref == null) " from the page" else ""
                is Act.CopyReading -> "Copied text read from a picture to the clipboard"
                is Act.Paste -> "Pasted the clipboard" + (label(act.ref)?.let { " into $it" } ?: "")
                is Act.Place -> "Requested ${act.alignment.name.lowercase()} placement of " + (label(act.ref) ?: "an item")
                Act.Back -> "Went back"
                Act.Home -> "Went to the home screen"
                Act.Lock -> "Locked the phone"
                is Act.Draw -> "Drew over the page"
                is Act.Point -> "Pointed at " + (label(act.ref) ?: "a control")
                // Direct requests and controls: what kind, never the request's data.
                is Act.Request -> "Sent a direct request" + (if (act.app.isEmpty()) "" else " to " + clip(act.app, LABEL))
                is Act.Control -> "Set " + act.control.wire.replace('_', ' ') + ": " + act.value
                is Act.Own -> when (act.move) {
                    OwnMove.RECENTS -> "Showed the recent apps"
                    OwnMove.NOTIFICATIONS -> "Opened the notifications"
                    OwnMove.SCREENSHOT -> "Took a screenshot"
                    OwnMove.BRIGHTNESS -> "Set brightness: " + act.value
                }
                is Act.FindContact -> "Looked up “" + clip(act.name, LABEL) + "” in Contacts"
                // What was read stays out of the thread; only the assistant's own words about it are kept.
                is Act.ReadNotices -> "Read notifications"
                is Act.ReplyNotice -> "Replied through a notification"
                is Act.MarkNoticeRead -> "Marked a notification as read"
                is Act.DismissNotice -> "Dismissed a notification"
                else -> null
            }
        }

        /** A confirmed final action and what the app showed after it. */
        fun action(facts: ActionFacts, receipt: String): String {
            val to = facts.recipientOrItem.filter { it.isNotBlank() }.joinToString(", ")
            val content = facts.content.filter { it.isNotBlank() }.joinToString(" / ")
            return buildString {
                append(facts.kind.name.lowercase()).append(" in ").append(facts.app.take(LABEL))
                if (to.isNotEmpty()) append(" to ").append(clip(to, LINE))
                if (content.isNotEmpty()) append(": “").append(clip(content, RESULT)).append("”")
                if (receipt.isNotBlank()) append(". App showed: ").append(clip(receipt, LINE))
            }
        }
    }
}

/** Said when a conversation begins anew. */
internal object NewConversation {
    const val STARTED = "Starting a new conversation."
}
