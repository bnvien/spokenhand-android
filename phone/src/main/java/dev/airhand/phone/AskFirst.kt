package dev.airhand.phone

import java.text.Normalizer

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
    private val row = control?.let { AnnouncedAction.rowName(view, it) }

    /** Who is online is no part of what was asked, nor is a price elsewhere in a chat. */
    private fun ActionFacts.settled() = copy(recipientDetails = recipientDetails.filterNot(AgentGate::presence),
        amount = amount.takeUnless { kind == AgentGate.Kind.SEND || step.message.isNotBlank() }.orEmpty())
    /** Whether [now], as read from the page a moment ago, is what the owner was asked about. */
    fun same(now: ActionFacts) = now.settled() == action.settled()

    /** Whether [other], which the planner gave on [view], is this very step alone. */
    fun named(other: Decision, view: ScreenView, apps: List<String>) = other.following.isEmpty() && other.effect == Effect.COMMIT &&
        on(view, apps)?.let { it.act == other.act || control != null && AnnouncedAction.control(view, it.act) == AnnouncedAction.control(view, other.act) } == true

    /** The step on a fresh look at the page: its one control with the same facts, in the same row. Null when anything of it has changed. */
    fun on(view: ScreenView, apps: List<String>): Decision? {
        if (control == null) return step
        if (view.app != app || view.window != window) return null
        return view.items.filter { it.tappable && it.enabled && AnnouncedAction.rowName(view, it) == row }.map { step.copy(act = when (val act = step.act) {
            is Act.Tap -> act.copy(ref = it.ref)
            is Act.LongPress -> act.copy(ref = it.ref)
            else -> Act.Tap(it.ref)
        }) }.singleOrNull { there -> AgentGate.finalAction(view, apps, there)?.let(::same) == true }
    }

    /** The voice says a thing's name in the owner's language, so only a person's can be found in its words. */
    val name get() = whom.takeUnless { action.kind == AgentGate.Kind.BUY || action.kind == AgentGate.Kind.DELETE }.orEmpty()

    /** For the decision model: what was asked about, without a message's own text. */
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
            val drafts = action.content.takeIf { action.kind == AgentGate.Kind.SEND || action.kind == AgentGate.Kind.POST }.orEmpty()
            val text = (drafts.singleOrNull() ?: step.message.ifBlank { drafts.joinToString(" ") }).trim()
            val read = if (text.length <= READ) text else text.take(READ).substringBeforeLast(' ') + "… and it goes on"
            val with = (action.subject.map { "subject “$it”" } + action.attachments.map { "attachment “$it”" }).joinToString("") { ", $it" }
            return HeldStep(step, action, view, when (action.kind) {
                AgentGate.Kind.SEND -> "Shall I send this" + (if (who.isEmpty()) "" else " to $who") + with + (if (read.isEmpty()) "?" else ": “$read”?")
                AgentGate.Kind.CALL -> if (who.isEmpty()) "Shall I place the call?" else "Shall I call $who?"
                else -> spoken + (if (read.isEmpty() || read in spoken) "" else " It says: “$read”.") +
                    (if (action.amount.isEmpty() || text.isNotEmpty() || AgentGate.sum(spoken)) "" else " The page says: " + action.amount.joinToString(", ").take(100) + ".") + " Shall I do it?"
            }, who)
        }
    }
}

/** Whether the owner's answer belongs to a question about a final step, by the voice's captions and sound, in ms on the microphone's clock. The question is
 * the voice's first turn behind [from]. An answer counts from where [name] was heard or that turn has ended, until the voice says anything else or is cut off. */
internal class AskedAloud(private val name: String, private val from: Long) {
    private val said = StringBuilder()
    private var last: Int? = null
    private var namedAt: Int? = null
    private var over = Long.MAX_VALUE
    var played = false
    var again = false // Asked once more. The voice may be at it already, so what it has said stands until it begins anew.

    fun words(event: LiveVoiceWire.Words) {
        if (event.owner || event.start < from) return
        if (last?.let { event.start - it > LiveVoiceTurns.GAP_MS } == true) {
            if (event.delta.none(Char::isLetterOrDigit)) return
            if (!again) return cut(event.start.toLong())
            again = false; over = Long.MAX_VALUE; namedAt = null; said.clear()
        }
        last = event.end
        said.append(event.delta)
        if (namedAt == null && name.isNotBlank() && plain(said.toString()).split(' ').containsAll(plain(name).split(' '))) namedAt = event.end
    }
    fun cut(at: Long) { over = minOf(over, at) }

    /** [start]: where [answer] began. [silent]: where the voice's last sound ended. What repeats the voice while it speaks is its echo. */
    fun answered(answer: String, start: Int, silent: Long) = played && last != null &&
        start >= minOf(silent, namedAt?.let { it + AHEAD_MS } ?: Long.MAX_VALUE) && start < over &&
        !(start <= silent && " ${plain(answer)} " in " ${plain(said.toString())} ")

    companion object {
        /** So far the transcript runs ahead of its sound, about. */
        const val AHEAD_MS = 1_500L
        private val marks = Regex("""\p{M}+""")
        /** Without accents, which a transcript can leave out or change. */
        private fun plain(text: String) = Route.words(Normalizer.normalize(text, Normalizer.Form.NFD).replace(marks, "").replace('đ', 'd').replace('Đ', 'D')).replace(Regex(" +"), " ")
    }
}

/** Whether the owner's answer is a yes, by the decision model ([QuickModel]), in any language. */
internal object FinalAnswer {
    enum class Said { YES, NO, /** Surely neither: a change, a question, words for somebody else. */ ELSE }

    /** Longer than this nobody waits for it: the planner decides, as when it is not sure. */
    const val MOST_MS = 1_500L

    /** From here on its answer counts. Measured with the words in quick-choice.json:
     * Google's model gave each of 36 plain yeses 0.9 and more and nothing else above 0.7. OpenAI's is seldom sure of one: 0.2 to 0.8, and up to 0.43
     * for something else. */
    private fun sure(model: QuickModel) = when (model) { QuickModel.LUNA -> 0.6; QuickModel.GEMINI -> 0.9 }
    private const val NAME = "answer"

    fun body(held: HeldStep, answer: String, model: QuickModel) = model.body(linkedMapOf("asked_to" to held.about, "whom_or_what" to held.whom, "answer" to answer),
        listOf(QuickModel.Question(NAME, QuickChoice.text("answer"), Said.entries.map { it.name.lowercase() }.associateWith { QuickChoice.text("answer_$it") })))

    /** Null: it is not sure. */
    fun read(reply: Map<String, Any?>, model: QuickModel): Said? {
        val answer = model.answers(reply)[NAME]?.takeIf { it["type"] == "choice" && ((it["confidence"] as? Number)?.toDouble() ?: 0.0) in sure(model)..1.0 }
        return Said.entries.find { it.name.lowercase() == answer?.get("choice") }
    }
}
