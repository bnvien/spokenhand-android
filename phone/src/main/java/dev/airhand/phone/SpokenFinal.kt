package dev.airhand.phone

import java.util.concurrent.atomic.AtomicReference

internal interface StopListener : AutoCloseable {
    val available: Boolean
    fun audio(samples: ShortArray, rate: Int)
    fun unavailable(cause: String)
    /** Microphone frames heard while the recogniser listened to the model's warning.
     *  Replayed faster than real time, ahead of live frames, until caught up. */
    fun replay(frames: List<ShortArray>, rate: Int) = frames.forEach { audio(it, rate) }
    /** False while a replayed backlog is still being fed. */
    val caughtUp: Boolean get() = true
    /** Speech that began in time and is not checked yet. */
    val pending: Boolean get() = false
}

/** One overlay per conversation. An interruption latches for precisely one announced action. */
internal class ReadbackWindow {
    class Ticket(val announcement: Ticket? = null) {
        val feedback get() = announcement != null
        @Volatile var voiceStopped = false
        /** What this ticket says aloud, kept only while it is open, so its echo is not taken for the owner ([SpokenStop]). */
        @Volatile var said = ""
        /** That up to a message's own text: who it goes to, and all that is checked. Empty when it is not known apart. */
        @Volatile var lead = ""
        @Volatile var kind: AgentGate.Kind? = null
        @Volatile var listener: StopListener? = null
        /** Listens beside [listener] from the first word of the warning ([SmallStopListener]). */
        @Volatile var second: StopListener? = null
        @Volatile var failure = "engine"
        var timing: (String) -> Unit = { SpokenFinal.log(it) }
        // All playback measurements use the action worker's monotonic clock.
        // A queued write is not audio. Count only frames Android reports played.
        private var start = 0L
        private var first: Long? = null
        private var drained: Long? = null

        fun startAudio(at: Long, characters: Int) {
            start = at
            timing("announcement_start chars=$characters")
        }

        fun played(at: Long, frames: Int, complete: Boolean) {
            if (feedback || frames <= 0) return
            if (first == null) {
                first = at
                timing("announcement_audio first_audio_ms=${at - start}")
            }
            if (complete) drained = at
        }

        fun endAudio() {
            val duration = drained?.let { it - checkNotNull(first) }
            timing("announcement_end spoken_ms=${duration ?: -1}")
        }

        val after = mutableListOf<() -> Unit>()
        @Volatile var interrupted = false
        @Volatile var recognized = false
        @Volatile var withdrawn = false
        @Volatile var playing = false
        @Volatile var stopWindow = LongRange.EMPTY
        @Volatile var speechPending = false
            private set

        // The action worker opens the interval only after playback drains. Main-thread
        // callbacks can finish the pending segment in grace, never start another wait.
        fun speech(pending: Boolean, at: Long) {
            if (!pending || at in stopWindow) speechPending = pending
        }
        @Volatile var lastStopFrame: Long? = null
        /** How long Stop had not been drawn when an action was refused for it. */
        @Volatile var stopLate: Long? = null
        @Volatile var stopUnavailable = false
        /** The warning is spoken in the voice model's own voice (not the local speech path). */
        @Volatile var modelVoice = false
        /** When the warning phrase actually played, on the action worker's clock. */
        @Volatile var phraseEnd: Long? = null
        var playback: PlaybackPosition? = null
        var phraseThrough = -1L
        @Volatile var lastVoice = -1L
        @Volatile var newTurn = false
        @Volatile internal var phrase: PhraseSession? = null
        // Microphone frames kept while the one on-device recogniser hears the model's warning.
        internal var buffering = false
        internal val backlog = ArrayList<ShortArray>()
        internal var backlogSamples = 0
        internal var backlogRate = 24_000
    }

