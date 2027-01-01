package dev.airhand.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock

/** A call's line that is ready up to OpenAI's answer. Nothing has gone over the line itself. */
internal interface HeldLine : LiveVoiceTransport {
    /** Once, on any thread: for how many milliseconds the answer holds, or null when there is none. [refused]: asking again is no use. */
    fun prepare(first: String, gone: () -> Unit, done: (holds: Long?, refused: Boolean) -> Unit)
    var camera: CallCamera?
}

/**
 * OpenAI's answer to a call, fetched before Start ("Instant Connect"), so that a call only has to
 * open its line. It holds exactly what the call would send as its opening: instructions, the assistant's name, voice, eagerness and, with Memory on,
 * the saved items. No sound, no picture, no screen text and not which phone it is: those follow after Start, as in every call.
 *
 * One at a time, kept in this process's memory only. Whatever changes the opening throws it away at once ([changed]), and Start uses it
 * only when it holds that call's own opening to the letter ([take]). So nothing that was deleted can come back through it.
 * Without one, a call starts as it always did.
 *
 * It wakes nothing: no service, alarm or wake lock. Its timers stand still while the phone sleeps, and unlocking looks again.
 */
internal class InstantConnect(
    private val make: () -> HeldLine,
    /** What a call would send first now. Off this object's lock: it reads Memory. */
    private val opening: () -> String?,
    /** A line may be prepared now: unlocked, a key, no call, no Battery Saver. */
    private val allowed: () -> Boolean,
    /** The checked network in use, or null. */
    private val network: () -> Any?,
    private val later: (Long, () -> Unit) -> Unit,
    private val clock: () -> Long,
    private val count: (Event) -> Unit = {}
) {
    enum class Event { PREPARED, USED, FAILED, NETWORK, CHANGED, EXPIRED, BROKE, MISMATCH }
    class Taken(val line: HeldLine, val ageMs: Long, val leftMs: Long)
    private class Held(val line: HeldLine, val first: String, val network: Any, val at: Long, val until: Long)

    private var held: Held? = null
    private var asking: HeldLine? = null
    /** Grows with every change, so that what was begun before it is never kept. */
    private var generation = 0
    private var look = 0
    private var failures = 0
    private var refused = false
    private var stopped = false
    /** When lines were asked for in the last hour, and which of them because the network changed. */
    private val asked = ArrayDeque<Pair<Long, Boolean>>()
    private var moved = false
    private var seen: Any? = null
    /** [seen] is known. The first word about the networks is no change. */
    private var told = false

    /** Something may have changed for the better: the phone was unlocked, a call has ended, the service began. */
    fun look(afterMs: Long = SOON_MS) {
        val mine = synchronized(this) { if (stopped) return; ++look }
        later(afterMs) { if (synchronized(this) { mine == look && !stopped }) prepare() }
    }

    /** The opening of the next call is another one. From any thread, right after the change. */
    fun changed() {
        synchronized(this) { refused = false; failures = 0 }
        drop(Event.CHANGED)
        look()
    }

    /** Android says something about its networks, often only a signal's strength. Another network in use counts, and it must stay for a while. */
    fun networkChanged() {
        val now = network()
        synchronized(this) {
            val first = !told
            told = true
            if (now == seen && !first) return
            seen = now
            if (first) return
            if (held?.network == now && now != null) return
            moved = true
        }
        drop(Event.NETWORK)
        look(QUIET_MS)
    }

    /** The prepared line for a call that opens with [first], once. Null: start as always. */
    fun take(first: String): Taken? {
        val found = synchronized(this) { held.also { held = null; look++ } }
        val now = clock()
        if (found == null) { drop(Event.CHANGED, quiet = true); return null }
        if (found.first != first || now > found.until - LAST_MS) {
            found.line.close()
            count(if (found.first != first) Event.MISMATCH else Event.EXPIRED)
            return null
        }
        count(Event.USED)
        return Taken(found.line, now - found.at, found.until - now)
    }

    fun stop() { synchronized(this) { stopped = true }; drop(Event.CHANGED, quiet = true) }

    private fun drop(why: Event, quiet: Boolean = false) {
        val (old, open) = synchronized(this) {
            generation++
            (held?.line to asking).also { held = null; asking = null }
        }
        old?.close()
        open?.close()
        if (!quiet && (old != null || open != null)) count(why)
    }

    private fun prepare() {
        val mine = synchronized(this) {
            if (asking != null || refused || stopped) return
            val fresh = held?.let { it.until - RENEW_MS - clock() } ?: 0L
            if (fresh > 0) { -1 to fresh } else generation to 0L
        }.let { (now, fresh) -> if (now < 0) return look(fresh) else now }
        if (!allowed()) return
        val net = network() ?: return
        val wait = synchronized(this) {
            val now = clock()
            while (asked.firstOrNull()?.let { now - it.first >= HOUR_MS } == true) asked.removeFirst()
            val full = asked.size >= MOST || moved && asked.count { it.second } >= MOST_MOVES
            if (full) asked.first { asked.size >= MOST || it.second }.first + HOUR_MS - now else { asked.addLast(now to moved); moved = false; null }
        }
        if (wait != null) return look(wait)
        val first = runCatching(opening).getOrNull() ?: return
        val line = make()
        var old: Held? = null
        val still = synchronized(this) {
            (mine == generation && !stopped).also { if (it) { seen = net; told = true; asking = line; old = held; held = null } }
        }
        if (!still) { line.close(); return look() }
        old?.let { it.line.close(); count(Event.EXPIRED) }
        line.prepare(first, gone = { broke(line) }) { holds, refusal -> answered(line, first, net, holds, refusal) }
    }

    private fun answered(line: HeldLine, first: String, net: Any, holds: Long?, refusal: Boolean) {
        val now = clock()
        val good = holds != null && holds > RENEW_MS
        val kept = synchronized(this) {
            if (asking !== line) null else {
                asking = null
                if (good) { held = Held(line, first, net, now, now + holds!!); failures = 0 } else { failures++; refused = refusal }
                true
            }
        }
        if (kept == null || !good) line.close()
        if (kept == null) return
        count(if (good) Event.PREPARED else Event.FAILED)
        if (good) look(holds!! - RENEW_MS) else if (!refusal) look((AGAIN_MS shl (failures - 1).coerceIn(0, 5)).coerceAtMost(HOUR_MS))
    }

    /** The line ended by itself, such as with its network. */
    private fun broke(line: HeldLine) {
        val mine = synchronized(this) { (held?.line === line).also { if (it) held = null } }
        if (!mine) return
        line.close()
        synchronized(this) { moved = true }
        count(Event.BROKE)
        look(QUIET_MS)
    }

    companion object {
        /** The one switch, on since the version after 4.11.0. Off: nothing is prepared, and every call starts as before. */
        const val ON = true
        /** After a change, an unlock or a call: more of the same often follows at once. */
        const val SOON_MS = 3_000L
        /** A network must have been the same for so long. */
        const val QUIET_MS = 8_000L
        const val AGAIN_MS = 60_000L
        const val HOUR_MS = 3_600_000L
        /** A new one takes its place so long before it expires. */
        const val RENEW_MS = 600_000L
        /** Too close to its end to be used. */
        const val LAST_MS = 30_000L
        const val MOST = 12
        const val MOST_MOVES = 4
        /** A prepared line that gives nothing for so long after Start may be dead: today's start begins beside it. */
        const val DEAD_MS = 2_000L
    }
}

