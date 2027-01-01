package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** What an app keeps for somebody stays out of a map, also under a name that the app was built with. */
class MapListsTest {
    private val w = 1080
    private val h = 2400
    private val own = setOf("Notes", "Taxes", "Family", "Finance", "Search notes", "New note", "Settings", "Network & internet", "Connected devices", "Apps", "Notifications", "Battery", "Storage", "Sound", "Display",
        "Privacy", "Location", "Reply", "Inbox", "Sent", "Trash", "Starred", "Filters", "Sort by", "Add to basket", "Buy now", "Reviews", "Home", "Orders", "You", "Help", "Delete", "Pin", "Archive", "Compose")
    private val people = MapLabels.words(listOf("Ann Family", "Ben Trash"))
    private fun box(l: Int, t: Int, r: Int, b: Int) = listOf(l, t, r, b)
    private fun page(vararg nodes: RawNode) = MapSight(listOf(RawWindow("app", "lab.fir", "", RawNode("FrameLayout", bounds = box(0, 0, w, h), children = nodes.toList()), focused = true)), w, h)
    private fun words(text: String, at: Int, high: Int = 60) = RawNode("TextView", text = text, bounds = box(40, at, 1000, at + high))
    /** A row of a list, as most apps build it: pressed as a whole, its name first and more below. */
    private fun row(text: String, at: Int, below: String = "", id: String = "row") = RawNode("LinearLayout", id = id, viewId = "lab.fir:id/$id", bounds = box(0, at, w, at + 150), clickable = true,
        children = listOfNotNull(words(text, at), below.takeIf { it.isNotEmpty() }?.let { words(it, at + 70) }))
    private fun rows(vararg texts: String) = texts.mapIndexed { i, it -> row(it, 300 + i * 150) }
    private fun list(children: List<RawNode>, role: String = "RecyclerView") = RawNode(role, id = "list", bounds = box(0, 300, w, 2_200), scrollable = true, children = children)
    private fun button(text: String, id: String = "", at: Int = 100) = RawNode("Button", id = id, viewId = if (id.isEmpty()) "" else "lab.fir:id/$id", text = text, bounds = box(0, at, 300, at + 100), clickable = true)
    private fun labels(known: Set<String> = emptySet(), texts: Set<String> = own) = MapLabels(texts, known, setOf("Tab"))
    private fun names(sight: MapSight, known: Set<String> = emptySet(), example: Boolean = false) = labels(known).of(sight, below = false, example = example).map { it.text }
    private val mine = arrayOf("Taxes", "Family", "Finance", "Dinner with Ann", "Trip to Rome")

    @Test fun reviewRepeatedPersonalRowsCountAsSeparateEntries() {
        // Two of eleven entries are foreign. They happen to have the same title.
        val rows = rows("Taxes", "Family", "Finance", "Home", "Privacy", "Help", "Storage", "Orders", "Location", "Cedar trip", "Cedar trip")
        val sight = page(button("New note"), list(rows))
        assertEquals(listOf("New note"), names(sight))
    }

    @Test fun aListOfSomebodysIsLeftOutAsAWhole() {
        for (kind in listOf("RecyclerView", "ListView", "ScrollView")) assertEquals(kind, listOf("New note", "Settings"), names(page(button("New note"), list(rows(*mine), kind), button("Settings", at = 2_250))))
        // In a page that is drawn in another way, also where the list does not scroll.
        assertEquals(listOf("New note"), names(page(button("New note"), RawNode("View", bounds = box(0, 300, w, 2_200), children = mine.mapIndexed { i, it -> RawNode("View", bounds = box(0, 300 + i * 150, w, 450 + i * 150), clickable = true, children = listOf(words(it, 300 + i * 150))) }))))
        // With what stands in each of its entries, and with entries that are not pressed.
        val cards = mine.mapIndexed { i, it -> RawNode("LinearLayout", bounds = box(0, 300 + i * 300, w, 580 + i * 300), children = listOf(words(it, 300 + i * 300), button("Pin", at = 400 + i * 300), button("Delete", at = 480 + i * 300))) }
        assertEquals(listOf("New note"), names(page(button("New note"), list(cards))))
    }

    @Test fun aMenuOfTheAppsOwnWordsStays() {
        val menu = arrayOf("Network & internet", "Connected devices", "Apps", "Notifications", "Battery", "Storage", "Sound", "Display", "Privacy", "Location")
        for (kind in listOf("RecyclerView", "ListView", "ScrollView")) assertEquals(kind, menu.toList(), names(page(list(rows(*menu), kind))))
        assertEquals("how each stands now is not its name", menu.toList(), names(page(list(menu.mapIndexed { i, it -> row(it, 300 + i * 150, "Fir-Net $i") }))))
        assertEquals("one in ten may be another's, and stays out itself", menu.drop(1), names(page(list(rows("Marta Quill", *menu.drop(1).toTypedArray())))))
        assertEquals("two are too many", emptyList<String>(), names(page(list(rows("Marta Quill", "Fir-Net", *menu.drop(1).toTypedArray())))))
    }

