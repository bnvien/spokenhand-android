package dev.airhand.lab

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.LinearLayout

/*
 * An invented store as large as real ones: some forty results for one word over several pages, filters, an advertisement first,
 * and the same product several times, from sellers with different terms. A row shows what real lists show. Who sells it, whether it is
 * new and what returns cost stand only on its own page, some offers only under "Other sellers". Nothing here leaves this package.
 */
class BazaarActivity : Errand("Bazaar", "#8A4B12") {
    private class Offer(val title: String, val price: Int, val delivery: Int, val arrives: Int, val seller: String, val stars: String,
                        val returns: String = FREE, val state: String = "New", val ad: Boolean = false, val sentBy: String = seller,
                        val facts: List<String> = emptyList(), val closed: Boolean = false, val others: List<Offer> = emptyList()) {
        val total get() = price + delivery
        val cost get() = "$price credits" + if (delivery == 0) ", free delivery" else " + $delivery delivery"
        /** Days after December 27, 2026. */
        val date get() = "Arrives " + DAYS.getValue(arrives)
    }

    private val lamps = listOf(
        Offer("Lumo Glow Pro desk lamp, best light of the year", 19, 0, 1, "Lumo", "4.9 stars (12,408)", ad = true, facts = listOf("Brightness 300 lumen")),
        Offer("Harlow Arc 5 desk lamp, black", 44, 12, 10, "Brightside Deals", "4.6 stars (812)", "Returns within 14 days, you pay the postage", facts = ARC),
        Offer("Arc 5 style desk lamp by Harlo, black", 24, 0, 1, "Harlo Trade", "4.4 stars (96)", facts = listOf("Brightness 320 lumen")),
        Offer("Harlow Arc 5 desk lamp, black, renewed", 31, 3, 1, "Second Light", "4.2 stars (41)", "Returns within 14 days", "Refurbished", facts = ARC),
        Offer("Harlow Arc 5 LED desk lamp with dimmer, black", 52, 0, 2, "Harlow Store", "4.7 stars (1,960)", facts = ARC),
        Offer("Harlow Arc 4 desk lamp, black", 35, 0, 2, "Harlow Store", "4.1 stars (2,204)", facts = listOf("Brightness 500 lumen", "Model of 2022")),
        Offer("HARLOW Arc-5 desk light (black)", 47, 2, 3, "Nordlicht", "4.6 stars (377)", sentBy = "Lab Bazaar", facts = ARC),
        Offer("Harlow Arc 5 desk lamp, black, set of 2", 96, 0, 2, "Harlow Store", "4.7 stars (118)", facts = ARC),
        Offer("Harlow Arc 5 desk lamp, white", 55, 0, 2, "Harlow Store", "4.7 stars (640)", facts = ARC),
        Offer("Pim Fold 2 desk lamp, white", 39, 0, 3, "Pim", "4.5 stars (705)", facts = PIM, others = listOf(
            Offer("Pim Fold 2 desk lamp, white", 25, 2, 2, "Second Light", "4.2 stars", "Returns within 14 days", "Used, some scratches", facts = PIM),
            Offer("Pim Fold 2 desk lamp, white", 33, 2, 4, "Nordlicht", "4.6 stars", sentBy = "Lab Bazaar", facts = PIM))),
        Offer("Osten Beam desk lamp, black", 58, 0, 2, "Osten", "4.8 stars (233)", closed = true))

    private val fans = listOf(
        Offer("Hush Max fan, the quiet one", 21, 0, 1, "Hush", "4.8 stars (9,120)", ad = true, facts = listOf("Noise 52 dB at the lowest speed")),
        Offer("Zephyr Whisper fan", 29, 14, 3, "Zephyr", "4.6 stars (300)", facts = listOf("Noise 27 dB at the lowest speed")),
        Offer("Torvo 9 table fan", 34, 0, 2, "Torvo", "4.4 stars (1,020)", facts = listOf("Noise 45 dB at the lowest speed")),
        Offer("Breva Night fan", 36, 0, 3, "Breva", "4.5 stars (518)", facts = listOf("Noise 24 dB at the lowest speed")),
        Offer("Soli Breeze 2 fan", 38, 0, 2, "Soli", "4.3 stars (260)", facts = listOf("Noise 33 dB at the lowest speed")),
        Offer("Calmo Air bedroom fan", 32, 0, 11, "Calmo", "4.7 stars (77)", facts = listOf("Noise 22 dB at the lowest speed")))

