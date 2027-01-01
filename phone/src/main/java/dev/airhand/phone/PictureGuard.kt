package dev.airhand.phone

/** The reason travels with the summary even if the relevant window or item is left out of it. */
internal enum class PictureBlock(val note: String) {
    PRIVATE("No picture available because a window contains a private field or credential screen. Ask the owner if needed."),
    UNKNOWN("No picture available because $APP_NAME couldn't check the whole screen. Ask the owner if needed."),
    /** Android refuses a picture of a protected window, of the system or of an app such as a bank's. Its items are still read. */
    REFUSED("No picture available because Android does not allow a picture of this window. Its items are listed in full.");

    companion object {
        /** What [PictureGuard] asks of a fresh reading before it gives a picture, asked of the page as it was just read. */
        fun clear(windows: List<RawWindow>) = from(windows) == null && windows.none { it.root == null || DeviceIdentifiers.visible(it) }

        fun from(windows: List<RawWindow>): PictureBlock? {
            if (windows.none { it.kind == "app" || it.kind == "dialog" }) return UNKNOWN
            for (window in windows) {
                val root = window.root
                val app = window.kind == "app" || window.kind == "dialog"
                if (root != null && ScreenReader.blockedWindow(window)) return PRIVATE
                // A private field is painted black where its place is certain ([Blackout.private]).
                if (root?.holdsSecret == true && (!app || Blackout.private(window) == null)) return PRIVATE
                // What was not read matters only in a window of the picture, and there only when it cannot be painted black. The status
                // bar, the keyboard and the handles at the edge are in no picture.
                if (window.inputUnread || app && (root == null || Blackout.unread(window) == null)) return UNKNOWN
            }
            return null
        }
    }
}

/**
 * All frames since the last unsafe read share a ticket. Revoking it also retires copies already handed
 * to the planner, a comparison or the recorder. A later clear read can only authorize a new capture.
 * Neither an old event nor the absence of events is evidence about the current window contents.
 */
