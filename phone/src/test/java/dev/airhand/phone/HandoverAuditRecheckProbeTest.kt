package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** When a page is handed over to the person. */
class HandoverAuditRecheckProbeTest {
    private fun b(ref: Int, t: String, role: String = "button", hint: String = "") =
        ScreenItem(ref, role, t, hint, tappable = true, area = listOf(100, 100 * ref, 900, 100 * ref + 80))
    private fun x(ref: Int, t: String, role: String = "text") = ScreenItem(ref, role, t, area = listOf(100, 100 * ref, 900, 100 * ref + 80))
    private fun field(ref: Int) = ScreenItem(ref, "field", "Yes", "Message", editable = true, area = listOf(100, 100 * ref, 900, 100 * ref + 80))
    private fun check(goal: String, view: ScreenView, ref: Int) =
        AgentGate.classify(view, emptyList(), Decision(Act.Tap(ref), "step", Effect.NONE))
    /** The owner's reply can be reviewed and dispatched. */
    private fun sendable(view: ScreenView, send: Int) =
        check("Text Sam Lee yes", view, send) is AgentGate.Check.Review
    private val words = listOf("Send money", "Gọi", "Comprar", "Pago")
    private fun chat(app: String, name: String, vararg middle: ScreenItem) =
        ScreenView(app, name, listOf(x(1, "Sam Lee", "heading")) + middle + listOf(field(6), b(7, "Send")))

    // Still blocked: a payment prompt above the heading, or a payment pop-up below it.
    @Test fun recheckRealPaymentControlsStillBlock() {
        val allowed = listOf(
            "above heading" to ScreenView("com.whatsapp", "WhatsApp", listOf(x(0, "Send money"), x(1, "Sam Lee", "heading"),
                field(6), b(7, "Send"))),
            "popup" to chat("com.whatsapp", "WhatsApp", x(3, "Send money").copy(rowInfo = RowInfo("Send money", "", "", true))),
        ).filter { sendable(it.second, 7) }.map { it.first }
        assertEquals(emptyList<String>(), allowed)
    }
}
