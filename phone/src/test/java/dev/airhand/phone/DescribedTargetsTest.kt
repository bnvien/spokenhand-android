package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A control on a page the planner has not seen, by the other names it gave for it. All screens are invented. */
class DescribedTargetsTest {
    private val before = ScreenView("lab", "Lab", emptyList())
    private fun item(ref: Int, role: String, text: String, hint: String = "", editable: Boolean = false, secret: Boolean = false, enabled: Boolean = true) =
        ScreenItem(ref, role, text, hint, tappable = !editable, editable = editable, secret = secret, enabled = enabled,
            area = listOf(0, ref * 80, 1000, ref * 80 + 70), id = "id_$ref")
    private fun page(vararg items: ScreenItem) = ScreenView("lab", "Lab", items.toList())
    private fun step(label: String, vararg others: String, role: String = "button", text: String? = null) = DescribedStep(if (text == null) "Tap" else "Type",
        mapOf("op" to if (text == null) "Tap" else "Type", "target" to mapOf("label" to label, "role" to role, "others" to others.toList())) +
            if (text == null) emptyMap() else mapOf("text" to text, "submit" to false), "Working", Effect.NONE, before)
    private fun found(view: ScreenView, step: DescribedStep): Int? =
        (DescribedTargets.resolve(view, step, others = true) as? DescribedTargets.Result.Found)?.let { DescribedTargets.used(view, it)!!.ref }
    private fun miss(view: ScreenView, step: DescribedStep) = DescribedTargets.resolve(view, step, others = true) as DescribedTargets.Result.Miss

    @Test fun aPlannedNameCanFollowOneRowAcrossThePage() {
        val row = item(7, "row", "Vườn mai")
        val moved = row.copy(ref = 2, area = listOf(0, 80, 1000, 150))
        val from = page(row)
        val tap = Act.Tap(row.ref).apply { plannedTarget = step(row.text).target() }
        fun find(view: ScreenView, act: Act = tap) = DescribedTargets.plannedTap(act, from, view)
        assertNull(ScreenReader.shifted(row, page(moved)))
        assertEquals(moved, find(page(moved)))
        assertNull(find(page(moved), Act.Tap(row.ref)))
        assertNull(find(page(moved), tap.copy()))
        assertNull(find(page(moved, moved.copy(ref = 3, role = "button"))))
        assertNull(find(page(moved.copy(text = "Hồ sen"))))
        assertNull(find(page(moved.copy(secret = true))))
        assertNull(find(page(moved.copy(enabled = false))))
        assertNull(find(page(moved).copy(app = "elsewhere")))
        assertNull(find(page(moved).copy(window = "another")))
        assertNull(find(page(moved).copy(dialog = true)))
        assertNull(find(page(moved).copy(secret = true)))
    }

    @Test fun anotherNameFindsTheControlOnlyWhenAsked() {
        val view = page(item(1, "button", "Narrow down"), item(2, "button", "Sort"))
        val step = step("Filters", "Refine", "Narrow down")
        assertEquals(DescribedTargets.Why.NOT_FOUND, (DescribedTargets.resolve(view, step) as DescribedTargets.Result.Miss).why)
        val got = DescribedTargets.resolve(view, step, others = true) as DescribedTargets.Result.Found
        assertEquals(DescribedTargets.Way.OTHER_NAME, got.way)
        assertEquals(1, DescribedTargets.used(view, got)!!.ref)
    }

    @Test fun theFirstNameWinsAndNeedsNoOther() {
        val view = page(item(1, "button", "Narrow down"), item(2, "button", "Filters"))
        assertEquals(2, found(view, step("Filters", "Narrow down")))
        assertEquals(DescribedTargets.Way.LABEL, (DescribedTargets.resolve(view, step("Filters", "Narrow down")) as DescribedTargets.Result.Found).way)
    }

    /** The order of the names is a guess, so it never decides between two controls. */
    @Test fun twoControlsWithOneNameEachAreAMiss() {
        val view = page(item(1, "button", "Refine"), item(2, "button", "Narrow down"))
        val got = miss(view, step("Filters", "Refine", "Narrow down"))
        assertEquals(DescribedTargets.Why.SEVERAL, got.why)
        assertEquals(DescribedTargets.Why.SEVERAL, miss(page(item(1, "row", "Refine"), item(2, "button", "Narrow down")), step("Filters", "Refine", "Narrow down")).why)
    }

