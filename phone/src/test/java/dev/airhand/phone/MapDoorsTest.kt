package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** What the phone itself decides while it maps an app: the page, its tabs, its list, the names that may leave it and the addresses. */
class MapDoorsTest {
    private val w = 1080
    private val h = 2400
    private val texts = setOf("Home", "Orders", "More options", "Search shop", "Filters", "Settings", "Network & internet", "Light", "Dark", "Auto", "Draft", "Sort by")
    private fun box(l: Int, t: Int, r: Int, b: Int) = listOf(l, t, r, b)
    private fun page(vararg nodes: RawNode, app: String = "lab.fir", more: List<RawWindow> = emptyList()) =
        MapSight(more + RawWindow("app", app, "", RawNode("FrameLayout", bounds = box(0, 0, w, h), children = nodes.toList()), focused = true), w, h)
    private fun strip(top: Int, high: Int, labels: List<String>, on: Int, left: Int = 0, right: Int = w, role: String = "FrameLayout", called: String = "", checkable: Boolean = false): RawNode {
        val each = (right - left) / labels.size
        return RawNode("LinearLayout", bounds = box(left, top, right, top + high), children = labels.mapIndexed { i, it ->
            RawNode(role, text = it, bounds = box(left + i * each, top, left + (i + 1) * each, top + high), clickable = i != on, selected = i == on, called = called, checkable = checkable) })
    }
    private fun tabs(sight: MapSight) = MapDoors.tabs(sight, setOf("Tab", "Registerkarte")).map { it.label }

    // ---- Tabs

    @Test fun tabsAreWhatAndroidCallsSoOrAStripAlongTheEdge() {
        assertEquals(listOf("Home", "Orders", "You"), tabs(page(strip(2_250, 150, listOf("Home", "Orders", "You"), 0))))
        // The real ones of Contacts and Phone unfolded stand at the side, and say what they are.
        val rail = RawNode("LinearLayout", bounds = box(0, 500, 250, 900), children = listOf(RawNode("FrameLayout", desc = "Contacts", bounds = box(0, 500, 250, 700), selected = true, called = "Tab"),
            RawNode("FrameLayout", desc = "Organize", bounds = box(0, 700, 250, 900), clickable = true, called = "Tab")))
        assertEquals(listOf("Contacts", "Organize"), tabs(page(rail)))
        assertEquals(listOf("Heute", "Woche"), tabs(page(strip(1_000, 120, listOf("Heute", "Woche"), 0, called = "Registerkarte"))))
        assertEquals(listOf("Home", "Cart"), tabs(page(strip(2_250, 150, listOf("Home", "Cart"), 9, role = "ActionBar\$Tab"))))
    }

    @Test fun whatOnlyLooksLikeTabsIsNone() {
        val reactions = listOf("Love", "Laugh", "Sad", "Angry", "Like")
        assertEquals("reactions in a chat", emptyList<String>(), tabs(page(strip(1_200, 120, reactions, 2))))
        assertEquals("a setting in the middle of the page", emptyList<String>(), tabs(page(strip(900, 120, listOf("Light", "Dark", "Auto"), 2))))
        assertEquals("one that can be ticked, also at the edge", emptyList<String>(), tabs(page(strip(2_250, 150, listOf("Light", "Dark", "Auto"), 2, checkable = true))))
        assertEquals("a narrow strip at the edge", emptyList<String>(), tabs(page(strip(2_250, 150, reactions, 2, left = 300, right = 800))))
        val listed = RawNode("RecyclerView", bounds = box(0, 0, w, h), scrollable = true, scrollActions = setOf("forward", "down"), collection = 40 to 1, children = listOf(strip(2_250, 150, reactions, 2)))
        assertEquals("in a list, at the edge just now", emptyList<String>(), tabs(page(listed)))
        assertEquals("even when it calls itself so", emptyList<String>(), tabs(page(RawNode("RecyclerView", bounds = box(0, 0, w, h), scrollable = true, scrollActions = setOf("forward", "down"),
            collection = 40 to 1, children = listOf(strip(2_250, 150, reactions, 2, called = "Tab"))))))
        assertEquals("a rating has several marked", emptyList<String>(), tabs(page(RawNode("LinearLayout", bounds = box(0, 2_250, w, h), children = (0..4).map {
            RawNode("ImageView", desc = "${it + 1} stars", bounds = box(it * 216, 2_250, (it + 1) * 216, h), clickable = true, selected = it < 3) }))))
        assertEquals("nothing is selected", emptyList<String>(), tabs(page(strip(2_250, 150, listOf("Buy", "Share", "Call"), 9))))
        assertEquals("two of one name", listOf("You"), tabs(page(strip(2_250, 150, listOf("Home", "Home", "You"), 0))))
    }

