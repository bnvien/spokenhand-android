package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** What belongs to something with a price is never pressed while an app is mapped, by the structure of the page and not by any word. */
class MapCardsTest {
    private fun box(role: String, vararg inside: RawNode, web: String = "", clickable: Boolean = false, scrollable: Boolean = false) = RawNode(role, children = inside.toList(), web = web, clickable = clickable, scrollable = scrollable)
    private fun text(words: String, heading: Boolean = false) = RawNode("TextView", text = words, heading = heading)
    private fun button(words: String) = RawNode("Button", text = words, clickable = true)
    private fun link(words: String, vararg inside: RawNode) = RawNode("View", text = words, clickable = true, web = "link", children = inside.toList())
    private fun chip(words: String) = RawNode("View", desc = words, clickable = true, web = "listItem", children = listOf(text(words.removePrefix("Apply "))))

    /** The results of a shop as a web page gives them: filters above, a list of cards below. */
    private val title = link("Copper kettle", RawNode("TextView", text = "Copper kettle", web = "heading"))
    private val inCard = button("View details")
    private val stars = link("3.8 out of 5")
    private val price = link("\$58.00")
    private val filters = button("All filters")
    private val sort = button("Sort by")
    private val cheap = chip("Apply Up to \$20")
    private val search = button("Search")
    private val noPrice = button("Learn more")
    private fun card(vararg inside: RawNode) = box("View", box("View", box("View", *inside)))
    private val page = box("FrameLayout", box("ViewGroup", search), box("WebView", box("View", box("View", filters, cheap, chip("Apply \$20 to \$35"), sort), box("ListView",
        card(title, stars, price, box("View", inCard)), card(link("Red kettle", RawNode("TextView", text = "Red kettle", web = "heading")), link("\$34.00"), button("Add")), box("View", noPrice)), web = "x")))
    private val cards = MapCards(page)

    @Test fun nothingInACardWithAPriceIsPressed() {
        for (held in listOf(inCard, stars, price)) assertTrue(held.text, cards.holds(held))
        assertFalse("the way into the entry", cards.holds(title))
        assertTrue("in the list, though its own entry has no price", cards.holds(noPrice))
    }

    @Test fun whatStandsBesideTheListIsOpen() {
        // The bar with the filters holds amounts too, but as names of choices.
        for (open in listOf(filters, sort, search)) assertFalse(open.text, cards.holds(open))
    }

    /** The first product fits on the screen while the next price is below the edge. */
    @Test fun aPriceOutOfSightStillMakesACard() {
        fun hidden(n: RawNode): RawNode = RawNode(n.role, text = n.text, web = n.web, clickable = n.clickable, visible = false, children = n.children.map(::hidden))
        val filters = button("All filters"); val inside = button("View details"); val below = button("Add")
        val first = card(link("Copper kettle", RawNode("TextView", text = "Copper kettle", web = "heading")), link("\$58.00"), inside)
        val second = box("View", box("View", link("Red kettle"), below, hidden(link("\$34.00"))))
        val cards = MapCards(box("WebView", box("View", box("View", filters, button("Sort by")), box("ListView", first, second))))
        assertFalse(cards.holds(filters))
        assertTrue(cards.holds(inside))
        assertTrue("its price cannot be seen now", cards.holds(below))
    }

    @Test fun aBarWithAPriceHoldsItsButtons() {
        val next = button("Show"); val above = button("Filters")
        val bar = box("LinearLayout", text("Total \$12.00"), next)
        val list = box("RecyclerView", card(text("Pears"), text("\$7")), card(text("Plums"), text("\$5")))
        assertTrue(MapCards(box("FrameLayout", above, list, bar)).holds(next))
        assertFalse("beside the list", MapCards(box("FrameLayout", above, list)).holds(above))
        assertTrue("one product fills the page", MapCards(box("FrameLayout", text("Pears"), text("\$7"), next)).holds(next))
        assertTrue("two prices of one thing are no list", MapCards(box("FrameLayout", box("LinearLayout", text("\$7"), text("\$9 before")), next)).holds(next))
    }

