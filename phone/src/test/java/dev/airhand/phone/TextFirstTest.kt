package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** A shortcut begins on the page's text, while its picture is still being taken. The planner gets the picture as before. */
class TextFirstTest {
    @get:Rule val pictures: org.junit.rules.TestRule = PicturesOn()

    private val list = ScreenItem(1, "list", "", scrollable = true, area = listOf(0, 0, 1000, 1000))
    private val read = ScreenView("fixture.reader", "Lab", listOf(list, ScreenItem(2, "text", "Hello")), window = "w1")
    private val pictured = read.copy(frame = FrameStamp(1, intArrayOf(1))).pictured()

    /** A phone whose picture takes some time after the text. [clear]: the reading passes what is checked before a picture. Null: no picture of this page
     * may be taken. */
    private open inner class Phone(val clear: Boolean? = true, val page: ScreenView = read, val refuses: Boolean = false, val rests: ScreenView = page, val sounds: Boolean = false,
                              /** What the phone says of the move, and the page after it. */
                              val comes: (Act, ScreenView) -> Done = { act, view -> Done.Changed(view.copy(items = view.items + ScreenItem(8, "text", "New"), appName = (act as? Act.OpenApp)?.name ?: view.appName)) }) : Hands, Brain {
        /** Every step with the page it was chosen on, and those that began on the text alone. */
        val acts = mutableListOf<Pair<Act, ScreenView>>()
        val early = mutableListOf<Act>()
        val shown = mutableListOf<ScreenView>()
        val past = mutableListOf<List<Turn>>()
        /** Looks that waited for their picture. */
        var waited = 0
        override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
        override val setsBrightness = true
        override val soundPlays get() = sounds
        override fun apps() = listOf("Maps", "Lab")
        override fun observe(): ScreenView = (if (clear == null) rests.copy(unshown = true, imageBlock = PictureBlock.REFUSED) else pictured.copy(items = rests.items)).also { waited++ }
        private var read: Pair<ReadPage, ScreenView>? = null
        override fun observe(begins: (ReadPage) -> Boolean): ScreenView? {
            val view = if (clear == true) page.copy(frame = FrameStamp(1, IntArray(0))) else page
            val now = ReadPage(view)
            val until = System.nanoTime() + 300_000_000
            if (clear != null) while (System.nanoTime() < until) { if (begins(now)) { read = now to view; return null }; Thread.sleep(2) }
            return observe()
        }
        override fun move(move: ReadPage.Move, page: ReadPage): Moved {
            val view = checkNotNull(read?.takeIf { it.first === page }).second
            read = null
            early += move.step.act
            return page.came(move, perform(move.step.act, view))
        }
        override fun quickLook() = if (waited > 0) page.copy(items = rests.items, unshown = clear == null) else page
        override fun atHome() = page
        override fun opened(name: String) = page.copy(appName = name)
        override fun perform(act: Act, view: ScreenView): Done { acts += act to view; return if (refuses) Done.Refused("No", untouched = true) else comes(act, view) }
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision { shown += view; past += history.toList(); return Decision(Act.Ask("Which one?"), "Checking") }
    }

    private fun Phone.ask(words: String, move: String = "none", app: String? = null, takes: Long = 30): AgentResult {
        val permit = AccessWindow.agent({ 1L }) { true }
        val quick = QuickChoice(emptyList(), { emptyList() }, true, { apps() }) { _, _ -> Thread.sleep(takes); if (app == null) quickReply(move) else quickReply("", app = app) }
        return AgentLoop(this, this, permit, quick = quick.begin(words, listOf(words), { "Lab" }, LastMove(), permit.child())).start(AgentLoop.Request(words), "test")
    }

    /** A row by its number and a button by its name are the planner's since 4.16.5, so nothing begins on the text either. */
    @Test fun aRowByItsNumberAndAButtonByItsNameAreThePlanners() {
        fun item(n: Int, role: String, name: String) = ScreenItem(n, role, name, tappable = true,
            area = listOf(10, n * 90, 990, n * 90 + 80))
        for ((items, words) in listOf(listOf(item(1, "row", "Pine"), item(2, "row", "Maple")) to "Okay, tap the second result",
            listOf(item(1, "button", "Photos")) to "Okay, tap Photos")) {
            val phone = Phone(page = read.copy(items = items))
            phone.ask(words)
            assertTrue(words, phone.early.isEmpty() && phone.acts.isEmpty())
        }
    }