    // ---- The list

    @Test fun onlyThePagesOwnListMoves() {
        fun list(role: String, box: List<Int>, actions: Set<String>, settable: Boolean = false) = RawNode(role, id = role, bounds = box, scrollable = true, scrollActions = actions, settable = settable,
            children = (0..3).map { RawNode("TextView", text = "row $it", bounds = box(box[0], box[1] + it * 100, box[2], box[1] + it * 100 + 90)) })
        val down = setOf("forward", "down")
        assertEquals("RecyclerView", MapDoors.list(page(list("RecyclerView", box(0, 200, w, 2_200), down)))?.role)
        assertNull("a wheel for the time", MapDoors.list(page(list("NumberPicker", box(0, 200, w, 2_200), down))))
        assertNull("a slider", MapDoors.list(page(list("ScrollView", box(0, 200, w, 2_200), down, settable = true))))
        assertNull("a small one", MapDoors.list(page(list("ListView", box(0, 200, w, 700), down))))
        assertNull("clips that go on by themselves", MapDoors.list(page(list("ViewPager2", box(0, 0, w, h), down))))
        assertNull("sideways", MapDoors.list(page(list("HorizontalScrollView", box(0, 200, w, 2_200), setOf("forward", "right")))))
    }

    // ---- The page

    @Test fun aPageIsUsedOnlyWhenNothingStandsBefore() {
        val button = RawNode("Button", text = "Filters", bounds = box(0, 100, 300, 200), clickable = true)
        fun state(sight: MapSight, ours: String = "") = sight.state("lab.fir", texts, ours)
        assertEquals(MapSight.State.READY, state(page(button)))
        assertEquals("a menu of its own is read", MapSight.State.PANEL, state(page(button, more = listOf(RawWindow("dialog", "lab.fir", "", RawNode("FrameLayout"), focused = true)))))
        assertEquals("somebody else's is not", MapSight.State.QUESTION, state(page(button, more = listOf(RawWindow("dialog", "android", "", RawNode("FrameLayout"), focused = true)))))
        assertEquals("nor one that cannot be read", MapSight.State.QUESTION, state(page(button, more = listOf(RawWindow("dialog", "lab.fir", "", null, focused = true)))))
        assertEquals("a password in it", MapSight.State.PRIVATE, state(page(button, more = listOf(RawWindow("dialog", "lab.fir", "", RawNode("EditText", editable = true, password = true), focused = true)))))
        // As Clock's menu on Android 17: while it is open its window alone is listed.
        fun alone(b: List<Int>) = MapSight(listOf(RawWindow("app", "lab.fir", "", RawNode("ListView", bounds = b, children = listOf(button)), focused = true, bounds = b)), w, h)
        assertEquals("a menu whose window stands alone", MapSight.State.PANEL, state(alone(box(500, 100, 1_060, 900))))
        assertEquals("a whole page", MapSight.State.READY, state(alone(box(0, 0, w, h))))
        assertEquals("a page about paying", MapSight.State.PAYS, state(page(button, RawNode("TextView", text = "Checkout", heading = true))))
        // On the page of the example product only its own title says so, wherever it was scrolled to.
        fun example(sight: MapSight) = sight.state("lab.fir", texts, "", example = true)
        fun head(name: String, seen: Boolean = true) = RawNode("TextView", text = name, heading = true, visible = seen, bounds = box(0, 900, 500, 980))
        assertEquals(MapSight.State.PAYS, state(page(button, head("Copper kettle"), head("Payment"))))
        assertEquals("a row further down", MapSight.State.READY, example(page(button, head("Copper kettle"), head("Payment"))))
        assertEquals("its title", MapSight.State.PAYS, example(page(button, head("Checkout"), head("Your things"))))
        assertEquals("also out of sight", MapSight.State.PAYS, example(page(button, head("Checkout", seen = false), head("Your things"))))
        assertEquals("in its bar, where nobody marked it", MapSight.State.PAYS, example(page(RawNode("TextView", text = "Checkout", bounds = box(100, 100, 500, 200)), head("Your things"))))
        assertEquals("the title of its window", MapSight.State.PAYS, example(MapSight(listOf(RawWindow("app", "lab.fir", "Checkout", RawNode("FrameLayout", children = listOf(button)), focused = true)), w, h)))
        assertEquals("a field for paying", MapSight.State.PAYS, example(page(head("Your things"), RawNode("EditText", id = "payment_amount", editable = true))))
        assertEquals("a field for a card", MapSight.State.PRIVATE, example(page(head("Your things"), RawNode("EditText", id = "card_number", editable = true))))
        assertEquals("a code", MapSight.State.ASKS, example(page(head("Your things"), RawNode("EditText", id = "code", editable = true, asks = true))))
        assertEquals("may it use the location", MapSight.State.QUESTION, state(page(button, app = "com.google.android.permissioncontroller")))
        assertEquals("another app", MapSight.State.OUTSIDE, state(page(button, app = "lab.oak")))
        assertEquals("two side by side", MapSight.State.OUTSIDE, state(page(button, more = listOf(RawWindow("app", "lab.oak", "", RawNode("FrameLayout"))))))
        assertEquals("a password", MapSight.State.PRIVATE, state(page(RawNode("EditText", hint = "Password", editable = true, password = true))))
        assertEquals("a store of passwords", MapSight.State.PRIVATE, MapSight(listOf(RawWindow("app", "com.x8bit.bitwarden", "", RawNode("FrameLayout"), focused = true)), w, h).state("com.x8bit.bitwarden", texts, ""))
        assertEquals("signing in begins with an address", MapSight.State.ASKS, state(page(RawNode("EditText", hint = "Email", editable = true, asks = true))))
        // A sign-in page can leave its field unlabelled.
        assertEquals("a field that is no search box", MapSight.State.FORM, state(page(RawNode("EditText", id = "ap_email_login", hint = "Enter mobile number or email", editable = true), RawNode("Button", text = "Continue", clickable = true))))
        assertEquals("where one writes a message", MapSight.State.FORM, state(page(RawNode("EditText", hint = "Text message", editable = true))))
        assertEquals("a search box of any language, by what its makers call it", MapSight.State.READY, state(page(RawNode("EditText", id = "search_src_text", hint = "Suchen", editable = true))))
        assertEquals("what the owner wrote", MapSight.State.FILLED, state(page(RawNode("EditText", hint = "Message", text = "See you at", editable = true))))
        assertEquals("our own search", MapSight.State.READY, state(page(RawNode("EditText", hint = "Search shop", text = "Lamp", editable = true)), "lamp"))
        assertEquals("a hint that is given as text", MapSight.State.READY, state(page(RawNode("EditText", text = "Search shop", editable = true))))
    }

