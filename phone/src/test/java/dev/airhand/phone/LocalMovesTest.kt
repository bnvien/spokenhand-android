package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** What the phone does by itself with a move that the decision model recognized, and above all what it leaves to the planner. */
class LocalMovesTest {
    private fun item(ref: Int, role: String, text: String, id: String = "", top: Int = ref * 80, selected: Boolean = false, hint: String = "",
                     checked: Boolean? = null) = ScreenItem(ref, role, text, hint = hint, tappable = true, area = listOf(0, top, 900, top + 60),
        id = id, selected = selected, checked = checked)
    private val list = ScreenItem(1, "list", "", scrollable = true, area = listOf(0, 0, 1000, 1000))
    private fun page(vararg items: ScreenItem, app: String = "fixture.reader", name: String = "Reader") =
        ScreenView(app, name, items.toList(), window = "w1", frame = FrameStamp(1, intArrayOf(1))).pictured()
    private val plain = page(list)
    private val apps = listOf("Maps", "Clock (Samsung)", "Clock (Google)", "Spotify", "Bản đồ", "My Files")

    private fun choose(kind: String, app: String? = null, said: String = "do it", view: ScreenView = plain,
                       moves: LastMove = LastMove(), brightness: Boolean = true) = LocalMoves.choose(kind, app, said, view, apps, moves, brightness)
    private fun act(kind: String, app: String? = null, said: String = "do it", view: ScreenView = plain) = choose(kind, app, said, view).step?.act

    @Test fun eachKindIsOneOfTheAppsOwnSteps() {
        val expected = mapOf("back" to Act.Back, "home" to Act.Home, "scroll_down" to Act.Scroll(null, Direction.DOWN),
            "scroll_up" to Act.Scroll(null, Direction.UP), "to_top" to Act.Scroll(null, Direction.UP, far = true),
            "to_bottom" to Act.Scroll(null, Direction.DOWN, far = true), "scroll_left" to Act.Scroll(null, Direction.LEFT),
            "scroll_right" to Act.Scroll(null, Direction.RIGHT), "lock" to Act.Lock,
            "recents" to Act.Own(OwnMove.RECENTS), "notifications" to Act.Own(OwnMove.NOTIFICATIONS), "screenshot" to Act.Own(OwnMove.SCREENSHOT),
            "zoom_in" to Act.Zoom(ZoomDirection.IN), "zoom_out" to Act.Zoom(ZoomDirection.OUT),
            "flash_on" to Act.Control(SystemControl.FLASHLIGHT, "on"), "flash_off" to Act.Control(SystemControl.FLASHLIGHT, "off"),
            "volume_up" to Act.Control(SystemControl.MEDIA_VOLUME, "up"), "volume_down" to Act.Control(SystemControl.MEDIA_VOLUME, "down"),
            "volume_max" to Act.Control(SystemControl.MEDIA_VOLUME, "max"), "mute" to Act.Control(SystemControl.MEDIA_VOLUME, "mute"),
            "bright_up" to Act.Own(OwnMove.BRIGHTNESS, "up"), "bright_down" to Act.Own(OwnMove.BRIGHTNESS, "down"),
            "next_track" to Act.Control(SystemControl.MEDIA, "next"), "previous_track" to Act.Control(SystemControl.MEDIA, "previous"),
            "pause" to Act.Control(SystemControl.MEDIA, "pause"))
        for ((kind, step) in expected) assertEquals(kind, step, act(kind, said = "scroll or zoom"))
        for (page in SettingsPage.entries) assertEquals(Act.OpenSettings(page), act("settings:" + page.wire))
        for (step in expected.values) assertNotEquals("Nothing here is final", Effect.COMMIT, choose(expected.entries.first { it.value == step }.key, said = "scroll or zoom").step!!.effect)
    }

