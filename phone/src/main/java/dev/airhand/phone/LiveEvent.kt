package dev.airhand.phone

/**
 * What the live session overlay can be told. It knows nothing about models, speech or how the screen
 * is operated. Keep this file free of Android types. Areas are in physical screen pixels.
 */
internal data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
    val empty get() = width <= 0 || height <= 0

    fun overlap(other: Box): Long {
        val w = minOf(right, other.right) - maxOf(left, other.left)
        val h = minOf(bottom, other.bottom) - maxOf(top, other.top)
        return if (w <= 0 || h <= 0) 0 else w.toLong() * h
    }

    fun grow(by: Int) = Box(left - by, top - by, right + by, bottom + by)
    operator fun contains(other: Box) =
        other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom
}

internal sealed interface LiveEvent {
    data class Voice(val state: VoiceAgentState) : LiveEvent
    data object Listening : LiveEvent
    data object Thinking : LiveEvent
    /** [note] is a few plain words, such as "Opening Clock". */
    data class Working(val note: String = "") : LiveEvent
    /** The answer is on the screen with its marks, and nothing is running. The words stay as long as the marks. */
    data object Showing : LiveEvent
    /** The person has the screen. A blank [why] says that a touch paused Airhand. */
    data class Paused(val why: String = "") : LiveEvent
    /** While an app is mapped: one line under the icon, and the button in it. */
    data class Mapping(val line: String, val offer: LiveView.Offer = LiveView.Offer.NONE) : LiveEvent { override fun toString() = "Mapping" }
    /** Confirms what the microphone really does. The mute button only asks for a change. */
    data class Muted(val on: Boolean) : LiveEvent
    /** Microphone or speech loudness from 0 to 1. Cheap enough for every audio frame. */
    data class Level(val value: Float) : LiveEvent

    /** The whole utterance so far, replacing the previous one. */
    data class Heard(val text: String, val final: Boolean = true) : LiveEvent
    /** The whole short answer so far. A [question] waits for the person: it stays until they answer, say something new
     * or stop, and never fades on its own. */
    data class Said(val text: String, val final: Boolean = true, val question: Boolean = false,
                    /** The voice model's own spoken words. */ val model: Boolean = false, val localReply: Boolean = false) : LiveEvent
    /** How a task ended. Stays long enough to read, even if an answer follows at once. */
    data class Result(val text: String, val verified: Boolean = true, val recordingId: String? = null,
                      val detail: AnswerCard? = null, val localReply: Boolean = false) : LiveEvent
    /**
     * Something the person must know while it lasts, such as a page that asks for a password. It stays through
     * ordinary progress and for at least its reading time. A blank [text] says that it no longer applies.
     */
    data class Warning(val text: String) : LiveEvent

    /** Everything that is pointed out now. The same id moves, a missing id fades. Empty clears. */
    data class Marks(val marks: List<Mark>) : LiveEvent
    /** Marks fade unless [Marks] sends their new places within half a second. */
    data object ScreenChanged : LiveEvent
    /** What lies over the page, or null for nothing. [front]: the app's window in pixels, which it never leaves. [holes]: the system's own small panels, in thousandths. */
    data class Drawn(val drawing: Drawing?, val front: List<Int> = emptyList(), val holes: List<List<Int>> = emptyList()) : LiveEvent
    /** The keyboard's area, or null when it is hidden. */
    data class Keyboard(val area: Box?) : LiveEvent
}

/** One thing to point out. Touches pass through it. */
internal data class Mark(
    val area: Box, val label: String = "", val circle: Boolean = false,
    val id: String = label,
    /** What an app that is mapped shows next: in the app's green, because nothing is wrong with it. */
    val calm: Boolean = false
)

/** Where Airhand is about to act. Swipes name the way the finger moves. */
internal data class Aim(val area: Box, val touch: Touch = Touch.TAP, /** The control around a touch by position. */ val control: Box? = null) {
    enum class Touch(val dx: Int = 0, val dy: Int = 0) {
        TAP, HOLD, TYPE, SWIPE_UP(dy = -1), SWIPE_DOWN(dy = 1), SWIPE_LEFT(dx = -1), SWIPE_RIGHT(dx = 1)
    }
}