    /** The tabs of a shop as Android tells them, and links of a web page without words. */
    @Test fun ofANameWhatChangesIsLeftOut() {
        val shop = strip(2_250, 150, listOf("Start Tab 1 of 4", "Your Fir.example Tab 2 of 4", "Basket 0 things Tab 3 of 4", "All shelves Tab 4 of 4"), 9, role = "ActionBar\$Tab")
        assertEquals(listOf("Start", "Your Fir.example", "Basket", "All shelves"), tabs(page(shop)))
        assertEquals(listOf("Pets"), names(button("Pets. List item 6 of 21")))
        for (no in listOf("ref=sr_1_1?ie=UTF8&psc=1", "00LabQWERTY._AC_UF350_.jpg", "$26.99", "4.7", "X00LABFIR7?lv=shuf&dplnk=Y")) assertFalse(no, MapLabels.readable(no))
        for (yes in listOf("Copper kettle, 58 credits", "Écouter", "レビューを見る")) assertTrue(yes, MapLabels.readable(yes))
    }

    @Test fun aWebPageGoesDownThoughItSaysNothingOfItsRows() {
        fun web(actions: Set<String>) = MapDoors.list(page(RawNode("WebView", bounds = box(0, 200, w, 2_200), scrollable = true, scrollActions = actions)))
        assertNotNull(web(setOf("forward", "backward")))
        assertNull(web(setOf("forward", "right")))
    }

