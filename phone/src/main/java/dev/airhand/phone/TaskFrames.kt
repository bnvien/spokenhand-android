package dev.airhand.phone

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock

/** Why Android gave no picture. Only [TOO_SOON] says nothing about the page. Anything unknown counts as a failed picture. */
internal enum class ShotRefusal {
    PROTECTED, TOO_SOON, FAILED;

    companion object {
        fun of(error: Int) = when (error) {
            AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> PROTECTED
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> TOO_SOON
            else -> FAILED
        }
    }
}

/**
 * Android takes one picture of a window in a third of a second and refuses the next. It counts from the request itself, for all of
 * Airhand together: a task's own hands and the session's ask for the same windows.
 */
internal class ShotPace(private val clock: () -> Long = SystemClock::uptimeMillis) {
    private val asked = HashMap<Int, Long>()

    @Synchronized fun asked(window: Int) {
        val now = clock()
        asked.values.removeAll { now - it >= TaskFrames.INTERVAL }
        asked[window] = now
    }

    /** A refused request does not count. */
    @Synchronized fun refused(window: Int) { asked.remove(window) }

    /** Milliseconds until every one of [windows] may be asked for again. */
    @Synchronized fun left(windows: List<Int>): Long {
        val now = clock()
        return windows.maxOfOrNull { asked[it]?.let { at -> at + TaskFrames.INTERVAL - now } ?: 0L }?.coerceAtLeast(0L) ?: 0L
    }

    companion object {
        /** The whole display has its own count. */
        const val DISPLAY = -1
    }
}

/** Of which windows Android gave a picture and of which it refused one, by their numbers alone. An app can forbid pictures of a window at
 * any time, so the last answer counts. */
internal class WindowProof {
    private val answers = object : LinkedHashMap<Int, Boolean>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Boolean>?) = size > MOST
    }
    @Synchronized fun given(window: Int) { answers.remove(window); answers[window] = true }
    @Synchronized fun refused(window: Int) { answers.remove(window); answers[window] = false }
    /** False also for a window that was never asked about. */
    @Synchronized fun open(windows: List<Int>) = windows.isNotEmpty() && windows.all { answers[it] == true }

    @Synchronized fun forbids(window: Int) = answers[window] == false

    private companion object { const val MOST = 64 }
}

