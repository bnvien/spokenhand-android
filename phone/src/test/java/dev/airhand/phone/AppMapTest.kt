package dev.airhand.phone

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Maps of single apps: their files, when the planner gets one, and what is counted. */
class AppMapTest {
    @After fun back() { AppMaps.testMaps = emptyList(); AppMaps.shelf = { null } }
    private val fir = AppMap.read("fir", "title: Fir Shop\napp: lab.fir\ncalled: Fir\n\nRESULTS\nOpen: https://fir.example/s?k={words}\nThere: “Filters”.")
    private val oak = AppMap.read("oak", "title: Lab Oak\napp: lab.many/Lab Oak\n\nHOME: “Basket”.")
    private val apps = listOf("Clock", "Fir Shop", "Lab Oak")
    private fun view(app: String, name: String) = ScreenView(app, name, emptyList(), image = byteArrayOf(1), id = 1, thread = ThreadText(emptyList(), 0))

    @Test fun theFilesAreShortAndCarryNothingButTheApp() {
        for (map in AppMaps.all) {
            val sent = AppMaps.told(map)
            assertTrue("${map.name}: ${sent.length}", sent.length in 1_000..2_200)
            assertEquals(map.name, map.text.count { it == '“' }, map.text.count { it == '”' })
            // Neither a place on the screen nor a number of a row, and nothing about what protects the owner.
            assertFalse(map.name, Regex("(?i)\\bref\\b|thousandth|\\bx,|COMMIT|password|sign in").containsMatchIn(sent))
            assertFalse("The head is never sent", "note:" in sent || "ways:" in sent)
        }
        assertThrows(IllegalArgumentException::class.java) { AppMap.read("x", "title: X\n\nText") }
    }

    @Test fun aMapIsDueWhenItsAppIsNamedOrInFront() {
        AppMaps.testMaps = listOf(fir, oak)
        fun due(words: String, on: ScreenView = view("home", "Home"), has: List<String> = apps) = AppMaps.due(listOf(words), on, has).map { it.name }
        assertEquals(listOf("fir"), due("Such mir bei fir eine Lampe"))
        assertEquals(listOf("fir", "oak"), due("Compare it on Fir and in Lab Oak"))
        assertEquals("a word that only holds the name", emptyList<String>(), due("Confirm it with the firm"))
        assertEquals("an app the phone does not have", emptyList<String>(), due("Look on Fir", has = listOf("Clock")))
        assertEquals(listOf("fir"), due("What does it cost", view("lab.fir", "Fir")))
        assertEquals("another app of the same package", emptyList<String>(), due("What does it cost", view("lab.many", "Lab Elm")))
        assertEquals(listOf("oak"), due("What does it cost", view("lab.many", "Lab Oak")))
        assertEquals("the chat covers it", emptyList<String>(), due("What does it cost", view("lab.fir", "Fir").copy(chat = true)))
        assertEquals("oak" to "other", AppMaps.of(view("lab.many", "Lab Oak")) to AppMaps.of(view("lab.many", "Lab Elm")))
    }

    // ---- On the line

    private inner class Link : ModelLink {
        override val lastReceived = 0L
        val sent = mutableListOf<String>()
        private val waiting = ArrayDeque<String>()
        override fun connect() = Unit
        override fun ping() = Unit
        override fun close() = Unit
        override fun send(text: String) {
            sent += text
            val answer = """{"steps":[{"note":"Working","effect":"NONE","act":{"op":"Wait"}}],"notes":""}"""
            waiting += """{"type":"response.output_text.delta","delta":${ScreenJson.quote(answer)}}"""
            waiting += """{"type":"response.completed","response":{"id":"resp_${sent.size}","status":"completed","model":"m","service_tier":"ultrafast",
                "usage":{"input_tokens":1,"output_tokens":1,"input_tokens_details":{"cached_tokens":0,"cache_write_tokens":0}},
                "output":[{"type":"message","content":[{"type":"output_text","text":${ScreenJson.quote(answer)}}]}]}}"""
        }
        override fun receive(): String = waiting.removeFirstOrNull() ?: throw java.io.EOFException()
    }
    private val permit = AccessWindow.agent({ 0L }) { true }
    private class Said(vararg words: String, private val needs: QuickChoice.Needs? = null) : BrainProgress by BrainProgress.Silent {
        override val said = words.toList()
        override fun needs() = needs
    }

