package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ShortcutIntentTest {
    private val list = ScreenItem(1, "list", "Before", scrollable = true, area = listOf(0, 0, 900, 900))
    private val page = ScreenView("fixture", "Feed", listOf(list), frame = FrameStamp(1, intArrayOf(1))).pictured()

    private inner class Run(val screen: ScreenView = page, val moved: Boolean = true,
                            val installed: List<String> = emptyList(), val refused: Done.Refused? = null,
                            val launchers: Map<String, AppNames.Entry> = emptyMap()) : Hands, Brain {
        var opens = 0
        override fun performOpenOnly(act: Act.OpenApp, view: ScreenView): Done {
            opens++
            return perform(act, view)
        }
        val actions = mutableListOf<Act>()
        val plans = mutableListOf<String>()
        val instructions = mutableListOf<String>()
        override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
        override fun apps() = installed + launchers.keys
        override fun qualifiedApp(name: String) = AppNames.qualified(name, launchers)
        override fun observe() = screen
        override fun owner(words: String, current: () -> Boolean) { instructions += words }
        override fun perform(act: Act, view: ScreenView): Done {
            actions += act
            if (actions.size == 1 && refused != null) return refused
            if (act is Act.OpenApp && moved) return Done.Changed(view.copy(appName = act.name))
            return if (moved) Done.Changed(view.copy(items = listOf(list.copy(text = "After")))) else Done.Unchanged(view)
        }
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String): Decision {
            plans += goal
            return Decision(Act.Ask("Which one?"), "Checking")
        }
        fun start(words: String, version: Int = 0, settled: Boolean = true) =
            AgentLoop(this, this, AccessWindow.agent({ 1L }) { true }).start(
                AgentLoop.Request(words, version = version, settled = settled), "test")
    }

    @Test fun settledIntroductionsRespectSettingsOriginalWordsAndNoEarlyFiring() {
        for ((said, expected) in listOf(
            "Great, uhm Open Maps, please." to Act.OpenApp("Maps"),
            "Nice work . Now scroll down." to Act.Scroll(null, Direction.DOWN),
            "Alright, scroll down again." to Act.Scroll(null, Direction.DOWN),
            "Great job! Could you swipe up?" to Act.Scroll(null, Direction.DOWN),
            "Alright. Go back." to Act.Back,
            "Thank you, go to the home screen." to Act.Home)) {
            assertFalse(said, Reflexes.quick(said))
            val run = Run(installed = listOf("Maps"))
            assertEquals(said, AgentState.FINISH, run.start(said).state)
            assertEquals(said, listOf(expected), run.actions)
            assertEquals(said, listOf(said), run.instructions)
            assertTrue(run.plans.isEmpty())
            val early = Run(installed = listOf("Maps"))
            early.start(said, settled = false)
            assertTrue(said, early.actions.isEmpty())
        }
        assertEquals(true, Reflexes.settledMediaPause("Nice work. Now pause the video."))
        assertEquals(false, Reflexes.settledMediaPause("Great, could you play the music?"))
        assertNull(Reflexes.mediaPause("Great, pause the video."))
        for (said in listOf("Great, open Maps and go home", "Nice work. Don't scroll down.",
            "Great, say ‘go back’", "Nice work? Go back.", "Great, scroll down twice", "Nice work. Stop",
            "Great, if it opens, go back", "Great, pause the video and go home", "Great. Open Maps?")) {
            assertNull(said, Reflexes.settled(said, page, listOf("Maps")))
            assertNull(said, Reflexes.settledMediaPause(said))
        }
    }

    @Test fun standaloneLaunchTimeoutNeverReopensOrReplans() {
        val run = Run(installed = listOf("Player"), refused = Done.Refused(LaunchCheck.UNCONFIRMED))
        val result = run.start("Open Player.")
        assertEquals(AgentState.FAILED, result.state)
        assertEquals(1, run.opens)
        assertEquals(listOf(Act.OpenApp("Player")), run.actions)
        assertTrue(run.plans.isEmpty())
    }

    @Test fun introducedTapUsesOriginalWordsAndCannotRepeat() {
        val menu = page.copy(items = listOf(ScreenItem(1, "button", "Menu", tappable = true)))
        val said = "Great, tap Menu."
        val run = Run(menu, moved = false)
        assertEquals(AgentState.UNVERIFIED, run.start(said).state)
        assertEquals(listOf(Act.Tap(1)), run.actions)
        assertEquals(listOf(said), run.instructions)
        assertTrue(run.plans.isEmpty())
        val early = Run(menu)
        early.start(said, settled = false)
        assertTrue(early.actions.isEmpty())
    }

    @Test fun showingSendDoesNotPressItWithoutAWarning() {
        val screen = page.copy(items = listOf(
            ScreenItem(1, "button", "Send", tappable = true, id = "send_button", area = listOf(850, 700, 980, 800)),
            ScreenItem(2, "heading", "Review transfer", area = listOf(20, 80, 800, 170)),
            ScreenItem(3, "text", "Mira · $25", area = listOf(20, 220, 800, 310))
        ))
        val run = Run(screen)
        assertFalse(AgentGate.sure(run.screen, Act.Tap(1)))
        assertTrue(AgentGate.finalInPlan(screen, Act.Tap(1)))
        run.start("Okay, show Send.")
        assertTrue("No planner, no warning. Actions ${run.actions}", run.actions.isEmpty())
    }

    /** What only opens or shows something is still pressed at once behind an introduction. A row and any other button are the planner's. */
    @Test fun anIntroducedTapStillOpensATabTheMenuAndTheNextPhoto() {
        val tabs = page.copy(items = listOf("Home", "Library", "Radio").mapIndexed { i, name ->
            ScreenItem(i + 1, "tab", name, tappable = true, selected = i == 0, area = listOf(i * 300, 900, i * 300 + 300, 1000)) })
        val photo = page.copy(items = listOf(ScreenItem(1, "button", "Next photo", tappable = true, area = listOf(850, 400, 980, 500))))
        val menu = page.copy(items = listOf(ScreenItem(1, "button", "Menu", tappable = true, area = listOf(0, 0, 100, 100))))
        for ((said, screen, ref) in listOf(Triple("Okay, next tab.", tabs, 2), Triple("Great, tap the Radio tab.", tabs, 3),
            Triple("Okay, show the next photo.", photo, 1), Triple("Great, tap Menu.", menu, 1))) {
            val run = Run(screen)
            run.start(said)
            assertEquals(said, Act.Tap(ref), run.actions.firstOrNull())
        }
        val rows = page.copy(items = listOf(ScreenItem(1, "row", "Red kettle", tappable = true, area = listOf(0, 50, 1000, 140)),
            ScreenItem(2, "row", "Blue kettle", tappable = true, area = listOf(0, 160, 1000, 250))))
        val asked = Run(rows)
        asked.start("Okay, open the second result.")
        assertTrue(asked.actions.isEmpty())
        assertEquals(listOf("Okay, open the second result."), asked.plans)
    }

    /** "Numbered result" was a switch until 4.16.5. A phone that had it off keeps its other choices. */
    @Test fun aSavedChoiceForAShortcutThatIsGoneChangesNoOther() {
        fun saved(names: Set<String>) = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader,
            arrayOf(android.content.SharedPreferences::class.java)) { _, method, _ ->
            when (method.name) { "getStringSet" -> names; "getString" -> "[]"; else -> null } } as android.content.SharedPreferences
        val prior = Shortcuts.off.map { it.name }.toSet()
        try {
            Shortcuts.load(saved(setOf("NUMBERED", "SCROLL")))
            assertEquals(setOf(Shortcuts.Kind.SCROLL), Shortcuts.off)
            Shortcuts.set(Shortcuts.Kind.SCROLL, true)
            assertTrue(Shortcuts.Kind.entries.all(Shortcuts::on))
        } finally { Shortcuts.load(saved(prior)) }
    }

    @Test fun openingFirstResultNeverSilentlyDeletes() {
        val screen = page.copy(items = listOf(
            ScreenItem(1, "row", "Delete all", tappable = true, area = listOf(0, 50, 1000, 140)),
            ScreenItem(2, "row", "Red kite", tappable = true, area = listOf(0, 160, 1000, 250))
        ))
        val run = Run(screen)
        assertFalse(AgentGate.sure(screen, Act.Tap(1)))
        assertTrue(AgentGate.finalInPlan(screen, Act.Tap(1)))
        run.start("Okay, open the first result.")
        assertTrue("Actions ${run.actions}, plans ${run.plans}", run.actions.isEmpty())
    }

    @Test fun neitherAnIntroductionNorTheAssistantNameCanBypassTheFinalGuard() {
        val taps = mutableListOf<String>()
        for ((command, label) in listOf("tap Send" to "Send", "press Call" to "Call")) {
            val screen = page.copy(items = listOf(ScreenItem(1, "button", label, tappable = true,
                area = listOf(40, 200, 160, 300))))
            assertFalse(AgentGate.sure(screen, Act.Tap(1)))
            assertTrue(AgentGate.finalInPlan(screen, Act.Tap(1)))
            fun check(said: String) {
                val run = Run(screen)
                run.start(said)
                if (run.actions.any { it is Act.Tap }) taps += said
            }
            for (prefix in listOf("", "Okay, ", "SpokenHand, ", "SpokenHand, okay, ", "Okay, SpokenHand, ")) {
                check(prefix + command)
            }
            assertNull(Shortcuts.add(command, Shortcuts.Action.BACK))
            try {
                for (said in listOf(command, "Okay, $command", "SpokenHand, okay, $command")) {
                    val run = Run(screen)
                    run.start(said)
                    assertFalse("Custom Back became a tap for $said", run.actions.any { it is Act.Tap })
                }
            } finally {
                Shortcuts.remove(Shortcuts.custom.single { it.phrase == command })
            }
        }
        assertTrue("Unannounced taps $taps", taps.isEmpty())
    }

    @Test fun introductionDoesNotOverrideExactCustomPhraseOrDisabledKind() {
        val prior = Shortcuts.off
        val original = Shortcuts.custom
        try {
            Shortcuts.set(Shortcuts.Kind.SCROLL, false)
            assertNull(Reflexes.settled("Nice work. Scroll down.", page, emptyList()))
            assertNull(Shortcuts.add("bring it back", Shortcuts.Action.BACK))
            assertEquals(Act.Back, Reflexes.settled("Great, bring it back.", page, emptyList())?.act)
            assertNull(Shortcuts.add("Great, go home", Shortcuts.Action.SCROLL_UP))
            assertEquals(Direction.UP, Reflexes.scrollOnly("Great, go home"))
        } finally {
            (Shortcuts.custom - original.toSet()).forEach(Shortcuts::remove)
            Shortcuts.set(Shortcuts.Kind.SCROLL, Shortcuts.Kind.SCROLL !in prior)
        }
    }

    @Test fun wholeAppRequestsLaunchOnceAndCheckTheForegroundLocally() {
        val apps = listOf("Google", "Google Now", "Google Maps", "Maps", "My Files", "Files", "Spotify")
        for ((words, name) in listOf(
            "Hi Airhand, can you please open Google Maps for me?" to "Google Maps",
            "Will you open Google Now, please?" to "Google Now",
            "Would you mind launching Spotify?" to "Spotify", "Open my Files for me" to "My Files",
            "Will you switch to the Maps app?" to "Maps", "Please pull up Maps." to "Maps",
            "I'd like you to start Spotify." to "Spotify", "Would you mind opening Maps?" to "Maps"
        )) {
            assertFalse(words, Reflexes.quick(words))
            val run = Run(installed = apps)
            assertEquals(words, AgentState.FINISH, run.start(words).state)
            assertEquals(words, listOf(Act.OpenApp(name)), run.actions)
            assertEquals(words, 1, run.opens)
            assertEquals(words, listOf(words), run.instructions)
            assertTrue(words, run.plans.isEmpty())
        }
        val stuck = Run(moved = false, installed = apps)
        assertEquals(AgentState.FAILED, stuck.start("Will you open Maps?").state)
        assertTrue(stuck.plans.isEmpty())
    }

    @Test fun ambiguousOrPartialAppNamesAndOtherShortcutKindsStayWithThePlanner() {
        val apps = listOf("Google Maps", "Maps", "Clock (Samsung)", "Clock (Google)")
        for (words in listOf("Will you open Clock?", "Will you open Google?", "Could you not open Maps?",
            "Tell me how to open Maps", "Will you open Maps and search?", "Would you mind opening 'Maps'?",
            "Go ahead and tap Maps", "Could you open the next photo?", "Will you tap the first result?",
            "Will you open Maps? No, Clock.", "If it works, open Maps", "Will you open Maps or Clock?")) {
            val run = Run(installed = apps)
            run.start(words)
            assertEquals(words, listOf(words), run.plans)
            assertTrue(words, run.actions.isEmpty())
        }
        val phrase = "Would you mind opening Maps?"
        for (run in listOf(Run(installed = apps), Run(page.copy(dialog = true), installed = apps))) {
            run.start(phrase, settled = run.screen.dialog)
            assertEquals(listOf(phrase), run.plans)
            assertTrue(run.actions.isEmpty())
        }
    }

    @Test fun playbackRequestsAreWholeAndTargetOnlyTheCurrentMedia() {
        for ((words, pause) in listOf("Would you mind pausing the video?" to true,
            "Hey Airhand, please stop the music for me." to true, "Will you pause?" to true,
            "Would you mind resuming?" to false, "Could you resume playback for me?" to false,
            "I need you to unpause the podcast." to false, "Please play it for me" to false,
            "Will you play the video again?" to false)) {
            assertFalse(words, Reflexes.quick(words))
            assertEquals(words, pause, Reflexes.settledMediaPause(words))
        }
        for (words in listOf("Stop", "Play", "Will you stop?", "Will you pause the?", "Would you mind playing a song?",
            "Play my playlist", "Will you play Yesterday?", "Could you pause and open Maps?",
            "Will you pause it if I leave?", "Will you not pause?", "Would you mind saying 'pause'?",
            "Would you mind tapping play?", "Could you skip to the next song?", "Play it on Spotify")) {
            assertNull(words, Reflexes.settledMediaPause(words))
        }
    }

    @Test fun appAndPlaybackRespectSwitchesAndCustomPhrases() {
        val prior = Shortcuts.off
        val original = Shortcuts.custom
        val open = "Will you open Maps?"
        val pause = "Will you pause?"
        try {
            for (kind in listOf(Shortcuts.Kind.OPEN_APP, Shortcuts.Kind.MEDIA)) Shortcuts.set(kind, false)
            assertNull(Reflexes.settled(open, page, listOf("Maps")))
            assertNull(Reflexes.settledMediaPause(pause))
            assertNull(Shortcuts.add(open, Shortcuts.Action.PLAY))
            assertNull(Shortcuts.add(pause, Shortcuts.Action.BACK))
            for (kind in listOf(Shortcuts.Kind.OPEN_APP, Shortcuts.Kind.MEDIA)) Shortcuts.set(kind, true)
            assertNull(Reflexes.settled(open, page, listOf("Maps")))
            assertEquals(false, Reflexes.settledMediaPause(open))
            assertNull(Reflexes.settledMediaPause(pause))
            assertNull(Reflexes.settledMediaPause("Will you pause the video for me?"))
        } finally {
            (Shortcuts.custom - original.toSet()).forEach(Shortcuts::remove)
            for (kind in listOf(Shortcuts.Kind.OPEN_APP, Shortcuts.Kind.MEDIA)) Shortcuts.set(kind, kind !in prior)
        }
    }

    @Test fun directionsUseTheSameFingerConventionAfterSettlement() {
        val opposite = mapOf(Direction.UP to Direction.DOWN, Direction.DOWN to Direction.UP,
            Direction.LEFT to Direction.RIGHT, Direction.RIGHT to Direction.LEFT)
        for ((dir, reverse) in opposite) {
            for ((words, expected) in listOf(
                "could you scroll ${dir.name.lowercase()}?" to dir,
                "Can you please swipe $dir for me?" to reverse,
                "Would you mind scrolling $dir, please?" to dir,
                "Airhand, will you swipe $dir once?" to reverse,
                "Please scroll the page $dir." to dir,
                "I'd like you to scroll $dir" to dir
            )) {
                val act = Act.Scroll(null, expected)
                assertEquals(words, act, ShortcutIntent.classify(words))
                assertFalse(words, Reflexes.quick(words))
                val run = Run()
                assertEquals(words, AgentState.FINISH, run.start(words).state)
                assertEquals(words, listOf(act), run.actions)
                assertEquals(words, listOf(words), run.instructions)
                assertTrue(words, run.plans.isEmpty())
            }
        }
    }

    @Test fun navigationNeedsNoPlannerEvenForTheResult() {
        for ((words, expected) in listOf(
            "Could you please go back?" to Act.Back, "Would you mind taking me back?" to Act.Back,
            "Will you go back one screen?" to Act.Back, "Can you go home?" to Act.Home,
            "Return to the home screen." to Act.Home, "Take me to my home screen" to Act.Home
        )) {
            val run = Run()
            assertFalse(words, Reflexes.quick(words))
            run.start(words)
            assertEquals(words, listOf(expected), run.actions)
            assertTrue(words, run.plans.isEmpty())
            val stationary = Run(moved = false)
            assertEquals(words, AgentState.UNVERIFIED, stationary.start(words).state)
            assertTrue(words, stationary.plans.isEmpty())
        }
    }

    @Test fun plannerGetsUncertainOrOutOfScopeRequestsIntact() {
        val misses = listOf(
            "up", "Can you scroll?", "Scroll up?", "could you go?", "Could you take me home?",
            "could you go back to the store?", "go back to the previous photo", "Could you scroll to the top?",
            "Could you scroll up a little?", "Could you scroll up twice?", "Could you scroll up until June?",
            "could you scroll up the chat?", "could you swipe left on this?", "swipe the message right",
            "Don't scroll up", "could you not scroll up?", "never swipe right", "don't go back",
            "‘scroll up’", "'could you scroll up?'", "could you 'scroll down'?", "“could you swipe left?”",
            "Say scroll up", "What does scroll up mean?", "Could you explain how to scroll up?",
            "Are you able to swipe down?", "Can you scroll up or down?", "Could you scroll up, then go back?",
            "Could you scroll up? And send it.", "If you can, go back", "go home when done", "swipe right unless busy",
            "No, could you go home?", "Actually, would you scroll left?", "Could you scroll up instead?",
            "Could you scroll up — no, down", "Could you swipe up? Cancel", "stop", "cancel",
            "Would you mind sending it?", "Will you tap Delete?", "Could you lock the screen?",
            "Could you buy it?", "Could you call someone?", "Could you press Back?", "Will you open Maps?",
            "Will you resume the video?", "Could you tap the first result?", "Could you show the next photo?"
        )
        for (words in misses) {
            assertNull(words, ShortcutIntent.classify(words))
            val run = Run()
            run.start(words)
            assertEquals(words, listOf(words), run.plans)
            assertTrue(words, run.actions.isEmpty())
        }
    }

    @Test fun uncertainPagesCorrectionsAndProvisionalSpeechDoNotGainShortcuts() {
        val words = "Would you mind swiping left?"
        val screens = listOf(page.copy(frame = null), page.copy(partial = true), page.copy(dialog = true),
            page.copy(secret = true), page.copy(foreign = true), page.copy(keyboard = true), page.copy(unreadable = true),
            page.copy(edits = setOf("fixture")), page.copy(items = listOf(list, list.copy(ref = 2))))
        for (screen in screens) assertNull(Reflexes.settled(words, screen, emptyList()))
        for ((version, settled) in listOf(1 to true, 0 to false)) {
            val run = Run()
            run.start(words, version, settled)
            assertEquals(listOf(words), run.plans)
            assertTrue(run.actions.isEmpty())
        }
        val run = Run(moved = false)
        assertEquals(AgentState.UNVERIFIED, run.start(words).state)
        assertEquals(listOf(Act.Scroll(null, Direction.RIGHT)), run.actions)
        assertTrue(run.plans.isEmpty())
    }

    @Test fun quotesDoNotBecomeCommandsWhenPunctuationIsRemoved() {
        for ((left, right) in listOf("'" to "'", "‘" to "’", "`" to "`", "«" to "»", "“" to "”")) {
            for (words in listOf("scroll up", "swipe left", "go back", "pause the video", "open Maps")) {
                val quoted = "$left$words$right"
                assertFalse(quoted, Reflexes.quick(quoted))
                assertNull(quoted, Reflexes.scrollOnly(quoted))
                assertNull(quoted, Reflexes.mediaPause(quoted))
                assertNull(quoted, Reflexes.decide(quoted, page, listOf("Maps")))
                assertNull(quoted, ShortcutIntent.classify(quoted))
            }
        }
        val app = "Reader's Guide"
        assertEquals(Act.OpenApp(app), Reflexes.launch("Open $app", listOf(app))?.act)
    }

    @Test fun controlsAndCustomShortcutsWinWithoutReinterpretingPhrases() {
        val words = "Would you mind swiping left?"
        val prior = Shortcuts.off
        val original = Shortcuts.custom
        try {
            Shortcuts.set(Shortcuts.Kind.SCROLL, false)
            assertNull(ShortcutIntent.classify(words))
            assertEquals(Act.Back, ShortcutIntent.classify("Can you go back?"))
            Shortcuts.set(Shortcuts.Kind.BACK_HOME, false)
            assertNull(ShortcutIntent.classify("Can you go back?"))
            assertNull(Shortcuts.add(words, Shortcuts.Action.SCROLL_UP))
            val run = Run()
            run.start(words)
            assertEquals(listOf(Act.Scroll(null, Direction.UP)), run.actions)
            Shortcuts.set(Shortcuts.Kind.SCROLL, true)
            assertNull(ShortcutIntent.classify(words))
            assertNull(Shortcuts.add("could you", Shortcuts.Action.HOME))
            assertNull(ShortcutIntent.classify("Could you swipe left?"))
            val home = Run()
            home.start("could you")
            assertEquals(listOf(Act.Home), home.actions)
            assertNull(Shortcuts.add("please", Shortcuts.Action.BACK))
            assertNull(ShortcutIntent.classify("Please return to the home screen"))
            assertNotNull(Shortcuts.add("stop", Shortcuts.Action.BACK))
            assertNotNull(Shortcuts.add("cancel", Shortcuts.Action.BACK))
        } finally {
            (Shortcuts.custom - original.toSet()).forEach(Shortcuts::remove)
            for (kind in listOf(Shortcuts.Kind.SCROLL, Shortcuts.Kind.BACK_HOME)) Shortcuts.set(kind, kind !in prior)
        }
    }

    @Test fun spokenModifiersComposeWithOneMotionOrExplicitDeviceNavigation() {
        val forms = mapOf(
            "scroll upwards" to Act.Scroll(null, Direction.UP),
            "scroll this page downward" to Act.Scroll(null, Direction.DOWN),
            "swipe towards the left" to Act.Scroll(null, Direction.RIGHT),
            "swipe rightwards once" to Act.Scroll(null, Direction.LEFT),
            "do a single upward swipe" to Act.Scroll(null, Direction.DOWN),
            "give me one scroll to the right" to Act.Scroll(null, Direction.RIGHT),
            "go back a step" to Act.Back, "take me one screen back" to Act.Back,
            "return to the previous screen" to Act.Back, "press the Android back button" to Act.Back,
            "bring up my home screen" to Act.Home, "show me the phone's home screen" to Act.Home,
            "navigate to the home screen" to Act.Home, "use the system home button" to Act.Home
        )
        for ((core, expected) in forms) {
            for (words in listOf(core, "Okay, um, just $core, please.", "Hey Airhand, could you just $core for me?",
                "Can you, uh, kindly $core, thanks?", "I need you to $core now.")) {
                assertFalse(words, Reflexes.quick(words))
                assertEquals(words, expected, Reflexes.settled(words, page, emptyList())?.act)
                val run = Run()
                run.start(words)
                assertEquals(words, listOf(expected), run.actions)
                assertEquals(words, listOf(words), run.instructions)
                assertTrue(words, run.plans.isEmpty())
            }
        }
        assertEquals(Act.Home, ShortcutIntent.classify("Could you take me back to the home screen?"))
        assertEquals(Act.Back, ShortcutIntent.classify("Okay, do you mind just going back one level?"))
    }

    @Test fun modifiersCannotHideAContinuationOrAnUncertainTarget() {
        for (core in listOf("scroll upwards by 50 pixels", "scroll down half a page", "scroll up a little",
            "scroll upwards in the left pane", "scroll this list up", "swipe left on it", "swipe right two times",
            "swipe left once and then right", "do one swipe up once", "tap the home button", "press back",
            "select the previous screen", "go back to my account", "go back two steps", "go back to the last app",
            "return to the previous tab", "take me home", "close the screen", "not swipe right",
            "show me how to swipe down", "swipe down if possible", "actually go back", "go back instead")) {
            for (words in listOf(core, "Hey, could you please just $core for me?")) {
                val run = Run()
                run.start(words)
                assertEquals(words, listOf(words), run.plans)
                assertTrue(words, run.actions.isEmpty())
            }
        }
    }

    @Test fun fullPublisherAndLauncherLabelAreRequiredForAnAlias() {
        val apps = mapOf("Maps" to AppNames.Entry("Maps", "com.google.android.apps.maps", "main"),
            "Google" to AppNames.Entry("Google", "com.google.android.search", "search"),
            "Notes" to AppNames.Entry("Notes", "com.samsung.notes", "notes"))
        for ((phrase, name) in listOf("Hi, can you please open Google Maps ?" to "Maps",
            "Will you launch Samsung Notes?" to "Notes", "Open Maps" to "Maps")) {
            val run = Run(launchers = apps)
            assertEquals(AgentState.FINISH, run.start(phrase).state)
            assertEquals(listOf(Act.OpenApp(name)), run.actions)
            assertTrue(run.plans.isEmpty())
        }
        for (name in listOf("Google Map", "Apple Maps", "Google Maps settings", "Google Maps and search")) {
            val run = Run(launchers = apps)
            run.start("Open $name")
            assertTrue(run.actions.isEmpty())
            assertEquals(listOf("Open $name"), run.plans)
        }
        assertNull(AppNames.qualified("Google Maps", apps + ("Other Maps" to apps.getValue("Maps"))))
        val exact = Run(launchers = apps + ("Google Maps" to AppNames.Entry("Google Maps", "com.example.other", "maps")))
        exact.start("Open Google Maps")
        assertEquals(listOf(Act.OpenApp("Google Maps")), exact.actions)
    }

    @Test fun literalScrollRetriesOnlyAfterProvenNonDispatch() {
        for (refusal in listOf(null, Done.Refused("Unknown outcome"))) {
            val once = Run(moved = false, refused = refusal)
            once.start("Scroll down, please")
            assertEquals(listOf(Act.Scroll(null, Direction.DOWN)), once.actions)
            assertTrue(once.plans.isEmpty())
        }
        val run = Run(refused = Done.Refused("No drag started", untouched = true))
        assertEquals(AgentState.FINISH, run.start("scroll up").state)
        assertEquals(listOf(Act.Scroll(null, Direction.UP), Act.Scroll(list.ref, Direction.UP)), run.actions)
        assertTrue(run.plans.isEmpty())
        for (screen in listOf(page.copy(dialog = true), page.copy(unreadable = true))) {
            assertNull(Reflexes.directScroll("scroll up", screen, Direction.UP))
        }
    }

    @Test fun paraphrasesRespectAmbiguityAndDoNotRepeatATouch() {
        for (words in listOf("would you scroll up?", "could you scroll up?", "just scroll upwards")) {
            for (screen in listOf(page.copy(partial = true), page.copy(dialog = true),
                page.copy(items = listOf(list, list.copy(ref = 2)).map { it.copy(axis = "horizontal") }), page.copy(foreign = true),
                page.copy(secret = true), page.copy(keyboard = true))) {
                val run = Run(screen)
                run.start(words)
                assertEquals(words, listOf(words), run.plans)
                assertTrue(words, run.actions.isEmpty())
            }
            val run = Run(moved = false)
            assertEquals(words, AgentState.UNVERIFIED, run.start(words).state)
            assertEquals(words, listOf(Act.Scroll(null, Direction.UP)), run.actions)
            assertTrue(words, run.plans.isEmpty())
        }
        for (words in listOf("could you scroll up?", "please just swipe leftwards")) {
            val run = Run()
            run.start(words, settled = false)
            assertEquals(words, listOf(words), run.plans)
            assertTrue(words, run.actions.isEmpty())
        }
    }

    @Test fun customOverridesBothLegacyVerticalAndNewParaphraseWithEitherSwitchState() {
        val original = Shortcuts.custom
        val prior = Shortcuts.off
        try {
            assertNull(Shortcuts.add("could you scroll up", Shortcuts.Action.HOME))
            assertNull(Shortcuts.add("go to the home screen", Shortcuts.Action.BACK))
            assertNull(Shortcuts.add("just go back a step", Shortcuts.Action.SCROLL_DOWN))
            for (enabled in listOf(true, false)) {
                Shortcuts.set(Shortcuts.Kind.BACK_HOME, enabled)
                Shortcuts.set(Shortcuts.Kind.SCROLL, enabled)
                for ((words, expected) in listOf("Could you scroll up?" to Act.Home,
                    "Just go back a step." to Act.Scroll(null, Direction.DOWN))) {
                    val run = Run()
                    run.start(words)
                    assertEquals(words, listOf(expected), run.actions)
                    assertEquals(words, listOf(words), run.instructions)
                }
            }
        } finally {
            (Shortcuts.custom - original.toSet()).forEach(Shortcuts::remove)
            for (kind in listOf(Shortcuts.Kind.SCROLL, Shortcuts.Kind.BACK_HOME)) Shortcuts.set(kind, kind !in prior)
        }
    }
}