    @Test fun secondReviewPlayButtonWaitsOnAnUnconfirmedWindow() {
        val button = ScreenItem(1, "button", "Play", id = "player_play", tappable = true,
            area = listOf(100, 100, 600, 200))
        val phone = Phone(false, read.copy(items = listOf(button), unshown = true))
        phone.ask("Start the movie please", "play")
        assertEquals(Act.Tap(1, playbackPause = false), phone.acts.first().first)
        assertTrue(phone.early.isEmpty())
        assertNotNull(phone.acts.first().second.picture)
    }

    @Test fun secondReviewAnotherButtonWithTheSameNameAppearsBeforeThePress() {
        fun photos(n: Int) = ScreenItem(n, "button", "Photos", tappable = true,
            area = listOf(10, n * 90, 990, n * 90 + 80))
        val first = read.copy(items = listOf(photos(1)))
        // Two of them on the page that has come to rest: the planner's to choose.
        val phone = Phone(page = first, rests = read.copy(items = listOf(photos(1), photos(2))))
        phone.ask("Okay, tap Photos")
        assertEquals(emptyList<Any>(), phone.acts)
        assertNotNull(phone.shown.single().picture)
    }

    /** By name or number, the next tab or photo, the close button and a visible button of the player. */
    @Test fun whateverPressesThePageWaitsForItsPicture() {
        fun item(n: Int, role: String, text: String, id: String = "", selected: Boolean = false) = ScreenItem(n, role, text, id = id, tappable = true, selected = selected,
            area = listOf(10, n * 90, 990, n * 90 + 80))
        val tabs = listOf(item(1, "tab", "Mine", selected = true).copy(area = listOf(0, 920, 500, 1000)), item(2, "tab", "Shared").copy(area = listOf(500, 920, 1000, 1000)))
        val pages = listOf(Triple(tabs, "Okay, next tab", "none"), Triple(listOf(item(1, "button", "Next photo")), "show me the one behind it", "next"),
            Triple(listOf(item(1, "button", "Next photo")), "Okay, next photo", "none"), Triple(listOf(item(1, "button", "Close", id = "close")), "put that away please", "close"),
            Triple(listOf(item(1, "button", "Pause", id = "player_pause")), "pause", "none"), Triple(listOf(item(1, "button", "Pause", id = "player_pause")), "hold the film please", "pause"))
        for ((items, words, move) in pages) {
            val phone = Phone(page = read.copy(items = items))
            phone.ask(words, move)
            assertTrue(words, phone.early.isEmpty() && phone.acts.all { it.second.picture != null })
            assertTrue(words, phone.acts.firstOrNull()?.first is Act.Tap)
        }
    }

    /** Nothing of the page is pressed: the key goes to the player that sounds. */
    @Test fun aPauseByTheMediaKeyDoesNotWait() {
        val phone = Phone(sounds = true)
        phone.ask("Pause")
        assertEquals(Act.Control(SystemControl.MEDIA, "pause"), phone.acts.first().first)
        assertEquals(phone.acts.first().first, phone.early.single())
    }

    @Test fun everyKindOfShortcutBeginsWithoutThePicture() {
        val moves = mapOf("scroll_down" to Act.Scroll(null, Direction.DOWN), "home" to Act.Home, "back" to Act.Back, "volume_up" to Act.Control(SystemControl.MEDIA_VOLUME, "up"),
            "bright_up" to Act.Own(OwnMove.BRIGHTNESS, "up"), "flash_on" to Act.Control(SystemControl.FLASHLIGHT, "on"), "recents" to Act.Own(OwnMove.RECENTS), "lock" to Act.Lock)
        for ((move, act) in moves) Phone().let { phone ->
            phone.ask("noch ein bisschen bitte", move)
            assertEquals(move, listOf(act), phone.early)
            assertEquals(move, 1, phone.acts.size)
        }
        Phone().let { it.ask("bitte einmal die karten", app = "Maps"); assertEquals(Act.OpenApp("Maps"), it.early.single()); assertEquals(0, it.waited) }
        // The fixed patterns need no answer at all.
        for ((words, act) in mapOf("Scroll down" to Act.Scroll(null, Direction.DOWN), "Go back" to Act.Back, "Go to the home screen" to Act.Home, "Open Maps" to Act.OpenApp("Maps"))) Phone().let {
            val result = it.ask(words, takes = 5_000)
            assertEquals(words, act, it.early.single())
            assertEquals(words, AgentState.FINISH, result.state)
            assertEquals(words, 0, it.waited)
        }
    }

