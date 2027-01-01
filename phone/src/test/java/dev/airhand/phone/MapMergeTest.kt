package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** One map per app: what a run does to the map that was there, and what the planner gets of many pages. */
class MapMergeTest {
    private fun page(n: Int, vararg labels: String, ways: List<String> = emptyList(), raw: List<String> = emptyList(), example: Boolean = false, below: List<String> = emptyList(), tab: String = "") = MapPage(n, example).apply {
        labels.forEach { this.labels[it] = MapLabel(it, MapLabel.Kind.BUTTON) }
        below.forEach { this.labels[it] = MapLabel(it, MapLabel.Kind.ENTRY, below = true) }
        this.ways += ways
        this.raw += labels.toList() + raw + below
        top = labels.toSet()
        whole = true
        this.tab = tab
    }
    private fun found(vararg pages: MapPage, tabs: List<String> = emptyList(), tried: Set<String> = emptySet(), skipped: Set<String> = emptySet()) = MapFound(pages.toList(), tabs, tried, "done", null, 3, skipped)
    private fun named(vararg names: Pair<Int, String>) = names.associate { (n, name) -> n to MapText.Named(name, emptyList()) }
    private fun ran(old: OwnMap?, run: MapFound, given: Map<Int, MapText.Named> = emptyMap(), version: String = "2", at: Long = 2) = MapMerge.ran(old, "Fir", "lab.fir", "Fir", run, given, version, at)!!
    private fun OwnMap.page(name: String) = pages.single { it.name == name }
    private val search = "https://fir.example/s?k={words}"

    /** Home with its filters, help and orders, and the results of a search. */
    private fun first(): OwnMap {
        val filters = page(2, "Brand", "Price", ways = listOf("“Filters” on")); val help = page(3, "Write to us", "Questions", ways = listOf("“Help” on")); val product = page(4, "Buy now", "Sold by", ways = listOf("an entry on"), example = true)
        val home = page(1, "Filters", "Help", "Sort").apply { leads["Filters"] = filters; leads["Help"] = help }
        product.from = home
        return ran(null, found(home, filters, help, product, page(5, "Newest first", ways = listOf(search)), tried = setOf(search)), named(1 to "HOME", 2 to "FILTERS", 3 to "HELP", 4 to "PRODUCT", 5 to "RESULTS"), "1", 1)
    }

    @Test fun secondReviewAnUnfinishedRunKeepsNamesThatMovedBelowTheFold() {
        val first = ran(null, found(page(1, "Filters", "Sort", "Help", "Settings", "Offers")), named(1 to "HOME"), "1", 1)
        val top = page(1, "Filters", "Sort", "Help", "Settings").apply { whole = false }
        val next = ran(first, found(top))
        // The page says itself that its rest is older. The app was mapped again, so the note is gone.
        assertTrue(next.text, "Offers" in next.text && !next.page("HOME").current("2") && !next.updated("2"))
    }

    @Test fun reviewARunEndingAboveTheBottomKeepsTheUnseenNames() {
        val home = page(1, "Filters", "Sort", below = listOf("Help"))
        val help = page(2, "Questions")
        home.leads["Help"] = help
        val old = ran(null, found(home, help), named(1 to "HOME", 2 to "HELP"), "1", 1)
        // A run has already pressed a control but cannot get to the end of this list.
        val partial = page(1, "Filters", "Order by").apply { whole = false }
        val updated = ran(old, found(partial))
        assertEquals("The lower name and its version still matter", true to "1",
            updated.page("HOME").let { p -> p.names.any { it.text == "Help" && it.below } to p.lower })
    }

    @Test fun everyPageKnowsItsVersionItsDayAndWhereItIsFrom() {
        val map = first()
        assertEquals(listOf("HOME", "FILTERS", "HELP", "PRODUCT", "RESULTS"), map.pages.map { it.name })
        assertEquals(setOf(Triple("1", 1L, true)), map.pages.map { Triple(it.version, it.at, it.byRun) }.toSet())
        assertEquals("the day of the run", 1L, map.ran)
        assertTrue(map.mapped && !map.updated("1") && map.updated("2") && !map.updated(""))
    }

