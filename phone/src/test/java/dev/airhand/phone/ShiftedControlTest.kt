package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ShiftedControlTest {
    private val up = ScreenItem(1, "button", "Navigate up", tappable = true, area = listOf(10, 40, 90, 100))
    private val list = ScreenItem(2, "list", "", scrollable = true, area = listOf(0, 120, 1000, 900), id = "recycler_view")
    private fun screen(vararg items: ScreenItem) = ScreenView("com.android.settings", "Settings", items.toList())

    @Test fun anOrdinaryStepFollowsASmallLayoutShift() {
        val moved = screen(up.copy(area = listOf(10, 70, 90, 130)), list.copy(area = listOf(0, 150, 1000, 980)))
        assertNull(ScreenReader.match(up, moved))
        assertEquals(listOf(10, 70, 90, 130), ScreenReader.shifted(up, moved)?.area)
        assertEquals("recycler_view", ScreenReader.shifted(list, moved)?.id)
        // Seen on Lab2: Settings' list and rows widen from 777 to 1000 after going up a page.
        val row = ScreenItem(4, "row", "Network & internet", tappable = true, area = listOf(0, 282, 777, 374))
        assertEquals(listOf(0, 282, 1000, 374), ScreenReader.shifted(row, screen(row.copy(area = listOf(0, 282, 1000, 374))))?.area)
    }

    @Test fun aShiftIsRefusedWhenFarAmbiguousResizedOrToggled() {
        assertNull(ScreenReader.shifted(up, screen(up.copy(area = listOf(10, 400, 90, 460)))))
        assertNull(ScreenReader.shifted(up, screen(up.copy(area = listOf(10, 70, 90, 130)), up.copy(ref = 5, area = listOf(900, 70, 990, 130)))))
        assertNull(ScreenReader.shifted(up, screen(up.copy(area = listOf(10, 70, 400, 130)))))
        val off = ScreenItem(3, "switch", "Dark theme", tappable = true, checked = false, area = listOf(800, 300, 950, 360))
        assertNull(ScreenReader.shifted(off, screen(off.copy(checked = true, area = listOf(800, 320, 950, 380)))))
        assertNull(ScreenReader.shifted(up, screen(up.copy(text = "Back", area = listOf(10, 70, 90, 130)))))
    }

    /** Typing changes what a field shows and not which field it is. Another field in the same place is another one, also with the same hint. */
    @Test fun aFieldIsFollowedWhileItsTextChangesAndNeverIntoAnotherOrASecretOne() {
        val name = ScreenItem(1, "field", "Ari", editable = true, tappable = true, id = "account", area = listOf(50, 400, 950, 460))
        for (field in listOf(name, name.copy(hint = "Name"), name.copy(id = "")))
            for (now in listOf(field.copy(text = "Ari Lane"), field.copy(text = ""), field.copy(area = listOf(50, 402, 950, 462))))
                assertEquals(now, ScreenReader.shifted(field, screen(now)))
        assertNull(ScreenReader.shifted(name, screen(name.copy(text = "", id = "amount"))))
        val blank = name.copy(text = "")
        // The same field, asked for in another way a moment later.
        for (id in listOf("account", "")) {
            assertNull(ScreenReader.match(blank.copy(id = id), screen(blank.copy(id = id, secret = true))))
            assertNull(ScreenReader.shifted(blank.copy(id = id), screen(blank.copy(id = id, secret = true))))
        }
    }

    @Test fun anUnlabeledIconIsNotFollowedToTheNextRow() {
        // The row's menu icon has only an id, and the list moved up by one row.
        val menu = ScreenItem(6, "button", "", tappable = true, id = "row_menu", area = listOf(900, 300, 960, 360))
        assertNull(ScreenReader.shifted(menu, screen(menu.copy(area = listOf(900, 200, 960, 260)))))
        // Still found where it was, or grown around the same place.
        assertNotNull(ScreenReader.shifted(menu, screen(menu.copy(area = listOf(900, 300, 960, 360)))))
        assertNotNull(ScreenReader.shifted(menu, screen(menu.copy(area = listOf(895, 295, 965, 365)))))
    }
}