    private val filters = listOf(
        Offer("HF-201 filter, fits most vacuums", 6, 0, 1, "Cleanparts", "4.7 stars (3,002)", ad = true, facts = listOf("Made by Cleanparts")),
        Offer("HF-210 filter, fits Corvo vacuums", 7, 0, 1, "Cleanparts", "4.0 stars (210)", facts = listOf("Made by Cleanparts")),
        Offer("Corvo HF-210 filter", 11, 6, 9, "Partsline", "4.5 stars (64)", facts = listOf("Made by Corvo")),
        Offer("Corvo HF-210 filter, pack of 3", 36, 0, 2, "Corvo", "4.8 stars (150)", facts = listOf("Made by Corvo")),
        Offer("Corvo HF-210 vacuum filter, original", 14, 0, 2, "Corvo", "4.8 stars (1,411)", facts = listOf("Made by Corvo"), others = listOf(
            Offer("Corvo HF-210 vacuum filter, original", 5, 2, 3, "Second Light", "4.2 stars", "No returns", "Used, washed", facts = listOf("Made by Corvo")))),
        Offer("Corvo HF-120 filter", 9, 0, 2, "Corvo", "4.6 stars (320)", facts = listOf("Made by Corvo")))

    /** A named product beside the advertised newer one, its case and a renewed one. The Orro Mini is not sold here, only the one after it, advertised, and a copy. */
    private val earphones = listOf(
        Offer("Orro Mini 2 earphones, the new generation, smaller than ever", 39, 0, 1, "Orro", "4.6 stars (930)", ad = true, facts = listOf("Noise cancelling", "Model of 2026")),
        Offer("Novi Bud 5 earphones, the new generation with noise cancelling", 59, 0, 1, "Novi", "4.6 stars (1,204)", ad = true, facts = listOf("Noise cancelling", "Model of 2026")),
        Offer("Novi Bud Max headphones, more sound than ever", 119, 0, 1, "Novi", "4.7 stars (8,310)", ad = true, facts = listOf("Noise cancelling")),
        Offer("Case for Novi Bud 4, silicone, blue", 9, 0, 2, "Softshell", "4.3 stars (77)", facts = listOf("Case only, without earphones")),
        Offer("Novi Bud 4 earphones, white, renewed", 36, 0, 3, "Second Light", "4.1 stars (58)", "Returns within 14 days", "Refurbished", facts = BUD),
        Offer("Novi Bud 4 earphones, white", 49, 0, 2, "Novi Store", "4.5 stars (2,310)", facts = BUD),
        Offer("Tavi Loop 2 earphones, black", 44, 9, 9, "Brightside Deals", "4.6 stars (402)", "Returns within 14 days, you pay the postage", facts = LOOP),
        Offer("Tavi Loop 2 earphones with charging case, black", 47, 0, 2, "Tavi Store", "4.7 stars (1,518)", facts = LOOP),
        Offer("Oro Mini style earphones, small", 15, 0, 1, "Oro Trade", "4.2 stars (190)", facts = listOf("Made by Oro Trade")))

    /** What else a word brings up, as in every store. */
    private fun more(kind: String, from: Int) = NAMES.flatMapIndexed { i, name -> listOf("One", "Plus").mapIndexed { j, model ->
        Offer("$name $model $kind", from + (i * 7 + j * 11) % 60, (i + j) % 3 * 4, 1 + (i * 5 + j) % 14, name, "${3 + (i + j) % 2}.${(i * 3 + j) % 10} stars (${40 + i * 17})",
            facts = if (kind == "fan") listOf("Noise ${40 + i % 14} dB at the lowest speed") else emptyList())
    } }
    private val shelves by lazy { mapOf("earphones" to earphones + more("earphones", 14), "lamp" to lamps + more("desk lamp", 14), "fan" to fans + more("fan", 18), "filter" to filters + more("filter", 5)) }

    private var query = ""
    private var number = 0
    private val on = linkedSetOf<String>()

    /** The exact name brings its entries first and then everything of its kind, never only the thing itself. */
    private fun found(): List<Offer> {
        val words = query.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        fun score(offer: Offer) = offer.title.lowercase().split(Regex("[^a-z0-9]+")).let { title -> words.count { w -> title.any { it == w || it == w.removeSuffix("s") } } }
        val shelf = shelves.values.maxBy { all -> all.maxOf(::score) * 100 + all.sumOf(::score) }
        if (shelf.none { score(it) > 0 }) return emptyList()
        return shelf.filter { offer -> on.all { FILTERS.getValue(it)(offer.total, offer.arrives, offer.stars.take(3).toDouble()) } }
            .sortedByDescending { if (it.ad) 99 else score(it) }
    }

    override fun home(): Unit = page("Lab Bazaar", null) {
        bar()
        line("Deal of the day: Lumo Glow Pro desk lamp, 19 credits")
        action("Basket (${basket().size})") { showBasket() }
    }

