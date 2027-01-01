package dev.airhand.phone

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** The small online model beside the planner: what it is asked, what counts of its answer, and that everything goes on as without it. */
class QuickChoiceTest {
    @get:Rule val pictures: org.junit.rules.TestRule = PicturesOn()
    private fun skill(name: String) = checkNotNull(Skills.named(name)) { name }
    private val late = listOf("choosing", "answer", "shopping", "drawing")
    private fun reply(move: String = "none", sure: Double = 0.99, vararg needs: Pair<String, Double>, model: QuickModel = QuickModel.LUNA, map: String? = null, mapSure: Double = 0.95) = quickReply(move, sure, model = model, needs = needs.toList(), map = map, mapSure = mapSure)

    // ---- The question and the answer

    @Test fun itIsAskedForEachSkillThatIsNotAheadOnceForAllMapsAndOnceForAMove() {
        val facts = QuickChoice.facts("Find me a kettle", "Fir Shop", null)
        fun body(model: QuickModel, move: Boolean = true) = QuickChoice.body(facts, QuickChoice.open(Skills.now(), dark = false), AppMaps.all, move, listOf("Maps", "Lab Trips"), model)
        // Each question by its name, with its kind, its words and its choices.
        val luna = (body(QuickModel.LUNA)["questions"] as List<*>).map { it as Map<*, *> }.associate { q ->
            q["name"] to listOf(q["type"], q["instructions"], (q["choices"] as? List<*>)?.associate { (it as Map<*, *>)["value"] to it["description"] }) }
        val gemini = (body(QuickModel.GEMINI)["questions"] as Map<*, *>).mapValues { (_, it) -> (it as Map<*, *>).let { q -> listOf(if (q["type"] == "noul") "predicate" else q["type"], q["instructions"], q["criteria"]) } }
        assertEquals("The same words for both", luna, gemini)
        assertEquals((late + "map" + "move").toSet(), luna.keys)
        for (name in late) assertTrue(name, skill(name).needed in (luna.getValue(name)[1] as String))
        assertEquals(mapOf("app Amazon Shopping" to "Amazon or Amazon Shopping", "app Play Store" to "Google Play or Play Store", "none" to "everything else"), luna.getValue("map")[2])
        // One question for the move: each simple one, each app of the phone, or none.
        val choices = luna.getValue("move")[2] as Map<*, *>
        assertEquals((QuickChoice.moveNames + "open Maps" + "open Lab Trips").toSet(), choices.keys)
        assertEquals("open the app Maps of this phone or switch to it, and nothing more", choices["open Maps"])
        assertFalse(QuickChoice.OPEN in choices)
        // The request, the title of the app in front and the last move, and nothing else.
        assertEquals("gpt-6-luna" to "gemini-decision-2", body(QuickModel.LUNA)["model"] to body(QuickModel.GEMINI)["model"])
        for (model in QuickModel.entries) {
            assertEquals(setOf("model", "input", "questions"), body(model).keys)
            assertFalse("Only with a move", "Lab Trips" in EngineJson.write(body(model, move = false)))
        }
        val data = (((body(QuickModel.LUNA)["input"] as List<*>).single() as Map<*, *>)["content"] as List<*>).single() as Map<*, *>
        assertEquals(mapOf("request" to "Find me a kettle", "front_app" to "Fir Shop", "last_move" to null), data["data"])
        assertEquals("""{"request":"Find me a kettle","front_app":"Fir Shop","last_move":null}""", body(QuickModel.GEMINI)["input"])
        // One the owner moved is asked about as well, and one that is ahead is not.
        assertEquals(late.toSet() + "memory", QuickChoice.open(SkillSet(Skills.now().ahead - skill("memory")), dark = false).map { it.name }.toSet())
        assertEquals(emptyList<Skill>(), QuickChoice.open(SkillSet(Skills.all.toSet()), dark = false))
        assertEquals("Only what works there", setOf("chat", "choosing", "pictures", "answer", "shopping"), QuickChoice.open(SkillSet.NONE, dark = true).map { it.name }.toSet())
    }

