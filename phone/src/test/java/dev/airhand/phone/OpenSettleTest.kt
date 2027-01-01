package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The settle after opening an app waits for the app itself, not its starting window. */
class OpenSettleTest {
    private val splash = ScreenView("dev.airhand.lab", "Lab Chat", listOf(ScreenItem(1, "text", "Lab Chat")))
    private val empty = ScreenView("dev.airhand.lab", "Lab Chat", emptyList())
    private val chat = ScreenView("dev.airhand.lab", "Lab Chat",
        listOf(ScreenItem(1, "text", "Lab Chat"), ScreenItem(2, "row", "Sam Reed", tappable = true)))

    @Test fun afterASwitchTwoEqualReadsOfAStartingWindowAreNotEnough() {
        for (view in listOf(splash, empty)) {
            assertTrue(PhoneHands.starting(view))
            assertFalse(PhoneHands.settled(eventsQuiet = true, moving = true, still = true, view = view))
        }
        assertFalse(PhoneHands.starting(chat))
        assertTrue(PhoneHands.settled(eventsQuiet = false, moving = true, still = true, view = chat))
        assertFalse(PhoneHands.settled(eventsQuiet = true, moving = true, still = false, view = chat))
        // A field or a list to scroll is something to act on too.
        assertFalse(PhoneHands.starting(splash.copy(items = listOf(ScreenItem(1, "field", editable = true)))))
        assertFalse(PhoneHands.starting(splash.copy(items = listOf(ScreenItem(1, "list", scrollable = true)))))
        // A page Android will not show is handled by its own retry, not held here.
        assertFalse(PhoneHands.starting(empty.copy(unreadable = true)))
    }

    @Test fun withinOneAppNothingChanges() {
        // Quiet events or two equal reads end the settle as before, even on a page with no controls.
        assertTrue(PhoneHands.settled(eventsQuiet = true, moving = false, still = false, view = splash))
        assertTrue(PhoneHands.settled(eventsQuiet = false, moving = false, still = true, view = splash))
        assertFalse(PhoneHands.settled(eventsQuiet = false, moving = false, still = false, view = chat))
    }
}
