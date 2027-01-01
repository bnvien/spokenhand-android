package dev.airhand.phone

/**
 * The person's own touch pauses an agent run. Work continues after they stop for about a second and a
 * half, and only after a fresh look. Stop, lock or expiry release a waiting run at once.
 */
internal class RunPause(private val quietMs: Long = QUIET_MS) {
    @Volatile var paused = false
        private set
    @Volatile private var lastTouch = 0L
    /** Until this time, view events come from Airhand's own action. */
    @Volatile var actingUntil = 0L

    fun touched(now: Long) { lastTouch = now; paused = true }

    /** The touch is not over yet. Between two requests nobody waits in [hold], so [paused] alone would keep SpokenHand from listening until the next task. */
    fun recent(now: Long) = paused && now - lastTouch < quietMs

    /** The owner touched the page at [at] or later, whether or not the touch is over by now. */
    fun since(at: Long) = lastTouch >= at

    /** "Continue now": the person hands the screen back before the quiet time is up. */
    fun release() { paused = false }

    /** Blocks while paused and the run is still allowed. True when it waited, so the caller must look again. */
    fun hold(active: () -> Boolean, now: () -> Long, sleep: (Long) -> Unit = Thread::sleep): Boolean {
        if (!paused) return false
        while (paused && active()) {
            if (now() - lastTouch >= quietMs) paused = false else sleep(100)
        }
        return true
    }

    /** A click or long press in another app, outside Airhand's own action, is the person's touch. */
    fun ownersTouch(eventApp: String?, ownApp: String, now: Long, clickLike: Boolean): Boolean =
        clickLike && eventApp != null && eventApp != ownApp && now > actingUntil

    companion object { const val QUIET_MS = 1_500L }
}
