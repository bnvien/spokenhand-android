package dev.airhand.phone

import java.util.concurrent.atomic.AtomicReference

/**
 * The one way to every final action, and only behind the owner's yes to this very one ([HeldStep]). One for each [LiveOverlay], so there is one
 * action at a time. Stop is drawn for it and can be pressed until Android has it, and whatever stops it, stops it for good. All of it runs
 * on the action worker, and no timer ever starts it.
 */
internal class FinalGate(
    private val now: () -> Long,
    /** Draws Stop so that it can be pressed. May wait a moment for the main thread. */
    private val drawStop: (Ticket) -> Boolean,
    /** Stop can still be pressed. On the main thread, right before Android acts. */
    val beforeTap: () -> Boolean = { true },
    private val timing: (String) -> Unit = { log(it) }
) {
    /** One action on its way. It says who it is, never that the owner agreed. */
    class Ticket(val kind: AgentGate.Kind?, val task: Int) {
        /** What the owner said meanwhile. It goes on once this is over ([afterAction]). */
        val after = mutableListOf<() -> Unit>()
        @Volatile var interrupted = false
        /** By anything but a spoken stop. Then nothing that waited for it goes on either. */
        @Volatile var withdrawn = false
        @Volatile var lastStopFrame: Long? = null
        /** How long Stop had not been drawn when the action was refused for it. */
        @Volatile var stopLate: Long? = null
        @Volatile var stopUnavailable = false
    }

    private val current = AtomicReference<Ticket?>()
    val active get() = current.get() != null
    fun owns(ticket: Ticket) = current.get() === ticket && !ticket.interrupted

    /**
     * [yes]: what the owner has just said yes to. It has to be about [action], as it stands on the page now. [canAsk]: they can still be heard
     * and answered. [dispatch] gets what it has to ask once more at the last moment.
     */
    fun run(yes: HeldStep?, action: ActionFacts, current: () -> Boolean, canAsk: () -> Boolean = { true }, kind: AgentGate.Kind? = action.kind,
            target: FinalAction? = null, dispatch: (() -> Boolean) -> Done): Done {
        fun refused(reason: String) = Done.Refused(reason, untouched = true)
        if (yes?.same(action) != true) return refused(LAST_TAP).also { timing("outcome=last_tap") }
        val before = dispatchedFinal
        val ticket = begin(kind) ?: return refused(INTERRUPTED).also { timing("outcome=stopped") }
        fun live() = owns(ticket) && current() && canAsk()
        fun valid() = live() && stopReady(ticket, now())
        fun withheld(): Done.Refused {
            // The voice went silent or the icon was gone: then that is the reason to give. Everything else stopped it.
            val stopped = !current() || ticket.interrupted && !ticket.stopUnavailable && canAsk()
            if (stopped) timing("outcome=stopped")
            else if (!canAsk()) timing("outcome=not_ready cause=voice")
            else timing("outcome=not_ready cause=stop_control late_ms=${ticket.stopLate ?: -1}")
            return refused(if (stopped) INTERRUPTED else FAILED)
        }
        try {
            val ready = try { live() && drawStop(ticket) && valid() } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            } catch (_: Exception) { false }
            if (!ready) return withheld()
            val result = dispatch(::valid)
            val untouched = result is Done.Refused && result.untouched
            // A new request can have begun meanwhile. What came of this one is nothing of that one's.
            if (ticket.task == task) {
                sent = !untouched
                // One that has not gone out takes nothing away from what went out before it.
                if (untouched) { dispatchedFinal = before; wentOn = before != null } else if (kind != null) dispatchedFinal = kind to (result !is Done.Refused)
            }
            if (untouched && !valid()) return withheld()
            val reason = (result as? Done.Refused)?.let { FinalAction.reason(it, target) }
            val outcome = FinalAction.outcome(result, reason)
            if (reason == null) timing("outcome=$outcome") else timing("outcome=$outcome reason=$reason")
            return result
        } finally { end(ticket) }
    }

    /** From here on it is this action's turn. Null while another one has it. */
    fun begin(kind: AgentGate.Kind? = null) = Ticket(kind, task).takeIf { current.compareAndSet(null, it) }?.also {
        begun = true
        sent = false
        wentOn = dispatchedFinal != null
        aimEpoch = Any()
    }

    fun end(ticket: Ticket) {
        synchronized(this) { if (!current.compareAndSet(ticket, null)) return }
        if (!ticket.withdrawn) ticket.after.forEach { it() }
    }

    // ---- What stops it.

    fun interrupt() {
        val ticket = current.get() ?: return
        ticket.withdrawn = true
        ticket.interrupted = true
    }
    /** The owner said stop and nothing else. What they said before or behind it still goes on. */
    fun voiceStop() { current.get()?.interrupted = true }
    /** Typed words take the place of what is under way, whatever they are. True when they only stop it. */
    fun typedStop(words: String): Boolean {
        if (!active) return false
        interrupt()
        return LiveVoiceTurns.brake(words)
    }

    /** Words are heard and written down all the time. Only what they hand over waits until this action has gone out or is stopped. */
    @Synchronized fun afterAction(job: () -> Unit): Boolean {
        (current.get() ?: return false).after += job
        return true
    }

    // ---- Stop on the screen.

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

    // An aim queued before or during a final action must not hide Stop when it eventually runs.
    @Volatile private var aimEpoch = Any()
    fun aimToken(): Any? = if (active) null else aimEpoch
    fun allowsAim(token: Any?) = token === aimEpoch

    // ---- What went out.

    /** Counts the requests. */
    @Volatile private var task = 0
    @Volatile private var begun = false
    /** The newest final action has gone out. */
    @Volatile private var sent = false
    /** The final action this request sent out, and whether it was seen to be done. Null before any. A stop
     *  behind it is too late, and the answer must say so rather than "Cancelled". It stands until another one has gone out. */
    @Volatile var dispatchedFinal: Pair<AgentGate.Kind, Boolean>? = null
    /** The request has begun something else since then. */
    @Volatile private var wentOn = false
    /** A final step of this request was about to be done and has not gone out. */
    val unsent get() = begun && !sent
    /** What a stop is answered with when an action had gone out. Null when none had. */
    val late get() = dispatchedFinal?.let { (kind, done) -> if (wentOn) "Stopped. " + already(kind, done) else tooLate(kind, done) }

    fun newTask() { task++; dispatchedFinal = null; begun = false; sent = false }
    fun stepBegins() { wentOn = dispatchedFinal != null }

    // Android's yes and its change of the audio mode come on the main thread. The latter
    // can beat the worker's look behind the tap or arrive after the end.
    var onCallAccepted: (() -> Unit)? = null
    /** Android took it. From here on it may be done. The look that tells takes a second or more, and a lock or a stop can come within it. */
    fun dispatched() {
        val ticket = current.get() ?: return
        if (ticket.task == task) { sent = true; dispatchedFinal = (ticket.kind ?: return) to false; wentOn = false }
        if (ticket.kind == AgentGate.Kind.CALL) onCallAccepted?.invoke()
    }

    companion object {
        internal fun log(event: String) {
            runCatching { TimingLog.i("AirhandTiming", "spoken_final $event") }
        }

        const val FAILED = "I stopped before the final step. I only take it when I can ask you out loud and you can stop me. Check that Spoken answers is on."

        /** Where the owner can't be asked. */
        const val LAST_TAP = "Everything is ready. Please make the last tap yourself."

        /** The same where nothing shows that it is ready. */
        const val NOT_DONE = "I haven’t done that. The last tap is yours."

        const val INTERRUPTED = "I was interrupted and stopped before the final step."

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
    }
}
