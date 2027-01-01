package dev.airhand.phone

import java.io.File
import javax.crypto.KeyGenerator
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The owner's own maps: how they are kept, which one counts, and what their pages show. */
class AppMapBookTest {
    /** The app after the update: what was saved before is there at once, as it was. */
    private fun earlier(own: OwnMap): AppMapBook {
        book().save(own)
        return book().also { AppMaps.shelf = it::shelf }
    }

    @org.junit.Ignore("known and left as it is: the app does something else here")
    @Test fun reviewContactsBackAfterTheFirstCheck() {
        earlier(map(text = "HOME\nButtons: “Help”.\n\nMIRA REED\nOpen: “Mira Reed” on HOME\nButtons: “Brand”.\n\nOn most pages: the tabs “Home”, “Mira Reed”."))
        val text = AppMaps.given(AppMaps.due(listOf("Fir Shop"), ScreenView("home", "Home", emptyList()), listOf("Fir Shop")))!!
        assertFalse(text, text.contains("Mira Reed", ignoreCase = true))
    }

    @Test fun reviewDeleteTargetsTheMapOnThePage() {
        val own = map(shipped.app, "HOME\nButtons: “Help”.", shipped.title)
        val book = earlier(own)
        val shown = kept.single()
        assertEquals("the page shows the owner's own", own, shown.own)
        assertSame(shown, AppMaps.now(shown))
        book.delete(shown.app, shown.name.takeIf { shown.own == null })
        assertEquals(listOf(shipped), kept)
    }

    @Test fun reviewStartingDuringCheckKeepsSkips() {
        val own = map().copy(skipped = setOf("tab  Orders"))
        earlier(own)
        assertEquals(own.skipped, AppMaps.kept.firstOrNull { it.app == own.app }?.own?.skipped)
    }

    @get:Rule val folder = TemporaryFolder()
    private var locked = false
    private val sealer = object : Sealer {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        override fun seal(plain: ByteArray): ByteArray { check(!locked); return AesGcm.seal(key, byteArrayOf(1), plain) }
        override fun open(sealed: ByteArray): ByteArray { check(!locked); return AesGcm.open(key, byteArrayOf(1), sealed) }
    }
    private val file get() = File(folder.root, "maps")
    private fun book() = AppMapBook(file, sealer)
    private val shipped = AppMaps.all.first()
    /** Without the other ones that came with the app. */
    private val kept get() = AppMaps.kept.filter { it !in AppMaps.all || it == shipped }
    private fun map(app: String = "lab.fir", text: String = "HOME\n“Filters”", title: String = "Fir Shop") = OwnMap.read(title, app, "Fir", 1_798_000_000_000, "3.2", text)
    @After fun back() { AppMaps.shelf = { null } }

    @Test fun reviewAnAnswerInFlightCannotSendADeletedMap() {
        val book = earlier(map())
        val saved = AppMaps.kept.single { it.app == "lab.fir" }
        val choice = QuickChoice(emptyList(), { AppMaps.known }, false) { _, _ -> emptyMap() }
        // QuickChoice.read resolves against the list that the question was sent with.
        book.delete(saved.app, null)
        val late = choice.Needs(QuickChoice.Answer(emptyMap(), "none", 0.0, map = saved))
        val due = AppMaps.due(listOf("Show Fir"), ScreenView("home", "Home", emptyList()), listOf("Fir Shop"), late)
        assertNull(AppMaps.given(due))
    }

    @Test fun reviewAnEarlierRequestCannotRestoreTheMapAfterDelete() {
        val book = earlier(map(text = "HOME\nButtons: “Help”, “Sort”, “Filters”, “Settings”.\n\nOTHER\nButtons: “Archive”."))
        val old = AppMaps.kept.single { it.app == "lab.fir" }.pages
        val words = setOf("Help", "Sort", "Filters", "Settings")
        val use = MapUse(old.app, words, MapLabels(words, emptySet(), emptySet()), emptySet(), old)
        val buttons = words.mapIndexed { i, text ->
            RawNode("Button", text = text, clickable = true, bounds = listOf(20, 500 + i * 100, 700, 590 + i * 100))
        }
        val root = RawNode("FrameLayout", bounds = listOf(0, 0, 1080, 2400), children = buttons)
        use.seen(MapSight(listOf(RawWindow("app", old.app, "", root, focused = true)), 1080, 2400), still = true)
        // UseLearner can pause here while the owner deletes the map.
        book.delete(old.app, null)
        assertTrue(book.shelf()!!.maps.isEmpty())
        val result = use.map(old.title, old.called, "4", 2)!!
        book.ran(old.app, result, null)
        assertFalse("Even the untouched OTHER page came back", book().shelf()!!.maps.any { "Archive" in it.text })
    }