/** [InstantConnect] on this phone, for as long as the accessibility service runs. Main thread, except where it says so. */
internal class InstantPhone(private val phone: PhoneApp) : AutoCloseable {
    private val handler = Handler(Looper.getMainLooper())
    private val store = phone.getSharedPreferences("instant_connect", Context.MODE_PRIVATE)
    private val counts = InstantCount({ store.getString("counts", null) }, { store.edit().putString("counts", it).apply() }) { java.time.LocalDate.now().toString() }
    private val networks = phone.getSystemService(ConnectivityManager::class.java)!!
    private val power = phone.getSystemService(PowerManager::class.java)!!
    val lines = InstantConnect({ LiveVoiceRtc(phone, VoiceSound.RATE) }, ::opening, ::allowed, { inUse(networks) },
        { ms, job -> handler.postDelayed(job, ms) }, SystemClock::elapsedRealtime, counts::add)

    private fun opening() = LiveVoiceAgent.opening(LiveVoiceWire(VoiceSound.RATE, phone.voiceModel), phone.voiceFor(phone.voiceModel), phone.personalMemory, phone.liveEagerness)
    private fun allowed() = LiveConnection.webRtc && phone.screenOn() && !phone.call.open && !power.isPowerSaveMode && phone.liveIssue() == null

