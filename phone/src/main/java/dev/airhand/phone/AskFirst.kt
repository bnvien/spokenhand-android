package dev.airhand.phone

import java.text.Normalizer

/**
 * A final step that waits for the owner's yes, in a language in which the phone can't announce one ([Language.announces]). The phone alone
 * holds it, for one question and one answer. What the planner or the voice says of the owner's wish never lets it go: that takes their own
 * words after the question, read by [FinalAnswer] or, if that is not sure, by the planner ([AgentLoop]).
 */
internal class HeldStep(val step: Decision, private val action: ActionFacts, view: ScreenView, val question: String,
                        /** Whom or what it is for. */ val whom: String, /** What the question has to have said. */ val names: List<String>) {
    private val app = view.app
    private val window = view.window
    private val area = AnnouncedAction.control(view, step.act)?.area
    private val direct = area == null

    /** Who is online is no part of what was asked. */
    private fun ActionFacts.settled() = copy(recipientDetails = recipientDetails.filterNot(AgentGate::presence))
    /** Whether [now], as read from the page a moment ago, is what the owner was asked about. */
    fun same(now: ActionFacts) = now.settled() == action.settled()
    fun stillAt(view: ScreenView) = direct || view.app == app && view.window == window

    /** The step on a fresh look at the page: its one control with the same facts. Null when anything of it has changed. */
    fun on(view: ScreenView, apps: List<String>): Decision? {
        if (direct) return step
        if (!stillAt(view)) return null
        val found = view.items.filter { it.tappable && it.enabled }.map { it to step.copy(act = when (val act = step.act) {
            is Act.Tap -> act.copy(ref = it.ref)
            is Act.LongPress -> act.copy(ref = it.ref)
            else -> Act.Tap(it.ref)
        }) }.filter { (_, there) -> AgentGate.finalAction(view, apps, there)?.let(::same) == true }
        return (found.singleOrNull() ?: found.singleOrNull { it.first.area == area })?.second
    }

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
            val text = (action.content.singleOrNull() ?: action.content.singleOrNull { it == step.message } ?: action.content.joinToString(" ")).trim()
            val read = if (text.length <= READ) text else text.take(READ).substringBeforeLast(' ') + "… and it goes on"
            val with = (action.subject.map { "subject “$it”" } + action.attachments.map { "attachment “$it”" }).joinToString("") { ", $it" }
            // The page's own amount, unless the planner named one that stands there.
            val told = numbers(spoken)
            val sums = action.amount.takeIf { action.kind != AgentGate.Kind.SEND && action.kind != AgentGate.Kind.CALL }.orEmpty()
            val sum = sums.flatMap(::numbers).filter { it in told }.ifEmpty { sums.flatMap(::numbers) }
            val question = when (action.kind) {
                AgentGate.Kind.SEND -> "Shall I send this" + (if (who.isEmpty()) "" else " to $who") + with + (if (read.isEmpty()) "?" else ": “$read”?")
                AgentGate.Kind.CALL -> if (who.isEmpty()) "Shall I place the call?" else "Shall I call $who?"
                else -> spoken + (if (sums.isEmpty() || sum.any { it in told }) "" else " The page says: " + sums.joinToString(", ").take(100) + ".") + " Shall I do it?"
            }
            // The voice says the name of a thing in the owner's language, so of a purchase only the amount can be found again.
            val name = who.takeUnless { it.isBlank() || action.kind == AgentGate.Kind.BUY || action.kind == AgentGate.Kind.DELETE }
            return HeldStep(step, action, view, question, who, listOfNotNull(name) + sum.take(1))
        }

        private val number = Regex("""\d+(?:[.,]\d+)*""")
        private fun numbers(text: String) = number.findAll(text).map { it.value }.toList()
    }
}

/** What the owner heard of a question about a final step before they answered: by the voice's transcript, on the microphone's clock in ms. */
internal class AskedAloud(private val names: List<String>) {
    private val said = StringBuilder()
    private var namedAt: Int? = null
    private val reply = StringBuilder()
    private var replyFrom: Int? = null

    fun words(event: LiveVoiceWire.Words) {
        if (event.owner) {
            if (replyFrom == null && event.delta.any(Char::isLetterOrDigit)) replyFrom = event.start
            reply.append(event.delta)
        } else {
            said.append(event.delta)
            if (if (names.isEmpty()) event.delta.isNotBlank() else namedAt == null && names.all(::named)) namedAt = event.end
        }
    }

    private fun named(name: String): Boolean {
        if (name.none(Char::isLetter)) return said.filter(Char::isDigit).contains(name.replace(Regex("[.,]00$"), "").filter(Char::isDigit))
        val heard = plain(said.toString()).split(' ').toSet()
        return plain(name).split(' ').all { it in heard }
    }

    /** Whether the answer began when it had been said whom and what it is about, and is not the voice itself through the microphone.
     *  [silent]: where the voice's last sound ended. [now]: for an answer that was typed. */
    fun understood(silent: Long, now: Long): Boolean {
        val named = (namedAt ?: return false).toLong()
        // Without sound up to about there the voice was cut off or is still to come.
        val heard = if (silent > named - 300) silent.coerceIn(named, named + AHEAD_MS) else named + AHEAD_MS
        val from = replyFrom?.toLong() ?: now
        return from >= heard && !(from <= silent && " ${plain(reply.toString())} " in " ${plain(said.toString())} ")
    }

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