    @Test fun aWholeWayThatWasInterruptedOnTheReadingEndsTheRequestToo() {
        val far = Act.Scroll(null, Direction.UP, far = true)
        for ((why, asked) in listOf(Scrolling.TAKEN to 0, Hands.CHANGED to 0, Scrolling.UNSURE to 1)) {
            val phone = Phone(comes = { _, _ -> Done.Refused(why, untouched = true) })
            val result = phone.ask("noch ein bisschen bitte", "to_top")
            assertEquals(why, listOf<Act>(far), phone.early)
            assertEquals(why, 1, phone.acts.size)
            assertEquals(why, asked, phone.shown.size)
            if (asked == 0) assertEquals("I stopped before scrolling.", result.summary)
        }
    }

    /** Where the reading alone cannot say that a picture would be allowed, only what needs no clear page goes ahead of it. */
    @Test fun aPageThatIsNotSurelyClearIsStillWaitedFor() {
        for (move in listOf("scroll_down", "back", "recents", "zoom_in")) Phone(false).let {
            it.ask(if (move == "zoom_in") "zoom in bitte" else "noch ein bisschen bitte", move)
            assertTrue(move, it.early.isEmpty())
            assertNotNull(move, it.acts.first().second.picture)
        }
        for (move in listOf("home", "volume_up", "lock")) Phone(false).let {
            it.ask("noch ein bisschen bitte", move)
            assertEquals(move, 1, it.early.size)
        }
        // A dialog, a keyboard, a draft, another window in front: whatever leaves or moves the page waits, also an app that is asked for by its name.
        for (page in listOf(read.copy(dialog = true), read.copy(keyboard = true), read.copy(edits = setOf("a")), read.copy(foreign = true), read.copy(partial = true), read.copy(secret = true)))
            for ((words, move) in listOf("Open Maps" to "none", "Scroll down" to "none", "Go back" to "none", "noch ein bisschen bitte" to "recents")) Phone(page = page).let {
                it.ask(words, move)
                assertTrue("$words $page", it.early.isEmpty())
            }
    }

    @Test fun thePlannerAlwaysGetsThePicture() {
        for (phone in listOf(Phone(), Phone(false))) {
            phone.ask("What is this about")
            assertTrue(phone.acts.isEmpty())
            assertNotNull(phone.shown.single().picture)
            assertEquals("One look, as before", 1, phone.waited)
        }
        // A move that did not go out is not tried again. The planner has it, with a picture and with what the phone says.
        val refused = Phone(refuses = true)
        refused.ask("noch ein bisschen bitte", "home")
        assertEquals(listOf<Act>(Act.Home), refused.early)
        assertEquals(1, refused.acts.size)
        assertEquals(1, refused.waited)
        assertNotNull(refused.shown.single().picture)
        assertTrue(refused.past.single().single().result, refused.past.single().single().result.startsWith("Not done. "))
        // The fixed patterns too, also the one for an app.
        for (words in listOf("Scroll down", "Go back", "Go to the home screen", "Open Maps")) Phone(refuses = true).let {
            it.ask(words)
            assertEquals(words, 1, it.acts.size)
            assertEquals(words, 1, it.shown.size)
        }
    }

    /** The owner makes a sound at any moment between the look and the move: it is made once or it is the planner's, and the planner sees the page. */
    @Test fun aSoundAtAnyMomentLosesNeitherTheMoveNorThePicture() {
        var planners = 0
        for (moment in 1..12) {
            val phone = Phone()
            var asked = 0
            val words = "noch ein bisschen bitte"
            val permit = AccessWindow.agent({ 1L }) { true }
            val quick = QuickChoice(emptyList(), { emptyList() }, true, { phone.apps() }) { _, _ -> quickReply("scroll_down") }
            AgentLoop(phone, phone, permit, held = { ++asked == moment }, quick = quick.begin(words, listOf(words), { "Lab" }, LastMove(), permit.child())).start(AgentLoop.Request(words), "test")
            assertEquals("moment $moment", 1, phone.acts.size + phone.shown.size)
            assertTrue("moment $moment", phone.acts.size == phone.early.size || phone.acts.all { it.second.picture != null })
            assertTrue("moment $moment", phone.shown.all { it.picture != null })
            planners += phone.shown.size
        }
        println("a sound between the look and the move: $planners of 12 went to the planner")
    }

