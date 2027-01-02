package dev.airhand.phone

/**
 * A final step that waits for the owner's yes, in a language in which the phone can't announce one ([Language.announces]). The phone alone
 * holds it, for one question and one answer. What the planner or the voice says of the owner's wish never lets it go: that takes their own
 * words after the question, read by [FinalAnswer] or, if that is not sure, by the planner ([AgentLoop]).
 */
internal class HeldStep(val step: Decision, private val action: ActionFacts, view: ScreenView, val question: String,
                        /** Whom or what it is for. */ val whom: String) {
    private val app = view.app
    private val window = view.window
    private val control = AnnouncedAction.control(view, step.act)
    /** A swipe, also of one row, a drag or a spot inside a control has no button that could be found again, so the whole page has to be the one
     * they were asked on. */
    private val page = view.takeIf { step.act is Act.Swipe || step.act is Act.DragDrop || step.act is Act.Scroll || step.act is Act.TapAt && control != null }
    /** Whether the step can be found again on a later look. Not a spot in a picture: there the last tap stays the owner's. */
    val lasting get() = control != null || page != null
    private val mark = control?.let { AnnouncedAction.mark(view, it) }

    /** Who is online is no part of what was asked. */
    private fun ActionFacts.settled() = copy(recipientDetails = recipientDetails.filterNot(AgentGate::presence))
    /** Whether [now], as read from the page a moment ago, is what the owner was asked about. */
    fun same(now: ActionFacts) = now.settled() == action.settled()

    /** Whether [other], which the planner gave on [view], is this very step alone. */
    fun named(other: Decision, view: ScreenView, apps: List<String>) = other.following.isEmpty() && other.effect == Effect.COMMIT &&
        on(view, apps)?.let { it.act == other.act || control != null && level(it.act) == level(other.act) && AnnouncedAction.control(view, it.act) == AnnouncedAction.control(view, other.act) } == true
    /** How far a slider goes. Another one is another step: half the sum is not the whole. */
    private fun level(act: Act) = (act as? Act.Tap)?.level

    /** The step on a fresh look at the page: its one control ([AnnouncedAction.mark]) with the same facts. Null when anything of it has changed. */
    fun on(view: ScreenView, apps: List<String>): Decision? {
        if (page != null) return step.takeIf { Hands.sameApproval(page, view) }
        if (control == null) return step
        if (view.app != app || view.window != window) return null
        return view.items.filter { (if (level(step.act) != null) it.settable || it.tappable else it.tappable) && it.enabled && AnnouncedAction.mark(view, it) == mark }.map { step.copy(act = when (val act = step.act) {
            is Act.Tap -> act.copy(ref = it.ref)
            is Act.LongPress -> act.copy(ref = it.ref)
            else -> Act.Tap(it.ref)
        }) }.singleOrNull { there -> AgentGate.finalAction(view, apps, there)?.let(::same) == true }
    }

    /** For the decision model: what was asked about. */
    val about get() = when (action.kind) {
        AgentGate.Kind.SEND -> "send a message"
        AgentGate.Kind.CALL -> "call"
        else -> step.note.ifBlank { "take the final step" }
    }

    companion object {
        /** After this long without an answer nothing waits for one any more. */
        const val LASTS_MS = 60_000L
        /** So much of a message is read out. */
        private const val READ = 300

        /** From what the page shows. [who]: as the announcement would name them. [spoken]: the announcement, for what is neither a message nor a call. */
        fun of(step: Decision, action: ActionFacts, view: ScreenView, who: String, spoken: String): HeldStep {
            val message = action.kind == AgentGate.Kind.SEND || action.kind == AgentGate.Kind.POST
            // The planner gives of a pasted text only its first words.
            val text = (action.content.singleOrNull { step.message.isNotBlank() && it.startsWith(step.message.trimEnd('…', '.', ' ')) } ?: action.content.takeIf { message }?.singleOrNull()
                ?: step.message.ifBlank { if (message) action.content.joinToString(" ") else "" }).trim()
            val read = if (text.length <= READ) text else text.take(READ).substringBeforeLast(' ') + "… and it goes on"
            val with = (action.subject.map { "subject “$it”" } + action.attachments.map { "attachment “$it”" }).joinToString("") { ", $it" }
            return HeldStep(step, action, view, when (action.kind) {
                AgentGate.Kind.CALL -> if (who.isEmpty()) "Shall I place the call?" else "Shall I call $who?"
                AgentGate.Kind.SEND ->
                    "Shall I send this" + (if (who.isEmpty()) "" else " to $who") + with + (if (read.isEmpty()) "?" else ": “$read”?")
                else -> spoken + (if (read.isEmpty() || read in spoken) "" else " It says: “$read”.") +
                    (if (action.amount.isEmpty() || text.isNotEmpty() || AgentGate.sum(spoken)) "" else " The page says: " + action.amount.joinToString(", ").take(100) + ".") + " Shall I do it?"
            }, who)
        }
    }
}