/** Screen pixels and Android uptime from the actual dispatch. Accessibility
 * scroll actions have no finger path, so they use an immediate direction cue. */
internal data class ScrollMotion(val x1: Int, val y1: Int, val x2: Int, val y2: Int,
                                 val duration: Long, val started: Long = 0) {
    fun position(now: Long): Pair<Float, Float> {
        val t = if (duration == 0L) 1f else ((now - started).toFloat() / duration).coerceIn(0f, 1f)
        return x1 + (x2 - x1) * t to y1 + (y2 - y1) * t
    }

    companion object {
        fun action(bounds: List<Int>, direction: Direction, half: Int, now: Long): ScrollMotion? {
            if (bounds.size != 4 || direction !in setOf(Direction.DOWN, Direction.UP)) return null
            val (left, top, right, bottom) = bounds
            if (left >= right || top >= bottom || half <= 0) return null
            val x = (left + right) / 2
            val y = (top + bottom) / 2
            val low = maxOf(top, y - half)
            val high = minOf(bottom - 1, y + half)
            if (low >= high) return null
            return if (direction == Direction.DOWN) ScrollMotion(x, high, x, low, 0, now)
                else ScrollMotion(x, low, x, high, 0, now)
        }
    }
}

/** If a card closes as speech begins, the planner's later picture misses it. Pass only the kind of card. */
internal class ClosedCard(private val photo: Boolean, private val at: Long) {
    /** Null once so much time has passed that the owner's next request is hardly about it. */
    fun told(now: Long) = if (now - at > KEPT_MS) null else
        "When the owner began to speak, a card of $APP_NAME's own with ${if (photo) "a saved photo" else "a written answer"} stood over the screen. " +
            "It closed at that moment, so it is not in the picture."

    companion object { const val KEPT_MS = 30_000L }
}

/** Android's uptime without the time in which nobody could see the words. What comes while the phone is locked still has its whole
 * reading time afterwards. */
internal class ReadingClock(private val uptime: () -> Long) {
    private var away = 0L
    private var since: Long? = null
    fun now() = (since ?: uptime()) - away
    fun hidden() { if (since == null) since = uptime() }
    fun seen() { since?.let { away += uptime() - it }; since = null }
}

