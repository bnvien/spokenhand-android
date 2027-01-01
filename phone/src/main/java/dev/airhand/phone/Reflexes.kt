package dev.airhand.phone

/** One unambiguous navigation command. A miss always falls through to the planner.
 * The caller still dispatches through the request's AgentExecutor.
 */
internal object Reflexes {
    private val compound = Regex("""\b(and|or|then|if|after|before|when|unless|except|also|but|not|don t)\b""")
    private val direction = Regex("""(scroll|swipe) (up|down|left|right)""")
    private val tab = Regex("""(?:go to |open |switch to |show )?(?:the )?(next|previous) tab""")
    private val photo = Regex("""(?:go to |show |open )?(?:the )?(next|previous) (?:photo|picture|image)""")
    private val prefix = Regex("""^(?:tap on|tap|press|open|go to|switch to|show|select) (?:the )?""")
    private val open = Regex("""^(?:open|launch|start|(?:go |switch )(?:back )?to|back to|return to) (?:the )?(.+?)(?: app)?$""")
    /** Home is a place of Android here, never an app of that name. */
    private val toHome = Regex("""(?:(?:go |switch )(?:back )?to|back to|return to) (?:the )?home(?: screen)?""")

    private val polite = Regex("""^(?:can|could|would) you (?:please )?""")
    // Route.words strips punctuation. Reject quotations first, keeping apostrophes inside names.
    private val quotedOrSplit = Regex("""[;:\n"“”‘«»`]|(?:^|[^\p{L}\p{N}])['’]|['’](?:$|[^\p{L}\p{N}])""")

    // Only explicit device navigation. Bare "home" can be a destination or an app tab.
    private val navigation = Regex("""(?:please )?(?:go back|take me back|go to the home screen)(?: please)?[.!]?""",
        RegexOption.IGNORE_CASE)

    /** What [read] makes of the whole phrase, else of the phrase without the assistant's name at its edges. The words as they are
     * come first, so that a name such as "Home" takes nothing from a command. A name right behind the name of something, as in
     * "open notes Velrin", may belong to it: that is for the planner. */
    private fun <T : Any> named(said: String, bare: (String) -> List<OwnName.Bare> = OwnName::bare, read: (String) -> T?): T? =
        read(said) ?: bare(said).firstNotNullOfOrNull { if (it.apart || !asksByName(it.rest)) read(it.rest) else null }

    private fun asksByName(words: String): Boolean {
        val command = Route.words(words).removePrefix("please ").removeSuffix(" please").replaceFirst(polite, "")
        if (listOf(tab, photo, toHome).any { it.matches(command) }) return false
        return open.matches(command) || prefix.containsMatchIn(command)
    }

    fun navigationOnly(said: String, view: ScreenView, apps: List<String>): Decision? = named(said) { navigation(it, view, apps) }

    private fun navigation(said: String, view: ScreenView, apps: List<String>): Decision? {
        val (words, mine) = Shortcuts.expand(said)
        if (!mine && !Shortcuts.on(Shortcuts.Kind.BACK_HOME)) return null
        if (!navigation.matches(words)) return null
        if (!clearPage(view)) return HOME.takeIf { homeOnly.matches(words) }
        return decided(said, view, apps)?.takeIf {
            (it.act == Act.Back || it.act == Act.Home) && AgentGate.early(view, apps, it)
        }
    }

    internal fun clearPage(view: ScreenView) =
        view.frame != null && !view.partial && !view.unreadable && !view.otherInFront &&
        !view.dialog && !view.keyboard && !view.secret && view.edits.isEmpty() && view.panes.isEmpty()

    /** Home throws nothing away: a draft, a dialog and a private page stay as they are behind it. So it needs no clear page. Back can. */
    private val HOME = Decision(Act.Home, "Going home")
    private val homeOnly = Regex("""(?:please )?go to the home screen(?: please)?[.!]?""", RegexOption.IGNORE_CASE)

    /** Whether it is clear what moves: the only list, for left and right the only one that moves sideways, or for up and down the
     * largest that does not ([Scrolling.pick]). */
    internal fun movable(view: ScreenView, direction: Direction): Boolean {
        val lists = view.items.filter { it.scrollable && it.enabled }
        return lists.size <= 1 || if (direction == Direction.UP || direction == Direction.DOWN) lists.any { it.axis != "horizontal" }
            else Scrolling.onlySideways(view)
    }

