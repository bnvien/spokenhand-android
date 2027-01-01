package dev.airhand.phone

/** One request. Run start/resume serially off the main thread. Stop can come from any thread. */
internal class AgentLoop(
    private val brain: Brain, private val hands: Hands, private val permit: AccessWindow,
    /** A live session's per-request state: saved people in use and the shared control reservation. */
    private val approval: LiveApproval? = null,
    private val held: () -> Boolean = { false },
    private val actions: SessionActions = SessionActions(),
    /** What the person is told when a page is not read, null once it can be again. Without this it shows as progress. */
    private val onPrivate: ((FeedbackKind?) -> Unit)? = null,
    /** The live session so far, for every decision. Untrusted earlier text only. */
    private val thread: () -> ThreadText? = { null },
    /** Each step that ran, in plain words, for the session thread. */
    private val onAct: (String) -> Unit = {},
    private val speechStarts: () -> Long = { 0L },
    private val onActionFinish: (String) -> Unit = {},
    /** Each plan move the phone carried out or dropped, for the log. */
    private val onPlanMove: (String) -> Unit = {},
    private val research: PhoneResearch? = null,
    private val onSourceChange: (String) -> Unit = {},
    private val onResearch: (String) -> Unit = {},
    /** New words ended a question to the planner that was already asked, after so many milliseconds. */
    private val onDropped: (Long) -> Unit = {},
    private val liveRouter: LiveFollowUp? = null,
    private val onMemory: (String) -> Unit = {},
    /** Something saved was deleted at the owner's request. The live conversation still knows it. */
    private val onForgot: () -> Unit = {},
    /** Why nothing was saved or deleted, in fixed words ([MemoryRefusal]). */
    private val onMemoryLog: (String) -> Unit = { runCatching { android.util.Log.i("AirhandMemory", it) } },
    private val beforeClose: (() -> Unit)? = null,
    /** Remembered conversations, searched only when the planner chooses Recall. Null: no store. */
    private val recallMemory: ((Act.Recall) -> ConversationArchive.Recalled)? = null,
    /** Keeps what this request finds for the ones after it. */
    private val work: WorkLog? = null,
    /** The phone's default browser by name, empty when none is set. Read once a request, off the main thread. */
    private val defaultBrowser: () -> String = { "" },
    /** Each step as it may be spoken ([SpokenStep]), or that a result, a question or a warning comes next. */
    private val onSay: (TaskStep) -> Unit = {},
    /** What a small online model was asked about this request when it was made. Null: as without it. */
    quick: QuickChoice.Asked? = null,
    /** Asks it again about words that took the place of the whole request. Null: nobody is asked. */
    private val askQuick: ((List<String>) -> QuickChoice.Asked?)? = null,
    /** Writes a text in the chat. True once it is stored for good, also on a locked phone. */
    private val putInChat: ((String) -> Boolean)? = null,
    /** The same for pictures with their sentence. Null once they are stored, else what to say. */
    private val putPictures: ((String, List<ShownPicture>) -> String?)? = null,
    /** Draws over the page, or puts the page with its drawing into the chat, as long as it is still wanted: whether it did, and what the planner is told.
     * [drawing]: what stands there now. */
    private val draw: ((Act.Draw, ScreenView, () -> Boolean) -> Pair<Boolean, String>)? = null,
    private val drawing: () -> String = { "" },
    /** A typed message's own photo, for the first question. */
    attached: MemoryPhoto? = null,
    /** A photo of the chat by its id. */
    private val chatPhoto: (String) -> MemoryPhoto? = { null },
    /** What the files of a typed message say, and its further photos, for the first question. */
    given: FileSight? = null,
    /** Reads a file of the chat. Null: there is none here. */
    private val readFile: ((Act.ReadFile) -> FileSight)? = null,
    /** Copies from a file of the chat: whether it did, and what the planner is told. */
    private val copyFile: ((Act.Copy) -> Pair<Boolean, String>)? = null,
    /** The chat's newest files, as the planner is told of them. Asked once a request, off the main thread. */
    chatFiles: () -> List<String> = { emptyList() },
    /** The most characters of a request. */
    private val room: Int = ChatScreen.MOST,
    /** The request is made in a voice call that can be ended. */
    private val inCall: Boolean = false,
    /** A planner web search starts or ends. */
    private val onSearch: (Boolean) -> Unit = {},
    /** A search begins: the planner's own note of the step. */
    private val onLookup: (String) -> Unit = {},
    private val onStep: (String) -> Unit = {}
) {
    private val browser by lazy(defaultBrowser)
    /** A Recall's result, for the next planner call only. */
    private var recalled: String? = null
    private var recalls = 0
    /** A saved photo the planner asked for, for the next question that is sent. */
    private var savedPhoto: MemoryPhoto? = attached
    private var savedPhotos = 0
    /** What a file says, for the next question that is sent. */
    private var sight: FileSight? = given
    private var reads = 0
    private var pageReads = 0
    private val files by lazy { runCatching(chatFiles).getOrDefault(emptyList()) }
    private val history = mutableListOf<Turn>()
    private val visits = mutableMapOf<ScreenKey, Int>()
    private val attempts = mutableMapOf<Pair<ScreenKey, Act>, Int>()
    private var decisions = 0
    private var closerAttempts = 0
    // Native crops share one limit across the planner and the researcher, including refusals.
    private fun takeCloserAttempt(): Boolean {
        if (closerAttempts >= AgentBudget.CLOSER_LIMIT) return false
        closerAttempts++
        return true
    }
    private val decisionLimit get() = research?.limit ?: MAX_DECISIONS
    val releasedResearch get() = research?.released
    val awaitingResearchAnswer get() = question != null && research?.collecting == true
    /** The live session so far, when there is any of it. */
    private fun session() = thread()?.takeIf { it.levels.isNotEmpty() || it.conversation != null }
    private fun plannerView(view: ScreenView) =
        view.copy(files = if (view.dark && !view.chat) emptyList() else files, call = inCall, systemLocales = hands.systemLocales, browser = browser, unavailable = hands.unavailable, available = hands.availableNow, card = request.card, early = request.early?.told.orEmpty(), drawing = drawing(), research = research?.context(decisions, view) ?: view.research,
            memory = recalled)
    private val tried = mutableSetOf<Pair<ScreenKey, Any>>()
    private var repeats = 0
    private var retries = 0
    /** Plans this run accepted, moves carried out without a planner call, and the time those calls would take. */
    val plans = PlanCount()
    private var checkedGiveUp = false
    private var acted = false
    // Give the planner a chance to recover. A Finish alone cannot turn a refused final action into a dispatch.
    private var refusedFinal: String? = null
    /** A change or a final action keeps its report audible and cannot use a navigation batch. */
    private var consequential = false
    // Only visible moves can end quietly, however many they are. A setting
    // change, a draft or a real-world action always keeps its result audible.
    private var visibleMoves = false
    /** Something was to be saved or forgotten. The owner sees none of it on the screen, so the result is always said. */
    private var memoryStep = false
    private val silent get() = visibleMoves && !memoryStep
    /** The planner corrects a refused save or deletion once. After a second refusal the owner is told. */
    private var memoryRepaired = false
    private fun repair(what: String?): String? = what?.takeIf { !memoryRepaired }?.let { memoryRepaired = true; "$it Correct it and try once more. The owner was not told." }
    /** A queued request and a running one keep the same turns and revision. */
    data class Request(val goal: String, val owner: List<String> = listOf(goal), val version: Int = 0,
                       val settled: Boolean = true, val incoming: List<String> = emptyList(),
                       val relation: LiveFollowUp.Intent? = null,
                       val exchange: ReviewExchange = ReviewExchange().owners(owner),
                       /** How many of the owner's later words replied to a question of this run. */
                       val answers: Int = 0,
                       /** The newest of [owner], while what they mean is still being sorted. */
                       val unsorted: List<String> = emptyList(),
                       /** Set for words that are a request of their own: how many decisions this run had made when they came. A
                        * call's new request has 0, one that replaced the running task more, a correction none. */
                       val from: Int? = if (version == 0) 0 else null,
                       /** What the planner is told about a card that closed as this request began ([ClosedCard]). */
                       val card: String = "",
                       /** The app that was opened for it while the owner was still speaking. */
                       val early: HeadStart.Opened? = null) {
        fun revised(words: String, replace: Boolean, answer: Boolean = false) =
            if (replace) Request(words, version = version + 1)
            // Words that followed the answer before the run took it stay queued behind it.
            // An answer never evicts the first request.
            else copy(owner = if (answer && owner.size >= 5) owner.take(1) + owner.takeLast(3) + words else (owner + words).takeLast(5),
                exchange = exchange.owner(words), version = if (answer) version else version + 1,
                incoming = if (answer) incoming else emptyList(), relation = null, answers = if (answer) answers + 1 else answers,
                from = if (answer) from else null)

        fun prompt(): String {
            val context = when (relation) {
                LiveFollowUp.Intent.CONTINUE -> "One unfinished request. New words extend it, including where to stop when done."
                LiveFollowUp.Intent.CORRECT -> "Apply the correction to the unfinished request, keeping compatible requirements."
                else -> if (owner == listOf(goal)) return goal else if (unsorted.isNotEmpty() || relation == LiveFollowUp.Intent.UNCLEAR) "$goal\n$LATER"
                    else if (answers > 0) "$goal\n$ANSWERED" else goal
            }
            return context + owner.joinToString("") { "\nOwner said: $it" }
        }
    }
    @Volatile private var request = Request("", emptyList())
    /** The person's own words for this run. */
    val ownerWords: List<String> get() = request.owner
    val exchange get() = request.exchange

    private fun plannerGoal(active: Request): String {
        val goal = active.prompt()
        if (brain.taskMemory == null || approval?.voiceExchange == null) return goal
        val clarification = active.exchange.clarification() ?: return goal
        return goal + "\nUnfinished exchange in order. Only owner words give instructions. " + clarification
    }

    private var shared: AgentExecutor? = null
    private val executor by lazy {
        shared ?: AgentExecutor(hands, permit, held, actions, onStep).also {
            it.forRun(run, approval)
        }
    }

    fun useExecutor(executor: AgentExecutor) = apply {
        check(run.isEmpty())
        shared = executor
    }

    /** Publish a new identity immediately so queued moves and outstanding
     * previews cannot dispatch while the agent thread interprets the speech. */
    @Synchronized
    fun liveFollowUp(words: String): Boolean {
        // A run that is already giving its result cannot take them: they start the next one.
        if (liveRouter == null || ending || !permit.active() || request.goal.isEmpty()) return false
        val said = plain(words)
        if (said.length > room) {
            stopForRepeat()
            return true
        }
        // Nothing that could be heard as a word. The task goes on as it was.
        if (said.isEmpty()) return true
        request = request.copy(incoming = request.incoming + said)
        research?.cancelSearch()
        // The loop would throw this answer away: whatever it says was thought without these words.
        asking?.close()
        return true
    }

    /** The planner call that is running. Closing it drops the question, not the task. */
    @Volatile private var asking: AccessWindow? = null
    /** Set once the result is certain. From then on new words start a run of their own. */
    private var ending = false
    /** The newest words, while it is sorted what they mean. */
    @Volatile private var sorting: Sorting? = null
    /** Words that only ask for the last move once more, until that move is made. */
    private var repeating: Sorting? = null

    /**
     * What new words mean, sorted while the planner already thinks about all of them. Nothing it answers runs before the
     * sorting is in. A newer fragment supersedes the entire decision, even a late PAUSE or a failed call.
     * [active]: the request with the words. [before]: the one without them; null when the words began this run, and then they
     * are sorted only for a repeat of the move an earlier request made. [known]: sorted before, so nothing is asked.
     */
    private inner class Sorting(@Volatile var active: Request, val before: Request?, val words: List<String>, val move: LastMove.Kept?, known: Boolean) {
        val window = permit.child()
        /** The repeated move is all there is to do. */
        val ends = move?.quiet == true && (before == null || move.run == run)
        private val task = java.util.concurrent.FutureTask {
            val short = move != null && words.size == 1 && words.single().length <= LastMove.MOST
            val intent = if (known) LiveFollowUp.Intent.REPEAT else soon {
                checkNotNull(liveRouter).decide(before?.let { it.owner.dropLast(it.unsorted.size) } ?: checkNotNull(move).words, words,
                    move?.say.takeIf { short }, window)
            }
            when {
                intent == LiveFollowUp.Intent.REPEAT && !short || intent != LiveFollowUp.Intent.REPEAT && before == null -> LiveFollowUp.Intent.CONTINUE
                else -> intent
            }.also { synchronized(this@AgentLoop) {
                // Together, so that no question can slip in between the two.
                told = true
                if (it !in USABLE && sorting === this) asking?.close()
            } }
        }
        @Volatile var told = false
            private set
        /** No answer in time is as good as an unclear one: the planner has the words and decides. In a test 12 of 114
         * of these short questions got no answer within 30 s, and a call waited up to 18 s for one. */
        private fun soon(ask: () -> LiveFollowUp.Intent): LiveFollowUp.Intent {
            val answer = java.util.concurrent.FutureTask(ask)
            Thread(answer, "airhand-sorting").apply { isDaemon = true }.start()
            return try { answer.get(SORT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: Exception) { window.close(); LiveFollowUp.Intent.UNCLEAR }
        }
        fun get(): LiveFollowUp.Intent = task.get()
        fun begin(known: Boolean) = if (known) task.run() else Thread(task, "airhand-words").apply { isDaemon = true }.start()
    }

    /** Stop and a lock end the running calls at once. */
    private inline fun <T> bound(work: () -> T): T {
        permit.bind { asking?.close(); sorting?.window?.close() }
        try { return work() } finally { permit.unbind() }
    }

    /** Takes the words that came in, and lets the planner go on with all of them while they are sorted. */
    private fun sort(pending: Request): AgentResult? {
        val words = pending.unsorted + pending.incoming
        val before = pending.copy(incoming = emptyList())
        val sorted = pending.copy(owner = pending.owner + pending.incoming, incoming = emptyList(), unsorted = words, relation = null,
            exchange = pending.exchange.owners(pending.incoming))
        val move = actions.moves.get()
        val known = words.size == 1 && move != null && actions.moves.known(words.single())
        val sorter = synchronized(this) {
            if (request !== pending) return null
            sorting?.window?.close()
            request = sorted
            if (decisions >= decisionLimit) {
                request = sorted.copy(unsorted = emptyList())
                return end(AgentState.STOPPED, REPEAT, FeedbackKind.STOPPED)
            }
            Sorting(sorted, before, words, move, known).also { sorting = it }
        }
        if (!known) decisions++
        sorter.begin(known)
        // An investigation binds its evidence to the owner's words, so there the sorting comes first.
        return if (known || investigating) resolve(sorter) else null
    }
    private val investigating get() = research != null && (research.collecting || research.hasAnswer)

    /** The task did nothing but move about. What it changed, sent, drafted, saved or found out, and a phone that was locked meanwhile,
     * stay the planner's to sum up, whatever comes next. */
    private fun plain() = !consequential && !memoryStep && !wroteDraft && !parked && !investigating

    /** The sorting said that [words] replace the task. They then go the way of any new request. */
    private fun replaced(words: List<String>, version: Int): Request {
        history.clear()
        lastQuestion = ""
        checkedGiveUp = false
        // It was asked about the words before.
        quickAsked?.close()
        quickAsked = askQuick?.invoke(words)?.also { it.arrived = ::quickCame }
        return Request(words.first(), words, version + 1, from = decisions.takeIf { plain() })
    }

    /** The owner's words are the whole request. */
    private fun whole(active: Request) = active.from != null && active.owner == listOf(active.goal)

    /** Whether the planner's answer to a question asked meanwhile may be used: the request it is for, or null. */
    private fun usable(sorter: Sorting): Request? {
        val intent = sorter.get()
        if (intent !in USABLE || !permit.active()) return null
        synchronized(this) {
            if (sorting !== sorter || request !== sorter.active) return null
            // The planner's own notes were part of that question, and must not steer a correction.
            if (intent == LiveFollowUp.Intent.CORRECT && notes.isNotEmpty()) return null
            sorting = null
            if (sorter.before == null) return sorter.active
            onResearch("live_follow_up=$intent decision=$decisions")
            return sorter.active.copy(unsorted = emptyList(), relation = intent,
                version = sorter.active.version + if (intent == LiveFollowUp.Intent.CORRECT) 1 else 0).also {
                request = it
                corrected(it)
            }
        }
    }

    /** Carries out the sorting when nothing else waits for it. The loop then starts again with the request it leaves. */
    private fun resolve(sorter: Sorting): AgentResult? {
        val intent = if (sorter.told) sorter.get() else bound { sorter.get() }
        if (!permit.active()) return stopped()
        synchronized(this) {
            if (sorting !== sorter) return null
            sorting = null
            val active = sorter.active
            if (request !== active) return null
            onResearch("live_follow_up=$intent decision=$decisions")
            val sorted = active.copy(unsorted = emptyList(), relation = intent)
            if (sorter.before == null) { if (intent == LiveFollowUp.Intent.REPEAT) repeating = sorter; return null }
            request = when (intent) {
                LiveFollowUp.Intent.CONTINUE, LiveFollowUp.Intent.UNCLEAR -> {
                    research?.invalidateAnswer()
                    sorted
                }
                LiveFollowUp.Intent.CORRECT -> sorted.copy(version = active.version + 1)
                LiveFollowUp.Intent.REPEAT -> {
                    repeating = sorter
                    sorted.copy(relation = LiveFollowUp.Intent.CONTINUE)
                }
                LiveFollowUp.Intent.REPLACE -> replaced(sorter.words, active.version)
                LiveFollowUp.Intent.PAUSE -> {
                    request = active.copy(unsorted = emptyList())
                    return end(AgentState.STOPPED, "I paused here.", FeedbackKind.STOPPED)
                }
            }
        }
        return null
    }

    /** "No, send it to Pat instead" still needs what the phone saw in this run, so that text stays, untrusted.
     * The model's own notes do not, also when the correction only adds to the request. */
    private fun corrected(active: Request) {
        if (active.version == version) return
        version = active.version
        failures.clear()
        wroteDraft = false
        notes = ""
        research?.reset()
        history.replaceAll { it.copy(decision = it.decision.copy(notes = "")) }
    }

    /** The result stands, unless words came in just before: then they are heard first. */
    @Synchronized
    private fun closing(active: Request): Boolean {
        if (request !== active) return false
        ending = true
        return true
    }

    /** Spoken instruction, never a paraphrase generated by a model. No new run or budget. */
    @Synchronized
    fun update(instruction: String, replace: Boolean = true): Boolean = change(instruction, replace, answer = false)

    @Synchronized
    private fun change(instruction: String, replace: Boolean, answer: Boolean): Boolean {
        if (!permit.active() || request.goal.isEmpty() || instruction.isBlank() ||
            instruction.length > room || instruction.any(LocalDraft::unsafeCharacter)) return false
        // A research answer must never evict the original goal or an earlier correction.
        request = if (answer) {
            val asked = (question?.act as? Act.Ask)?.question
            val current = if (asked == null) request else request.copy(exchange = request.exchange.ask(asked))
            if (research?.collecting == true) {
                val owner = current.owner + instruction
                if (!researchRoom(instruction)) return false
                current.copy(owner = owner, exchange = current.exchange.owner(instruction), relation = null, answers = current.answers + 1)
            } else current.revised(instruction, replace, answer)
        } else request.revised(instruction, replace, answer)
        research?.cancelSearch()
        if (searchingWeb) asking?.close()
        return true
    }
    private var run = ""
    private var question: Decision? = null
    private var wroteDraft = false
    private var progress = "No result was verified."
    private var lastQuestion = ""
    private var sameQuestion = 0
    private var askedAt = 0L
    private var notes = ""
    /** The planner writes only what is new, also beside a lookup, and the phone keeps it for the rest of the request. */
    private fun keep(answer: Decision) {
        if (answer.notes.isBlank()) return
        notes = Notes.join(notes, answer.notes)
        work?.noted(answer.notes)
    }
    /** For the next question. All that was noted goes with the last step, whatever step that was: a new conversation knows nothing else of it. */
    private fun recent() = history.takeLast(6).let { all -> if (all.isEmpty() || all.last().decision.notes == notes) all
        else all.dropLast(1) + all.last().let { it.copy(decision = it.decision.copy(notes = notes)) } }
    /** A saved detail on its way into a page although nothing in the request points to it. A search box is no form. */
    private fun savedDetail(view: ScreenView, act: Act, active: Request): Boolean {
        if (act !is Act.Type || view.items.any { it.ref == act.ref && AgentGate.searchField(it) }) return false
        val use = brain.taskMemory ?: return false
        // "Yes" to a question about the detail points to it as well.
        val asked = runCatching { active.exchange.wire().flatMap { it.values } }.getOrDefault(emptyList())
        return use.unsaid(act.text, active.owner + asked) != null
    }
    /** How often one way of doing something was turned down in this request, on whatever page. */
    private val failures = mutableMapOf<String, Int>()
    private var version = 0
    private enum class Cancellation { STOP, REPEAT }
    @Volatile private var cancellation: Cancellation? = null
    val dispatchReport: String? = null
    private var toldPrivate: FeedbackKind? = null

    companion object {
        const val SAVED = "Not typed. This is a saved detail and the request does not point to it. Ask the owner whether to use it, naming the detail."
        /** A runaway guard, not a target: a task that makes progress has no fixed end. */
        const val MAX_DECISIONS = 100
        /** Steps in a row that were each already tried on the very same screen. */
        const val MAX_REPEATS = 10
        /** How long the home screen or an opened app may take to be in front, after the look that followed the step, before the
         * planner is asked instead ([arrived]). */
        private const val ARRIVE_MS = 1_500L
        /** How long a web page may take to tell where its parts are after a move ([standing]). */
        const val PLACES_MS = 700L
        /** How often one request may read in files. */
        private const val MAX_READS = 10
        /** Saved photos one request may bring to the planner. */
        const val MAX_PHOTOS = 3
        /** How long a control found by another name than the first must stay the match before it is used. */
        private const val SAME_MS = 600L
        /** Extra looks for a picture and data of one moment before the faster planner is asked. */
        const val RELOOKS = 3
        /** More looks at the same page for an enlarged area that could not be taken. */
        private const val CLOSER_RELOOKS = 2
        const val NOT_IN_CHAT = "I couldn’t store it, so it is not in the chat."
        /** How long the sorting of new words may take, as long as in the chat. */
        const val SORT_MS = ChatTurns.CHECK_MS
        /** All that was said in one research that asks back. */
        private const val RESEARCH_ROOM = 5 * ChatScreen.MOST
        const val REPEAT = "I couldn’t use those words. Repeat or type the full request."
        /** How often a planner may ask for the phone while it is dark or locked. */
        const val DARK_REFUSALS = 3
        const val ANSWERED = "Above is the first request. Later words follow in order and the newest decide: they answer " +
            "your question, correct the request, or ask for something else that replaces it."
        private const val LATER = "Above is the first request. Later words follow in order and the newest decide: they add to it, " +
            "correct it or ask for something else that replaces it."
        /** With these the planner's answer to all the words stands. Also when the sorting could not tell or failed: the planner has read the
         * words and decides. A step that it chose without them never runs, so a final action waits for that answer. */
        private val USABLE = setOf(LiveFollowUp.Intent.CONTINUE, LiveFollowUp.Intent.CORRECT, LiveFollowUp.Intent.UNCLEAR)
        // Line breaks and stray characters are joined into spaces, never a reason to refuse.
        private fun plain(text: String) = text.map { if (LocalDraft.unsafeCharacter(it)) ' ' else it }.joinToString("")
            .replace(Regex("\\s+"), " ").trim()
        private const val UNSETTLED = "Memory was not changed: the owner was speaking or the request changed. Decide again from their newest words."
        /** Operations that act without trying to change the screen, so an unchanged screen after them is expected. */
        internal fun offScreen(act: Act) = act is Act.FindContact || act is Act.ReadNotices || act is Act.ReplyNotice ||
            act is Act.MarkNoticeRead || act is Act.DismissNotice || act is Act.Control || act is Act.Recall ||
            act is Act.Request && !act.screen || act is Act.Own && !act.move.shows || act is Act.Copy || act is Act.CopyReading
        /** Tests only: sees each problem that a retry or an unclear review would otherwise hide. */
        @Volatile internal var testProblem: ((Throwable) -> Unit)? = null
            get() = if (BuildConfig.DEBUG) field else null
    }

    /** Something is being done, or was done, on the phone for this request. From then on the request needs the screen. */
    private var touching = false
    /** The step that turns the screen off itself. */
    private var locking = false
    /** A question to a researcher is out. It needs no screen. */
    private var researching = false
    @Volatile private var searchingWeb = false
    /** A direct answer only. Recheck the same request and speech boundary on the voice thread. */
    @Volatile var directAnswer: PhoneResearch.FirstLine? = null
        private set
    /** The request as it is asked about anew because the screen went away, not because of new words. */
    private var relook: Request? = null
    private var refusals = 0
    /** The screen went away while this task was using it and waited for a researcher. It may tell what was found and do nothing more,
     * also when the screen is back. */
    private var parked = false

    /**
     * Main thread. The screen went off, or the phone was locked or folded, during a call. True when the request goes on: it waits
     * for research or for the owner's answer, it has done nothing on the phone yet, or it was the one to lock the phone. What
     * the planner was thinking about is dropped, so the next step is planned from a fresh look. False: it was using the
     * screen, and must be stopped.
     */
    @Synchronized fun screenGone(): Boolean {
        // The answer is on its way, and the work is done.
        if (ending && cancellation == null) return true
        if (!permit.active()) return false
        if (searchingWeb) { parked = true; return true }
        if (researching && touching) parked = true
        if (question != null || researching || locking || ending) return true
        if (touching) return false
        if (request.goal.isEmpty()) return true
        val same = request
        request = request.copy().also { relook = it }
        // Words that are still being sorted belong to it all the same.
        sorting?.takeIf { it.active === same }?.active = request
        asking?.close()
        return true
    }

    /** False when the request changed or the screen went away just now: then nothing is done. */
    @Synchronized private fun touches(active: Request, act: Act): Boolean {
        if (request !== active || !permit.active()) return false
        touching = true
        locking = act == Act.Lock
        return true
    }

    fun stop() {
        if (cancellation == null) cancellation = Cancellation.STOP
        permit.close()
    }

    /** Main thread. Closing the permit blocks both a future notice and an
     * already approved action which hasn't reached the control yet. */
    fun stopForRepeat() {
        cancellation = Cancellation.REPEAT
        permit.close()
    }

    /** Main thread, after the worker has returned and just before publishing.
     * A correction may arrive while an answer or question is in the main queue. */
    fun forDelivery(result: AgentResult): AgentResult {
        val unchanged = request.version == version && request.incoming.isEmpty()
        if (unchanged && cancellation == Cancellation.STOP && result.run == run &&
            result.state == AgentState.STOPPED && result.interruptedFinal != null) {
            interrupted = null // The stopped outcome may survive cancellation. Retry authority cannot.
            return result
        }
        if (unchanged && cancellation == null) return result
        interrupted = null
        research?.invalidateAnswer()
        permit.close()
        val summary = if (cancellation == Cancellation.STOP) "Stopped." else REPEAT
        return result.copy(state = AgentState.STOPPED, summary = summary,
            feedback = FeedbackKind.STOPPED, points = emptyList(), seen = null, spoken = null, fullAnswer = null, detail = null)
    }

    fun start(goal: String, run: String, ownerWords: List<String> = listOf(goal)) =
        start(Request(goal, ownerWords), run)

    var interrupted: SpokenResume.Interrupted? = null
        private set

    fun start(initial: Request, run: String, retry: SpokenResume.Retry? = null): AgentResult {
        check(this.run.isEmpty() && run.isNotBlank() && permit.agent)
        this.run = run
        version = initial.version
        val goal = plain(initial.goal)
        request = initial.copy(goal = goal,
            exchange = approval?.voiceExchange ?: initial.exchange, owner = initial.owner.takeLast(5).map(::plain).filter { it.isNotEmpty() })
        // An earlier request that the phone added is no part of what was said now.
        fun long(words: String) = words.substringBefore(LocalMoves.EARLIER).length > room
        if (goal.isBlank() || long(goal) || request.owner.isEmpty() || request.owner.any(::long))
            return end(AgentState.FAILED, "Give one short request.")
        quickAsked?.arrived = ::quickCame
        return drive(retry)
    }

    private fun interruptedFinal(result: Done.Refused, active: Request): AgentResult {
        if (cancellation == null && !executor.attempted && active.version == 0) interrupted = executor.interrupted
        return end(AgentState.STOPPED, result.reason, FeedbackKind.STOPPED).copy(interruptedFinal = result.interruptedFinal)
    }

    /** An owner continuation can recheck one tap. Never replay navigation, typing, a plan,
     * or a new control suggested by a model. */
    private fun retryFinal(retry: SpokenResume.Retry): AgentResult {
        val active = request
        fun current() = retry.current() && request === active && permit.active()
        fun refuse(why: String) = end(AgentState.FAILED, why, FeedbackKind.AGENT_FAILED)
        if (!permit.renewAgent() || active.owner != listOf(retry.owner) || !current() || approval == null)
            return refuse(SpokenResume.STOPPED)
        val apps = hands.apps()
        val view = look(quick = true) ?: return unavailable()
        if (PrivateScreens.notice(view) != null) return refuse(Hands.CHANGED)
        val step = retry.target.resolve(view, apps) ?: return refuse(Hands.MISSING)
        if (!current()) return refuse(Hands.CHANGED)
        // The executor checks both the live permit and retry on every action gate.
        // Keep request identity separate so a spoken Stop can still report an untouched tap.
        executor.resumed = retry
        actions.moves.starting()
        if (!touches(active, step.act)) return refuse(Hands.CHANGED)
        val result = executor.execute(retry.owner, view, apps, step, active.owner, exact = true) { request === active }
        if (result is Done.Refused) {
            if (executor.attempted || !result.untouched) return end(AgentState.UNVERIFIED, SessionActions.UNCERTAIN)
            if (result.interruptedFinal != null) return interruptedFinal(result, active)
            return refuse(result.reason)
        }
        consequential = true
        SessionThread.step(step.act, view)?.let(onAct)
        val facts = retry.target.action
        val name = facts.recipientOrItem.filter { it.isNotBlank() }.joinToString(", ")
        val claim = when {
            facts.kind == AgentGate.Kind.CALL -> if (name.isEmpty()) "Placed the call." else "Called $name."
            facts.kind != AgentGate.Kind.SEND -> "Took the final step."
            name.isEmpty() -> "Sent the message."
            else -> "Sent the message to $name."
        }
        return finish(active, view, Act.Finish(claim, "")) ?: unverified()
    }

    private fun researchRoom(words: String) = (request.owner + words).joinToString(" / ").length <= RESEARCH_ROOM

    /** Whether the open question's run can take [words]: an answer, a correction or something else, which the planner
     *  tells apart. Words it cannot take start a request of their own, so none are lost. Main thread. */
    fun canAnswer(words: String): Boolean {
        if (question?.act !is Act.Ask) return false
        val answer = plain(words)
        return permit.active() && answer.length in 1..room && !MemoryConversation.command(answer) &&
            (research?.collecting != true || researchRoom(answer))
    }

    fun resume(answer: String, sure: Boolean = true): AgentResult {
        val waited = (permit.elapsedMs - askedAt) / 60_000
        if (!permit.renewAgent()) return stopped()
        val pending = checkNotNull(question)
        val words = plain(answer)
        if (words.isEmpty() || words.length > room || !change(words, replace = false, answer = true))
            return end(AgentState.FAILED, "I didn’t get a usable answer.")
        question = null
        executor.answers = request.answers
        // Only a sure answer to the phone's own "Who is your <relation>?" may be saved, and only for exactly one contact.
        val taught = (pending.act as? Act.Ask)?.takeIf { ask -> sure && ask.relation != null &&
            ask.question == MemoryConversation.question(ask.relation) }
            ?.let { ask -> approval?.personal?.teach(checkNotNull(ask.relation), words) }
        history += Turn(pending, if (taught != null) "The owner answered. Saved to Memory. Use the updated goal and the new fact."
            else "The owner replied" + (if (waited > 0) " after $waited min" else "") + ". Their newest words are in the goal. " +
                "Go on from the current screen. If they want something else, leave this task and do only that.")
        // The reply is new information: a step tried or refused before it is no repeat, and an old refusal is no result.
        visits.clear()
        tried.clear()
        attempts.clear()
        declined.clear()
        repeats = 0
        refusedFinal = null
        checkedGiveUp = false
        visibleMoves = false
        return drive()
    }

    private fun end(state: AgentState, message: String, kind: FeedbackKind = FeedbackKind.AGENT_UNVERIFIED): AgentResult {
        if (beforeClose != null && permit.active()) runCatching(beforeClose)
        permit.close()
        research?.keep()
        research?.close(state == AgentState.FINISH)
        // How well what was planned for later pages stood there: names of the app's own maps and two counts.
        plans.apps.forEach { (app, n) -> onResearch("plan app=$app found=${n.first} missed=${n.second}") }
        plans.apps.clear()
        return AgentResult(state, message, decisions, run, kind, permit.elapsedMs, plan = plans,
            quiet = state == AgentState.FINISH && kind == FeedbackKind.AGENT_VISIBLE &&
                silent)
    }

    private fun stopped() = end(AgentState.STOPPED, "Stopped. $progress", FeedbackKind.STOPPED)

    private fun drive(retry: SpokenResume.Retry? = null): AgentResult = try {
        if (retry != null) retryFinal(retry) else loop()
    } catch (problem: Blocked) {
        if (!permit.active()) stopped()
        else end(AgentState.FAILED, "${problem.explanation} $progress", problem.kind)
    } catch (_: Exception) {
        if (!permit.active()) stopped() else end(AgentState.FAILED, "I couldn’t continue. $progress")
    } finally {
        sorting?.window?.close()
        quickAsked?.close()
    }

    // Neither a fresh capture ID nor renumbered references mean that the screen changed.
    private data class ScreenKey(val app: String, val keyboard: Boolean, val dialog: Boolean,
                                 val items: List<ScreenItem>, val pixels: Int)
    private fun ScreenView.key() = ScreenKey(app, keyboard, dialog, items.map { it.copy(ref = 0, within = null) },
        if (items.isEmpty()) picture.contentHashCode() else 0)

    // A refusal is bound to the control on this screen for this request. Rewording the note,
    // renumbering the refs or changing the effect cannot buy a second decision.
    private val declined = mutableMapOf<Pair<ScreenKey, Act>, String>()

    private fun Act.reviewTarget(view: ScreenView): Act = when (this) {
        is Act.Tap -> Act.Tap(ref)
        is Act.LongPress -> Act.Tap(ref)
        is Act.TapAt -> view.items.filter {
            it.area.size == 4 && x in it.area[0] until it.area[2] && y in it.area[1] until it.area[3]
        }.minByOrNull { (it.area[2] - it.area[0]) * (it.area[3] - it.area[1]) }?.let { Act.Tap(it.ref) } ?: this
        else -> this
    }.stable(view)

    private fun Decision.withActionFinish() = (AgentWire.navigation(act) || AgentWire.direct(act)) &&
        following.singleOrNull()?.act is Act.Finish

    private fun Act.stable(view: ScreenView): Act {
        fun index(ref: Int) = view.items.indexOfFirst { it.ref == ref }
        return when (this) {
            is Act.Tap -> copy(ref = index(ref))
            is Act.LongPress -> copy(ref = index(ref))
            is Act.DragDrop -> copy(from = index(from), to = to?.let(::index))
            is Act.Type -> copy(ref = index(ref))
            is Act.Scroll -> copy(ref = ref?.let(::index))
            is Act.Place -> copy(ref = index(ref))
            is Act.Copy -> copy(ref = ref?.let(::index))
            is Act.Paste -> copy(ref = index(ref))
            else -> this
        }
    }

    /** A provider may preview a single step. The same gate and executor still own dispatch. */
    private inner class Preview(
        active: Request, private val view: ScreenView, private val apps: List<String>, private val key: ScreenKey,
        override val closer: CloserLook?, override val photo: MemoryPhoto?, override val sight: FileSight?
    ) : BrainProgress {
        /** Another once the newest words are sorted. */
        var active = active
            private set
        var sent: Decision? = null
        var deferredCommit: Act? = null
            private set
        var result: Done? = null
        private var announced = false
        private var received = false
        private fun current() = request === active && permit.active()
        override val said get() = active.owner
        override fun needs() = quickAsked?.needs()
        var links: List<java.net.URI>? = null
        override fun found(links: List<java.net.URI>) { this.links = links }
        override fun searching(active: Boolean) {
            searchingWeb = active
            if (active && !current()) { asking?.close(); return }
            onSearch(active)
            if (active) executor.progress(checkNotNull(TaskStep.WEB.words))
            onSay(if (active) TaskStep.WEB else TaskStep.Ended)
        }
        override fun note(note: String) {
            if (!announced && current()) {
                announced = true
                executor.progress(note)
            }
        }
        override fun first(step: Decision) {
            if (view.dark || parked || received || research?.collecting == true) return
            // From here on it is the planner's. Whoever comes first of the two has the request alone.
            synchronized(this@AgentLoop) { if (quickStep != null) return; thinking = null }
            if (step.effect == Effect.COMMIT) {
                received = true
                deferredCommit = step.act
                return
            }
            received = true
            sorting?.takeIf { it.active === active }?.let { active = usable(it) ?: return }
            if (!current() ||
                !AgentGate.early(view, apps, step) || (key to step.act.stable(view)) in attempts ||
                (key to step.act.reviewTarget(view)) in declined) return
            // Notes identifying a new investigation arrive after the first step.
            // Overlap only unchanged targets eligible under either policy.
            if (savedDetail(view, step.act, active)) return
            if (step.cite != null || step.research != null || executor.resolveTarget(view, apps, step, active.owner) != step ||
                research != null && (!PhoneResearch.readable(view) || Scrolling.needsPanel(view, step.act))) return
            if (!touches(active, step.act)) return
            sent = step
            // The step runs now, long before the answer is complete, so it is said now. Whether the request rests on a saved
            // personal fact is otherwise known only from the whole answer: this step is checked for one here.
            onSay(TaskStep.Doing(if (brain.taskMemory?.usesPersonalEvidence(step) == true) null else spoken(step, view, active)))
            val stands = stands(active, step.act, view)
            if (!stands) leaving(step.act)
            try {
                result = if (stands) Done.Changed(view) else executor.execute(active.goal, view, apps, step, active.owner, exact = true, current = ::current)
            } finally { onSay(TaskStep.Ended) }
        }
    }

    private fun spoken(step: Decision, view: ScreenView, active: Request) = SpokenStep.of(step, view, active.owner, research?.searched.orEmpty())

    /** Whatever acts on the screen ends the chance to repeat the move before it. */
    private fun leaving(act: Act) { if (act !is Act.Wait && !AgentWire.reads(act) && !offScreen(act)) actions.moves.starting() }

    /** Keeps a harmless move that is its request's first step. */
    private fun made(step: Decision, view: ScreenView, result: Done, active: Request, quiet: Boolean, again: Boolean = false) {
        val after = when (result) { is Done.Changed -> result.view; is Done.Unchanged -> result.view; is Done.Refused -> return }
        if (LastMove.repeatable(step) && (again || !acted)) actions.moves.made(step.act, view, after, active.owner, run, quiet, again)
    }

    /** A named step on the screen that is there now. A control that is still loading is waited for, up to 1.5 s. One found
     * by another name the planner gave counts once it has been the match for [SAME_MS], as the page may still be loading the
     * one with the first name. A final
     * action is never taken from here: the planner must have named its control on the screen it was shown. [swiped]: an
     * earlier step of the same answer moved the page. */
    private fun match(active: Request, shown: ScreenView, next: Decision, swiped: Boolean): Pair<ScreenView, DescribedTargets.Result> {
        val step = (next.act as Act.Later).step
        var view = shown
        var found = DescribedTargets.resolve(view, step)
        if (next.effect == Effect.COMMIT) return view to (found as? DescribedTargets.Result.Miss ?: DescribedTargets.Result.Miss(
            DescribedTargets.Why.FINAL, "A final step runs only on the screen it was planned on. Look at the newest screen and name it there."))
        val began = System.nanoTime()
        var until = began + 1_500_000_000L
        var other: ScreenItem? = null
        var since = 0L
        while (permit.active() && request === active &&
            (found as? DescribedTargets.Result.Miss)?.why.let { it == DescribedTargets.Why.NOT_FOUND || it == DescribedTargets.Why.OTHER_APP }) {
            val again = DescribedTargets.resolve(view, step, others = true) as? DescribedTargets.Result.Found
            val item = again?.let { DescribedTargets.used(view, it) }
            if (item == null || other?.let { DescribedTargets.same(it, item) } != true) since = System.nanoTime()
            other = item
            if (item != null && System.nanoTime() - since >= SAME_MS * 1_000_000) { found = again; break }
            // While the page has nothing on it yet, its controls cannot be missed.
            if (System.nanoTime() >= until && System.nanoTime() < began + PageLoad.LIMIT_MS * 1_000_000 && hands.empty(view, again = true)) until = System.nanoTime() + 300_000_000L
            // A match that has just appeared may finish its time.
            if (System.nanoTime() >= until && item == null || System.nanoTime() >= until + SAME_MS * 1_000_000) {
                // Says which controls came closest, or that several carry one of the names.
                if (again == null) found = DescribedTargets.resolve(view, step, others = true)
                break
            }
            Thread.sleep(100)
            view = look(quick = true) ?: break
            found = DescribedTargets.resolve(view, step)
        }
        // The control itself looks final although the plan did not say so, and the planner was not shown this very control on
        // this very page: it is asked again with the page in front of it, and marks the step itself. A swipe can bring up a
        // page with the same controls, such as the next photo, which only its picture tells apart.
        // One found by another name than the first is always asked again.
        val act = (found as? DescribedTargets.Result.Found)?.decision?.act
        val ref = act?.let(AgentGate::finalRef)
        val guessed = (found as? DescribedTargets.Result.Found)?.way == DescribedTargets.Way.OTHER_NAME
        if (act != null && ref != null && AgentGate.finalInPlan(view, act) && (guessed || swiped || !DescribedTargets.seen(view, step.from, ref)))
            return view to DescribedTargets.Result.Miss(DescribedTargets.Why.FINAL,
                "This step looks final, and its control or page is new, so it did not run. Look at the screen and decide there.")
        return view to found
    }

    /** The picture and the data of one question must show one screen. When something moved between the two, the controls are
     * read once more, and a difference means another look. Settled data whose picture is not there yet goes alone. After
     * [RELOOKS] looks the newest data goes, never with a picture of another moment. */
    private fun paired(first: ScreenView): ScreenView? {
        var view = first
        for (again in 1..RELOOKS) {
            // Asked once: each time the phone reads its windows anew, which costs time and can itself drop the picture.
            val pictured = view.picture != null
            val late = pictured && view.frame?.late == true
            val missed = !pictured && view.pictureBlock.let { it == null || it == PictureBlock.UNKNOWN }
            if (!late && !missed) return view
            // Data that goes alone carries no trace of the picture it missed, so nothing downstream waits for one.
            // A picture that could not be checked at that moment, on a page that is still the same, is asked for once more.
            if (hands.quickLook()?.let { AgentExecutor.sameScreen(view, it) } == true)
                return if (missed && view.picture == null) view.copy(image = null, frame = null) else view
            view = look() ?: return null
            if (!permit.active()) return view
        }
        return if (view.frame?.late == true) view.copy(image = null, frame = null, imageBlock = PictureBlock.UNKNOWN) else view
    }

    /** Whether [act] can lead to another page. */
    private fun leads(act: Act) = act is Act.OpenApp || act is Act.OpenSettings || act is Act.Request && act.screen || act is Act.Tap ||
        act is Act.TapAt || act is Act.Swipe || act is Act.Type || act is Act.Own || act == Act.Back

    /** Pages that stayed empty for the whole wait. They are not waited for again in this request. */
    private val bare = HashSet<String>()
    private fun ScreenView.shell() = app + items.joinToString { it.role + it.text }

    /** A page that has opened with nothing on it yet is looked at again here, not by a question to the planner ([PageLoad]). A page that
     * has something costs one check of what was read already. */
    private fun filled(active: Request, view: ScreenView): ScreenView? {
        if (view.shell() in bare || !hands.empty(view)) return view
        val began = System.nanoTime()
        fun ms() = (System.nanoTime() - began) / 1_000_000
        var reads = 0
        var there = 0L
        var rows = -1
        while (permit.active() && request === active && !held()) {
            if (ms() >= PageLoad.LIMIT_MS + (if (there > 0) PageLoad.REST_MS else 0)) break
            Thread.sleep(PageLoad.STEP_MS)
            // Now and then with a picture: what is drawn without a word for Accessibility is there too.
            val pictured = ++reads % 6 == 0
            val now = look(quick = !pictured) ?: return null
            if (hands.empty(now, again = true)) { there = 0L; continue }
            if (there == 0L) there = System.nanoTime()
            if (now.items.size == rows || (System.nanoTime() - there) / 1_000_000 >= PageLoad.REST_MS) break
            rows = now.items.size
        }
        if (there == 0L && request === active && !held()) bare += view.shell()
        onResearch("page_load ms=${ms()} filled=${there > 0}")
        if (!permit.active() || request !== active || held()) return view
        return look()
    }

    /** The settled screen, once it shows [evidence] or 1.5 s have passed, longer while the page has nothing on it yet. */
    private fun evident(active: Request, evidence: String): ScreenView? {
        val began = System.nanoTime()
        val until = began + 1_500_000_000L
        var fresh = look()
        while (fresh != null && !DescribedTargets.shows(fresh, evidence) &&
            (System.nanoTime() < until || System.nanoTime() < began + PageLoad.LIMIT_MS * 1_000_000 && hands.empty(fresh)) &&
            permit.active() && request === active) {
            Thread.sleep(150)
            fresh = look()
        }
        return fresh
    }

    /** The page after a move, once it stands as [LastMove.whole] wants it, or null. A web page may tell its new places late. */
    private fun standing(active: Request, act: Act, view: ScreenView, after: ScreenView, words: List<String>): ScreenView? {
        val asked = LastMove.photo(active.owner + words)
        val until = System.nanoTime() + PLACES_MS * 1_000_000
        var now: ScreenView? = after
        while (permit.active() && request === active) {
            if (now != null && LastMove.whole(act, view, now, asked)) return now
            if (System.nanoTime() >= until) return null
            Thread.sleep(60)
            now = hands.quickLook()
        }
        return null
    }

    /** The home screen or the opened app, once it is in front with its page read, or null when the phone cannot tell. */
    private fun arrived(active: Request, act: Act): ScreenView? {
        val until = System.nanoTime() + ARRIVE_MS * 1_000_000
        while (permit.active() && request === active) {
            val last = System.nanoTime() >= until
            (if (act is Act.OpenApp) inFront(active, act.name) else hands.atHome())?.takeIf { !it.unreadable }?.let { return it }
            if (last) break
            Thread.sleep(80)
        }
        return null
    }

    /** One look for the app [name]. What was opened before this run, its hands do not know. */
    private fun inFront(active: Request, name: String) = hands.opened(name) ?: if (active.early?.app == name) hands.quickLook()?.takeIf { ahead(active, name, it) } else null

    /** The app [name] was opened while the owner spoke, and it is in front now. */
    private fun ahead(active: Request, name: String, view: ScreenView?) = view != null && active.early?.app == name && view.appName == name && !view.otherInFront && !view.unreadable

    /** [act] as the first step would only open that app once more, which could throw away the page it shows. */
    private fun stands(active: Request, act: Act, view: ScreenView) = !acted && act is Act.OpenApp && ahead(active, act.name, view)

    /**
     * The screen after [act], which ran on [view], once the phone itself can tell that the step did what it was meant to. Null when
     * it cannot. Only these steps qualify: what a tap, Back, a typed text or an opened page should lead to only the planner knows.
     * [words]: what the planner said of the step.
     */
    private fun proved(active: Request, act: Act, view: ScreenView, words: List<String>): ScreenView? = when {
        act is Act.Scroll || act is Act.ScrollBy -> look(quick = true)?.let { standing(active, act, view, it, words) }
        act == Act.Home || act is Act.OpenApp -> arrived(active, act)
        else -> null
    }

    /** The app [name] once it is in front, or null after [LaunchCheck.LIMIT], on Stop and on new words. */
    private fun opened(active: Request, name: String): ScreenView? {
        val until = System.nanoTime() + LaunchCheck.LIMIT * 1_000_000
        while (permit.active() && request === active) {
            val last = System.nanoTime() >= until
            inFront(active, name)?.let { return it }
            if (last) break
            Thread.sleep(80)
        }
        return null
    }

    private fun awaitSpeech(): Boolean {
        while (held()) {
            // The owner is speaking: their time does not count.
            if (!permit.renewAgent()) return false
            Thread.sleep(25)
        }
        return true
    }

    /** Null also when a shortcut begins ([begins]). */
    private fun look(quick: Boolean = false, begins: ((ReadPage) -> Boolean)? = null): ScreenView? {
        if (!awaitSpeech()) return null
        repeat(2) { attempt ->
            if (!permit.active()) return null
            if (attempt > 0) executor.progress("Looking again")
            val view = try {
                if (quick) hands.quickLook() else if (begins != null) hands.observe(begins) else hands.observe()
            } catch (_: java.io.IOException) { null }
            if (view != null || ahead != null) {
                return view
            }
        }
        return null
    }

    // Retry only a decision, never an operation. Access, configuration, a refused key
    // and a used-up credit are terminal.
    private fun retryAnswer(problem: Exception) {
        testProblem?.invoke(problem)
        if (problem is Blocked && !problem.retryable || problem is InterruptedException ||
            problem is java.util.concurrent.CancellationException || problem is SecurityException) throw problem
        if (++retries > 2 || decisions >= decisionLimit)
            throw Blocked("I couldn’t get a usable answer after trying again.",
                if (problem is java.io.IOException || problem is Blocked && problem.kind == FeedbackKind.NETWORK)
                    FeedbackKind.NETWORK else FeedbackKind.FAILED)
        executor.progress("Trying again")
    }

    /** What the loop does after a research step: start the round again on [view], end the run, or carry out the step. */
    private sealed interface AfterResearch
    private class Again(val view: ScreenView) : AfterResearch
    private class End(val result: AgentResult) : AfterResearch
    private class GoOn(val checkedTarget: Decision?) : AfterResearch

    // ---- The small online model beside the planner.
    @Volatile private var quickAsked = quick
    /** Its move was tried for this request. Once is enough: if it does not run, the planner has it. */
    @Volatile private var moveTried: Request? = null
    /** What the planner is asked about, as long as no step of its answer is there. */
    private class Thinking(val active: Request, val view: ScreenView, val apps: List<String>)
    @Volatile private var thinking: Thinking? = null
    /** A move that came while the planner was thinking. Its question is given up, and the move is made on the very view it was found on. */
    private class QuickStep(val on: Thinking, val step: Decision)
    @Volatile private var quickStep: QuickStep? = null

    /** What it chose as a step that passes every check of [LocalMoves], or null. */
    private fun quickMove(active: Request, view: ScreenView, apps: List<String>): Decision? {
        if (view.dark || shortcutTried) return null
        return wish(active, apps).chosen(view)
    }

    /** The answer of the decision model counts once, for a fresh plain wish. "Next" and "once more" go on from the last move, and only when the request
     * before this one made it. */
    private fun wish(active: Request, apps: List<String>) = Wish(active.goal, active.owner,
        app = active.relation == null && active.unsorted.isEmpty() && active.owner.first() == active.goal,
        whole = whole(active) && active.from == decisions, settled = active.settled,
        quick = quickAsked?.answer?.takeUnless { held() || moveTried === active || !movable(active) ||
            it.usable in setOf("next", "repeat") && actions.moves.get()?.let { last -> !LocalMoves.follows(active.goal, last.words) } == true },
        apps, actions, hands)

    /** Its answer is in, on its own thread, or the planner is about to be asked. */
    private fun quickCame() {
        val now = thinking ?: return
        if (held()) return
        val step = quickMove(now.active, now.view, now.apps) ?: return
        synchronized(this) {
            // A step of the planner has begun, its answer is in, or new words came: then it is too late.
            if (thinking !== now || request !== now.active || asking?.active() != true || !permit.active()) return
            quickStep = QuickStep(now, step)
            thinking = null
            asking?.close()
        }
    }

    /** The move that ended the question about [view], once. */
    private fun quickTaken(active: Request, view: ScreenView): Direct? {
        val taken = quickStep ?: return null
        quickStep = null
        moveTried = active
        if (taken.on.active !== active || taken.on.view !== view || view.dark || acted || held()) return null
        onResearch("quick=${quickAsked?.answer?.move} while_thinking=true")
        return Direct(step = taken.step, own = true)
    }

    /** What the phone does on [view] without the planner. */
    private fun direct(active: Request, view: ScreenView, apps: List<String>): Direct? {
        if (view.dark || acted || shortcutTried || active.early?.missing == true) return null
        val wish = wish(active, apps)
        val found = wish.on(view)
        if (found == null && wish.playback || found?.quick == true) moveTried = active
        if (found?.quick == true) onResearch("quick=${quickAsked?.answer?.move} while_thinking=false")
        return found
    }

    // ---- A shortcut on the page as it was read, while its picture is still on the way.
    /** One was handed to the phone for these words. Whatever came of it, the phone makes no other: a volume that sounds no louder was set all the same. */
    private var shortcutTried = false
    /** What the look before ended with: a page that only [Hands.move] can use, and the move found on it. */
    private var ahead: Pair<ReadPage, ReadPage.Move>? = null

    /** The patterns are tried on each reading at once, and once more when the decision model has answered. What none of them takes gets the picture
     * as always: it is being taken meanwhile. */
    private fun begins(active: Request, apps: List<String>): (ReadPage) -> Boolean {
        var tried: Pair<ReadPage, Any?>? = null
        return { page ->
            val answer = quickAsked?.answer
            if (ahead == null && (tried?.first !== page || tried?.second !== answer) && !held() && request === active && active.incoming.isEmpty()) {
                tried = page to answer
                ahead = page.move(wish(active, apps))?.let { page to it }
            }
            ahead != null
        }
    }

    /** The first look of a request, or its end. A move is made once at most: when it does not end the request, the planner has it, on a full look and
     * with what the phone says of the move. An app that was opened early, a move made once more and an answer to a question keep to the full look from the start. */
    private fun firstLook(active: Request, apps: List<String>): AfterResearch {
        val free = repeating == null && active.early == null && history.isEmpty() && !acted && toldPrivate == null
        val view = look(quick = repeating != null, if (free) begins(active, apps) else null)
        val (page, move) = ahead ?: return view?.let(::Again) ?: End(unavailable())
        ahead = null
        return End(shortcut(active, page, move) ?: return look()?.let(::Again) ?: End(unavailable()))
    }

    /** Makes [move]. Null: the request goes on, with a look of its own. Nothing here knows what stands on the page. */
    private fun shortcut(active: Request, page: ReadPage, move: ReadPage.Move): AgentResult? {
        val act = move.step.act
        if (held() || !touches(active, act)) return null
        onSay(TaskStep.Ending)
        val moved = executor.move(page, move, active.owner) { request === active }
        onSay(TaskStep.Ended)
        if (moved === Moved.NOT) return null
        shortcutTried = true
        decisions++
        synchronized(this) { sorting = null }
        if (move.quick) onResearch("quick=${quickAsked?.answer?.move} while_thinking=false")
        leaving(act)
        if (!moved.refused) {
            acted = true
            visibleMoves = if (act is Act.Own) act.move.shows else AgentWire.navigation(act) || act is Act.Zoom
            SessionThread.step(act, null)?.let(onAct)
            moved.kept(actions.moves, active.owner, run)
        }
        // The screen is dark after a lock, so the permit is over too.
        if (!permit.active() && act != Act.Lock) return stopped()
        if (moved.end != null && (act == Act.Lock || closing(active)))
            return end(moved.end.state, moved.end.words, moved.end.kind).let { if (moved.end.quiet == null) it else it.copy(quiet = moved.end.quiet) }
        if (moved.refused) work?.failed("${SessionThread.step(act, null) ?: act::class.simpleName}: ${moved.report.take(80)}")
        else if (moved.report.isNotEmpty()) progress = moved.report.take(200)
        val told = moved.report.ifEmpty { "The step was made." }
        history += Turn(move.told, if (request !== active) "$told The owner said more meanwhile. Look again."
            else if (moved.refused) told else "$told The phone cannot tell what came of it. Check the screen before you repeat it.")
        onResearch("move=handed_over")
        return null
    }

    /** One fresh plain wish that a model may read as a move. */
    private fun movable(active: Request) = whole(active) && active.early?.missing != true && !LocalMoves.onlyMore(active.goal) && active.settled && active.relation == null && active.unsorted.isEmpty() &&
        question == null && research?.collecting != true && active.exchange.clarification() == null && LocalMoves.plain(LocalMoves.said(active.goal))

    /** The planner was already told to name the list to scroll. For one [loop] at a time. */
    private var blockedScroll = false

    /** One planner answer during research: evidence, a lookup or the answer. Never a final action.
     * [sent]: the first step, when it already ran while the answer was still arriving. */
    private fun researchStep(research: PhoneResearch, active: Request, batch: Decision, view: ScreenView, apps: List<String>,
                             speech: Long, sent: Decision?): AfterResearch {
        if (request !== active) return Again(view)
        // A plain Finish still uses the active investigation.
        // It may be the last look at evidence without any explicit refs.
        val selection = batch.research ?: PhoneResearch.Selection("collect", "", emptyList())
        val changingSource = selection.mode == "collect" && batch.act is Act.OpenApp &&
            (research.collecting || selection.refs.isNotEmpty())
        if (selection.mode == "show") {
            if (batch.act !is Act.Finish || batch.effect != Effect.NONE || acted ||
                selection.refs.isNotEmpty() || selection.source.isNotEmpty()) return End(unverified())
            if (!permit.active()) return End(stopped())
            if (held() || speech != speechStarts()) return Again(view)
            val fresh = look() ?: return End(unavailable())
            if (!permit.active()) return End(stopped())
            if (request !== active || held() || speech != speechStarts()) return Again(view)
            if (!PhoneResearch.readable(fresh)) return End(unverified())
            val card = research.showAnswer() ?: return End(unverified())
            return End(end(AgentState.FINISH, "Here’s the answer.", FeedbackKind.AGENT_VISIBLE)
                .copy(detail = card, quiet = true))
        }
        val recall = selection.mode == "recall"
        if (recall && (batch.act !is Act.Finish || acted)) return End(unverified())
        // A collect tap must clear both the original and every replacement
        // before it can change the evidence or extend the allowance.
        fun resolveResearchTarget(): Decision? =
            if (sent != null) batch else executor.resolveTarget(view, apps, batch, active.owner)
        val collectTap = selection.mode == "collect" && batch.act is Act.Tap
        var checkedTarget = if (collectTap) resolveResearchTarget() else null
        val refusedTap = collectTap && checkedTarget == null
        if (!permit.active()) return End(stopped())
        if (request !== active) return Again(view)
        val requested = (batch.act as? Act.Research)?.picture
        fun refusePicture(reason: String) {
            history += Turn(batch, "$reason No search was sent.")
            keep(batch)
        }
        if (requested != null) {
            val refusal = if (requested.area != null && !takeCloserAttempt()) CloserLook.LIMIT
                else requested.refusal(view)
            if (refusal != null) {
                refusePicture(refusal)
                return Again(look() ?: return End(unavailable()))
            }
        }
        if (!recall) {
            if (selection.refs.isNotEmpty() && !PhoneResearch.readable(view)) {
                onResearch("rejected=protected_screen decision=$decisions")
                return End(unverified())
            }
            try {
                research.observe(view, selection, decisions, retain = !refusedTap && PhoneResearch.readable(view), act = batch.act)
                onResearch("mode=${selection.mode} sources=${research.sourceCount} decision=$decisions limit=$decisionLimit")
            } catch (bad: PhoneResearch.Rejected) {
                onResearch("rejected=${bad.reason} sources=${research.sourceCount} decision=$decisions")
                // The clipped label can still identify a detail link. Its text never
                // enters evidence. The tap still goes through every normal gate below.
                val tap = batch.act as? Act.Tap
                val openDetails = bad.reason == "incomplete" && tap != null && tap.ref in selection.refs &&
                    tap.ref in view.cut && view.items.any { it.ref == tap.ref && it.tappable && it.enabled &&
                        !it.editable && !it.overlay && !it.secret && it.deviceLabel == null }
                // A streamed preview may already have run. Account for its actual
                // result below instead of retrying a dispatched operation.
                if (sent == null && !openDetails) {
                    retryAnswer(bad)
                    return Again(look() ?: return End(unavailable()))
                }
            }
        }
        if (batch.act is Act.Lookup) {
            // A web question has nothing to do with the page in front, so a private or unreadable one does not stop it. Evidence and a
            // picture of such a page were refused above.
            if (selection.mode != "collect" || batch.effect != Effect.NONE)
                return End(unverified())
            fun current() = request === active && !held() && speech == speechStarts()
            if (!current()) return Again(view)
            val activity = batch.act.engine.progress ?: batch.note
            executor.progress(activity)
            onSay(TaskStep.Doing(spoken(batch, view, active) ?: batch.act.engine.progress))
            onSourceChange(activity)
            val picture = requested?.capture(hands, view)
            if (requested != null) {
                if (!permit.active()) return End(stopped())
                if (!current() || picture == null) {
                    if (current()) refusePicture(ResearchPicture.UNAVAILABLE)
                    return Again(look() ?: return End(unavailable()))
                }
            }
            onLookup(batch.note)
            val early = if (batch.act.answer && batch.act.detailed) PhoneResearch.FirstLine(::current) else null
            val status = try {
                synchronized(this) { if (request !== active) return Again(view); researching = true }
                directAnswer = early
                research.lookup(batch.act, decisions, permit, picture, early, ::current)
            } catch (_: ResearchPicture.Unavailable) {
                if (!permit.active()) return End(stopped())
                if (!current()) return Again(view)
                if (early?.sent != null) return End(end(AgentState.UNVERIFIED, ResearchPicture.UNAVAILABLE))
                refusePicture(ResearchPicture.UNAVAILABLE)
                return Again(look() ?: return End(unavailable()))
            } finally {
                directAnswer = null
                synchronized(this) { researching = false }
                onSay(TaskStep.Ended)
            }
            if (!permit.active()) return End(stopped())
            if (!current()) return Again(view)
            if (!research.hasAnswer) {
                if (early?.sent != null) return End(end(AgentState.UNVERIFIED, status))
                if (batch.act is Act.FindPictures) savedPhoto = research.sheet()
                history += Turn(batch, status)
                keep(batch)
                return Again(look() ?: return End(unavailable()))
            }
        }
        if (changingSource && !held() && speech == speechStarts()) onSourceChange(batch.note)
        // One nudge to name the list when several could scroll. After that the planner's choice runs.
        if (!blockedScroll && sent == null && Scrolling.needsPanel(view, batch.act)) {
            onResearch("blocked=scroll_panel decision=$decisions")
            blockedScroll = true
            history += Turn(batch, "No gesture sent. Several lists can scroll here. Use Scroll with the list ref covering the content you want.")
            keep(batch)
            return Again(look() ?: return End(unavailable()))
        }
        blockedScroll = false
        // Neither a denied child nor a denied enclosing row can lend
        // its permission to the other. Keep the ordinary replan path.
        if (!collectTap) checkedTarget = resolveResearchTarget()
        if (batch.act is Act.Finish || batch.act is Act.Lookup) {
            if (batch.effect != Effect.NONE) return End(unverified())
            val finish = batch.act as? Act.Finish
            look() ?: return End(unavailable())
            if (!permit.active()) return End(stopped())
            if (request !== active || held() || speech != speechStarts()) return Again(view)
            val result = research.answer(finish, recall)
                ?: return End(end(AgentState.UNVERIFIED, "I couldn’t deliver the answer."))
            return End(end(AgentState.FINISH, result, FeedbackKind.AGENT_VISIBLE)
                .copy(spoken = result, quiet = false, endCall = finish?.endCall == true,
                    fullAnswer = if (batch.act is Act.Lookup) research.released?.card?.text else null))
        }
        return GoOn(checkedTarget)
    }

    private fun loop(): AgentResult {
        if (!permit.renewAgent()) return stopped()
        val apps = hands.apps()
        if (!permit.active()) return stopped()
        if (approval?.personal?.people?.isNotEmpty() == true && !awaitSpeech()) return stopped()
        // Short words may only ask for the move before them once more. A direct command is never held up by that.
        val opening = request
        val said = LocalMoves.said(opening.goal)
        val move = actions.moves.get()?.takeIf { LocalMoves.follows(opening.goal, it.words) && liveRouter != null && decisions == 0 && opening.version == 0 && opening.incoming.isEmpty() &&
            opening.owner == listOf(opening.goal) && said.length <= LastMove.MOST && research?.collecting != true &&
            // A bare "next" also reads as a scroll down there, but only words that name the scroll run without the planner.
            (Reflexes.scrollOnly(said) == null || "scroll" !in Route.words(said).split(' ')) && Reflexes.appShortcut(said) == null }
        if (move != null) {
            val known = actions.moves.known(said)
            val sorter = Sorting(opening, null, listOf(said), move, known)
            synchronized(this) { if (request === opening) sorting = sorter }
            sorter.begin(known)
            if (known) resolve(sorter)
        }
        // An app that is still on its way since the owner spoke is waited for like one that this run opened. On the page before it, it would be opened again.
        request.early?.takeIf { it.coming && decisions == 0 }?.let { it.missing = opened(request, it.app) == null }
        val first = request
        val before = decisions
        var view = when (val seen = firstLook(first, apps)) { is Again -> seen.view; is End -> return seen.result; is GoOn -> return unavailable() }
        // Words that came while a shortcut ran are new to it.
        var prior = if (decisions == before) request else first
        // The last step and the screen it ran on, to check an ending that was planned with it.
        var ran: Pair<Act, ScreenView>? = null
        // A step since the last question changed something or could not be checked by the phone: an ending that names no text
        // then waits for the planner.
        var unproved = false
        blockedScroll = false
        var closer: CloserLook? = null
        var closerSpeech = 0L
        val planned = ArrayDeque<Decision>()
        var callSpeech = 0L
        // A step since the last question moved the page under the planner's plan.
        var swiped = false
        // The last step can have opened a page that is still empty.
        var led = false
        // A step that was made and is not among the steps yet. New words can end the turn before it is.
        var loose: Turn? = null
        // How often a drawing was refused because the page moved meanwhile.
        var moved = 0
        // What was said of new words behind a step's result. Only the newest of it stands there.
        val told = linkedSetOf<String>()
        // Pending steps a touch, refusal, gate, correction or new-screen check drops are never run.
        fun clearPlanned() = planned.clear()
        while (permit.renewAgent()) {
            loose?.let { history += it }
            loose = null
            if (!awaitSpeech()) return stopped()
            var active = request
            if (active.incoming.isNotEmpty()) {
                clearPlanned()
                sort(active)?.let { return it }
                continue
            }
            // Sorted already, and the planner's answer to all the words is not wanted.
            sorting?.takeIf { it.active === active && it.told && it.get() !in USABLE }?.let { sorter ->
                resolve(sorter)?.let { return it }
                if (request !== active) continue
            }
            corrected(active)
            if (active !== prior && active === relook) {
                // No new words. The phone has another state, so what was planned is dropped and what is known stays.
                prior = active
                closer = null
                clearPlanned()
                view = look() ?: return unavailable()
                continue
            }
            if (active !== prior) {
                prior = active
                closer = null
                clearPlanned()
                attempts.clear()
                declined.clear()
                acted = false
                shortcutTried = false
                refusedFinal = null
                progress = "No result was verified."
                visits.clear()
                tried.clear()
                repeats = 0
                val last = history.lastOrNull()
                history.clear()
                val more = if (active.relation == LiveFollowUp.Intent.CONTINUE)
                    "Continue the unfinished task with the additional words. Check what is already done."
                    else if (active.unsorted.isNotEmpty()) "The owner said more. Check what is already done and follow the newest words."
                    else "Owner changed the request. Replan from the new words."
                // What the step did still holds, such as a text that stands in the chat. The planner's connection was cut with its question, so
                // nobody else tells it.
                if (last != null) history += last.copy(result = "${told.fold(last.result) { all, one -> all.removeSuffix(" $one") }} $more").also { told += more }
                view = (if (hands.current(view)) view else look(quick = repeating != null)) ?: return unavailable()
                if (!permit.active()) return stopped()
            }
            val repeat = repeating
            repeating = null
            val again = repeat?.let { actions.moves.on(view) }
            if (repeat != null && again == null) {
                // Not surely the same page any more: the planner decides, with the words.
                onResearch("repeat=planner")
                view = look() ?: return unavailable()
                continue
            }
            // Values never enter a ScreenView. Only a direct request for this specific item
            // can produce local marks, and only while the same Settings page is still there.
            val identifier = active.owner.lastOrNull()?.let(DeviceIdentifiers::requested)
            if (identifier != null && DeviceIdentifiers.marks(view, identifier).isNotEmpty()) {
                sorting?.let { sorter -> if (sorter.before != null) { resolve(sorter)?.let { return it }; continue } }
                val latest = look(quick = true) ?: return unverified()
                if (!permit.active()) return stopped()
                if (request !== active) continue
                if (!Hands.sameApproval(view, latest)) return unverified()
                return end(AgentState.FINISH, "I marked the $identifier on this phone.", FeedbackKind.AGENT_POINT)
                    .copy(points = DeviceIdentifiers.marks(latest, identifier), seen = latest.copy(image = null, frame = null))
            }
            if (planned.isEmpty() && decisions >= decisionLimit) return end(AgentState.FAILED, "Reached $decisionLimit decisions. $progress")
            // Only the planner needs a picture. On a page that never rests, waiting for one cost a plain "go home" 3 s.
            var direct = quickTaken(active, view).takeIf { again == null }
            if (again == null && direct == null && view.frame != null) direct = direct(active, view, apps)
            if (again == null && direct == null) {
                // An enlarged area belongs to the very picture it was cut from, so that view is asked about as it is.
                if (planned.isEmpty() && closer?.takeIf { closerSpeech == speechStarts() && it.matches(view) } == null) {
                    if (led) {
                        led = false
                        view = filled(active, view) ?: return unavailable()
                        if (!permit.active()) return stopped()
                        if (request !== active || held()) continue
                    }
                    view = paired(view) ?: return unavailable()
                    if (!permit.active()) return stopped()
                }
                direct = direct(active, view, apps)
            }
            val appChoice = direct?.app
            val directScroll = direct?.scroll
            val navigation = direct?.step
            val own = navigation.takeIf { direct?.own == true }
            val scrollOnly = if (whole(active) && !acted && !LocalMoves.onlyMore(active.goal)) Reflexes.scrollOnly(LocalMoves.said(active.goal)) else null
            val speech = speechStarts()
            if (held()) continue
            // A contact call still belongs to the words before the lookup, even while a correction is being transcribed.
            if (planned.firstOrNull()?.effect == Effect.COMMIT && callSpeech != speech) {
                clearPlanned()
                continue
            }
            val notice = PrivateScreens.notice(view)
            if (notice != toldPrivate) {
                toldPrivate = notice
                // Before the next step is planned, so the warning is up first.
                if (notice != null) progress = notice.words
                val told = onPrivate
                if (told != null) told(notice) else if (notice != null) executor.progress(notice.words)
            }
            val key = view.key()
            val before = history.lastOrNull()
            // A memory update or a text for the chat does not try to change the screen. It should not trigger a repeated-screen warning.
            val seen = if (history.lastOrNull()?.decision?.act.let { it is Act.Remember || it is Act.Forget || it is Act.SeePhoto || it is Act.ReadFile || it is Act.ReadText || it is Act.PutInChat || it is Act.ShowPictures || it is Act.Draw }) 1
                else visits.getOrDefault(key, 0) + if (planned.isEmpty()) 1 else 0
            visits[key] = seen
            work?.seen(view)
            // The planner is told how often it has seen this screen and decides. Only [MAX_REPEATS] or the decision limit ends a run.
            // Never after an operation that does not try to change the screen (a contact lookup, a notification read,
            // a system control, a request that opens no screen): its result is the answer, not a failed attempt.
            // The dark phone is no failed attempt either: its note says what works.
            if (planned.isEmpty() && seen > 1 && !view.dark && history.isNotEmpty() && history.last().decision.act.let { it !is Act.Finish && it !is Act.Point && it !is Act.Lookup && it !is Act.LookCloser && !offScreen(it) }) {
                val last = history.removeAt(history.lastIndex)
                history += last.copy(result = last.result + " Screen seen $seen times. Try another way.")
            }
            val continuing = planned.isNotEmpty()
            var fromPlan = false
            var early: Done? = null
            var pointing: Decision? = null
            var contactCall: Decision? = null
            // Done here and now, so what the words may repeat no longer matters.
            if (directScroll != null || navigation != null || appChoice != null) synchronized(this) { sorting = null }
            val proposed = if (again != null) {
                decisions++
                Decision(again, "Once more")
            } else if (directScroll != null) {
                decisions++
                Decision(Act.Scroll(null, directScroll), "Scrolling")
            } else if (navigation != null) {
                // Direct navigation stays local, including its result.
                decisions++
                session() // Settles which entries of the conversation belong to its fixed part, as a question to the planner does.
                navigation
            } else if (appChoice != null) {
                decisions++
                val open = appChoice.selected?.let { Act.OpenApp(it) } ?: Act.Ask(appChoice.question)
                Decision(open, "Choosing an app")
            } else if (continuing) {
                val next = planned.removeFirst()
                // A step that names no control, such as a scroll or reading the page, finds nothing to wait for on a page that is still empty.
                if (led && next.act is Act.Later && next.act.step.op in setOf("Scroll", "ScrollBy", "ReadText")) {
                    view = filled(active, view) ?: return unavailable()
                    if (!permit.active()) return stopped()
                    if (request !== active) { plans.cancelled++; continue }
                }
                led = false
                if (next.act is Act.Later) {
                    val began = System.nanoTime()
                    val (now, found) = match(active, view, next, swiped)
                    val waited = (System.nanoTime() - began) / 1_000_000
                    if (!permit.active()) return stopped()
                    if (request !== active) { plans.cancelled++; continue }
                    if (found is DescribedTargets.Result.Miss) {
                        plans.mismatches++
                        if (found.why in setOf(DescribedTargets.Why.NOT_FOUND, DescribedTargets.Why.SEVERAL)) plans.sought(AppMaps.of(now), found = false)
                        onPlanMove("named step dropped: ${found.why.name.lowercase()}, ${waited} ms")
                        clearPlanned()
                        history += Turn(next, found.note)
                        view = look() ?: return unavailable()
                        continue
                    }
                    view = now
                    fromPlan = true
                    val way = (found as DescribedTargets.Result.Found).way
                    if (way != DescribedTargets.Way.NONE) plans.sought(AppMaps.of(now), found = true)
                    onPlanMove("named step found: ${way.name.lowercase()}, ${waited} ms")
                    found.decision
                } else next
            } else {
                // While the planner thinks nothing runs, however the last step came to its end.
                onSay(TaskStep.Ended)
                val preview = Preview(active, view, apps, key,
                    closer?.takeIf { closerSpeech == speech && it.matches(view) }, savedPhoto, sight)
                closer = null
                swiped = false
                unproved = false
                val call = permit.child()
                val about = Thinking(active, view, apps).takeIf { !acted }
                var asked = 0L
                fun dropped() = onDropped((System.nanoTime() - asked) / 1_000_000)
                val batch = try {
                    synchronized(this) {
                        if (request !== active || sorting?.let { it.told && it.get() !in USABLE } == true) null else call.also { asking = it; thinking = about }
                    } ?: continue
                    // It may have come since the page was looked at.
                    quickCame()
                    if (quickStep != null) { visits[key] = seen - 1; continue }
                    decisions++
                    asked = System.nanoTime()
                    bound { brain.next(plannerGoal(active), plannerView(view.copy(thread = session())), recent(), apps, call, run, preview) }
                        .also { plans.called((System.nanoTime() - asked) / 1_000_000); recalled = null; savedPhoto = null; sight = null; retries = 0 }
                } catch (failure: Exception) {
                    if (!permit.active()) return stopped()
                    // A move came first. Nothing of the planner's answer has begun, and nothing of it is used.
                    if (quickStep != null) { dropped(); visits[key] = seen - 1; continue }
                    if (preview.sent == null && !call.active()) {
                        // New words, or what they turned out to mean, ended the question. Nothing it could say would be used.
                        if (request !== preview.active || sorting != null) dropped()
                        if (request !== preview.active) continue
                        val sorter = sorting ?: return stopped()
                        resolve(sorter)?.let { return it }
                        continue
                    }
                    if (failure is MissedPicture) {
                        // Nothing was asked: neither a decision nor a visit of this screen. Look again, then ask.
                        decisions--
                        visits[key] = seen - 1
                        if (before != null) history[history.lastIndex] = before
                        view = look() ?: return unavailable()
                        continue
                    }
                    if (preview.sent == null) {
                        retryAnswer(failure)
                        view = look() ?: return unavailable()
                        continue
                    }
                    null
                } finally { synchronized(this) { asking = null; thinking = null } }
                if (!permit.active()) return stopped()
                if (quickStep != null) { dropped(); visits[key] = seen - 1; continue }
                // It has answered, so the request is the planner's from here on.
                moveTried = active
                // Closed by neither new words nor their sorting: somebody stopped it.
                if (!call.active() && request === preview.active && sorting == null) return stopped()
                val sent = preview.sent
                if (preview.active !== active) { active = preview.active; prior = active }
                if (request === active) sorting?.let { sorter ->
                    val stands = bound { usable(sorter) }
                    if (stands == null) {
                        if (!permit.active()) return stopped()
                        if (sent == null) dropped()
                        resolve(sorter)?.let { return it }
                        continue
                    }
                    active = stands
                    prior = stands
                }
                // Hands refused the early page because it would discard an edit: hand over, whatever the rest of the
                // response did. A correction that replaced the request goes on as before.
                if (sent != null && request === active && sent.act is Act.OpenSettings &&
                    (preview.result as? Done.Refused)?.reason == AgentGate.OPEN_OVER_EDIT)
                    return end(AgentState.COMMIT, AgentGate.OPEN_OVER_EDIT, FeedbackKind.AGENT_HANDOVER)
                if (sent != null && (batch == null || sent != batch.copy(following = emptyList(), notes = "", research = null))) {
                    if (batch?.withActionFinish() == true) onActionFinish("finish dropped: preview mismatch")
                    // A disconnected stream or contradictory tail cannot undo the early step.
                    // Record it before looking again. Never dispatch it a second time.
                    preview.result?.let { made(sent, view, it, active, quiet = false) }
                    attempts[key to sent.act.stable(view)] = 1
                    history += Turn(sent.copy(notes = notes),
                        "The first step was dispatched. The remaining response was invalid. Check now, do not repeat.")
                    if (request !== active) continue
                    val after = look() ?: return unavailable()
                    view = after
                    continue
                }
                checkNotNull(batch)
                preview.links?.let { links ->
                    val text = (batch.act as? Act.Finish)?.summary ?: batch.notes
                    if (text.isNotBlank()) research?.found(text, links)
                }
                // A contradictory tail cannot downgrade a deferred action to navigation.
                if (preview.deferredCommit != null &&
                    (batch.effect != Effect.COMMIT || batch.act != preview.deferredCommit)) return unverified()
                // Dark or locked. Whatever the step is and whatever its reason, the phone does nothing.
                if (if (view.chat) !ChatScreen.allows(batch.act) else (view.dark || parked) && !CallScreen.allows(batch.act)) {
                    onResearch("dark=refused decision=$decisions")
                    if (++refusals >= DARK_REFUSALS)
                        return end(AgentState.FAILED, if (view.chat) ChatScreen.REFUSED else if (parked) CallScreen.STOPPED else CallScreen.REFUSED, FeedbackKind.AGENT_FAILED)
                    history += Turn(batch.copy(following = emptyList(), notes = ""),
                        if (view.chat) ChatScreen.NOT_DONE else if (parked) CallScreen.PARKED else CallScreen.NOT_DONE)
                    keep(batch)
                    view = look() ?: return unavailable()
                    continue
                }
                if (batch.act is Act.PutInChat) {
                    if (sent != null || batch.effect == Effect.COMMIT) return unverified()
                    if (!permit.active() || request !== active || held() || speech != speechStarts()) continue
                    val words = if (batch.act.whole) research?.whole() else batch.act.text
                    val done = batch.copy(following = emptyList(), notes = "")
                    if (words == null) {
                        history += Turn(done, "Nothing was written: there is no researched answer to copy. Write the text yourself, with whole false.")
                        keep(batch)
                        view = look() ?: return unavailable()
                        continue
                    }
                    executor.progress(batch.note)
                    // The owner sees nothing of it now, so the outcome is always said.
                    memoryStep = true
                    if (putInChat?.invoke(words) != true) return end(AgentState.FAILED, NOT_IN_CHAT, FeedbackKind.AGENT_FAILED)
                    history += Turn(done, "Written in the chat and stored. Never write it again.")
                    keep(batch)
                    view = look() ?: return unavailable()
                    val ending = batch.following.singleOrNull()?.act as? Act.Finish ?: continue
                    finish(active, view, ending)?.let { return it }
                    continue
                }
                if (batch.act is Act.ShowPictures) {
                    if (sent != null || batch.effect == Effect.COMMIT) return unverified()
                    if (!permit.active() || request !== active || held() || speech != speechStarts()) continue
                    val chosen = research?.pictures(batch.act.numbers) { permit.active() && request === active }.orEmpty()
                    if (!permit.active()) return stopped()
                    if (request !== active || held() || speech != speechStarts()) continue
                    val done = batch.copy(following = emptyList(), notes = "")
                    if (chosen.isEmpty()) {
                        history += Turn(done, "Nothing was shown: there is no found picture with such a number. Use FindPictures first, or say what is missing.")
                        keep(batch)
                        view = look() ?: return unavailable()
                        continue
                    }
                    // In the chat they are the answer.
                    if (view.chat) return end(AgentState.FINISH, batch.act.text, FeedbackKind.AGENT_VISIBLE)
                        .copy(spoken = batch.act.text, quiet = false, pictures = chosen)
                    executor.progress(batch.note)
                    memoryStep = true
                    val put = putPictures ?: return end(AgentState.FAILED, NOT_IN_CHAT, FeedbackKind.AGENT_FAILED)
                    put(batch.act.text, chosen)?.let { return end(AgentState.FAILED, it, FeedbackKind.AGENT_FAILED) }
                    history += Turn(done, "In the chat and stored: ${chosen.size}. Never put them there again.")
                    keep(batch)
                    view = look() ?: return unavailable()
                    val ending = batch.following.singleOrNull()?.act as? Act.Finish ?: continue
                    finish(active, view, ending)?.let { return it }
                    continue
                }
                if (batch.act is Act.Draw) {
                    if (sent != null || batch.effect == Effect.COMMIT) return unverified()
                    if (!permit.active() || request !== active || held() || speech != speechStarts()) continue
                    executor.progress(batch.note)
                    val (done, told) = draw?.invoke(batch.act, view) { request === active } ?: (false to Drawing.PRIVATE)
                    if (!permit.active()) return stopped()
                    // Once it can be a touch. A map that somebody goes on moving would be asked about for ever.
                    if (request === active && told.startsWith(Drawing.MOVED) && ++moved > 1) return end(AgentState.FAILED, Drawing.MOVING, FeedbackKind.AGENT_FAILED)
                    history += Turn(batch.copy(following = emptyList(), notes = ""), told)
                    keep(batch)
                    view = look() ?: return unavailable()
                    val ending = batch.following.singleOrNull()?.act as? Act.Finish
                    if (done && ending != null) finish(active, view, ending, observed = view)?.let { return it }
                    continue
                }
                if (batch.act is Act.Recall) {
                    if (sent != null || batch.effect != Effect.NONE || batch.following.isNotEmpty()) return unverified()
                    if (!permit.active() || request !== active || held() || speech != speechStarts()) continue
                    val lookup = recallMemory
                    val status = when {
                        lookup == null -> "Saved conversations are unavailable. Nothing was searched."
                        recalls >= MemorySettings.recall.perRequest -> "Recall limit reached for this request. Answer from what you have."
                        else -> {
                            recalls++
                            executor.progress(batch.note)
                            onSay(TaskStep.Doing(spoken(batch, view, active)))
                            val found = runCatching { lookup(batch.act) }.getOrElse {
                                ConversationArchive.Recalled("Saved conversations are unavailable. Nothing was searched.", null) }
                            onSay(TaskStep.Ended)
                            recalled = found.block
                            found.status
                        }
                    }
                    if (!permit.active()) return stopped()
                    history += Turn(batch, status)
                    keep(batch)
                    view = look() ?: return unavailable()
                    continue
                }
                if (batch.act is Act.LookCloser) {
                    if (sent != null || batch.effect != Effect.NONE || batch.following.isNotEmpty()) return unverified()
                    fun current() = permit.active() && request === active && !held() && speech == speechStarts()
                    if (!current()) continue
                    val area = batch.act
                    val spent = !takeCloserAttempt()
                    var refused = if (spent) CloserLook.LIMIT else
                        CloserLook.refusal(view, area) ?: if (view.picture == null) CloserLook.UNAVAILABLE else null
                    if (refused == null) {
                        executor.progress(batch.note)
                        onSay(TaskStep.Doing(spoken(batch, view, active)))
                        closer = hands.closerLook(view, area)?.takeIf { it.area == area && it.matches(it.view) }
                        closerSpeech = speech
                    }
                    // A picture dropped at that moment says nothing about the page. The same page is looked at again, with every check anew.
                    if (!spent) for (again in 1..CLOSER_RELOOKS) if (closer == null && current()) look()?.takeIf { CloserLook.samePlace(view, it) &&
                        it.picture != null && CloserLook.refusal(it, area) == null }?.let { fresh ->
                        view = fresh
                        refused = null
                        closer = hands.closerLook(fresh, area)?.takeIf { it.area == area && it.matches(it.view) }
                        closerSpeech = speech
                    }
                    onSay(TaskStep.Ended)
                    if (!current()) {
                        closer = null
                        view = look() ?: return unavailable()
                        continue
                    }
                    val status = refused ?: if (closer == null) CloserLook.UNAVAILABLE else CloserLook.ATTACHED
                    val limit = closerAttempts >= AgentBudget.CLOSER_LIMIT && status != CloserLook.LIMIT
                    history += Turn(batch, if (limit) "$status ${CloserLook.LIMIT}" else status)
                    keep(batch)
                    view = closer?.view ?: look() ?: return unavailable()
                    continue
                }
                var checkedTarget: Decision? = null
                // A final action chosen during research takes the ordinary reviewed path below.
                if (research != null && batch.effect != Effect.COMMIT && batch.following.isEmpty() &&
                    (batch.research != null || research.collecting && batch.act is Act.Finish)) {
                    when (val outcome = researchStep(research, active, batch, view, apps, speech, sent)) {
                        is Again -> { view = outcome.view; continue }
                        is End -> return outcome.result
                        is GoOn -> checkedTarget = outcome.checkedTarget
                    }
                }
                // Named, and not on the picture's own screen: matched like every later step, on the screen that is there.
                if (batch.act is Act.Later) {
                    keep(batch)
                    planned.addLast(batch.copy(following = emptyList(), notes = ""))
                    planned.addAll(batch.following)
                    continue
                }
                early = preview.result
                pointing = batch.takeIf { it.act is Act.Point }
                // The first step runs here; each later one is found on its own screen, and the ending needs its evidence on the last one.
                if (batch.act is Act.FindContact) contactCall = batch.following.singleOrNull()
                else if (batch.following.isNotEmpty() && batch.act !is Act.Point) {
                    planned.addAll(batch.following)
                    plans.plans++
                }
                (checkedTarget ?: batch).copy(following = emptyList())
            }
            if (!permit.active()) return stopped()
            if (request !== active) {
                // Its first step went out while it was still arriving.
                early?.let { history += interrupted(proposed, it) }
                continue
            }
            keep(proposed)
            fun current() = request === active && permit.active() && !held() && speech == speechStarts()
            val sight = proposed.act as? Act.SeePhoto
            if (sight != null) {
                savedPhoto = if (savedPhotos++ < MAX_PHOTOS) chatPhoto(sight.id) ?: brain.taskMemory?.photo(sight.id) else null
                history += Turn(proposed, if (savedPhoto != null) "The saved photo is attached to this question."
                    else if (savedPhotos > MAX_PHOTOS) "Enough saved photos were looked at. Answer from what you have."
                    else "There is no photo for that id, or the owner deleted it. Answer from the words, or say what is missing.")
                view = look() ?: return unavailable()
                continue
            }
            val file = proposed.act as? Act.ReadFile
            if (file != null) {
                val read = readFile
                if (read == null || view.dark && !view.chat) { history += Turn(proposed, "Files can’t be read now. Say so."); view = look() ?: return unavailable(); continue }
                if (reads++ >= MAX_READS) { history += Turn(proposed, "Enough was read. Answer from what you have, and say what you did not look at."); view = look() ?: return unavailable(); continue }
                executor.progress(proposed.note)
                onSay(TaskStep.Doing(spoken(proposed, view, active)))
                val brought = runCatching { read(file) }.getOrElse { FileSight("", status = "This file can’t be read now. Say so.") }
                onSay(TaskStep.Ended)
                if (!permit.active()) return stopped()
                this.sight = brought.takeIf { it.text.isNotEmpty() }
                history += Turn(proposed, brought.status)
                view = look() ?: return unavailable()
                continue
            }
            val page = proposed.act as? Act.ReadText
            if (page != null) {
                if (pageReads++ >= MAX_READS) { history += Turn(proposed, "Enough was read. Answer from what you have, and say what you did not look at."); view = look() ?: return unavailable(); continue }
                executor.progress(proposed.note)
                onSay(TaskStep.Doing(spoken(proposed, view, active)))
                // It may move the page, so from here on the request needs the screen.
                if (page.reach != PageReader.Reach.HERE) { leaving(page); touches(active, page) }
                hands.owner(active.owner.joinToString("\n")) { request === active }
                val brought = runCatching { hands.readText(page, view) }.getOrNull() ?: FileSight("", status = "The page can’t be read now. Look again.")
                onSay(TaskStep.Ended)
                if (!permit.active()) return stopped()
                this.sight = brought.takeIf { it.text.isNotEmpty() }
                history += Turn(proposed, brought.status)
                view = look() ?: return unavailable()
                continue
            }
            val fromFile = (proposed.act as? Act.Copy)?.takeIf { it.file.isNotEmpty() }
            if (fromFile != null) {
                val (done, said) = runCatching { copyFile?.invoke(fromFile) }.getOrNull() ?: (false to "This file can’t be read now. Nothing was copied. Say so.")
                if (!permit.active()) return stopped()
                if (!done) clearPlanned()
                history += Turn(proposed, said)
                view = look() ?: return unavailable()
                continue
            }
            val drop = proposed.act as? Act.Forget
            if (drop != null) {
                if (!current()) return stopped()
                memoryStep = true
                val gone = runCatching { brain.taskMemory?.forget(drop, active.exchange, ::current) }.getOrNull()
                    ?: MemoryTurn.Dropped(0, "I couldn’t update Memory.", MemoryRefusal.FAILED)
                if (gone.count > 0) { memoryRepaired = false; onForgot() }
                else onMemoryLog("Forget refused reason=${(gone.why ?: MemoryRefusal.FAILED).wire}")
                history += Turn(proposed, if (gone.count > 0) "${gone.text} Their photos are gone too. Continue the task and tell the owner in Finish."
                    else if (gone.why == MemoryRefusal.CHANGED) UNSETTLED
                    else repair(gone.repair)?.let { "Nothing was deleted: $it" } ?: "Nothing was deleted: ${gone.text} Tell the owner.")
                continue
            }
            val save = proposed.act as? Act.Remember
            if (save != null) {
                if (!current()) return stopped()
                memoryStep = true
                val reply = try {
                    brain.taskMemory?.remember(save, active.exchange, brain.camera?.picture, ::current)
                        ?: MemoryTurn.Reply("Memory is off or unavailable.", why = MemoryRefusal.OFF)
                } catch (_: Exception) {
                    MemoryTurn.Reply("I couldn’t update Memory.", why = MemoryRefusal.FAILED)
                }
                if (reply.saved != null) memoryRepaired = false
                else onMemoryLog("Remember refused reason=${(reply.why ?: MemoryRefusal.FAILED).wire}")
                // The owner hears nothing of a refusal that the planner can still put right.
                val again = if (reply.saved != null) null else if (reply.why == MemoryRefusal.CHANGED) UNSETTLED
                    else repair(reply.repair)?.let { "Not saved: $it" }
                if (again != null) {
                    history += Turn(proposed, again)
                    continue
                }
                onMemory(reply.text)
                val outcome = if (reply.saved != null) "Saved to Memory, ${reply.saved.term}${if (save.picture) ", with the photo" else ""}. " +
                        "The owner was notified. Continue the task."
                    else if (reply.wordsOnly) "Not saved: ${reply.text} Say so, and ask whether to save the sentence without a photo."
                    else "Not saved. The owner was notified. Continue without saving."
                history += Turn(proposed, outcome)
                continue
            }
            // The app the owner chose earlier in this session, for a bare name such as Clock.
            val picked = if (early != null || research?.collecting == true) proposed else
                executor.resolveTarget(view, apps, proposed, active.owner)
            val decision = picked.copy(notes = notes)
            val act = decision.act
            // A new screen or a new step on it is progress. A refused Finish counts as the same step however it is worded.
            val step: Any = if (act is Act.Finish || act is Act.Point || act is Act.GiveUp) act::class else act.stable(view)
            repeats = if (tried.add(key to step)) 0 else repeats + 1
            if (repeats >= MAX_REPEATS) return end(AgentState.FAILED, "I kept repeating the same steps and nothing changed. $progress")
            val check = AgentGate.check(active.owner.joinToString("\n"))
            val kind = runCatching { AgentGate.classify(view, apps, decision) }.getOrNull()
            // A direct request or control that changes something reversible reports its own result.
            if (decision.effect == Effect.COMMIT || decision.effect == Effect.CHANGE && !AgentWire.direct(act)) consequential = true
            if (check is AgentGate.Check.HandOver) {
                return end(AgentState.COMMIT, "$progress ${check.reason}", FeedbackKind.AGENT_HANDOVER)
            }
            if (act is Act.Ask || act is Act.GiveUp || act is Act.Point || act is Act.Finish) onSay(TaskStep.Ending)
            when (act) {
                is Act.Ask -> {
                    // A question about the owner's relation is written by the phone, for a relation from the closed
                    // list only; any other relation is an ordinary question that never teaches.
                    val ask = if (act.relation == null) act else approval?.personal?.asks(act.relation, act.question)
                        ?.let { key -> Act.Ask(MemoryConversation.question(key), key) }
                        ?: Act.Ask(act.question)
                    sameQuestion = if (lastQuestion.equals(ask.question, ignoreCase = true)) sameQuestion + 1 else 0
                    // Spoken words can be misheard, so a voice session may ask the same thing once more.
                    if (decisions >= decisionLimit || sameQuestion > if (approval?.voiceExchange != null) 1 else 0)
                        return end(AgentState.GIVEUP, "I couldn’t resolve that detail. $progress")
                    lastQuestion = ask.question
                    askedAt = permit.elapsedMs
                    question = if (ask === act) decision else decision.copy(act = ask)
                    permit.waitForOwner()
                    return AgentResult(AgentState.ASK, ask.question, decisions, run, FeedbackKind.AGENT_ASK, permit.elapsedMs)
                }
                is Act.GiveUp -> {
                    if (!checkedGiveUp && acted && decisions < decisionLimit) {
                        checkedGiveUp = true
                        history += Turn(decision, "Check current visible state before giving up. An unsent draft can be proved by the actual field value. Do not repeat an operation.")
                        view = look() ?: return unverified()
                        continue
                    }
                    return end(AgentState.GIVEUP, "${act.reason} $progress")
                }
                is Act.Point -> {
                    val (points, claim) = Pointing.answer(checkNotNull(pointing))
                    finish(active, view, claim, points)?.let { return it }
                    view = look() ?: return if (permit.active()) unverified() else stopped()
                    continue
                }
                is Act.Finish -> {
                    // An ending planned with its steps was written before they ran, so its evidence must be there.
                    // A control or a lookup changes nothing on the screen; its own report was the result.
                    val planEnd = continuing && history.lastOrNull()?.decision?.act?.let(::offScreen) != true
                    // No text is named after a step the phone checks itself. Every step of the answer must have passed.
                    val alone = planEnd && act.evidence.isBlank()
                    val fresh = if (alone) ran?.takeIf { !unproved && !act.announce && history.lastOrNull()?.decision?.act == it.first }?.let { proved(active, it.first, it.second, listOfNotNull(history.lastOrNull()?.decision?.note, act.summary)) }
                        else if (planEnd) evident(active, act.evidence) else null
                    if (planEnd) {
                        if (!permit.active()) return stopped()
                        if (request !== active) continue
                        if (alone) onResearch(if (fresh == null) "move_end=planner" else "move_end=phone")
                        if (alone && fresh == null) {
                            history += Turn(decision, "The step ran, but the phone cannot tell whether the screen stands as it should, so nothing was said. Check the picture. A Finish now names in evidence what it shows.")
                            view = look() ?: return unavailable()
                            continue
                        }
                        if (fresh == null) return unavailable()
                        if (!alone && !DescribedTargets.shows(fresh, act.evidence)) {
                            history += Turn(decision, "The steps ran, but the evidence text is not on the screen now, so nothing was said. Check the picture.")
                            view = fresh
                            continue
                        }
                    }
                    val result = finish(active, view, act, observed = fresh)
                    if (result != null) return result
                    view = look() ?: return if (permit.active()) unverified() else stopped()
                    continue
                }
                else -> Unit
            }
            val pair = key to act.stable(view)
            declined[key to act.reviewTarget(view)]?.let { return end(AgentState.FAILED, it, FeedbackKind.AGENT_FAILED) }
            val tries = attempts.getOrDefault(pair, 0) + 1
            attempts[pair] = tries
            // A repeated step runs; the planner is told it is a repeat and decides.
            val repeated = tries > 1 && act !is Act.Wait
            // Coordinates need pixels to confirm the screen stayed put. Field batches use light looks.
            val oneScroll = act is Act.Scroll && (scrollOnly == act.direction || navigation?.act == act) &&
                decision.effect == Effect.NONE
            val light = oneScroll || repeat?.ends == true || planned.isNotEmpty() && act !is Act.TapAt &&
                // After typing, the next named step needs only the field. After anything else it needs the settled screen.
                (planned.first().act !is Act.Later || act is Act.Type && !act.submit)
            val openOnly = act is Act.OpenApp && !acted && planned.isEmpty() &&
                (navigation?.act == act || appChoice?.selected == act.name ||
                    active.owner == listOf(active.goal) && Reflexes.launch(LocalMoves.said(active.goal), apps)?.act == act)
            val saved = early == null && savedDetail(view, act, active)
            // The last step of a plan, a direct command and a final action are followed by their result or warning at once.
            if (decision.effect == Effect.COMMIT || oneScroll || openOnly || navigation != null || again != null || planned.singleOrNull()?.act is Act.Finish)
                onSay(TaskStep.Ending)
            else if (!saved && early == null) onSay(TaskStep.Doing(spoken(decision, view, active)))
            if (early == null && !saved) leaving(act)
            // When the request has changed by now, the executor refuses the step.
            if (early == null && !saved) touches(active, act)
            val stands = early == null && !saved && stands(active, act, view)
            val result = early ?: if (saved) Done.Refused(SAVED, untouched = true) else if (stands) Done.Changed(view) else executor.execute(active.goal, view, apps, decision, active.owner,
                more = light, openOnly = openOnly, exact = research?.collecting == true) {
                request === active && (decision.effect != Effect.COMMIT || speech == speechStarts())
            }
            onSay(TaskStep.Ended)
            if (executor.attempted && result is Done.Refused && !result.untouched)
                return end(AgentState.UNVERIFIED, SessionActions.UNCERTAIN)
            if (result !is Done.Refused) {
                visibleMoves = (!acted || visibleMoves) && when {
                    act is Act.DragDrop -> true
                    consequential || AgentGate.targetsToggle(view, act) -> false
                    act is Act.Tap || act is Act.TapAt || act is Act.Swipe -> kind == AgentGate.Check.Allow
                    act is Act.Type -> view.items.any { it.ref == act.ref && AgentGate.searchField(it) }
                    act is Act.Request -> act.screen && decision.effect == Effect.NONE
                    act == Act.Wait -> true
                    act is Act.Own -> act.move.shows
                    else -> AgentWire.navigation(act) || act is Act.LongPress || act is Act.Zoom
                }
                SessionThread.step(act, view)?.let(onAct)
                made(decision, view, result, active, repeat?.move?.quiet ?: (oneScroll ||
                    (planned.singleOrNull()?.act as? Act.Finish)?.announce == false), again = again != null)
                if (again != null) repeat.words.singleOrNull()?.let(actions.moves::keep)
            }
            // The screen is dark after a lock: nothing more can be read or checked, and the dark screen is the result.
            if (act == Act.Lock && result !is Done.Refused) return end(AgentState.FINISH, "Your phone is locked.", FeedbackKind.AGENT_VISIBLE)
            if (act is Act.Type && (result as? Done.Refused)?.untouched != true) {
                if (!act.submit && AgentGate.messageField(view, act) && result !is Done.Refused) wroteDraft = true
            }
            // What was pasted counts as typed: a draft of a message.
            if (act is Act.Paste && (result as? Done.Refused)?.untouched != true) {
                val typed = Act.Type(act.ref, "")
                if (AgentGate.messageField(view, typed) && result !is Done.Refused) wroteDraft = true
            }
            // A spoken Stop can close the permit before the worker returns its untouched result.
            // Preserve that fact for delivery. It never authorizes another loop iteration.
            if (result is Done.Refused && result.untouched && result.interruptedFinal != null &&
                request === active && (permit.active() || cancellation == Cancellation.STOP))
                return interruptedFinal(result, active)
            if (!permit.active()) return stopped()
            if (request !== active) {
                history += interrupted(decision, result)
                continue
            }
            if ((result as? Done.Refused)?.untouched != true) loose = interrupted(decision, result)
            if (result is Done.Refused && decision.effect == Effect.COMMIT && result.untouched) {
                // A Stop, failed announcement or changed screen ends this request. A control that was gone by the
                // tap can still prompt a different, corrected target.
                // The phone's own refusal of a direct operation is the planner's to work around; the same request
                // again still ends it below.
                if (!executor.declined && !executor.phoneRefused) return end(AgentState.FAILED, result.reason, FeedbackKind.AGENT_FAILED)
                declined[key to act.reviewTarget(view)] = result.reason
            }
            // If typed text cannot be read back, let the planner handle the refusal like any other.
            // A drag that may have started cannot be checked from here. One that never started is the planner's to rethink.
            // Nor can a final swipe that was cut short: it must not be made twice.
            if ((act is Act.DragDrop || act is Act.Swipe && decision.effect == Effect.COMMIT) && result is Done.Refused && !result.untouched)
                return end(AgentState.UNVERIFIED, result.reason)
            // The planner's step went out while its answer was still arriving, so the wait for the app is made up for here.
            val opened = if (openOnly && early != null && ((result as? Done.Refused)?.untouched == false ||
                    (result as? Done.Changed)?.view?.appName.let { it != null && it != act.name })) opened(active, (act as Act.OpenApp).name) else null
            if (openOnly && opened != null) {
                if (!closing(active)) continue
                return end(AgentState.FINISH, "${opened.appName} is open.", FeedbackKind.AGENT_VISIBLE)
            }
            if (!permit.active()) return stopped()
            if (request !== active) continue
            if (own != null && result !is Done.Refused) LocalMoves.ended(act, view, result)?.let { (words, quiet) ->
                if (!closing(active)) return@let
                return end(AgentState.FINISH, words, FeedbackKind.AGENT_VISIBLE).copy(quiet = quiet)
            }
            if (request !== active) continue
            // The phone chose this step without the planner. When it did not run, or nothing shows that it did what was wished, the
            // planner gets the request after all.
            val handOver = own != null && (result is Done.Refused && (result.untouched || AgentWire.direct(act)) ||
                result is Done.Unchanged && (act is Act.Tap || act == Act.Back) || (act as? Act.Tap)?.playbackPause != null)
            if (handOver) onResearch("move=handed_over")
            if (openOnly && !handOver && result is Done.Refused)
                return end(AgentState.FAILED, if (result.reason == LaunchCheck.UNCONFIRMED) result.reason else "I couldn’t open the app.")
            // Report only the dispatched action. Never infer a destination or repeat a local tap.
            if (!handOver && navigation?.act == act && (act == Act.Back || act == Act.Home || act is Act.Tap)) {
                val button = when (act) { Act.Back -> "Back"; Act.Home -> "Home"; else -> "the control" }
                return when (result) {
                    is Done.Changed -> end(AgentState.FINISH, "Pressed $button.", FeedbackKind.AGENT_VISIBLE)
                    is Done.Unchanged -> end(AgentState.UNVERIFIED, "I couldn’t confirm the screen changed.")
                    is Done.Refused -> end(AgentState.FAILED, "I couldn’t press $button.")
                }
            }
            if (decision.effect != Effect.COMMIT && result is Done.Refused && result.untouched && result.reason == Hands.CHANGED) {
                // Speech started while the pointer was moving. No control was
                // activated, so take a fresh look and allow a new proposal.
                attempts.remove(pair)
                clearPlanned()
                view = look() ?: return unavailable()
                continue
            }
            // Hands found an edit the page would discard: the owner saves or closes it, not the model.
            if (act is Act.OpenSettings && result is Done.Refused && result.reason == AgentGate.OPEN_OVER_EDIT)
                return end(AgentState.COMMIT, result.reason, FeedbackKind.AGENT_HANDOVER)
            if (oneScroll && !handOver) {
                if (!permit.active()) return stopped()
                fun moved(done: Done, from: ScreenView) = done is Done.Changed && done.view.app == from.app &&
                    done.view.window == from.window && done.view.dialog == from.dialog && !done.view.unreadable &&
                    done.view.items != from.items
                val scrolled = "Scrolled ${act.direction.name.lowercase()}."
                if (moved(result, view)) {
                    if (!closing(active)) continue
                    return end(AgentState.FINISH, scrolled, FeedbackKind.AGENT_VISIBLE)
                }
                // Nothing moved because there is nothing more that way. That is the answer, so it is said.
                if (result is Done.Unchanged && result.ended) {
                    if (!closing(active)) continue
                    return end(AgentState.FINISH, "You’re already at the ${if (act.direction == Direction.UP) "top" else "bottom"}.", FeedbackKind.AGENT_VISIBLE).copy(quiet = false)
                }
                // A map can move without a text change. Only an untouched refusal permits another dispatch.
                if (result is Done.Refused && result.untouched && navigation == null && act.ref == null && request === active) {
                    val now = look() ?: return unavailable()
                    if (!PreciseScroll.samePage(view, now) || request !== active || speechStarts() != speech)
                        return end(AgentState.UNVERIFIED, "I couldn’t confirm the screen moved.")
                    val list = now.items.filter { it.scrollable && it.enabled && it.area.size == 4 }
                        .maxByOrNull { (it.area[2] - it.area[0]).toLong() * (it.area[3] - it.area[1]) }
                    if (list != null) {
                        val again = executor.execute(active.goal, now, apps, Decision(Act.Scroll(list.ref, act.direction), "Scrolling"),
                            active.owner, more = true) { request === active }
                        if (!permit.active()) return stopped()
                        if (moved(again, now)) return end(AgentState.FINISH, scrolled, FeedbackKind.AGENT_VISIBLE)
                    }
                }
                if (result is Done.Refused) return end(AgentState.FAILED, "I couldn’t scroll here.")
                return end(AgentState.UNVERIFIED, "I couldn’t confirm the screen moved.")
            }
            if (repeat != null && result !is Done.Refused) {
                if (!permit.active()) return stopped()
                val stands = result is Done.Changed && standing(active, act, view, result.view, repeat.move?.words.orEmpty()) != null
                if (!permit.active()) return stopped()
                onResearch("repeat=made whole=$stands")
                if (repeat.ends && stands) {
                    if (!closing(active)) continue
                    return end(AgentState.FINISH, "Scrolled ${repeat.move?.say?.substringAfter(' ')?.lowercase()}.", FeedbackKind.AGENT_VISIBLE).copy(quiet = true)
                }
                // The words are done with, so they are no part of what is still open.
                if (repeat.before != null) synchronized(this) {
                    if (request === active) { request = repeat.before.copy(unsorted = emptyList()); active = request; prior = request }
                }
                if (request !== active) continue
            }
            if (act is Act.Scroll || act is Act.ScrollBy || act is Act.Place) swiped = true
            ran = act to view
            led = result !is Done.Refused && leads(act)
            // The last step before the ending is checked with it. One before that is checked now, while its screen is there.
            if (result !is Done.Refused && !unproved && (planned.lastOrNull()?.act as? Act.Finish)?.evidence?.isBlank() == true)
                unproved = decision.effect != Effect.NONE || planned.size > 1 && proved(active, act, view, listOf(decision.note)) == null
            var after = when (result) {
                is Done.Changed -> result.view
                is Done.Unchanged -> result.view
                is Done.Refused -> look(quick = act is Act.Scroll && result.untouched) ?: return unavailable()
            }
            // Facts are being read here, and only the chosen option's own label has changed so far: its price or date may still come.
            var lateNote = ""
            if (act is Act.Tap && result is Done.Changed && decision.effect == Effect.NONE && planned.isEmpty() && request === active &&
                work?.gathering(view.appName) == true && LateValues.partial(view, after, act)) {
                val settled = hands.awaitRest(after)
                if (settled == null) lateNote = " ${LateValues.SAME}"
                after = look() ?: return unavailable()
                if (!permit.active()) return stopped()
                if (request !== active) continue
            }
            // Hands just read the foreground app. An explicit open-only request needs no
            // title in the content tree and no second decision. Compound goals keep going.
            if (openOnly && !handOver && act is Act.OpenApp) {
                if (!permit.active()) return stopped()
                if (request !== active) continue
                if (after.appName == act.name)
                    return end(AgentState.FINISH, "${act.name} is open.", FeedbackKind.AGENT_VISIBLE)
                return end(AgentState.FAILED, LaunchCheck.UNCONFIRMED)
            }
            if (act is Act.Tap && result is Done.Changed && !acted && planned.isEmpty() &&
                active.owner == listOf(active.goal) && Reflexes.decide(LocalMoves.said(active.goal), view, apps)?.act == act) {
                val target = view.items.single { it.ref == act.ref }
                if (!permit.active()) return stopped()
                if (request !== active) continue
                if (!target.selected && !target.truncated && target.text.isNotBlank() && !after.dialog && !after.partial &&
                    target.role in setOf("row", "tab") && target.text.none(LocalDraft::unsafeCharacter) &&
                    after.app == view.app && after.items.singleOrNull { it.role == "tab" && it.selected }
                        ?.let { !it.secret && !it.truncated && it.text == target.text } == true)
                    return end(AgentState.FINISH, "Opened ${target.text}.", FeedbackKind.AGENT_VISIBLE)
            }
            // Hands compares the fresh pre-dispatch page. The planner's older
            // page may already differ because another part of the screen updated.
            // A slider's value is read back by the phone itself, which says how it stands ([SliderLevel]).
            val levelled = act is Act.Tap && act.level != null
            val unchangedTap = act is Act.Tap && !levelled && decision.effect != Effect.COMMIT &&
                (result is Done.Unchanged || result is Done.Changed && !TapDispatch.changedNear(act.ref, view, after))
            val changed = !unchangedTap && after.key() != key
            // A trailing Finish gets its own settled observation. Only further actions depend on
            // the previous layout staying put. A named step finds its target on the new screen.
            if (planned.isNotEmpty() && (result is Done.Refused ||
                    planned.first().act !is Act.Finish &&
                    planned.first().act !is Act.Later && !continues(ScreenReader.page(view), ScreenReader.page(after), act))) {
                clearPlanned()
                if (after.picture == null && view.picture != null) {
                    if (!permit.active()) return stopped()
                    view = look() ?: return unavailable()
                    loose = null
                    // A screen change during a refused pan does not prove that the map moved.
                    history += Turn(decision, if (levelled && result is Done.Refused)
                        "${result.reason} Dropped the remaining steps."
                    else if (result is Done.Refused)
                        "Refused. ${result.reason.take(160)} Nothing was done. Dropped the remaining steps."
                    else if (unchangedTap) "No visible change at the target. Dropped the remaining steps."
                    else "Screen changed. Dropped the remaining steps.")
                    continue
                }
            }
            if (result is Done.Refused) {
                // A message, call or purchase that did not go out must never sound done. Of any other refused step the planner was told, and
                // its own words say how it stands now. They are always heard.
                if (decision.effect == Effect.COMMIT || decision.effect == Effect.CHANGE && AgentGate.looksFinal(view, act)) refusedFinal = result.reason
                else if (decision.effect == Effect.CHANGE) visibleMoves = false
            } else {
                refusedFinal = null
                if (fromPlan) plans.moves++
                acted = true
            }
            // The same way turned down again, also on another page or with other words in the field: say so, not "try again".
            val failed = if (result !is Done.Refused || saved || act is Act.Tap && !levelled || act is Act.TapAt) 0 else {
                val target = when (act) { is Act.Tap -> act.ref; is Act.Type -> act.ref; is Act.Paste -> act.ref; is Act.Scroll -> act.ref; is Act.LongPress -> act.ref; else -> null }
                    ?.let { ref -> view.items.firstOrNull { it.ref == ref } }
                work?.failed("${SessionThread.step(act, view) ?: act::class.simpleName}: ${result.reason.take(80)}")
                failures.merge("${act::class.simpleName} ${view.app} ${target?.let { it.id.ifEmpty { it.role } }} ${result.reason}", 1, Int::plus) ?: 1
            }
            val note = when {
                saved -> SAVED
                failed > 1 -> "Refused. ${(result as Done.Refused).reason.take(160)} This way has failed $failed times in this task. Do not use it again."
                result is Done.Refused && decision.effect == Effect.COMMIT ->
                    "Not done. " + result.reason.take(160)
                result is Done.Refused && (AgentWire.direct(act) || AgentWire.reads(act)) -> (if (result.untouched) "Not done. " else "") + result.reason.take(200)
                levelled && result is Done.Refused -> result.reason
                (act is Act.Copy || act is Act.CopyReading || act is Act.Paste) && result is Done.Refused -> "Not done. ${result.reason}"
                result is Done.Refused -> "Refused. ${result.reason.take(160)} Try another control."
                levelled && decision.effect == Effect.COMMIT -> "Final step attempted. ${reported(result)} Verify the result. Do not repeat it."
                levelled -> reported(result)
                act is Act.FindContact -> reported(result).ifEmpty { "No result. Search Contacts on screen." }
                act is Act.ReadNotices -> reported(result).ifEmpty { "No result. Open the shade or the app on screen." }
                AgentWire.direct(act) && decision.effect == Effect.COMMIT -> reported(result) + " Final step done. Verify the result. Do not repeat it."
                AgentWire.direct(act) -> reported(result).ifEmpty { "Sent. Check the screen." }
                picked !== proposed -> if (AgentGate.draftNote(active.owner))
                    "Draft only. Nothing sent. Check the field and recipient. Leave it unsent as asked."
                else "Draft only. Nothing sent. Check the field and recipient. To send, tap the visible Send button."
                act is Act.Copy || act is Act.CopyReading || act is Act.Paste -> reported(result)
                act is Act.Place -> PreciseScroll.report(act, view, after)
                act is Act.LongPress -> "Held and released in place. Check for the menu. If only the hold or menu was requested, leave it open and Finish."
                act is Act.DragDrop -> "Drag attempted. Verify the result."
                decision.effect == Effect.COMMIT -> "Final step attempted. Verify the result. Do not repeat it."
                act is Act.Swipe -> if (changed) "Swiped. The screen changed: check what came. From a side edge Android may have gone Back instead; then say so or return, and go on only from what is there now."
                    else "Swiped, but the readable text is the same. Check the picture. If nothing came, do not repeat this swipe: try the place a little differently once, or say so."
                act is Act.Zoom && result is Done.Changed && result.report.isNotEmpty() -> {
                    visits.remove(key) // The words alone would make this look like a repeated screen.
                    result.report
                }
                act is Act.Zoom -> "Zoom gesture dispatched. Check scale. Do not repeat to verify it."
                act is Act.ScrollBy -> PreciseScroll.report(act, view, after)
                !changed && act is Act.Scroll && (act.direction == Direction.LEFT || act.direction == Direction.RIGHT) ->
                    "Swiped sideways, but the readable text is the same. Check the picture: if nothing moved, say so or try another way."
                // A feed can scroll without its readable text changing. Repeating the scroll is the planner's loop
                // trap (many scrolls for a request of one).
                !changed && act is Act.Scroll -> "Scrolled. The readable text may look the same after a scroll. " +
                    "Do not scroll again unless the request asks for more; finish if it asked for one scroll."
                unchangedTap -> "No visible change at the target. Try another way or wait for loading."
                !changed -> "No visible change. Try another way or wait for loading."
                else -> "Screen changed. Check the result.$lateNote"
            }
            if ((act is Act.Copy || act is Act.CopyReading) && result !is Done.Refused) {
                progress = "Copied the text to the clipboard."
            } else if (changed && result !is Done.Refused) {
                val where = after.appName.take(50)
                progress = when {
                    act is Act.OpenApp && where.equals(act.name, true) -> "Opened $where. No result verified."
                    act is Act.Type && after.items.any { it.editable && it.text == act.text } || act is Act.Paste ->
                        "Entered text in $where. Check the field."
                    else -> "The screen changed in $where. The result is unverified."
                }
            } else if (AgentWire.direct(act) && result !is Done.Refused) {
                progress = reported(result).take(200)
            }
            val turn = Turn(decision, if (repeat != null && result !is Done.Refused)
                "The owner said “${repeat.words.joinToString(" ")}”, and the phone made this move once more for it. That is done, do not repeat it. $note"
                else if (repeated) "Repeat of an earlier step on this screen. $note" else note)
            // Queue only a filled request. The normal next iteration checks for corrections and runs the final action.
            val match = (result as? Done.Unchanged)?.contact
            val call = contactCall?.act as? Act.Request
            if (match != null && call != null && DirectRequest.isCall(call) && call.uri.isEmpty() &&
                current() && hands.contactName(match.number) == match.name) {
                callSpeech = speech
                planned.addLast(contactCall.copy(act = call.copy(uri = "tel:${match.number}")))
            }
            // The planner saw both steps in its answer. A lookup result alone can look like a call still in progress.
            history += if (call != null && planned.isEmpty() && current())
                turn.copy(result = "${turn.result} No call was started. Call by number or ask.")
            else turn
            loose = null
            view = after
        }
        return stopped()
    }

    // The only expected changes within a batch are focus/keyboard on the same field and
    // the precise text just entered. A popup or even a newly enabled control requires a decision.
    private fun continues(before: ScreenView, after: ScreenView, act: Act): Boolean {
        if (before.app != after.app || before.dialog != after.dialog || before.partial || after.partial ||
            before.items.size != after.items.size) return false
        if (act is Act.TapAt) {
            if (!AgentExecutor.sameScreen(before, after)) return false
            val same = before.picture.contentEquals(after.picture)
            return same && before.pictureBlock == null && after.pictureBlock == null
        }
        if (act is Act.Tap && before.items.none { it.ref == act.ref && it.editable })
            return AgentExecutor.sameScreen(before, after)
        val ref = when (act) {
            is Act.Tap -> act.ref
            is Act.Type -> if (act.submit) return false else act.ref
            is Act.Paste -> act.ref
            else -> return false
        }
        if (before.items.none { it.ref == ref && it.editable }) return false
        return before.items.zip(after.items).all { (item, now) ->
            val expected = if (item.ref == ref && act is Act.Type) item.copy(text = act.text)
                else if (item.ref == ref && act is Act.Paste) item.copy(text = now.text, truncated = now.truncated) else item
            expected.copy(area = now.area) == now
        }
    }

    /** A step during which new words came. What the phone knows of it goes along: a reply that is out, or a volume that is set, shows nowhere on the screen. */
    private fun interrupted(step: Decision, result: Done): Turn {
        val outcome = if (result is Done.Refused) if (result.untouched) "Not done." else result.reason
            else reported(result).ifEmpty { if (step.effect == Effect.COMMIT) "Final step attempted. Do not repeat it." else "The step was made." }
        return Turn(step, "$outcome The owner said more meanwhile. Look again.")
    }

    /** What the phone reported for a direct request, control or lookup. */
    private fun reported(result: Done) = when (result) {
        is Done.Changed -> result.report
        is Done.Unchanged -> result.report
        is Done.Refused -> ""
    }

    private fun unavailable() = if (!permit.active()) stopped()
        else end(AgentState.FAILED, "The screen is unavailable. $progress")

    private fun unverified() = if (!permit.active()) stopped()
        else end(AgentState.UNVERIFIED, when {
            !acted -> FeedbackKind.AGENT_UNVERIFIED.words
            else -> progress
        })

    /** Keep the planner’s answer. Refresh for privacy and mark placement on the active turn. */
    private fun finish(active: Request, view: ScreenView, claim: Act.Finish,
                       marks: List<Act.Point> = emptyList(), observed: ScreenView? = null): AgentResult? {
        if (!permit.active()) return stopped()
        if (request !== active) return null
        val fresh = observed ?: look() ?: return unavailable()
        if (!permit.active()) return stopped()
        if (request !== active) return null
        // A mark needs current coordinates, but it never taps. Use the normal
        // layout-shift match, not the fixed position required for a final tap.
        val shown = marks.mapNotNull { mark ->
            val old = view.items.singleOrNull { it.ref == mark.ref } ?: return@mapNotNull null
            val now = ScreenReader.shifted(old, fresh) ?: return@mapNotNull null
            if (now.secret || Pointing.problem(now, fresh) != null) null else Pointed(now, mark.label)
        }
        if (!permit.active()) return stopped()
        if (request !== active) return null
        refusedFinal?.let { return end(AgentState.FAILED, it, FeedbackKind.AGENT_FAILED) }
        val answer = claim.summary.trim()
        if (marks.isNotEmpty()) {
            if (shown.size != marks.size || view.window != fresh.window || view.app != fresh.app || fresh.unreadable)
                return unverified()
            return end(AgentState.FINISH, answer, FeedbackKind.AGENT_POINT)
                .copy(points = shown, seen = fresh.copy(image = null, frame = null), endCall = claim.endCall)
        }
        if (!closing(active)) return null
        actions.moves.ended(run, quiet = !claim.announce, again = claim.again)
        return end(AgentState.FINISH, answer, FeedbackKind.AGENT_VISIBLE)
            .copy(spoken = answer.takeUnless { fresh.secret || fresh.items.any { it.secret } },
                quiet = silent && !claim.announce, endCall = claim.endCall,
                detail = claim.photo.takeIf { it.isNotEmpty() }?.let { brain.taskMemory?.photo(it) }?.let { AnswerCard(answer, emptyList(), photo = it) })
    }
}