    private val current = AtomicReference<Ticket?>()
    @Volatile var resume: SpokenResume? = null
    @Volatile var flush: (() -> Unit)? = null
    // Android acceptance and the audio-mode listener run on main. The latter
    // can beat the worker's post-click observation or arrive after window.end().
    var onCallAccepted: (() -> Unit)? = null
    fun dispatched(kind: AgentGate.Kind?, accepted: Boolean) {
        if (!accepted) return
        val what = kind ?: current.get()?.kind
        out(what)
        if (what == AgentGate.Kind.CALL) onCallAccepted?.invoke()
    }
    /** From here on it may be done. The look that tells takes a second or more, and a lock or a Stop can come within it. */
    fun out(kind: AgentGate.Kind?) { if (kind != null) { dispatchedFinal = kind to false; wentOn = false } }
    /** The task has begun something else since the action went out. */
    @Volatile private var wentOn = false
    fun stepBegins() { wentOn = dispatchedFinal != null }
    /** What a Stop is answered with when an action had gone out. Null when none had. */
    val late get() = dispatchedFinal?.let { (kind, done) ->
        if (wentOn) "Stopped. " + SpokenFinal.already(kind, done) else SpokenFinal.tooLate(kind, done) }
    @Volatile var listen: ((Ticket) -> StopListener)? = null
    /** The second listener, or null where there is none. Whatever one of the two hears stops. */
    @Volatile var listenToo: ((Ticket) -> StopListener?)? = null
    /** The announced action this task dispatched, and whether it was observed done; null before any. A Stop
     *  heard after it is too late, and the task's answer must say so rather than "Cancelled". Cleared per task and by the
     *  next warning, whose action has not gone out. */
    @Volatile var dispatchedFinal: Pair<AgentGate.Kind, Boolean>? = null
    /** A final step of this task was announced and has not gone out. */
    val unsent get() = announced && dispatchedFinal == null
    @Volatile private var announced = false
    /** A new task has announced and dispatched nothing. */
    fun newTask() { dispatchedFinal = null; announced = false }
    /** The ticket currently holding Stop, if any. Playback may pass the readback gate only for this ticket. */
    val currentTicket get() = current.get()
    /** Fired only when a Stop is verified before dispatch. The Live path uses it to
     *  give the model the confirmed cancellation fact; Android already controls the action. */
    @Volatile var onStoppedConfirmed: ((AgentGate.Kind) -> Unit)? = null
    fun captureUnavailable() = current.get()?.listener?.unavailable("capture")
    val active get() = current.get() != null
    /** Only a warning spoken by the local Android speech path holds the model's ordinary audio,
     *  exactly as in 1.6.0. A warning in the model's own voice never drops or flushes it. */
    val holdsModelAudio get() = current.get()?.modelVoice == false

    /** Keep following this warning after the recogniser returns to the microphone.
     * Live keeps sending quiet packets and can resume speaking during the countdown. */
    fun output(samples: ShortArray, index: Long) {
        val ticket = current.get() ?: return
        if (!ticket.modelVoice || ticket.feedback) return
        val last = samples.indexOfLast { it !in -PhraseSession.AUDIBLE..PhraseSession.AUDIBLE }
        if (last >= 0 && !ticket.newTurn) ticket.lastVoice = index + last
        ticket.phrase?.output(samples, index)
    }
    /** A question after the warning starts a new turn. Speaking over it leaves it playing. */
    fun newSpeech() {
        val ticket = current.get() ?: return
        if (ticket.phraseEnd != null && ticket.playback?.sounding == false) ticket.newTurn = true
    }
    /** The provider's transcript of the model's own speech. Only the ticket's warning session reads it. */
    fun caption(text: String) { current.get()?.phrase?.caption(text) }
    fun tap(ticket: Ticket, session: PhraseSession): Boolean = synchronized(ticket) {
        if (!owns(ticket)) return false
        ticket.phrase = session
        true
    }
    fun untap(ticket: Ticket, session: PhraseSession) = synchronized(ticket) {
        if (ticket.phrase === session) ticket.phrase = null
    }
    /** The single on-device recogniser leaves the microphone; keep the microphone's frames. */
    fun lend(ticket: Ticket) {
        val old = synchronized(ticket) {
            ticket.buffering = true
            ticket.listener.also { ticket.listener = null }
        }
        old?.let { runCatching { it.close() } }
    }
    /** Back to the microphone: replay what was said meanwhile, then listen live. */
    fun reclaim(ticket: Ticket) = synchronized(ticket) {
        val frames = ArrayList(ticket.backlog)
        ticket.backlog.clear()
        ticket.backlogSamples = 0
        ticket.buffering = false
        if (!owns(ticket)) return@synchronized
        val listener = try {
            listen?.invoke(ticket).also { if (it == null) ticket.timing("recognizer_unavailable cause=no_capture") }
        } catch (_: Exception) {
            ticket.timing("recognizer_unavailable cause=start")
            null
        } ?: return@synchronized
        ticket.listener = listener
        ticket.timing("stop_replay backlog_ms=" + frames.sumOf { it.size } * 1000L / ticket.backlogRate)
        listener.replay(frames, ticket.backlogRate)
    }
    // An aim queued before or during readback must not hide Stop when it eventually runs.
    @Volatile private var aimEpoch = Any()
    fun aimToken(): Any? = if (active) null else aimEpoch
    fun allowsAim(token: Any?) = token === aimEpoch && !active
    @Synchronized fun begin() = Ticket().takeIf { current.compareAndSet(null, it) }?.also {
        announced = true
        dispatchedFinal = null
        aimEpoch = Any()
        resume?.protect()
    }
    fun stopFrame(ticket: Ticket, usable: Boolean, now: Long) {
        if (!owns(ticket)) return
        if (usable) ticket.lastStopFrame = now else {
            ticket.stopUnavailable = true
            ticket.interrupted = true
        }
    }
    /** The main thread draws while the action's thread asks. A frame that came after [now] was read is the newest there can be:
     *  taken for none, it once refused an action although Stop was there. */
    fun stopReady(ticket: Ticket, now: Long) = owns(ticket) &&
        ticket.lastStopFrame?.let { frame -> (now - frame < 500L).also { if (!it) ticket.stopLate = now - frame } } == true
    fun owns(ticket: Ticket) = current.get() === ticket && !ticket.interrupted
    // Let both voice paths keep streaming and assembling the owner's words. Hold only
    // the handoff derived from those words, until dispatch or cancellation has finished.
    @Synchronized fun afterAction(job: () -> Unit): Boolean {
        val ticket = current.get() ?: return false
        (ticket.announcement ?: ticket).after += job
        return true
    }