    @Test fun aPageIsFullOnceSomethingStandsBetweenItsBars() {
        fun words(y: Int, n: Int) = (1..n).map { RawNode("TextView", text = "row $it", bounds = box(0, y + it * 20, 300, y + it * 20 + 18)) }.toTypedArray()
        assertFalse("the search bar and the tabs alone", page(*words(0, 4), *words(2_250, 4)).full())
        assertTrue(page(*words(0, 4), *words(1_000, 3), *words(2_250, 4)).full())
    }

    // ---- The names

    private fun names(vararg nodes: RawNode, known: Set<String> = MapLabels.words(listOf("Anna Smith", "Ben O'Hara", "vera.quill@fir.example"))) =
        MapLabels(texts, known, setOf("Tab")).of(page(*nodes), below = false).filter { it.kind != MapLabel.Kind.TITLE }.map { it.text }
    private fun button(text: String, id: String = "", role: String = "Button", web: String = "button") = RawNode(role, id = id, text = text, bounds = box(0, 100, 300, 200), clickable = true, web = web)

    @Test fun whatTheAppWasBuiltWithMayStandInTheMap() {
        assertEquals(listOf("Filters", "Network & internet"), names(button("Filters"), RawNode("LinearLayout", bounds = box(0, 300, w, 400), clickable = true, children = listOf(
            RawNode("TextView", text = "Network & internet", bounds = box(0, 300, w, 350)), RawNode("TextView", text = "Fir-Net 5G", bounds = box(0, 350, w, 400))))))
        // Of a conversation the first words are a name. That another word on it is the app's own changes nothing.
        assertEquals(emptyList<String>(), names(RawNode("ViewGroup", bounds = box(0, 300, w, 400), clickable = true, children = listOf(
            RawNode("TextView", text = "Marta", bounds = box(0, 300, w, 350)), RawNode("TextView", text = "Draft", bounds = box(0, 350, w, 400))))))
        assertEquals("only a title, on nothing that can be used", emptyList<String>(), names(RawNode("TextView", text = "Orders", bounds = box(0, 0, 300, 80))))
    }

    @Test fun onAWebPageOnlyPlainShortButtonsPass() {
        assertEquals(listOf("All Filters Icon", "Prime Filter", "Écouter"), names(button("All Filters Icon"), button("Prime Filter, unselected"), button("Écouter")))
        for (said in listOf("Delivering to Fernhill 10234 - Update location", "Hello, Anna", "Anna's lists", "Call Ben", "Quill", "Order 000-42", "vera@fir.example", "Used - Very Good -10% \$24.29",
            "Keep looking for the red kettle you saw", "“Pay”", "{words}"))
            assertEquals(said, emptyList<String>(), names(button(said)).filter { it != "Hello" })
        assertEquals("an entry or a text is no button", emptyList<String>(), names(button("Copper kettle", role = "View", web = "link"), RawNode("TextView", text = "Marta liked this", bounds = box(0, 0, 300, 80))))
        assertEquals("a choice", emptyList<String>(), names(RawNode("RadioButton", text = "Pink", checkable = true, clickable = true, bounds = box(0, 0, 300, 80))))
    }

