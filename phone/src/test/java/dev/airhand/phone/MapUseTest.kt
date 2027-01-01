package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Maps grow and renew themselves from what requests saw anyway. */
class MapUseTest {
    private val w = 1080
    private val h = 2400
    private val own = setOf("Home", "Orders", "You", "Filters", "Sort", "Order by", "Help", "Search shop", "Settings", "Brand", "Price", "Size", "Delivery", "Returns", "Refunds", "Opening hours", "Questions", "Write to us", "Terms", "About", "Buy now",
        "Sold by", "Share", "Tracking", "Invoices", "Navigate up", "Send", "Offers", "Lists", "Recent", "Gifts")
    private fun box(l: Int, t: Int, r: Int, b: Int) = listOf(l, t, r, b)
    private fun button(text: String, at: Int, id: String = "") = RawNode("Button", id = id, viewId = if (id.isEmpty()) "" else "lab.fir:id/$id", text = text, bounds = box(0, at, 600, at + 90), clickable = true)
    private fun words(text: String, at: Int) = RawNode("TextView", text = text, bounds = box(0, at, 900, at + 60))
    private fun tabs(on: String) = RawNode("LinearLayout", bounds = box(0, 2_250, w, h), children = listOf("Home", "Orders", "You").mapIndexed { i, it -> RawNode("FrameLayout", text = it, bounds = box(i * 360, 2_250, i * 360 + 360, h), clickable = it != on, selected = it == on) })
    /** Buttons one below the other, in something that scrolls these ways, if at all. */
    private fun page(vararg names: String, tab: String = "", scrolls: Set<String>? = null, more: List<RawNode> = emptyList()): MapSight {
        val body = names.mapIndexed { i, it -> button(it, 500 + i * 100) }
        val held = if (scrolls == null) body else listOf(RawNode("ScrollView", bounds = box(0, 480, w, 2_200), scrollable = true, scrollActions = scrolls, children = listOf(RawNode("LinearLayout", bounds = box(0, 480, w, 2_200), children = body))))
        return MapSight(listOf(RawWindow("app", "lab.fir", "", RawNode("FrameLayout", bounds = box(0, 0, w, h), children = held + more + if (tab.isEmpty()) emptyList() else listOf(tabs(tab))), focused = true)), w, h)
    }
    private val down = setOf("down", "forward"); private val both = down + setOf("up", "backward"); private val up = setOf("up", "backward")

    private inner class Request(val old: OwnMap?, private val version: String = "2", people: Set<String> = emptySet()) {
        val use = MapUse("lab.fir", own, MapLabels(own, people, setOf("Tab")), setOf("Tab"), old)
        private var last: MapSight? = null
        fun open() = apply { use.step(UseNotes.Step(null, false, true)) }
        fun scroll() = apply { use.step(UseNotes.Step(null, false, true, scroll = true)) }
        fun see(sight: MapSight, still: Boolean = true) = apply { use.seen(sight, still); last = sight }
        fun press(name: String, final: Boolean = false, went: Boolean = true) = apply { use.step(UseNotes.Step(ScreenReader.walk(last!!.root!!).first { it.text == name }, final, went)) }
        fun map(at: Long = 2) = use.map("Fir", "Fir", version, at)
    }
    private fun OwnMap.page(name: String) = pages.first { it.name == name }
    private fun OwnMap.names(name: String) = page(name).names.filter { it.shown }.map { it.text }

    private fun button(name: String, below: Boolean = false) = PageName(name, MapLabel.Kind.BUTTON, below)
    /** As a run left it in version 1. */
    private fun mapped() = OwnMap("Fir", "lab.fir", "Fir", listOf(
        OwnPage(1, "HOME", OwnPage.Kind.START, listOf("Filters", "Sort", "Help", "Settings", "Offers").map { button(it) }, listOf("Filters" to 2, "Help" to 3), version = "1", at = 1),
        OwnPage(2, "FILTERS", OwnPage.Kind.PAGE, listOf("Brand", "Price", "Size", "Delivery").map { button(it) }, version = "1", at = 1),
        OwnPage(3, "HELP", OwnPage.Kind.PAGE, listOf("Questions", "Write to us", "Returns", "Refunds").map { button(it) } + listOf(button("Terms", true), button("About", true)), version = "1", at = 1)))

