package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The voice silently knows what the planner sees, does and finds, and nothing that is held back from it. */
class PhoneNowTest {
    private val noted = mutableListOf<String>()
    private val seen = mutableListOf<ScreenView>()
    private val told = mutableListOf<String>()
    private var private = false
    private val log = object : WorkLog {
        override fun noted(facts: String) { noted += facts }
        override fun seen(view: ScreenView) { seen += view }
        override fun gathering(app: String) = true
        override fun failed(way: String) = Unit
    }
    private val now = PhoneNow(log, { private }) { told += it.brief; more += it.more; about += it.about.orEmpty() }
    private val more = mutableListOf<String?>()
    private val about = mutableListOf<String>()
    private fun page(title: String, app: String = "Lab Maps") = ScreenView("lab", app, listOf(ScreenItem(1, "heading", title), ScreenItem(2, "text", "Closes at 6")))
    private fun facts(text: String) = checkNotNull(EngineJson.read(text.substring(text.indexOf('{'))))

    @Test fun itTellsThePageTheStepAndWhatWasFoundAndOnlyWhenSomethingChanged() {
        now.seen(page("Quill Tires"))
        now.seen(page("Quill Tires"))
        now.doing(null)
        now.doing("Reading the reviews")
        now.doing("Reading the reviews")
        now.noted("Quill Tires: 4.7 stars")
        now.seen(page("Fern Automotive"))
        assertEquals(4, told.size)
        assertEquals(mapOf("app" to "Lab Maps", "shows" to listOf("Quill Tires", "Closes at 6")), facts(told[0]))
        assertEquals(mapOf("app" to "Lab Maps", "shows" to listOf("Fern Automotive", "Closes at 6"), "doing" to "Reading the reviews",
            "found" to listOf("Quill Tires: 4.7 stars")), facts(told[3]))
        assertEquals("Short pages have no more to say", listOf(null, null, null, null), more)
        // The work log gets everything as before.
        assertEquals(3, seen.size)
        assertEquals(listOf("Quill Tires: 4.7 stars"), noted)
        assertTrue(now.gathering("Lab Maps"))
    }

    @Test fun whatIsHeldBackIsNeverToldAndThePageBeforeItIsWithdrawn() {
        val password = page("Sign in").let { it.copy(items = it.items + ScreenItem(3, "field", "", secret = true)) }
        for (view in listOf(password, PrivateScreens.view("bank", "Lab Bank"), CallScreen.view(), page("Notice", "").copy())) {
            told.clear()
            now.seen(page("Quill Tires"))
            now.seen(view)
            now.noted("The code is 4417")
            assertEquals(PhoneNow.HIDDEN, told.last())
            assertEquals(listOf(null, PhoneNow.HIDDEN, null), PhoneNow.of(view).let { listOf(it.about, it.brief, it.more) })
        }
        assertFalse(told.any { "4417" in it || "Sign in" in it || "Lab Bank" in it })
        now.seen(page("Quill Tires"))
        assertFalse("4417" in told.last())
        private = true
        now.noted("Mira lives in Birch Lane")
        now.seen(page("Mira"))
        assertEquals(PhoneNow.HIDDEN, told.last())
        assertFalse(told.any { "Mira" in it })
    }

    @Test fun everySizeFitsAndTheRestHasWhatTheShortFormLeftOut() {
        now.seen(page("Ü".repeat(300), "Lab Öl"))
        repeat(40) { now.noted("Kettle $it is \"in stock\" at Lab Harbor for ${it + 20} credits, délai: 2 jours") }
        assertTrue(told.all { LiveTokens.fits(it, 140) } && about.all { LiveTokens.fits(it, 70) } && more.all { it == null || LiveVoiceWire.fits(it) })
        now.seen(ScreenView("lab", "Lab Harbor", List(80) { ScreenItem(it + 1, "row", "Kettle number $it with a long description of its handle, its lid and its warranty") }))
        assertTrue("Kettle 39" in told.last())
        val rest = checkNotNull(more.last())
        assertTrue(rest, "Kettle 39" in rest && "number 5 with a long description of its handle, its lid and its warranty" in rest)
        assertTrue("The room is used", LiveTokens.count(rest) > 430)
        assertTrue(rest.startsWith("More of the same page, for your information only: {"))
    }

    // ---- What a page is about when nothing on it is marked as a heading, as in nearly every real app.

    private fun recorded(name: String) = ScreenJson.readView(checkNotNull(javaClass.getResourceAsStream("/screens/$name.view.json")).bufferedReader().readText())
    private fun shows(view: ScreenView) = PhoneNow.of(view).let { listOfNotNull(it.brief, it.more) }.flatMap { (facts(it)["shows"] as? List<*>).orEmpty() }.map { it as String }

