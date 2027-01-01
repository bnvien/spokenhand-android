package dev.airhand.phone

/** The service's per-request planner inputs and what can carry over to another request.
 * Contact hints bind to the live approval up front. Only use of personal evidence changes retention. */
internal class AgentContext(
    goal: String, private val brain: Brain, private val approval: LiveApproval?, book: PersonalMemory,
    private val supplied: MemoryTurn.Use?, private val thread: SessionThread?,
    private val scripted: Boolean,
    /** The phone is dark or locked: anybody may be speaking to it, so nothing more is read from Memory for this request. */
    dark: Boolean = false
) {
    // Live may have loaded hints before Contacts was revoked. Drop stale hints without renumbering them.
    private val context = when {
        dark -> null
        supplied == null -> if (!brain.info.onPhone) MemoryConversation(book).context(goal) else null
        supplied.people.isNotEmpty() && !supplied.current() -> MemoryTurn.Use(goal, emptyList(), book)
        else -> supplied
    }
    val contacts = context?.takeIf { it.people.isNotEmpty() }
    private val guidance = context

    @Volatile var privateRequest = false
        private set

    fun bind(retry: SpokenResume.Retry?): Boolean {
        // A spoken retry bypasses the planner. Preserve its original approval and isolation requirements.
        if (retry != null && (retry.target.personal != (contacts != null) || contacts?.current() == false)) return false
        val live = approval
        if (live != null && live.personal != null && live.personal !== context) {
            if (retry != null || live.personal !== supplied) return false
            live.personal = null
        }
        if (contacts != null && live?.personal == null) live?.personal = contacts
        privateRequest = retry?.target?.personal == true
        return true
    }

    fun planner(actions: SessionActions, recorder: SessionRecorder, recording: Recording?): Brain {
        val use = guidance
        fun apart() {
            // Content-free: says only that this run's record is discarded and its words go private.
            runCatching { TimingLog.i("AirhandRun", "private run: personal evidence, record discarded") }
            privateRequest = true
            recording?.let(recorder::discard)
        }
        return MemoryBrain(brain, use, { _, decision -> if (!privateRequest && (use?.usesPersonalEvidence(decision) ?: MemoryTurn.Use.opens(decision))) apart() },
            // What rests on a file, with Memory off too, or on a saved detail stays so when it is read off the chat page.
            { view -> if (!privateRequest && OwnPages.apart(view)) apart() })
    }

    fun research(search: ResearchTransport) =
        if (scripted) null else ResearchWire.create(brain.info.id, thread?.research, { thread?.noted(it) }, search)

    /** The work log and, apart from it, the conversation transcript block. A private request carries neither. */
    fun text(): ThreadText? {
        if (privateRequest) return null
        val block = thread?.transcript?.block()
        return thread?.text()?.with(block) ?: block?.let { ThreadText(emptyList(), 0, conversation = it) }
    }

    /** The conversation block for a Deep Researcher request, or null. Never a private request's words. */
    fun conversation(): String? = if (privateRequest) null else thread?.transcript?.researchBlock()

    /** The call ends while this request still runs. Its result comes too late to say so, so a private one is made private now. */
    fun hungUp() { if (privateRequest) thread?.drop(stopped = true) }

    fun finish(memory: SessionMemory, result: AgentResult, screen: ScreenView?, report: ResearchRecord?) {
        if (privateRequest) {
            // The planner of this conversation keeps what was said; nothing of it is saved.
            val marked = memory.thread.drop(result.spoken ?: result.summary, result.fullAnswer,
                stopped = result.state == AgentState.STOPPED)
            runCatching { TimingLog.i("AirhandRun", "private request transcript_marked=$marked") }
            return
        }
        val confirmed = memory.actions.confirmed(result.run)
        memory.thread.finished(SessionThread.outcome(result), listOfNotNull(confirmed?.let {
            SessionThread.action(it.facts, it.receipt) }), screen, report, spoken = result.spoken ?: result.summary,
            full = result.fullAnswer, stopped = result.state == AgentState.STOPPED)
    }
}