    @Test fun aPointOrRoleOnlyBreaksATieOnThePageThatWasShown() {
        val page = page(item(1, "row", "Birch"), item(2, "button", "Birch"))
        val step = step("Birch")
        val pointed = step.copy(act = mapOf("op" to "Tap", "target" to mapOf("label" to "Birch", "role" to "button", "x" to 30, "y" to 100)))
        assertEquals(1, found(page, pointed.copy(from = page)))
        assertEquals(2, found(page, step.copy(from = page)))
        for (target in listOf(step, pointed)) assertEquals(DescribedTargets.Why.SEVERAL, miss(page, target).why)
        assertEquals(DescribedTargets.Why.NOT_FOUND, miss(page(item(1, "button", "")), pointed).why)
        assertEquals(1, found(page(item(1, "button", "White Birch stand")), step))
        assertNull(found(page(item(1, "button", "Birchwood")), step))
    }

    @Test fun aTitleOverTwoButtonsDoesNotPickTheSmallerOneOrAnAlternateName() {
        val title = item(1, "text", "Dawn").copy(tappable = false)
        val small = item(2, "button", "").copy(area = title.area)
        val large = item(3, "button", "").copy(area = listOf(0, 50, 1000, 175))
        val view = page(title, small, large, item(4, "button", "Morning"))
        assertEquals(DescribedTargets.Why.SEVERAL, miss(view, step("Dawn", "Morning")).why)
        assertEquals(2, found(page(title.copy(within = 2), small, large), step("Dawn")))
    }

    @Test fun anotherNameIsTheWholeNameOrTheTitle() {
        assertEquals(1, found(page(item(1, "row", "Opening times · Closed now")), step("Hours", "Opening times", role = "row")))
        assertNull(found(page(item(1, "row", "Corner shop · Open")), step("Hours", "Open", role = "row")))
        assertNull(found(page(item(1, "button", "Open the map")), step("Hours", "Open")))
        assertNull(found(page(item(1, "button", "Openings")), step("Hours", "Open")))
    }

    @Test fun anotherLanguageWorksTheSameWay() {
        assertEquals(1, found(page(item(1, "button", "Bộ lọc"), item(2, "button", "Sắp xếp")), step("Filters", "BỘ LỌC", "Lọc")))
    }

    @Test fun aMissNamesTheClosestControls() {
        val note = miss(page(item(1, "button", "Sort"), item(2, "button", "Price filters"), item(3, "button", "Clear all filters"),
            item(4, "field", "my secret words", "Search filters", editable = true), item(5, "field", "", "Filters code", editable = true, secret = true)),
            step("All filters now", "Refine")).note
        assertTrue(note, note.endsWith("Closest there: “Clear all filters”, “Price filters”, “Search filters”."))
        assertFalse(miss(page(item(1, "button", "Sort")), step("Filters", "Refine")).note.contains("Closest"))
    }

    @Test fun secretFieldsDisabledControlsAndPrivatePagesStayOutOfReach() {
        assertNull(found(page(item(1, "field", "", "Passcode", editable = true, secret = true)), step("PIN", "Passcode", role = "field", text = "x")))
        assertNull(found(page(item(1, "button", "Refine", enabled = false)), step("Filters", "Refine")))
        val hidden = page(item(1, "button", "Refine")).copy(secret = true)
        assertEquals(DescribedTargets.Why.PRIVATE, miss(hidden, step("Filters", "Refine")).why)
    }

    private fun type(label: String, vararg others: String) = step(label, *others, role = "field", text = "blue kettle")
    private fun bar(text: String) = page(item(1, "field", text, "Search or type web address", editable = true))

