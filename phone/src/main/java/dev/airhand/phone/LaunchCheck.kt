package dev.airhand.phone

/** Only for launch-only actions. A matching label in a background window is not proof of focus.
 * The deadline includes the normal input delay. Never dispatch again or start a second frame wait.
 * An app that starts cold may need seconds: it is waited for up to [LIMIT], and the last look comes after that.
 *
 * On the phone an app stood in front with the focus while no read of its windows matched. So when Android's own event says
 * since [since] that this app is in front, and [SETTLED] later no window of another app has the focus, the app counts as open
 * ([inFront]). That answers only "is it open": the caller gets no controls and no picture from it. */
internal class LaunchCheck(private val name: String, val app: String, private val since: Long = 0L,
                           /** The app and time of the last activity Android told about. */
                           private val front: () -> Pair<String, Long>? = { null }) {
    /** Confirmed by Android's event and not by a read. */
    var inFront = false
        private set

    fun await(start: Long, now: () -> Long, sleep: (Long) -> Unit, current: () -> Boolean,
              /** Told why a read did not match, in fixed words only. */
              missed: (String) -> Unit = {}, read: () -> PhoneHands.Look?): PhoneHands.Look? {
        val deadline = start + LIMIT
        var next = start + TaskFrames.AFTER_INPUT
        while (current()) {
            val at = now()
            if (next > at) sleep(next - at)
            if (!current()) break
            val last = now() >= deadline
            val look = read()
            if (!current()) break
            val miss = miss(look)
            if (miss.isEmpty()) return look
            missed(miss.joinToString(","))
            if (told(look, now())) { inFront = true; return null }
            if (last) break
            next = minOf(now() + if (now() - start < SOON) 40L else 100L, maxOf(deadline, now()))
        }
        return null
    }

    /** Which conditions [look] fails. Empty: the app is in front, has the focus and can be read. */
    fun miss(look: PhoneHands.Look?): List<String> {
        val view = look?.summary?.view ?: return listOf("no_page")
        val focused = look.windows.filter { it.focused && (it.kind == "app" || it.kind == "dialog") }
        val focus = focused.singleOrNull()
        return listOfNotNull("app".takeIf { view.app != app }, "name".takeIf { view.appName != name }, "foreign".takeIf { view.otherInFront },
            "unreadable".takeIf { view.unreadable }, "no_focus".takeIf { focused.isEmpty() }, "two_focus".takeIf { focused.size > 1 },
            "focus_app".takeIf { focus != null && focus.app != app }, "no_root".takeIf { focus != null && focus.root == null },
            "window_id".takeIf { focus != null && view.window != app + "#" + focus.id })
    }

    /** Android says the app is in front, long enough for the reads to have caught up, and no other app has the focus in [look]. */
    fun told(look: PhoneHands.Look?, now: Long): Boolean {
        val event = front() ?: return false
        return event.first == app && event.second >= since && now - event.second >= SETTLED &&
            look?.windows.orEmpty().none { it.focused && (it.kind == "app" || it.kind == "dialog") && it.app.isNotBlank() && it.app != app }
    }

    companion object {
        const val LIMIT = 8_000L
        private const val SOON = 1_000L
        const val SETTLED = 1_000L
        /** Why the page in [look] is not the home app [app]'s own, in front with the focus. Empty: it is. Without a default home app
         * Android names its own chooser, which is never in front as an app. */
        fun home(look: PhoneHands.Look, app: String) = LaunchCheck(look.summary.view.appName, app).miss(look) +
            listOfNotNull("dialog".takeIf { look.summary.view.dialog })
        const val UNCONFIRMED = "I couldn’t confirm the app opened."
        /** Android took the launch, and the words it was for had ended ([current]) before the app had the focus: it comes all the same. */
        fun cutShort(result: Done?, current: Boolean) = !current && (result as? Done.Refused)?.reason == UNCONFIRMED
    }
}