    private fun nextRequest(map: OwnMap): String {
        val previous = AppMaps.shelf
        AppMaps.shelf = { AppMapBook.Shelf(listOf(map), emptySet()) }
        return try {
            AppMaps.given(AppMaps.due(listOf("Open Fir"), ScreenView("home", "Home", emptyList()), listOf("Fir"))).orEmpty()
        } finally { AppMaps.shelf = previous }
    }

    @Test fun secondReviewIgnoringAControlDoesNotEraseARunsGoodName() {
        // The same shop page, four native controls and one embedded button. The run knew all five.
        val old = mapped()
        val offer = RawNode("Button", text = "Offers", web = "button", clickable = true, bounds = box(40, 1000, 900, 1100))
        val body = RawNode("WebView", bounds = box(0, 950, w, 2200), children = listOf(offer))
        val same = page("Filters", "Sort", "Help", "Settings", more = listOf(body))
        val request = Request(old).open().see(same)
        assertTrue("Offers" in request.use.pages.single().page.raw)
        val next = request.map()!!
        assertTrue(next.text, "Offers" in next.names("HOME"))
    }

    @Test fun useDoesNotChangeTheDayItWasMapped() {
        val next = Request(mapped().copy(ran = 7)).open().see(page("Filters", "Sort", "Help", "Settings", "Lists")).map()!!
        assertTrue("use brought something", "Lists" in next.names("HOME"))
        assertEquals(7L, next.ran)
    }

    @Test fun secondReviewAProgramWordCannotVouchForTheRestOfTheButton() {
        val built = AppOwnWords.built("Profile Settings Orders".toByteArray())
        val label = "Profile, Juniper Lodge"
        assertTrue(built("Profile"))
        assertFalse(built(label))
        val use = MapUse("lab.fir", own, MapLabels(own, emptySet(), emptySet(), built), emptySet(), null)
        use.step(UseNotes.Step(null, false, true))
        use.seen(page("Filters", "Sort", "Help", label), true)
        val sent = nextRequest(use.map("Fir", "Fir", "2", 2)!!)
        assertTrue("Filters" in sent)
        assertFalse(sent, "Juniper Lodge" in sent)
    }

    @Test fun secondReviewFixedTabsDoNotProveTheWholeListWasSeen() {
        val wide = page("Filters", "Sort", "Help", "Settings", "Offers", tab = "Home")
        val first = Request(null, "1").open().see(wide).map()!!
        val folded = page("Filters", "Sort", "Help", "Settings", tab = "Home", scrolls = down)
        assertNotNull(MapDoors.list(folded))
        val next = Request(first).open().see(folded).map()!!
        assertTrue(next.text, "Offers" in next.text && next.updated("2"))
    }

    @Test fun reviewAFieldRepeatingItsValueIsNotAHint() {
        // The app uses Gifts elsewhere, but this is a nonempty search with its value repeated for accessibility.
        val search = RawNode("EditText", id = "search", text = "Gifts", desc = "Gifts", editable = true,
            showingHint = false, bounds = box(0, 100, w, 200))
        val sight = page("Filters", "Sort", "Help", more = listOf(search))
        val map = Request(null).open().see(sight).map()
        val sent = map?.let(::nextRequest).orEmpty()
        assertFalse(sent, "Gifts" in sent)
    }

