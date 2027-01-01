package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** What the app itself calls final, while an app is mapped: in a shop a price stands on every page. */
class MapFinalTest {
    private fun shop(vararg items: ScreenItem, price: Boolean = true) = ScreenView("lab.fir", "Fir Shop", (items.toList() + if (price) listOf(ScreenItem(0, "text", "Copper kettle"), ScreenItem(0, "text", "\$58.00")) else emptyList())
        .mapIndexed { i, it -> it.copy(ref = i + 1, area = listOf(0, i * 50, 400, i * 50 + 40)) })
    private fun button(text: String, id: String = "") = ScreenItem(0, "button", text, tappable = true, id = id)
    private fun final(item: ScreenItem) = AgentGate.namesFinal(shop(item), Act.Tap(1))

    @Test fun aPriceOnThePageAloneMakesNothingFinal() {
        for (name in listOf("All Filters Icon", "Room Type", "Condition", "Color & Finish")) {
            assertFalse(name, final(button(name)))
        }
    }

    @Test fun whatSaysSoItselfStaysFinal() {
        for (name in listOf("Buy now", "Place your order", "Pay", "Subscribe", "Send", "Delete", "Confirm", "Continue", "Checkout", "Call", "Post", "Donate", "Kettle for \$58.00", "Get it for 12 €"))
            assertTrue(name, final(button(name)))
        assertTrue("by its id", final(button("Go", "place_order_button")))
        assertTrue("in a dialog", AgentGate.namesFinal(shop(button("OK"), ScreenItem(0, "text", "Pay \$58.00?")).copy(dialog = true), Act.Tap(1)))
        assertTrue("one that is not there", AgentGate.namesFinal(shop(), Act.Tap(99)))
    }
}