    @Test fun movingOrResizingAThingIsThePlanners() {
        for (kind in listOf("scroll_left", "scroll_right", "zoom_in", "zoom_out")) for (said in listOf("move the widget to the right",
            "drag this icon to the left", "make the widget bigger", "make the picture smaller")) assertEquals("$kind: $said", "motion", choose(kind, said = said).why)
        assertEquals(Act.Scroll(null, Direction.RIGHT), act("scroll_right", said = "could you swipe to the left please"))
        assertEquals(Act.Scroll(null, Direction.LEFT), act("scroll_left", said = "Keep scrolling left"))
        assertEquals(Act.Zoom(ZoomDirection.IN), act("zoom_in", said = "Zoom in a little, I can't read it"))
        // Up and down stay free: the model does not take a thing to move for them.
        assertEquals(Act.Scroll(null, Direction.DOWN), act("scroll_down", said = "show me what's further down"))
    }

    @Test fun vietnameseGoesToThePlannerButAnAppMayHaveAnyName() {
        assertEquals("letters", choose("home", said = "về màn hình chính").why)
        assertEquals("letters", choose("open_app", "Maps", said = "mở Maps").why)
        assertEquals(Act.OpenApp("Bản đồ"), act("open_app", "Bản đồ", "open Bản đồ"))
    }

    @Test fun onlyAnAppOfThePhoneAndNeverTheWrongOneOfTwo() {
        assertEquals(Act.OpenApp("Maps"), act("open_app", "Maps", "I need maps"))
        assertEquals("Removed since the list was made", "name", choose("open_app", "Lab Trips", "bring up Lab Trips").why)
        assertEquals("None named", "name", choose("open_app", null, "bring it up").why)
        // Two apps with one name: only the words can say which.
        for (one in listOf("Clock (Samsung)", "Clock (Google)")) assertEquals("name", choose("open_app", one, "let me see the clock").why)
        assertEquals("name", choose("open_app", "Clock (Google)", "the Samsung clock").why)
        assertEquals(Act.OpenApp("Clock (Samsung)"), act("open_app", "Clock (Samsung)", "open the Samsung clock"))
        assertEquals("nothing", choose("something new").why)
    }

    private val frame = list.copy(ref = 90)
    private fun tab(ref: Int, text: String, selected: Boolean = false, id: String = "", hint: String = "") =
        item(ref, "tab", text, id, top = 1500, selected = selected, hint = hint).copy(area = listOf(ref * 100, 900, ref * 100 + 100, 960))
    // What a move presses, such as Next photo or a tab beside this one, stands behind the same check.
    private fun pressed(view: ScreenView) = Act.Tap(1).takeIf { Reflexes.clearPage(view) && AgentGate.sure(view, it) }

    @Test fun whatIsSelectedIsNoTabByItself() {
        assertNull("Alone", pressed(page(tab(1, "Follow", selected = true))))
        assertNull("Two switches that are on", pressed(page(tab(1, "Follow", selected = true), tab(2, "Alerts", selected = true))))
        assertNull("One above the other", pressed(page(item(1, "tab", "Follow", selected = true), item(2, "tab", "Alerts"))))
    }

    @Test fun anEntryOfAListIsThePlanners() {
        for (name in listOf("Install", "Follow", "Sign in", "Leave", "Unlock", "Allow", "Exit group", "Front door"))
            assertNull(name, pressed(page(item(1, "row", name), item(2, "row", "Beta"), item(3, "row", "Gamma"), frame)))
    }

