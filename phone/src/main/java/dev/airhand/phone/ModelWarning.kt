package dev.airhand.phone

/** One word the phone's recogniser heard in the model's outgoing audio. [startMs] is where the
 *  recogniser says the word began, on the fed stream (sample time, not wall clock). */
internal data class HeardWord(val text: String, val startMs: Long, val formatted: String = "")

/** A local streaming recogniser fed the model's outgoing audio. It listens only: it never
 *  speaks and never cancels anything. */
internal interface PhraseListener : AutoCloseable {
    /** Samples at the playback rate, exactly as accepted for playback, in order. Never blocks. */
    fun audio(samples: ShortArray)
}

/** What a [PhraseListener] reports, from any thread. */
internal interface PhraseEvents {
    /** One closed segment, with each word's start on the fed stream. */
    fun words(words: List<HeardWord>)
    fun failed(cause: String)
    /** The recogniser's running guess for the open segment: text only, no word times. */
    fun partial(text: String) = Unit
}

/** Exact-phrase matching and the end of its last word, from the fed samples themselves. */
internal object PhraseMatch {
    fun tokens(text: String): List<String> = Route.words(text).split(' ').filter { it.isNotEmpty() }

    /** The words Airhand requires the model to say: the announcement's lead sentence.
     *  A call announcement is a single sentence; a message keeps only its lead. */
    fun phrase(words: String): String {
        val trimmed = words.trim()
        return bare(if (trimmed.startsWith("Sending")) trimmed.substringBefore(". ") else trimmed)
    }
    /** A lead that is known by itself. A name in it can have a full stop of its own: "J. Smith". */
    fun bare(lead: String) = lead.trim().trimEnd('.', '…', ' ')

    private class Token(val text: String, val part: Int)

    /** The longest run of the wanted words heard in order, anywhere: a count for diagnosis, never the words. */
    fun bestRun(wanted: List<String>, heard: List<String>): Int {
        var best = 0
        for (i in wanted.indices) for (j in heard.indices) {
            var k = 0
            while (i + k < wanted.size && j + k < heard.size && wanted[i + k] == heard[j + k]) k++
            best = maxOf(best, k)
        }
        return best
    }

    /** The heard word holding the last token of the first exact occurrence, and the start of
     *  the next heard word if one is known. Null when the phrase is not there. */
    fun find(wanted: List<String>, heard: List<HeardWord>): Pair<HeardWord, Long?>? {
        if (wanted.isEmpty()) return null
        val flat = heard.flatMapIndexed { i, w -> tokens(w.text).map { Token(it, i) } }
        for (from in 0..flat.size - wanted.size) {
            if (wanted.indices.all { flat[from + it].text == wanted[it] }) {
                val last = flat[from + wanted.size - 1]
                // The phrase must end where a heard word ends.
                if (tokens(heard[last.part].text).lastOrNull() != wanted.last()) continue
                return heard[last.part] to heard.getOrNull(last.part + 1)?.startMs
            }
        }
        return null
    }

    /**
     * Whether the warning the model spoke named the wanted action and recipient, and the heard word where that
     * evidence ends with the next word's start. The action words must be heard exactly. The recipient passes on
     * the phone's recogniser alone with the same letters ([SoundMatch.strict]); when the provider's transcript of
     * the reply names it word for word, a close sound will do ([SoundMatch.witnessed]). A name the recogniser
     * could not write is not found here: it counts only once the voice has ended ([PhraseSession.namedToTheEnd]).
     * A purchase or other action without a recipient follows the same two steps for its whole phrase: exactly
     * ([SpokenFacts.find]), or close in sound when the transcript says it exactly ([SpokenFacts.sounds]).
     */
    fun verify(wanted: WantedWarning, heard: List<HeardWord>, captionNamed: Boolean,
               settings: MatchSettings = MatchSettings()): Verdict? {
        val flat = SoundMatch.flat(heard)
        val toks = flat.map { it.first }
        fun at(token: Int) = heard[flat[token].second].let { it to heard.getOrNull(flat[token].second + 1)?.startMs }
        wanted.facts?.let { facts ->
            val said = heard.map { it.text.ifEmpty { it.formatted } }
            val own = SpokenFacts.find(facts, said)
            val words = own ?: (if (captionNamed) SpokenFacts.sounds(facts, said) else null) ?: return null
            val first = flat.indexOfFirst { it.second == words.first }
            val last = flat.indexOfLast { it.second == words.last }
            if (first < 0 || last < 0) return null
            return Verdict(at(last), if (own != null) "own" else "witness", SpanMatch(first, last, last, 0.0, 0.0, own != null))
        }
        val span = SoundMatch.best(wanted, toks, settings)
        if (span != null && SoundMatch.strict(span, settings)) return Verdict(at(span.end), "own", span)
        if (!captionNamed) return null
        if (span != null && SoundMatch.witnessed(span, settings)) return Verdict(at(span.end), "witness", span)
        return null
    }