/** What was said in a call since a question was given to the voice: by the owner or not, and the words. */
internal typealias Dialogue = List<Pair<Boolean, String>>

/** [words] that began at [from] or later, in the order in which they began, up to the owner's last ones. Null when nothing was asked or answered yet, and when
 * the answer is only the voice coming back through the microphone: two words or more, all of which it has just said in that order. */
internal fun dialogue(words: List<LiveVoiceWire.Words>, from: Long): Dialogue? {
    val turns = mutableListOf<Pair<Boolean, String>>()
    for (one in words.filter { it.start >= from }.sortedBy { it.start })
        if (turns.lastOrNull()?.first == one.owner) turns += one.owner to turns.removeLast().second + one.delta
        else if (one.delta.any(Char::isLetterOrDigit)) turns += one.owner to one.delta
    val said = turns.dropLastWhile { !it.first }.map { (owner, text) -> owner to text.trim() }
    val asked = Route.words(said.lastOrNull { !it.first }?.second ?: return null)
    val answer = Route.words(said.last().second)
    val heard = asked.split(' ').iterator()
    return said.takeUnless { ' ' in answer && answer.split(' ').all { word -> heard.asSequence().any { it == word } } }
}

/** Whether the owner's answer is a yes, by the decision model ([QuickModel]), in any language. */
internal object FinalAnswer {
    enum class Said { YES, NO, /** Surely neither: a change, a question, words for somebody else. */ ELSE }

    /** Longer than this nobody waits for it: the planner decides, as when it is not sure. */
    const val MOST_MS = 1_500L

    /** From here on its answer counts. Measured with the words in quick-choice.json. */
    private fun sure(model: QuickModel) = when (model) { QuickModel.LUNA -> 0.6; QuickModel.GEMINI -> 0.8 }
    private const val NAME = "answer"

    private val sentence = Regex("""(?<=[.?!])(\s+|(?=\p{Lu}))""")
    /** [said], as the models read it: each sentence of the voice for itself, so that a second question does not pass for the first one. */
    fun lines(said: Dialogue) = said.flatMap { (owner, words) -> (if (owner) listOf(words) else words.split(sentence)).map { linkedMapOf("by" to if (owner) "person" else "assistant", "words" to it) } }

    fun body(held: HeldStep, said: Dialogue, model: QuickModel) = model.body(linkedMapOf("asked_to" to held.about, "whom_or_what" to held.whom, "said" to lines(said)),
        listOf(QuickModel.Question(NAME, QuickChoice.text("answer"), Said.entries.map { it.name.lowercase() }.associateWith { QuickChoice.text("answer_$it") })))

    /** Null: it is not sure. */
    fun read(reply: Map<String, Any?>, model: QuickModel): Said? {
        val answer = model.answers(reply)[NAME]?.takeIf { it["type"] == "choice" && ((it["confidence"] as? Number)?.toDouble() ?: 0.0) in sure(model)..1.0 }
        return Said.entries.find { it.name.lowercase() == answer?.get("choice") }
    }
}