    /** Preserve the literal vertical fast path. A paraphrase that also matches scrollOnly
     * must pass the settled screen checks and must not inherit the extra list retry. */
    fun directScroll(said: String, view: ScreenView, scroll: Direction?): Direction? {
        if (scroll == null || view.dialog || view.unreadable) return null
        val (words, mine) = Shortcuts.expand(said)
        if ("scroll" !in Route.words(words).split(' ')) return null
        if (!mine && !quick(said) && (Shortcuts.hasCustomPrefix(said) || ShortcutIntent.classify(said) != null)) return null
        return scroll
    }

    /** Only at the first settled decision, after existing direct shortcuts have had their turn. */
    fun settled(said: String, view: ScreenView, apps: List<String>,
                qualified: (String) -> String? = { null }): Decision? = named(said, ShortcutIntent::unnamed) { settle(it, view, apps, qualified) }

    private fun settle(said: String, view: ScreenView, apps: List<String>, qualified: (String) -> String?): Decision? {
        val words = Shortcuts.afterIntro(said)
        if (!clearPage(view)) return HOME.takeIf { ShortcutIntent.classify(words) == Act.Home }
        // Keep named controls on the literal, guarded matcher. Do not pass a paraphrase or a
        // partially matched app name to a tap. Custom actions retain their own settings.
        if (words != said) {
            val literal = decide(words, view, apps)
            if (Shortcuts.expand(words).second) return literal?.takeIf {
                it.act !is Act.Tap && (it.act as? Act.Scroll)?.let { move -> movable(view, move.direction) } != false && AgentGate.early(view, apps, it)
            }
            // No planner stands behind this press, so it needs the same reason as any other of the phone's own ([AgentGate.sure]).
            // A row of a list or a button of any other name is the planner's.
            (literal?.act as? Act.Tap)?.let { press ->
                val command = Route.words(words).removePrefix("please ").removeSuffix(" please")
                val photo = photo.matches(command)
                if ((photo || tab.matches(command) || requestedApp(words) == null) && AgentGate.sure(view, press, known = photo)) return literal
            }
        }
        val act = ShortcutIntent.classify(words) ?: settledLaunch(words, view, apps, qualified)
            ?: if (words != said && "scroll" in Route.words(words).split(' '))
                scrollOnly(words)?.let { Act.Scroll(null, it) } ?: return null
            else return null
        val note = when (act) {
            is Act.OpenApp -> "Opening app"
            Act.Back -> "Going back"
            Act.Home -> "Going home"
            is Act.Scroll -> if (movable(view, act.direction)) "Scrolling" else return null
            else -> return null
        }
        return Decision(act, note).takeIf { AgentGate.early(view, apps, it) }
    }

    /** Bare next/more are ambiguous. Accept a planner's scroll for those, never guess a tap. */
    fun scrollOnly(said: String): Direction? = named(said, read = ::scroll)

    private fun scroll(said: String): Direction? {
        val (words, mine) = Shortcuts.expand(said)
        if (!mine && !Shortcuts.on(Shortcuts.Kind.SCROLL)) return null
        if (words.length !in 1..90 || quotedOrSplit.containsMatchIn(words)) return null
        val command = Route.words(words).removePrefix("please ").removeSuffix(" please")
        if ('?' in words && (!words.endsWith('?') || !polite.containsMatchIn(command))) return null
        // "and then scroll down", "scroll down again", "scroll down one more time" are the same single scroll.
        val plain = command.replaceFirst(polite, "").removePrefix("and ").removePrefix("then ")
            .replace(Regex("(?: (?:again|one more time|once more|once|more|some more|further))+$"), "")
        return when (plain) {
            "scroll down", "next", "more" -> Direction.DOWN
            "scroll up" -> Direction.UP
            else -> null
        }
    }

    /**
     * Pausing a video failed because a player's controls hide before the screen is read again.
     * A global media key can go to a different app. Playback selects the foreground control.
     * Returns true for pause, false for play, null when the words are anything else.
     */
    fun mediaPause(said: String): Boolean? = named(said, read = ::pause)

    private fun pause(said: String): Boolean? {
        val (words, mine) = Shortcuts.expand(said)
        if (!mine && !Shortcuts.on(Shortcuts.Kind.MEDIA)) return null
        if (words.length !in 1..60 || quotedOrSplit.containsMatchIn(words)) return null
        val command = Route.words(words).removePrefix("please ").removeSuffix(" please")
        val plain = command.replaceFirst(polite, "").removePrefix("and ").removePrefix("then ")
        return playback(plain)
    }

    /** Only try broader wording after hand-off. The quick timer still uses mediaPause. */
    fun settledMediaPause(said: String): Boolean? = named(said, ShortcutIntent::unnamed, ::settledPause)

    private fun settledPause(said: String): Boolean? {
        val words = Shortcuts.afterIntro(said)
        mediaPause(words)?.let { return it }
        if (!Shortcuts.on(Shortcuts.Kind.MEDIA)) return null
        val command = ShortcutIntent.command(words) ?: return null
        return playback(command)
    }