    @Test fun nothingRiskyIsEverPressed() {
        val risky = listOf("Send", "Call", "Buy now", "Pay", "Delete", "Submit", "Allow", "Install", "Follow", "Leave", "Unlock", "Uninstall", "Post", "Share", "Subscribe",
            "Place order", "Checkout", "Confirm", "OK", "Accept", "Answer", "Remove", "Sign out", "Log in", "Sign in", "Book now", "Donate",
            "Transfer", "Block", "Reset", "Save", "Done", "Unsubscribe", "Leave group", "Turn off", "Restart", "Gọi", "Mua", "Pagar", "Comprar", "Llamar")
        for (name in risky) for (role in listOf("button", "row", "tab", "icon", "image", "text"))
            assertNull("$role $name", pressed(page(item(1, role, name, selected = role == "tab"), item(2, "row", "Chapter one"), item(3, "row", "Preface"), frame)))
        // Any other button too: its name does not say what it does, in whatever language.
        for (name in listOf("Request", "Go", "Start", "Like", "Follow", "Join", "Enviar", "Weiter", "Continue", "Next", "Add to cart", "Record", "More"))
            for (role in listOf("button", "row", "icon", "image")) assertNull("$role $name", pressed(page(item(1, role, name), frame)))
        assertEquals("The few known ones move around", Act.Tap(1), pressed(page(item(1, "button", "Menu"))))
    }

    @Test fun anIconSaysWhatItDoesByItsResourceName() {
        for (id in listOf("action_send", "sendButton", "btn_delete", "permission_allow_button", "ic_call", "install_button", "buy_now"))
            for (role in listOf("row", "button"))
                assertNull("$role $id", pressed(page(item(1, role, "Menu", id))))
        assertNotNull(pressed(page(tab(1, "Shelf"), tab(2, "Home"))))
        for (id in listOf("action_send", "btn_delete", "ic_call", "buy_now")) assertNull(id, pressed(page(tab(1, "Shelf", id = id), tab(2, "Home"))))
        assertNull(pressed(page(tab(1, "Shelf", hint = "Send the message"), tab(2, "Home"))))
    }

    @Test fun aRiskyPageIsThePlanners() {
        val tab = tab(1, "Library")
        val other = tab(3, "Home")
        fun gone(why: String, view: ScreenView) = assertNull(why, pressed(view.copy(items = view.items + other)))
        assertNotNull(pressed(page(tab, other)))
        gone("a price", page(tab, item(2, "text", "Total $17.06")))
        gone("a call", page(tab, item(2, "button", "End call")))
        gone("a phone app", page(tab, app = "com.google.android.dialer", name = "Phone"))
        gone("contacts", page(tab, app = "com.samsung.android.app.contacts", name = "Contacts"))
        gone("a wallet", page(tab, app = "com.samsung.android.spay", name = "Wallet"))
        gone("a message field", page(tab, ScreenItem(2, "field", "", hint = "Message", editable = true, area = listOf(0, 900, 900, 960))))
        gone("a dialog", page(tab).copy(dialog = true))
        gone("another window", page(tab).copy(foreign = true))
        gone("a keyboard", page(tab).copy(keyboard = true))
        gone("something typed", page(tab).copy(edits = setOf("fixture.reader")))
        gone("half a page", page(tab).copy(partial = true))
        gone("a private page", page(tab).copy(secret = true))
        gone("a switch", page(item(1, "row", "Library", checked = true)))
        gone("a switch inside", page(item(1, "row", "Library"), item(2, "switch", "", checked = false).copy(within = 1)))
        gone("off", page(tab.copy(enabled = false)))
    }

    @Test fun closeNeedsOneCloseControlOrAWindowOfAndroidItself() {
        val x = item(1, "button", "Close")
        assertEquals(Act.Tap(1), act("close", view = page(x, item(2, "text", "Hello"))))
        assertEquals(Act.Tap(1), act("close", view = page(item(1, "icon", "", "close_button"), item(2, "text", "Hello"))))
        assertEquals(Act.Tap(1), act("close", view = page(x).copy(dialog = true)))
        assertNull("Which one", act("close", view = page(x, item(2, "button", "Close"))))
        assertNull("None", act("close"))
        assertNull("It may answer a question", act("close", view = page(x, item(2, "button", "Delete")).copy(dialog = true)))
        assertNull("It may drop a draft", act("close", view = page(x, ScreenItem(2, "field", "Dear Sam", editable = true))))
        for (app in listOf("android", "com.android.systemui")) {
            assertEquals(Act.Back, act("close", view = page(item(1, "text", "Brightness"), app = app, name = "System")))
            assertEquals(Act.Back, act("close", view = page(item(1, "text", "Brightness"), app = app, name = "System").copy(dialog = true)))
        }
        assertNull(act("close", view = page(item(1, "button", "Allow"), app = "com.google.android.permissioncontroller").copy(dialog = true)))
    }

