package dev.airhand.phone

/** What the message box shows while the owner dictates: what stood there before, the finished sentences and the one being said. */
internal class DictatedText(before: String) {
    private var done = before
    private var open = ""
    /** Something was said that the recognizer has not finished yet. */
    val unfinished get() = open.isNotEmpty()
    val all get() = join(done, open).take(ChatScreen.MOST)
    /** More was said than a message takes. */
    val cut get() = join(done, open).length > ChatScreen.MOST

    fun partial(words: String) { open = words.trim() }
    /** The finished words of the sentence. Without them what was seen of it stays. */
    fun settle(words: String = open) { done = join(done, words.trim()); open = "" }

    private fun join(a: String, b: String) = if (b.isEmpty() || a.isEmpty() || a.last().isWhitespace()) a + b else "$a $b"
    // The words never reach a log.
    override fun toString() = "DictatedText"
}

/**
 * Dictation into the chat's message box, with the phone's own recognizer and never an online one: the same [AndroidEars] as in a
 * call, sentence after sentence. It ends with [finish], by itself after a pause, or at once with [drop]. It sends nothing.
 * Main thread only. [later] runs something after a time and returns what calls it off.
 */
internal class Dictation(private val page: Page, private val open: () -> Ears, private val later: (Long, () -> Unit) -> (() -> Unit)) {
    interface Page {
        /** All that belongs in the box now. */
        fun words(all: String)
        /** What was said last no longer fits behind them. */
        fun cut()
        fun listening(on: Boolean)
        /** One short line on why it does not work. */
        fun trouble(line: String)
    }

    private var ears: Ears? = null
    private var text = DictatedText("")
    /** The owner is done. Only the last words are still being checked. */
    private var closing = false
    private var ready = false
    private var callOff: () -> Unit = {}

    val on get() = ears != null && !closing

    /** [before]: what stands in the box already. It stays. */
    fun start(before: String) {
        drop()
        text = DictatedText(before)
        ready = false
        val mine = open()
        ears = mine
        page.listening(true)
        endIn(OPENING_MS)
        mine.start(16_000) { if (ears === mine) heard(it) }
    }

    private fun heard(event: Hearing) {
        when (event) {
            Hearing.Ready -> if (!ready) { ready = true; endIn(FIRST_MS) }
            Hearing.SpeechStarted -> endIn(PAUSE_MS)
            is Hearing.Partial -> put { text.partial(event.words) }
            is Hearing.Final -> { put { text.settle(event.words) }; if (closing) drop() }
            // The recognizer gave the sentence up. What the owner saw of it stays.
            Hearing.Lost, Hearing.Rejected -> { text.settle(); if (closing) drop() }
            // The final words follow at once, or not at all. The microphone must not open again.
            Hearing.Restarting -> if (closing) endIn(0)
            is Hearing.Failed -> { drop(); page.trouble(event.explanation) }
            Hearing.Continuing, Hearing.Finishing, is Hearing.Notice -> Unit
        }
    }

    private fun put(change: () -> Unit) {
        val before = text.all
        change()
        if (text.all != before) {
            page.words(text.all)
            endIn(PAUSE_MS)
        }
        if (text.cut) page.cut()
    }

    /** From now on, so long without a new word ends it. */
    private fun endIn(ms: Long) {
        if (closing && ms > 0) return
        callOff()
        callOff = later(ms) { if (closing) drop() else finish() }
    }

    /** The owner is done: the microphone closes, and the words of the last sentence may still get better for a moment. */
    fun finish() {
        val mine = ears ?: return
        if (closing) return
        if (!text.unfinished) return drop()
        callOff()
        callOff = later(CLOSING_MS) { drop() }
        closing = true
        page.listening(false)
        mine.finishTurn()
    }

    /** At once. What stands in the box stays, and nothing more comes. */
    fun drop() {
        val mine = ears ?: return
        val told = closing
        ears = null
        closing = false
        callOff()
        callOff = {}
        mine.close()
        if (!told) page.listening(false)
    }

    companion object {
        /** Without a word for so long, it ends. */
        const val PAUSE_MS = 3_000L
        /** Until the first word there is a little more time. */
        const val FIRST_MS = 5_000L
        private const val OPENING_MS = 10_000L
        const val CLOSING_MS = 1_500L
    }
}
