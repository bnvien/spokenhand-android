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
    class Ticket {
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
            if (frames <= 0) return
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
        if (!ticket.modelVoice) return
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
        ticket.after += job
        return true
    }

    fun end(ticket: Ticket) {
        synchronized(this) { if (!current.compareAndSet(ticket, null)) return }
        if (!ticket.withdrawn) ticket.after.forEach { it() }
    }
    fun interrupt() {
        val ticket = current.get() ?: return
        withdraw(ticket)
    }
    private fun withdraw(ticket: Ticket) {
        ticket.withdrawn = true
        ticket.interrupted = true
    }
    // Called only for the whole brake recognized by a transport.
    fun voiceStop() { recognized(current.get() ?: return, "transcript") }

    fun recognized(ticket: Ticket, source: String) = synchronized(ticket) {
        if (!owns(ticket)) return@synchronized
        ticket.recognized = true
        ticket.interrupted = true
        ticket.timing("stop_recognized source=$source")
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
        return SpokenStop.heard(words, ticket.said, begun) && (!ticket.interrupted || SpokenStop.last(words))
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
        val next = capturedMs + samples.size * 1000L / rate
        if (ticket?.playing == true) {
            if (capturedMs > echoUntil) {
                previousEcho = echoFrom..echoUntil
                echoFrom = capturedMs
                goodbyeAloud = Goodbye.within(ticket.said)
            }
            echoUntil = next + 150 // allow for the acoustic tail after playback stops
        }
        capturedMs = next
    }

    companion object { const val BACKLOG_SECONDS = 30 }
}

/** The one way to every final action, and only behind the owner's yes ([HeldStep]). It runs on the action worker. No timer ever dispatches a tap. */
internal class SpokenFinal(
    val window: ReadbackWindow,
    private val now: () -> Long,
    /** Draws Stop so that it can be pressed. May wait a moment for the main thread. */
    private val prepare: (ReadbackWindow.Ticket) -> Boolean,
    val available: () -> Boolean = { true },
    val beforeTap: () -> Boolean = { true },
    private val timing: (String) -> Unit = { log(it) }
) {
    /** [yes]: what the owner has just said yes to. It has to be about [action], as it stands on the page now. */
    fun run(yes: HeldStep?, action: ActionFacts, current: () -> Boolean, kind: AgentGate.Kind? = action.kind,
            announcement: AnnouncedAction? = null, dispatch: (() -> Boolean) -> Done): Done {
        fun refused(reason: String) = Done.Refused(reason, untouched = true)
        if (yes?.same(action) != true) return refused(LAST_TAP).also { timing("outcome=last_tap") }
        val ticket = window.begin() ?: return refused(INTERRUPTED).also { timing("outcome=stopped") }
        ticket.kind = kind
        fun live() = window.owns(ticket) && current() && available()
        fun valid() = live() && window.stopReady(ticket, now())
        fun withheld(): Done.Refused {
            // The voice went silent or the icon was gone: then that is the reason to give. Everything else stopped it.
            val stopped = !current() || ticket.interrupted && !ticket.stopUnavailable && available()
            if (stopped) timing("outcome=stopped")
            else if (!available()) timing("outcome=not_ready cause=voice")
            else timing("outcome=not_ready cause=stop_control late_ms=${ticket.stopLate ?: -1}")
            return refused(if (stopped) INTERRUPTED else FAILED)
        }
        try {
            val ready = try { live() && prepare(ticket) && valid() } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            } catch (_: Exception) { false }
            if (!ready) return withheld()
            val result = dispatch(::valid)
            val untouched = result is Done.Refused && result.untouched
            if (kind != null) window.dispatchedFinal = if (untouched) null else kind to (result !is Done.Refused)
            if (untouched && !valid()) return withheld()
            val reason = (result as? Done.Refused)?.let { AnnouncedAction.reason(it, announcement) }
            val outcome = AnnouncedAction.outcome(result, reason)
            if (reason == null) timing("outcome=$outcome") else timing("outcome=$outcome reason=$reason")
            return result
        } finally { window.end(ticket) }
    }

    companion object {
        internal fun log(event: String) {
            runCatching { TimingLog.i("AirhandTiming", "spoken_final $event") }
        }

        const val FAILED = "I stopped because I couldn’t tell you out loud first. Check mute, audio output and speech settings."

        /** Where the owner can't be asked. */
        const val LAST_TAP = "Everything is ready. Please make the last tap yourself."

        /** The same where nothing shows that it is ready. */
        const val NOT_DONE = "I haven’t done that. The last tap is yours."

        /** The task's answer to a Stop that came after the final action was dispatched: never "Cancelled". */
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
        const val INTERRUPTED = "I was interrupted and stopped before the final step."

        /** The announcement's own words before a recipient: the action a model-voice warning must say exactly. */
        const val CALLING = "Calling "
        const val SENDING_TO = "Sending a message to "
        val LEADS = listOf(CALLING, SENDING_TO)
    }
}