    @Test fun nextAndPreviousFollowTheDirectCommands() {
        val photos = page(item(1, "button", "Previous photo"), item(2, "button", "Next photo"))
        assertEquals(Act.Tap(2), act("next", view = photos))
        assertEquals(Act.Tap(1), act("previous", view = photos))
        val tabs = page(tab(1, "One", selected = true), tab(2, "Two"))
        assertEquals(Act.Tap(2), act("next", said = "next tab", view = tabs))
        assertNull(act("previous", said = "previous tab", view = tabs))
        assertNull("Not a tab by itself", act("next", said = "next", view = tabs))
        assertNull(act("next", view = page(item(1, "button", "Next"))))
    }

    @Test fun repeatAndNextMakeTheLastMoveOnceMoreOnItsPageOnly() {
        val before = page(list, item(2, "text", "A"), item(3, "text", "B"))
        val step = Act.Scroll(1, Direction.RIGHT)
        val moves = LastMove().apply { made(step, before, before, listOf("next"), "r1", quiet = true, again = false) }
        assertEquals(step, choose("repeat", view = before, moves = moves).step?.act)
        assertEquals(step, choose("next", view = before, moves = moves).step?.act)
        assertNull(choose("previous", view = before, moves = moves).step)
        assertNull(choose("repeat", view = page(list, item(2, "text", "X"), item(3, "text", "Y")), moves = moves).step)
        assertNull(choose("repeat", view = before).step)
        val up = LastMove().apply { made(step.copy(direction = Direction.UP), before, before, listOf("up"), "r1", quiet = true, again = false) }
        assertNull("Next is never up", choose("next", view = before, moves = up).step)
        val zoom = Act.Zoom(ZoomDirection.OUT)
        assertTrue(LastMove.repeatable(Decision(zoom, "Zooming out")))
        val out = LastMove().apply { made(zoom, before, before, listOf("zoom out"), "r1", quiet = true, again = false) }
        assertEquals("Zoom OUT", out.get()?.say)
        assertEquals(zoom, choose("repeat", view = before, moves = out).step?.act)
        assertNull("A zoom has no next one", choose("next", view = before, moves = out).step)
        assertNull(choose("repeat", view = page(list, item(2, "text", "X"), item(3, "text", "Y")), moves = out).step)
    }

    @Test fun leavingAPageNeedsAClearOneAndTheRestDoesNot() {
        for (view in listOf(plain.copy(dialog = true), plain.copy(keyboard = true), plain.copy(edits = setOf("x")), plain.copy(foreign = true), plain.copy(partial = true))) {
            for (kind in listOf("back", "scroll_down", "recents", "notifications", "zoom_in", "settings:wifi")) assertNull(kind, act(kind, view = view))
            assertEquals("Home throws nothing away", Act.Home, act("home", view = view))
            assertNull(act("open_app", "Maps", "open Maps", view))
            for (kind in listOf("volume_up", "flash_on", "lock", "screenshot", "bright_up")) assertNotNull(kind, act(kind, view = view))
        }
        // Up and down: the largest that is not sideways, which the hands pick. Left and right: the only list,
        // or the only one that moves sideways when it lies across the middle, as a pager does around its page.
        val two = page(list, list.copy(ref = 2, axis = "horizontal"))
        for (kind in listOf("scroll_down", "scroll_up")) assertTrue(kind, act(kind, view = two) is Act.Scroll)
        assertTrue(choose("scroll_left", said = "swipe right", view = two).step?.act is Act.Scroll)
        assertEquals("lists", choose("scroll_left", said = "swipe right", view = page(list, list.copy(ref = 2))).why)
        assertEquals("lists", choose("scroll_down", view = page(list.copy(axis = "horizontal"), list.copy(ref = 2, axis = "horizontal"))).why)
    }