    /** Google refuses the whole request for one name that is no answer, or for one answer too many. */
    @Test fun everyListOfAppsMakesAQuestion() {
        assertEquals(listOf("Maps", "none", "open"), QuickChoice.offered(listOf("Maps", " Maps", "Maps ", "Ma\nps", "", "Maps", "none", "open"), "open maps"))
        val many = (1..400).map { "Lab $it" } + "Zebra Notes"
        val offered = QuickChoice.offered(many, "bring up zebra notes")
        assertEquals(255, offered.size + QuickChoice.moveNames.size)
        assertTrue("Zebra Notes" in offered)
        assertEquals("An app may be called like a move", "open_app" to "home",
            QuickChoice.read(quickReply("", app = "home"), emptyList(), emptyList(), true, listOf("home")).let { it.usable to it.app })
    }

    @Test fun whatWakesItBeforeTheOwnerSpeaksHoldsNothingOfTheirs() {
        for (model in QuickModel.entries) {
            val ready = QuickChoice.ready(Skills.now(), model)
            // The questions of a real request, but for the maps, and of the apps only one that every phone has.
            val real = QuickChoice.body(QuickChoice.facts("Ready", "", null), QuickChoice.open(Skills.now(), dark = false), emptyList(), true, listOf("Settings"), model)
            assertEquals(EngineJson.write(real), EngineJson.write(ready))
            assertTrue("{\"request\":\"Ready\",\"front_app\":\"\",\"last_move\":null}" in EngineJson.write(ready["input"]).replace("\\\"", "\""))
        }
    }

    @Test fun everyMoveItCanChooseIsOneThePhoneKnows() {
        val home = ScreenView("app", "Home", emptyList())
        for (kind in QuickChoice.moveNames - "none") {
            val why = LocalMoves.choose(kind, null, "scroll", home, emptyList(), LastMove(), true).why
            if (kind.startsWith("settings:")) assertNotNull(kind, SettingsPage.find(kind.substringAfter(':')))
            else if (kind !in setOf("repeat", "next", "previous")) assertNotEquals(kind, "nothing", why)
        }
    }

    @Test fun onlyASureAnswerToWhatWasAskedCounts() {
        for ((model, limit) in listOf(QuickModel.LUNA to 0.85, QuickModel.GEMINI to 0.7)) {
            fun read(reply: Map<String, Any?>, move: Boolean = true) = QuickChoice.read(reply, late.map(::skill), emptyList(), move, listOf("Maps", "Lab Trips"), model)
            fun move(name: String, sure: Double = 0.99, app: String? = null) = read(quickReply(name, sure, app, model))
            val good = read(reply("scroll_down", limit, "shopping" to 0.5, "answer" to 0.49, "memory" to 1.0, model = model))
            assertEquals("scroll_down", good.usable)
            assertEquals(mapOf("choosing" to 0.0, "answer" to 0.49, "shopping" to 0.5, "drawing" to 0.0), good.sure)
            // One limit for every move, and for opening an app.
            for (name in QuickChoice.moveNames - "none") assertEquals(name to null, move(name, limit).usable to move(name, limit - 0.01).usable)
            assertEquals("open_app" to "Maps", move("", limit, "Maps").let { it.usable to it.app })
            assertNull(move("", limit - 0.01, "Maps").usable)
            assertNull("Not on this phone", move("", app = "Lab Trains").usable)
            // What stays with the planner is not among its choices.
            for (kind in listOf("none", "open_app", "tap", "volume_set", "bright_set", "nth:1", "pay", "Maps", "")) assertNull(kind, move(kind).usable)
            assertNull("It was not asked", read(quickReply("home", model = model), move = false).usable)
            assertNull(move("home", 7.0).usable)
            assertNull("Refused", read(mapOf("answers" to if (model == QuickModel.LUNA) listOf(mapOf("type" to "refusal", "name" to "move")) else emptyMap<String, Any>())).usable)
            assertTrue(runCatching { read(emptyMap()) }.isFailure)
            val other = QuickModel.entries.single { it != model }
            assertTrue("The other company's form", runCatching { read(quickReply("home", model = other)) }.isFailure)
        }
    }