    /** The evidence ends with [found]'s word; its second is the start of the heard word after it, if any.
     *  [code]: "own" (the phone's recogniser alone) or "witness" (with the provider's transcript). */
    class Verdict(val found: Pair<HeardWord, Long?>, val code: String, val span: SpanMatch)

    /** End of the voiced word that starts near [startMs], in ms on the fed stream: the first
     *  [QUIET_MS] of quiet after voice onset, capped by the next word's start plus
     *  [NEXT_WORD_MARGIN_MS]. Null until enough samples have arrived to tell. */
    fun endMs(pcm: ShortArray, size: Int, rate: Int, startMs: Long, nextStartMs: Long?): Long? {
        val frame = rate / 100
        fun rms(at: Int): Double {
            var sum = 0.0
            for (i in at until minOf(size, at + frame)) sum += pcm[i].toDouble() * pcm[i]
            return Math.sqrt(sum / frame)
        }
        val from = (maxOf(0L, startMs) * rate / 1000).toInt()
        val cap = nextStartMs?.let { it + NEXT_WORD_MARGIN_MS }
        if (from + frame > size) return null
        var peak = 0.0
        var at = from
        while (at + frame <= minOf(size, from + rate * 6 / 10)) { peak = maxOf(peak, rms(at)); at += frame }
        val quiet = maxOf(QUIET_FLOOR, peak * QUIET_RATIO)
        // Recognised starts run up to about 110 ms early (lab 5586), so first find the voice.
        at = from
        while (at + frame <= size && rms(at) < quiet) at += frame
        val run = (QUIET_MS / 10).toInt()
        var end: Long? = null
        while (at + frame * run <= size) {
            if ((0 until run).all { rms(at + it * frame) < quiet }) {
                end = at * 1000L / rate + END_MARGIN_MS
                break
            }
            at += frame
        }
        return when {
            end == null -> cap
            cap == null -> end
            else -> minOf(end, cap)
        }
    }

    const val QUIET_MS = 120L
    const val END_MARGIN_MS = 40L
    const val NEXT_WORD_MARGIN_MS = 150L
    private const val QUIET_FLOOR = 150.0
    private const val QUIET_RATIO = 0.1
}

/** The model's outgoing audio for one ticket, from the warning request on. Ties what the
 *  recogniser heard to sample indices accepted for playback. The recogniser's stream is the
 *  accepted samples in order, with silence added while the model is quiet so the recogniser
 *  can close a segment; each run of real samples keeps its playback index. */
