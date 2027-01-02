package dev.airhand.phone

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** The languages of the assistant as files: that none lacks anything, and that its own words do what Setup says of them. */
class LanguageTest {
    private val folder = java.io.File("src/main/resources/languages")
    private val files = folder.listFiles()!!.filter { it.extension == "json" }.associate { it.nameWithoutExtension to EngineJson.read(it.readText())!! }

    @After fun english() { Languages.now = Languages.english }

    private fun each(check: (Language) -> Unit) = Languages.all.forEach { Languages.now = it; check(it) }
    private fun other(check: (Language) -> Unit) = each { if (!it.isEnglish) check(it) }

    /** What a translator has to fill in, said by name. */
    @Test fun everyFileIsComplete() {
        assertEquals("A file that the app does not know", files.keys.sorted(), Languages.all.map { it.code }.sorted())
        val lines = files.getValue("en").keys
        for ((code, file) in files) {
            assertEquals("$code.json has other lines than en.json", lines, file.keys)
            for (key in listOf("name", "english", "speech", "sign_off")) assertTrue("$code.json: $key is empty", (file[key] as? String)?.isNotBlank() == true)
            for (key in listOf("stop", "stop_not", "goodbye", "goodbye_with", "secrets")) {
                val words = file[key] as? List<*>
                assertTrue("$code.json: $key needs words", !words.isNullOrEmpty() && words.all { it is String && it.split('|').all(String::isNotBlank) })
            }
            assertTrue("$code.json: announcements is true or false", file["announcements"] is Boolean)
            assertEquals("$code.json: phrases is the place for those of the built-in shortcuts, which nothing reads yet", emptyMap<String, Any>(), file["phrases"])
            assertEquals("$code.json: speech is a code such as vi-VN", code, java.util.Locale.forLanguageTag(file["speech"] as String).language)
        }
        assertEquals("Two languages with one name", files.size, Languages.all.map { it.name }.distinct().size)
        assertEquals("English", Languages.all.first().name)
    }

    @Test fun everyWordDoesWhatSetupSaysOfIt() = each { language ->
        val file = files.getValue(language.code)
        fun words(key: String) = (file.getValue(key) as List<*>).flatMap { (it as String).split('|') }
        for (word in words("stop")) {
            assertTrue("$language: $word", SpokenStop.alone("$word.") && LiveVoiceTurns.brake(word.uppercase()))
            assertTrue("$language: $word", SpokenStop.heard("Oh $word", "Sending a message to Mira."))
            assertFalse("$language: $word", Goodbye.closes(word))
            for (not in words("stop_not")) assertFalse("$language: $not $word", SpokenStop.alone("$not $word") || SpokenStop.heard("$not $word", "Sending a message to Mira."))
        }
        for (bye in words("goodbye")) {
            assertTrue("$language: $bye", Goodbye.closes("$bye.") && !SpokenStop.alone(bye))
            for (with in words("goodbye_with")) assertTrue("$language: $with, $bye", Goodbye.closes("$with, $bye!"))
            assertFalse("$language: $bye", Goodbye.closes("Maps $bye"))
            assertFalse("$language: “$bye”", Goodbye.closes("“$bye”"))
        }
    }

    @Test fun theEnglishWordsStayGoodEverywhere() = each {
        for (word in listOf("Stop", "stop.", "Cancel", "SpokenHand, stop")) assertTrue("$it: $word", SpokenStop.alone(word))
        for (word in listOf("Bye", "Goodbye.", "Okay, thanks, bye", "Hang up", "Stop. Bye.")) assertTrue("$it: $word", Goodbye.closes(word))
        assertFalse(SpokenStop.heard("don't stop", "Sending a message to Mira."))
    }