    // ---- The planner's first question

    private fun choices(ask: (Map<String, Any?>) -> Map<String, Any?>, moves: Boolean = true, skills: List<Skill> = late.map(::skill), maps: List<AppMap> = AppMaps.all) =
        QuickChoice(skills, { maps }, moves, { listOf("Maps", "Lab") }) { body, _ -> ask(body) }
    private val permit = AccessWindow.agent({ 0L }) { true }
    private fun answered(reply: Map<String, Any?>, maps: List<AppMap> = AppMaps.all): QuickChoice.Asked {
        val done = CountDownLatch(1)
        val go = CountDownLatch(1)
        val asked = checkNotNull(choices({ go.await(); reply }, maps = maps).begin("Find me a kettle", { "Home" }, null, true, permit.child()))
        asked.arrived = done::countDown
        go.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        return asked
    }

    private inner class Link : ModelLink {
        override val lastReceived = 0L
        val packets = mutableListOf<Map<String, Any?>>()
        private val waiting = ArrayDeque<String>()
        override fun connect() = Unit
        override fun ping() = Unit
        override fun close() = Unit
        override fun send(text: String) {
            packets += checkNotNull(EngineJson.read(text))
            val answer = ScreenJson.quote("""{"steps":[{"note":"Working","effect":"NONE","act":{"op":"Wait"}}],"notes":""}""")
            waiting += """{"type":"response.output_text.delta","delta":$answer}"""
            waiting += """{"type":"response.completed","response":{"id":"resp_${packets.size}","status":"completed","model":"m","service_tier":"ultrafast",
                "usage":{"input_tokens":100,"output_tokens":20,"input_tokens_details":{"cached_tokens":0,"cache_write_tokens":0}},
                "output":[{"type":"message","content":[{"type":"output_text","text":$answer}]}]}}"""
        }
        override fun receive(): String = waiting.removeFirst()
    }
    private fun first(asked: QuickChoice.Asked?, view: ScreenView = ScreenView("app", "Home", emptyList(), image = "A".toByteArray(), id = 1), apps: List<String> = listOf("Amazon Shopping")): List<String> {
        val link = Link()
        val line = PlannerLine(OpenAiProfile.SOL_LOW_ULTRAFAST, { false }, { "image/jpeg" }, { 0L }, { _, _ -> {} }) { link }.Request()
        val progress = object : BrainProgress by BrainProgress.Silent { override fun needs() = asked?.needs() }
        val done = listOf(Turn(Decision(Act.Wait, "Working"), "Nothing changed."))
        line.next("Do it", view, emptyList(), apps, permit, "run", progress)
        line.next("Do it", view, done, apps, permit, "run", progress)
        return link.packets.map(EngineJson::write)
    }

    @Test fun reviewExtraWordsDoNotReviveAMapRuledOutForEarlierWords() {
        val before = AppMaps.testMaps
        AppMaps.testMaps = listOf(AppMap.of(OwnMap.read("Fir Shop", "lab.fir", "Fir", 0, "", "HOME")))
        try {
            val link = Link()
            val request = PlannerLine(OpenAiProfile.SOL_LOW_ULTRAFAST, { false }, { "image/jpeg" }, { 0L }, { _, _ -> {} }) { link }.Request()
            val home = ScreenView("home", "Home", emptyList(), image = byteArrayOf(1), id = 1)
            val first = "How tall is a fir tree"
            val more = "In a wet climate"
            val choice = answered(reply(map = "none"), AppMaps.known)
            fun ask(vararg words: String): String {
                val progress = object : BrainProgress by BrainProgress.Silent {
                    override val said = words.toList()
                    override fun needs() = choice.needs()
                }
                request.next(words.joinToString(" "), home, emptyList(), listOf("Fir Shop"), permit, "one", progress)
                return EngineJson.write(link.packets.last())
            }
            assertFalse("Map of the app “Fir Shop”" in ask(first))
            assertFalse("Map of the app “Fir Shop”" in ask(first, more))
            // Added words that name the app themselves bring it.
            assertTrue("Map of the app “Fir Shop”" in ask(first, more, "Look in Fir Shop"))
        } finally { AppMaps.testMaps = before }
    }

