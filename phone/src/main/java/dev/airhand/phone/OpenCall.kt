package dev.airhand.phone

/**
 * What an open voice call holds so that it can go on with the screen off or the phone locked: the foreground service
 * that lets the call run in Android's deep sleep, a wake lock for the processor, and the provider keys, which the Android key store gives out
 * only on an unlocked phone. All of it from the moment the call opens until it ends, however it ends, and nothing of it
 * at any other time.
 *
 * The keys are copies in this process's memory. They are never written, logged or handed out: [key] lends one for the
 * time of its use, and [close] overwrites them. The stored keys keep their own protection.
 */
internal class OpenCall(private val service: (Boolean) -> Unit, private val awake: (Boolean) -> Unit,
                        /** Opens a stored key. Off the main thread, and only while the phone is unlocked. */
                        private val read: (KeySlot, (ByteArray) -> Unit) -> Unit,
                        private val background: (() -> Unit) -> Unit,
                        /** Before a key is read for a call that begins. */
                        private val ready: (KeySlot) -> Unit = {}) {
    private val keys = java.util.EnumMap<KeySlot, ByteArray>(KeySlot::class.java)
    private var turn = 0
    /** How often each stored key was removed or replaced. */
    private val changes = java.util.EnumMap<KeySlot, Int>(KeySlot::class.java)
    @Volatile var open = false
        private set

    /** The call opens on the unlocked screen. [slots]: the keys it can need. */
    fun begin(slots: Set<KeySlot>) {
        val mine = synchronized(this) { wipe(); open = true; ++turn }
        runCatching { awake(true) }
        runCatching { service(true) }.onFailure { runCatching { TimingLog.i("AirhandVoice", "Call service not started ${it.javaClass.simpleName}") } }
        fetch(slots, mine)
    }

    /** The call goes on past the time its wake lock was taken for. */
    fun stay() { if (open) runCatching { awake(true) } }

    private fun fetch(slots: Set<KeySlot>, mine: Int) = background {
        for (slot in slots) runCatching {
            ready(slot)
            val before = synchronized(this) { changes[slot] }
            // A call that has ended meanwhile keeps nothing, nor does any keep a key that was removed or replaced while it was read.
            read(slot) { key -> synchronized(this) { if (open && turn == mine && changes[slot] == before) { keys[slot]?.fill(0); keys[slot] = key.copyOf() } } }
        }.onFailure { runCatching { TimingLog.i("AirhandVoice", "Call key not held ${it.javaClass.simpleName}") } }
    }

    /** The stored key was removed or replaced: the copy goes at once, and the new one, if there is one, takes its place. */
    fun changed(slot: KeySlot) {
        val mine = synchronized(this) {
            changes.merge(slot, 1, Int::plus)
            keys.remove(slot)?.fill(0) ?: return
            turn
        }
        fetch(setOf(slot), mine)
    }

    /** Safe to call at any time and more than once. */
    fun close() {
        synchronized(this) { open = false; turn++; wipe() }
        runCatching { service(false) }
        runCatching { awake(false) }
    }

    private fun wipe() {
        keys.values.forEach { it.fill(0) }
        keys.clear()
    }

    fun holds(slot: KeySlot) = synchronized(this) { open && slot in keys }

    /** Lends the key of an open call. False when there is none. The copy is overwritten after [use]. */
    fun key(slot: KeySlot, use: (ByteArray) -> Unit): Boolean {
        val copy = synchronized(this) { if (open) keys[slot]?.copyOf() else null } ?: return false
        try { use(copy) } finally { copy.fill(0) }
        return true
    }
}

/**
 * The helper's credential for the summary of a call that has ended, which is made at once, also on a phone that is locked by then. A copy of
 * the call's own, from its end until that summary is made or has failed, then overwritten. Only [OpenAI.summarise] is given it. Of a subscription it
 * is the access token alone, so nothing can be renewed with it. [awake]: the processor, for as long.
 */
internal class SummaryKey(private val awake: (Boolean) -> Unit) {
    private var slot: KeySlot? = null
    private var key = ByteArray(0)
    /** Ended calls whose summary is not settled yet. */
    private var calls = 0

    /** Just before [call] closes. [done] follows each one. */
    @Synchronized fun take(from: KeySlot, call: OpenCall) {
        calls++
        runCatching { awake(true) }
        runCatching { call.key(from) { held ->
            wipe()
            key = if (from == KeySlot.CHATGPT) ChatGptSession.read(held).access.toByteArray() else held.copyOf()
            slot = from
        } }
    }

    /** The summary of one call is made, or can't be made now. */
    @Synchronized fun done() {
        if (--calls > 0) return
        calls = 0
        wipe()
        runCatching { awake(false) }
    }

    /** The stored one was removed or replaced. */
    @Synchronized fun changed(from: KeySlot) { if (slot == from) wipe() }

    private fun wipe() { key.fill(0); key = ByteArray(0); slot = null }

    /** Lends it for one connection. False when there is none for [from]. The copy is overwritten after [use]. */
    fun lend(from: KeySlot, use: (ByteArray) -> Unit): Boolean {
        val copy = synchronized(this) { if (slot == from) key.copyOf() else null } ?: return false
        try { use(copy) } finally { copy.fill(0) }
        return true
    }
}