    @Test fun theSignOffEndsTheCallInEachLanguage() = each { language ->
        val last = language.signOff
        assertTrue("$language", LiveVoiceWire.isSignOff(last) && LiveVoiceWire.SIGN_OFF == Route.words(last))
        assertFalse("$language", LiveVoiceWire.isSignOff("$last Mira"))
        assertEquals("$language", 6, LiveVoiceWire.signOffBehind("Mira. $last"))
        assertNull("$language", LiveVoiceWire.signOffBehind("Mira $last"))
        // It is the voice's own, so the instructions have to ask for it.
        val told = Languages.now.told(Instructions.start(Instruction.Reader.VOICE))
        assertEquals("$language", 2, told.split("'$last'").size - 1)
        assertTrue("$language", "The owner speaks ${language.english}" in told && (language.isEnglish || "English" !in told && "Bye for now" !in told))
    }

    @Test fun withEnglishNothingIsPutInOtherWords() {
        val english = Languages.english
        for (said in listOf("Stop, please.", "  Café ", "Tạm biệt")) assertSame(said, english.plain(said))
        val rules = Instructions.start(Instruction.Reader.VOICE)
        assertSame(rules, english.told(rules))
        assertEquals("", english.line)
        assertEquals("bye for now", LiveVoiceWire.SIGN_OFF)
        assertEquals("en-US", english.speech)
        assertSame(english, Languages.stored(null))
        assertSame("A language that is gone", english, Languages.stored("xx"))
    }

    @Test fun thePlannerKnowsTheLanguageAndWhoHasTheLastTap() = each { language ->
        val rules = LineWire.instructions(Skills.now())
        assertEquals(!language.isEnglish, "The owner speaks ${language.english}." in rules)
        assertEquals(!language.announces, "the last tap is the owner's" in rules)
        assertFalse("{language}" in rules)
    }

    @Test fun outsideEnglishNoFixedWordsRunByThemselvesButTheOwnersOwnDo() = other { language ->
        for (said in listOf("scroll down", "go back", "go home", "pause the video")) assertFalse("$language: $said", Reflexes.quick(said))
        assertNull(Reflexes.appShortcut("open Maps"))
        assertNull(ShortcutIntent.classify("would you please swipe up"))
        assertNull(Reflexes.scrollOnly("scroll down"))
        // A switch in Setup holds for what the decision model recognizes, so the kinds themselves are not off.
        assertTrue(Shortcuts.off.isEmpty())
        try {
            assertNull(Shortcuts.add("Trượt nhé", Shortcuts.Action.SCROLL_DOWN))
            assertTrue(Reflexes.quick("Trượt nhé"))
            assertNotNull("It always stops", Shortcuts.refusal(language.stop.first(), Shortcuts.Action.HOME, ""))
        } finally { Shortcuts.remove(Shortcuts.custom) }
    }

    @Test fun theDecisionModelsMovesRunInAnotherLanguageToo() {
        val page = ScreenView("fixture.reader", "Reader", listOf(ScreenItem(1, "list", "", scrollable = true, area = listOf(0, 0, 1000, 1000))),
            window = "w1", frame = FrameStamp(1, intArrayOf(1))).pictured()
        fun choose(kind: String, said: String, app: String? = null) = LocalMoves.choose(kind, app, said, page, listOf("Maps"), LastMove(), true)
        val said = listOf(Triple("home", "về màn hình chính", Act.Home), Triple("zoom_in", "phóng to lên", Act.Zoom(ZoomDirection.IN)), Triple("scroll_down", "kéo xuống dưới", Act.Scroll(null, Direction.DOWN)))
        for ((kind, words, _) in said) assertEquals(words, "letters", choose(kind, words).why)
        other {
            for ((kind, words, act) in said) assertEquals(words, act, choose(kind, words).step?.act)
            assertEquals(Act.OpenApp("Maps"), choose(QuickChoice.OPEN, "mở Maps ra", "Maps").step?.act)
            try {
                Shortcuts.set(Shortcuts.Kind.SCROLL, false)
                assertEquals("A switch in Setup still counts", "off", choose("scroll_down", "kéo xuống dưới").why)
            } finally { Shortcuts.set(Shortcuts.Kind.SCROLL, true) }
        }
    }