    fun end(ticket: Ticket) {
        val old = ticket.announcement ?: ticket
        synchronized(this) {
            if (!current.compareAndSet(ticket, null)) return
            resume?.ended()
        }
        if (!old.withdrawn) old.after.forEach { it() }
        old.after.clear()
    }
    fun interrupt() {
        val ticket = current.get() ?: return
        withdraw(ticket)
    }
    private fun withdraw(ticket: Ticket) {
        ticket.withdrawn = true
        ticket.interrupted = true
        ticket.announcement?.withdrawn = true
    }
    // Called only for the whole brake recognized by a transport. Task cleanup may
    // arrive after local recognition or during the speech-only acknowledgement.
    fun voiceStop() {
        val ticket = current.get() ?: return
        (ticket.announcement ?: ticket).voiceStopped = true
        recognized(ticket, "transcript")
    }

    fun recognized(ticket: Ticket, source: String) = synchronized(ticket) {
        if (ticket.feedback || !owns(ticket)) return@synchronized
        ticket.recognized = true
        ticket.interrupted = true
        ticket.timing("stop_recognized source=$source")
    }

    fun feedback(old: Ticket): Ticket? = Ticket(announcement = old).also { it.modelVoice = old.modelVoice }.takeIf {
        old.recognized && !old.withdrawn && current.compareAndSet(old, it)
    }
    /**
     * While a warning or its Stop window is open, a sentence that contains the word is a stop too ([SpokenStop]). Once
     * the action is stopped, only a sentence that ends there is: "No, stop" said twice is no new request, and "Stop, send
     * it to Ben" is.
     */
    fun hearsStop(words: String) = stops(words, false)
    /** The same for the second listener, which hears a sound before the whole word is known ([SpokenStop.heard]). */
    fun hearsBegun(words: String) = stops(words, true)
    private fun stops(words: String, begun: Boolean): Boolean {
        val ticket = current.get() ?: return false
        val stopped = ticket.feedback || ticket.interrupted
        return SpokenStop.heard(words, (ticket.announcement ?: ticket).said, begun) && (!stopped || SpokenStop.last(words))
    }

    fun typedStop(words: String): Boolean {
        val ticket = current.get() ?: return false
        withdraw(ticket)
        return LiveVoiceTurns.brake(words)
    }

    // Only offsets on the microphone clock. Never retain the announcement or the input.
    @Volatile private var echoFrom = Long.MAX_VALUE
    @Volatile private var echoUntil = -1L
    @Volatile private var previousEcho = LongRange.EMPTY
    /** What the phone said there has a goodbye in it, such as a message's text. Only then can one heard over it be its echo. */
    @Volatile var goodbyeAloud = false
        private set
    private var capturedMs = 0L
    fun overlapsPlayback(start: Long, end: Long): Boolean {
        val previous = previousEcho
        return start <= echoUntil && end >= echoFrom ||
            !previous.isEmpty() && start <= previous.last && end >= previous.first
    }

