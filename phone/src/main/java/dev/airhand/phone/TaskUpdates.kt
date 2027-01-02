package dev.airhand.phone

/** Setup › Calls › Progress updates. How much the voice says while a task runs. */
internal enum class UpdateLevel(val label: String) {
    /** Only "still working", and web search updates. */
    QUIET("Quiet"),
    /** The first step at once. Then, after some seconds without a word, what is being done now. */
    NORMAL("Normal"),
    /** Every step as it begins, and the same after some seconds without a word. */
    CHATTY("Chatty");

    companion object {
        fun stored(name: String?) = entries.firstOrNull { it.name == name } ?: NORMAL
    }
}

/** What the running task tells the voice. */
internal sealed interface TaskStep {
    companion object { val WEB = Doing("Looking it up on the web") }
    /** A step begins. [words] is null when it is not certain that its note may be spoken: then only the generic line is. */
    data class Doing(val words: String?) : TaskStep
    /** The step is over. Until the next one begins the planner thinks about what it brought. */
    data object Ended : TaskStep
    /** A result, a question or a final action's warning comes next, so nothing is said before it. */
    data object Ending : TaskStep
    /** The owner's answer to a question was read. [plain]: as far as it is known only a yes or a no to a final step, so what comes of it is all there is to say. */
    data class Answered(val plain: Boolean) : TaskStep
    /** The final step they said yes to is done. That is told at once. What else there is to do or to see goes on. */
    data object Confirmed : TaskStep
}

/** One line of the voice during a task. [words] were cleared for speech by [SpokenStep]; null: there is nothing to name. */
internal data class TaskLine(val words: String?, val kind: Kind, /** How long this has been going on, in seconds. */ val seconds: Int = 0) {
    enum class Kind {
        /** The step that runs, or without words that the task runs. */
        NOW,
        /** The same as in the line before it, which still goes on. */
        STILL,
        /** The step is over, and what it brought is being looked at. */
        AFTER
    }
}

/**
 * Whether a step's note may be spoken. The planner is told to keep private details out of its notes, but a note is still
 * text written by a model that was reading the screen. It is spoken only when nothing in it can be a number, a quotation,
 * something being typed or a line of the page. In doubt the generic line is spoken instead.
 *
 * A digit needs proof that it is part of a public name (the "4" of "Bud 4" kept a step from being named). See [names].
 */
internal object SpokenStep {
    private const val MOST = 80
    /** So many words in a row from the page, that the owner did not say, are the page's text and not a name on it. */
    private const val COPIED = 4
    private val mark = Regex("""[$€£¥₫₹%@#"“”«»<>{}\\]|://|www\.""")
    /** A note is written before its step runs, so one that reports a result claims too much. */
    private val claimed = Regex("""^(?:\w+ed|done|sent|found|got|made|bought|paid)\b""", RegexOption.IGNORE_CASE)
    /** Longer runs of digits are what codes, phone, card, account and order numbers are made of. */
    private const val DIGITS = 3
    /** In the owner's own words even less: the end of a card number has three or four. */
    private const val OWN_DIGITS = 2
    private const val OWN_LENGTH = 4
    private val space = Regex("""\s+""")
    private val sentence = Regex("""[.!?:;,…]$""")

    /** [searched]: what this conversation's web search found. Never a page of the phone. */
    fun of(step: Decision, view: ScreenView, owner: List<String>, searched: List<String> = emptyList()): String? {
        val public = searched + listOfNotNull((step.act as? Act.FindPictures)?.query)
        val note = step.note.trim().trimEnd('.', '…')
        if (note.length !in 3..MOST || note == "Working" || note.any(LocalDraft::unsafeCharacter)) return null
        if (mark.containsMatchIn(note) || claimed.containsMatchIn(note) || PrivateScreens.named(note)) return null
        if (step.cite != null || view.secret || view.items.any { it.secret } || PrivateScreens.told(view)) return null
        val written = written(step, view, owner, public).flatMap(::tokens)
        val words = tokens(note)
        if (words.any { word -> word in written && (word.length > 2 || word.any(Char::isDigit)) }) return null
        if (note.any(Char::isDigit) && !names(note, owner, public) && !count(note, owner)) return null
        val said = (owner + public).map { padded(tokens(it)) }
        val copied = words.windowed(COPIED).map(::padded).filter { run -> said.none { run in it } }
        if (copied.isNotEmpty() && view.items.any { item ->
                val shown = padded(tokens(item.fullLabel + " " + item.hint))
                copied.any { it in shown }
            }) return null
        return note
    }