    @Test fun reviewRecentSearchButtonsStayOutOfTheNextRequest() {
        // A web shop draws previous searches as buttons in a group, without list semantics or ids.
        val recent = listOf("Juniper Clinic", "Cedar Lodge")
        val chips = recent.mapIndexed { i, text ->
            RawNode("Button", web = "button", text = text, clickable = true, bounds = box(40, 900 + i * 100, 900, 990 + i * 100))
        }
        val web = RawNode("WebView", bounds = box(0, 800, w, 2200), children = listOf(
            RawNode("View", web = "group", bounds = box(0, 800, w, 1200), children = listOf(words("Recent searches", 800)) + chips)))
        val first = page("Filters", "Sort", "Help", more = listOf(web))
        assertNotNull(ScreenReader.summarize(first.windows, w, h, { "Fir" }).first)
        val told = nextRequest(Request(null).open().see(first).map()!!)
        assertTrue(told, "Filters" in told)
        assertFalse(told, recent.any { it in told })
    }

    @Test fun reviewDocumentTabsAreNotAppNames() {
        // A document editor reopens with two files in a horizontal strip.
        val titles = listOf("Cedar Contract", "Juniper Payroll")
        val strip = RawNode("LinearLayout", bounds = box(0, 0, w, 150), children = titles.mapIndexed { i, text ->
            RawNode("TabView", text = text, clickable = true, selected = i == 0, bounds = box(i * 540, 0, i * 540 + 540, 150))
        })
        val body = RawNode("TextView", text = "Example document text. ".repeat(12), bounds = box(0, 900, w, 2200))
        val opened = page("Share", "Settings", "Help", more = listOf(strip, body))
        assertTrue(opened.writes())
        val told = nextRequest(Request(null).open().see(opened).map()!!)
        assertTrue(told, "Share" in told)
        assertFalse(told, titles.any { told.contains(it, ignoreCase = true) })
    }

    @Test fun reviewUseRemovesPrivateEntriesFromAnOlderAlsoLine() {
        // An earlier renewal appended Also. The new look can positively identify the private list.
        val old = OwnMap.read("Fir", "lab.fir", "Fir", 1, "1",
            "HOME\nButtons: “Filters”, “Sort”, “Help”, “Settings”.\nAlso: “Gifts”.")
        val list = RawNode("RecyclerView", bounds = box(0, 1000, w, 2200), scrollable = true,
            children = listOf("Gifts", "Cedar trip", "Juniper files").mapIndexed { i, title ->
                RawNode("LinearLayout", text = title, clickable = true, bounds = box(0, 1000 + i * 100, w, 1090 + i * 100))
            })
        val request = Request(old).open().see(page("Filters", "Sort", "Help", "Settings", more = listOf(list)))
        assertTrue("The list was rejected", "Gifts" in request.use.pages.single().page.held)
        val fresh = request.map()!!
        assertTrue("The old page was renewed", fresh.page("HOME").current("2"))
        val told = nextRequest(fresh)
        assertFalse(told, "Gifts" in told)
    }

    @Test fun reviewAPassingSuggestionCannotBecomeAWayOrHeading() {
        val sight = page("Filters", "Sort", "Help", "Settings", "Gifts")
        val home = MapPage(1, false).apply { take(MapLabels(own, emptySet(), emptySet()).read(sight, false)) }
        val run = MapFound(listOf(home), emptyList(), emptySet(), "done", null, 1, emptySet())
        val names = mapOf(1 to MapText.Named("HOME", listOf("Filters", "Sort", "Help", "Settings"), setOf("Gifts")))
        val old = MapMerge.ran(null, "Fir", "lab.fir", "Fir", run, names, "1", 1)!!
        assertFalse(nextRequest(old), "Gifts" in nextRequest(old))
        val fresh = Request(old).open().see(sight).press("Gifts").see(page("Brand", "Price", "Size")).map()!!
        val told = nextRequest(fresh)
        assertFalse(told, told.contains("Gifts", ignoreCase = true))
    }