    @Test fun theMapGoesOnceARequestAsTheAppsOwnWords() {
        AppMaps.testMaps = listOf(fir, oak)
        val link = Link()
        val line = PlannerLine(OpenAiProfile.SOL_LOW_ULTRAFAST, { false }, { "image/jpeg" }, { 0L }, { _, _ -> {} }) { link }
        fun sent(brain: Brain, goal: String, on: ScreenView, run: String): String { brain.next(goal, on, emptyList(), apps, permit, run, Said(goal)); return link.sent.last() }
        val named = line.Request()
        val first = sent(named, "Look for a lamp on Fir", view("home", "Home"), "one")
        assertTrue("Map of the app “Fir Shop”" in first && "Lab Oak\\nHOME" !in first)
        // It stands in a message of the app's own and never among the data.
        val input = (EngineJson.read(first)!!["input"] as List<*>).map { it as Map<*, *> }
        assertEquals(setOf("developer"), input.filter { "Map of the app" in EngineJson.write(mapOf("m" to it)) }.map { it["role"] }.toSet())
        assertFalse("once a request", "Map of the app" in sent(named, "Look for a lamp on Fir", view("lab.fir", "Fir"), "one"))
        assertTrue("once the planner has gone there", "Map of the app “Lab Oak”" in sent(named, "Look for a lamp on Fir", view("lab.many", "Lab Oak"), "one"))
        val other = line.Request()
        assertFalse("it leaves with the request", "Map of the app" in sent(other, "What time is it", view("home", "Home"), "two"))
        assertTrue("with the next question", "Map of the app “Fir Shop”" in sent(other, "What time is it", view("lab.fir", "Fir"), "two"))
    }

    /** An own map knew only the app's full label. Saved ones answer to the other names too, with nothing added to them. */
    /**
     * A map is never proof: nothing that finds a control, says that something was done or answers the owner may read one. These are the files that
     * know of maps at all; the loop only counts how well a plan fitted, for the log. Whoever adds one here has to say why it is no proof.
     */
    @Test fun nothingThatDecidesWhatWasDoneOrSeenReadsAMap() {
        val names = Regex("\\b(AppMaps|AppMap|OwnMap|OwnPage|AppMapBook|MapMerge|MapUse|MapText)\\b")
        val files = java.io.File("src/main/java/dev/airhand/phone").listFiles()!!.filter { f -> f.extension == "kt" && f.readLines().any { l -> names.containsMatchIn(l.substringBefore("//").takeIf { !it.trim().startsWith("*") && !it.trim().startsWith("/**") }.orEmpty()) } }.map { it.nameWithoutExtension }.toSet()
        val pages = setOf("AppMap", "OwnMap", "AppMapBook", "MapText", "MapMerge", "MapUse", "UseLearner", "MapPhone", "MapQuestions", "NewMaps", "MapPages", "MapAppActivity", "SkillsActivity", "Screen", "PhoneApp", "PhoneService")
        val plans = setOf("PlannerLine", "QuickChoice", "AgentLoop")
        assertEquals(emptySet<String>(), files - pages - plans)
        val loop = java.io.File("src/main/java/dev/airhand/phone/AgentLoop.kt").readLines().filter { names.containsMatchIn(it) }
        assertTrue("only for the log: $loop", loop.isNotEmpty() && loop.all { "plans.sought(AppMaps.of(now), found = " in it })
        // The planner hears it with the map as well.
        assertTrue("what screen shows counts" in AppMaps.given(AppMaps.all)!!)
    }

    @Test fun anOwnMapAnswersToTheNamesOfTheOneItReplaces() {
        val shipped = AppMaps.all.first { it.name == "amazon-shopping" }
        val saved = OwnMap.read(shipped.title, shipped.app, "", 0, "", "HOME\nOn top: “Fir things”.")
        val shelf = AppMapBook.Shelf(listOf(saved, OwnMap.read("Fir Shop", "lab.fir", "Fir", 0, "", "HOME")), emptySet())
        AppMaps.shelf = { shelf }
        assertEquals(listOf(shipped.called, listOf("Fir", "Fir Shop")), AppMaps.kept.filter { it.own != null }.map { it.called })
        assertEquals("", saved.called)
        val link = Link()
        val line = PlannerLine(OpenAiProfile.SOL_LOW_ULTRAFAST, { false }, { "image/jpeg" }, { 0L }, { _, _ -> {} }) { link }
        line.Request().next("Look for a blue kettle in Amazon", view("home", "Home"), emptyList(), apps + shipped.title, permit, "one", Said("Look for a blue kettle in Amazon"))
        assertTrue("with the first question", "Fir things" in link.sent.single())
        val asked = EngineJson.write(QuickChoice.body(QuickChoice.facts("Look for a blue kettle in Amazon", "Home", null), emptyList(), AppMaps.known, false))
        assertTrue("the quick choice knows them too", shipped.called.joinToString(" or ") in asked)
    }

