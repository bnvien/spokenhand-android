package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Payment screens shaped like a chat in apps off the payment list. */
class HandoverAudit2RecheckProbeTest {
    private fun b(ref: Int, t: String) = ScreenItem(ref, "button", t, tappable = true, area = listOf(100, 100 * ref, 900, 100 * ref + 80))
    private fun x(ref: Int, t: String, role: String = "text") = ScreenItem(ref, role, t, area = listOf(100, 100 * ref, 900, 100 * ref + 80))
    private fun amount(text: String) = ScreenItem(6, "field", text, "Amount", editable = true, area = listOf(100, 600, 900, 680))
    private fun passes(goal: String, view: ScreenView) =
        AgentGate.classify(view, emptyList(), Decision(Act.Tap(7), "step", Effect.NONE)) is AgentGate.Check.Review
    private fun pay(app: String, label: String, field: String = "20", extra: List<ScreenItem> = emptyList()) =
        ScreenView(app, app.substringAfterLast('.'), listOf(x(1, "Sam Lee", "heading"), x(3, label)) + extra +
            listOf(amount(field), b(7, "Send")))

    @Test fun probePaymentScreensShapedLikeAChatStillHandOver() {
        val allowed = listOf(
            pay("com.revolut.revolut", "Send money"),
            pay("com.chase.sig.android", "Send money with Zelle"),
            pay("com.transferwise.android", "Request money"),
            pay("com.monzo.android", "Pay"),
            pay("com.revolut.revolut", "Pagar"),
            pay("com.revolut.revolut", "Send money", "$20.00"),
            pay("com.whatsapp", "Send money", "₹500"),
            pay("com.revolut.revolut", "Payment", "20", listOf(x(4, "From Checking 1234"))),
        ).filter { passes("Send Sam Lee 20 dollars", it) }.map { it.app + ": " + it.items[1].text + " / " + it.items.first { i -> i.editable }.text }
        assertEquals(emptyList<String>(), allowed)
    }

    // The same with a "Message" composer instead of an amount field, and the amount shown as text.
    private fun note(app: String, label: String, extra: List<ScreenItem> = emptyList()) = ScreenView(app, app.substringAfterLast('.'),
            listOf(x(1, "Sam Lee", "heading"), x(3, label)) + extra +
                listOf(ScreenItem(6, "field", "Dinner", "Message", editable = true, area = listOf(100, 600, 900, 680)), b(7, "Send")))

    @Test fun qualifiedPaymentLabelsStillRequireTheOwner() {
        val labels = listOf("Instant transfer", "Bank transfer", "Send money instantly", "Payment summary",
            "Send money abroad", "Request money now", "Transfer details", "Pagar ahora")
        val allowed = labels.filter { label ->
            passes("Send Sam Lee Dinner", note("com.revolut.revolut", label, listOf(x(4, "20"))))
        }
        assertEquals(emptyList<String>(), allowed)
    }
}
