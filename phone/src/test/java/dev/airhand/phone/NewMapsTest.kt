package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Several apps in one run, what each has to tell, and the words of the page with the app maps. */
class NewMapsTest {
    private fun choice(name: String, mapped: Boolean = false, pages: Int = 0, updated: Boolean = false) =
        MapPages.Choice(name, "lab." + name.lowercase(), AppNames.Entry(name, "lab." + name.lowercase(), "a"), mapped, true, pages, updated)
    private val map = OwnMap.read("Fir", "lab.fir", "Fir", 1_798_000_000_000, "1.0", "HOME\n“Filters”")
    private fun found(pages: Int, basket: Boolean = false, surprise: MapSurprise? = null, unsure: Set<String> = emptySet()) =
        MapFound(List(pages) { MapPage(it + 1, false) }, emptyList(), emptySet(), "done", surprise, 1, emptySet(), basket, unsure)

    // ---- The run

    @Test fun oneAppAfterTheOther() {
        val old = AppMap.of(map)
        val round = MapRound(listOf(choice("Fir") to old, choice("Oak") to null, choice("Elm") to null))
        val lines = mutableListOf<String>()
        while (true) {
            val (app, before) = round.now ?: break
            assertSame("each is renewed from its own map", if (app.label == "Fir") old else null, before)
            lines += round.line()(14)
            round.end(app.label != "Oak")
        }
        assertEquals(listOf("Fir · 1 of 3 · 14 screens", "Oak · 2 of 3 · 14 screens", "Elm · 3 of 3 · 14 screens"), lines)
        assertEquals(3, round.ended)
        assertEquals("only those that have a map now", 2, round.mapped)
        assertEquals(listOf("1 app has been mapped", "2 apps have been mapped"), listOf(1, 2).map(MapPages::done))
    }

    @Test fun theLineUnderTheIcon() {
        val one = MapRound(listOf(choice("Fir") to null)).line()
        assertEquals("one app: as before", listOf("Mapping", "Mapping · 1 screen", "Mapping · 2 screens"), listOf(0, 1, 2).map(one))
        val two = MapRound(listOf(choice("Fir") to null, choice("Oak") to null))
        val first = two.line()
        assertEquals(listOf("Fir · 1 of 2", "Fir · 1 of 2 · 1 screen"), listOf(0, 1).map(first))
        two.end(true)
        assertEquals("a line belongs to its app", "Fir · 1 of 2 · 9 screens" to "Oak · 2 of 2", first(9) to two.line()(0))
        assertEquals("a long name leaves room for the count", "The Very Long Name of… · 1 of 2", MapRound(listOf(choice("The Very Long Name of an App") to null, choice("Oak") to null)).line()(0))
    }

    // ---- The card

    @Test fun nothingToTellIsNoCard() {
        val new = NewMap.of(choice("Fir"), map, found(18))
        assertSame(map, new.map)
        assertNull(new.note)
        assertEquals("nothing private in a log", "NewMap", "$new")
    }

    @Test fun withAMapTheCardSaysWhatTheOwnerMayHaveToPutRight() {
        val note = NewMap.of(choice("Fir"), map, found(3, basket = true, surprise = MapSurprise("Follow", "it looks different now"), unsure = setOf("Save for later"))).note!!
        assertEquals("lab.fir" to "Fir", note.app to note.title)
        assertEquals(listOf("Stopped. “Follow” changed something: it looks different now." to true, "Not clear what “Save for later” did." to false, MapPages.BASKET to false), note.lines)
    }

    @Test fun withoutANewMapItSaysWhyAndThatTheOldOneStays() {
        fun said(mapped: Boolean, found: MapFound?) = NewMap.of(choice("Fir", mapped), null, found).note!!.lines.joinToString(" ") { it.first }
        assertEquals(listOf("Couldn’t map this app. Try again.", "SpokenHand can’t read this app. There is no new map.", "Couldn’t find a button to press in this app. There is no new map.",
            "The example product is still in your cart. There is no new map."), listOf(null, found(0), found(1), found(2, basket = true)).map { said(false, it) })
        assertEquals(listOf("Couldn’t map this app. Try again. The old map stays.", "SpokenHand can’t read this app. The old map stays.", "Couldn’t find a button to press in this app. The old map stays.",
            "The example product is still in your cart. The old map stays."), listOf(null, found(0), found(1), found(2, basket = true)).map { said(true, it) })
        // The run changed something and ended before it knew enough for a map.
        val changed = NewMap.of(choice("Fir", true), null, found(1, surprise = MapSurprise("Follow", "it is on now"))).note!!
        assertEquals(listOf("Stopped. “Follow” changed something: it is on now." to true, "The old map stays." to false), changed.lines)
    }