internal class PhraseSession(val phrase: String, firstIndex: Long, private val rate: Int,
                             private val now: () -> Long, private val settings: MatchSettings = MatchSettings(),
                             /** Close the lead-in's segment early once a partial names it ([partial]). */
                             private val earlyClose: Boolean = true) : PhraseEvents {
    private val wanted = WantedWarning.of(phrase)
    private val wantedTokens = wanted.fixed + wanted.recipient
    private val caption = StringBuilder()
    private var pcm = ShortArray(rate * 4)
    private var size = 0
    /** Playback index of the first sample this session was given. */
    @Volatile var firstIndex = firstIndex
        private set
    private var expected = firstIndex
    // Runs of real samples: stream offset, playback index, length.
    private val pieces = ArrayList<LongArray>()
    private val heard = mutableListOf<HeardWord>()
    private var verdict: PhraseMatch.Verdict? = null
    private var captionNamed = false
    private var voiceStart = 0L
    // Real samples that came with or after the last voiced packet: the provider's stream went on.
    private var sinceVoice = 0L
    private var padded = 0
    // Content-free counts for the warning's diagnosis (samples are stream offsets).
    private var real = 0L
    private var paddedTotal = 0L
    private var voiceFrom = -1L
    private var voiceTo = -1L
    private var segments = 0
    // Early close: stream positions where a partial first named the wanted lead-in, and where silence was fed.
    private var partials = 0
    private var armedAt = -1L
    private var cutAt = -1L
    /** Stream position (samples) where silence was fed to close the lead-in's segment early, or -1. */
    val cutStream @Synchronized get() = cutAt
    /** Playback index just past the model's last voiced sample; null until it has said anything. */
    @Volatile var voiceEnd: Long? = null
        private set
    /** When the model's first voiced sample was accepted for playback, or -1. */
    @Volatile var voiceStartedAt = -1L
        private set
    @Volatile var listener: PhraseListener? = null
    @Volatile var endIndex: Long? = null
        private set
    @Volatile var recognizedAt = -1L
        private set
    @Volatile var failure: String? = null
        private set
    @Volatile var lastAudioAt = now()
        private set
    @Volatile var heardAnything = false
        private set
    /** The phrase was heard; its end may not be known yet. */
    val matched @Synchronized get() = verdict != null

    /** Called by the playback path when it accepts [samples] starting at [index]. */
    fun output(samples: ShortArray, index: Long) {
        synchronized(this) {
            if (failure != null || endIndex != null) return
            // Playback can accept a packet while the recogniser starts. Count from the first packet delivered here.
            // A gap after that refuses the warning.
            if (pieces.isEmpty() && index > expected) { firstIndex = index; expected = index }
            if (index != expected) return fail("not_tied")
            if (!append(samples)) return
            sinceVoice += samples.size
            voiced(samples, index)
            real += samples.size
            val last = pieces.lastOrNull()
            if (last != null && last[0] + last[2] == (size - samples.size).toLong() && last[1] + last[2] == index) last[2] += samples.size.toLong()
            else pieces += longArrayOf((size - samples.size).toLong(), index, samples.size.toLong())
            expected += samples.size
            lastAudioAt = now()
            padded = 0
        }
        listener?.audio(samples)
        cut()?.let { listener?.audio(it) }
        resolve()
    }

    /**
     * A partial result carries text but no word times, so it never verifies anything by itself. When it already
     * names the wanted action and recipient, the phone stops waiting for the recogniser to close the segment on its
     * own. At the next quiet moment in the model's audio it feeds
     * [CUT_PAD_MS] of silence, the recogniser closes the segment, and the closed segment's words and times decide as
     * before. Everything after the silence is still fed, so a segment that then fails to verify changes nothing.
     */
    override fun partial(text: String) {
        synchronized(this) {
            partials++
            if (!earlyClose || armedAt >= 0 || verdict != null || failure != null || endIndex != null || text.isBlank()) return
            if (PhraseMatch.verify(wanted, heard + HeardWord(text, -1), captionNamed, settings) == null) return
            armedAt = size.toLong()
        }
    }

    /** Called with new samples fed: the silence to feed now, once, or null. */
    private fun cut(): ShortArray? = synchronized(this) {
        if (armedAt < 0 || cutAt >= 0 || failure != null || endIndex != null) return null
        if (!quietTail() && size - armedAt < CUT_WAIT_MS * rate / 1000) return null
        val zeros = ShortArray((CUT_PAD_MS * rate / 1000).toInt())
        if (!append(zeros)) return null
        cutAt = (size - zeros.size).toLong()
        paddedTotal += zeros.size
        zeros
    }

    /** The last [CUT_QUIET_MS] of the stream are quiet in every 10 ms frame: a pause between words. */
    private fun quietTail(): Boolean {
        val frame = rate / 100
        val frames = (CUT_QUIET_MS / 10).toInt()
        if (size < frame * frames) return false
        for (f in 1..frames) {
            val from = size - f * frame
            var sum = 0.0
            for (i in from until from + frame) sum += pcm[i].toDouble() * pcm[i]
            if (Math.sqrt(sum / frame) >= CUT_QUIET_LEVEL) return false
        }
        return true
    }

    /** Silence while the model is quiet, at most [PAD_MS] per pause. */
    fun pad(ms: Long) {
        val zeros = synchronized(this) {
            if (failure != null || endIndex != null || pieces.isEmpty()) return
            val n = minOf(ms * rate / 1000, PAD_MS * rate / 1000 - padded).toInt()
            if (n <= 0) return
            val zeros = ShortArray(n)
            if (!append(zeros)) return
            padded += n
            paddedTotal += n
            zeros
        }
        listener?.audio(zeros)
        resolve()
    }

    /** Voice is any sample past ±[AUDIBLE], as the Live path decides a speech packet. Called after [append]. */
    private fun voiced(samples: ShortArray, index: Long) {
        val last = samples.indexOfLast { it > AUDIBLE || it < -AUDIBLE }
        if (last < 0) return
        val at = (size - samples.size).toLong()
        if (voiceFrom < 0) {
            voiceFrom = at + samples.indexOfFirst { it > AUDIBLE || it < -AUDIBLE }
            voiceStart = index + voiceFrom - at
            voiceStartedAt = now()
        }
        voiceTo = at + last + 1
        voiceEnd = index + last + 1
        sinceVoice = (samples.size - last - 1).toLong()
    }

    /** Playback indices from the first to the last voiced sample. */
    val voiceRange @Synchronized get() = voiceStart until (voiceEnd ?: voiceStart)

    /**
     * A warning whose recipient the phone's recogniser could not write: the transcript alone says who it is.
     * Asked only when the voice has ended and all of it has played. The recogniser must have heard the action words, the voice
     * must have gone on after them, and the provider's stream after the voice (or it broke off on the way).
     */
    @Synchronized fun namedToTheEnd(): Boolean {
        val at = SoundMatch.actionAt(wanted, SoundMatch.flat(heard)) ?: return false
        named = failure == null && SoundMatch.announces(wanted, caption.toString()) &&
            voiceTo - heard[at].startMs * rate / 1000 >= WENT_ON_MS * rate / 1000 && sinceVoice >= STREAM_ON_MS * rate / 1000
        return named
    }
    private var named = false

    /** Counts and stream times only, never words: what was fed, what was heard, and the match state. */
    @Synchronized fun state(): String {
        fun ms(samples: Long) = if (samples < 0) -1 else samples * 1000 / rate
        fun pct(x: Double?) = if (x == null) -1 else Math.round(x * 100)
        val tokens = SoundMatch.flat(heard).map { it.first }
        val v = verdict
        val span = SoundMatch.best(wanted, tokens, settings)
        val start = v?.found?.first?.startMs ?: -1
        return "fed_ms=" + ms(real) + " padded_ms=" + ms(paddedTotal) + " stream_ms=" + ms(size.toLong()) +
            " voice_from_ms=" + ms(voiceFrom) + " voice_to_ms=" + ms(voiceTo) + " segments=" + segments +
            " words=" + tokens.size + " wanted=" + wantedTokens.size + " best_run=" + PhraseMatch.bestRun(wantedTokens, tokens) +
            " sound_pct=" + pct(span?.distance) + " worst_word_pct=" + pct(span?.worstWord) +
            " caption_chars=" + caption.length + " caption_named=" + (if (captionNamed) "yes" else "no") +
            " found=" + (v?.code ?: if (named) "transcript" else "no") + " end_known=" + (if (endIndex != null) "yes" else "no") +
            " word_start_ms=" + start + " partials=" + partials + " armed_ms=" + ms(armedAt) + " cut_ms=" + ms(cutAt)
    }

    /** The words themselves, for the owner's opt-in diagnostic record only: never logcat. */
    @Synchronized fun words(): String {
        val v = verdict
        return "wanted=\"" + phrase + "\" heard=\"" + heard.joinToString(" ") { it.text + "@" + it.startMs } +
            "\" caption=\"" + caption.toString().trim() + "\" verdict=" + (v?.code ?: "none")
    }

    /** The provider's transcript of the model's reply, as it streams. A witness for the words, never for timing. */
    fun caption(text: String) {
        synchronized(this) {
            if (failure != null || endIndex != null || text.isEmpty() || caption.length > MAX_CAPTION) return
            caption.append(text)
            val says = wanted.facts?.let { SpokenFacts.find(it, caption.split(' ', '\n')) != null }
                ?: SoundMatch.captionNames(wanted, SoundMatch.tokens(caption.toString(), folded = false))
            if (says == captionNamed) return
            captionNamed = says
            decide()
        }
        resolve()
    }

    private fun append(samples: ShortArray): Boolean {
        if (size + samples.size > MAX_SECONDS * rate) { fail("too_long"); return false }
        if (size + samples.size > pcm.size) pcm = pcm.copyOf(maxOf(pcm.size * 2, size + samples.size))
        samples.copyInto(pcm, size)
        size += samples.size
        return true
    }

    override fun words(words: List<HeardWord>) {
        synchronized(this) {
            if (words.isNotEmpty()) { heardAnything = true; segments++ }
            heard += words
            decide()
        }
        resolve()
    }

    /** Called with the lock held. */
    private fun decide() {
        if (endIndex == null) PhraseMatch.verify(wanted, heard, captionNamed, settings)?.let { verdict = it }
    }

    override fun failed(cause: String) = synchronized(this) { if (endIndex == null) fail(cause) }

    private fun fail(cause: String) { if (failure == null) failure = cause }

    @Synchronized private fun resolve() {
        if (endIndex != null || failure != null) return
        val (word, next) = verdict?.found ?: return
        val end = PhraseMatch.endMs(pcm, size, rate, word.startMs, next) ?: return
        val stream = end * rate / 1000
        // An end past what was fed is not yet known.
        if (stream > size) return
        // The playback index of that stream position; inside added silence it is the end of the real run before it.
        val piece = pieces.lastOrNull { it[0] <= stream } ?: return fail("not_tied")
        recognizedAt = now()
        endIndex = piece[1] + minOf(stream - piece[0], piece[2])
    }

    companion object {
        const val MAX_SECONDS = 60
        const val PAD_MS = 1_500L
        const val MAX_CAPTION = 2_000
        /** The stream goes on at least this long in silence after a voice that ended by itself. */
        const val STREAM_ON_MS = 1_000L
        /** From the start of the last action word ("calling", "message") to the end of the voice, when a name came behind it. */
        const val WENT_ON_MS = 800L
        /** The Live path's threshold for a speech packet. */
        const val AUDIBLE = 200
        /** A pause this long in the model's audio is where the early close feeds its silence. */
        const val CUT_QUIET_MS = 60L
        /** Frames below this RMS count as quiet (Live's near-silence stays under ±200). */
        const val CUT_QUIET_LEVEL = 150.0
        /** With no pause this long after the partial, the silence is fed anyway. */
        const val CUT_WAIT_MS = 500L
        /** Longer than the recogniser's segment silence ([AndroidPhraseListener.SEGMENT_SILENCE_MS]). */
        const val CUT_PAD_MS = 800L
    }
}