    @Test fun reviewAShorterFirstScreenDoesNotEraseWhatSlidBelowIt() {
        val full = page("Filters", "Sort", "Help", "Settings", "Offers")
        val first = Request(null, "1").open().see(full).map()!!
        // The same page has less room after a resize. The list expressly offers another screen.
        val short = page("Filters", "Sort", "Help", "Settings", scrolls = down)
        assertNotNull(MapDoors.list(short))
        val next = Request(first).open().see(short).map()!!
        assertEquals("Keep the unseen name and its older version", true to true,
            ("Offers" in next.text) to next.updated("2"))
    }

    @Test fun reviewTheExactNewTargetWinsOverHalfOfTheOldOne() {
        val old = mapped().let { it.copy(pages = it.pages + OwnPage(4, "DELIVERY", OwnPage.Kind.PAGE,
            listOf("Questions", "Returns", "Delivery", "Tracking").map { name -> button(name) }, version = "1")) }
        val result = Request(old).open().see(page("Filters", "Sort", "Help", "Settings", "Offers"))
            .press("Help").see(page("Questions", "Returns", "Delivery", "Tracking")).map()!!
        assertEquals(4, result.page("HOME").leads.toMap()["Help"])
        assertEquals(old.page("HELP"), result.page("HELP"))
    }

    @Test fun aPageOfARunIsRightAfterOneRequestThatPassedIt() {
        val now = Request(mapped()).open().see(page("Filters", "Order by", "Help", "Settings", "Offers")).map()!!
        assertEquals("the new name is there and the old one is gone", listOf("Filters", "Help", "Settings", "Offers", "Order by"), now.names("HOME"))
        assertEquals(Triple("2", 2L, true), now.page("HOME").let { Triple(it.version, it.at, it.byRun) })
        assertEquals("the ways are still there", listOf("Filters" to 2, "Help" to 3), now.page("HOME").leads)
        assertEquals(listOf("1", "1"), now.pages.drop(1).map { it.version })
        assertTrue(now.updated("2"))
        assertTrue("“Order by”" in now.text && "“Sort”" !in now.text)
    }

    @Test fun threeRequestsRenewThreePagesAndTheNoteGoes() {
        val home = page("Filters", "Sort", "Help", "Settings", "Offers")
        var map = Request(mapped()).open().see(home).map()!!
        assertTrue(map.updated("2"))
        map = Request(map).open().see(home).press("Filters").see(page("Brand", "Price", "Size", "Delivery")).map()!!
        assertTrue(map.updated("2"))
        map = Request(map).open().see(home).press("Help").see(page("Questions", "Write to us", "Returns", "Refunds", scrolls = down)).scroll().see(page("Refunds", "Terms", "About", scrolls = up)).map()!!
        assertFalse("every page was seen in the new version", map.updated("2"))
        assertEquals(listOf(3, 1, 1), map.pages.map { it.used })
        assertEquals("no page more or less", listOf("HOME", "FILTERS", "HELP"), map.pages.map { it.name })
    }

    @Test fun aPageSeenHalfKeepsItsLowerHalf() {
        val now = Request(mapped()).open().see(page("Filters", "Sort", "Help", "Settings", "Offers")).press("Help").see(page("Questions", "Write to us", "Returns", "Tracking", scrolls = down)).map()!!
        assertEquals("Refunds stood last, so it may only have moved out of sight", listOf("Questions", "Write to us", "Returns", "Refunds", "Terms", "About", "Tracking"), now.names("HELP"))
        assertEquals("2" to "1", now.page("HELP").let { it.version to it.lower })
        assertFalse("the rest was not seen in the new version", now.page("HELP").current("2"))
        // From its top to its end: now the rest is renewed as well.
        val all = Request(now).see(page("Questions", "Write to us", "Returns", "Tracking", scrolls = down)).scroll().see(page("Write to us", "Returns", "Tracking", "Terms", scrolls = both)).scroll().see(page("Tracking", "Terms", "Invoices", scrolls = up)).map()!!
        assertEquals(listOf("Questions", "Write to us", "Returns", "Terms", "Tracking", "Invoices"), all.names("HELP"))
        assertTrue(all.page("HELP").current("2"))
        // Only its lower half: something can come in, and nothing goes.
        val low = Request(now).see(page("Questions", "Write to us", "Returns", "Tracking", scrolls = down), still = false).scroll().see(page("Write to us", "Returns", "Tracking", "Invoices", scrolls = up)).map()!!
        assertTrue("About" in low.names("HELP") && "Invoices" in low.names("HELP"))
    }

