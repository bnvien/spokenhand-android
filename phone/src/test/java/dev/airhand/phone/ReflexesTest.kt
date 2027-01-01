package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ReflexesTest {
    private val apps = listOf("Maps", "World Clock", "Messages", "Photos")
    private fun view(vararg labels: String, role: String = "button") = ScreenView("app", "App",
        labels.mapIndexed { i, name -> ScreenItem(i + 1, role, name, tappable = true) })
    private val main = view("Photos", "Menu", "Next photo", "Previous picture", "Share")
    private val tabs = view("Overview", "Reviews", "Photos", role = "tab").let {
        it.copy(items = it.items.map { item -> item.copy(selected = item.ref == 2) })
    }
    private val rows = view("Cafe", "Market", "Books", "Park", role = "row").let {
        it.copy(items = it.items.map { row -> row.copy(id = "conversation_preview") })
    }


    @Test fun disablingScrollLeavesOtherShortcutsAlone() {
        val kind = Shortcuts.Kind.SCROLL
        val original = Shortcuts.on(kind)
        try {
            Shortcuts.set(kind, false)
            assertNull(Reflexes.decide("scroll down", main, apps))
            assertEquals(Act.Back, Reflexes.decide("go back", main, apps)?.act)
            Shortcuts.set(kind, true)
            assertEquals(Act.Scroll(null, Direction.DOWN), Reflexes.decide("scroll down", main, apps)?.act)
        } finally {
            Shortcuts.set(kind, original)
        }
    }

    @Test fun replayRecordedNavigationAndAmbiguity() {
        fun recorded(name: String) = ScreenJson.readView(checkNotNull(
            javaClass.getResourceAsStream("/screens/$name.view.json")).bufferedReader().use { it.readText() })
        fun step(name: String, phrase: String) = Reflexes.decide(phrase, recorded(name), apps)?.act
        assertEquals(Act.Tap(13), step("clock-alarms", "Tap World Clock"))
        assertEquals(Act.Tap(14), step("clock-alarms", "Tap Timers"))
        assertEquals(Act.OpenApp("Maps"), step("home-wide", "Open Maps"))
        assertEquals(Act.Tap(7), step("home-cover", "Tap Photos"))
        assertEquals(Act.Tap(15), step("maps-home", "Show Directory"))
        assertEquals(Act.Tap(2), step("messages-inbox", "Tap Search messages"))
        assertEquals(Act.Tap(1), step("settings-main", "Tap Search Settings"))
        assertNull(step("clock-new-alarm", "Back")) // Time picker dialog.
        assertEquals(Act.Home, step("calendar-start", "Go home"))
        assertNull(step("app-drawer", "Photos")) // Duplicate launcher entries.
        assertNull(step("contacts-list", "Allow"))
        assertNull(step("chrome-start", "Sign in"))
        assertNull(step("settings-display", "Dark theme")) // Opening details or toggling?
        assertNull(step("contacts-new", "Delete"))
    }

    @Test fun confirmationLabelsAndDialogsStillUsePlanning() {
        for (label in listOf("OK", "Yes", "Confirm", "Submit", "Accept", "Answer", "Share", "Remove",
            "Discard", "End call", "Place your order", "Confirm and pay")) {
            for (phrase in listOf(label, "Tap $label", "Press $label", "Show $label", "Open $label"))
                assertNull(phrase, Reflexes.decide(phrase, view(label), apps))
        }
        for (label in listOf("Send", "Delete", "Post")) {
            assertNull(Reflexes.decide(label, view(label), apps))
            assertEquals(Act.Tap(1), Reflexes.decide("Tap $label", view(label), apps)?.act)
        }
        for (label in listOf("Photos", "Menu", "Overview", "Directory"))
            assertNull(Reflexes.decide(label, view(label), apps))
        for (phrase in listOf("Open Maps", "Tap Menu", "Back", "scroll down", "next photo"))
            assertNull(Reflexes.decide(phrase, main.copy(dialog = true), apps))
        assertEquals(Act.Tap(1), Reflexes.decide("Tap arrow", view("arrow").copy(
            items = listOf(ScreenItem(1, "button", "arrow", id = "action_send", tappable = true))), apps)?.act)
    }

    @Test fun certainOneStepCommands() {
        var count = 0
        fun test(screen: ScreenView, expected: Act, vararg phrases: String) {
            for (phrase in phrases) {
                count++
                val step = Reflexes.decide(phrase, screen, apps)
                assertEquals(phrase, expected, step?.act)
                assertEquals(Effect.NONE, step?.effect)
            }
        }
        test(main, Act.Back, "Back", "Go back", "take me back", "Please go back.", "back please")
        test(main, Act.Home, "Home", "Go home", "go to the home screen", "Home screen")
        for ((dir, opposite) in listOf(Direction.UP to Direction.DOWN, Direction.DOWN to Direction.UP,
            Direction.LEFT to Direction.RIGHT, Direction.RIGHT to Direction.LEFT)) {
            test(main, Act.Scroll(null, dir), "scroll $dir", "Swipe $opposite")
        }
        test(main, Act.OpenApp("Maps"), "Open Maps", "launch Maps", "go to Maps", "open the Maps app")
        test(main, Act.OpenApp("World Clock"), "Start World Clock", "SWITCH TO WORLD CLOCK")
        test(main, Act.Tap(1), "Select photos", "Tap photos", "Tap on photos")
        test(main, Act.Tap(2), "Press Menu", "Show the menu", "press menu")
        test(main, Act.Tap(3), "Next photo", "Show the next picture")
        test(main, Act.Tap(4), "previous image", "Go to the previous photo")
        test(tabs, Act.Tap(1), "previous tab", "switch to the previous tab", "Go to Overview")
        test(tabs, Act.Tap(3), "next tab", "go to the next tab", "Tap the photos tab")
        assertEquals(39, count)
    }

    @Test fun ambiguousCompoundAndFinalCommandsFallThrough() {
        var count = 0
        fun miss(screen: ScreenView, vararg phrases: String) {
            for (phrase in phrases) {
                count++
                assertNull(phrase, Reflexes.decide(phrase, screen, apps))
            }
        }
        miss(main, "go back and open Maps", "home then Messages", "open Maps and find lunch",
            "next photo or menu", "don't go back", "scroll until you find the hotel", "go back if you can",
            "send it", "scroll up twice", "Photos?", "Which photos", "Please open the best one", "menu prices",
            "find photos", "go to the next tab", "tap it", "next", "the second one", "what does the menu say",
            "launch Calculator", "buy coffee", "can you open Maps and check traffic", "go back before lunch",
            "Where is home", "show me the photos and then the menu", "next tab", "open Messages with Sam")
        miss(view("Menu", "Menu", "Photos", "Photos"), "Menu", "Photos", "tap Menu", "press Photos")
        miss(view("Send", "Post", "Call", "Delete", "Buy", "Install", "Log in", "Pay", "Grant access"),
            "Send", "Post", "Call", "Delete", "Buy", "Install", "Log in", "Pay", "Grant access")
        miss(view("Photo", role = "switch"), "Photo")
        // A numbered result is the planner's.
        miss(rows, "first result", "The second one", "Tap the second result", "select the last one")
        miss(view("A", role = "row"), "the second one")
        miss(view("one", "two", role = "tab"), "next tab")
        assertEquals(47, count)
        assertNull(Reflexes.decide("open Maps", main, listOf("Maps", "MAPS")))
    }
}