    fun incompletePlayback(said: String): Boolean {
        if (!Shortcuts.on(Shortcuts.Kind.MEDIA)) return false
        return (listOf(said) + ShortcutIntent.unnamed(said).map { it.rest }).any {
            ShortcutIntent.command(Shortcuts.afterIntro(it))?.let(unfinished::matches) == true }
    }

    private val unfinished = Regex("""(?:pause|stop|play|resume|unpause|continue) (?:the|my|this)""")

    private fun playback(plain: String): Boolean? {
        if (plain.substringAfterLast(' ') in setOf("the", "my", "this")) return null
        val found = media.matchEntire(plain) ?: return null
        val verb = found.groupValues[1]
        val thing = found.groupValues[2]
        if (thing.isEmpty() && verb in setOf("stop", "play", "continue")) return null
        return verb == "pause" || verb == "stop"
    }
    private val media = Regex("""(pause|stop|play|resume|unpause|continue)(?: (?:the|this|my))?(?: (video|music|song|playback|podcast|audio|it|youtube))?(?: (?:video|again|now))?""")

    /** A name that is plainly not part of the app's goes first: "Open Maps, Velrin" asks for no "maps velrin". */
    fun requestedApp(words: String): String? = OwnName.bare(words).lastOrNull { it.apart }?.let { asked(it.rest) } ?: asked(words)

    private fun asked(words: String): String? {
        if (words.length !in 1..90 || quotedOrSplit.containsMatchIn(words) || '?' in words.dropLast(1)) return null
        val command = Route.words(words).removePrefix("please ").removeSuffix(" please")
        if (compound.containsMatchIn(command) || '?' in words && !polite.containsMatchIn(command)) return null
        val direct = command.replaceFirst(polite, "")
        if (toHome.matches(direct)) return null
        return open.matchEntire(direct)?.groupValues?.get(1)
    }

    /** The app an "open <app>" shortcut would open, or null when the words aren't one or the shortcut is off. */
    fun appShortcut(said: String): String? {
        val (words, mine) = Shortcuts.expand(said)
        if (!mine && !Shortcuts.on(Shortcuts.Kind.OPEN_APP)) return null
        return requestedApp(words)
    }

    private fun launchers(said: String, apps: List<String>, view: ScreenView? = null): List<String> {
        val words = Shortcuts.expand(said).first
        val name = appShortcut(said) ?: return emptyList()
        return matchingApps(name, apps, words, view)
    }

    private fun settledLaunch(said: String, view: ScreenView, apps: List<String>, qualified: (String) -> String?): Act.OpenApp? {
        if (!Shortcuts.on(Shortcuts.Kind.OPEN_APP)) return null
        val command = ShortcutIntent.command(said) ?: return null
        val direct = if (command.startsWith("pull up ")) "open " + command.removePrefix("pull up ") else command
        if ('?' in direct || quotedOrSplit.containsMatchIn(direct)) return null
        val name = requestedApp(direct) ?: return null
        val matches = matchingApps(name, apps, direct, view)
        val found = if (matches.isEmpty()) qualified(name) else matches.singleOrNull()
        return found?.takeIf { it in apps }?.let { Act.OpenApp(it) }
    }

    private fun matchingApps(name: String, apps: List<String>, words: String, view: ScreenView?): List<String> {
        // This app is not the first thing its name may mean: an album on the page can have it too.
        val own = OwnName.LABEL.takeIf { it in apps && (OwnName.means(name) || Route.words(it) == name) }
        if (own != null && view != null && AppNames.onPage(name, view)) return emptyList()
        AppNames.choice(name, apps, listOf(words))?.let { return it.selected?.let(::listOf) ?: it.options }
        // Prefer a literal app name such as My Files over the possessive in “open my calendar”.
        val exact = apps.filter { Route.words(it) == name }
        if (exact.isEmpty()) AppNames.own(name, apps)?.let { return listOf(it) }
        if (exact.isNotEmpty() || !name.startsWith("my ")) return exact
        return apps.filter { Route.words(it) == name.removePrefix("my ") }
    }

    /**
     * Words that are a whole Shortcut on their own (back, home, scroll or swipe, pause or play),
     * so a GPT Live call can act on the transcript before Live hands over. Opening apps is left out: "open Google"
     * can still become "open Google Maps". Bare "next", "more" and "home" are left out as the start of longer requests.
     */
    fun quick(said: String): Boolean = whole(said) || OwnName.bare(said).any { whole(it.rest) }