    @Test fun inOneListWithTheProductsOnlyWhatStandsAboveThemIsOpen() {
        val above = button("Filters"); val between = button("Go"); val below = button("Show")
        fun row(name: String, price: String) = box("LinearLayout", text(name), text(price), clickable = true)
        val cards = MapCards(box("ScrollView", box("LinearLayout", text("Shop"), above, row("Pears", "\$7"), between, row("Plums", "\$5"), below)))
        assertFalse(cards.holds(above))
        assertTrue(cards.holds(between))
        assertTrue(cards.holds(below))
        // The page of one product as rows of a list, with others to buy below: its price comes before its button.
        val buy = button("Go on")
        assertTrue(MapCards(box("RecyclerView", text("Pears"), text("\$7"), buy, row("Plums", "\$5"), row("Figs", "\$9"))).holds(buy))
    }

    @Test fun aTileThatCanBePressedAsAWholeIsTheEntryItself() {
        val inside = button("Details")
        val tile = box("LinearLayout", text("Pears"), text("\$7"), inside, clickable = true)
        val cards = MapCards(box("RecyclerView", tile, box("LinearLayout", text("Plums"), text("5 €"), clickable = true)))
        assertFalse(cards.holds(tile))
        assertTrue(cards.holds(inside))
    }

    /** A chat inbox with an amount in just one message or offer. */
    @Test fun onAMainPageAnAmountHoldsOnlyItsOwnGroup() {
        val menu = button("Menu"); val new = button("New chat"); val voice = button("Voice"); val get = button("Get it"); val copy = button("Copy")
        val bar = box("LinearLayout", menu, new)
        val offer = box("LinearLayout", box("LinearLayout", text("Plus"), text("\$20 a month")), get)
        val message = box("LinearLayout", text("People spend \$40 on it"), box("LinearLayout", copy))
        fun page(inside: RawNode) = box("FrameLayout", bar, inside, box("LinearLayout", RawNode("EditText", hint = "Write", editable = true), voice))
        for ((inside, own) in listOf(offer to get, message to copy)) {
            val main = MapCards(page(inside), main = true)
            for (open in listOf(menu, new, voice)) assertFalse(open.text, main.holds(open))
            assertTrue(own.text, main.holds(own))
            for (all in listOf(menu, new, voice, own)) assertTrue("any other page: ${all.text}", MapCards(page(inside)).holds(all))
        }
    }

    @Test fun onAMainPageCardsBarsAndListsHoldTheirButtonsAsBefore() {
        val main = MapCards(page, main = true)
        for (held in listOf(inCard, stars, price, noPrice)) assertTrue(held.text, main.holds(held))
        for (open in listOf(title, filters, sort, search)) assertFalse(open.text, main.holds(open))
        val next = button("Show"); val above = button("Filters")
        val total = MapCards(box("FrameLayout", box("LinearLayout", above), box("LinearLayout", text("Total \$12.00"), next)), main = true)
        assertTrue(total.holds(next)); assertFalse(total.holds(above))
        assertTrue("one product fills the page", MapCards(box("FrameLayout", text("Pears"), text("\$7"), next), main = true).holds(next))
        // One card alone: a link beside the price does not end it.
        val add = button("Add")
        val one = MapCards(box("FrameLayout", box("LinearLayout", above), box("View", box("View", link("Copper kettle"), text("\$58")), box("View", add))), main = true)
        assertTrue(one.holds(add)); assertFalse(one.holds(above))
        val inside = button("Details")
        val tile = MapCards(box("FrameLayout", above, box("LinearLayout", text("Pears"), text("\$7"), inside, clickable = true)), main = true)
        assertTrue(tile.holds(inside)); assertFalse(tile.holds(above))
    }

    @Test fun withoutAPriceNothingChanges() {
        val a = button("Settings")
        assertFalse(MapCards(box("FrameLayout", a, text("Room 58"), text("4.7 stars"))).holds(a))
    }
}
