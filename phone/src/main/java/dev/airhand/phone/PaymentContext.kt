package dev.airhand.phone

import java.text.Normalizer

/** Evidence from the open form, independent of the app and the proposed message body. */
internal object PaymentContext {
    private val boundary = Regex("""(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])""")
    private fun words(raw: String) = Route.words(Normalizer.normalize(raw, Normalizer.Form.NFC))
    private val instrument = Regex(
        """\b(?:wallet|bank account|bank wire|bank transfer|debit|credit card|card (?:ending|number|details)|""" +
            """(?:visa|mastercard|amex|discover|card)(?: ending(?: in)?)? \d+|bitcoin|crypto|btc|usdt|upi|service fee|recipient gets)\b""")
    private val resource = Regex(
        """\b(?:payments?|pay|amount|wallet|money|transfer|funds|""" +
            """card number|card holder|cvv|iban|wire)\b""")
    private val numericAction = Regex("""\b(?:send|pay|transfer|collect|request) \d""")

    // Read before the accessibility summary folds label children into a button or omits an icon.
    // A package prefix is not evidence about the control.
    fun paymentId(id: String): Boolean {
        if (id.isBlank()) return false
        val label = words(id.substringAfterLast('/').replace(boundary, " "))
        return resource.containsMatchIn(label) || instrument.containsMatchIn(label) || numericAction.containsMatchIn(label)
    }

    private val action = Regex(
        """\b(?:(?:send|request|transfer|make|wire) (?:a )?(?:money|payments?|funds)|(?:google|samsung) pay)\b""")
    private val form = Regex(
        """(?:make |enter )?(?:a |an )?(?:payments?|transfer|money|amount|funds|request|collect)(?: (?:request|""" +
            """payment|transfer|money|funds|to send|to)(?: .*)?)?""")
    private val purpose = Regex(
        """^(?:instant |international |new |review |confirm )?(?:payments?|transfer|amount|money|funds|cash|""" +
            """recipient gets|balance|fee|total|checkout)\b""")

    fun paymentTitle(raw: String): Boolean {
        if (raw.isBlank()) return false
        val title = words(raw)
        return title == "pay" || action.containsMatchIn(title) || instrument.containsMatchIn(title) || purpose.containsMatchIn(title) ||
            form.matches(title) || numericAction.containsMatchIn(title)
    }
}