    @Test fun whatIsInOpensItsSkillsAndMapsWithTheFirstQuestion() {
        val shopping = EngineJson.write(skill("shopping").text).drop(1).take(80)
        val map = "Map of the app “Amazon Shopping”"
        val packets = first(answered(reply("none", 0.9, "shopping" to 0.7, "choosing" to 0.3, map = "Amazon Shopping", mapSure = 0.6)))
        assertTrue(shopping in packets[0] && map in packets[0])
        assertFalse(EngineJson.write(skill("choosing").text).drop(1).take(80) in packets[0])
        assertTrue("open_skills" in packets[0])
        assertFalse("Once", shopping in packets[1] || map in packets[1])
        assertFalse("The phone does not have it", map in first(answered(reply("none", 0.9, map = "Amazon Shopping")), apps = listOf("Maps"))[0])
        assertFalse("Unsure", map in first(answered(reply("none", 0.9, map = "Amazon Shopping", mapSure = 0.49)))[0])
    }

    /** Those the owner made on the phone all have one name in the log. Each is an answer of its own and opened alone. */
    @Test fun theMapsTheOwnerMadeAreAmongThem() {
        fun own(app: String, title: String, called: String) = OwnMap.read(title, app, called, 0, "", "HOME\nOn top: “$title things”.")
        val shelf = AppMapBook.Shelf(listOf(own("com.example.fir", "Fir Shop", "Fir"), own("com.example.oak", "Oak Bank", "")), AppMaps.all.map { it.name }.toSet())
        val before = AppMaps.shelf
        AppMaps.shelf = { shelf }
        try {
            assertEquals(2, AppMaps.known.size)
            val body = QuickChoice.body(QuickChoice.facts("Is my parcel from the fir people there?", "Home", null), emptyList(), AppMaps.known, false)
            val questions = (body["questions"] as List<*>).map { it as Map<*, *> }
            assertEquals("map", questions.single()["name"])
            assertEquals(listOf("app Fir Shop" to "Fir or Fir Shop", "app Oak Bank" to "Oak Bank", "none" to "everything else"),
                (questions.single()["choices"] as List<*>).map { (it as Map<*, *>)["value"] to it["description"] })
            assertFalse("Only what people call it", "things" in EngineJson.write(body) || "com.example" in EngineJson.write(body))
            val packets = first(answered(reply("none", 0.9, map = "Fir Shop"), AppMaps.known), apps = listOf("Fir Shop", "Oak Bank"))
            assertTrue("Map of the app “Fir Shop”" in packets[0])
            assertFalse("Map of the app “Oak Bank”" in packets[0])
        } finally { AppMaps.shelf = before }
    }

    /** With a question for each map the answer came later the more there were, and it was yes for apps nobody had named. */
    @Test fun moreMapsAreMoreAnswersAndNeverMoreQuestions() {
        fun maps(count: Int) = (1..count).map { AppMap.of(OwnMap.read("Lab $it", "lab.app$it", "Lab $it", 0, "", "HOME")) }
        for (model in QuickModel.entries) {
            fun body(count: Int) = QuickChoice.body(QuickChoice.facts("Open Lab 7", "Home", null), late.map(::skill), maps(count), true, listOf("Maps"), model)
            fun questions(count: Int) = body(count)["questions"].let { (it as? Map<*, *>)?.size ?: (it as List<*>).size }
            assertEquals(listOf(late.size + 1, late.size + 2, late.size + 2, late.size + 2), listOf(0, 1, 20, 200).map(::questions))
            val each = (EngineJson.write(body(40)).length - EngineJson.write(body(20)).length) / 20
            assertTrue("$each characters for one more map", each < 60)
            fun read(map: String?, sure: Double = 0.95) = QuickChoice.read(quickReply("none", model = model, map = map, mapSure = sure), emptyList(), maps(20), true, model = model)
            assertEquals("Lab 7" to false, read("Lab 7").let { it.map?.title to it.noMap })
            assertEquals("It names none", null to true, read("none").let { it.map to it.noMap })
            assertEquals(null to true, read("none", model.sure).let { it.map to it.noMap })
            for (unsure in listOf(read("Lab 7", 0.49), read("none", model.sure - 0.01), read("Lab 21"), read(null))) assertEquals(null to false, unsure.map to unsure.noMap)
        }
        // Google refuses the whole request for such a name.
        val odd = AppMap.of(OwnMap.read("Lab ", "lab.odd", "Lab ", 0, "", "HOME"))
        assertFalse("app Lab " in EngineJson.write(QuickChoice.body(QuickChoice.facts("Go", "Home", null), emptyList(), listOf(odd), false)))
    }