    @Test fun whatIsSeenAgainIsReplaced() {
        val filters = page(2, "Brand", "Size", ways = listOf("“Filters” on"))
        val home = page(1, "Filters", "Help", "Order by").apply { leads["Filters"] = filters }
        val map = ran(first(), found(home, filters), named(1 to "START", 2 to "CHOOSE"))
        assertEquals("a page keeps its name", listOf("HOME", "FILTERS", "HELP", "PRODUCT", "RESULTS"), map.pages.map { it.name })
        assertEquals(listOf("Filters", "Help", "Order by"), map.page("HOME").names.map { it.text })
        assertEquals(listOf("Brand", "Size"), map.page("FILTERS").names.map { it.text })
        assertEquals("the others were not reached", listOf("2", "2", "1", "1", "1"), map.pages.map { it.version })
        assertTrue("the way to them is still told", "“Help” leads to HELP" in map.text && "Open: “Help” on HOME" in map.text)
    }

    /** Unreachable pages from an older version must not trigger another update after a fresh run. */
    @Test fun theNoteGoesWithARunAlsoWhenOldPagesWereNotReached() {
        val map = ran(first(), found(page(1, "Filters", "Help", "Order by")), named(1 to "START"))
        assertEquals("some pages are older", setOf("1", "2"), map.pages.map { it.version }.toSet())
        assertFalse("the app was mapped in this version", map.updated("2"))
        assertTrue("the next update of the app", map.updated("3"))
        assertEquals("nothing was seen, nothing changes", map, ran(map, found()))
    }

    @Test fun aPageGoesOnlyWhereTheRunSawThatItIsGone() {
        fun names(run: MapFound) = ran(first(), run).pages.map { it.name }
        val all = listOf("HOME", "FILTERS", "HELP", "PRODUCT", "RESULTS")
        assertEquals("Help is no longer on the first page", all - "HELP", names(found(page(1, "Filters", "Sort"))))
        assertEquals("it is there and was not pressed", all, names(found(page(1, "Filters", "Help", "Sort"))))
        assertEquals("its address leads nowhere", all - "RESULTS", names(found(page(1, "Filters", "Help", "Sort"), tried = setOf(search))))
        assertEquals("the page was not read to its end", all, names(found(page(1, "Filters", "Help", "Sort").apply { whole = false })))
        assertEquals("nothing was reached", all, names(found()))
        assertEquals("the end of a long page was not reached", listOf("HOME", "HELP"), ran(ran(null, found(page(1, "Sort", below = listOf("Help")).apply { leads["Help"] = page(2, "Questions") }, page(2, "Questions")).let { run -> run.pages[0].leads["Help"] = run.pages[1]; run }, named(1 to "HOME", 2 to "HELP"), "1", 1),
            found(page(1, "Sort").apply { whole = false })).pages.map { it.name })
    }

    @Test fun whatWasOnlyReachedThroughAPageThatIsGoneGoesWithIt() {
        val deep = page(3, "Refunds"); val help = page(2, "Questions").apply { leads["Questions"] = deep }; val home = page(1, "Help", "Sort").apply { leads["Help"] = help }
        val map = ran(null, found(home, help, deep), named(1 to "HOME", 2 to "HELP", 3 to "QUESTIONS"), "1", 1)
        assertEquals(listOf("HOME"), ran(map, found(page(1, "Sort"))).pages.map { it.name })
    }

    @Test fun aPageThatMovedIsKnownByWhatStandsOnIt() {
        val old = ran(null, found(page(1, "More").apply { leads["More"] = page(2) }, page(2, "Ashes", "Birches", "Cedars", "Dogwoods", "Elms")), named(1 to "HOME", 2 to "TREES"), "1", 1)
        val now = ran(old, found(page(1, "All").apply { leads["All"] = page(2) }, page(2, "Ashes", "Birches", "Cedars", "Dogwoods", "Firs")))
        assertEquals(listOf("HOME", "TREES"), now.pages.map { it.name })
        assertEquals(old.pages.map { it.id }, now.pages.map { it.id })
    }