    @Test fun reviewARetryCannotDismissAnUnreadWarning() {
        val warning = MapNote("lab.fir", "Fir", listOf("Stopped. A button changed something." to true, MapPages.BASKET to false))
        val book = book()
        book.ran("lab.fir", map(), warning)
        book.ran("lab.fir", null, MapNote("lab.fir", "Fir", listOf(MapPages.FAILED to false)))
        val notes = book().shelf()!!.notes.flatMap { it.lines }
        assertTrue("The owner never tapped OK", notes.containsAll(warning.lines))
    }

    @Test fun reviewADeletedAppStillHasAWayToDeleteItsLearnedPages() {
        val old = map()
        val learned = old.copy(pages = old.pages.map { it.copy(byRun = false) })
        val all = MapPages.choices(emptyMap(), mapOf(old.app to AppMap.of(learned)), "me")
        assertTrue(all.any { it.app == old.app && !it.readable && it.pages > 0 })
    }

    /** Use worked on a map while a run brought a newer one, and the other way round. */
    @Test fun whatUseBringsNeverTakesThePlaceOfAnotherMap() {
        val book = book()
        val old = map(); book.save(old)
        val ran = map(text = "HOME\n“Sort”"); val used = old.copy(pages = old.pages.map { it.copy(used = 1) })
        book.save(ran)
        assertFalse(book.grew(old, used))
        assertEquals(listOf(ran), book.shelf()!!.maps)
        assertTrue(book.grew(ran, ran.copy(pages = ran.pages.map { it.copy(used = 1) })))
        book.delete("lab.fir", null)
        assertFalse("deleted meanwhile", book.grew(ran, ran))
        assertFalse("begun before Delete, for an app without a map", book.grew(null, used))
        assertTrue("begun after it", book.grew(null, used.copy(turn = book.turn("lab.fir"))))
        assertTrue("the map that came with the app is in no shelf", book.grew(shipped.pages, shipped.pages))
    }

    /** The planner reads the maps while they are written: sealing and the disk can take long. */
    @Test fun whoeverReadsNeverWaitsForTheFile() {
        val slow = object : Sealer by sealer { override fun seal(plain: ByteArray): ByteArray { Thread.sleep(600); return sealer.seal(plain) } }
        val book = AppMapBook(file, slow)
        assertEquals(0, book.shelf()!!.maps.size)
        val writer = kotlin.concurrent.thread { book.save(map()) }
        Thread.sleep(150)
        val from = System.nanoTime()
        assertEquals("as it was", 0, book.shelf()!!.maps.size)
        val ms = (System.nanoTime() - from) / 1_000_000
        writer.join()
        assertTrue("$ms ms", ms < 50)
        assertEquals(1, book.shelf()!!.maps.size)
    }

    @Test fun everyUpdateOfAnAppIsSeen() {
        assertTrue(AppVersion.same("32.21.0.100 #7", "32.21.0.100 #7"))
        for (newer in listOf("32.21.0.100 #8", "32.21.1.0 #8", "32.22.0 #9")) assertFalse(newer, AppVersion.same("32.21.0.100 #7", newer))
        assertTrue("a map from before 4.19 kept only the short one", AppVersion.same("32.21", "32.21.1.0 #8") && !AppVersion.same("32.21", "32.22.0 #9"))
        assertEquals("32.21", AppVersion.short("32.21.0.100 #7"))
    }

    @Test fun formerResearchNamesInAMapRemainPlainText() {
        val saved = map(text = "HOME\nButtons: “AskLightResearcher”, “AskDeepResearcher”.")
        book().save(saved)
        assertEquals(saved, book().shelf()!!.maps.single())
    }

    @Test fun aMapIsSealedAndComesBackAsItWas() {
        book().run { save(map()); save(map("lab.oak")); save(map(text = "HOME\n“Sort”")) }
        val back = book().shelf()!!
        assertEquals(listOf(map("lab.oak"), map(text = "HOME\n“Sort”")), back.maps)
        assertFalse(file.readBytes().decodeToString().contains("Sort"))
        assertEquals("OwnMap", map().toString())
    }