    @Test fun aQuestionWithoutAnAnswerIsTheOneOfToday() {
        val today = first(null)
        val never = CountDownLatch(1)
        val waiting = checkNotNull(choices({ never.await(); reply() }).begin("Find me a kettle", { "Home" }, null, true, permit.child()))
        fun plain(packets: List<String>) = packets.map { it.replace(Regex("\\d{4}-\\d\\d-\\d\\dT?[^\"\\\\]*"), "") }
        assertEquals("On its way", plain(today), plain(first(waiting)))
        assertEquals("Unsure", plain(today), plain(first(answered(reply("none", 0.9, "shopping" to 0.4)))))
        never.countDown()
    }

    @Test fun aScreenThatWentDarkKeepsOnlyWhatWorksThere() {
        val chosen = checkNotNull(QuickChoice(Skills.all, { AppMaps.all }, true) { _, _ -> emptyMap() }.Needs(QuickChoice.Answer(mapOf("shopping" to 0.6, "contacts" to 0.9), "none", 0.0, map = AppMaps.all.first())))
        assertEquals(listOf("contacts", "shopping"), chosen.skills(ScreenView("", "", emptyList())).map { it.name })
        assertEquals(listOf("shopping"), chosen.skills(CallScreen.view()).map { it.name })
        assertEquals(AppMaps.all.first(), chosen.map(ScreenView("", "", emptyList()), listOf("Amazon Shopping")))
        assertNull(chosen.map(CallScreen.view(), listOf("Amazon Shopping")))
    }

    // ---- In the loop