/** What the pill shows. Pure, so the order and timing of captions can be tested. */
internal data class LiveView(
    val voice: VoiceAgentState? = null,
    val mode: Mode = Mode.LISTENING, val note: String = "", val muted: Boolean = false,
    val caption: String = "", val kind: Caption = Caption.NONE, val until: Long = 0,
    /** The caption is a question Airhand is waiting on. */
    val question: Boolean = false,
    /** What the person last said, shown above the answer to it. */
    val asked: String = "",
    val detail: AnswerCard? = null,
    /** The card that the owner's newest words or request closed, until that request takes it. */
    val closed: ClosedCard? = null,
    private val next: LiveEvent.Said? = null,
    private val modelCaption: Boolean = false,
    /** The line of a run that maps an app, and the button in it. */
    val line: String = "", val offer: Offer = Offer.NONE,
    /** A warning stays at least until then, even once it no longer applies. */
    private val warnedUntil: Long = 0
) {
    enum class Mode { LISTENING, THINKING, WORKING, PAUSED, SHOWING }
    enum class Offer { NONE, CONTINUE }
    enum class Caption { NONE, HEARD, SAID, DONE, PROBLEM, WARNING }

    /** The page asks for a password or code, and Airhand reads nothing on it, so it is not thinking about the page. */
    val privatePage get() = kind == Caption.WARNING && (mode == Mode.THINKING || mode == Mode.WORKING)

    /** Work in progress. (The screen itself now stays on for the whole call; see LiveOverlay.pillFlags.) */
    val keepsScreenOn get() = mode == Mode.THINKING || mode == Mode.WORKING

    /** Too long for the pill. It gets a card that can be scrolled and dismissed. */
    val card get() = detail != null || kind != Caption.NONE && kind != Caption.HEARD && (caption.length > 90 || '\n' in caption)

    /** The person is reading or scrolling, so the words stay until they are dismissed or replaced. */
    fun pin() = if (kind == Caption.NONE) this else copy(until = 0, next = null)
    fun replacesCard(event: LiveEvent) = detail != null && (event is LiveEvent.Heard ||
        event is LiveEvent.Working || event is LiveEvent.Warning || event == LiveEvent.Thinking || event is LiveEvent.Result)

    /** Closed by what came next. The owner's own button is only [dismissCard]: then there is nothing to tell. */
    fun replaceCard(now: Long) = detail?.let { dismissCard().copy(closed = ClosedCard(it.photo != null, now)) } ?: this

    fun dismissCard() = if (detail != null) copy(detail = null) else dismiss()
    fun dismiss() = copy(caption = "", kind = Caption.NONE, until = 0, next = null)

    private val holding get() = until != 0L && (kind == Caption.DONE || kind == Caption.PROBLEM) || kind == Caption.WARNING

    fun on(event: LiveEvent, now: Long, reading: (String) -> Long = ::readingTime): LiveView =
        step(event, now, reading).let { if (it.question && (it.kind != Caption.SAID || it.caption.isEmpty())) it.copy(question = false) else it }

    private fun step(event: LiveEvent, now: Long, reading: (String) -> Long): LiveView {
        val ticked = tick(now, reading)
        // A long answer survives the spoken caption and its expiry, only until the next request.
        val view = if (ticked.replacesCard(event)) ticked.replaceCard(now)
            // Another request ran, or these words led to a step without the planner: the card belongs to neither any more.
            else if (event is LiveEvent.Working || event is LiveEvent.Result || event == LiveEvent.Listening) ticked.copy(closed = null) else ticked
        return when (event) {
            is LiveEvent.Voice -> view.copy(voice = event.state)
            LiveEvent.Listening -> view.copy(mode = Mode.LISTENING, note = "").let {
                // Words that led nowhere fade after a moment instead of staying forever.
                if (it.kind == Caption.HEARD && it.until == 0L) it.copy(until = now + reading(it.caption)) else it
            }
            LiveEvent.Thinking -> view.copy(mode = Mode.THINKING, note = "").keepHeard()
            is LiveEvent.Working -> view.copy(mode = Mode.WORKING, note = event.note.trim()).keepHeard()
            // The icon stands still while it waits for the owner.
            is LiveEvent.Mapping -> view.copy(mode = if (event.offer == Offer.CONTINUE) Mode.PAUSED else Mode.WORKING, note = "", line = event.line, offer = event.offer)
            LiveEvent.Showing -> view.copy(mode = Mode.SHOWING, note = "", until = 0, next = null)
            is LiveEvent.Paused -> view.copy(mode = Mode.PAUSED, note = event.why.trim())
            is LiveEvent.Muted -> view.copy(muted = event.on)
            is LiveEvent.Heard -> when {
                event.text.isBlank() || view.holding && !event.final -> view
                // The person's words are kept, but the warning stays in view.
                view.kind == Caption.WARNING -> view.copy(asked = event.text.trim())
                else -> view.copy(caption = event.text.trim(), kind = Caption.HEARD, next = null,
                    asked = event.text.trim(),
                    until = if (event.final && view.mode == Mode.LISTENING) now + reading(event.text) else 0)
            }
            is LiveEvent.Said -> when {
                // The voice model's reply is over: its words leave the screen.
                event.text.isBlank() && event.model -> when {
                    view.holding && view.caption == SpokenFinal.FAILED -> view
                    view.kind == Caption.SAID && view.modelCaption -> view.dismiss()
                    view.next?.model == true -> view.copy(next = null)
                    else -> view
                }
                event.text.isBlank() -> view
                view.holding -> view.copy(next = event)
                else -> view.say(event, now, reading)
            }
            is LiveEvent.Result -> if (event.verified && event.detail != null) {
                view.dismiss().copy(detail = event.detail, closed = null, mode = Mode.LISTENING, note = "")
            } else if (event.text.isBlank()) view else {
                // AgentLoop includes its last progress message in a failure.
                // Keep a recent warning on top once, including when it is that suffix.
                val reply = ChatText.plain(event.text.trim())
                val text = if (view.kind == Caption.WARNING && now < view.warnedUntil) {
                    val warning = view.caption
                    when {
                        reply == warning || reply.startsWith("$warning ") || reply.startsWith("$warning\n") -> reply
                        else -> warning + "\n" + reply.removeSuffix(warning).trimEnd()
                    }
                } else reply
                view.copy(caption = text, kind = if (event.verified) Caption.DONE else Caption.PROBLEM,
                    mode = if (view.keepsScreenOn) Mode.LISTENING else view.mode,
                    note = if (view.keepsScreenOn) "" else view.note, next = null, until = now + reading(text))
            }
            is LiveEvent.Warning -> when {
                event.text.isNotBlank() -> if (view.kind == Caption.WARNING && view.caption == event.text.trim()) view
                    else view.copy(caption = event.text.trim(), kind = Caption.WARNING, until = 0,
                        next = view.next ?: (view.takeIf { it.kind == Caption.SAID && (it.until != 0L || it.question) }
                            ?.let { LiveEvent.Said(it.caption, question = it.question, model = it.modelCaption) }),
                        warnedUntil = now + reading(event.text))
                view.kind != Caption.WARNING -> view
                // It no longer applies. It still stays for its reading time, then what waited behind it follows.
                else -> view.copy(until = maxOf(view.warnedUntil, now)).tick(now, reading)
            }
            else -> view
        }
    }

    private fun keepHeard() = if (kind == Caption.HEARD) copy(until = 0) else this


    private fun say(event: LiveEvent.Said, now: Long, reading: (String) -> Long) = copy(
        caption = if (event.final) ChatText.plain(event.text.trim()) else event.text.trim(), kind = Caption.SAID, next = null, question = event.question,
        modelCaption = event.model,
        until = if (event.final && !event.question) now + reading(event.text) else 0)

    fun tick(now: Long, reading: (String) -> Long = ::readingTime): LiveView = when {
        until == 0L || now < until -> this
        next != null -> say(next, now, reading)
        else -> dismiss()
    }

    companion object {
        /** About 170 words a minute after a moment to notice it. */
        /**
         * Lines the pill gives its caption. Words still being heard stay short. A question, result or warning up to
         * the card's length is shown whole, also at font scale 1.3 and 2.0 on the narrow cover display, since its end
         * is often what the person must do.
         */
        fun captionLines(kind: Caption, fontScale: Float): Int =
            if (kind == Caption.HEARD) (if (fontScale >= 1.3f) 6 else 3) else 10

        fun readingTime(text: String): Long = (1_800L + 70L * text.trim().length).coerceIn(4_000L, 60_000L)
    }
}

/** During a voice-model session only the model's words show; everything else goes to the logs. */
internal object VoiceCaptions {
    @Volatile var modelOnly = false
    fun hidden(event: LiveEvent) = modelOnly && when (event) {
        is LiveEvent.Said -> !event.model && !event.localReply
        // An inaudible final guard must explain the failure even in voice-only mode.
        is LiveEvent.Result -> !event.localReply && event.text != SpokenFinal.FAILED && (!event.verified || event.detail == null)
        is LiveEvent.Heard, is LiveEvent.Working, LiveEvent.Thinking,
        is LiveEvent.Warning -> true
        // A touch pauses the task only until the screen is left alone; it resumes by itself.
        // In voice mode no Continue button shows (its Working event was hidden, so the button stayed and seemed dead).
        is LiveEvent.Paused -> true
        else -> false
    }
}