    /** Gets a copy of the call's sound too, while the phone listens along ([EarlyStart]). Null: nobody does. */
    @Volatile var along: ((ShortArray, Int) -> Unit)? = null

    fun microphone(samples: ShortArray, rate: Int = 24_000) {
        along?.invoke(samples, rate)
        val ticket = current.get()
        // Never call the listener while holding the ticket: its recogniser reports a Stop while holding the
        // listener and then takes the ticket (recognized). Holding both in opposite order froze the lab probe.
        // reclaim() queues the backlog before it publishes the listener, so live frames still follow it.
        val live = if (ticket == null) null else synchronized(ticket) {
            val listener = ticket.listener
            if (listener == null && ticket.buffering && ticket.backlogSamples + samples.size <= BACKLOG_SECONDS * rate) {
                ticket.backlog += samples.copyOf()
                ticket.backlogSamples += samples.size
                ticket.backlogRate = rate
            }
            listener
        }
        live?.audio(samples, rate)
        ticket?.second?.audio(samples, rate)
        // The separate Continue path corroborates a fresh utterance AFTER interruption.
        val strong = ticket == null && resume?.guarded == true && samples.isNotEmpty() &&
            samples.sumOf { it.toLong() * it } >= 400L * 400 * samples.size
        resume?.capture(samples.size, strong, ticket != null)
        val next = capturedMs + samples.size * 1000L / rate
        if (ticket?.playing == true) {
            if (capturedMs > echoUntil) {
                previousEcho = echoFrom..echoUntil
                echoFrom = capturedMs
                goodbyeAloud = Goodbye.within((ticket.announcement ?: ticket).said)
            }
            echoUntil = next + 150 // allow for the acoustic tail after playback stops
        }
        capturedMs = next
    }

    companion object { const val BACKLOG_SECONDS = 30 }
}

internal data class InterruptedFinal(val kind: AgentGate.Kind, val acknowledged: Boolean)

/** The playback implementation returns true only after the matching audio has drained.
 * All waits run on the existing serialized action worker. No timer ever dispatches a tap. */
