package dev.airhand.phone

/**
 * Nobody may talk into nothing while a call connects. Not connected [WAIT_MS] after Start: a
 * sound of its own, a vibration and [WAITING] at the icon. At [LIMIT_MS] the start has failed, with the hang-up sound and [FAILED].
 * Main thread only.
 */
internal class StartWatch(private val later: (Long, () -> Unit) -> Unit = { _, _ -> }, private val clock: () -> Long = { 0L }) {
    private var began = 0L
    private var waited: Long? = null
    private var over = false
    private fun passed() = clock() - began

    fun begin(waiting: () -> Unit, late: () -> Unit) {
        began = clock()
        later(WAIT_MS) { if (!over) { waited = passed(); waiting() } }
        later(LIMIT_MS) { if (!over) late() }
    }

    /** True when the owner was told to wait, which is now over. */
    fun connected(): Boolean { end(true); return waited != null }
    fun ended() = end(false)

    private fun end(ready: Boolean) {
        if (over) return
        over = true
        runCatching { TimingLog.i("AirhandVoice", "Call start ready=$ready waiting_ms=$waited end_ms=${passed()}") }
    }

    companion object {
        const val WAIT_MS = 3_000L
        const val LIMIT_MS = 10_000L
        const val WAITING = "Still connecting"
        const val FAILED = "No connection"

        /** What stands at the icon after a failed start. [network]: the way there broke, and not, for example, the key. */
        fun words(before: String, network: Boolean) = if (network) FAILED else before
    }
}