    @Test fun aPageThatIsStillLoadingTakesNothingOut() {
        val less = arrayOf("Filters", "Help", "Settings", "Offers")
        val spinner = RawNode("ProgressBar", bounds = box(400, 1_200, 600, 1_400))
        fun names(sight: MapSight, still: Boolean) = Request(mapped()).open().see(sight, still).map()!!.let { it.names("HOME") to it.page("HOME").version }
        assertEquals("something on it still moved", mapped().names("HOME") to "1", names(page(*less), false))
        assertEquals("it says so itself", mapped().names("HOME") to "1", names(page(*less, more = listOf(spinner)), true))
        assertEquals("at rest it counts", less.toList() to "2", names(page(*less), true))
        val part = RawNode("LinearLayout", bounds = box(0, 1_500, w, 1_600), unread = true)
        assertEquals("a part of it could not be read", "1", names(page(*less, more = listOf(part)), true).second)
    }

    @Test fun aWayThatLeadsElsewhereIsCorrected() {
        val home = page("Filters", "Sort", "Help", "Settings", "Offers")
        val now = Request(mapped()).open().see(home).press("Help").see(page("Brand", "Price", "Size", "Delivery")).map()!!
        assertEquals(listOf("Help" to 2, "Filters" to 2), now.page("HOME").leads)
        assertEquals("use takes no page out", 3, now.pages.size)
        val new = Request(mapped()).open().see(home).press("Settings").see(page("Tracking", "Invoices", "About")).map()!!
        assertEquals("a new page has the name of what led to it", listOf("HOME", "FILTERS", "HELP", "SETTINGS"), new.pages.map { it.name })
        assertTrue(new.text, "Open: “Settings” on HOME\nButtons: “Tracking”, “Invoices”, “About”." in new.text)
        assertFalse(new.page("SETTINGS").byRun)
    }

    @Test fun anAppThatWasNeverMappedGrowsPageByPage() {
        val first = Request(null).open().see(page("Filters", "Sort", "Help", tab = "Home")).press("Orders").see(page("Tracking", "Invoices", "Returns", tab = "Orders")).map()!!
        assertEquals(listOf("HOME", "ORDERS"), first.pages.map { it.name })
        assertTrue("it still counts as not mapped", !first.mapped && first.pages.none { it.byRun } && !first.updated("2"))
        assertEquals("On most pages: the tabs “Home”, “Orders”, “You”.", first.text.lines().last())
        val second = Request(first).open().see(page("Filters", "Sort", "Help", tab = "Home")).press("Filters").see(page("Brand", "Price", "Size")).map()!!
        assertEquals(listOf("HOME", "ORDERS", "FILTERS"), second.pages.map { it.name })
        assertTrue(second.text, "“Filters” leads to FILTERS." in second.text)
        AppMaps.shelf = { AppMapBook.Shelf(listOf(second), emptySet()) }
        try {
            val told = AppMaps.given(AppMaps.due(listOf("Show the filters in Fir"), ScreenView("home", "Home", emptyList()), listOf("Fir")))!!
            assertTrue("the next request has it", "FILTERS\nOpen: “Filters” on HOME" in told)
        } finally { AppMaps.shelf = { null } }
    }

