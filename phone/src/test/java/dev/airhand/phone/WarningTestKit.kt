package dev.airhand.phone

/** A recogniser stand-in. Tests decide what it reports and when; it never sees content. */
internal class ScriptedPhrase : PhraseListener {
    lateinit var events: PhraseEvents
    var fedSamples = 0L
    var closed = false
    /** Where on the fed stream a run of at least half a second of digital silence began (the early close). */
    val silences = mutableListOf<Long>()
    var onSilence: (() -> Unit)? = null
    override fun audio(samples: ShortArray) {
        if (closed) return
        if (samples.size >= Speech.RATE / 2 && samples.all { it.toInt() == 0 }) { silences += fedSamples; onSilence?.invoke() }
        fedSamples += samples.size
    }
    fun partial(text: String) = events.partial(text)
    override fun close() { closed = true }
    fun hear(vararg words: Pair<String, Long>) = events.words(words.map { HeardWord(it.first, it.second) })
}

/** Playback with a test clock: drains in real time and remembers when each accepted sample played. */
internal class PlaybackLog(private val rate: Int) {
    var accepted = 0L
    var played = 0L
    private val segments = ArrayList<LongArray>()
    private val dropped = ArrayList<LongRange>()
    fun accept(n: Int): Long = accepted.also { accepted += n }
    fun drain(fromMs: Long, toMs: Long) {
        val n = minOf(accepted - played, (toMs - fromMs) * rate / 1000)
        if (n <= 0) return
        segments += longArrayOf(played, played + n, fromMs)
        played += n
    }
    fun flush() {
        if (accepted > played) dropped += played until accepted
        played = accepted
    }
    var moves = 0
    /** A new track goes on at [head], which the old one had taken [ahead] of what was heard: all before it counts as played now. */
    fun move(ahead: Int, now: Long) {
        val head = minOf(accepted, played + ahead)
        // Every index up to there answers with the time of the change, as after AndroidVoiceAudio.follow.
        moved = head to now
        played = head
        moves++
    }
    private var moved = 0L to 0L
    fun playedAt(index: Long): Long? {
        if (index < moved.first) return moved.second
        segments.lastOrNull { index >= it[0] && index < it[1] }?.let { return it[2] + (index - it[0]) * 1000 / rate }
        return if (dropped.any { index in it }) -1 else null
    }
    val pending get() = (accepted - played).toInt()
}

/** The microphone's Stop recogniser stand-in. */
internal class FakeStopListener : StopListener {
    override var available = true
    var live = 0
    var replayed = -1
    override var caughtUp = true
    override fun audio(samples: ShortArray, rate: Int) { live += samples.size }
    override fun unavailable(cause: String) { available = false }
    override fun replay(frames: List<ShortArray>, rate: Int) { replayed = frames.sumOf { it.size } }
    override fun close() { available = false }
}

internal object Speech {
    const val RATE = 24_000
    fun voiced(ms: Int) = ShortArray(RATE * ms / 1000) { if (it % 2 == 0) 4000 else -4000 }
    fun quiet(ms: Int) = ShortArray(RATE * ms / 1000)
    /** The near-silence a voice model streams while it says nothing: never past ±200. */
    fun hush(ms: Int) = ShortArray(RATE * ms / 1000) { if (it % 2 == 0) 60 else -60 }
    fun join(vararg parts: ShortArray) = ShortArray(parts.sumOf { it.size }).also { out ->
        var at = 0
        for (p in parts) { p.copyInto(out, at); at += p.size }
    }
}