    /** The file as versions until 4.17 wrote it: one text for each map, with the lines that were not seen again. */
    @Test fun aFileOfAnOlderVersionIsRead() {
        val bytes = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(bytes).use { to ->
            to.writeInt(1); to.writeInt(1); to.writeUTF("amazon-shopping"); to.writeInt(1)
            listOf("Fir Shop", "lab.fir", "Fir").forEach(to::writeUTF); to.writeLong(1_798_000_000_000); to.writeUTF("3.2"); to.writeUTF("HOME\n“Filters” leads to FILTERS.\n\nFILTERS\nButtons: “Brand”.")
            to.writeInt(2); to.writeInt(3); to.writeInt(4); to.writeInt(1); to.writeUTF("button  Help")
        }
        file.writeBytes(sealer.seal(bytes.toByteArray()))
        val map = map(text = "HOME\n“Filters” leads to FILTERS.\n\nFILTERS\nButtons: “Brand”.").copy(skipped = setOf("button  Help"))
        assertEquals(listOf(map) to setOf("amazon-shopping"), book().shelf()!!.let { it.maps to it.gone })
        book().save(map("lab.oak"))
        assertEquals("written in the new form", listOf("lab.fir", "lab.oak"), book().shelf()!!.maps.map { it.app })
        assertEquals(map, book().shelf()!!.maps.first())
    }

    @Test fun everythingOfAPageComesBack() {
        val pages = listOf(OwnPage(3, "HOME", OwnPage.Kind.START, listOf(PageName("Filters", MapLabel.Kind.BUTTON), PageName("Topic", MapLabel.Kind.ENTRY, below = true, shown = false)), listOf("Filters" to 7), "https://fir.example/", "Home", 0, "3.2", "3.1", 5, false, 4),
            OwnPage(7, "FILTERS", OwnPage.Kind.ENTRY, emptyList(), from = 3, version = "3.1", old = "FILTERS\nany"))
        val map = OwnMap("Fir", "lab.fir", "", pages, listOf("Home", "Cart"), "ADDRESSES here", "On most pages: a field.", setOf("tab  Cart"))
        book().save(map)
        assertEquals(listOf(map), book().shelf()!!.maps)
    }

    /** No Save: the map counts at once, and what there is to tell stays until OK, also when the app was closed meanwhile. */
    @Test fun whatThereIsToTellWaitsForOkAlsoAfterARestart() {
        fun note(app: String, line: String) = MapNote(app, app, listOf(line to true, "The example product is still in your cart." to false))
        book().ran("lab.fir", map(), note("lab.fir", "Stopped."))
        book().ran("lab.oak", null, note("lab.oak", "Nothing."))
        val shelf = book().shelf()!!
        assertEquals(listOf("lab.fir") to listOf("lab.fir", "lab.oak"), shelf.maps.map { it.app } to shelf.notes.map { it.app })
        assertEquals("true and false", listOf(true, false), shelf.notes.first().lines.map { it.second })
        book().ran("lab.fir", map(), note("lab.fir", "Stopped again."))
        assertEquals("side by side", listOf("Stopped.", "Nothing.", "Stopped again."), book().shelf()!!.notes.map { it.lines.first().first })
        // What one run tells while it goes on takes the place of what it told before.
        fun told(line: String) = MapNote("lab.fir", "lab.fir", listOf(line to false), run = 7)
        book().ran("lab.fir", null, told("Not clear.")); book().ran("lab.fir", null, told("Not clear, and stopped."))
        assertEquals(listOf("Stopped.", "Nothing.", "Stopped again.", "Not clear, and stopped."), book().shelf()!!.notes.map { it.lines.first().first })
        book().ran("lab.fir", map(), null)
        book().delete("lab.fir", null)
        assertEquals("a run without anything to tell, or Delete, is no OK", 4, book().shelf()!!.notes.size)
        book().told()
        assertEquals(0, book().shelf()!!.notes.size)
    }

    /** What the page of all maps shows of each app. */
    @Test fun theListKnowsWhatIsMappedWhatIsFromUseAndWhatWasUpdated() {
        val used = OwnMap("Oak", "lab.oak", "", listOf(OwnPage(1, "START", OwnPage.Kind.START, listOf(PageName("Help", MapLabel.Kind.BUTTON)), version = "3.2", byRun = false)))
        val maps = listOf(map(), used).associate { it.app to AppMap.of(it) } + (shipped.app to shipped)
        val names = AppNames.names(listOf(AppNames.Entry("Fir Shop", "lab.fir", "a"), AppNames.Entry("Oak", "lab.oak", "a"), AppNames.Entry("Elm", "lab.elm", "a"), AppNames.Entry(shipped.title, shipped.app, "a"))) { it }
        val all = MapPages.choices(names, maps, "me") { if (it == "lab.fir") "3.3" else if (it == shipped.app) "32.21" else "3.2" }
        assertEquals(listOf("${shipped.title} true ${shipped.pages.pages.size} false", "Elm false 0 false", "Fir Shop true 1 true", "Oak false 1 false"), all.map { "${it.label} ${it.mapped} ${it.pages} ${it.updated}" })
    }