    private val list = ScreenItem(1, "list", "", scrollable = true, area = listOf(0, 0, 1000, 1000))
    private val plain = ScreenView("fixture.reader", "Lab", listOf(list, ScreenItem(2, "text", "Hello")), window = "w1", frame = FrameStamp(1, intArrayOf(1))).pictured()
    private inner class Run(val screen: ScreenView = plain, val quick: QuickChoice?, val refuses: Boolean = false,
                            val plan: Run.(BrainProgress, AccessWindow) -> Decision = { _, _ -> Decision(Act.Ask("Which one?"), "Checking") }) : Hands, Brain {
        val acts = java.util.Collections.synchronizedList(mutableListOf<Act>())
        val records = java.util.Collections.synchronizedList(mutableListOf<String>())
        @Volatile var plans = 0
        @Volatile var dropped = 0
        override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
        override fun apps() = listOf("Maps", "Lab")
        override fun observe() = screen
        override fun perform(act: Act, view: ScreenView): Done { acts += act; if (refuses) return Done.Refused("No", untouched = true); return Done.Changed(view.copy(items = view.items + ScreenItem(8, "text", "New"))) }
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) = error("streamed")
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String, progress: BrainProgress): Decision {
            plans++
            return plan(progress, permit)
        }
        private val permit = AccessWindow.agent({ 1L }) { true }
        lateinit var loop: AgentLoop
        fun start(words: String = "noch ein bisschen tiefer"): AgentResult {
            loop = AgentLoop(this, this, permit, onEvent = { records += it }, onDropped = { dropped++ }, quick = quick?.begin(words, listOf(words), { "Lab" }, LastMove(), permit.child()))
            return loop.start(AgentLoop.Request(words), "test")
        }
    }
    private val down = Act.Scroll(null, Direction.DOWN)
    /** Answers when it is told to. */
    private inner class Slow(val reply: Map<String, Any?>) {
        val go = CountDownLatch(1)
        @Volatile var body: Map<String, Any?>? = null
        val choice = choices({ body = it; go.await(5, TimeUnit.SECONDS); reply })
    }
    private fun Run.dropsOut(call: AccessWindow): Decision {
        val until = System.nanoTime() + 5_000_000_000
        while (call.active()) { check(System.nanoTime() < until) { "Not given up" }; Thread.sleep(1) }
        throw java.io.IOException("closed")
    }

    @Test fun aSureMoveIsMadeWhileThePlannerThinks() {
        for (model in QuickModel.entries) {
            val go = CountDownLatch(1)
            val choice = QuickChoice(emptyList(), { emptyList() }, true, { listOf("Maps", "Lab") }, model) { _, _ -> go.await(5, TimeUnit.SECONDS); quickReply("scroll_down", 0.86, model = model) }
            val run = Run(quick = choice) { _, call -> go.countDown(); dropsOut(call) }
            val result = run.start()
            assertEquals(AgentState.FINISH, result.state)
            assertEquals(listOf<Act>(down), run.acts)
            assertEquals(1, run.plans)
            assertEquals(1, run.dropped)
            assertTrue(run.records.toString(), "quick=scroll_down while_thinking=true" in run.records)
        }
    }

    /** The goal may hold Memory and more. What the owner said themselves comes beside it. */
    @Test fun thePlannerIsToldApartWhatTheOwnerSaid() {
        var said: List<String>? = null
        Run(quick = null) { progress, _ -> said = progress.said; Decision(Act.Ask("Which one?"), "Checking") }.start("Tell me what the lab is for")
        assertEquals(listOf("Tell me what the lab is for"), said)
    }

    /** Whoever comes first has the request alone, whatever the moment. */
    @Test fun thePlannerAndTheMoveNeverBothAct() {
        val random = java.util.Random(475)
        var moves = 0
        for (round in 1..400) {
            val slow = Slow(reply("scroll_down", 0.93))
            val pause = random.nextInt(300) * 1_000L
            val run = Run(quick = slow.choice) { progress, call ->
                if (plans > 1) return@Run Decision(Act.Ask("And now?"), "Checking")
                slow.go.countDown()
                java.util.concurrent.locks.LockSupport.parkNanos(pause)
                val step = Decision(Act.Home, "Going home")
                if (round % 2 == 0) progress.first(step)
                if (!call.active()) throw java.io.IOException("closed")
                step
            }
            run.start()
            assertEquals("round $round: ${run.acts}", 1, run.acts.size)
            if (run.acts.single() == down) moves++
        }
        println("quick choice race: $moves of 400 rounds went to the move")
        assertTrue("Both must happen: $moves", moves in 10..390)
    }

    @Test fun onceAStepOfThePlannerHasBegunOrItHasAnsweredTheMoveIsTooLate() {
        for (early in listOf(true, false)) {
            val slow = Slow(reply("scroll_down", 0.93))
            val run = Run(quick = slow.choice) { progress, _ ->
                if (plans > 1) { slow.go.countDown(); Thread.sleep(30); return@Run Decision(Act.Ask("And now?"), "Checking") }
                val step = Decision(Act.Home, "Going home")
                if (early) { progress.first(step); slow.go.countDown(); Thread.sleep(30) }
                step
            }
            assertEquals(AgentState.ASK, run.start().state)
            assertEquals(listOf<Act>(Act.Home), run.acts)
            assertEquals(0, run.dropped)
        }
    }

    @Test fun whatIsInBeforeThePlannerIsAskedNeedsNoQuestion() {
        fun early(reply: Map<String, Any?>): Run {
            val seen = CountDownLatch(1)
            val choice = QuickChoice(emptyList(), { emptyList() }, true, { listOf("Maps") }) { _, _ -> reply.also { seen.countDown() } }
            val run = Run(quick = null)
            // The page is looked at only after the answer is there.
            val hands = object : Hands by run { override fun observe(): ScreenView { seen.await(); Thread.sleep(50); return plain }; override fun observe(begins: (ReadPage) -> Boolean) = observe() }
            val words = "noch ein bisschen tiefer"
            val permit = AccessWindow.agent({ 1L }) { true }
            AgentLoop(run, hands, permit, quick = choice.begin(words, listOf(words), { "Lab" }, LastMove(), permit.child())).start(AgentLoop.Request(words), "test")
            return run
        }
        val run = early(reply("scroll_down", 0.9))
        assertEquals(listOf<Act>(down), run.acts)
        assertEquals(0, run.plans)
        assertEquals(listOf<Act>(Act.OpenApp("Maps")), early(quickReply("", app = "Maps")).acts)
        // Unsure, or sure of something that the checks refuse: the planner's.
        for (other in listOf(reply("home", 0.6), reply("zoom_in"))) early(other).let {
            assertTrue(it.acts.isEmpty())
            assertEquals(1, it.plans)
        }
    }

    /** Each way back to today: the planner has the request, and nothing was done before it. */
    @Test fun everythingElseIsThePlannersAsToday() {
        fun planned(why: String, reply: Map<String, Any?>? = reply("scroll_down", 0.93), screen: ScreenView = plain,
                    words: String = "noch ein bisschen tiefer", on: Boolean = true) {
            val slow = choices({ reply ?: throw java.io.IOException("no network") })
            val run = Run(screen, slow.takeIf { on }) { _, _ -> Thread.sleep(40); Decision(Act.Ask("Which one?"), "Checking") }
            assertEquals(why, AgentState.ASK, run.start(words).state)
            assertEquals(why, 1, run.plans)
            assertTrue(why, run.acts.isEmpty())
            assertEquals(why, 0, run.dropped)
        }
        // The same request with nothing in its way.
        Run(quick = choices({ reply("scroll_down", 0.93) })) { _, call -> dropsOut(call) }.let { it.start(); assertEquals(listOf<Act>(down), it.acts) }
        planned("switched off, no key or a private request", on = false)
        planned("no network", reply = null)
        planned("refused", reply = mapOf("error" to "no"))
        planned("unsure", reply = reply("scroll_down", 0.84))
        planned("no move", reply = reply("none"))
        planned("no app of this phone", reply = reply("open_app"))
        planned("an app that is gone by now", reply = quickReply("", app = "Lab Trips"))
        planned("a number is needed", reply = reply("volume_set"))
        planned("a page with something over it", screen = plain.copy(dialog = true))
        planned("letters the check of today refuses", words = "cuộn xuống chút nữa")
        planned("two lists beside each other", reply = reply("scroll_left"), words = "swipe right", screen = plain.copy(items = listOf(list.copy(axis = "horizontal", area = listOf(0, 0, 500, 1000)),
            list.copy(ref = 2, axis = "horizontal", area = listOf(500, 0, 1000, 1000)))))
        planned("the dark phone", screen = CallScreen.view())
    }

    @Test fun nothingWaitsForIt() {
        val never = Slow(reply("scroll_down"))
        val run = Run(quick = never.choice)
        val began = System.nanoTime()
        assertEquals(AgentState.ASK, run.start().state)
        assertTrue((System.nanoTime() - began) / 1_000_000 < 2_000)
        assertEquals(1, run.plans)
        never.go.countDown()
    }

    /** Found on the emulator: the volume could go no lower, the request went on to the planner, and the same move took it back again and again. */
    @Test fun aMoveThatDidNotRunIsNotTriedAgain() {
        for (thinking in listOf(true, false)) {
            val slow = Slow(reply("scroll_down", 0.93))
            if (!thinking) slow.go.countDown()
            val run = Run(quick = slow.choice, refuses = true) { _, call ->
                if (thinking && plans == 1) { slow.go.countDown(); dropsOut(call) } else { Thread.sleep(30); check(call.active()) { "taken again" }; Decision(Act.Ask("Which one?"), "Checking") }
            }
            if (!thinking) Thread.sleep(50)
            assertEquals(AgentState.ASK, run.start().state)
            assertEquals(1, run.acts.size)
            assertTrue("${run.plans}", run.plans <= 2)
            assertTrue("move=handed_over" in run.records)
        }
    }

    @Test fun nothingToChooseAsksNobody() {
        var asked = 0
        val choice = QuickChoice(emptyList(), { emptyList() }, false) { _, _ -> asked++; reply() }
        choice.begin("Find me a kettle", { "Home" }, null, true, permit.child())
        assertNull(choice.begin(" ", { "Home" }, null, true, permit.child()))
        Thread.sleep(50)
        assertEquals(0, asked)
    }

    @Test fun theFixedPatternsComeFirstAndKeepTheRequest() {
        val slow = Slow(reply("scroll_up", 1.0)).apply { go.countDown() }
        val run = Run(quick = slow.choice)
        assertEquals(AgentState.FINISH, run.start("scroll down").state)
        assertEquals(listOf<Act>(down), run.acts)
        assertEquals(0, run.plans)
    }

    @Test fun newWordsEndTheChanceOfAMove() {
        val slow = Slow(reply("scroll_down", 0.93))
        lateinit var run: Run
        run = Run(quick = slow.choice) { _, call ->
            if (plans == 1) { check(loop.update("no, the other list", replace = false)); slow.go.countDown(); Thread.sleep(40); check(call.active()) { "given up" } }
            Decision(Act.Ask("Which one?"), "Checking")
        }
        run.start()
        assertTrue(run.acts.toString(), run.acts.isEmpty())
    }

    @Test fun itHearsTheOwnersWordsTheAppAndTheLastMoveOnly() {
        val slow = Slow(reply())
        val session = SessionActions().apply { moves.made(down, plain, plain, listOf("go down"), "r0", quiet = true, again = false) }
        val goal = "und nochmal" + LocalMoves.EARLIER + "go down)"
        slow.go.countDown()
        slow.choice.begin(goal, listOf(goal), { "Lab" }, session.moves, permit.child())
        val until = System.nanoTime() + 2_000_000_000
        while (slow.body == null && System.nanoTime() < until) Thread.sleep(1)
        val said = EngineJson.write(slow.body!!["input"])
        assertTrue(said, "\"request\":\"und nochmal\"" in said && "\"front_app\":\"Lab\"" in said && "\"last_move\":\"Scroll DOWN\"" in said)
        assertFalse(said, "go down" in said)
        // Of the page and of what the phone holds nothing can reach it: nobody hands it over.
        assertEquals(setOf("request", "front_app", "last_move"), QuickChoice.facts("", "", null).keys)
    }

    @Test fun olderWordsGoAlongAsAFactOfTheirOwnAndChangeOnlyTheQuestionAboutTheMove() {
        fun body(before: List<SaidBefore>) = QuickModel.GEMINI.let { QuickChoice.body(QuickChoice.facts("Scroll down", "Lab", null, before), Skills.all.take(2), emptyList(), true, listOf("Maps"), it, true) }
        val (plain, more) = body(emptyList()) to body(listOf(SaidBefore("My tea is cold again", 7)))
        assertEquals(mapOf("request" to "Scroll down", "front_app" to "Lab", "last_move" to null), EngineJson.read(plain["input"] as String))
        assertEquals(listOf(mapOf("seconds" to 7L, "words" to "My tea is cold again")).toString(), EngineJson.read(more["input"] as String)!!["said_before"].toString())
        val (old, new) = listOf(plain, more).map { (it["questions"] as Map<*, *>) }
        assertEquals(old - "move", new - "move")
        assertFalse("said_before" in EngineJson.write(plain))
        assertTrue("said_before" in EngineJson.write(new["move"]))
    }
}