    /** Everything that hears of a request: the voice, the recorder, the session's thread, the planner's own question, the decision model's, the log and
     * what is shown and said. */
    private inner class Ears(val phone: Phone, val words: String, val move: String, val between: (AgentLoop) -> Unit = {}) {
        val live = mutableListOf<PhoneNow.Facts>()
        val asked = mutableListOf<String>()
        val notes = mutableListOf<String>()
        val memory = SessionMemory()
        val record = Recording("test", 1, emptyMap(), "test", elapsed = { 1L })
        private lateinit var loop: AgentLoop
        lateinit var result: AgentResult

        /** As in PhoneService. The last page these hands know of is [last]: after a shortcut none ([PhoneHands.lastView]). */
        fun run(last: ScreenView? = null) = apply {
            memory.thread.begin(listOf(words))
            val now = PhoneNow(memory.thread, { false }) { live += it }
            val permit = AccessWindow.agent({ 1L }) { true }
            val quick = QuickChoice(emptyList(), { emptyList() }, true, { phone.apps() }) { body, _ -> asked += EngineJson.write(body); quickReply(move) }
            val asks = { said: List<String> -> quick.begin(said.first(), said, { "Lab" }, memory.actions.moves, permit.child()) }
            val hands = object : Hands by phone { override fun move(move: ReadPage.Move, page: ReadPage) = phone.move(move, page).also { between(loop) } }
            loop = AgentLoop(RecordingBrain(phone, record), hands, permit, actions = memory.actions, thread = memory.thread::text, work = now, onAct = memory.thread::step,
                onEvent = { notes += it }, onPlanMove = { notes += it }, onActionFinish = { notes += it }, onSay = { notes += (it as? TaskStep.Doing)?.words.orEmpty() },
                quick = asks(listOf(words)), askQuick = asks) { notes += it }
            result = loop.start(AgentLoop.Request(words), "test")
            memory.thread.finished(SessionThread.outcome(result), emptyList(), last, spoken = result.spoken ?: result.summary)
            // The next request of the same conversation: to the decision model and to the planner.
            asks(listOf("noch einmal"))?.let { next -> val until = System.nanoTime() + 2_000_000_000; while (next.answer == null && System.nanoTime() < until) Thread.sleep(2) }
        }
        val heard get() = mapOf("voice" to live.joinToString { listOf(it.about, it.brief, it.more).toString() }, "recorder and its readable copy" to record.json().toString(),
            "planner" to phone.shown.toString() + phone.past, "planner, next request" to LineWire.opening("Find a park", "now", pictured.copy(thread = memory.thread.text()), emptyList(), phone.apps()),
            "decision model" to asked.joinToString(), "log and notes" to notes.joinToString(), "result" to listOf(result.summary, result.spoken, result.seen, result.points).toString())
    }

    /** The page turns out to forbid its picture right after the move began, in the same window. By then the shortcut has read it. */
    @Test fun nothingOfAPageThatWasOnlyReadIsHeardOf() {
        val marker = "Cobalt orchard"
        val page = read.copy(items = listOf(list.copy(text = "$marker list"), ScreenItem(2, "heading", marker), ScreenItem(3, "text", "$marker, 12 rows")))
        val after = page.copy(items = page.items + ScreenItem(4, "text", "$marker further down"))
        // What the page shows once it is looked at in full.
        val plain = listOf(list, ScreenItem(2, "heading", "Open meadow"))
        val moves = listOf("scroll_down", "home", "back", "volume_up", "bright_up", "flash_on", "next_track", "pause", "recents", "notifications", "screenshot", "lock", "zoom_in", "settings:battery")
        // As wished, without a sign that it worked, turned down before and after it went out.
        val ways = mapOf<String, (Act, ScreenView) -> Done>("done" to { act, _ -> if (AgentWire.direct(act)) Done.Unchanged(page, "Done by the phone.") else Done.Changed(after) },
            "no sign" to { act, _ -> Done.Unchanged(page, if (act is Act.Control && act.control == SystemControl.MEDIA) "Sent. " + (if (act.value == "pause") LocalMoves.PLAYS else LocalMoves.NOTHING_PLAYS) else "") },
            // A control of the phone knows no page and gives its own reason.
            "refused" to { act, _ -> Done.Refused(if (AgentWire.direct(act)) "The phone did not allow it." else "“$marker” is in the way.", untouched = true) },
            "not taken" to { act, _ -> Done.Refused(if (AgentWire.direct(act)) "The phone took another value." else "“$marker” did not take it.") })
        var early = 0
        for (move in moves.filter { it in QuickChoice.moveNames }) for ((way, comes) in ways) for (more in listOf(false, true)) {
            val words = if (move == "zoom_in") "zoom in bitte" else "noch ein bisschen bitte"
            var full = false
            val phone = object : Phone(page = page, rests = read.copy(items = plain), sounds = true, comes = { act, view -> if (!full) comes(act, view) else Done.Refused("Not now.", untouched = true) }) {
                override fun observe() = super.observe().copy(unshown = true, imageBlock = PictureBlock.REFUSED).also { full = true }
                override fun quickLook() = super.quickLook().copy(unshown = true, imageBlock = PictureBlock.REFUSED)
            }
            val ears = Ears(phone, words, move) { loop -> if (more) loop.update("und dann noch etwas", replace = false) }.run()
            assertEquals("$move $way", 1, phone.early.size)
            early++
            for ((who, said) in ears.heard) assertFalse("$move, $way, more words $more: $who heard $said", marker in said)
            if (way == "refused") assertTrue("$move $way: a look of its own", full)
        }
        assertTrue("$early", early >= 80)
        // The same words are heard of when somebody is given the page as a view, so the check can tell.
        val told = Ears(Phone(null, page = page), "What is this about", "none").run(last = page)
        assertTrue(told.heard.getValue("planner").contains(marker) && told.heard.getValue("planner, next request").contains(marker))
    }