    /** Search history and brands can both appear as buttons on a search page. */
    @Test fun whatAnAppShowsByItselfAndWasNotBuiltWithStaysOut() {
        for (said in listOf("lamps for bedroom", "gift for a friend", "Lamp Corner")) assertEquals(said, emptyList<String>(), names(button(said, web = "")))
        assertEquals("its own texts pass as ever", listOf("Filters"), names(button("Filters", web = "")))
        assertEquals("nor the hint of a field", emptyList<String>(), names(RawNode("EditText", hint = "Look again for a gift", editable = true, bounds = box(0, 0, w, 100))))
        val labels = MapLabels(texts, emptySet(), setOf("Tab"))
        assertTrue(labels.passes("Filters", web = false) && labels.passes("All Filters Icon", web = true) && !labels.passes("All Filters Icon", web = false))
        // The tabs are the app's frame, also where their names come from a server.
        assertEquals(listOf("Deals", "Basket"), tabs(page(strip(2_250, 150, listOf("Deals", "Basket"), 0, called = "Tab"))))
    }

    @Test fun whoSellsAnExampleStaysOut() {
        fun of(node: RawNode, example: Boolean = true) = MapLabels(texts, emptySet(), setOf("Tab")).of(page(node), below = false, example = example).map { it.text }
        assertEquals(emptyList<String>(), of(button("Marta Quill")))
        assertEquals("what its makers gave an id", listOf("Add to cart"), of(button("Add to cart", "add-to-cart-button")))
        assertEquals("the app's own text", listOf("Filters"), of(button("Filters")))
        assertEquals("on other pages as before", listOf("All Filters Icon"), of(button("All Filters Icon"), example = false))
    }

    @Test fun whatAListHoldsIsNoNameOfTheApp() {
        fun list(vararg nodes: RawNode) = RawNode("WebView", bounds = box(0, 0, w, h), children = nodes.toList())
        assertEquals("one id, other words each time", emptyList<String>(), names(list(button("Lamp Corner", "seller"), button("Kettle House", "seller"))))
        assertEquals("one id, the same words", listOf("Add to cart"), names(list(button("Add to cart", "add"), button("Add to cart", "add"))))
        assertEquals("a number from a database", emptyList<String>(), names(list(button("Room Type", "23980681011"))))
    }

    @Test fun aFieldIsKnownByItsHintAndNeverByWhatStandsInIt() {
        assertEquals(listOf("Search shop"), names(RawNode("EditText", hint = "Search shop", text = "gift for Marta", editable = true, bounds = box(0, 0, w, 100))))
        assertEquals(emptyList<String>(), names(RawNode("EditText", text = "gift for Marta", editable = true, bounds = box(0, 0, w, 100))))
        assertEquals(emptyList<String>(), names(RawNode("EditText", hint = "Password", editable = true, password = true, bounds = box(0, 0, w, 100))))
    }

    // ---- The addresses

