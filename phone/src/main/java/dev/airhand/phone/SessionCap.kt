package dev.airhand.phone

/**
 * A call ends when the owner says goodbye, taps Stop or hangs up. Up to the length
 * set in Setup › Calls silence never ends it. From then on it goes on as long as somebody talks or a task runs, and
 * ends after [QUIET_MS] of silence, so a forgotten call ends and one in use does not. One setting for every voice
 * mode. Settings as data.
 */
internal object SessionCap {
    const val DEFAULT_MINUTES = 15
    /** Past the length, this much silence ends the call. */
    const val QUIET_MS = 2 * 60_000L
    /** The one notice comes this long before that end. */
    const val NOTICE_MS = 30_000L
    const val CHECK_MS = 1_000L
    const val NOTICE = "This call ends in 30 seconds."
    const val TITLE = "Call length"
    const val EXPLANATION = "A call stays open until you say goodbye, tap Stop or hang up. After this length, 2 minutes of silence end it too."

    /** Any whole number of minutes. The field takes this many digits. */
    const val DIGITS = 4

    /** What was typed, or null while it is no length: empty or zero. */
    fun typed(text: String) = text.trim().takeIf { it.length <= DIGITS }?.toIntOrNull()?.takeIf { it > 0 }
    fun minutes(stored: Int) = stored.takeIf { it > 0 } ?: DEFAULT_MINUTES
    /** Longer than a call of this length lasts when nobody uses it. One in use past its length asks anew every minute. */
    fun most(minutes: Int) = minutes(minutes) * 60_000L + QUIET_MS + 60_000L
}

/**
 * One call's length. [later] runs a job after a delay on the session's thread; the session's release cancels it
 * ([close] and the handler's own clear). [busy]: a task is running or a reply is still playing. A question that waits for
 * the owner is not. [stay]: once a minute past the length, the call is still open. Logs are content-free: minutes, a
 * yes/no and a time in milliseconds.
 */
internal class SessionLimit(
    minutes: Int,
    private val later: (Long, () -> Unit) -> Unit,
    private val busy: () -> Boolean,
    private val warn: (String) -> Unit,
    private val end: () -> Unit,
    private val stay: () -> Unit = {},
    private val log: (String) -> Unit = { TimingLog.i("AirhandVoice", it) }
) {
    val minutes = SessionCap.minutes(minutes)
    private var started = false
    private var closed = false
    private var over = 0L
    private var quiet = 0L

    fun start() {
        if (started || closed) return
        started = true
        log("Session cap: armed minutes=$minutes")
        later(minutes * 60_000L) {
            if (!closed) {
                val running = busy()
                log("Session cap: reached minutes=$minutes busy=$running")
                quiet = 0
                watch()
            }
        }
    }

    /** The owner or SpokenHand said something. */
    fun used() { quiet = 0 }

    /** The session ended some other way: nothing more happens. */
    fun close() { closed = true }

    private fun watch(): Unit = later(SessionCap.CHECK_MS) {
        if (!closed) {
            over += SessionCap.CHECK_MS
            quiet = if (busy()) 0 else quiet + SessionCap.CHECK_MS
            if (over % 60_000L == 0L) stay()
            if (quiet == SessionCap.QUIET_MS - SessionCap.NOTICE_MS) warn(SessionCap.NOTICE)
            if (quiet < SessionCap.QUIET_MS) watch() else {
                closed = true
                log("Session cap: end minutes=$minutes over_ms=$over")
                end()
            }
        }
    }
}