    private class Phone(val screen: ScreenView) : Hands {
        val events = mutableListOf<String>()
        override val spokenFinal = inertSpeech { words, _ -> events += "said: $words" }
        override fun apps() = listOf("Chat")
        override fun observe() = screen
        override fun perform(act: Act, view: ScreenView): Done { events += "did"; return Done.Changed(screen) }
        fun step(step: Decision) = AgentExecutor(this, AccessWindow.agent({ 0L }) { true }).forRun("run", null).let { it to it.execute("Write to Mira", screen, apps(), step, listOf("Write to Mira")) }
    }
    private val chat = ScreenView("chat", "Chat", listOf(ScreenItem(1, "button", "Send", tappable = true), ScreenItem(2, "heading", "Mira", area = listOf(0, 20, 900, 90)),
        ScreenItem(3, "field", "See you at six", "Message", editable = true, area = listOf(0, 750, 950, 880)))).pictured()

    /** No announcement, so no final action of any kind. It is the one guard they all pass. */
    @Test fun withoutAnnouncementsTheLastTapIsTheOwners() = each { language ->
        val send = Phone(chat)
        val (_, tapped) = send.step(Decision(Act.Tap(1), "Sending", Effect.COMMIT))
        assertEquals("$language", if (language.announces) listOf("said: Sending a message to Mira. See you at six", "did") else emptyList<String>(), send.events)
        if (!language.announces) assertEquals(Done.Refused(SpokenFinal.LAST_TAP, untouched = true), tapped)
        val call = Phone(chat)
        val (executor, called) = call.step(Decision(Act.Request("android.intent.action.CALL", "tel:5550142", "", "", emptyList(), true), "Calling", Effect.COMMIT))
        assertEquals("$language", language.announces, "did" in call.events)
        // That one the planner can still prepare on the screen, so the request goes on.
        if (!language.announces) assertTrue("$called", executor.phoneRefused && called == Done.Refused(AgentExecutor.ON_SCREEN, untouched = true))
    }