internal class SpokenFinal(
    val window: ReadbackWindow,
    private val now: () -> Long,
    private val sleep: (Long) -> Unit,
    private val prepare: (ReadbackWindow.Ticket) -> Boolean,
    private val audible: (String, ReadbackWindow.Ticket, () -> Boolean) -> Boolean,
    val available: () -> Boolean = { true },
    val beforeTap: () -> Boolean = { true },
    private val feedback: Boolean = false,
    private val unavailableCause: () -> String = { "session_unavailable" },
    /** True when this run's warning is spoken in the voice model's own voice. Decided once per run. */
    private val modelVoice: () -> Boolean = { false },
    private val timing: (String) -> Unit = { log(it) },
    /** A model-voice warning that could not be verified is spoken once by the local speech path. */
    private val localFallback: Boolean = ModelWarning.LOCAL_WARNING_FALLBACK
) {
    // The first ticket stays irreversibly cancelled. A fresh, speech-only ticket
    // cannot dispatch, restart itself, or outlive the current request.
    private fun acknowledge(old: ReadbackWindow.Ticket, line: String, current: () -> Boolean): Boolean {
        if (!feedback || old.withdrawn || !current() || !available()) return false
        val ticket = window.feedback(old) ?: return false
        window.resume?.acknowledging(line)
        fun valid() = window.owns(ticket) && !old.withdrawn && current() && available() &&
            (ticket.lastStopFrame == null || window.stopReady(ticket, now()))
        return try {
            valid() && prepare(ticket) && valid() && audible(line, ticket, ::valid) && valid()
        } finally { window.end(ticket) }
    }

    fun run(words: String, current: () -> Boolean, kind: AgentGate.Kind? = null,
            feedbackCurrent: (ReadbackWindow.Ticket) -> Boolean = { current() },
            announcement: AnnouncedAction? = null,
            /** [words] up to a message's own text. Empty: found in them. */
            lead: String = "",
            /** The owner was asked instead and said yes ([HeldStep]): nothing is announced or waited for. */
            agreed: Boolean = false, dispatch: (() -> Boolean) -> Done): Done {
        // The one way to every final action. Without an announcement in the owner's language there is none but by their yes.
        if (!Languages.now.announces && !agreed) return Done.Refused(LAST_TAP, untouched = true).also { timing("outcome=last_tap") }
        var outcome: String? = "announcement_failed"
        var reason: String? = null
        val ticket = window.begin() ?: return Done.Refused(INTERRUPTED, untouched = true).also {
            timing("outcome=stopped")
        }
        ticket.timing = timing
        ticket.said = words
        ticket.lead = lead
        ticket.kind = kind
        ticket.modelVoice = runCatching(modelVoice).getOrDefault(false)
        // The local path keeps its 1.6.0 log lines exactly.
        if (ticket.modelVoice) timing("warning_route voice=model")
        window.resume?.announcing(words)
        // Never a reason to fail: without it the present way listens alone.
        ticket.second = try { window.listenToo?.invoke(ticket) } catch (_: Throwable) { null }
        fun releaseListener() {
            ticket.second?.let { runCatching { it.close() } }
            ticket.second = null
            val listener = ticket.listener ?: return
            ticket.listener = null
            runCatching { listener.close() }
        }
        fun valid(): Boolean {
            if (!window.owns(ticket) || !current()) return false
            if (!available()) {
                ticket.failure = unavailableCause()
                return false
            }
            if (ticket.lastStopFrame != null && !window.stopReady(ticket, now())) {
                ticket.failure = "stop_control"
                return false
            }
            return true
        }
        // When the phrase in the model's voice cannot be verified
        // (timeout, not heard, mismatch, recogniser failure), speak the warning once in the phone's own
        // voice, exactly as in 1.6.0, and keep the normal Stop window. A Stop, a cut-off or muted phrase,
        // or a model that could not be asked still refuses. The recogniser returns to the microphone and
        // first replays what the owner said while it listened to the model.
        fun spokenLocally(): Boolean {
            val cause = ticket.failure
            if (!localFallback || !ticket.modelVoice || !ModelWarning.unverified(cause) || !valid()) return false
            timing("warning_fallback voice=local cause=$cause")
            ticket.modelVoice = false
            ticket.failure = "playback_flush"
            window.flush?.invoke()
            ticket.failure = "stop_control"
            window.reclaim(ticket)
            if (!valid()) return false
            ticket.failure = "engine"
            ticket.startAudio(now(), words.codePointCount(0, words.length))
            return audible(words, ticket, ::valid)
        }
        fun refused(preDispatch: Boolean = true): Done.Refused {
            releaseListener()
            ticket.playing = false
            // Muting the live session also withdraws the ticket. Keep its on-screen failure explanation.
            val stopped = !current() || ticket.interrupted && !ticket.stopUnavailable &&
                (!ticket.withdrawn || runCatching { available() }.getOrDefault(false))
            if (stopped) outcome = "stopped"
            if (!ticket.recognized || kind == null) return Done.Refused(
                if (stopped) INTERRUPTED else FAILED, untouched = true)
            // Only this untouched path can confirm the veto. Report it and start
            // local feedback now. Keep the ticket until its audio drains for echo
            // suppression and the existing Continue and replacement checks.
            timing("outcome=stopped")
            outcome = null
            // Verified before dispatch: tell the Live path the confirmed fact.
            // After a dispatch attempt the outcome may be unknown, so never claim it.
            if (preDispatch && ticket.modelVoice) window.onStoppedConfirmed?.invoke(kind)
            val line = if (kind == AgentGate.Kind.CALL) "Stopped. I didn’t place the call."
                else if (kind == AgentGate.Kind.SEND) "Stopped. I didn’t send the message." else "Stopped. I didn’t do it."
            val spoken = try { acknowledge(ticket, line) { feedbackCurrent(ticket) } } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            } catch (_: Exception) { false }
            if (ticket.voiceStopped && ticket.withdrawn) return Done.Refused(INTERRUPTED, untouched = true)
            return Done.Refused(line, untouched = true, interruptedFinal = InterruptedFinal(kind, spoken))
        }
        try {
            val completed = if (agreed) runCatching { valid() && prepare(ticket) && valid() }.getOrDefault(false) else try {
                // The local speech path holds and flushes the model's audio, as in 1.6.0. A warning
                // in the model's own voice leaves ordinary conversation audible.
                ticket.failure = "playback_flush"
                if (!ticket.modelVoice) window.flush?.invoke()
                ticket.failure = "stop_control"
                if (!valid() || !prepare(ticket) || !valid()) return refused()
                ticket.failure = "engine"
                ticket.startAudio(now(), words.codePointCount(0, words.length))
                // The model-voice path takes the one recogniser for the warning first and
                // starts the microphone Stop listener once the phrase has played.
                if (!ticket.modelVoice) ticket.listener = try {
                    val listen = window.listen
                    if (listen == null) timing("recognizer_unavailable cause=no_capture")
                    listen?.invoke(ticket)
                } catch (_: Exception) {
                    timing("recognizer_unavailable cause=start")
                    null
                }
                val played = try { audible(words, ticket, ::valid) || spokenLocally() } finally { ticket.endAudio() }
                if (!played || !valid()) return refused()
                val end = ticket.phraseEnd ?: now()
                ticket.phraseEnd?.let { timing("countdown_start phrase_ago_ms=" + (now() - it)) }
                // A phrase verified late (a message read whole can close its segment only after the body) leaves
                // a longer microphone backlog: the Stop listener's catch-up allowance counts from now, not the phrase.
                val late = maxOf(0L, now() - end)
                ticket.playing = false
                ticket.stopWindow = end..end + WINDOW_MS
                var checked = ticket.phraseThrough
                var extra = 0L
                fun followVoice(elapsed: Long): Long {
                    val playback = ticket.playback ?: return 0
                    val sample = ticket.lastVoice
                    if (sample > checked && extra < MAX_EXTRA_MS) {
                        // Until the speaker reaches the last sound, keep Stop open up to the cap.
                        val at = playback.playedAt(sample)
                        if (at == null && elapsed < MAX_EXTRA_MS) {
                            ticket.stopWindow = end..end + MAX_EXTRA_MS + WINDOW_MS
                            return MAX_EXTRA_MS
                        }
                        checked = sample
                        // A flush (-1) must never shorten time already earned by played words.
                        extra = if (at == null) MAX_EXTRA_MS else (at + 1 - end).coerceIn(extra, MAX_EXTRA_MS)
                        ticket.stopWindow = end..end + extra + WINDOW_MS
                    }
                    return extra
                }
                fun pending() = ticket.speechPending && ticket.listener?.available == true || ticket.second?.pending == true
                fun waitUntil(duration: Long, grace: Boolean = false): Boolean {
                    while (valid()) {
                        val elapsed = now() - end
                        if (elapsed < 0) return false
                        val limit = duration + if (grace) extra else followVoice(elapsed)
                        // A replayed microphone backlog must reach the present before the window can close.
                        val caught = ticket.listener?.caughtUp != false
                        if (caught && (elapsed >= limit || grace && !pending())) return true
                        if (elapsed >= limit + CATCH_UP_MS + late) {
                            ticket.failure = "stop_listener_lag"
                            return false
                        }
                        sleep(if (elapsed < limit) minOf(20, limit - elapsed) else 20)
                    }
                    return false
                }
                if (!waitUntil(WINDOW_MS)) return refused()
                if (ticket.modelVoice) timing("voice_extra ms=$extra limited=${extra == MAX_EXTRA_MS}")
                val grace = pending()
                timing("window_end grace_used=$grace")
                if (grace && !waitUntil(WINDOW_MS + GRACE_MS, grace = true)) return refused()
                releaseListener()
                valid()
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            } catch (_: Exception) { false }
            if (!completed) return refused()
            val result = dispatch(::valid)
            if (kind != null) window.dispatchedFinal = if (result is Done.Refused && result.untouched) null else kind to (result !is Done.Refused)
            if (result is Done.Refused && result.untouched && !valid()) return refused(preDispatch = false)
            if (result is Done.Refused) reason = AnnouncedAction.reason(result, announcement)
            outcome = AnnouncedAction.outcome(result, reason)
            return result
        } finally {
            releaseListener()
            if (outcome == "announcement_failed") {
                val cause = when {
                    ticket.stopUnavailable -> "stop_control"
                    ticket.withdrawn -> unavailableCause()
                    else -> ticket.failure
                }
                reason = cause
                timing("announcement_failure cause=$cause" + if (cause == "stop_control") ticket.stopLate?.let { " late_ms=$it" }.orEmpty() else "")
            }
            window.end(ticket)
            outcome?.let { timing("outcome=$it" + (reason?.let { code -> " reason=$code" } ?: "")) }
        }
    }

    companion object {
        private const val WINDOW_MS = 1_500L
        private const val MAX_EXTRA_MS = 4_000L
        /** Longest wait for the microphone recogniser to catch up after the model's warning. */
        private const val CATCH_UP_MS = 4_000L
        // Ten synthetic Lab2 fed-source trials: exact partial at 758–783 ms from onset.
        // Continue feeding a word that may have only just begun. Never wait for a final.
        const val GRACE_MS = 850L
        internal fun log(event: String) {
            runCatching { TimingLog.i("AirhandTiming", "spoken_final $event") }
        }

        const val FAILED = "I stopped because I couldn’t play the announcement. Check mute, audio output and speech settings."

        /** In a language without announcements, where the owner can't be asked either. */
        const val LAST_TAP = "Everything is ready. Please make the last tap yourself."

        /** The same where nothing shows that it is ready. */
        const val NOT_DONE = "I haven’t done that. The last tap is yours."

        /** The task's answer to a Stop that came after the announced action was dispatched: never "Cancelled". */
        fun tooLate(kind: AgentGate.Kind, done: Boolean): String = when (kind) {
            AgentGate.Kind.CALL -> if (done) "Too late to stop: the call was already placed."
                else "Too late to stop: the call may already have been placed. Check the phone."
            AgentGate.Kind.SEND -> if (done) "Too late to stop: the message was already sent."
                else "Too late to stop: the message may already have been sent. Check the app."
            // An order, a post, a delete and everything else.
            else -> if (done) "Too late to stop: it was already done."
                else "Too late to stop: it may already have been done. Check the app."
        }
        /** The same without the stop: only what happened. */
        fun already(kind: AgentGate.Kind, done: Boolean) = tooLate(kind, done).substringAfter(": ").replaceFirstChar(Char::uppercase)
        const val INTERRUPTED = "The announcement was interrupted. I stopped before the final step."

        /** Only from what the screen shows. A screen may show no name, or several: the announcement then says
         * what it can and never fails, because the Stop window depends on it being spoken. */
        fun words(action: ActionFacts, view: ScreenView, step: Decision? = null,
                  /** The phone's own Contacts name for a number being called, or null. */
                  contact: (String) -> String? = { null }): String? {
            if (!action.announced) return null
            val who = AnnouncedAction.recipient(action, view, step, contact)
            return when (action.kind) {
                AgentGate.Kind.CALL -> if (who.isEmpty()) "Placing the call." else "$CALLING$who."
                AgentGate.Kind.SEND -> {
                    val submitted = (step?.act as? Act.Type)?.takeIf { it.submit }?.text
                    val body = action.content.singleOrNull() ?: action.content.singleOrNull { it == (submitted ?: step?.message) }
                    sendWords(who, body, step?.let { planned(it, action, who) })
                }
                else -> null
            }
        }

        /** The planner's own words for a "Send", where "Sending a message" would say nothing or be wrong: the page names nobody, or the
         *  note names an amount and there is no message, only money. A field with nothing but a number is an amount and no draft. */
        private fun planned(step: Decision, action: ActionFacts, who: String): String? {
            if (step.note.isBlank() || step.note.trim() == "Working") return null
            val drafted = step.message.isNotBlank() || action.content.any { it.any(Char::isLetter) }
            if (who.isNotEmpty() && (drafted || !AgentGate.sum(step.note))) return null
            // Its guess at the recipient stays out, as before: only the page names one.
            return FinalWarning.words(step.copy(recipient = who))
        }

        /** A message's warning: the recipient, then the whole body if it is short (both limits inclusive). Nothing of
         *  a longer body is spoken. Also a notification reply's. */
        fun sendWords(who: String, body: String?, planned: String? = null): String {
            val lead = planned ?: if (who.isEmpty()) "Sending the message." else "$SENDING_TO$who."
            if (body.isNullOrBlank()) return lead
            val short = tokens.findAll(body).count() in 1..READ_WORDS &&
                body.codePointCount(0, body.trimEnd().length) <= READ_CODE_POINTS
            return if (short) "$lead $body" else lead
        }

        private const val READ_WORDS = 10
        private const val READ_CODE_POINTS = 70
        private val tokens = Regex("""[^\s\p{Z}\u0085]+""")
        /** The announcement's own words before a recipient: the action a model-voice warning must say exactly. */
        const val CALLING = "Calling "
        const val SENDING_TO = "Sending a message to "
        val LEADS = listOf(CALLING, SENDING_TO)
    }
}
