package dev.airhand.phone

/** A connection that is down gets [BACK_MS] to come back, each time it goes down. Said from any thread. */
internal class Dropout(private val later: (Long, () -> Unit) -> Unit, private val lost: () -> Unit) {
    private val turn = java.util.concurrent.atomic.AtomicInteger()

    fun state(down: Boolean) {
        val mine = turn.incrementAndGet()
        if (down) later(BACK_MS) { if (mine == turn.get()) lost() }
    }

    companion object { const val BACK_MS = 4_000L }
}

/**
 * Whether a call still has a network, from what Android says about them. The library alone needs many seconds to notice.
 * Counts the real networks, not the default one: with a VPN on, the default stays the same when Wi-Fi goes.
 * Not thread-safe: everything comes in on the call's own thread.
 */
internal class CallNetwork(private val later: (Long, () -> Unit) -> Unit,
                           /** Answers what the connection in use has received so far, by its name. */
                           private val received: ((Map<String, Long>) -> Unit) -> Unit,
                           /** True: give up a silent path at once, because its network may be the one that went. */
                           private val hurry: (Boolean) -> Unit, private val lost: () -> Unit) {
    private val up = mutableSetOf<Any>()
    private var turn = 0

    fun available(network: Any) { up += network }

    fun gone(network: Any) {
        if (!up.remove(network)) return
        val mine = ++turn
        hurry(true)
        later(GONE_MS) {
            if (mine != turn) return@later
            // Another network is there. The library moves the call to it by itself, or it never left it.
            if (up.isEmpty()) lost() else received { before -> prove(mine, before, MOVE_MS - GONE_MS) }
        }
    }

    /** Something new must arrive on the connection in use before the time is up. */
    private fun prove(mine: Int, before: Map<String, Long>, left: Long) {
        later(LOOK_MS) {
            if (mine == turn) received { now ->
                if (mine != turn) return@received
                // A path that is new here only sets its mark: what it received earlier proves nothing.
                if (now.any { (line, count) -> count > (before[line] ?: count) }) hurry(false)
                else if (left <= LOOK_MS) lost()
                else prove(mine, now + before, left - LOOK_MS)
            }
        }
    }

    companion object {
        /** Time for another network to take over. */
        const val GONE_MS = 700L
        /** Time for the call to go on over the other network. */
        const val MOVE_MS = 3_000L
        const val LOOK_MS = 200L
    }
}