internal class PictureGuard(
    /** Null when the screen kept changing while it was read, with nothing private or unread seen. That is no answer either way. */
    private val read: () -> List<RawWindow>?,
    private val discard: () -> Unit,
    /** Which check dropped the pictures and how many had been handed over. Never what was on the screen. */
    private val note: (String) -> Unit = {},
    /** When the screen last changed, and the time now, both in uptime. */
    private val changedAt: () -> Long = { 0L },
    private val clock: () -> Long = { Long.MAX_VALUE }
) {
    @Volatile private var current = Ticket()

    internal enum class Verdict { CLEAR, NO, UNSTEADY }

    inner class Ticket {
        @Volatile var blocked: PictureBlock? = null
            private set
        @Volatile var given = 0

        fun revoke(reason: PictureBlock) { blocked = reason }

        /** Check at the actual write, including a tier retry after a delay. The connection has already
         * committed to a length. A late veto sends plain JSON with trailing spaces and no image parts. */
        fun payload(body: ByteArray, textOnly: (String) -> ByteArray): ByteArray {
            if (check()) return body
            val note = (blocked ?: PictureBlock.UNKNOWN).note
            val plain = textOnly(note)
            if (plain.size > body.size) throw Blocked(note)
            return ByteArray(body.size) { 32 }.also { plain.copyInto(it) }
        }

        fun check(layout: TaskFrames.Layout? = null, excludeIdentifiers: Boolean = false, excludeChat: Boolean = false) =
            verify(layout, excludeIdentifiers, excludeChat) == Verdict.CLEAR

        internal fun verify(layout: TaskFrames.Layout? = null, excludeIdentifiers: Boolean = false,
                            /** For a picture that leaves for a researcher: not while the chat is open in any window, whichever is in front. */
                            excludeChat: Boolean = false,
                            /** Whether a number of the device stands on it, when the answer is CLEAR. */
                            number: (Boolean) -> Unit = {},
                            /** Where something is to be painted black, when the answer is CLEAR. */
                            black: (Blackout) -> Unit = {}): Verdict {
            if (blocked != null) return Verdict.NO
            // Not verified now, so not given now. It retires nothing: the next use checks again.
            val windows = runCatching { if (Pictures.allowed) read() else emptyList() }.getOrElse { emptyList() } ?: return Verdict.UNSTEADY
            val reason = PictureBlock.from(windows)
            if (reason != null || windows.any { it.root == null }) {
                note("dropped by=check reason=${(reason ?: PictureBlock.UNKNOWN).name.lowercase()} windows=${windows.size} given=$given")
                reject(reason ?: PictureBlock.UNKNOWN)
                return Verdict.NO
            }
            // Navigation to another readable page retires the target, not earlier eligible recordings.
            if (layout != null && windows.filter { it.kind == "app" || it.kind == "dialog" }
                    .map { it.id to it.bounds } != layout.windows) return Verdict.NO
            if (excludeIdentifiers && windows.any(DeviceIdentifiers::visible)) return Verdict.NO
            if (excludeChat && windows.any { it.app == OwnPages.APP && (it.kind == "app" || it.kind == "dialog") }) return Verdict.NO
            number(windows.any(DeviceIdentifiers::visible))
            if (layout != null) black(Blackout.of(windows).within(layout))
            return if (blocked == null) Verdict.CLEAR else Verdict.NO
        }
    }

    @Synchronized fun reject(reason: PictureBlock, clear: Boolean = true) {
        current.revoke(reason)
        current = Ticket()
        if (clear) discard()
    }

    /** Bind a primed picture to the new request. A later veto from these hands must retire it too. */
    fun adopt(view: ScreenView): ScreenView? {
        val frame = view.frame ?: return null
        val ticket = current
        if (frame.ticket == null || frame.ticket.blocked != null || !ticket.check() || view.pictureBlock != null) return null
        return view.copy(frame = frame.withTicket(ticket))
    }

    /** Guard the producer too, including continuous captures between observations. Never cache a partial frame.
     * Throws [TaskFrames.NotNow] when there was no picture for a reason that says nothing about the page. */
    fun capture(layout: TaskFrames.Layout, take: (Blackout) -> TaskFrames.Picture?): TaskFrames.Picture? {
        val ticket = current
        val still = changedAt()
        var black = Blackout.NONE
        var number = false
        fun clear() = when (ticket.verify(layout, number = { number = it }) { black = it }) {
            Verdict.CLEAR -> true
            Verdict.NO -> false
            Verdict.UNSTEADY -> throw TaskFrames.NotNow()
        }
        if (!clear()) return null
        val painted = black
        val numbered = number
        // The pixels can be a moment behind the boxes that Android reports.
        if (!painted.empty && clock() - still < QUIET) throw TaskFrames.NotNow()
        val picture = try { take(painted) } catch (later: TaskFrames.NotNow) {
            // Android's pace hides what else it would have said, so the screen itself is asked again before the earlier ones stand.
            clear()
            throw later
        } catch (_: Throwable) { null }
        if (picture == null || picture.bytes.isEmpty()) {
            note("dropped by=capture given=${ticket.given}")
            reject(PictureBlock.UNKNOWN, clear = picture == null)
            return picture
        }
        if (!clear()) return null
        // Pages such as About phone may be seen, and the planner reads their rows. But a number that came or went meanwhile is no page at rest.
        if (number != numbered) throw TaskFrames.NotNow()
        // What was painted over may have stood elsewhere for a moment. The picture is dropped, and taken again once the page rests.
        if (black != painted || !painted.empty && changedAt() != still) {
            note("dropped by=moved")
            throw TaskFrames.NotNow()
        }
        ticket.given++
        return TaskFrames.Picture(picture.bytes, picture.samples, ticket, painted.thousandths(layout.width, layout.height))
    }

    companion object {
        /** How long nothing may have changed before a picture in which something is painted black. */
        const val QUIET = 150L
        /** How often a restless screen is read before a picture is not verified for now. */
        private const val READS = 3

        /** One check of the screen, before a picture or after it. [read] also says whether nothing changed meanwhile. What any of its reads
         * saw counts, also when the next no longer sees it: a code can fill itself in and be gone again. */
        fun reading(windowAt: () -> Long, read: () -> Pair<List<RawWindow>, Boolean>): List<RawWindow>? {
            val window = windowAt()
            val seen = mutableListOf<List<RawWindow>>()
            repeat(READS) {
                val (windows, steady) = read()
                if (PictureBlock.from(windows) != null || windows.any { it.root == null }) return windows
                seen += windows
                restless(seen, steady)?.takeIf { steady || windowAt() == window }?.let { return it }
            }
            return null
        }

        /**
         * What [reads] of a page that never rests say together, or null while they do not suffice. Something on it changed during each of them,
         * so one alone can have missed what was only coming. Two whole ones, one after the other, of the very same windows have not: each saw all of
         * it, and [capture] reads again behind the picture. Each has passed [PictureBlock.from]. Where something is to be painted black the
         * place must be certain, so such a page has to rest, and so has one with a number of the device.
         * [rests]: nothing changed during the last one, which is enough if all before it saw the same to paint black and the same of such numbers.
         */
        fun restless(reads: List<List<RawWindow>>, rests: Boolean = false): List<RawWindow>? {
            val black = reads.map(Blackout::of)
            val number = reads.map { it.any(DeviceIdentifiers::visible) }
            if (rests) return reads.last().takeIf { black.all { it == black.last() } && number.all { it == number.last() } }
            val last = reads.takeLast(2).takeIf { it.size == 2 } ?: return null
            fun windows(read: List<RawWindow>) = read.map { listOf(it.id, it.kind, it.app, it.bounds, it.focused) }
            return last[1].takeIf { windows(last[0]) == windows(last[1]) && black.all { it.empty } && number.none { it } }
        }
    }
}