    @Test fun recordedPagesWithoutAHeadingSayWhatTheyAreAbout() {
        for ((name, first) in listOf("messages-chat-contact" to "Robin Vale", "settings-display" to "Display & touch", "clock-timer" to "Timers",
            "calendar-start" to "December 2026", "contacts-new" to "Create contact", "settings-lock" to "Choose a screen lock"))
            assertEquals(name, first, shows(recorded(name)).first())
        // The open place of a map stands behind the words of the search.
        assertTrue(shows(recorded("maps-home")).toString(), shows(recorded("maps-home")).take(2).any { it.startsWith("Powell's City of Books") })
        assertTrue("Dark theme (off)" in shows(recorded("settings-display")))
        assertTrue("Timers (selected)" in shows(recorded("clock-timer")))
        val files = java.io.File("src/test/resources/screens").listFiles()!!.filter { it.name.endsWith(".view.json") }
        for (file in files) PhoneNow.of(ScreenJson.readView(file.readText())).let { now ->
            assertTrue(file.name, LiveTokens.fits(now.about.orEmpty(), 70) && LiveTokens.fits(now.brief, 140) && now.more?.let(LiveVoiceWire::fits) != false)
        }
        // The ways to the other pages of an app say nothing about the open one.
        assertFalse(shows(recorded("clock-timer")).any { it == "Stopwatch" || it == "Bedtime" })
    }

    @Test fun aHeadingFurtherDownIsNotWhatThePageIsAboutAndEveryWritingHasRoom() {
        val rows = listOf("Quill Tires", "4.7 stars", "Closed today", "Reviews")
        val view = ScreenView("lab", "Lab Maps", rows.mapIndexed { i, it -> ScreenItem(i + 1, "row", it) } + ScreenItem(9, "heading", "Places like this"))
        assertEquals(rows + "Places like this", shows(view))
        val wide = ScreenView("lab", "Lab Maps", List(6) { ScreenItem(it + 1, "row", "$it " + "店舗名と住所".repeat(9)) })
        assertTrue("${shows(wide)}", shows(wide).size >= 3)
    }

    @Test fun whatIsTypedAndWhatOnlyOperatesThePageStaysOut() {
        val view = ScreenView("lab", "Lab Chat", listOf(
            ScreenItem(1, "button", "Send", tappable = true), ScreenItem(2, "field", "My draft", editable = true),
            ScreenItem(3, "row", "More", tappable = true, area = listOf(938, 52, 995, 120)), ScreenItem(4, "row", "Nora Feld · Lunch at one?", tappable = true, area = listOf(0, 130, 1000, 230)),
            ScreenItem(5, "text", "Lunch at one?", area = listOf(100, 180, 400, 210)), ScreenItem(6, "text", "·"), ScreenItem(7, "radio", "Week", checked = false),
            ScreenItem(8, "radio", "Month", checked = true), ScreenItem(9, "text", "System panel", passing = true)))
        assertEquals(listOf("Nora Feld · Lunch at one?", "Month (on)"), shows(view))
    }

    /** Page text goes the same way as the title did: nothing of it from a page with a secret field, a dark phone or a private request. */
    @Test fun noLineOfAPageThatIsHeldBackIsTold() {
        val rows = listOf(ScreenItem(1, "row", "Lab Bank account"), ScreenItem(2, "text", "Balance 912 credits"))
        val open = ScreenView("lab", "Lab Bank", rows)
        assertTrue("Balance" in PhoneNow.of(open).brief)
        for (view in listOf(open.copy(items = rows + ScreenItem(3, "field", "", hint = "PIN", secret = true)), open.copy(secret = true), open.copy(unreadable = true), open.copy(dark = true))) {
            told.clear()
            now.seen(page("Quill Tires"))
            now.seen(view)
            assertEquals(PhoneNow.HIDDEN, told.last())
            assertEquals(listOf(null, PhoneNow.HIDDEN, null), PhoneNow.of(view).let { listOf(it.about, it.brief, it.more) })
            assertFalse(told.any { "Balance" in it || "account" in it })
        }
        told.clear()
        private = true
        now.seen(open)
        now.doing("Opening the account")
        assertFalse(told.any { "Balance" in it || "account" in it })
    }

    @Test fun aClockThatGoesOnIsNoNewPageButAnotherPersonOrSwitchIs() {
        fun chat(who: String, at: String, on: Boolean = true) = PhoneNow.of(ScreenView("lab", "Lab Chat", listOf(
            ScreenItem(1, "row", who), ScreenItem(2, "text", "Seen at $at"), ScreenItem(3, "switch", "Silent", checked = on)))).brief
        assertTrue(PhoneNow.same(chat("(202) 555-0134", "5:53"), chat("(202) 555-0134", "5:54")))
        assertFalse(PhoneNow.same(chat("(202) 555-0162", "5:53"), chat("(202) 555-0134", "5:53")))
        assertFalse(PhoneNow.same(chat("Nora", "5:53", on = false), chat("Nora", "5:53")))
        // A number that was found always counts.
        now.seen(ScreenView("lab", "Lab Maps", listOf(ScreenItem(1, "row", "Quill Tires"), ScreenItem(2, "text", "say \"hi]\" 3"))))
        now.noted("4.7 stars")
        now.noted("4.8 stars")
        assertEquals(3, told.size)
    }
}
