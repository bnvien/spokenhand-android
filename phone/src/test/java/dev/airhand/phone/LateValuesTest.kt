package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A page that changes the chosen option first and its price and date later. Invented shop and goods. */
class LateValuesTest {
    private fun page(option: String, price: String, date: String, app: String = "lab.fir") = ScreenView(app, "Fir", listOf(
        ScreenItem(1, "heading", "Kettle"), ScreenItem(2, "text", "Size: $option"), ScreenItem(3, "text", price), ScreenItem(4, "text", date),
        ScreenItem(5, "button", "Small", tappable = true), ScreenItem(6, "button", "Large", tappable = true),
        ScreenItem(7, "switch", "Gift wrap", tappable = true, checked = false)))
    private val small = page("Small", "40", "Monday")
    private val between = page("Large", "40", "Monday")
    private val large = page("Large", "55", "Friday")

    private var now = 0L
    private fun await(vararg reads: ScreenView?): ScreenView? {
        now = 0
        var i = 0
        return LateValues.await(between, { reads[minOf(i++, reads.lastIndex)] }, { now }, { now += it })
    }

    @Test fun onlyTheChosenOptionChangedSoFar() {
        assertTrue(LateValues.partial(small, between, Act.Tap(6)))
        assertFalse("nothing changed", LateValues.partial(small, small, Act.Tap(6)))
        assertFalse("all of it changed", LateValues.partial(small, large, Act.Tap(6)))
        assertFalse("another app", LateValues.partial(small, page("Large", "40", "Monday", "lab.oak"), Act.Tap(6)))
        assertFalse("a switch", LateValues.partial(small, between, Act.Tap(7)))
        assertFalse("no tap", LateValues.partial(small, between, Act.Back))
        val marked = small.copy(items = small.items.map { if (it.ref == 6) it.copy(selected = true) else it })
        assertTrue("only marked as chosen", LateValues.partial(small, marked, Act.Tap(6)))
    }

    @Test fun waitsForTheRestAndForTwoReadsThatAgree() {
        val half = page("Large", "55", "Monday")
        assertEquals(large, await(between, between, half, large, large))
        assertTrue(now < LateValues.LIMIT_MS)
        assertNull("nothing more came", await(between))
        assertTrue(now in LateValues.LIMIT_MS..LateValues.LIMIT_MS + LateValues.STEP_MS)
        assertNull("the screen may not be read", await(between, null))
        val other = page("x", "y", "z", "lab.oak")
        assertEquals(other, await(other))
    }

    @Test fun aFieldThatOffersItsWholeTextMayBeReplaced() {
        val item = ScreenItem(1, "field", "fir.example", editable = true)
        val full = "https://fir.example/kettles?size=large"
        assertTrue(FieldEdit.offersAll(item, full, 0, full.length))
        assertFalse("a cursor at the end", FieldEdit.offersAll(item, full, full.length, full.length))
        assertFalse("part of it", FieldEdit.offersAll(item, full, 0, 5))
        assertFalse(FieldEdit.offersAll(item, "", 0, 0))
        assertFalse(FieldEdit.offersAll(item.copy(secret = true), full, 0, full.length))
        assertFalse(FieldEdit.offersAll(item.copy(truncated = true), full, 0, full.length))
    }
}
