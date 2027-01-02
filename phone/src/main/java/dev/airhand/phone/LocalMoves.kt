package dev.airhand.phone

/**
 * What the phone does by itself with a move that the decision model recognized ([QuickChoice]): one step it can check, or nothing, and then
 * the planner has the request as always. The model only says what was wished for. Whether it is done here is decided by the rules that hold
 * for the direct commands: a clear page, an app of this phone, and [AgentGate.sure] for whatever is pressed.
 */
internal object LocalMoves {
    /** [step]: null for the planner. [why]: a fixed word for the record, never anything that was said or shown. */
    class Choice(val step: Decision?, val why: String)

    /** Added to a request by the phone, so it is not the owner's one plain wish. */
    const val EARLIER = " (Earlier request in this conversation: "

    /** One whole wish as the owner said it. */
    fun plain(goal: String) = EARLIER !in goal && !Shortcuts.hasCustomPrefix(goal)

    // ---- A request that goes on from the one before it: "scroll down again", "just go home", "and go back".

    private fun before(goal: String) = goal.substringAfter(EARLIER, "").removeSuffix(")")
    /** What takes something back or points at something else needs the request before it. */
    private val corrects = Regex("""^(?:no|nope|not|actually|but|don t|dont|do not)\b|\b(?:instead|meant|that one|the other)\b""")
    private val joint = Regex("""^(?:and then|and|then)[, ]+""", RegexOption.IGNORE_CASE)
    /** Alone these say only "once more". Of what, the request before it says. */
    private val more = "again once one more another time times a an bit little some further same the thing keep going just please and then now it do that".split(' ').toSet()

    /** The owner's own words of [goal], for whatever the phone can do at once. The planner always gets [goal] whole. */
    fun said(goal: String): String {
        val own = goal.substringBefore(EARLIER)
        return if (own == goal || corrects.containsMatchIn(Route.words(own))) goal else own.replaceFirst(joint, "")
    }
    /** Nothing but "again" or "a bit more", behind an earlier request. */
    fun onlyMore(goal: String) = EARLIER in goal && Route.words(goal.substringBefore(EARLIER)).split(' ').all { it in more }
    /** Whether the request before [goal] is the one that was said in [words], so that "again" means what came of them. */
    fun follows(goal: String, words: List<String>) = EARLIER !in goal || Route.words(before(goal)).let { earlier ->
        words.any { Route.words(it.substringBefore(EARLIER)) == earlier || Route.words(before(it)) == earlier } }