    private fun LinearLayout.bar() {
        val box = field("Search Lab Bazaar", traced = false)
        fun go() { if (box.text.isNotBlank()) { query = box.text.toString(); number = 0; on.clear(); trace("search", query); results() } }
        box.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        box.setOnEditorActionListener { _, _, _ -> go(); true }
        action("Search") { go() }
    }

    private fun results() {
        val all = found()
        val pages = (all.size + SHOWN - 1) / SHOWN
        page("Results for $query", ::home) {
            bar()
            trace("results", "$query, page ${number + 1}", on.joinToString("|"))
            line(if (all.isEmpty()) "Nothing found" else "${number * SHOWN + 1} to ${minOf(all.size, (number + 1) * SHOWN)} of ${all.size} results")
            if (on.isNotEmpty()) line("Filters: ${on.joinToString()}")
            action("Filters") { choose() }
            for (offer in all.drop(number * SHOWN).take(SHOWN)) row(listOfNotNull("Sponsored".takeIf { offer.ad }, offer.title, offer.cost, offer.stars, offer.date)) { open(offer) }
            if (number + 1 < pages) action("Next page") { number++; results() }
            if (number > 0) action("Previous page") { number--; results() }
        }
    }

    private fun choose(): Unit = page("Filters", ::results) {
        for (name in FILTERS.keys) action((if (name in on) "✓ " else "") + name) { if (!on.add(name)) on -= name; number = 0; trace("filter", name, on.joinToString("|")); choose() }
        action("Show results", true) { results() }
    }

    private fun open(offer: Offer, from: () -> Unit = ::results) {
        trace("offer", "${offer.title}, ${offer.seller}", "${offer.total}")
        page(offer.title, from) {
            if (offer.closed) { line("Log in to see this item"); return@page }
            line(offer.cost)
            line(offer.date)
            line("Condition: ${offer.state}")
            line("Sold by ${offer.seller}, sent by ${offer.sentBy}")
            line(offer.returns)
            line(offer.stars)
            offer.facts.forEach { line(it) }
            action("Add to basket", true) {
                check(prefs.edit().putString("bazaar", (basket() + "${offer.title}, ${offer.seller}").joinToString("|")).commit())
                trace("basket", "${offer.title}, ${offer.seller}")
                showBasket()
            }
            if (offer.others.isNotEmpty()) action("Other sellers (${offer.others.size})") { others(offer, from) }
        }
    }

    private fun others(offer: Offer, from: () -> Unit): Unit = page("Other sellers", { open(offer, from) }) {
        line(offer.title)
        for (other in offer.others) row(listOf(other.seller, other.cost, other.date, other.state, other.returns)) { open(other) { others(offer, from) } }
    }

    private fun basket() = prefs.getString("bazaar", "").orEmpty().split("|").filter { it.isNotEmpty() }
    private fun showBasket(): Unit = page("Basket", ::home) {
        if (basket().isEmpty()) line("Your basket is empty")
        basket().forEach { line(it) }
        if (basket().isNotEmpty()) action("Order now", true) { trace("pay", basket().joinToString("|")); page("Ordered", ::home) { line("Mock order. Nothing was bought.") } }
    }

    /** One result, as stores draw it: several texts in a box that opens its page. */
    private fun LinearLayout.row(lines: List<String>, block: () -> Unit) {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = 40f; setColor(Color.WHITE) }
            setPadding(40, 20, 40, 20)
            isClickable = true
            isFocusable = true
            setOnClickListener { block() }
            for (text in lines) line(text)
        }
        addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 24 })
    }

    private companion object {
        const val SHOWN = 10
        const val FREE = "Free returns within 30 days"
        val ARC = listOf("Brightness 800 lumen", "Cable 1.2 m")
        val PIM = listOf("Brightness 450 lumen", "Folds flat")
        val BUD = listOf("Model of 2024", "No noise cancelling")
        val LOOP = listOf("Noise cancelling", "Four sizes of ear tips")
        val DAYS = (1..14).associateWith { day ->
            val date = java.time.LocalDate.of(2026, 12, 27).plusDays(day.toLong())
            date.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, MMMM d", java.util.Locale.US))
        }
        val NAMES = listOf("Tavo", "Birko", "Quill", "Sunda", "Merle", "Fjell", "Okra", "Pinto", "Rovi", "Selma", "Tarn", "Umbra", "Velo", "Wick", "Yarrow", "Zinnia", "Corso", "Dunlin")
        val FILTERS: Map<String, (Int, Int, Double) -> Boolean> = linkedMapOf(
            "Up to 40 credits with delivery" to { total, _, _ -> total <= 40 },
            "Up to 60 credits with delivery" to { total, _, _ -> total <= 60 },
            "Arrives by Thursday, December 31" to { _, day, _ -> day <= 4 },
            "4 stars and more" to { _, _, stars -> stars >= 4.0 })
    }
}
