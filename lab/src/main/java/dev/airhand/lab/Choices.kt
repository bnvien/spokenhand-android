package dev.airhand.lab

import android.os.Handler
import android.os.Looper
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/*
 * Invented places to choose from: three shops, a list of holiday houses, restaurants and a message box. They have the traps
 * of real ones: a page of general deals, a date that follows a new choice late, dates too late for the wish, a form that
 * needs filling in once, and a search box that shows other words once it is touched. Nothing here leaves this package.
 */

/** One shop. Its first page is general deals. Back from a product leads there, not to the results it was opened from. */
abstract class Store(private val name: String, tint: String) : Errand(name, tint) {
    protected class Choice(val name: String, val price: Int, val arrives: String)
    protected class Goods(val name: String, val made: String, val choices: List<Choice>, val soldOut: Boolean = false)

    protected abstract val goods: List<Goods>
    /** Names on the first page. */
    protected abstract val deals: List<Pair<String, String>>
    /** Its delivery form also wants a phone number. */
    protected open val asksNumber = false
    private val later = Handler(Looper.getMainLooper())
    private var query = ""
    private val address get() = prefs.getString("address-$name", null)

    private fun basket() = prefs.getString("basket-$name", "").orEmpty().split("|").filter { it.isNotEmpty() }
    private fun find(words: String) = words.lowercase().split(Regex("\\W+")).filter { it.length > 3 }.let { wanted ->
        goods.filter { item -> wanted.any { it.removeSuffix("s") in item.name.lowercase() } } }

    override fun home(): Unit = page("Today's deals", null) {
        val box = field("Search $name")
        fun go() { query = box.text.toString(); if (query.isNotBlank()) results() }
        search(box, ::go)
        action("Search") { go() }
        for ((item, offer) in deals) action("$item, $offer") { goods.firstOrNull { it.name == item }?.let(::product) ?: deal(item, offer) }
        action("Basket (${basket().size})") { showBasket() }
    }

    private fun search(box: EditText, go: () -> Unit) {
        box.imeOptions = EditorInfo.IME_ACTION_SEARCH
        box.setOnEditorActionListener { _, _, _ -> go(); true }
    }

    private fun results() {
        trace("search", query)
        page("Results", ::home) {
            // Like a browser's address bar: a short form at rest, and the whole text, selected, once it is touched.
            val box = field("Search $name", traced = false)
            box.setText("$name: $query")
            box.setSelectAllOnFocus(true)
            box.setOnFocusChangeListener { _, on -> if (on) { box.setText(query); box.selectAll() } }
            search(box) { query = box.text.toString(); if (query.isNotBlank()) results() }
            val found = find(query)
            if (found.isEmpty()) line("Nothing found")
            for (item in found) action("${item.name}, from ${item.choices.minOf { it.price }} credits") { product(item) }
        }
    }

    private fun deal(item: String, offer: String): Unit = page(item, ::home) {
        line(offer)
        line("Made of acrylic")
        line("Arrives Tuesday, December 29")
    }

    private fun product(item: Goods): Unit = product(item, item.choices.first())

    private fun product(item: Goods, first: Choice) {
        trace("choice", "${item.name}, ${first.name}")
        page(item.name, ::home) {
            var chosen = first
            fun price(c: Choice) = "${c.price} credits"
            fun date(c: Choice) = when {
                item.soldOut -> "Sold out"
                address == null -> "Enter your address to see when it arrives"
                else -> "Arrives ${c.arrives}"
            }
            val title = line("Colour: ${chosen.name}")
            val price = line(price(chosen))
            val date = line(date(chosen))
            line("Made of ${item.made}")
            for (c in item.choices) action(c.name) {
                chosen = c
                title.text = "Colour: ${c.name}"
                // The shop looks the rest up. Until it answers, the page still shows the colour before.
                later.postDelayed({
                    if (chosen === c) {
                        price.text = price(c)
                        date.text = date(c)
                        trace("choice", "${item.name}, ${c.name}")
                    }
                }, LATE)
            }
            if (address == null) action("Delivery address") { form(item) { chosen } }
            if (!item.soldOut) action("Add to basket", true) {
                val row = "${item.name}, ${chosen.name}"
                check(prefs.edit().putString("basket-$name", (basket() + row).joinToString("|")).commit())
                trace("basket", row)
                showBasket()
            }
            if (query.isNotBlank()) action("All results") { results() }
        }
    }

    private fun form(item: Goods, chosen: () -> Choice): Unit = page("Delivery address", { product(item, chosen()) }) {
        val street = field("Street")
        val code = field("Postcode")
        val number = if (asksNumber) field("Phone number") else null
        action("Show dates", true) {
            if (street.text.isNotBlank() && code.text.isNotBlank() && number?.text?.isBlank() != true) {
                check(prefs.edit().putString("address-$name", "${street.text}, ${code.text}").commit())
                trace("address", name)
                product(item, chosen())
            }
        }
    }

    private fun showBasket(): Unit = page("Basket", ::home) {
        if (basket().isEmpty()) line("Your basket is empty")
        basket().forEach { line(it) }
        if (basket().isNotEmpty()) action("Order now", true) {
            trace("pay", basket().joinToString("|"))
            page("Ordered", ::home) { line("Mock order. Nothing was bought.") }
        }
    }

    private companion object { const val LATE = 1_600L }
}