    @Test fun aRequestEndsWithTheLastTapLeftAndSaysSo() = other { language ->
        if (language.announces) return@other
        val phone = Phone(chat)
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) = Decision(Act.Tap(1), "Sending", Effect.COMMIT)
        }
        val result = AgentLoop(brain, phone, permit).start("Write to Mira", "test")
        assertEquals(AgentState.COMMIT to SpokenFinal.LAST_TAP, result.state to result.summary)
        assertTrue("${phone.events}", phone.events.isEmpty())
    }
    private val permit = AccessWindow.agent({ 0L }) { true }

    private fun page(vararg parts: String, app: String = "fixture.app", dialog: Boolean = false) = ScreenView(app, "Fixture", parts.mapIndexed { i, part ->
        val (role, text) = part.split(':', limit = 2)
        val area = listOf(40, 60 + i * 90, 960, 140 + i * 90)
        if (role == "field") ScreenItem(i + 1, role, text.substringAfter('='), text.substringBefore('='), editable = true, tappable = true, area = area)
        else ScreenItem(i + 1, role, text, tappable = role != "text" && role != "heading", checked = if (role == "switch") false else null, area = area)
    }, dialog = dialog).pictured()

    /** Whether the phone carries out [act] on the control [name] of [page], with any effect the planner can give it. */
    private fun runs(page: ScreenView, name: String, effect: Effect, act: (ScreenItem) -> Act): Boolean {
        val phone = Phone(page)
        val done = phone.step(Decision(act(page.items.single { it.text == name || it.hint == name }), "Pressing", effect)).second
        assertTrue("$name $effect: $done", (done is Done.Changed) == ("did" in phone.events) && phone.events.none { it.startsWith("said") })
        return "did" in phone.events
    }
    private val presses = mapOf<String, (ScreenItem) -> Act>("tap" to { Act.Tap(it.ref) }, "double" to { Act.Tap(it.ref, double = true) }, "hold" to { Act.LongPress(it.ref) },
        "spot" to { PassingPanel.centre(it.area).let { (x, y) -> Act.TapAt(x, y) } })

    /** A wrong effect of the planner sends nothing: the button itself says what it is. */
    @Test fun aFinalButtonIsTheOwnersWhateverEffectThePlannerGaveIt() = each { language ->
        val pages = listOf(page("field:Text message=See you at six", "button:Send") to "Send", page("heading:New post", "button:Post") to "Post", page("text:Total 49.00 dollars", "button:Place your order") to "Place your order",
            page("text:49.00 dollars", "button:Buy now") to "Buy now", page("heading:Photo", "button:Delete") to "Delete", page("heading:Mira", "button:Call") to "Call", page("text:Total $49.00", "button:Confirm") to "Confirm",
            page("text:Delete this photo?", "button:Cancel", "button:OK", dialog = true) to "OK")
        for ((page, name) in pages) for (effect in listOf(Effect.NONE, Effect.CHANGE)) for ((way, act) in presses)
            assertEquals("$language $way $name $effect", language.announces, runs(page, name, effect, act))
        val chat = page("heading:Mira", "field:Text message=")
        for (effect in listOf(Effect.NONE, Effect.CHANGE)) {
            assertEquals("$language Enter $effect", language.announces, runs(chat, "Text message", effect) { Act.Type(it.ref, "See you at six", submit = true) })
            assertTrue("$language words alone", runs(chat, "Text message", effect) { Act.Type(it.ref, "See you at six") })
        }
    }

    @Test fun whatLeadsOnOrCanBeTakenBackStillRunsInEachLanguage() = each { language ->
        val pages = listOf(page("heading:Display", "switch:Dark mode", "switch:Adaptive brightness"), page("heading:App notifications", "switch:Allow notifications"), page("row:Connections", "row:Sounds", "row:Display", "row:Wallpaper"),
            page("button:Chrome", "button:Maps", "button:Messages", "button:YouTube", "button:Clock", "button:Phone"), page("row:Mira · See you on Monday · 2 h", "row:Ben · Lunch? · 5 min"), page("heading:Post", "button:Like", "button:Reply"),
            page("text:49.00 dollars", "button:Add to cart", "button:Filters", "button:Compare"), page("text:Welcome", "button:Continue", "button:Next"), page("heading:Mira", "button:Message", "button:Voice message"), page("heading:Edit event", "button:Save", "button:Done", "button:Apply", "button:Close"),
            page("text:Select time", "button:6", "button:30", "button:AM", "button:OK", "button:Cancel", dialog = true), page("text:Select date", "button:14", "button:Next month", "button:OK", dialog = true))
        for (page in pages) for (item in page.items.filter { it.tappable }) for ((way, act) in presses) if (way == "tap" || way == "spot")
            assertTrue("$language $way ${item.text}", runs(page, item.text, Effect.NONE, act))
        // Enter in a search stays a search.
        for (hint in listOf("Search", "Search here", "Search or type web address")) assertTrue("$language $hint", runs(page("field:$hint=", "button:Filters"), hint, Effect.NONE) { Act.Type(it.ref, "libraries", submit = true) })
    }

    private fun asked(vararg steps: Decision): Pair<AgentResult, Phone> {
        val phone = Phone(chat)
        var n = 0
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
                if (n > 0) told += history.last().result
                return steps[minOf(n++, steps.lastIndex)]
            }
        }
        return AgentLoop(brain, phone, AccessWindow.agent({ 0L }) { true }).start("Write to Mira", "test") to phone
    }
    private val told = mutableListOf<String>()

    @Test fun aPlainTapOnSendEndsWithTheLastTapLeftToo() = other { language ->
        if (language.announces) return@other
        for (effect in Effect.entries) {
            val (result, phone) = asked(Decision(Act.Tap(1), "Sending", effect))
            assertEquals("$effect", AgentState.COMMIT to SpokenFinal.LAST_TAP, result.state to result.summary)
            assertTrue("$effect ${phone.events}", phone.events.isEmpty())
        }
    }

    /** It is ready only once the words stand there. Until then the planner hears what to do, and the owner never does. */
    @Test fun wordsThatEnterWouldSendAreWrittenFirst() = other { language ->
        if (language.announces) return@other
        val enter = Decision(Act.Type(3, "See you at seven", submit = true), "Sending", Effect.COMMIT)
        val ready = Decision(Act.Finish("The message is ready. Tap Send.", ""), "Answering")
        for (effect in Effect.entries) {
            told.clear()
            val (result, phone) = asked(enter.copy(effect = effect), enter.copy(act = Act.Type(3, "See you at seven"), effect = Effect.NONE), ready)
            assertTrue("$effect $told", "without submit" in told.first())
            assertEquals("$effect", listOf("did"), phone.events)
            assertEquals("$effect", "The message is ready. Tap Send.", result.summary)
        }
        val call = Decision(Act.Request("android.intent.action.CALL", "tel:5550142", "", "", emptyList(), true), "Calling", Effect.COMMIT)
        for (first in listOf(enter, call)) for (next in listOf(ready, first)) {
            val (result, phone) = asked(first, next)
            assertTrue("${phone.events}", phone.events.isEmpty())
            assertEquals("I haven’t done that. The last tap is yours.", result.summary)
        }
    }

    @Test fun whoDoesItDecidesWhetherItIsACommand() {
        Languages.now = Languages.stored("vi")
        for (said in listOf("Anh cúp máy rồi", "Chị dừng rồi.", "Anh thôi", "Em dừng lại", "Bạn tạm biệt")) assertFalse(said, SpokenStop.alone(said) || Goodbye.closes(said))
        for (said in listOf("Cảm ơn em, tạm biệt", "Cảm ơn bạn nhé, tạm biệt.", "Cảm ơn anh nhé, tạm biệt anh.", "Cám ơn chị nhiều nhé. Tạm biệt chị ạ.", "Dạ, tạm biệt", "Tạm biệt em nhé")) assertTrue(said, Goodbye.closes(said))
        for (said in listOf("Dừng lại đi", "Dừng lại nhé", "Thôi.")) assertTrue(said, SpokenStop.alone(said))
    }

    @Test fun setupShowsTheRulesThatAreInUse() = each { language ->
        val shown = Instructions.of(Instruction.Reader.PLANNER).filter(language::uses)
        assertEquals("$language", !language.isEnglish, shown.any { it.name == "planner-language" })
        assertEquals("$language", !language.announces, shown.any { it.name == "planner-last-tap" })
        assertEquals("$language", Instructions.of(Instruction.Reader.PLANNER).size - 2 + language.line.count { it == '\n' }, shown.size)
        for (one in shown.filter { it.name.startsWith("planner-") }) assertTrue("$language $one", language.english in language.read(one) && language.read(one) in language.line)
        assertTrue(Instructions.all.filter(language::uses).none { "{language}" in language.read(it) })
        assertEquals(Instructions.of(Instruction.Reader.VOICE).size, Instructions.of(Instruction.Reader.VOICE).count(language::uses))
    }

    /** Every place where Android writes down what somebody says. */
    @Test fun allOfAndroidsRecognitionUsesTheChosenLanguage() {
        val asks = java.io.File("src/main/java").walk().filter { it.extension == "kt" && "ACTION_RECOGNIZE_SPEECH" in it.readText() }.toList()
        assertTrue(asks.size >= 2)
        for (file in asks) assertTrue(file.name, "RecognizerIntent.EXTRA_LANGUAGE, Languages.now.speech" in file.readText())
    }

    private val sealer = object : Sealer {
        override fun seal(plain: ByteArray) = plain
        override fun open(sealed: ByteArray) = sealed
    }
    private fun memory(check: (MemoryConversation, PersonalMemory) -> Unit) {
        val folder = java.nio.file.Files.createTempDirectory("memory").toFile()
        try { PersonalMemory(java.io.File(folder, "facts"), sealer, { true }) { emptyList() }.let { check(MemoryConversation(it), it) } } finally { folder.deleteRecursively() }
    }
    private fun MemoryConversation.byPlanner(kind: String, value: String) = rememberFromTask(Act.Remember(kind, value, value), current = { true })

    /** Wherever Memory looks for the English words that name a secret: a home, a name without a contact, a corrected one, and an import. */
    @Test fun whatNamesASecretStaysOutOfMemoryAsItDoesInEnglish() = each { language ->
        val own = (files.getValue(language.code).getValue("secrets") as List<*>).flatMap { (it as String).split('|') }
        for (word in own + (files.getValue("en").getValue("secrets") as List<*>).map { it as String }) memory { memory, book ->
            for (said in listOf("Birch Lane 9, $word 4417", "${word.uppercase()}: 4417")) {
                for (kind in listOf("home", "work")) assertEquals("$language $kind: $said", MemoryRefusal.UNSAFE, memory.byPlanner(kind, said).why)
                for (kind in listOf("fact", "preference", "instruction", "home")) assertNull("$language $kind: $said", memory.imported(PersonalFact(kind, said)))
            }
            assertNull("$language: $word", memory.byPlanner("wife", word).saved)
            val home = checkNotNull(memory.byPlanner("home", "Birch Lane 9").saved)
            assertNotEquals("$language: $word", "home", memory.edit(home, "My home is Birch Lane 9, $word 4417").saved?.key)
            assertEquals(1, book.list().size)
        }
    }

    @Test fun harmlessFactsAreStillSavedInEachLanguage() = each { language ->
        memory { memory, _ ->
            for (place in listOf("12 Hàng Bông, Hà Nội", "45/3 Lê Lợi", "12 Pin Oak Road")) for (kind in listOf("home", "work")) assertNotNull("$language: $place", memory.byPlanner(kind, place).saved)
            for (name in listOf("Nguyễn Thị Mai", "Bảo Mật", "Thẻ")) assertNotNull("$language: $name", memory.byPlanner("sister", name).saved)
            for (fact in listOf("Thẻ thư viện của mình ở ngăn bàn", "Mình thích cà phê sữa đá", "Pin dự phòng nằm trong ba lô", "Xe của mình đỗ ở tầng 3", "My library card is in the desk")) {
                assertNotNull("$language: $fact", memory.byPlanner("fact", fact).saved)
                assertNotNull("$language: $fact", memory.imported(PersonalFact("fact", fact)))
            }
        }
    }

    /** A made-up language that is written without spaces and with its own full stop: nothing of it is in the code. */
    @Test fun aLanguageIsOnlyItsFile() {
        Languages.now = Language("zz", mapOf("name" to "Zz", "english" to "Zzish", "speech" to "zz-ZZ", "sign_off" to "再会了。", "stop" to listOf("停下|停止"), "stop_not" to listOf("别"),
            "goodbye" to listOf("再见"), "goodbye_with" to listOf("谢谢"), "secrets" to listOf("密码"), "announcements" to true))
        assertTrue(SpokenStop.alone("停止。") && SpokenStop.alone("停下！"))
        assertTrue(Goodbye.closes("谢谢，再见。"))
        assertFalse(Goodbye.closes("跟她说再见"))
        assertTrue(LiveVoiceWire.isSignOff("再会了。"))
        assertTrue(Languages.now.namesSecret("我的密码是1234") && !Languages.now.namesSecret("我住在河边"))
        assertFalse("It can announce", "last tap" in Languages.now.line)
    }

    @Test fun theSpeechPackIsFoundByItsCode() {
        fun state(installed: String = "", pending: String = "", supported: String = "") = SpeechPack.of("vi-VN", listOf(installed), listOf(pending), listOf(supported))
        assertEquals(SpeechPack.State.THERE, state(installed = "vi-VN", supported = "vi-VN"))
        assertEquals(SpeechPack.State.COMING, state(pending = "vi_VN", supported = "vi-VN"))
        assertEquals(SpeechPack.State.MISSING, state(installed = "en-US", supported = "vi-VN"))
        assertEquals(SpeechPack.State.NONE, state(installed = "en-US"))
    }
}