    /** [kind]: one of the decision model's moves. [app]: the one to open, as the phone's list names it. */
    fun choose(kind: String, app: String?, goal: String, view: ScreenView, apps: List<String>, moves: LastMove, brightness: Boolean): Choice {
        val said = OwnName.apart(goal)
        // The phone's own checks of the words below are English only. The name of an app may be in any language. Where the owner speaks
        // another one they say nothing, and what the model recognized stands.
        val english = Languages.now.isEnglish
        if (english && strange(if (kind == QuickChoice.OPEN && app != null) said.replace(app, "", ignoreCase = true) else said)) return Choice(null, "letters")
        fun no(why: String) = Choice(null, why)
        fun go(act: Act, note: String, effect: Effect = Effect.NONE) = Choice(Decision(act, note, effect), "")
        fun off(shortcut: Shortcuts.Kind) = shortcut in Shortcuts.off
        fun motion() = !english || motion(said)
        /** Leaves or moves the page, so nothing may lie over it and nothing typed may be lost. */
        fun page(act: Act, note: String): Choice = if (!Reflexes.clearPage(view)) no("page") else go(act, note)
        fun direct(act: Act, note: String): Choice = if (!Reflexes.clearPage(view)) no("page") else
            Decision(act, note).takeIf { AgentGate.early(view, apps, it) }?.let { Choice(it, "") } ?: no("page")
        fun scroll(direction: Direction) = if (off(Shortcuts.Kind.SCROLL)) no("off") else if (!Reflexes.movable(view, direction)) no("lists")
            else direct(Act.Scroll(null, direction), "Scrolling")
        /** All the way. Without a list that moves up and down there is no way to go, and of two, such as a sheet over a feed, nobody knows which is meant. */
        fun end(direction: Direction) = if (view.items.none { it.scrollable && it.enabled && it.axis != "horizontal" } || Scrolling.multiplePanels(view)) no("lists")
            else scroll(direction).let { found -> found.step?.let { Choice(it.copy(act = Act.Scroll(null, direction, far = true)), "") } ?: found }
        fun volume(value: String) = if (otherSound(said)) no("sound") else go(Act.Control(SystemControl.MEDIA_VOLUME, value), "Changing the volume", Effect.CHANGE)
        fun track(value: String) = if (off(Shortcuts.Kind.MEDIA)) no("off") else go(Act.Control(SystemControl.MEDIA, value), "Changing the track", Effect.CHANGE)
        fun bright(value: String) = if (brightness) go(Act.Own(OwnMove.BRIGHTNESS, value), "Changing the brightness", Effect.CHANGE) else no("permission")
        fun press(item: ScreenItem?, known: Boolean = false): Choice {
            val act = Act.Tap(item?.ref ?: return no("name"))
            return if (!Reflexes.clearPage(view) || !AgentGate.sure(view, act, known)) no("control") else go(act, "Opening selection")
        }
        /** The same move as the last one, on the same page. */
        fun again(forward: Boolean): Choice {
            val last = moves.on(view)
            if (last is Act.Zoom && !forward) return page(last, "Once more")
            val act = last as? Act.Scroll ?: return no("nothing")
            if (forward && act.direction != Direction.DOWN && act.direction != Direction.RIGHT) return no("nothing")
            return if (off(Shortcuts.Kind.SCROLL)) no("off") else direct(act, "Once more")
        }
        return when (kind) {
            "back" -> if (off(Shortcuts.Kind.BACK_HOME)) no("off") else direct(Act.Back, "Going back")
            "home" -> if (off(Shortcuts.Kind.BACK_HOME)) no("off") else go(Act.Home, "Going home") // From any page: it throws nothing away.
            "scroll_down" -> scroll(Direction.DOWN)
            "scroll_up" -> scroll(Direction.UP)
            "to_top" -> end(Direction.UP)
            "to_bottom" -> end(Direction.DOWN)
            "scroll_left" -> if (!motion()) no("motion") else scroll(Direction.LEFT)
            "scroll_right" -> if (!motion()) no("motion") else scroll(Direction.RIGHT)
            QuickChoice.OPEN -> if (off(Shortcuts.Kind.OPEN_APP)) no("off")
                // The list can be older than the page. Of two apps with one name only the words can say which ([AppNames.choice]).
                else if (app == null || app !in apps || AppNames.choice(app.substringBeforeLast(" ("), apps, listOf(said))?.let { it.selected != app } == true) no("name")
                else if (app == OwnName.LABEL && AppNames.onPage(app, view)) no("name")
                else direct(Act.OpenApp(app), "Opening app")
            "next", "previous" -> {
                val tab = "tab" in Route.words(said).split(' ')
                if (off(Shortcuts.Kind.TABS_PHOTOS)) no("off")
                else if (tab) press(Reflexes.besideTab(view, kind))
                else Reflexes.photoControl(view, kind)?.let { press(it, known = true) } ?: if (kind == "next") again(forward = true) else no("nothing")
            }
            "repeat" -> again(forward = false)
            "close" -> close(view)
            "recents" -> page(Act.Own(OwnMove.RECENTS), "Showing recent apps")
            "notifications" -> page(Act.Own(OwnMove.NOTIFICATIONS), "Showing notifications")
            "screenshot" -> go(Act.Own(OwnMove.SCREENSHOT), "Taking a screenshot", Effect.CHANGE)
            "lock" -> go(Act.Lock, "Locking the phone")
            "zoom_in" -> if (!motion()) no("motion") else page(Act.Zoom(ZoomDirection.IN), "Zooming in")
            "zoom_out" -> if (!motion()) no("motion") else page(Act.Zoom(ZoomDirection.OUT), "Zooming out")
            "flash_on" -> go(Act.Control(SystemControl.FLASHLIGHT, "on"), "Turning on the flashlight", Effect.CHANGE)
            "flash_off" -> go(Act.Control(SystemControl.FLASHLIGHT, "off"), "Turning off the flashlight", Effect.CHANGE)
            "volume_up" -> volume("up")
            "volume_down" -> volume("down")
            "volume_max" -> volume("max")
            "mute" -> volume("mute")
            "bright_up" -> bright("up")
            "bright_down" -> bright("down")
            "next_track" -> track("next")
            "previous_track" -> track("previous")
            "play", "pause" -> {
                if (off(Shortcuts.Kind.MEDIA)) return no("off")
                Playback.step(said, view, kind == "pause")?.let { Choice(it, "") }
                    // Without a visible control only a pause is safe to send: it cannot start another app's sound.
                    ?: if (kind == "pause") track("pause") else no("control")
            }
            else -> {
                val settings = SettingsPage.find(kind.substringAfter("settings:", "")) ?: return no("nothing")
                page(Act.OpenSettings(settings), "Opening settings")
            }
        }
    }