    /** Seen on the lab: right after an app opens the row with its tabs can still be missing. */
    @Test fun aPageIsKnownAlsoWhenItsTabsCameLate() {
        val bare = page("Filters", "Sort", "Help", "Settings"); val full = page("Filters", "Sort", "Help", "Settings", tab = "Home")
        val first = Request(null).open().see(bare, still = false).see(full).press("Filters").see(page("Brand", "Price", "Size")).map()!!
        assertEquals(listOf("HOME", "FILTERS") to "Home", first.pages.map { it.name } to first.pages.first().tab)
        val early = Request(null).open().see(bare).press("Filters").see(page("Brand", "Price", "Size")).map()!!
        assertEquals("START" to "", early.pages.first().let { it.name to it.tab })
        val now = Request(early).open().see(full).map()!!
        assertEquals("known again, and now with its tab", Triple(2, "Home", 2), Triple(now.pages.size, now.pages.first().tab, now.pages.first().used))
    }

    @Test fun onlyAStepOfSpokenHandThatLedThereIsAWay() {
        val home = page("Filters", "Sort", "Help", "Settings", "Offers")
        fun pages(request: Request) = request.map()?.pages.orEmpty().map { it.name }
        val before = listOf("HOME", "FILTERS", "HELP")
        val new = page("Tracking", "Invoices", "About")
        assertEquals("the owner went there", before, pages(Request(mapped()).open().see(home).see(new)))
        assertEquals("a final action is no way", before, pages(Request(mapped()).open().see(home).press("Settings", final = true).see(new)))
        assertEquals("it was refused", before, pages(Request(mapped()).open().see(home).press("Settings", went = false).see(new)))
        assertEquals("another app lay between", before, pages(Request(mapped()).open().see(home).press("Settings").also { it.use.away() }.see(new)))
        assertNull("a page out of nowhere begins no map", Request(null).see(new).map())
        assertNull("nor one with the app's own way back", Request(null).open().see(page("Tracking", "Invoices", more = listOf(RawNode("ImageButton", id = "back", desc = "Navigate up", bounds = box(0, 0, 90, 90), clickable = true)))).map())
    }

    @Test fun aPageThatNobodyMayReadIsLeftOut() {
        fun field(text: String = "", hint: String = "", secret: Boolean = false, asks: Boolean = false) = RawNode("EditText", id = "f", text = text, hint = hint, bounds = box(0, 300, w, 400), editable = true, password = secret, asks = asks)
        for ((why, node) in listOf("a password" to field(secret = true), "signing in" to field(asks = true), "words the owner typed" to field("for Ann"), "a field to write in" to field(hint = "Message"), "paying" to RawNode("TextView", text = "Payment", heading = true, bounds = box(0, 0, 500, 90))))
            assertNull(why, Request(null).open().see(page("Filters", "Sort", "Help", more = listOf(node))).map())
        val dialog = page("Filters", "Sort", "Help").let { MapSight(listOf(RawWindow("dialog", "com.android.permissioncontroller", "", button("Settings", 900), focused = true)) + it.windows, w, h) }
        assertNull("a dialog of somebody else", Request(null).open().see(dialog).map())
    }

    @Test fun whatSomebodyKeepsStaysOut() {
        fun row(text: String, at: Int) = RawNode("LinearLayout", id = "row", bounds = box(0, at, w, at + 100), clickable = true, children = listOf(words(text, at)))
        val list = RawNode("RecyclerView", bounds = box(0, 900, w, 2_200), scrollable = true, scrollActions = down, children = listOf("Gifts", "Recent", "Returns", "Dinner with Ann", "Trip to Rome").mapIndexed { i, it -> row(it, 900 + i * 110) })
        val home = page("Filters", "Sort", "Help", more = listOf(list))
        val note = page("Share", more = listOf(words("Gifts", 100), words("Questions", 700), words("Size", 800)))
        val map = Request(null).open().see(home).press("Gifts").see(home).also { it.use.step(UseNotes.Step(ScreenReader.walk(list).first { n -> n.children.any { it.text == "Gifts" } }, false, true)) }.see(note).map()!!
        val all = map.pages.flatMap { p -> p.names.map { it.text } + p.name + p.leads.map { it.first } }
        for (private in listOf("Gifts", "GIFTS", "Recent", "Returns", "Dinner with Ann", "Questions", "Size")) assertFalse(private, private in all)
        assertEquals("its page is that of an entry", listOf(OwnPage.Kind.START, OwnPage.Kind.ENTRY), map.pages.map { it.kind })
        assertTrue(map.text, "An entry leads to ENTRY." in map.text && "ENTRY\nButtons: “Share”." in map.text)
        val again = Request(map).open().see(home).also { it.use.step(UseNotes.Step(ScreenReader.walk(list).first { n -> n.children.any { it.text == "Trip to Rome" } }, false, true)) }.see(page("Share", "Tracking", "About", more = listOf(words("Trip to Rome", 100)))).map()!!
        assertEquals("one example is enough", 2, again.pages.size)
    }

