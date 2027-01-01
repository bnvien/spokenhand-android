package dev.airhand.phone

/**
 * What one live session keeps between turns: one record of final actions shared by every request and
 * quick step, and a request that waits while the previous task is still ending. Use from the main thread.
 */
internal class SessionMemory(
    /** The whole live session, for every planner call: the app's thread, replaced on a reset. */
    val thread: SessionThread = SessionThread(),
    actions: SessionActions = SessionActions()
) {
    var actions = actions
        private set
    var waiting: AgentLoop.Request? = null
        private set

    /** Right after "wait" the old task may still be ending. Keep the new request to start once it has. */
    fun hold(words: String, before: List<SaidBefore> = emptyList()) { waiting = AgentLoop.Request(words, before = before) }

    /**
     * Start over, or anything forgotten in Memory, or Delete all recordings: a fresh memory for a fresh session, on
     * [fresh]. Nothing of this one carries over. This one is discarded.
     */
    fun next(fresh: SessionThread): SessionMemory = SessionMemory(fresh)

    /** The waiting request, once. */
    fun take(): AgentLoop.Request? = waiting.also { waiting = null }

    /** "Never mind" cancels the waiting request too. */
    fun stop() { waiting = null }

    /** The next session starts with nothing remembered here. The [thread] waits for it; see [SessionThread.pause]. */
    fun end() {
        waiting = null
        actions = SessionActions()
    }

    companion object {
        /**
         * The outcome to show for a step from an older turn. A dispatched final action always reports, so the
         * person learns it may have happened. Pass this step's own flags, only when the executor ran it; an
         * earlier uncertain action never hides a newer dispatch.
         */
        fun lateOutcome(attempted: Boolean, verified: String?, done: Done, note: String): LiveEvent.Result? {
            if (!attempted) return null
            return if (done is Done.Refused || verified == null)
                LiveEvent.Result((done as? Done.Refused)?.reason ?: note, false)
            else LiveEvent.Result(verified, true)
        }
    }
}
