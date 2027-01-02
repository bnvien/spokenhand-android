package dev.airhand.phone

/**
 * Something is done for the owner while they are still speaking. Today that is one thing: an app that is already certain to be needed
 * is opened. The phone's own recognizer writes the words down as they come ([EarlyStart]); whenever they have changed and stand still for
 * [STILL_MS], the decision model is asked ([EarlyApp]), one question at a time and at most [MOST] for a sentence. An app is opened once for a
 * sentence. GPT Live still says when the request is over, and that request is told what was done for it ([Opened]).
 *
 * Words that came while the model was thinking can go on ("and set a timer"), take it back or change it. The same model says which, with all of
 * them: only an app that it names again is opened. Up to the moment the app goes out, other words in place of those it was asked about,
 * SpokenHand's own words, [stop] and a request end the opening.
 *
 * The owner may speak over SpokenHand. A phone with a poor echo filter then writes SpokenHand's own words down too, such as "opening Folira now", so a
 * sentence that holds two words in a row of what SpokenHand was saying at that moment opens nothing: [saying], empty while it cannot be heard.
 *
 * All of it on one thread. Nothing that was said leaves this class but through [Stage], and the log gets counts and times only.
 */
internal class HeadStart(private val stage: Stage, private val clock: () -> Long, private val later: (Long, () -> Unit) -> Unit, private val log: (String) -> Unit,
    private val saying: () -> String = { "" }) {
    /** The phone, as far as a head start needs it. */
    interface Stage {
        /** Whether something may be done now: no request, no final action, no other call, the screen on, unlocked and shared. */
        fun free(): Boolean
        /** [answered] gets the app that is certain, or null. Closing gives the question up. */
        fun ask(words: String, answered: (String?) -> Unit): AutoCloseable
        /** Opens [app] as a request would. [current] is asked again right before it goes out, on any thread. [done]: whether it was opened. */
        fun open(app: String, words: String, current: () -> Boolean, done: (Boolean) -> Unit)
        /** A request begins. [mine]: what was opened last was opened for it. */
        fun handedOver(mine: Boolean)
    }

    /** What was opened for a request before it was handed over. [front]: what was open before. [coming]: it went out, and the request came before it
     *  was in front. */
    class Opened(val app: String, private val front: String, val coming: Boolean = false) {
        /** It was waited for and did not come to the front. The phone does not open it again by itself: the planner looks and decides. */
        @Volatile var missing = false
        /** For the planner, beside the screen. */
        val told get() = if (missing) "While the owner was still saying this request, the phone sent off the opening of $app for it, but could not confirm that $app came to " +
            "the front. It may still be loading, or it may not have opened. Go by what the screen shows now." else "While the owner was still saying this request, the phone already opened $app for it, so do not open it again. " +
            (if (front.isEmpty()) "Another page" else front) + " was in front when they began to speak. If they mean a page or thing that was open then, it is there and not in $app. " +
            "If $app is not what they want after all, go on as if it had not been opened."
    }

    private class Sentence(val began: Long) {
        /** What earlier parts of it said, up to a pause. */
        var before = ""
        @Volatile var words = ""
        var changed = began
        @Volatile var asked = ""
        var askedAt = 0L
        var questions = 0
        var question: AutoCloseable? = null
        var app: String? = null
        /** [app] is on its way and has not gone out yet, as far as is known. */
        var opening = false
        /** Nothing more is asked about it, and nothing more goes out for it. */
        @Volatile var over = false
        /** What was asked about still stands at its beginning. */
        val fits get() = plain(words).take(plain(asked).size) == plain(asked)
        val grew get() = plain(words) != plain(asked)
        /** SpokenHand could be heard meanwhile, and what it said then, two words at a time. */
        var overVoice = false
        val own = mutableSetOf<Pair<String, String>>()
        /** SpokenHand's own words are in it. */
        var echo = false
        /** The part with the last words is over. */
        var ended = false
        /** Words after a longer silence do not belong to it. While a part goes on that has SpokenHand's words in it, all do. */
        val lasts get() = when { app != null -> KEPT_MS; !echo -> OVER_MS; ended -> AFTER_OWN_MS; else -> Long.MAX_VALUE }
    }
    @Volatile private var sentence: Sentence? = null
    /** For the log, over the whole call: sentences heard while SpokenHand spoke, those of them that opened an app, and those with its own words. */
    var overVoice = 0
        private set
    var openedOver = 0
        private set
    var ownWords = 0
        private set

    /** [text]: the words of the part that is being spoken, all of them each time. [ends]: a pause has ended that part. */
    fun heard(text: String, ends: Boolean) {
        val now = clock()
        var s = sentence
        if (s != null && text.isNotBlank() && now - s.changed > s.lasts) { finish(s); s = null }
        if (s == null) { if (text.isBlank()) return; s = Sentence(now).also { sentence = it } }
        s.ended = ends
        // What follows SpokenHand's words at once may have lost its beginning, such as a "don't".
        if (s.over) { if (s.echo && text.isNotBlank()) s.changed = now; return }
        val whole = "${s.before} ${text.trim()}".trim()
        if (ends) s.before = whole
        val same = plain(whole) == plain(s.words)
        if (!same) { s.words = whole; s.changed = now }
        val of = s
        if (!echoes(s) && !same) later(STILL_MS) { look(of) }
    }

    /** SpokenHand's words can come after the phone has heard them: then what is being asked or opened was for its own words. */
    fun said() { sentence?.let { if (!it.over && (it.question != null || it.opening)) echoes(it) } }

    /** Whether the phone has heard SpokenHand itself. Then nothing more comes of this sentence. */
    private fun echoes(s: Sentence): Boolean {
        val own = plain(saying())
        if (own.isNotEmpty() && !s.overVoice) { s.overVoice = true; overVoice++ }
        s.own += own.zipWithNext()
        if (plain(s.words).zipWithNext().none { it in s.own }) return false
        ownWords++
        s.echo = true
        giveUp(s)
        return true
    }

    private fun giveUp(s: Sentence) {
        s.over = true
        s.question?.close()
        s.question = null
    }

    private fun look(s: Sentence) {
        if (sentence !== s || s.over || s.app != null || s.question != null || clock() - s.changed < STILL_MS || s.words == s.asked ||
            plain(s.words).size < 2 || !stage.free() || echoes(s)) return
        ask(s)
    }

    /** [named]: the app that the model was certain of before the newest words, and [known]: since when the words that name it stood there. */
    private fun ask(s: Sentence, named: String? = null, known: Long = s.changed) {
        if (s.questions >= MOST) return
        val n = ++s.questions
        s.asked = s.words
        s.askedAt = clock()
        var open = true
        fun answered(app: String?) {
            if (!open) return
            open = false
            s.question = null
            if (sentence !== s || s.over || echoes(s)) return
            val go = app != null && s.fits && stage.free()
            log("answer n=$n ms=${clock() - s.askedAt} app=${app != null} fits=${s.fits} free=${stage.free()} again=${named != null}")
            if (!go) return look(s)
            // Once more with all the words, at once. Who goes on speaking has always said more by the second answer, so that one counts.
            if (s.grew && app != named) return ask(s, app, known)
            s.app = app
            s.opening = true
            val at = clock()
            stage.open(checkNotNull(app), s.words, { sentence === s && !s.over && s.fits }) { done ->
                s.opening = false
                log("open done=$done ms=${clock() - at} since_name=${clock() - known} since_start=${clock() - s.began} questions=$n over_voice=${s.overVoice}")
                // Other words may have stopped it, and they can name an app too.
                if (!done) { s.app = null; look(s) } else if (s.overVoice) openedOver++
            }
            wait(s)
        }
        log("ask n=$n words=${plain(s.words).size} since_word=${clock() - known}")
        stage.ask(s.words, ::answered).let { if (open) s.question = it }
        // A late answer is no head start.
        later(LATE_MS) { if (open) { s.question?.close(); answered(null) } }
    }

    /** The app stays, whatever comes. If no request follows, that is counted. */
    private fun wait(s: Sentence) {
        later(s.changed + KEPT_MS - clock()) { if (sentence === s) if (clock() - s.changed >= KEPT_MS) finish(s) else wait(s) }
    }

    /** GPT Live has handed a request over. The words of before belong to it. */
    fun request() {
        val s = sentence
        sentence = null
        s?.question?.close()
        val mine = s?.app != null && clock() - s.changed < KEPT_MS
        log("request opened=$mine since_word=${s?.let { clock() - it.changed } ?: -1} questions=${s?.questions ?: 0} over_voice=${s?.overVoice == true}")
        stage.handedOver(mine)
    }

    /** The owner said stop, the phone was locked or the call is over: nothing more is asked or opened for what was said until then. The recognizer
     *  may write it down only now, so what comes in the next [OVER_MS] counts for nothing either. */
    fun stop() {
        sentence?.let(::finish)
        sentence = Sentence(clock()).apply { over = true }
    }

    /** Nobody listens any more. A request for what was said can still come. */
    fun quiet() {
        val s = sentence ?: return
        giveUp(s)
        if (s.app == null) finish(s)
    }

    private fun finish(s: Sentence) {
        s.question?.close()
        if (sentence === s) sentence = null
        log("no_request opened=${s.app != null} questions=${s.questions}")
    }

    companion object {
        /** So long do the words stand still before a question. */
        const val STILL_MS = 200L
        /** Words after a longer silence begin another sentence. */
        const val OVER_MS = 4_000L
        /** The same after a part with SpokenHand's own words. */
        const val AFTER_OWN_MS = 1_200L
        /** So long after the last word a request can still belong to it. */
        const val KEPT_MS = 8_000L
        const val LATE_MS = 1_500L
        const val MOST = 20

        /** On in every call. A computer can switch it off until the phone restarts, without a new build, to compare:
         * adb shell setprop log.tag.AirhandHeadStart S. */
        val on get() = testOn ?: runCatching { android.util.Log.isLoggable(TAG, android.util.Log.ERROR) }.getOrDefault(true)
        const val TAG = "AirhandHeadStart"
        @Volatile internal var testOn: Boolean? = null
            get() = if (BuildConfig.DEBUG) field else null

        private val gap = Regex("""[^\p{L}\p{N}]+""")
        /** The words without capitals and marks, which the recognizer still changes. */
        internal fun plain(text: String) = text.lowercase().replace("'", "").split(gap).filter { it.isNotEmpty() }
    }
}
