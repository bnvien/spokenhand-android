package dev.airhand.phone

import android.os.Process
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * After a request, on a thread of the lowest priority, puts what it saw into the maps. It waits until nothing runs and looks between any two
 * pages whether something does. No look, page, question or picture is taken for it.
 */
internal class UseLearner(private val phone: PhoneApp, /** No request, no run and no turn of a call is under way. */ private val free: () -> Boolean) {
    private val worker = Executors.newSingleThreadScheduledExecutor { job -> Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_LOWEST); job.run() }, "airhand-learn").apply { isDaemon = true } }
    @Volatile private var waiting = false
    val notes = UseNotes(more = ::soon)
    /** The texts of the apps used last, which take the longest to read. */
    private val known = object : LinkedHashMap<String, Set<String>>(4, .75f, true) { override fun removeEldestEntry(old: Map.Entry<String, Set<String>>) = size > 2 }

    private fun soon() { if (!waiting) { waiting = true; worker.schedule(::begin, WAIT_MS, TimeUnit.MILLISECONDS) } }

    /** Until when the looks of a call that is over may be used. */
    @Volatile private var until = Long.MAX_VALUE
    /** The call is over, often right behind a request. What it saw is learned at once, and after a few seconds it is gone in any case. */
    fun ended() { if (notes.any()) { until = SystemClock.uptimeMillis() + LAST_MS; worker.execute(::begin) } }

    private fun begin() {
        val now = SystemClock.uptimeMillis()
        notes.forget(now - KEPT_MS)
        if (now > until) notes.take()
        if (!notes.any()) { waiting = false; until = Long.MAX_VALUE; return }
        val over = until != Long.MAX_VALUE
        if (!free() || !over && now - notes.last < WAIT_MS) { worker.schedule(::begin, if (over) PAUSE_MS else WAIT_MS, TimeUnit.MILLISECONDS); return }
        waiting = false
        runCatching { gather(notes.take()) }.onFailure { TimingLog.i("AirhandTiming", "Map use failed kind=${it.javaClass.simpleName}") }
        until = Long.MAX_VALUE
    }

    private fun gather(events: List<UseNotes.Event>) {
        phone.maps.shelf() ?: return
        val launchers = PhoneHands.entries(phone)
        val apart = MapFacts.apart(phone)
        val seen = events.filterIsInstance<UseNotes.Seen>()
        fun app(one: UseNotes.Seen) = one.windows.singleOrNull { it.kind == "app" }?.app.orEmpty()
        for ((app, name) in seen.map { app(it) to it.name }.distinct()) {
            val icons = launchers.filter { it.value.packageName == app }
            val label = if (icons.size > 1) name else icons.keys.singleOrNull()
            if (app in apart || BlockedScreens.app(app) || label == null || label !in icons) continue
            var worked = 0L
            var longest = 0L
            fun <T> work(step: () -> T): T {
                while (!free()) { check(SystemClock.uptimeMillis() < until) { "The call is over" }; Thread.sleep(PAUSE_MS) }
                val from = SystemClock.uptimeMillis()
                return step().also { (SystemClock.uptimeMillis() - from).let { ms -> worked += ms; longest = maxOf(longest, ms) } }
            }
            val version = MapFacts.version(phone, app)
            val texts = work { known.getOrPut("$app $version") { AppOwnWords.texts(phone, app) } }
            val tabs = MapFacts.tabWords(phone, app)
            val labels = work { MapLabels(texts, MapFacts.people(phone), tabs, AppOwnWords.built(phone, app)) }
            val key = if (icons.size > 1) "$app/$label" else app
            val turn = phone.maps.turn(key)
            val old = AppMaps.kept.firstOrNull { it.app == key }?.pages
            val use = MapUse(key, texts, labels, tabs, old)
            for (event in events) when {
                event is UseNotes.Step -> use.step(event)
                event is UseNotes.Seen && event.at > turn && app(event) == app && (icons.size == 1 || event.name == name) -> work {
                    use.seen(MapSight(event.windows.map { it.with(it.root?.let(LiveScreen::detailed)) }, event.width, event.height), event.still) }
                else -> use.away()
            }
            val map = work { use.map(label, icons.getValue(label).label, version, System.currentTimeMillis())?.copy(turn = turn)?.also { it.text } }
            if (map != null) work { phone.maps.grew(old, map) }
            // Counts and times. Never which app, and nothing of its pages.
            val looks = seen.count { app(it) == app }
            val again = use.pages.count { it.was != null }
            val new = map?.let { it.pages.size - (old?.pages?.size ?: 0) } ?: 0
            val words = texts.size
            TimingLog.i("AirhandTiming", "Map use looks=$looks known=$again new=$new texts=$words ms=$worked longest_ms=$longest")
        }
    }

    private companion object {
        const val WAIT_MS = 1_500L
        const val PAUSE_MS = 250L
        const val KEPT_MS = 60_000L
        const val LAST_MS = 5_000L
    }
}