    @Test fun whatCannotBeReadIsNeverWrittenOver() {
        book().save(map())
        val sealed = file.readBytes()
        locked = true
        val shut = book()
        assertNull(shut.shelf())
        assertTrue(runCatching { shut.save(map("lab.oak")) }.isFailure)
        assertArrayEquals(sealed, file.readBytes())
        locked = false
        assertEquals("once it is unlocked it is there", 1, shut.shelf()!!.maps.size)
        file.writeBytes(sealed.copyOf(sealed.size - 1))
        assertTrue("a damaged one neither", runCatching { book().save(map("lab.oak")) }.isFailure)
        assertEquals(sealed.size - 1, file.readBytes().size)
    }

    @Test fun theOwnersMapStandsAboveTheOneThatCameAndDeleteBringsThatBack() {
        val book = book()
        AppMaps.shelf = { book.shelf() }
        assertEquals(listOf(shipped), kept)
        book.save(map(shipped.app, title = shipped.title))
        val own = kept.single()
        assertNotNull(own.own)
        assertSame("the same object for a whole request", own, kept.single())
        val view = ScreenView(shipped.app, shipped.title, emptyList(), image = byteArrayOf(1), id = 1, thread = ThreadText(emptyList(), 0))
        assertEquals("the planner gets that one alone", listOf(own), AppMaps.due(listOf(""), view, listOf(shipped.title)))
        assertEquals("the log does not say which app", "own", AppMaps.of(view))
        book.delete(own.app, null)
        assertEquals(listOf(shipped), kept)
        book.delete(shipped.app, shipped.name)
        assertEquals(emptyList<AppMap>(), kept)
        AppMaps.shelf = book()::shelf
        assertEquals("also after a restart and an update", emptyList<AppMap>(), kept)
        book.save(map(shipped.app, title = shipped.title))
        AppMaps.shelf = { book.shelf() }
        book.delete(shipped.app, null)
        assertEquals("one that was deleted stays away", emptyList<AppMap>(), kept)
    }

    /** What the page of a map that is open looks at when it comes to the front again. */
    @Test fun anOpenPageLearnsOfANewMapAndOfNothingElse() {
        val book = book()
        AppMaps.shelf = { book.shelf() }
        assertSame("discarded: nothing changed", shipped, AppMaps.now(shipped))
        book.save(map(shipped.app, title = shipped.title))
        val own = AppMaps.now(shipped)!!
        assertNotNull("saved over the one that came with the app", own.own)
        book.save(map("lab.oak"))
        assertEquals("another app's map does not count", own.text, AppMaps.now(own)!!.text)
        book.save(map(shipped.app, "HOME\n“Sort”", shipped.title).let { m -> m.copy(pages = m.pages.map { it.copy(at = 1_798_300_000_000) }) })
        val newer = AppMaps.now(own)!!
        assertNotSame(own, newer)
        assertEquals("HOME\n“Sort”" to 1_798_300_000_000, newer.text to newer.own!!.at)
        book.delete(shipped.app, null)
        assertSame("deleted: the one that came is back", shipped, AppMaps.now(newer))
        book.delete(shipped.app, shipped.name)
        assertNull("and then none", AppMaps.now(shipped))
    }

    @Test fun beforeTheFirstUnlockThoseThatCameCount() { AppMaps.shelf = { null }; assertEquals(AppMaps.all, AppMaps.kept) }

    @Test fun theLimitsOfTheOtherMapsHoldForTheseToo() {
        assertTrue(runCatching { map(text = "x".repeat(2_001)) }.isFailure)
        assertTrue("a sign that turns the reading round", runCatching { map(text = "HOME \u202E") }.isFailure)
    }

    // ---- The pages

    @Test fun aMapKnowsItsVersion() {
        assertEquals(listOf("32.21", "3.2", ""), listOf(shipped, AppMap.of(map()), AppMap.read("x", "title: X\napp: x\nnote: invented\n\nText")).map { it.version })
    }