    /**
     * How a step ends whose result the phone reads by itself: what to say, and whether it stays silent. Null when that proves
     * nothing, and then the planner looks. Opening an app, back, home, a scroll and a tap end as the direct commands do.
     */
    fun ended(act: Act, view: ScreenView, result: Done): Pair<String, Boolean>? {
        val report = when (result) { is Done.Changed -> result.report; is Done.Unchanged -> result.report; is Done.Refused -> return null }
        val after = (result as? Done.Changed)?.view
        return when (act) {
            is Act.Control -> report.takeIf { when {
                act.control != SystemControl.MEDIA -> true
                act.value == "pause" -> it.endsWith(NOTHING_PLAYS) || it == ForegroundPlayer.PAUSED
                else -> it.endsWith(PLAYS) || it == ForegroundPlayer.PLAYING
            } }?.let { (if (act.value == "pause") "Paused." else it) to false }
            is Act.Own -> when (act.move) {
                OwnMove.BRIGHTNESS, OwnMove.SCREENSHOT -> report.takeIf { it.isNotEmpty() }?.let { it to false }
                OwnMove.RECENTS, OwnMove.NOTIFICATIONS -> if (after != null) "It is open." to true else null
            }
            // Only the app that has the page can be in front after it, whether or not it was before.
            is Act.OpenSettings -> if (after != null && after.appName.equals(act.page.app, true)) "The page is open." to true else null
            is Act.Zoom -> if (after != null) "Zoomed ${act.direction.name.lowercase()}." to true else null
            is Act.Scroll -> if (!act.far) null else {
                val end = if (act.direction == Direction.UP) "top" else "bottom"
                when (result) {
                    is Done.Changed -> if (result.ended) "You’re at the $end." to true
                        else "I’ve stopped scrolling. The page goes on further ${act.direction.name.lowercase()}." to false
                    else -> if ((result as Done.Unchanged).ended) "You’re already at the $end." to false else null
                }
            }
            is Act.Tap -> act.playbackPause?.let { pause ->
                Playback.outcome(view, result, pause).takeIf { it.startsWith(VoiceOutcome.DONE) }?.removePrefix(VoiceOutcome.DONE)?.let { it to true } }
            else -> null
        }
    }
    const val PLAYS = "Something is playing now."
    const val NOTHING_PLAYS = "Nothing is playing now."

    /** A letter English does not have. */
    fun strange(words: String) = words.any { it.isLetter() && it !in 'a'..'z' && it !in 'A'..'Z' }

    /** The page's own motion is named. Without that, "to the right" or "bigger" may be about a thing on the screen, such as a
     * widget to move or to resize. The model does not tell these apart, so the planner looks. */
    private fun motion(said: String) = Route.words(said).split(' ').any { it.startsWith("scroll") || it.startsWith("swip") || it.startsWith("zoom") }

    /** Another sound than that of the apps is named: the ring, an alarm, a call or a notification. */
    private fun otherSound(said: String): Boolean {
        val words = Route.words(said).split(' ')
        return SystemControl.entries.any { it.volume && it != SystemControl.MEDIA_VOLUME && it.wire.removeSuffix("_volume") in words.map { w -> w.removeSuffix("s").removeSuffix("er") } }
    }

    /** What is in front goes by its one close control, or by Back when Android itself put it there. */
    private fun close(view: ScreenView): Choice {
        if (view.frame == null || view.partial || view.unreadable || view.secret || view.keyboard || view.edits.isNotEmpty()) return Choice(null, "page")
        val controls = view.items.filter { it.tappable && it.enabled && AgentGate.closes(it) }
        if (controls.isEmpty() && view.app in ANDROID) return Choice(Decision(Act.Back, "Closing"), "")
        val act = Act.Tap(controls.singleOrNull()?.ref ?: return Choice(null, "control"))
        return if (AgentGate.sure(view, act, known = true, dialog = true)) Choice(Decision(act, "Closing"), "") else Choice(null, "control")
    }
    private val ANDROID = setOf("android", "com.android.systemui")
}

/** Small moves of Android itself that no planner asks for. */
internal enum class OwnMove(val shows: Boolean) { RECENTS(true), NOTIFICATIONS(true), SCREENSHOT(false), BRIGHTNESS(false) }

/** The brightness as the owner sees it on the slider, which moves the way the eye does, and as Android keeps it: 1 to 255. */
internal object Brightness {
    private const val R = 0.5
    private const val A = 0.17883277
    private const val B = 0.28466892
    private const val C = 0.55991073

    fun percent(kept: Int): Int {
        val light = (kept - 1) / 254.0 * 12
        return Math.round(100 * if (light <= 1) Math.sqrt(light) * R else A * Math.log(light - B) + C).toInt().coerceIn(0, 100)
    }
    fun kept(percent: Int): Int {
        val place = percent / 100.0
        val light = if (place <= R) (place / R) * (place / R) else Math.exp((place - C) / A) + B
        return (1 + Math.round(light.coerceIn(0.0, 12.0) / 12 * 254).toInt()).coerceIn(1, 255)
    }
    /** What to set for "up", "down" or "40%", from [now]. */
    fun target(value: String, now: Int): Int? = VolumeLevel.points(value)?.let { points ->
        kept((percent(now) + points).coerceIn(0, 100)).let { if (points > 0) maxOf(it, now) else minOf(it, now) }
    } ?: VolumeLevel.percent(value)?.let(::kept)
}