    /** A map that was kept as one text is read and shown as before, and renewed page by page. */
    @Test fun anOldMapStaysAsItWasUntilAPageIsSeen() {
        val text = first().text
        for (one in listOf(text, AppMaps.all.first().text, "HOME\n“Old button”\n“Older button”", "Just words.", "RESULTS\nOpen: $search\n\nHOME\nButtons: “Help”.\n\nOn most pages: the tabs “Home”, “Cart” and a field.")) {
            val map = OwnMap.read("Fir", "lab.fir", "Fir", 1, "1", one)
            assertEquals(one, map.text)
            assertEquals(one, MapText.shown(map, "1").joinToString("\n\n") { it.text })
            assertTrue(map.pages.all { it.version == "1" && it.byRun })
        }
        val old = OwnMap.read("Fir", "lab.fir", "Fir", 1, "1", text)
        assertEquals("its pages and ways are known", first().pages.map { Triple(it.name, it.kind, it.address) to it.leads }, old.pages.map { Triple(it.name, it.kind, it.address) to it.leads })
        val now = ran(old, found(page(1, "Filters", "Sort")))
        assertEquals(listOf("HOME", "FILTERS", "PRODUCT", "RESULTS"), now.pages.map { it.name })
        assertTrue("what the phone wrote itself is read as pages", old.pages.all { it.old.isEmpty() })
        assertTrue("what somebody wrote stays word for word", AppMaps.all.first().pages.pages.any { it.old.isNotEmpty() })
        assertTrue(now.text, "HOME\n“Filters” leads to FILTERS.\nAn entry leads to PRODUCT.\nButtons: “Sort”." in now.text)
        assertEquals("the page in Setup says which version", listOf("1", "1", "1"), MapText.shown(now, "2").mapNotNull { it.version })
    }

    /** A run puts its pages in the order in which it found them. */
    @Test fun aNewRunPutsItsPagesInItsOwnOrder() {
        val help = page(3, "Write to us", "Questions", ways = listOf("“Help” on")); val sizes = page(2, "Small", "Large", ways = listOf("“Sort” on"))
        val home = page(1, "Filters", "Help", "Sort").apply { leads["Help"] = help; leads["Sort"] = sizes }
        val map = ran(first(), found(home, sizes, help), named(2 to "SIZES"))
        assertEquals("and then what it did not reach", listOf("HOME", "SIZES", "HELP", "FILTERS", "PRODUCT", "RESULTS"), map.pages.map { it.name })
    }

    /** A run never presses New, Reply or Share, so they lead nowhere. What does lead on must not push them out of a full map. */
    @Test fun whatPeopleUseMostStandsInAFullMapAlsoIfItLeadsNowhere() {
        val ways = listOf("Settings", "Help", "Account", "Offers", "Labels", "Trash", "Archive")
        val rest = (2..60).map { i -> page(i, *(1..6).map { "Control ${'a' + i % 26}${'a' + i / 26} number ${'a' + it}" }.toTypedArray(), ways = if (i - 2 in ways.indices) listOf("“${ways[i - 2]}” on") else emptyList()) }
        val home = page(1, *ways.toTypedArray(), "New", "Share").apply { ways.forEachIndexed { i, way -> leads[way] = rest[i] } }
        val map = ran(null, found(home, *rest.toTypedArray()), mapOf(1 to MapText.Named("HOME", listOf("New", "Labels", "Share") + ways)))
        val told = map.text.substringBefore("\n\n")
        assertTrue(told, "Buttons: “New”, “Share”." in told && "“Labels” leads to" in told)
        assertTrue("the way to the others stands on their pages", "Open: “Settings” on HOME" in map.text)
        assertTrue(map.text.length <= OwnMap.MOST)
    }

    @Test fun thePlannerGetsTheStartTheTabsAndWhatIsUsedMost() {
        val names = { p: Int -> (1..14).map { "Control ${'a' + p % 26}${'a' + p / 26} number ${'a' + it}" } }
        val pages = (1..80).map { i -> OwnPage(i, "PLACE ${'A' + i % 26}${'A' + i / 26}", if (i == 1) OwnPage.Kind.START else OwnPage.Kind.PAGE, names(i).map { PageName(it, MapLabel.Kind.BUTTON) },
            if (i == 1) listOf("Orders" to 70, "Far" to 60) else emptyList(), version = "1", used = if (i in 50..52) i else 0) }
        val map = OwnMap("Fir", "lab.fir", "", pages, tabs = listOf("Home", "Orders"))
        val told = pages.filter { "${it.name}\n" in map.text + "\n" }.map { it.id }
        assertTrue("${map.text.length}", map.text.length in 1_500..2_000)
        assertTrue("$told", told.containsAll(listOf(1, 70, 50, 51, 52)) && told.size < 80)
        assertEquals("every page is kept and shown", 81, MapText.shown(map, "1").size)
        val began = System.nanoTime(); pages.indices.forEach { OwnMap("Fir", "lab.fir", "", pages.drop(it)).text }
        assertTrue("80 maps in ${(System.nanoTime() - began) / 1_000_000} ms", System.nanoTime() - began < 4_000_000_000)
    }
}