    /** The owner's own words for a scroll, and "again" on the list that was moved before: the list has a name, and it is not told. */
    @Test fun aScrollDoesNotNameItsList() {
        val marker = "Hazel orchard"
        val page = read.copy(items = listOf(list.copy(text = marker), ScreenItem(2, "text", "Hello")))
        val original = Shortcuts.custom
        try {
            assertNull(Shortcuts.add("drift along", Shortcuts.Action.SCROLL_DOWN))
            val ears = Ears(Phone(page = page), "Okay, drift along", "none").run()
            assertEquals(1, ears.phone.early.size)
            assertTrue(ears.heard.getValue("planner, next request"), "Scrolled down" in ears.heard.getValue("planner, next request"))
            for ((who, said) in ears.heard) assertFalse("$who heard $said", marker in said)
        } finally { (Shortcuts.custom - original.toSet()).forEach(Shortcuts::remove) }
        val ears = Ears(Phone(page = page), "noch ein bisschen bitte", "repeat")
        ears.memory.actions.moves.made(Act.Scroll(1, Direction.DOWN), page, page, listOf("vorher"), "r", quiet = true, again = false)
        ears.run()
        assertEquals(listOf<Act>(Act.Scroll(1, Direction.DOWN)), ears.phone.early)
        for ((who, said) in ears.heard) assertFalse("$who heard $said", marker in said)
        assertNotNull("The move can be made once more", ears.memory.actions.moves.on(page))
    }

    /** What [PhoneHands] knows after a shortcut is no page: PhoneService hands [PhoneHands.lastView] to the conversation. */
    @Test fun theHandsForgetThePageWithTheMove() {
        val hands = java.io.File("src/main/java/dev/airhand/phone/PhoneHands.kt").readText()
        val move = hands.substringAfter("override fun move(").substringBefore("override fun observe(")
        assertTrue(move, Regex("""finally \{[^}]*last = null""").containsMatchIn(move))
        val begun = hands.substringAfter("if (begun) {").substringBefore("return null")
        assertTrue(begun, "last = null" in begun)
    }

    /** A type of its own is what keeps the page in. Whoever opens it up has to come past this. */
    @Test fun aReadPageGivesNothingAway() {
        for (type in listOf(ReadPage::class.java, Moved::class.java)) {
            assertTrue(type.simpleName, type.declaredFields.all { java.lang.reflect.Modifier.isPrivate(it.modifiers) || java.lang.reflect.Modifier.isStatic(it.modifiers) })
            assertTrue(type.simpleName, type.declaredMethods.none { java.lang.reflect.Modifier.isPublic(it.modifiers) && it.returnType in listOf(ScreenView::class.java, ScreenItem::class.java, List::class.java, Done::class.java) })
        }
        assertFalse("Hello" in ReadPage(read).toString())
        assertEquals(setOf("step", "own", "quick"), ReadPage.Move::class.java.declaredFields.map { it.name }.toSet())
    }

