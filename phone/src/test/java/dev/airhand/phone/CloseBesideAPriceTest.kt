package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** "Close this" and "next photo" on a page with a price, without the planner. */
class CloseBesideAPriceTest {
    private fun item(ref: Int, role: String, text: String, hint: String = "", id: String = "") =
        ScreenItem(ref, role, text, hint, tappable = role != "text", area = listOf(0, ref * 60, 1000, ref * 60 + 50), id = id)
    private val close = item(1, "button", "Close")
    private val next = item(2, "button", "Next photo")
    private fun page(vararg items: ScreenItem) = ScreenView("fixture.shop", "Shop", items.toList(), window = "w1", frame = FrameStamp(1, intArrayOf(1)))
    private fun act(kind: String, view: ScreenView) =
        LocalMoves.choose(kind, null, "do it", view, listOf("Shop"), LastMove(), brightness = true).step?.act

    @Test fun aPriceElsewhereStopsNeither() {
        for (beside in listOf("Red kettle · $41", "Total", "Price 34 credits", "12,50 €", "Payment options", "Free delivery over $30", "Balance 412"))
            for (role in listOf("text", "row")) {
                val view = page(close, next, item(3, role, beside))
                assertEquals(beside, Act.Tap(1), act("close", view))
                assertEquals(beside, Act.Tap(2), act("next", view))
            }
        assertEquals("Cut off below", Act.Tap(1), act("close", page(close).copy(beyond = listOf("text|Total $41"))))
        assertEquals("A panel with a price", Act.Tap(1), act("close", page(close, item(3, "text", "Red kettle $41")).copy(dialog = true)))
    }

    @Test fun everythingElseStays() {
        fun stays(why: String, view: ScreenView) { assertNull(why, act("close", view)); assertNull(why, act("next", view)) }
        stays("its own price", page(item(1, "button", "Close", hint = "Pay $5"), item(2, "button", "Next photo", hint = "Pay $5")))
        stays("its own resource", page(item(1, "button", "Close", id = "buy_button"), item(2, "button", "Next photo", id = "buy_button")))
        stays("a dangerous word on the page", page(close, next, item(3, "button", "Delete")))
        stays("a call", page(close, next, item(3, "button", "End call")))
        stays("a message field", page(close, next, ScreenItem(3, "field", "", "Message", editable = true, area = listOf(0, 900, 900, 960))))
        stays("a wallet", page(close, next).copy(app = "com.samsung.android.spay"))
        stays("a payment window", page(close, next).copy(paymentMetadata = true))
        stays("half a page", page(close, next).copy(partial = true))
        stays("a private page", page(close, next).copy(secret = true))
        assertNull("It may answer a question", act("close", page(close, item(3, "button", "Pay $41")).copy(dialog = true)))
        assertNull("Two of them", act("close", page(close, close.copy(ref = 4), item(3, "text", "$41"))))
        // A tab or a known name found by its words keeps its strictness.
        assertFalse(AgentGate.sure(page(item(1, "button", "Menu"), item(3, "text", "Total $41")), Act.Tap(1)))
        assertTrue(AgentGate.sure(page(item(1, "button", "Menu")), Act.Tap(1)))
    }
}