    @Test fun onlyAnAddressThatCanHardlyDoMoreThanShowIsOpened() {
        val hosts = setOf("www.fir.example", "fir.example")
        fun fits(a: String) = MapAddress.fits(a, hosts)
        for (good in listOf("https://www.fir.example/", "https://fir.example/gp/cart/view.html", "https://fir.example/orders", "https://fir.example/s?k={words}")) assertTrue(good, fits(good))
        for (bad in listOf("http://fir.example/orders", "https://oak.example/orders", "https://fir.example.oak.example/orders", "https://fir.example/buy/4711", "https://fir.example/s?k=lamp", "https://fir.example/s?k={words}&buy={words}",
            "https://fir.example/orders?ref=home", "https://me@fir.example/orders", "https://fir.example:8443/orders", "https://fir.example/orders#pay", "intent://fir.example/#Intent;end", "https://fir.example/%62uy", "tel:5550142",
            "https://fir.example/a/b/c/d/e/f", "https://fir.example/{words}")) assertFalse(bad, fits(bad))
        val kinds = MapAddress.Kind.entries
        val many = listOf(kinds[0] to "https://fir.example/s?k={words}", kinds[1] to "https://fir.example/find?q={words}", kinds[2] to "https://fir.example/cart", kinds[3] to "https://fir.example/orders",
            kinds[4] to "https://oak.example/account", kinds[4] to "https://fir.example/account", kinds[5] to "https://fir.example/a", kinds[5] to "https://fir.example/b", kinds[5] to "https://fir.example/c", kinds[5] to "https://fir.example/a")
        val open = MapAddress.chosen(many, hosts)
        assertEquals(MapAddress.MOST, open.size)
        assertEquals("one search at most", 1, open.count(MapAddress::searches))
        assertEquals(0, MapAddress.chosen(many, hosts, before = listOf("https://fir.example/x?k={words}")).count(MapAddress::searches))
        assertEquals("a value only in a search", emptyList<String>(), MapAddress.chosen(listOf(MapAddress.Kind.ORDERS to "https://fir.example/orders?q={words}"), hosts))
        assertEquals("https://fir.example/s?k=lamp", MapAddress.fill("https://fir.example/s?k={words}"))
    }

    // ---- The app's own texts

    @Test fun textsWithAPlaceForAValueAreLeftOut() {
        val all = mapOf(0x7F030000 to ("color" to null), 0x7F0E0003 to ("string" to "Orders"), 0x7F0E0004 to ("string" to "Hello, %1\$s"), 0x7F0E0005 to ("string" to "Hi {name}"), 0x7F0E0006 to ("string" to " Sort\u00A0by \n"),
            0x7F0E0007 to ("string" to "50% off"), 0x7F0E0008 to ("string" to "x".repeat(61)))
        assertEquals(setOf("Orders", "Sort by"), AppOwnWords.texts({ all[it]?.first }, { all[it]?.second }) - "50% off")
    }

    /** Text resources can have several large gaps in their IDs. */
    @Test fun textsBehindAHoleAreFound() {
        val all = mapOf(0x7F130000 to "Orders", 0x7F1301BF to "Filters", 0x7F1303D8 to "Help", 0x7F130721 to "Settings", 0x7F1309B4 to "Search shop", 0x7F13180A to "Sort by")
        assertEquals(all.values.toSet(), AppOwnWords.texts({ if (it in all) "string" else null }, { all[it] }))
    }

    @Test fun wordsOfAProgramAreFoundWhole() {
        val built = AppOwnWords.built("SettingsNew chatTerminals".toByteArray() + "Schließen".toByteArray(Charsets.UTF_16LE))
        for (there in listOf("Settings", "New chat", "Terminals", "Schließen")) assertTrue(there, built(there))
        for (not in listOf("Garden", "settings", "Te", "TerminalsX", "")) assertFalse(not, built(not))
    }

    @Test fun theFrameOfAPageIsWhatStandsOutsideItsLists() {
        val tab = RawNode("View", text = "Home", clickable = true)
        val sight = MapSight(listOf(RawWindow("app", "lab.fir", "", RawNode("FrameLayout", children = listOf(RawNode("Button", text = "Menu 3", clickable = true), RawNode("TextView", text = "Today"),
            RawNode("RecyclerView", scrollable = true, children = listOf(RawNode("Button", text = "Anna", clickable = true))), RawNode("EditText", id = "note", hint = "Write", editable = true), tab)), focused = true)), 1080, 2400)
        assertEquals(setOf("Button  Menu"), sight.frame(listOf(tab)))
        assertEquals(listOf("EditText note"), sight.others())
    }
}