    private fun whole(said: String): Boolean {
        val (words, mine) = Shortcuts.expand(said)
        if (words.length !in 1..60 || '?' in words || quotedOrSplit.containsMatchIn(words)) return false
        val command = Route.words(words).removePrefix("please ").removeSuffix(" please")
        if (command.isEmpty() || compound.containsMatchIn(command)) return false
        fun on(kind: Shortcuts.Kind) = mine || Shortcuts.on(kind)
        return on(Shortcuts.Kind.BACK_HOME) && command in setOf("go back", "take me back", "go home", "go to home",
                "go to the home screen", "home screen") ||
            on(Shortcuts.Kind.SCROLL) && direction.matches(command) ||
            pause(said) != null
    }

    private fun controls(view: ScreenView) = view.items.filter { it.tappable && !it.editable && it.enabled && !it.secret }

    /** The tab after or before the selected one. [way]: "next" or "previous". */
    internal fun besideTab(view: ScreenView, way: String): ScreenItem? {
        val tabs = controls(view).filter { it.role == "tab" }
        val selected = tabs.singleOrNull { it.selected } ?: return null
        return tabs.getOrNull(tabs.indexOf(selected) + if (way == "next") 1 else -1)
    }

    /** The one control that says it shows the next or previous photo. */
    internal fun photoControl(view: ScreenView, way: String): ScreenItem? = controls(view).singleOrNull {
        Route.words(it.text) in setOf("$way photo", "$way picture", "$way image")
    }

    fun launch(words: String, apps: List<String>): Decision? = named(words) { said ->
        launchers(said, apps).singleOrNull()?.let { Decision(Act.OpenApp(it), "Opening app") } }

    fun decide(said: String, view: ScreenView, apps: List<String>): Decision? = named(said) { decided(it, view, apps) }

    private fun decided(said: String, view: ScreenView, apps: List<String>): Decision? {
        if (view.dialog) return null
        val matches = launchers(said, apps, view)
        val (words, mine) = Shortcuts.expand(said)
        fun on(kind: Shortcuts.Kind) = mine || Shortcuts.on(kind)
        if (matches.isNotEmpty()) {
            val app = matches.singleOrNull() ?: return null
            val step = Decision(Act.OpenApp(app), "Opening app")
            return step.takeIf { AgentGate.check(words) == AgentGate.Check.Allow }
        }
        if (words.length !in 1..90 || '?' in words || quotedOrSplit.containsMatchIn(words)) return null
        val command = Route.words(words).removePrefix("please ").removeSuffix(" please")
        if (command.isEmpty() || compound.containsMatchIn(command)) return null
        fun action(act: Act, note: String): Decision? {
            val step = Decision(act, note)
            return step.takeIf { AgentGate.check(words) == AgentGate.Check.Allow }
        }
        if (on(Shortcuts.Kind.BACK_HOME)) when (command) {
            "back", "go back", "take me back" -> return action(Act.Back, "Going back")
            "home", "go home", "go to home", "go to the home screen", "home screen" ->
                return action(Act.Home, "Going home")
        }
        direction.matchEntire(command)?.takeIf { on(Shortcuts.Kind.SCROLL) }?.let {
            val dir = ShortcutIntent.direction(it.groupValues[1], it.groupValues[2])
            val scroll = view.items.filter { item -> item.scrollable && item.enabled }
            if (!movable(view, dir) || view.partial) return null
            return action(Act.Scroll(if (dir == Direction.LEFT || dir == Direction.RIGHT) null else scroll.singleOrNull()?.ref, dir), "Scrolling")
        }
        if (view.partial) return null
        val controls = controls(view)
        fun tap(item: ScreenItem?): Decision? {
            if (item == null || AgentGate.confirming(item) ||
                item.checked != null && item.role != "button" || item.role in setOf("switch", "checkbox", "radio", "slider")) return null
            return action(Act.Tap(item.ref), "Opening selection")
        }
        tab.matchEntire(command)?.takeIf { on(Shortcuts.Kind.TABS_PHOTOS) }?.let {
            return tap(besideTab(view, it.groupValues[1]))
        }
        photo.matchEntire(command)?.takeIf { on(Shortcuts.Kind.TABS_PHOTOS) }?.let {
            return tap(photoControl(view, it.groupValues[1]))
        }
        if (!on(Shortcuts.Kind.TAP_NAME) || !prefix.containsMatchIn(command)) return null
        val name = command.replaceFirst(prefix, "").removeSuffix(" tab")
        if (name.isEmpty() || name in setOf("next", "previous", "it", "this", "that", "there", "one")) return null
        val match = controls.singleOrNull { Route.words(it.text) == name } ?: return null
        if (command.endsWith(" tab") && match.role != "tab") return null
        return tap(match)
    }
}
