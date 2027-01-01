package dev.airhand.phone

/** A transport starts a caption on its accepted reply boundary. An empty
 * speaker queue can mean "not yet" or "finished". Only a real cut revokes it. */
internal class LiveVoiceCaptions(
    private val now: () -> Long, private val played: () -> Long, private val pending: () -> Int,
    private val rate: Int, private val later: (Long, () -> Unit) -> Unit,
    private val muted: () -> Boolean,
    /** The spoken words stay off the screen. A [banner] is not spoken, so it still shows. */
    private val hidden: () -> Boolean = { false }, private val show: (LiveEvent.Said) -> Unit
) {
    private class Reply(val base: Long, var changed: Long) {
        var text = ""
        var visible = ""
        var final = false
        var quietSince: Long? = null
        var drained = false
        var lastPlayed = base
    }

    private var reply: Reply? = null
    private var bannerUntil = 0L
    private var revision = 0L
    private var visible = false
    private var cut = false

    private fun display(words: String) {
        if (words.isEmpty() && !visible) return
        visible = words.isNotEmpty()
        show(LiveEvent.Said(words, final = !visible, model = true))
    }

    fun begin() {
        revision++
        cut = false
        reply = Reply(played(), now())
        if (bannerUntil == 0L) display("")
        else schedule((bannerUntil - now()).coerceAtLeast(0))
    }

    fun interrupt() {
        revision++
        reply = null
        bannerUntil = 0
        cut = true
        display("")
    }

    fun banner(text: String) {
        reply = null
        cut = false
        bannerUntil = now() + 3500L
        display(if (text.length <= 180) text else text.take(179) + "…")
        schedule(3500L)
    }

    fun ownerSpoke() {
        if (bannerUntil != 0L) interrupt()
    }

    fun playback(talking: Boolean) {
        val current = reply ?: return
        current.drained = !talking
        current.quietSince = null
        reveal()
    }

    fun words(words: String, final: Boolean) {
        if (words.isBlank() || cut) return
        if (reply == null || reply?.final == true) begin()
        val current = checkNotNull(reply)
        current.text = ChatText.of(words.trim(), pending = !final).text.trimEnd()
        current.final = final
        current.changed = now()
        current.quietSince = null
        reveal()
    }

    private fun schedule(delay: Long) {
        val version = ++revision
        later(delay) { if (version == revision) reveal() }
    }

    private fun reveal() {
        val time = now()
        if (time < bannerUntil) return schedule(bannerUntil - time)
        if (bannerUntil != 0L) {
            bannerUntil = 0
            display("")
        }
        val current = reply ?: return
        if (current.text.isEmpty()) return
        val queued = if (current.drained) 0 else pending()
        val drained = current.final && queued == 0
        val position = played()
        if (position > current.lastPlayed) {
            current.changed = time
            current.lastPlayed = position
        }
        val spoken = ((position - current.base).coerceAtLeast(0) * 14L / rate).toInt()
        val full = current.text
        var end = if (drained || muted()) full.length else minOf(full.length, spoken)
        if (end < full.length) end = full.lastIndexOf(' ', end).coerceAtLeast(0)
        if (hidden()) {
            // Switched off in the middle of a reply: what is there goes too.
            if (visible) display("")
            current.visible = ""
        } else if (end > 0 && (end >= current.visible.length || !full.startsWith(current.visible)) &&
            full.take(end) != current.visible) {
            current.visible = full.take(end)
            display(current.visible)
        }
        // Recheck pending audio even after a final caption arrived first.
        // A late start postpones expiry. A cut invalidates every queued tick.
        if (queued > 0) current.quietSince = null
        else if (current.quietSince == null) current.quietSince = time
        val quiet = current.quietSince?.let { time - it } ?: 0L
        // Retain the previous upper bound only for a stalled speaker.
        if (quiet >= 1500L || time - current.changed >= 16_500L) {
            display("")
            reply = null
            return
        }
        schedule(minOf(80L, 1500L - quiet))
    }
}
