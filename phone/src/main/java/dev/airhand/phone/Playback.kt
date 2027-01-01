package dev.airhand.phone

/** Prefer one visible player button. If hidden, the foreground app's own unambiguous local session. What neither takes is for
 * [AgentLoop]: a pause by the media key while something plays, everything else by the planner. Never a second action here. */
internal object Playback {
    private val player = Regex("""\b(?:player|playback|media|video|audio|play pause|pause play|seekbar|seek bar)\b""")
    private val labels = Regex("""(play|pause|resume)(?: (?:the )?(video|audio|music|song|podcast|playback))?""")

    private fun safe(view: ScreenView) = view.app.isNotBlank() && view.window.isNotBlank() && !view.partial &&
        !view.unreadable && !view.secret && !view.otherInFront && !view.dialog && !view.keyboard &&
        !view.identifiers && view.panes.isEmpty()

    fun hidden(view: ScreenView) = safe(view) && !view.paymentMetadata &&
        ScreenReader.page(view).items.none { it.overlay || it.secret || it.tappable && labels.matchEntire(Route.words(it.text)) != null }

    private fun control(view: ScreenView): Pair<ScreenItem, Boolean>? {
        if (!safe(view)) return null
        val buttons = view.items.mapNotNull { item ->
            if (!item.enabled || !item.tappable || item.role != "button" || item.editable || item.overlay ||
                item.checked != null || item.secret || item.truncated || item.area.size != 4) return@mapNotNull null
            val match = labels.matchEntire(Route.words(item.text)) ?: return@mapNotNull null
            item to (match.groupValues[1] == "pause")
        }
        val (item, pause) = buttons.singleOrNull() ?: return null
        // A bare Play button can also start a game. Require evidence of a player.
        if (!player.containsMatchIn(Route.words(item.id + " " + item.text)) &&
            view.items.none { !it.secret && !it.overlay && (player.containsMatchIn(Route.words(it.id)) ||
                Route.words(it.text) in setOf("playback speed", "full screen", "enter full screen", "next video",
                    "previous video", "next track", "previous track", "captions")) }) return null
        return item to pause
    }

    fun step(words: String, view: ScreenView, pause: Boolean): Decision? {
        val (item, offered) = control(view) ?: return null
        if (pause != offered) return null
        val step = Decision(Act.Tap(item.ref, playbackPause = pause), if (pause) "Pausing" else "Playing")
        return step.takeIf { AgentGate.check(words) == AgentGate.Check.Allow &&
            AgentGate.classify(view, emptyList(), it) == AgentGate.Check.Allow }
    }

    fun stillOffered(before: ScreenView, now: ScreenView, item: ScreenItem, pause: Boolean) =
        PreciseScroll.samePage(before, now) && control(now) == (item to pause)

    fun outcome(before: ScreenView, result: Done, pause: Boolean): String {
        val after = when (result) {
            is Done.Changed -> result.view
            is Done.Unchanged -> result.view
            is Done.Refused -> return "I couldn’t use the playback control."
        }
        val original = control(before)?.first
        val current = control(after)
        if (original != null && current != null && PreciseScroll.samePage(before, after) &&
            current.second != pause && original.area == current.first.area)
            return VoiceOutcome.DONE + if (pause) "Paused." else "Playing."
        return "I pressed ${if (pause) "Pause" else "Play"} but couldn’t confirm playback changed."
    }
}