    private val watch = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, now: NetworkCapabilities) = moved()
        override fun onLost(network: Network) = moved()
        // Android reports every change of a signal's strength. One look for all within a second.
        private fun moved() { if (waits.compareAndSet(false, true)) handler.postDelayed({ waits.set(false); lines.networkChanged() }, 1_000) }
    }
    private val waits = java.util.concurrent.atomic.AtomicBoolean()
    private val unlocked = object : BroadcastReceiver() { override fun onReceive(context: Context, intent: Intent) = lines.look() }

    init {
        networks.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), watch)
        phone.registerReceiver(unlocked, IntentFilter(Intent.ACTION_USER_PRESENT).apply {
            // Without a lock screen, and on some covers, Android does not say that the phone was unlocked.
            addAction(Intent.ACTION_SCREEN_ON)
        }, Context.RECEIVER_NOT_EXPORTED)
        lines.look()
    }

    /** Today's counts and yesterday's, for the call's own times. */
    fun report() = counts.line()

    override fun close() {
        runCatching { networks.unregisterNetworkCallback(watch) }
        runCatching { phone.unregisterReceiver(unlocked) }
        handler.removeCallbacksAndMessages(null)
        lines.stop()
    }

    companion object {
        /** The real network that Android has checked, Wi-Fi first. Not the default one: with a VPN on, that stays the same when Wi-Fi goes. */
        @Suppress("DEPRECATION") fun inUse(manager: ConnectivityManager): Network? = runCatching {
            manager.allNetworks.mapNotNull { network -> manager.getNetworkCapabilities(network)?.takeIf { real(it::hasCapability) }?.let { network to it } }
                .minByOrNull { (_, caps) -> if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) 1 else 0 }?.first
        }.getOrNull()

        fun real(has: (Int) -> Boolean) = has(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
            has(NetworkCapabilities.NET_CAPABILITY_INTERNET) && has(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}

/** How often lines were prepared, used and thrown away, by day: numbers and nothing else. Today's and those of the last day before with any. */
internal class InstantCount(private val read: () -> String?, private val write: (String) -> Unit, private val today: () -> String) {
    /** "2026-12-26 prepared=3 used=2", today first. */
    @Synchronized fun add(event: InstantConnect.Event) {
        val days = read()?.lines().orEmpty()
        val counts = days.firstOrNull()?.takeIf { it.substringBefore(' ') == today() }
        val name = event.name.lowercase()
        val numbers = counts.orEmpty().split(' ').drop(1).associate { it.substringBefore('=') to it.substringAfter('=').toInt() }.toMutableMap()
        val count = numbers.merge(name, 1, Int::plus)
        val line = (listOf(today()) + numbers.map { "${it.key}=${it.value}" }).joinToString(" ")
        write((listOf(line) + (if (counts == null) days.take(1) else days.drop(1))).joinToString("\n"))
        runCatching { TimingLog.i("AirhandTiming", "Prepared line $name today=$count") }
    }

    @Synchronized fun line(): String = read()?.lines()?.joinToString(" | ") ?: "none"
}

/**
 * The line of one call: the prepared one if there is one, else today's. A prepared line that fails, or gives nothing for
 * [InstantConnect.DEAD_MS], gets today's start beside it, once. The first that is connected is the call's, and the other one ends.
 */
internal class InstantLine(private val take: (String) -> InstantConnect.Taken?, private val fresh: () -> LiveVoiceTransport, private val camera: CallCamera?,
                           private val later: (Long, () -> Unit) -> Unit, private val clock: () -> Long,
                           private val report: () -> String? = { null }) : LiveVoiceTransport {
    private val open = mutableListOf<LiveVoiceTransport>()
    private var prepared: LiveVoiceTransport? = null
    private var beside = false
    private var closed = false
    @Volatile private var used: LiveVoiceTransport? = null
    @Volatile private var hear: (ShortArray) -> Unit = {}
    private lateinit var first: String
    private lateinit var receive: (String) -> Unit
    private lateinit var failed: (String) -> Unit
    private var began = 0L
    private var age: Long? = null

    override fun hear(sound: (ShortArray) -> Unit) { hear = sound }

    override fun connect(first: String, receive: (String) -> Unit, failed: (String) -> Unit) {
        this.first = first; this.receive = receive; this.failed = failed
        began = clock()
        val taken = take(first) ?: return begin(fresh())
        age = taken.ageMs
        prepared = taken.line
        begin(taken.line)
        later(InstantConnect.DEAD_MS) { again() }
    }

    private fun begin(line: LiveVoiceTransport) {
        synchronized(this) { if (!closed) open += line else null } ?: return line.close()
        line.hear { if (used === line) hear(it) }
        runCatching { line.connect(first, { came(line, it) }, { gone(line, it) }) }.onFailure { gone(line, StartWatch.FAILED) }
    }

    /** Today's start, beside a prepared line that is not connected. Once. */
    private fun again() {
        synchronized(this) { if (closed || used != null || beside || prepared == null) return; beside = true }
        begin(fresh())
    }

    private fun came(line: LiveVoiceTransport, text: String) {
        if (used === line) return receive(text)
        val started = EngineJson.read(text)?.get("type") == "session.started"
        val losers = synchronized(this) {
            if (closed || used != null || line !in open) return
            // A prepared line that begins with anything else was refused.
            // The camera joins this line alone. It goes off for good with its line, so a line that is not the call's never has it.
            if (!started) null else { used = line; (line as? HeldLine)?.camera = camera; open.filter { it !== line }.also { open.retainAll(listOf(line)) } }
        }
        if (losers == null) return if (line === prepared) gone(line, "") else receive(text)
        losers.forEach { it.close() }
        runCatching { TimingLog.i("AirhandVoice", "Instant start line=${if (line === prepared) "prepared" else if (prepared != null) "beside" else "today"} " +
            "age_ms=$age ready_ms=${clock() - began}") }
        report()?.let { counts -> runCatching { TimingLog.i("AirhandTiming", "Prepared lines $counts") } }
        receive(text)
    }

    private fun gone(line: LiveVoiceTransport, why: String) {
        if (used === line) return failed(why)
        val alone = synchronized(this) { if (closed || !open.remove(line)) return; open.isEmpty() }
        line.close()
        if (line === prepared && !synchronized(this) { beside }) again() else if (alone) failed(why)
    }

    override val pictures get() = used?.pictures == true
    override fun send(text: String) { used?.send(text) }
    override fun microphone(samples: ShortArray) = used?.microphone(samples) ?: true
    override fun finish() { used?.finish() }
    override fun close() {
        val all = synchronized(this) { closed = true; open.toList().also { open.clear() } }
        all.forEach { it.close() }
        camera?.detach()
    }
}