/** One producer per active task. Never retain a tree, node or service window in the queue. */
internal class TaskFrames(
    private val continuous: Boolean,
    private val active: () -> Boolean,
    /** Milliseconds until Android takes the next picture of this layout. */
    private val pace: (Layout) -> Long = { 0L },
    /** Milliseconds until the page has been still for a moment. A picture of a moving page is not used, and the next has to wait. */
    private val still: () -> Long = { 0L },
    private val clock: () -> Long = SystemClock::uptimeMillis,
    private val capture: (Layout) -> Picture?
) {
    /** No picture just now, for a reason that says nothing about the page: Android's pace, or a page that moved while it was
     * checked. Earlier pictures stand, and each use of one still checks the screen anew. */
    class NotNow : Exception(null, null, false, false)

    data class Layout(val width: Int, val height: Int, val windows: List<Pair<Int, List<Int>>>)
    class Picture(val bytes: ByteArray, val samples: IntArray, val ticket: PictureGuard.Ticket? = null,
                  /** Where it is painted black, in thousandths of the screen ([Blackout]). */
                  val black: List<List<Int>> = emptyList())
    class Frame(val stamp: FrameStamp, private val bytes: ByteArray) {
        /** The bytes for a comparison on the phone only ([SpotCheck]). Null once its page may not be pictured. */
        fun local(): ByteArray? = bytes.takeIf { it.isNotEmpty() && stamp.ticket?.blocked.let { b -> b == null || b == PictureBlock.UNKNOWN } }

        /** Event time can expire a cached frame. It can never authorize one. */
        fun deliver(lastEvent: Long, lastRead: Long, light: Boolean): ByteArray? {
            if (light || bytes.isEmpty()) return null
            // Preserve the existing identifier check on the no-event and newer-event paths only.
            val identifiers = lastEvent <= 0 || lastEvent >= lastRead
            return bytes.takeIf { stamp.ticket?.check(excludeIdentifiers = identifiers) == true && stamp.at > lastEvent }
        }

        /** The same when something moved since the picture was taken. It counts only once the controls were read again and are
         * the same, so it always goes out as [FrameStamp.late]. */
        fun unconfirmed(light: Boolean): ByteArray? =
            bytes.takeIf { it.isNotEmpty() && !light && stamp.ticket?.check(excludeIdentifiers = true) == true }
    }

    private val lock = Object()
    private var running = false
    private var target: Layout? = null
    private var next = 0L
    private var latest: Frame? = null
    /** How many pictures in a row were taken because the page did not rest in time. */
    private var restless = 0
    /** Since when the next picture could have been taken, had the page been still. 0 while it could not. */
    private var ready = 0L

    // A capture during a drag cannot satisfy the post-input look, but would still
    // spend a capture interval. Leave any in-flight capture and its rate limit alone.
    private var dragging = false
    fun beginDrag() = synchronized(lock) { dragging = true }

    fun endDrag() = synchronized(lock) {
        if (dragging) {
            dragging = false
            lock.notifyAll()
        }
    }

    /** Skip captures that would be too early to use, without exceeding the API rate. */
    fun afterInput(at: Long) = synchronized(lock) {
        next = maxOf(next, at + AFTER_INPUT)
        latest = null
        restless = 0
        endDrag()
    }

    fun clear() = synchronized(lock) {
        target = null
        latest = null
        lock.notifyAll()
    }

    /** Retire the ordinary producer and respect its last request's capture interval. */
    fun pauseForCloserLook(): Boolean {
        val delay = synchronized(lock) {
            clear()
            val deadline = clock() + WAIT_LIMIT
            while (running) {
                val left = deadline - clock()
                if (left <= 0) return false
                lock.wait(left)
            }
            next - clock()
        }
        if (delay > 0) SystemClock.sleep(delay)
        return true
    }

    fun afterCapture(start: Long) = synchronized(lock) {
        next = maxOf(next, start + INTERVAL)
    }

    fun follow(layout: Layout) = synchronized(lock) {
        if (target != layout) {
            target = layout
            latest = null
            // Another page says nothing about this one, which may still be loading.
            restless = 0
            ready = 0L
        }
        if (!running) {
            running = true
            Thread(::produce, "airhand-frames").apply { isDaemon = true }.start()
        }
    }

    /** A picture of [layout] is on its way. */
    fun coming(layout: Layout) = synchronized(lock) { running && target == layout }

    /** [enough]: the wait can end without a picture. Asked every [STEP], never while the producer is held up by it. */
    fun await(layout: Layout, earliest: Long, deadline: Long, enough: (() -> Boolean)? = null): Frame? {
        synchronized(lock) {
            if (target == layout) latest?.takeIf { it.stamp.at >= earliest }?.let { return it }
            follow(layout)
        }
        while (true) {
            if (enough?.invoke() == true) return null
            synchronized(lock) {
                if (target != layout) return null
                latest?.takeIf { it.stamp.at >= earliest }?.let { return it }
                val left = deadline - clock()
                if (left <= 0 || !running) return null
                lock.wait(if (enough == null) left else minOf(left, STEP))
            }
        }
    }

    private fun produce() {
        var again = 0
        while (true) {
            val layout = synchronized(lock) {
                while (target != null) {
                    if (dragging) {
                        lock.wait()
                        continue
                    }
                    val delay = maxOf(next - clock(), target?.let(pace) ?: 0L)
                    if (delay > 0) { ready = 0L; lock.wait(delay); continue }
                    if (ready == 0L) ready = clock()
                    val moving = still()
                    if (moving <= 0) { restless = 0; break }
                    // Some pages never rest. Once that is known, waiting for it only costs time.
                    if (restless >= NEVER_RESTS || clock() - ready >= RESTLESS) { restless++; break }
                    lock.wait(moving)
                }
                ready = 0L
                target ?: return stopped()
            }
            if (!runCatching(active).getOrDefault(false)) {
                synchronized(lock) { clear(); stopped() }
                return
            }
            // Request start is a conservative lower bound for every window, even if callbacks arrive late.
            val start = clock()
            var later = false
            val picture = runCatching { capture(layout) }.getOrElse { later = it is NotNow; null }
            synchronized(lock) {
                again = if (later) again + 1 else 0
                next = maxOf(next, if (later) clock() + AGAIN else start + INTERVAL)
                // Whoever waits goes on waiting, and the last picture stays.
                if (later && target != null && again <= MOST_AGAIN) return@synchronized
                if (later) return stopped()
                if (target === layout) {
                    latest = picture?.let {
                        Frame(FrameStamp(start, it.samples, layout.width to layout.height, it.ticket, black = it.black), it.bytes)
                    }
                    lock.notifyAll()
                    if (picture == null || !continuous) return stopped()
                }
            }
        }
    }

    private fun stopped() {
        running = false
        lock.notifyAll()
    }

    companion object {
        const val INTERVAL = 340L
        const val AFTER_INPUT = 120L
        const val WAIT_LIMIT = 750L
        /** After [NotNow]. Together these outlast Android's third of a second. */
        /** How long the page must have been still before a picture, and how long that is waited for. */
        const val STILL = 60L
        const val RESTLESS = 250L
        /** After so many pictures in a row that waited in vain, the next does not wait. A moment of rest or an input begins anew. */
        const val NEVER_RESTS = 2
        /** More time for a look whose picture is on its way. */
        const val COMING = 350L
        private const val STEP = 15L
        const val AGAIN = 50L
        const val MOST_AGAIN = 8
    }
}