    /** As DirectHands sets the volume during a call whose voice holds the apps back: the step is made, and the answer is a refusal that says so.
     * [short]: with the short way. Without it every look waits for its picture, as in 4.16.4. */
    private inner class Loudness(short: Boolean) {
        val heard = mutableListOf(80)
        private val set = { act: Act, _: ScreenView ->
            val was = heard.last()
            val now = VolumeLevel.target((act as Act.Control).value, was, 0, 150)
            heard += now
            val (done, words) = VolumeLevel.outcome("Media volume", act.value, was, now, now, 150)
            assertTrue(done)
            Done.Refused(VolumeLevel.unheard(words), untouched = true)
        }
        val phone = if (short) Phone(comes = set) else object : Phone(comes = set) {
            override fun observe(begins: (ReadPage) -> Boolean): ScreenView { Thread.sleep(200); return observe() }
        }
        fun louder() = apply { phone.ask("noch ein bisschen bitte", "volume_up") }
    }

    @Test fun reviewWithoutTheShortWayLouderInACallIsSetOnce() {
        val before = Loudness(short = false).louder()
        assertEquals(listOf(80, 110), before.heard)
        assertTrue(before.phone.past.single().single().result.contains("sounds no louder"))
    }

    @Test fun reviewLouderInACallIsSetOnce() {
        val now = Loudness(short = true).louder()
        assertEquals(1, now.phone.early.size)
        assertEquals(listOf(80, 110), now.heard)
        assertTrue(now.phone.past.single().single().result.contains("sounds no louder"))
    }

    /** Whatever a move reports, the phone makes it once: not again on the full look, also when more words come meanwhile. The planner
     * hears the phone's own reason. That nothing was done is said only of what was not set. */
    @Test fun aMoveIsMadeOnceWhateverItReports() {
        val otherwise = "Media volume is now 60% (90 of 150), which is not what was asked. Android did not take the value."
        val reports = listOf(Done.Refused(otherwise, untouched = false) to otherwise, Done.Refused("The flashlight is busy.", untouched = true) to "Not done. The flashlight is busy.",
            Done.Refused(Hands.CHANGED, untouched = true) to "Not done. The page changed just before.")
        for (move in listOf("volume_up", "bright_up", "flash_on")) for ((done, told) in reports) for (more in listOf(false, true)) {
            val phone = Phone(comes = { _, _ -> done })
            Ears(phone, "noch ein bisschen bitte", move) { loop -> if (more) loop.update("und dann noch etwas", replace = false) }.run()
            assertEquals("$move $told $more", 1, phone.acts.size)
            assertTrue("$move $more ${phone.past}", phone.past.first().first().result.let { if (more) it.startsWith("$told The owner said more meanwhile.") else it == told })
        }
        // Of a step on the page only a reason that names nothing is told.
        for ((reason, told) in listOf(PassingPanel.IN_WAY to "Not done. ${PassingPanel.IN_WAY}", "“Hello” is in the way." to "Not done. The phone did not take this step.")) {
            val phone = Phone(comes = { _, _ -> Done.Refused(reason, untouched = true) })
            phone.ask("Scroll down")
            assertEquals(told, phone.past.single().single().result)
        }
    }

    @Test fun aDarkPhoneOffersNothing() {
        val phone = Phone()
        var lit = true
        val hands = CallHands(phone) { lit }
        val wish = Wish("Go back", listOf("Go back"), app = true, whole = true, settled = true, quick = null, apps = phone.apps(), actions = SessionActions(), hands = hands)
        var found: Pair<ReadPage, ReadPage.Move>? = null
        fun look() = hands.observe { page -> page.move(wish)?.let { found = page to it }; found != null }
        assertNull(look())
        val (page, move) = checkNotNull(found)
        lit = false
        assertSame("Dark by the time it would run", Moved.NOT, hands.move(move, page))
        assertTrue(phone.acts.isEmpty())
        found = null
        assertEquals(true, look()?.dark)
        assertNull(found)
    }

    @Test fun theWaitForAPictureCanEndEarlyAndThePictureStillComes() {
        fun now() = System.nanoTime() / 1_000_000
        val layout = TaskFrames.Layout(100, 100, listOf(7 to listOf(0, 0, 100, 100)))
        var taken = 0
        val frames = TaskFrames(false, { true }, clock = ::now) { Thread.sleep(150); taken++; TaskFrames.Picture(byteArrayOf(1), intArrayOf(1)) }
        val began = now()
        assertNull(frames.await(layout, 0L, began + 2_000) { now() - began >= 40 })
        assertTrue("${now() - began}", now() - began < 130)
        assertNotNull(frames.await(layout, 0L, now() + 2_000) { false })
        assertEquals("The one that was on its way", 1, taken)
    }
}
