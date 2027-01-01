package dev.airhand.phone

/** One in-memory record per visible session. A new executor or permit cannot
 * release a dispatched action. A standalone task owns its own instance. */
internal class SessionActions {
    /** The last harmless move, for a plain repeat of it. */
    val moves = LastMove()

    private val drafts = FieldContents.Drafts()
    fun newFields() = drafts.newFields()

    /** One request can use more than one executor. Reserve its controls before
     * review, and keep the reservation on every refusal, including a lost verdict.
     * Live supplies its own instance across the handoff to a different run. */
    class ControlReview {
        @Volatile private var blocked: Pair<String, List<String>>? = null
        fun blocks(run: String, owner: List<String>) = blocked?.let { it.first == run && it.second == owner } == true
        @Synchronized fun reserve(run: String, owner: List<String>): Boolean {
            if (blocks(run, owner)) return false
            blocked = run to owner.toList()
            return true
        }
        @Synchronized fun dispatched(run: String, owner: List<String>) {
            if (blocks(run, owner)) blocked = null
        }
    }
    val controls = ControlReview()

    private data class Record(val run: String, val words: List<String>, val facts: ActionFacts, val receipt: String?,
                              val observedStatus: String? = null)
    private val records = mutableListOf<Record>()
    private var pending: ActionFacts? = null
    private val notices = mutableMapOf<String, MutableSet<String>>()
    /** The owner's choice among apps with the same name, such as two Clocks, by that name. Only from the owner's words. */
    private val apps = mutableMapOf<String, String>()

    @Synchronized fun keptApp(root: String) = apps[root]
    @Synchronized fun keepApp(root: String, choice: String) { apps[root] = choice }

    @Synchronized
    fun observeNotices(view: ScreenView) {
        val labels = AgentGate.notices(view)
        if (labels.isNotEmpty()) notices.getOrPut(view.app) { mutableSetOf() }.addAll(labels)
    }

    @Synchronized
    fun priorNotices(app: String) = notices[app]?.toSet().orEmpty()


    private fun key(action: ActionFacts) = if (action.kind == AgentGate.Kind.SEND)
        action.copy(control = "", recipientOrItem = action.recipientOrItem.map(AgentGate::stableRecipient),
            recipientDetails = emptyList(), row = false, rowId = "") else action

    private fun sameTarget(a: ActionFacts, b: ActionFacts) =
        (PostDelete.applies(a.kind) || a.kind == AgentGate.Kind.REPLACE) && a.kind == b.kind && a.app == b.app &&
            a.recipientOrItem.map(Route::words) == b.recipientOrItem.map(Route::words)

    // Only screen facts, never a guess at the meaning of the person's instruction.
    // A second wording in the same conversation is still a possible duplicate.
    private fun similar(a: ActionFacts, b: ActionFacts): Boolean {
        if (a.kind != b.kind) return false
        return when (a.kind) {
            AgentGate.Kind.SEND, AgentGate.Kind.CALL, AgentGate.Kind.REPLACE ->
                a.recipientOrItem.any { name ->
                    b.recipientOrItem.any {
                        Route.words(it) == Route.words(name) ||
                            a.kind == AgentGate.Kind.SEND && AgentGate.stableRecipient(it) == AgentGate.stableRecipient(name)
                    }
                }
            AgentGate.Kind.OTHER, AgentGate.Kind.CONFIRM ->
                a.app == b.app && Route.words(a.control) == Route.words(b.control)
            AgentGate.Kind.POST, AgentGate.Kind.BUY, AgentGate.Kind.DELETE -> a.app == b.app
        }
    }

    /** Whether an earlier final action of this request, or the same action earlier in the session, has a receipt or an
     * observed status. A Stop of such an action is not offered for a spoken retry. */
    @Synchronized
    fun completedBefore(action: ActionFacts, run: String, words: List<String>): Boolean = records.any {
        if (it.run != run && key(it.facts) != key(action) && !sameTarget(it.facts, action)) return@any false
        // A different action in this same request can see what appeared after dispatch.
        it.receipt != null || it.observedStatus != null && it.run == run && it.words == words && !similar(it.facts, action)
    }

    @Synchronized
    @Suppress("UNUSED_PARAMETER")
    fun refusal(action: ActionFacts, run: String, words: List<String>): Done.Refused? =
        // Only stops two final actions overlapping. Whether a repeat is wanted is the planner's decision.
        if (pending != null) Done.Refused("A final action is already in progress.") else null

    /** Recheck atomically after the warning and its Stop window. */
    @Synchronized
    fun begin(action: ActionFacts, run: String, words: List<String>): Done.Refused? {
        refusal(action, run, words)?.let { return it }
        pending = action
        return null
    }

    /** Hands refused before dispatch, so the action did not happen. */
    @Synchronized
    fun release(action: ActionFacts) {
        if (pending == action) pending = null
    }

    @Synchronized
    fun outcome(action: ActionFacts, run: String, words: List<String>, receipt: String?, observedStatus: String? = null) {
        check(pending == action)
        // A late Stop releases the pending tap without clearing any older uncertainty.
        records.removeAll { it.receipt == null && similar(it.facts, action) &&
            (!PostDelete.applies(action.kind) || sameTarget(it.facts, action)) }
        records += Record(run, words.toList(), action, receipt, observedStatus)
        pending = null
    }

    /** A final action and the words that asked for it, confirmed by its receipt, or not. */
    sealed interface Last {
        val facts: ActionFacts
        data class Confirmed(val words: List<String>, override val facts: ActionFacts, val receipt: String) : Last
        data class Unconfirmed(override val facts: ActionFacts) : Last
    }

    /**
     * The last final action of [run], when its receipt confirmed it, bound to the words it was taken for. Null when
     * the run's last final action was not confirmed, even if an earlier one was.
     */
    @Synchronized
    fun confirmed(run: String): Last.Confirmed? = records.lastOrNull { it.run == run }
        ?.takeIf { pending == null }?.let { r -> r.receipt?.let { Last.Confirmed(r.words, r.facts, it) } }

    /** The latest final action of this session that [matches], including one still in progress (unconfirmed). */
    @Synchronized
    fun last(matches: (ActionFacts) -> Boolean = { true }): Last? {
        pending?.takeIf(matches)?.let { return Last.Unconfirmed(it) }
        return records.lastOrNull { matches(it.facts) }
            ?.let { if (it.receipt != null) Last.Confirmed(it.words, it.facts, it.receipt) else Last.Unconfirmed(it.facts) }
    }

    companion object {
        const val UNCERTAIN = "The action may have happened. Do not retry until you check the app. Tell me what happened and what you want next."
    }
}