    @Test fun aFieldThatHoldsTextNeedsItsWholeName() {
        val got = miss(bar("shop.example/kettles"), type("Search"))
        assertEquals(DescribedTargets.Why.FILLED, got.why)
        assertEquals(DescribedTargets.Why.FILLED, (DescribedTargets.resolve(bar("shop.example/kettles"), type("Search")) as DescribedTargets.Result.Miss).why)
        assertFalse("shop.example" in got.note)
        // Named in full, by the first name or another one.
        assertEquals(1, found(bar("shop.example/kettles"), type("Search or type web address")))
        assertEquals(1, found(bar("shop.example/kettles"), type("Address bar", "Search or type web address")))
        assertEquals(1, found(bar("shop.example/kettles"), type("Search", "Search or type web address")))
        // What is typed in a field is not its name.
        assertEquals(DescribedTargets.Why.FILLED, miss(bar("search"), type("Search")).why)
        assertEquals(1, found(bar(""), type("Search")))
    }

    /** Searching again where the box still holds the last search. */
    @Test fun anOldSearchIsReplaced() {
        for (hint in listOf("Search products", "Search in this shop", "Type to search", "Search messages"))
            assertEquals(hint, 1, found(page(item(1, "search", "red kettle", hint, editable = true)), type("Search")))
        val generic = page(item(1, "field", "red kettle", "Search products", editable = true))
        assertEquals(DescribedTargets.Why.FILLED, miss(generic, type("Search")).why)
        assertEquals(1, found(generic, type("Search products")))
        assertEquals("By its resource", 1, found(page(item(1, "field", "red kettle", "Find search results here", editable = true).copy(id = "search_src_text")), type("Search")))
    }

    @Test fun anythingElseThatHoldsTextStaysAsItIs() {
        fun closed(why: String, field: ScreenItem, app: String = "lab") = assertEquals(why, DescribedTargets.Why.FILLED, miss(page(field).copy(app = app), type("Search")).why)
        closed("an address bar", item(1, "field", "red kettle", "Search or type web address", editable = true))
        closed("an address bar by its address", item(1, "field", "https://shop.example/kettles", "Search with the browser", editable = true))
        closed("the same without its beginning", item(1, "field", "shop.example", "Search with the browser", editable = true))
        closed("a browser's own field", item(1, "field", "red kettle", "Search anything", editable = true).copy(viewId = "com.android.chrome:id/url_bar"), "com.android.chrome")
        closed("a draft that mentions it", item(1, "field", "Dear Sam", "Message, or search for a sticker in chat", editable = true))
        closed("another field", item(1, "field", "Mira", "Name on the search warrant", editable = true))
        // Pasting puts a text beside the old one, so it needs the field named in full as before.
        val paste = DescribedStep("Paste", mapOf("op" to "Paste", "target" to mapOf("label" to "Search", "role" to "field", "others" to emptyList<String>()), "where" to "all"), "Working", Effect.NONE, before)
        assertEquals(DescribedTargets.Why.FILLED, miss(page(item(1, "field", "red kettle", "Search products", editable = true)), paste).why)
    }

    @Test fun aMessageBoxWithADraftIsFoundAsBefore() {
        assertEquals(1, found(page(item(1, "field", "See you at", "Message", editable = true)), type("Message")))
        assertEquals(1, found(page(item(1, "field", "See you at", "Message", editable = true)), type("Text message", "Message")))
    }

    /** On the page the planner was shown, it named the field with that text in front of it. */
    @Test fun aFieldThePlannerWasShownIsAsBefore() {
        val shown = bar("shop.example/kettles")
        assertTrue(DescribedTargets.resolve(shown, type("Search").copy(from = shown)) is DescribedTargets.Result.Found)
    }

    @Test fun theAnswerCarriesAtMostThreeOtherNames() {
        fun target(json: String) = (LineWire.decode("""{"steps":[{"note":"Working","effect":"NONE","act":{"op":"Tap","target":$json}}],"notes":""}""", before)!!
            .act as Act.Later).step.target("target")!!
        assertEquals(listOf("a", "b", "c"), target("""{"label":"Filters","role":"button","others":["a","b","c","d"]}""").others)
        assertNull(target("""{"label":"Filters","role":"button","others":[]}""").point)
        assertTrue(target("""{"label":"Filters","role":"button","x":-1,"y":-1}""").others.isEmpty())
    }
}