    @Test fun aRefusedAiIsNoAppWithoutButtons() {
        val spent = "Your Anthropic credit is used up."
        fun said(found: MapFound?) = NewMap.of(choice("Fir", true), null, found, refusal = spent).note!!.lines.single().first
        assertEquals(listOf("$spent The old map stays.", "$spent The old map stays."), listOf(said(found(1)), said(null)))
        assertNull("a map that came nevertheless needs no word", NewMap.of(choice("Fir", true), map, found(3), refusal = spent).note)
    }

    // ---- The list

    @Test fun whatStandsBelowAName() {
        assertEquals(listOf("Dec 26 · 9 pages", "Dec 26 · 1 page", "Dec 26 · 9 pages · app was updated since", "3 pages from use", "3 pages from use", ""),
            listOf(MapPages.state(true, 9, false, "Dec 26"), MapPages.state(true, 1, false, "Dec 26"), MapPages.state(true, 9, true, "Dec 26"), MapPages.state(false, 3, false, "Dec 26"), MapPages.state(false, 3, true, "Dec 26"), MapPages.state(false, 0, false, "Dec 26")))
    }

    @Test fun aMapSaysWhenItWasMade() {
        assertEquals(listOf("Today, 2:28 PM", "Yesterday", "Dec 26"), listOf("Today, 2:28 PM", "Yesterday", "Dec 26").map { near -> MapPages.day(5, false) { near } })
        assertEquals(listOf("Mapped today, 2:28 PM", "Mapped yesterday", "Mapped Dec 26"), listOf("Today, 2:28 PM", "Yesterday", "Dec 26").map { near -> MapPages.day(5, true) { near } })
        assertEquals(listOf("Came with SpokenHand", "Came with SpokenHand"), listOf(false, true).map { MapPages.day(0, it) { "Dec 31, 1969" } })
    }

    @Test fun mappedAppsStandAboveTheOthersAndAnEmptyPartIsLeftOut() {
        val fir = choice("Fir", true, 9); val oak = choice("Oak"); val ash = choice("Ash", pages = 3)
        assertEquals(listOf("Mapped", fir, "Not mapped yet", ash, oak), MapPages.sections(listOf(ash, fir, oak)))
        assertEquals(listOf("Not mapped yet", oak), MapPages.sections(listOf(oak)))
        assertTrue(MapPages.sections(emptyList()).isEmpty())
    }

    /** It can still be read and deleted, but no run can open its app. */
    @Test fun theMapOfAnAppThatIsGoneStaysInTheList() {
        val names = AppNames.names(listOf(AppNames.Entry("Oak", "lab.oak", "a"))) { it }
        val all = MapPages.choices(names, mapOf(map.app to AppMap.of(map)), "me") { "" }
        assertEquals(listOf("Fir true false 1", "Oak false true 0"), all.map { "${it.label} ${it.mapped} ${it.readable} ${it.pages}" })
    }

    @Test fun whatItTakesAndWhatTheButtonSays() {
        assertEquals(listOf("", "About 7 minutes and $0.30", "About 21 minutes and $0.90", "About 70 minutes and $3.00"), listOf(0, 1, 3, 10).map(MapPages::estimate))
        fun button(new: Int, old: Int) = MapPages.button(List(new) { choice("N$it", pages = it) } + List(old) { choice("O$it", true, 4) })
        assertEquals(listOf("Map app(s)", "Map 1 app", "Map 2 apps", "Update 1 map", "Update 2 maps", "Map 1 app, update 2 maps", "Map 2 apps, update 1 map"),
            listOf(button(0, 0), button(1, 0), button(2, 0), button(0, 1), button(0, 2), button(1, 2), button(2, 1)))
    }

    // ---- One map

    @Test fun anOlderPageSaysItsVersionBehindItsName() {
        assertEquals("SETTINGS · version 2026.48\nEntries: “General”." to 8, MapPages.part(MapText.Shown("SETTINGS\nEntries: “General”.", "2026.48")))
        assertEquals("START\nButtons: “Create”." to 5, MapPages.part(MapText.Shown("START\nButtons: “Create”.", null)))
        assertEquals("a sentence is no name", 0, MapPages.part(MapText.Shown("On most pages: the tabs “Home”.", null)).second)
    }
}