    @Test fun aWordOfSomebodysNameNeedsATabOrAButtonOfTheAppsOwn() {
        val menu = page(list(rows("Settings", "Family", "Help")))
        assertEquals(listOf("Settings", "Family", "Help"), names(menu))
        assertEquals(listOf("Settings", "Help"), names(menu, people))
        assertEquals("a button without an id", emptyList<String>(), names(page(button("Family")), people))
        assertEquals("one the app gave an id", listOf("Family"), names(page(button("Family", "family_button")), people))
        assertEquals("the same id twice, as in a list", emptyList<String>(), names(page(button("Family", "chip"), button("Trash", "chip", 300)), people))
        assertEquals("an id that is not the app's", emptyList<String>(), names(page(RawNode("Button", id = "family", viewId = "family", text = "Family", clickable = true, bounds = box(0, 0, 100, 100))), people))
        val strip = RawNode("LinearLayout", bounds = box(0, 2_250, w, h), children = listOf("Inbox", "Trash", "You").mapIndexed { i, it -> RawNode("FrameLayout", text = it, bounds = box(i * 360, 2_250, i * 360 + 360, h), clickable = i > 0, selected = i == 0) })
        assertEquals("a tab", listOf("Inbox", "Trash", "You"), names(page(strip), people))
    }

    @Test fun whereANoteOrAMessageIsOpenListsAndTheTitleStayOut() {
        val note = arrayOf(words("Taxes", 100), button("Archive", at = 200), list(rows("Finance", "Help")))
        assertEquals(listOf("Taxes", "Archive", "Finance", "Help"), names(page(*note)))
        assertEquals("opened from a list", listOf("Archive"), names(page(*note), example = true))
        assertEquals("a field to write in", listOf("Archive"), names(page(*note, RawNode("EditText", id = "body", text = "", bounds = box(0, 2_250, w, h), editable = true))))
        assertEquals("a long text", listOf("Archive"), names(page(words("Taxes", 100), button("Archive", at = 200), words("For the year that is gone I still need all of these. ".repeat(9), 300, 1_200))))
        assertEquals("a search field is none to write in", listOf("Taxes", "Archive", "Search notes", "Finance", "Help"), names(page(words("Taxes", 100), button("Archive", at = 200), RawNode("EditText", id = "search", hint = "Search notes", bounds = box(0, 0, w, 90), editable = true), list(rows("Finance", "Help")))))
    }

    @Test fun aListThatShowsFurtherDownWhoseItIsTakesBackWhatStoodHere() {
        val page = MapPage(1, false)
        fun take(sight: MapSight) = page.take(labels().read(sight, false))
        take(page(button("New note"), list(rows("Taxes", "Family", "Finance"))))
        assertEquals(setOf("New note", "Taxes", "Family", "Finance"), page.labels.keys.toSet())
        take(page(button("New note"), list(rows("Finance", "Dinner with Ann", "Trip to Rome"))))
        assertEquals(setOf("New note"), page.labels.keys.toSet())
        take(page(list(rows("Taxes", "Family"))))
        assertEquals("and it stays so", setOf("New note"), page.labels.keys.toSet())
        assertEquals(setOf("Taxes", "Family", "Finance"), page.held.toSet())
    }

    @Test fun whatAnOlderMapTookFromSuchAListGoes() {
        val start = MapPage(1, false).apply { ways += "https://fir.example/notes"; raw += setOf("New note", "Settings", *mine); take(labels().read(page(button("New note"), button("Settings", at = 2_250), list(rows(*mine))), false)) }
        val found = MapFound(listOf(start), emptyList(), emptySet(), "done", null, 1, emptySet())
        val old = "NOTES\nButtons: “New note”. Entries: “Taxes”, “Family”.\n“Taxes” leads to TAXES.\n\nTAXES\nOpen: “Taxes” on NOTES\nButtons: “Archive”."
        fun ran(before: OwnMap?) = checkNotNull(MapMerge.ran(before, "Fir", "lab.fir", "", found, emptyMap(), "2", 2)).text
        val text = ran(OwnMap.read("Fir", "lab.fir", "", 1, "1", old))
        assertFalse(text, Regex("(?i)taxes|family|finance").containsMatchIn(text))
        assertTrue(text, "“New note”" in text)
        assertFalse(ran(null).contains("Taxes"))
    }

    /** What the rule costs: a shop and three invented apps, each name that a map had before and has no more. */
    @Test fun whatIsLost() {
        fun lost(sight: MapSight, example: Boolean = false) = labels(people).let { l -> l.read(sight, false, example).first.map { it.text } - l.of(sight, false, example).map { it.text }.toSet() }
        fun product(i: Int) = RawNode("LinearLayout", id = "product", bounds = box(0, 400 + i * 400, w, 780 + i * 400), clickable = true, children = listOf(words("Copper kettle ${'a' + i}", 400 + i * 400), words("$1${i}.00", 480 + i * 400), button("Add to basket", at = 600 + i * 400)))
        val shop = page(button("Filters", "filters"), button("Sort by", "sort", 200), list((0..3).map(::product)))
        assertEquals("a shop's results: the button on each product", listOf("Add to basket"), lost(shop))
        val product = page(RawNode("ScrollView", bounds = box(0, 0, w, h), scrollable = true, children = listOf(RawNode("LinearLayout", bounds = box(0, 0, w, h), children = listOf(words("Copper kettle", 100), words("Reviews", 300), button("Add to basket", at = 500), button("Buy now", at = 700))))))
        assertEquals("its product: a heading", listOf("Reviews"), lost(product, example = true))
        val notes = page(button("New note", "new"), list(rows(*mine)))
        assertEquals("notes: their names", listOf("Taxes", "Family", "Finance"), lost(notes))
        val mail = page(button("Compose", "compose"), list(rows("Inbox", "Starred", "Sent", "Archive", "Trash")))
        assertEquals("mail: a folder with a word of a name", listOf("Trash"), lost(mail))
        val settings = page(list(rows("Network & internet", "Connected devices", "Apps", "Notifications", "Battery", "Storage", "Sound", "Display", "Privacy", "Location")))
        assertEquals("settings: nothing", emptyList<String>(), lost(settings))
    }
}