    @Test fun soundOfSomethingElseBrightnessWithoutLeaveAndPlayWithoutAPlayer() {
        for (said in listOf("turn the ringer up", "make the alarm louder", "call volume up", "louder notifications")) assertEquals(said, "sound", choose("volume_up", said = said).why)
        assertEquals("permission", choose("bright_up", brightness = false).why)
        assertEquals("control", choose("play").why)
        val player = page(item(1, "button", "Play", "player_play"))
        assertEquals(Act.Tap(1, playbackPause = false), act("play", view = player))
        assertNotNull(act("pause", view = page(item(1, "button", "Pause", "player_pause"))))
    }

    @Test fun aShortcutTheOwnerTurnedOffStaysOff() {
        val prior = Shortcuts.off
        try {
            Shortcuts.Kind.entries.forEach { Shortcuts.set(it, false) }
            for (kind in listOf("back", "home", "scroll_up", "pause", "next", "next_track")) assertEquals(kind, "off", choose(kind).why)
            assertEquals("off", choose("open_app", "Maps", "open Maps").why)
        } finally { Shortcuts.Kind.entries.forEach { Shortcuts.set(it, it !in prior) } }
    }

    @Test fun theBrightnessFollowsTheSlider() {
        for (percent in 0..100 step 5) assertTrue("$percent", kotlin.math.abs(Brightness.percent(Brightness.kept(percent)) - percent) <= if (percent < 20) 6 else 2)
        assertEquals(255, Brightness.kept(100))
        assertEquals(1, Brightness.kept(0))
        assertTrue(Brightness.target("up", 60)!! > 60)
        assertTrue(Brightness.target("down", 60)!! < 60)
        assertEquals(255, Brightness.target("up", 255))
        assertEquals(1, Brightness.target("down", 1))
        assertEquals(Brightness.kept(40), Brightness.target("40%", 9))
        assertNull(Brightness.target("max please", 9))
    }