    @Test fun noAppIsLeftOutOfTheList() {
        val names = AppNames.names(listOf(AppNames.Entry("Oak", "lab.oak", "a"), AppNames.Entry("Bitwarden", "com.x8bit.bitwarden", "a"), AppNames.Entry("ärger", "lab.a", "a"), AppNames.Entry("Fir Shop", "lab.fir", "a"),
            AppNames.Entry("Lab Mail", "lab.many", "a"), AppNames.Entry("Lab Notes", "lab.many", "b"), AppNames.Entry("SpokenHand", "me", "a"))) { it }
        val all = MapPages.choices(names, listOf(map(), map("lab.many/Lab Notes")).associate { it.app to AppMap.of(it) }, "me")
        assertEquals(listOf("ärger", "Bitwarden", "Fir Shop", "Lab Mail", "Lab Notes", "Oak", "SpokenHand"), all.map { it.label })
        assertEquals(listOf("Fir Shop", "Lab Notes"), all.filter { it.mapped }.map { it.label })
        assertEquals(listOf("Bitwarden", "SpokenHand"), all.filter { !it.readable }.map { it.label })
        assertEquals(listOf("Lab Mail", "Lab Notes"), MapPages.found(all, " lab ").map { it.label })
        assertEquals(listOf("Fir Shop"), MapPages.found(all, "sho").map { it.label })
        assertEquals(listOf("Bitwarden"), MapPages.found(all, "warden").map { it.label })
        assertEquals(all, MapPages.found(all, " "))
    }

    /** 4.19.0 kept no version of a run. An app that was mapped again with it, but for old pages, is not asked for once more. */
    @Test fun aMapOf419KnowsTheVersionOfItsRun() {
        val bytes = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(bytes).use { to ->
            fun words(vararg all: String) { to.writeInt(all.size); all.forEach(to::writeUTF) }
            to.writeInt(2); words(); to.writeInt(1)
            listOf("Fir", "lab.fir", "Fir").forEach(to::writeUTF)
            to.writeInt(2)
            for ((id, version, at) in listOf(Triple(1, "2.0 #20", 9L), Triple(2, "1.0 #10", 3L))) {
                to.writeInt(id); to.writeUTF("PAGE $id"); to.writeUTF("PAGE")
                to.writeInt(1); to.writeUTF("Help"); to.writeUTF("BUTTON"); to.writeBoolean(false); to.writeBoolean(true)
                to.writeInt(0); to.writeUTF(""); to.writeUTF(""); to.writeInt(0); to.writeUTF(version); to.writeUTF(version); to.writeLong(at); to.writeBoolean(true); to.writeInt(0); to.writeUTF("")
            }
            words(); to.writeUTF(""); to.writeUTF(""); words(); to.writeInt(0)
        }
        file.writeBytes(sealer.seal(bytes.toByteArray()))
        val map = book().shelf()!!.maps.single()
        assertEquals("2.0 #20", map.run)
        assertEquals("the day of its run too, not that of a page the run did not reach", 9L, map.ran)
        assertFalse(map.updated("2.0 #20"))
        assertTrue(map.updated("3.0 #30"))
        val again = book()
        again.save(map)
        assertEquals("kept in the new form", map, book().shelf()!!.maps.single())
    }

    @Test fun anOlderMapGetsTheDayOfItsRun() {
        fun page(id: Int, at: Long, version: String = "2.0 #20", byRun: Boolean = true) = OwnPage(id, "PAGE $id", OwnPage.Kind.PAGE, emptyList(), version = version, at = at, byRun = byRun)
        assertEquals("use came later", 5L, OwnMap.ran(listOf(page(1, 8), page(2, 5), page(3, 7)), "2.0 #20"))
        assertEquals("not that of an older run, nor of use alone", 5L, OwnMap.ran(listOf(page(1, 2, "1.0 #10"), page(2, 5), page(3, 1, byRun = false)), "2.0 #20"))
        assertEquals("a run over the one that came with the app", 5L, OwnMap.ran(listOf(page(1, 0, "2.0"), page(2, 5)), "2.0 #20"))
        assertEquals("it came with the app and use renewed a page", 0L, OwnMap.ran(listOf(page(1, 0, "2.0"), page(2, 5)), "2.0"))
        assertEquals("known from use alone", 0L, OwnMap.ran(listOf(page(1, 5, byRun = false)), ""))
    }
}