/**
 * One shared safety flow for a pre-action warning spoken in the voice model's own voice
 * (GPT Live 1.2). Airhand keeps control: the action worker blocks
 * here until the exact phrase has actually played on the phone, or refuses with a reason.
 * [SpokenFinal] follows any further speech on the same playback clock after the phrase has played.
 */
internal class ModelWarning(
    private val window: ReadbackWindow,
    private val playback: PlaybackPosition,
    private val rate: Int,
    private val now: () -> Long,
    private val sleep: (Long) -> Unit,
    /** The on-device recogniser for the model's audio, or null when it cannot start. */
    private val recognizer: (PhraseEvents) -> PhraseListener?,
    private val timing: (String) -> Unit = { SpokenFinal.log(it) },
    /** This phone's recogniser gives word timings for fed audio ([WarningCapability]). */
    private val capable: () -> Boolean = { true },
    /** The wanted and heard words of each warning, for the owner's opt-in diagnostic record only, never logcat. */
    private val record: (String) -> Unit = {},
    /** [PhraseSession] early close; off only to measure the flow without it. */
    private val earlyClose: Boolean = true
) {
    /** Ask the model to say [words]; returns once the phrase played, or false with
     *  [ReadbackWindow.Ticket.failure] set to the refusal reason. */
    fun speak(words: String, ticket: ReadbackWindow.Ticket, valid: () -> Boolean, request: (String) -> Boolean): Boolean {
        if (ticket.feedback) return true
        // Reached only with the fallback switched off: never dispatch on an unverifiable warning.
        if (!capable()) return refuse(ticket, "no_word_timing")
        val phrase = if (ticket.lead.isEmpty()) PhraseMatch.phrase(words) else PhraseMatch.bare(ticket.lead)
        // The single on-device recogniser moves from the microphone to the model's audio.
        // The microphone keeps running; its frames wait for the Stop recogniser.
        window.lend(ticket)
        val session = PhraseSession(phrase, playback.acceptedSamples, rate, now, earlyClose = earlyClose)
        val listener = try { recognizer(session) } catch (_: Exception) { null }
        var verified = false
        fun accept(played: Long, through: Long): Boolean {
            timing("warning_state outcome=matched ${session.state()}")
            runCatching { record("outcome=matched " + session.words()) }
            ticket.playback = playback
            ticket.phraseThrough = through
            ticket.phraseEnd = played
            verified = true
            return true
        }
        try {
            if (listener == null) return refuse(ticket, "recognizer_unavailable", session)
            session.listener = listener
            if (!window.tap(ticket, session)) return refuse(ticket, "stopped", session)
            val asked = now()
            timing("warning_requested chars=${words.length}")
            if (!valid() || !request(words)) return refuse(ticket, if (valid()) "request_failed" else "stopped", session)
            var voiceLogged = false
            var cutLogged = false
            // The voiced end the quiet time counts from, when it played, and how long ago (-1 while it has not).
            var quietFor: Long? = null
            var quietFrom = 0L
            var quiet = -1L
            var moves = playback.moves
            while (true) {
                if (!valid() || ticket.interrupted) return refuse(ticket, "stopped", session)
                // At every moment, not only at the end: the keys can turn the volume off and on again meanwhile.
                if (playback.zeroVolume) return refuse(ticket, "muted", session)
                session.failure?.let { return refuse(ticket, it, session) }
                if (!voiceLogged && session.voiceStartedAt >= 0) {
                    voiceLogged = true
                    timing("warning_voice first_ms=${session.voiceStartedAt - asked}")
                }
                if (!cutLogged && session.cutStream >= 0) {
                    cutLogged = true
                    timing("phrase_cut after_request_ms=${now() - asked} cut_ms=${session.cutStream * 1000 / rate}")
                }
                val end = session.endIndex
                // The phrase can end with the last sample there is. No later one may ever come, so then that one tells.
                val played = end?.let { playback.playedAt(if (it < playback.acceptedSamples) it else it - 1) }
                // Read after [played]: the end of the words may have been lost with the earbuds, so nothing is done.
                val moved = playback.moves
                if (session.voiceStartedAt < 0) moves = moved
                if (moved != moves) {
                    ticket.interrupted = true
                    return refuse(ticket, "output_changed", session)
                }
                if (end != null && played != null) {
                    if (played < 0) return refuse(ticket, "clipped", session)
                    timing("phrase_matched recognizer_latency_ms=${session.recognizedAt - played} " +
                        "end_offset_ms=${(end - session.firstIndex) * 1000 / rate}")
                    timing("phrase_played ago_ms=${now() - played}")
                    return accept(played, end - 1)
                }
                // Also for a phrase that is known and never reported as played.
                if (now() - asked > TIMEOUT_MS) return refuse(ticket, "timeout", session, quiet)
                if (end == null) {
                    // Live streams near-silent packets for as long as it says nothing, so the
                    // model is quiet once its last voiced sample has played, not once packets stop.
                    val voiceEnd = session.voiceEnd
                    val lastPlayed = voiceEnd?.let { playback.playedAt(it - 1) }
                    if (voiceEnd == null) {
                        if (now() - asked > NO_VOICE_MS) return refuse(ticket, "no_voice", session)
                    } else if (lastPlayed != null) {
                        // A flushed tail never plays: count from when that was seen.
                        if (quietFor != voiceEnd) { quietFor = voiceEnd; quietFrom = if (lastPlayed < 0) now() else lastPlayed }
                        quiet = now() - quietFrom
                        // Nothing in between may have been flushed either: looked at every 50 ms.
                        if (quiet >= PhraseSession.STREAM_ON_MS && lastPlayed >= 0 && session.namedToTheEnd() &&
                            (session.voiceRange step rate / 20L).none { (playback.playedAt(it) ?: 0L) < 0 }) return accept(lastPlayed, voiceEnd - 1)
                        if (quiet >= DECIDE_MS) return refuse(ticket, when {
                            session.matched -> "phrase_end_unknown"
                            session.heardAnything -> "phrase_mismatch"
                            else -> "phrase_not_heard"
                        }, session, quiet)
                    } else quiet = -1
                }
                // Let the recogniser close a segment while the model is quiet.
                if (now() - session.lastAudioAt >= PAD_AFTER_MS) session.pad(POLL_MS * PAD_SPEED)
                sleep(POLL_MS)
            }
        } finally {
            window.untap(ticket, session)
            listener?.let { runCatching { it.close() } }
            // Give the recogniser back to the microphone only when the action may still go ahead.
            if (verified) window.reclaim(ticket)
        }
    }

    private fun refuse(ticket: ReadbackWindow.Ticket, reason: String, session: PhraseSession? = null, quiet: Long = -1): Boolean {
        ticket.failure = reason
        timing("warning_refused reason=$reason")
        // Which of the possible causes held: fed audio, recogniser output, match and end state.
        if (session != null) {
            timing("warning_state outcome=$reason quiet_ms=$quiet ${session.state()}")
            runCatching { record("outcome=$reason " + session.words()) }
        }
        return false
    }

    companion object {
        const val POLL_MS = 10L
        const val PAD_AFTER_MS = 200L
        const val PAD_SPEED = 3L
        /** The longest wait while the model keeps talking without the phrase. */
        const val TIMEOUT_MS = 20_000L
        /** After the model's last voiced sample played, without a verified phrase: about 0.8 s for the
         *  recogniser to close its segment (lab 5586) plus margin. */
        const val DECIDE_MS = 2_000L
        /** Maximum wait for the first voiced sample after a request. */
        const val NO_VOICE_MS = 6_000L

        /** When this phone's recogniser cannot give word timings, or one
         *  warning in the model's voice cannot be verified, speak the warning with the local Android
         *  speech path exactly as in 1.6.0. False refuses those calls and messages instead. */
        const val LOCAL_WARNING_FALLBACK = true

        /** Put before the warning's words when a model is asked to say them. */
        const val SAY_EXACTLY = "Say these exact words, word for word, and nothing else: "

        /** Refusals that mean the phrase could not be verified: no answer in time, not heard, other words, an
         *  end that never became known, or a recogniser that failed. A Stop, a cut-off or muted phrase, a
         *  request the model never got, and audio that could not be tied to playback are not among them. */
        fun unverified(reason: String?) = reason != null && (reason in UNVERIFIED || reason.startsWith("android_"))
        private val UNVERIFIED = setOf("timeout", "no_voice", "phrase_mismatch", "phrase_not_heard", "phrase_end_unknown",
            "recognizer_unavailable", "no_word_timing", "absent", "start", "pipe", "pipe_write", "ended")

        /** Whether this run's warning is spoken in the model's voice. Decided once per run. */
        fun modelVoice(warning: ModelVoiceWarning?, fallback: Boolean = LOCAL_WARNING_FALLBACK) =
            warning != null && (warning.verifiable || !fallback)
    }
}
