package dev.airhand.phone

/**
 * What requests saw and did on the way, for the maps. While a request runs only what it read anyway is held here, by reference: nothing is
 * read, compared or counted. All the work comes after it, in [MapUse]. It is in the memory only and gone once that is done.
 */
internal class UseNotes(private val now: () -> Long = android.os.SystemClock::uptimeMillis, /** Something is here that waits. */ private val more: () -> Unit = {}) {
    sealed interface Event
    /** One reading of the screen, once it was settled. [still]: nothing moved on it for a while afterwards, as nothing does on a page that is loaded. */
    class Seen(val windows: List<RawWindow>, val name: String, val width: Int, val height: Int, val at: Long, @Volatile var still: Boolean = false) : Event { override fun toString() = "Seen" }
    /** A step of SpokenHand itself: a control, or an app opened by its icon ([node] null), or the page moved up or down. [went]: Android took it and the screen changed. */
    class Step(val node: RawNode?, val final: Boolean, @Volatile var went: Boolean = false, val scroll: Boolean = false) : Event { override fun toString() = "Step" }

    /** Lab only: as if there was no learning, to compare the times. */
    @Volatile internal var testOff = false
        get() = BuildConfig.DEBUG && field
    /** Lab only: what a request itself spent here, in nanoseconds. */
    @Volatile internal var spent = 0L
    @Volatile internal var calls = 0
    private inline fun timed(work: () -> Unit) { if (!BuildConfig.DEBUG) return work(); val from = System.nanoTime(); work(); spent += System.nanoTime() - from; calls++ }
    private var events = ArrayList<Event>()
    private var weight = 0
    @Volatile var last = 0L
        private set

    @Synchronized fun seen(windows: List<RawWindow>, name: String, width: Int, height: Int, at: Long, nodes: Int) = timed {
        last = now()
        if (testOff || weight + nodes > MOST) return
        weight += nodes
        events += Seen(windows, name, width, height, at)
        more()
    }

    @Synchronized fun step(node: RawNode?, final: Boolean, scroll: Boolean = false) { last = now(); if (events.size < MANY) events += Step(node, final, scroll = scroll) }
    /** The step that was noted last had this end. Another one that was refused before it is none. */
    @Synchronized fun went() { (events.lastOrNull { it is Step } as? Step)?.went = true }
    /** [event]: when the screen last said that something on it changed. */
    @Synchronized fun rest(event: Long) { (events.lastOrNull { it is Seen } as? Seen)?.let { if (event <= it.at && now() - it.at >= STILL_MS) it.still = true } }

    @Synchronized fun take(): List<Event> = events.also { events = ArrayList(); weight = 0 }
    /** Those from before [at] are not kept any longer. */
    @Synchronized fun forget(at: Long) { if (events.any { it is Seen && it.at < at }) { events = ArrayList(events.dropWhile { it !is Seen || it.at < at }); weight = 0 } }
    @Synchronized fun any() = events.any { it is Seen }
    override fun toString() = "UseNotes"

    private companion object {
        /** Controls and texts of all readings together. A page has some hundred. */
        const val MOST = 20_000
        const val MANY = 200
        const val STILL_MS = 500L
    }
}