    /** A way that no run of the phone finds stands before the owner's own map too, and their own is as it was. */
    @Test fun anOwnMapHasTheShortWaysOfTheOneItReplaces() {
        val shipped = AppMaps.all.first { it.name == "play-store" }
        val saved = OwnMap.read(shipped.title, shipped.app, "", 0, "", "HOME\nOn top: “Fir things”.")
        AppMaps.shelf = { AppMapBook.Shelf(listOf(saved), emptySet()) }
        val kept = AppMaps.kept.first { it.app == shipped.app }
        assertSame(saved, kept.own)
        assertEquals("Map of the app “Play Store”\n${shipped.ways}\n\nHOME\nOn top: “Fir things”.", AppMaps.told(kept))
        val way = Regex("action ([\\w.]+), uri \"\", app ([\\w.]+), screen true").find(shipped.ways)!!.groupValues
        assertNotNull("The phone sends it as an ordinary step", DirectRequest.form(way[1], "", way[2], "", emptyList(), true)?.takeIf { DirectRequest.refusal(it, "lab.home") == null })
        // The decision model recognizes what nobody named, and the way is there with the first question.
        val needs = QuickChoice(emptyList(), { AppMaps.known }, false) { _, _ -> emptyMap() }.Needs(QuickChoice.Answer(emptyMap(), "none", 0.0, map = kept))
        val link = Link()
        PlannerLine(OpenAiProfile.SOL_LOW_ULTRAFAST, { false }, { "image/jpeg" }, { 0L }, { _, _ -> {} }) { link }.Request()
            .next("Check for app updates", view("home", "Home"), emptyList(), apps + shipped.title, permit, "one", Said("Check for app updates", needs = needs))
        assertTrue("VIEW_MY_DOWNLOADS" in link.sent.single() && "Fir things" in link.sent.single())
        assertEquals("Amazon has none", "Map of the app “Amazon Shopping”\n" + AppMaps.all.first().text, AppMaps.told(AppMaps.all.first()))
    }

    /** The planner's goal carries all of Memory. Each app Memory named got its map with every request, up to the most there can be, and
     * the one the owner spoke of found no room. */
    @Test fun anAppThatOnlyMemoryNamesGetsNoMap() {
        val names = listOf("Alder", "Birch", "Cedar", "Fir Shop", "Oak Bank")
        AppMaps.testMaps = names.mapIndexed { n, name -> AppMap.of(OwnMap.read(name, "lab.app$n", name, 0, "", "HOME\nOn top: “$name things”.")) }
        val seal = object : Sealer { override fun seal(plain: ByteArray) = plain; override fun open(sealed: ByteArray) = sealed }
        val folder = java.nio.file.Files.createTempDirectory("memory").toFile()
        try {
            val book = PersonalMemory(java.io.File(folder, "memory"), seal, { true }, { 0 }) { emptyList() }
            book.remember(PersonalFact("fact", "Shopping lists go into Alder, plans into Birch and photos into Cedar"))
            fun maps(words: String, on: ScreenView = view("home", "Home"), needs: QuickChoice.Needs? = null): List<String> {
                val link = Link()
                val line = PlannerLine(OpenAiProfile.SOL_LOW_ULTRAFAST, { false }, { "image/jpeg" }, { 0L }, { _, _ -> {} }) { link }
                val brain = MemoryBrain(line.Request(), checkNotNull(MemoryConversation(book).context(words)))
                repeat(2) { brain.next(words, on, emptyList(), names, permit, "one", Said(words, needs = needs)) }
                assertTrue("Memory still goes along", "photos into Cedar" in link.sent.first())
                return names.filter { "Map of the app “$it”" in link.sent.joinToString() }
            }
            assertEquals(emptyList<String>(), maps("What time is it"))
            assertEquals(listOf("Oak Bank"), maps("Open Oak Bank"))
            assertEquals(listOf("Fir Shop"), maps("What does it cost", view("lab.app3", "Fir Shop")))
            assertEquals(listOf("Fir Shop", "Oak Bank"), maps("Pay for it with Oak Bank", view("lab.app3", "Fir Shop")))
            // The decision model knows a name said in another way, and a word that is no app here.
            fun needs(map: AppMap?, none: Boolean) = QuickChoice(emptyList(), { AppMaps.known }, true) { _, _ -> emptyMap() }.Needs(QuickChoice.Answer(emptyMap(), "none", 0.9, map = map, noMap = none))
            assertEquals(listOf("Oak Bank"), maps("Show my account at Oak", needs = needs(AppMaps.testMaps.last(), false)))
            assertEquals(emptyList<String>(), maps("How tall is a cedar", needs = needs(null, true)))
            assertEquals("not in yet", listOf("Cedar"), maps("Show the lake in Cedar"))
            assertEquals("two apps", listOf("Fir Shop", "Oak Bank"), maps("Compare Fir Shop and Oak Bank", needs = needs(AppMaps.testMaps[3], false)))
        } finally { folder.deleteRecursively() }
    }

    @Test fun whatWasPlannedIsCountedForEachApp() {
        val count = PlanCount()
        count.sought("oak", true); count.sought("oak", false); count.sought("oak", true); count.sought("other", true)
        assertEquals(mapOf("oak" to (2 to 1), "other" to (1 to 0)), count.apps.toMap())
    }
}