    /** What the owner wrote by hand, or a map that came with the app: its sentences stay, and say more than names. */
    @Test fun sentencesOfAnOlderMapStay() {
        val old = OwnMap.read("Fir", "lab.fir", "Fir", 1, "1", "HOME\nOn top: “Filters”, “Sort”, “Help”, “Offers”. An offer is an advertisement.")
        val same = Request(old).open().see(page("Filters", "Sort", "Help", "Offers", "Gifts")).map()!!
        assertEquals(old.text to "2", same.text to same.pages.single().version)
        val less = Request(old).open().see(page("Filters", "Sort", "Help", "Gifts")).map()!!
        assertEquals("only a run writes them anew", old.text to "1", less.text to less.pages.single().version)
    }

    /** App maps and Memory are two features, and use teaches the maps also while Memory is off. It is no oversight. */
    @Test fun memoryHasNoSayInWhatUseTeaches() {
        for (name in listOf("UseNotes", "UseLearner", "MapUse", "AppMapBook")) assertFalse(name, Regex("rememberFacts|personalMemory|PersonalMemory").containsMatchIn(java.io.File("src/main/java/dev/airhand/phone/$name.kt").readText()))
    }

    /** After a call, or a minute, what was seen is gone. */
    @Test fun whatWasSeenIsNotKeptForLong() {
        val notes = UseNotes({ 100 })
        for (at in listOf(10L, 50L, 90L)) notes.seen(page("Filters").windows, "Fir", w, h, at, 300)
        notes.forget(50)
        assertEquals(listOf(50L, 90L), notes.take().map { (it as UseNotes.Seen).at })
        notes.seen(page("Filters").windows, "Fir", w, h, 10, 300); notes.forget(50)
        assertFalse(notes.any())
    }

    @Test fun whileARequestRunsOnlyReferencesAreHeld() {
        var now = 1_000L
        var told = 0
        val notes = UseNotes({ now }) { told++ }
        val node = button("Filters", 100)
        val windows = page("Filters").windows
        notes.seen(windows, "Fir", w, h, 900, 300)
        now = 1_200; notes.rest(800); now = 1_600; notes.rest(950)
        assertFalse("something moved after it was read", (notes.take().single() as UseNotes.Seen).still)
        notes.seen(windows, "Fir", w, h, 1_600, 300); now = 2_200; notes.rest(1_500); notes.step(node, false); notes.step(node, false); notes.seen(windows, "Fir", w, h, 2_300, 300); notes.went()
        val events = notes.take()
        assertSame("nothing is copied", windows, (events[0] as UseNotes.Seen).windows)
        assertEquals("the step that was carried out", listOf(false, true), events.filterIsInstance<UseNotes.Step>().map { it.went })
        assertEquals(listOf(true, false), events.filterIsInstance<UseNotes.Seen>().map { it.still })
        repeat(100) { notes.seen(windows, "Fir", w, h, now, 1_000) }
        assertEquals("no more than there is room for", 20, notes.take().size)
        assertEquals("UseNotes Seen Step", "$notes ${events[0]} ${events[1]}")
        val began = System.nanoTime(); repeat(10_000) { notes.rest(now); notes.step(node, false) }
        assertTrue("a step costs next to nothing", (System.nanoTime() - began) / 10_000 < 100_000)
    }
}
