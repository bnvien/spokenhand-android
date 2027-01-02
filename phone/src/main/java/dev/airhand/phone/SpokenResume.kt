package dev.airhand.phone

/** One voice session. No pictures, gestures, task queue or model-generated owner words.
 * A cancellation only becomes available after the corresponding failed run is delivered. */
internal class SpokenResume(private val now: () -> Long) {
    class Interrupted(
        val run: String, val controls: SessionActions.ControlReview, val app: String, val window: String,
        val action: ActionFacts, private val mark: List<String?>,
        val personal: Boolean, val cited: PersonalFact?, val at: Long, private val recipient: String, private val message: String
    ) {
        // References belong to the fresh screen. Resolve exactly one control from scratch.
        fun resolve(view: ScreenView, apps: List<String>): Decision? {
            if (view.app != app || view.window != window) return null
            return view.items.asSequence().filter { it.tappable && it.enabled && AnnouncedAction.mark(view, it) == mark }.map {
                Decision(Act.Tap(it.ref), if (action.kind == AgentGate.Kind.CALL) "Calling" else "Sending",
                    Effect.COMMIT, recipient = recipient, message = message, kind = action.kind)
            }.filter { AgentGate.finalAction(view, apps, it) == action && SpokenFinal.words(action, view) != null }
                .singleOrNull()
        }
    }

    class Retry(val owner: String, val target: Interrupted, val current: () -> Boolean)
    private class Waiting(val owner: String, val target: Interrupted)
    private var waiting: Waiting? = null
    @Volatile private var revision = Any()
    @Volatile private var checking = false
    fun reviewingInput() { if (checking) revision = Any() }
    fun time() = now()
    @Volatile var guarded = false
        private set

    // Socket receipt can precede the main-thread caption. Track only identities, never
    // words or audio. A late callback may retire only its own generation of the item.
    private val unresolved = mutableMapOf<Any, Any>()
    @Synchronized fun receiving(item: Any = Any()): (() -> Unit)? {
        if (!guarded) return null
        val token = Any()
        unresolved[item] = token
        return { synchronized(this) { if (unresolved[item] === token) unresolved.remove(item) } }
    }
    @Synchronized fun pendingSpeech() = unresolved.isNotEmpty()

    // Both voice adapters use the 24 kHz capture clock. Keep only times, never the audio.
    @Volatile private var samples = 0L
    @Volatile private var began = -1L
    @Volatile private var boundary = -1L
    @Volatile private var voiceStart = -1L
    @Volatile private var voiceEnd = -1L
    @Volatile private var talking = false
    private var lastOutput = -1L
    private var loud = 0L
    private var quiet = 0L
    private val ms get() = samples * 1000 / VoiceSound.RATE

    fun playback(on: Boolean) { talking = on }
    @Synchronized fun protect() {
        unresolved.clear()
        checking = false
        began = ms
        boundary = ms
        guarded = true
    }
    fun stale(end: Long) = end <= began
    fun ended() { boundary = ms }

    // Only a distinct, sustained sound away from model/local playback can corroborate
    // an input transcript. A caption for the noise that caused the veto cannot qualify.
    fun capture(size: Int, strong: Boolean, active: Boolean) {
        val start = ms
        samples += size
        if (!guarded) return
        if (strong && !active) reviewingInput()
        if (active || talking) {
            lastOutput = ms
            quiet = 0
            loud = 0
        } else if (!strong) {
            quiet += size
            loud = 0
        } else {
            if (loud == 0L) {
                val distinct = quiet >= VoiceSound.RATE / 5 && start - maxOf(boundary, lastOutput) >= 200
                voiceStart = if (distinct) start else -1L
            }
            quiet = 0
            loud += size
            if (loud >= VoiceSound.RATE / 10) voiceEnd = ms
        }
    }

    fun fresh(start: Long, end: Long) = start >= boundary && end > start &&
        voiceStart >= boundary && voiceStart < end && voiceEnd > start &&
        voiceEnd > voiceStart && voiceEnd <= end + 100 && ms - end in 0..5_000L

    // Only used to keep an echoed fragment from erasing a pending request. A match
    // never authorizes a task or continuation. Discard these with the pending item.
    @Volatile private var notice = ""
    @Volatile private var feedback = ""
    fun announcing(words: String) { notice = Route.words(words); feedback = "" }
    fun acknowledging(words: String) { feedback = Route.words(words) }
    fun possibleEcho(words: String) = Route.words(words).let { it in notice || it in feedback }
    fun finished() {
        if (waiting == null) {
            notice = ""
            feedback = ""
        }
    }

    fun clear() {
        checking = false
        revision = Any()
        waiting = null
        finished()
    }

    fun offer(owner: String, target: Interrupted) {
        checking = false
        revision = Any()
        waiting = Waiting(owner, target)
    }

    fun take(): Retry? {
        val item = waiting ?: return null
        waiting = null
        finished()
        val generation = revision
        fun current() = generation === revision && now() - item.target.at in 0 until LIMIT
        checking = current()
        return if (checking) Retry(item.owner, item.target, ::current) else null
    }

    companion object {
        const val LIMIT = 30_000L
        const val STOPPED = "There’s no interrupted action I can safely continue. Check the app."
        private val fillers = setOf("", "um", "uh", "hmm", "ah", "er")
        fun filler(words: String) = Route.words(words).split(' ').all { it in fillers }
        // A quoted, hesitant or question-shaped command cannot fall through to a planner retry.
        fun reserved(words: String) = (listOf(words) + OwnName.bare(words).map { it.rest }).any {
            Route.words(it).split(' ').filterNot { word -> word in fillers } == listOf("continue") }
        private val command = Regex("""continue[.!]?""", RegexOption.IGNORE_CASE)
        fun command(text: String) = command.matches(text.trim()) || OwnName.bare(text).any { command.matches(it.rest.trim()) }
    }
}