    /** Text this step puts somewhere: a message, a form, the clipboard, Memory. What goes into a search box is the request. */
    private fun written(step: Decision, view: ScreenView, owner: List<String>, public: List<String>): List<String> = listOf(step.message) + when (val act = step.act) {
        is Act.Type -> if (view.items.any { it.ref == act.ref && SearchBox.field(it) }) emptyList() else listOf(act.text)
        is Act.Copy -> listOf(act.from, act.to)
        is Act.CopyReading -> listOf(act.text)
        // The hour of an alarm is no text. What is said of it has to pass as a count.
        is Act.Request -> act.extras.filterNot { it.type in NUMBERS }.map { it.value } + asked(act.uri, owner, public)
        is Act.ReplyNotice -> listOf(act.text)
        is Act.Remember -> listOf(act.value, act.request)
        else -> emptyList()
    }

    /** What an address carries after its "?" can be a message as well as a search. A value that stands in the public answer word for word is neither
     * the owner's nor a page's: a store is searched for the product that was found. What the owner said in this request is theirs, so it counts only
     * where the address says that it is a search. */
    private fun asked(uri: String, owner: List<String>, public: List<String>): List<String> {
        val found = public.map { padded(tokens(it)) }
        val said = owner.map { padded(tokens(it)) }
        return uri.substringAfter('?', "").substringBefore('#').split('&').map { part ->
            val value = part.substringAfter('=')
            part.substringBefore('=') to runCatching { java.net.URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
        }.filterNot { (key, value) -> uri.startsWith("https://") && tokens(value).let { words -> words.isNotEmpty() &&
            (found.any { padded(words) in it } || SEARCH.matches(key) && said.any { padded(words) in it }) } }.map { it.second }
    }
    private val SEARCH = Regex("""(?:q|k|s|w|st|kw|wd|_nkw|term|.*search.*|.*query|.*keywords?)""", RegexOption.IGNORE_CASE)
    private val NUMBERS = setOf("int", "long")

    /**
     * Whether the only number in [note] is a plain count: one or two digits, before what is counted ("Comparing 3 hotels"), or a time or an
     * amount at the end that the owner said ("Setting the alarm for 7"). Behind a word written as a name it belongs to that, as in "Flat 12" or
     * "Visa 42", and beside words of codes, cards and money it may be a part of one.
     */
    private fun count(note: String, owner: List<String>): Boolean {
        val words = note.split(space)
        val at = words.indices.singleOrNull { words[it].any(Char::isDigit) } ?: return false
        val number = bare(words[at])
        if (number.length !in 1..OWN_DIGITS || number.any { !it.isDigit() } || number.first() == '0' || at == 0 || at > 1 && named(words[at - 1])) return false
        if (tokens(note).any { it in PRIVATE }) return false
        val next = words.getOrNull(at + 1)?.let(::bare)
        if (next != null) return next.length > 2 && next.all { it.isLetter() && it.isLowerCase() } && next !in BESIDE
        return words[at - 1].lowercase() in setOf("for", "at", "to", "by", "until") && owner.any { number in tokens(it) }
    }
    private val PRIVATE = ("enter entering type typing code codes pin number numbers digit digits card cards account accounts balance ending order booking room flat apartment " +
        "price prices cost costs credits credit dollar dollars euro euros pound pounds cents cent percent").split(' ').toSet()
    /** What stands behind a number that counts nothing. */
    private val BESIDE = setOf("and", "for", "from", "into", "the", "then", "with", "now", "again", "here", "there", "left")

    /**
     * Whether every digit of [note] belongs to a name that is known to be no secret. The proof is the same name in what the public web
     * was asked or answered, or in the owner's own words. The owner may also have said a code or a number, so their words count only
     * for a name of two parts, the first written as a name in the middle of the sentence and the second very short ("the Novi Bud 4").
     * Whatever has more than [DIGITS] digits, a sign between them, or a second number beside it is never taken for a name.
     */
    private fun names(note: String, owner: List<String>, public: List<String>): Boolean {
        val words = note.split(space)
        return words.indices.filter { words[it].any(Char::isDigit) }.all { i ->
            val word = bare(words[i])
            val digits = word.count(Char::isDigit)
            if (digits > DIGITS || word.any { !it.isLetterOrDigit() && it != '-' } || word.none(Char::isLetter) && digits != word.length) return@all false
            if (words.getOrNull(i - 1)?.any(Char::isDigit) == true || words.getOrNull(i + 1)?.any(Char::isDigit) == true) return@all false
            // A sentence begins with a capital whatever its first word is.
            val before = words.getOrNull(i - 1)?.takeIf { i > 1 && named(it) }
            val pair = before?.let { listOf(it, word) }
            pair != null && (public.any { holds(it, pair) } || digits <= OWN_DIGITS && word.length <= OWN_LENGTH && owner.any { holds(it, pair) }) ||
                word.any(Char::isLetter) && word.first().isUpperCase() && public.any { holds(it, listOf(word)) }
        }
    }

    private fun bare(word: String) = word.trim { !it.isLetterOrDigit() }
    private fun named(word: String) = word.first().isLetter() && word.any(Char::isUpperCase) && !sentence.containsMatchIn(word)

    /** The same words, one after the other, written alike, and with two of them not at the beginning of a sentence. */
    private fun holds(text: String, name: List<String>): Boolean {
        val words = text.split(space).filter { it.isNotEmpty() }
        return words.windowed(name.size).withIndex().any { (i, run) ->
            run.map(::bare) == name && (name.size == 1 || named(run[0]) && i > 0 && !sentence.containsMatchIn(words[i - 1])) &&
                words.getOrNull(i + name.size)?.takeUnless { sentence.containsMatchIn(run.last()) }?.any(Char::isDigit) != true
        }
    }

    private fun tokens(text: String) = Route.words(text).split(' ').filter { it.isNotEmpty() }
    private fun padded(words: List<String>) = words.joinToString(" ", " ", " ")
}

/**
 * When a running task is heard, for both voice models. One instance per voice session, on that session's own thread.
 * It knows the times and the newest step; the agent knows who is speaking ([busy]) and how to say it ([say]).
 *
 * Above Quiet: after [QUIET_MS] without a word from either side comes one line on what is being done at that
 * moment: the step that runs, or that the planner looks at what the last one brought. The same line never comes twice in a row: a step that
 * goes on is said to go on. A step is also named as it begins, in Normal only the first, in Chatty each.
 * There is never a queue: a step that ends or is replaced is not said, and everything waiting is dropped when [current] is no longer the
 * task it belongs to. The voice needs about a second to start: a step that is over by then is dropped too, so no step is ever heard after
 * its end.
 */
internal class TaskUpdates(
    private val clock: () -> Long,
    private val later: (Long, () -> Unit) -> Unit,
    /** The task that is running, or null. */
    private val current: () -> String?,
    /** Someone else has the voice: the owner, a question, a warning, a result or a reply. With true also when the owner may be about to speak. */
    private val busy: (Boolean) -> Boolean,
    /** The step asked for last ended before it was heard: keep it from being heard. Null where the voice cannot. */
    private val drop: (() -> Unit)? = null,
    /** What to say. In Quiet the agent gets the newest step and does as it always did. */
    private val say: (TaskLine) -> Unit
) {
    var level = UpdateLevel.QUIET
        private set
    private var task: String? = null
    private var taskAt = 0L
    private var timer = 0
    /** The newest step's words, and since when. They stay while the planner looks at what it brought. */
    private var step: String? = null
    private var stepAt = 0L
    private enum class Phase { RUNS, OVER, ENDING }
    private var phase = Phase.OVER
    /** [step] is running, may be spoken and was not said yet. */
    private var waiting = false
    /** The step the owner knows of. */
    private var said: String? = null
    private var saidAt: Long? = null
    private var last: TaskLine? = null
    /** An update the voice model was asked for and that is not heard yet. */
    private var asked: Long? = null
    /** The running step that was asked for, and what was said before it. */
    private var naming: String? = null
    private var before: Triple<Long?, TaskLine?, String?> = Triple(null, null, null)
    /** A dropped update still occupies the voice until here. */
    private var occupied = Long.MIN_VALUE
    /** A step was dropped since the last update. The next one is a line that stays true whatever begins or ends. */
    private var missed = false
    /** The first step is what the voice said, or chose not to say, as it handed the request over. */
    private var introduced = false
    /** The voice could announce the task itself. When it chose silence, no step is named in the usual time of a phone call, whose warning says it. */
    private var left = false
    /** The assistant's last words were an update. */
    var speaking = false
        private set
    /** The end of the last words heard from either side, on [clock]. */
    private var quietSince = clock()

    /** A task starts, or goes on under a new hand-off. [level] stays for the whole task. With [introduced] the voice
     *  announces the task itself, or is silent because it is a small move: the first step is not named again. */
    fun begin(task: String, level: UpdateLevel, introduced: Boolean = false) {
        this.task = task
        this.level = level
        taskAt = clock()
        step = null
        stepAt = taskAt
        phase = Phase.OVER
        waiting = false
        said = null
        saidAt = null
        last = null
        asked = null
        naming = null
        before = Triple(null, null, null)
        occupied = Long.MIN_VALUE
        missed = false
        this.introduced = introduced
        left = introduced
        speaking = false
        if (level != UpdateLevel.QUIET) return arm()
        val mine = ++timer
        fun checkIn(after: Long) {
            later(after) {
                if (mine != timer || current() != task) return@later
                say(TaskLine(step, TaskLine.Kind.NOW))
                checkIn(AGAIN_MS)
            }
        }
        checkIn(STILL_MS)
    }

    fun step(next: TaskStep) {
        if (task == null || current() != task) return
        if (level == UpdateLevel.QUIET) {
            if (next is TaskStep.Doing) step = next.words
            else if (step == TaskStep.WEB.words) step = null
            return
        }
        val pending = asked
        if (drop != null && pending != null && naming != null && (next !is TaskStep.Doing || next.words != naming)) {
            drop.invoke()
            naming = null
            asked = null
            saidAt = before.first
            last = before.second
            // In Chatty the step can come back and be named then. It was not heard.
            said = before.third
            occupied = pending + ANSWER_MS
            missed = true
        }
        when (next) {
            is TaskStep.Doing -> {
                if (phase != Phase.RUNS || next.words != step) stepAt = clock()
                step = next.words
                phase = Phase.RUNS
                if (introduced) said = next.words
                introduced = false
                waiting = next.words != null && next.words != said
            }
            TaskStep.Ended -> { phase = Phase.OVER; waiting = false }
            TaskStep.Ending -> { phase = Phase.ENDING; step = null; waiting = false }
            is TaskStep.Answered, TaskStep.Confirmed -> Unit // The voice's own.
        }
        arm()
    }

    /** The voice was asked to announce the task after it had begun: its first step is not named again. */
    fun introduced() {
        introduced = true
        left = true
    }

    /** The voice begins to say what it is going to do, as it hands the request over. That is the task's first update. */
    fun handedOver() {
        saidAt = clock()
        if (level != UpdateLevel.QUIET) arm()
    }

    /** The assistant is heard until [end]. */
    fun sounding(end: Long) {
        if (asked != null) speaking = true
        asked = null
        quietSince = maxOf(quietSince, end)
    }

    /** The assistant was cut off: what was still to come is not heard. */
    fun silenced() {
        asked = null
        speaking = false
        quietSince = minOf(quietSince, clock())
        if (level != UpdateLevel.QUIET) arm()
    }

    /** The owner spoke until [end]. */
    fun heard(end: Long) { quietSince = maxOf(quietSince, minOf(end, clock())) }

    /** When the step that has begun may be named at once, or null when it waits for a silence like everything else. */
    private fun stepDue(): Long? = if (!waiting || level != UpdateLevel.CHATTY && saidAt != null) null
        else maxOf(quietSince + BETWEEN_MS, occupied, asked?.plus(ANSWER_MS) ?: Long.MIN_VALUE, if (left && saidAt == null) taskAt + UNSAID_MS else Long.MIN_VALUE)

    private fun silence(ms: Long) = maxOf(quietSince, saidAt ?: Long.MIN_VALUE) + ms
    /** A result, a question or a warning is next: only after a long silence, and then only that the task goes on. */
    private fun lineDue() = maxOf(silence(if (phase == Phase.ENDING) STILL_MS else QUIET_MS), occupied)

    private fun arm(atLeast: Long = 1) {
        val mine = ++timer
        val due = minOf(stepDue() ?: Long.MAX_VALUE, lineDue())
        later((due - clock()).coerceAtLeast(atLeast)) { if (mine == timer) tick() }
    }

    /** What is true now, and is not what was said last. */
    private fun line(): TaskLine {
        val words = step
        fun seconds(since: Long) = ((clock() - since) / 1000).toInt()
        val after = TaskLine(words, TaskLine.Kind.AFTER)
        return when {
            words != null && phase == Phase.RUNS && !missed ->
                if (words == said) TaskLine(words, TaskLine.Kind.STILL, seconds(stepAt)) else TaskLine(words, TaskLine.Kind.NOW)
            words != null && phase == Phase.OVER && last != after -> after
            last == null || last?.words != null -> TaskLine(null, TaskLine.Kind.NOW)
            else -> TaskLine(null, TaskLine.Kind.STILL, seconds(taskAt))
        }
    }

    private fun tick() {
        if (current() != task) return
        val now = clock()
        val named = stepDue()?.let { now >= it } == true
        // A sound at the microphone may be the owner's first word, or noise. It holds a line back, but not for ever.
        if (busy(true) && (now < maxOf(silence(STILL_MS), occupied) || busy(false)) || !named && now < lineDue())
            return arm(if (named || now >= lineDue()) RETRY_MS else 1)
        val next = if (named && now < lineDue()) TaskLine(step, TaskLine.Kind.NOW) else line()
        before = Triple(saidAt, last, said)
        val runs = next.words != null && next.kind != TaskLine.Kind.AFTER
        naming = if (runs) next.words else null
        if (runs) {
            said = next.words
            waiting = false
        }
        missed = false
        last = next
        saidAt = now
        asked = now
        speaking = false
        say(next)
        arm()
    }

    /** All times in one place. */
    companion object {
        /** Above Quiet: so long without a word from either side, then one line on what is being done. */
        const val QUIET_MS = 10_000L
        /** The pause after anyone's last word, longer than one between two words. */
        const val BETWEEN_MS = 800L
        /** After a hand-over without a word: longer than a phone call usually takes from there to its warning (3 to 4 s). */
        const val UNSAID_MS = 5_000L
        /** Chatty: how long an update that was asked for may take to be heard before the next one is asked for. */
        const val ANSWER_MS = 4_000L
        /** Quiet: the generic line, then again. The others: so long can a noise hold a line back. */
        const val STILL_MS = 20_000L
        const val AGAIN_MS = 30_000L
        /** While someone else has the voice. */
        const val RETRY_MS = 250L
    }
}