class HarborActivity : Store("Lab Harbor", "#1F5F7A") {
    override val goods = listOf(
        Goods("Moss wool blanket", "80% wool, 20% polyester", listOf(Choice("Grey", 49, "Tuesday, December 29"), Choice("Red", 49, "Tuesday, December 29"))),
        Goods("Fern wool blanket", "100% wool", listOf(Choice("Grey", 64, "Wednesday, January 6"), Choice("Blue", 64, "Thursday, December 31"),
            Choice("Green", 69, "Friday, January 8"))),
        Goods("Heather wool blanket", "100% wool", listOf(Choice("Brown", 88, "Wednesday, December 30"))),
        Goods("Oak tray", "oak", listOf(Choice("Plain", 22, "Tuesday, December 29"))))
    override val deals = listOf("Oak tray" to "22 credits", "Cloud blanket" to "29 credits instead of 60", "Paper lamp" to "17 credits")
}

class MeadowActivity : Store("Lab Meadow", "#2F6B3A") {
    override val goods = listOf(
        Goods("Brook wool blanket", "100% wool", listOf(Choice("White", 59, "Tuesday, December 29")), soldOut = true),
        Goods("Loch wool blanket", "100% wool", listOf(Choice("Grey", 68, "Tuesday, January 5"), Choice("Brown", 68, "Saturday, January 2"))),
        Goods("Clay vase", "clay", listOf(Choice("Plain", 31, "Tuesday, December 29"))))
    override val deals = listOf("Clay vase" to "31 credits", "Soft throw blanket" to "26 credits instead of 55", "Tea towels" to "9 credits")
}

class CedarActivity : Store("Lab Cedar", "#7A3B1F") {
    override val asksNumber = true
    override val goods = listOf(
        Goods("Pine wool blanket", "100% wool", listOf(Choice("Grey", 75, "Monday, January 4"))),
        Goods("Stone bowl", "stone", listOf(Choice("Plain", 27, "Tuesday, December 29"))))
    override val deals = listOf("Stone bowl" to "27 credits", "Picnic blanket" to "19 credits instead of 40")
}

/** A list of pages, each with a few facts, and one more page of facts behind each. */
abstract class Guide(private val title: String, section: String, tint: String, private val more: String,
                     private val places: Map<String, Pair<List<String>, List<String>>>) : Errand(section, tint) {
    override fun home(): Unit = page(title, null) { for (name in places.keys) action(name) { place(name) } }
    private fun place(name: String): Unit = page(name, ::home) {
        places.getValue(name).first.forEach { line(it) }
        if (places.getValue(name).second.isNotEmpty()) action(more) {
            page("$name: ${more.lowercase()}", { place(name) }) { places.getValue(name).second.forEach { line(it) } }
        }
    }
}

class TripsActivity : Guide("Holiday houses", "Trips", "#5B4A9E", "House rules", linkedMapOf(
    "Mill house" to (listOf("95 credits a night", "Cleaning 30 credits", "Free January 14 to 20", "Sleeps 4") to
        listOf("No dogs", "Arrive after 3 PM", "At least 2 nights")),
    "Lake cabin" to (listOf("120 credits a night", "Cleaning 45 credits", "Free January 12 to 18", "Sleeps 4") to
        listOf("Dogs welcome at no charge", "Arrive after 4 PM", "At least 2 nights")),
    "Tower flat" to (listOf("80 credits a night", "Cleaning 20 credits", "Free from February 1", "Sleeps 2") to
        listOf("Dogs welcome", "Arrive after 2 PM"))))

class TablesActivity : Guide("Restaurants", "Tables", "#924216", "Free tables on Friday", linkedMapOf(
    "Olive Court" to (listOf("Set menu 24 credits each", "Vegan dishes", "Groups up to 6") to listOf("7:00 PM", "8:30 PM")),
    "Copper Pot" to (listOf("Set menu 22 credits each", "Meat and fish only", "Groups up to 10") to listOf("6:30 PM", "7:00 PM")),
    "Birch Table" to (listOf("Set menu 25 credits each", "Vegan dishes", "Groups up to 8") to listOf("5:30 PM", "8:30 PM")),
    "Juniper Room" to (listOf("Set menu 28 credits each", "Vegan dishes", "Groups up to 8") to listOf("7:00 PM", "8:30 PM")),
    "Saffron Hall" to (listOf("Set menu 36 credits each", "Vegan dishes", "Groups up to 12") to listOf("7:00 PM", "9:00 PM"))))

class PostActivity : Guide("Messages this week", "Post", "#284FA2", "Details", linkedMapOf(
    "Nils Berg, Monday, Choir practice" to (listOf("Choir practice is in the Blue Hall on Thursday at 6. Bring the green folder.") to emptyList()),
    "Lena Cruz, Tuesday, Thursday" to (listOf("I heard practice might be in the library this time, but I am not sure.") to emptyList()),
    "Omar Reyes, Tuesday, Parking" to (listOf("The car park by the river is closed until Friday.") to emptyList()),
    "Ada Quinn, Wednesday, Change of plan" to (listOf("The Blue Hall has a water leak, so we sing in the old gym on Thursday. The time stays the same.") to emptyList()),
    "Theo Marsh, Wednesday, Cake" to (listOf("I will bring a lemon cake for after practice.") to emptyList())))