    // In the loop.
    private inner class Run(var screen: ScreenView = plain, val result: (Act, ScreenView) -> Done = { _, v -> Done.Changed(v.copy(items = v.items + item(8, "text", "New"))) },
                            val quick: QuickChoice.Asked? = null, val before: List<SaidBefore> = emptyList(),
                            val router: LiveFollowUp? = null, val plan: (Int) -> Decision = { Decision(Act.Ask("Which one?"), "Checking") }) : Hands, Brain {
        val acts = mutableListOf<Act>()
        val plans = mutableListOf<String>()
        val notes = mutableListOf<String>()
        val steps = mutableListOf<String>()
        val records = mutableListOf<String>()
        val session = SessionActions()
        var renewals = 0
        override fun renewed() { renewals++ }
        override val setsBrightness = true
        override val soundPlays = true
        override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
        override fun apps() = this@LocalMovesTest.apps
        override fun observe() = screen
        override fun perform(act: Act, view: ScreenView): Done { acts += act; return result(act, view) }
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            plans += goal
            history.lastOrNull()?.let { notes += it.result }
            return plan(plans.size)
        }
        fun loop() = AgentLoop(this, this, AccessWindow.agent({ 1L }) { true }, actions = session, liveRouter = router, onAct = { steps += it }, onEvent = { records += it }, quick = quick)
        fun start(words: String, request: AgentLoop.Request = AgentLoop.Request(words)) = loop().start(request.copy(before = before), "test")
    }
    @Test fun aSureAnswerNeedsNoPlannerAndIsRemembered() {
        val run = Run(quick = quickAnswer("scroll_down"))
        val result = run.start("a little further please")
        assertEquals(AgentState.FINISH, result.state)
        assertTrue(result.quiet)
        assertEquals(listOf<Act>(Act.Scroll(null, Direction.DOWN)), run.acts)
        assertTrue(run.plans.isEmpty())
        assertEquals("What the planner and the voice learn", listOf("Scrolled down"), run.steps)
        assertEquals("A later \"again\" knows it", Act.Scroll(null, Direction.DOWN), run.session.moves.get()?.act)
        assertEquals(listOf("quick=scroll_down while_thinking=false"), run.records)
    }

    @Test fun behindOpenWordsOnlyTheDecisionModelRunsAMove() {
        val open = listOf(SaidBefore("When you are at the end of the page", 9))
        for (words in listOf("scroll down", "go back", "open Maps")) {
            val run = Run(quick = quickAnswer("none"), before = open)
            run.start(words)
            assertEquals(words, listOf(words) to emptyList<Act>(), run.plans to run.acts)
            assertEquals("As ever without them", 1, Run(quick = quickAnswer("none")).also { it.start(words) }.acts.size)
        }
        val run = Run(quick = quickAnswer("scroll_down"), before = listOf(SaidBefore("My tea is cold again", 7)))
        assertEquals(AgentState.FINISH, run.start("scroll down").state)
        assertEquals(listOf<Act>(Act.Scroll(null, Direction.DOWN)), run.acts)
        assertTrue(run.plans.isEmpty())
    }

    @Test fun onceMoreAndTheOwnersOwnPhrasesWaitForTheModelsToo() {
        val open = listOf(SaidBefore("Whatever you do, never", 9))
        fun again(before: List<SaidBefore>) = Run(quick = quickAnswer("none"), before = before, router = LiveFollowUp { _, _, _ -> LiveFollowUp.Intent.REPEAT }).also {
            it.session.moves.made(Act.Scroll(null, Direction.DOWN), plain, plain, listOf("scroll down"), "old", quiet = true, again = false)
            it.session.moves.keep("again")
            it.start("again")
        }
        assertEquals(1, again(emptyList()).acts.size)
        assertEquals(listOf("again") to emptyList<Act>(), again(open).let { it.plans to it.acts })
        try {
            assertNull(Shortcuts.add("Lanterns up", Shortcuts.Action.HOME))
            assertEquals(1, Run(quick = quickAnswer("none")).also { it.start("Lanterns up") }.acts.size)
            assertEquals(listOf("Lanterns up") to emptyList<Act>(), Run(quick = quickAnswer("none"), before = open).also { it.start("Lanterns up") }.let { it.plans to it.acts })
            val packet = LineWire.opening("Lanterns up", "now", plain.copy(before = open), emptyList(), apps)
            assertTrue("The planner learns what it stands for", Shortcuts.custom.single().words in EngineJson.write(EngineJson.read(packet)!!["said_before"]))
        } finally { Shortcuts.remove(Shortcuts.custom) }
    }

    @Test fun aScrollThePlannerChoseDoesNotEndALongerTask() {
        val scroll = Decision(Act.Scroll(1, Direction.DOWN), "Further down")
        fun run(before: List<SaidBefore>) = Run(before = before, plan = { n -> if (n == 1) scroll else Decision(Act.Finish("It is about tulips.", ""), "Done") }).let { it.start("scroll down") to it }
        val (result, run) = run(listOf(SaidBefore("Tell me what the next headline is when you", 9)))
        assertEquals("It is about tulips." to 2, result.summary to run.plans.size)
    }

    @Test fun allTheWayUpSaysWhereItCameToAndIsNotRepeated() {
        fun told(kind: String, done: (ScreenView) -> Done) = Run(quick = quickAnswer(kind), result = { _, v -> done(v) }).let { it.start("do it") to it }
        val (top, run) = told("to_top") { Done.Changed(it, ended = true) }
        assertEquals(listOf<Act>(Act.Scroll(null, Direction.UP, far = true)), run.acts)
        assertEquals("You’re at the top.", top.summary)
        assertTrue(top.quiet && run.plans.isEmpty())
        assertNull("Nothing for \"again\" or \"a bit more\"", run.session.moves.get())
        for ((kind, done, words) in listOf<Triple<String, (ScreenView) -> Done, String>>(Triple("to_bottom", { Done.Changed(it) }, "I’ve stopped scrolling. The page goes on further down."),
            Triple("to_top", { Done.Unchanged(it, ended = true) }, "You’re already at the top."))) told(kind, done).let { (result, one) ->
            assertEquals(words, result.summary)
            assertFalse(words, result.quiet)
            assertTrue(one.plans.isEmpty())
        }
        assertEquals("The list says nothing of itself", 1, told("to_top") { Done.Refused(Scrolling.UNSURE, untouched = true) }.second.plans.size)
        assertEquals("lists", choose("to_top", view = page()).why)
        assertEquals("lists", choose("to_bottom", view = page(list.copy(axis = "horizontal"))).why)
        assertEquals("page", choose("to_top", view = plain.copy(keyboard = true)).why)
    }

    /** A sheet over a feed: nobody knows which of the two is meant. A pager and its feed are one place. */
    @Test fun ofTwoListsTheWholeWayIsThePlanners() {
        val sheet = list.copy(ref = 2, area = listOf(0, 400, 1000, 1000))
        for (kind in listOf("to_top", "to_bottom")) {
            assertEquals("lists", choose(kind, view = page(list, sheet)).why)
            assertTrue(act(kind, view = page(list.copy(axis = "horizontal"), list.copy(ref = 2))) is Act.Scroll)
        }
    }

    @Test fun aWholeWayThatWasInterruptedEndsTheRequest() {
        for (why in listOf(Scrolling.TAKEN, Hands.CHANGED)) Run(quick = quickAnswer("to_top"), result = { _, _ -> Done.Refused(why, untouched = true) }).let { run ->
            val result = run.start("do it")
            assertEquals(AgentState.FAILED, result.state)
            assertEquals("I stopped before scrolling.", result.summary)
            assertEquals("Not tried again", 1, run.acts.size)
            assertTrue("Never the planner's", run.plans.isEmpty())
        }
    }

    @Test fun newWordsMakeAnEarlierTouchOld() {
        lateinit var loop: AgentLoop
        val run = Run(quick = quickAnswer("to_top"), result = { _, v -> loop.update("and what is this"); Done.Changed(v) })
        loop = run.loop()
        loop.start(AgentLoop.Request("do it"), "test")
        assertEquals(1, run.renewals)
        assertEquals(1, run.plans.size)
    }

    @Test fun endingsSayWhatThePhoneReadBack() {
        fun told(kind: String, said: String = "do it", report: String = "", changed: Boolean = false) = Run(quick = quickAnswer(kind),
            result = { act, v -> if (changed) Done.Changed(if (act is Act.OpenSettings) v.copy(appName = act.page.app) else v, report) else Done.Unchanged(v, report) }).let { it.start(said) to it }
        val (louder, a) = told("volume_up", report = "Media volume is now 60% (9 of 15); it was 40%.")
        assertEquals(AgentState.FINISH, louder.state)
        assertEquals("Media volume is now 60% (9 of 15); it was 40%.", louder.summary)
        assertFalse(louder.quiet)
        assertTrue(a.plans.isEmpty())
        assertEquals("Paused.", told("pause", report = "Sent pause to the media player. Nothing is playing now.").first.summary)
        assertEquals(1, told("pause", report = "Sent pause to the media player. Something is playing now.").second.plans.size)
        assertEquals(1, told("next_track", report = "Sent next to the media player. Nothing is playing now.").second.plans.size)
        assertTrue(told("next_track", report = "Sent next to the media player. Something is playing now.").second.plans.isEmpty())
        assertTrue(told("settings:wifi", changed = true).let { (r, run) -> r.quiet && r.state == AgentState.FINISH && run.plans.isEmpty() })
        assertEquals("It did not open", 1, told("settings:wifi").second.plans.size)
        assertTrue(told("recents", changed = true).first.quiet)
        assertEquals("Your phone is locked.", told("lock", changed = true).first.summary)
        assertEquals("Maps is open.", Run(quick = quickAnswer("open_app", "Maps"), result = { _, v -> Done.Changed(v.copy(appName = "Maps")) }).start("I need Maps").summary)
    }

    @Test fun thePlannerGetsWhatDidNotRunOrProvedNothing() {
        for (kind in listOf("home", "scroll_down", "recents", "flash_on", "zoom_in", "settings:sound", "bright_up")) {
            val run = Run(quick = quickAnswer(kind), result = { _, _ -> Done.Refused("No", untouched = true) })
            val words = if (kind == "zoom_in") "zoom in a bit for me" else "do it"
            assertEquals(kind, AgentState.ASK, run.start(words).state)
            assertEquals(kind, listOf(words), run.plans)
            assertEquals(kind, 1, run.acts.size)
            assertEquals("move=handed_over", run.records.last())
        }
    }

    @Test fun everythingElseIsAskedAsWithoutAModel() {
        fun planned(why: String, run: Run, request: AgentLoop.Request = AgentLoop.Request("do it")) {
            run.start(request.goal, request)
            assertEquals(why, 1, run.plans.size)
            assertTrue(why, run.acts.isEmpty())
        }
        planned("nobody asked", Run())
        planned("unsure", Run(quick = quickAnswer("home", sure = 0.84)))
        planned("an app of which it is not sure", Run(quick = quickAnswer("open_app", "Maps", sure = 0.95).also { assertEquals("open_app", it.answer?.usable) }, screen = plain.copy(dialog = true)))
        planned("a correction", Run(quick = quickAnswer("home")), AgentLoop.Request("do it", version = 1))
        planned("not settled", Run(quick = quickAnswer("home")), AgentLoop.Request("do it", settled = false))
        planned("several turns", Run(quick = quickAnswer("home")), AgentLoop.Request("do it", listOf("first this", "do it")))
        planned("a follow-up that says only once more", Run(quick = quickAnswer("home")), AgentLoop.Request("do it" + LocalMoves.EARLIER + "Open Store)"))
        planned("a correction of the request before", Run(quick = quickAnswer("home")), AgentLoop.Request("no, the start page" + LocalMoves.EARLIER + "Open Store)"))
        planned("an answer to a question", Run(quick = quickAnswer("home")), AgentLoop.Request("do it", exchange = ReviewExchange().owner("go").ask("Where?").owner("do it")))
        planned("the dark phone", Run(CallScreen.view(), quick = quickAnswer("volume_up")))
    }

    @Test fun todaysPatternsComeFirst() {
        val run = Run(quick = quickAnswer("home"))
        run.start("Go back")
        assertEquals(listOf<Act>(Act.Back), run.acts)
        assertTrue(run.records.toString(), run.records.isEmpty())
    }

    @Test fun aMoveThatWasNotTakenComesNoMoreOnceThePlannerHasAnswered() {
        val run = Run(quick = quickAnswer("play"))
        val loop = run.loop()
        assertEquals(AgentState.ASK, loop.start("do it", "test").state)
        // Now there is a player, but the request is the planner's.
        run.screen = page(item(1, "button", "Play", "player_play"))
        loop.resume("yes")
        assertEquals(2, run.plans.size)
        assertTrue(run.acts.isEmpty())
    }
}
