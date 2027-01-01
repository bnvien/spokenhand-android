package dev.airhand.phone

/** Trusted task fields for the synthetic catalogue. Never infer a budget from arbitrary speech.
 * Only the catalogue's two complete USD card formats are understood. Other rows need a visit. */
internal class ListingCriteria(val budget: IntRange, private val features: List<String>, unit: String) {
    enum class Action { EXCLUDE, KEEP_FOR_RANKING, INSPECT }

    private val amount = Regex("""\$(0|[1-9][0-9]{0,5})""")
    private val measure = Regex("""[1-9][0-9]{0,4} ${Regex.escape(unit)}""")

    init {
        require(!budget.isEmpty() && budget.first >= 0 && features.isNotEmpty())
        require((features + unit).all { it.isNotBlank() && '|' !in it })
    }

    // Ranking hints only. Neither one establishes eligibility or a payable total.
    fun metric(quote: String): Int = quote.take(380).split(" | ").singleOrNull(measure::matches)
        ?.substringBefore(' ')?.toIntOrNull() ?: 0

    fun basePrice(quote: String): Int? = quote.substringBefore(" | ").takeIf(amount::matches)
        ?.drop(1)?.toIntOrNull()

    // Optional trusted limits on the synthetic shop's structured details. Ranking
    // and interpretation of all other fields belong to the planner.
    fun eligible(quote: String): Boolean {
        val fields = quote.split(" | ")
        val price = basePrice(quote) ?: return false
        val fee = fields.last().takeIf { it.startsWith("Mandatory fee ") }?.removePrefix("Mandatory fee ")
            ?.takeIf(amount::matches)?.drop(1)?.toInt() ?: return false
        return price + fee in budget && fields.drop(1).take(features.size) == features &&
            fields.count { it.startsWith("Mandatory fee ") } == 1
    }

    fun assess(quote: String): Action {
        if (quote.length !in 1..380) return Action.INSPECT
        val fields = quote.split(" | ")
        if (!amount.matches(fields.first()) || !fields.last().startsWith("Mandatory fee $")) return Action.INSPECT
        val fee = fields.last().removePrefix("Mandatory fee ")
        if (!amount.matches(fee)) return Action.INSPECT
        val complete = fields.size == features.size + 3 &&
            fields.drop(1).take(features.size) == features && measure.matches(fields[fields.lastIndex - 1])
        if (!complete && fields.size != 2) return Action.INSPECT
        val total = fields.first().drop(1).toInt() + fee.drop(1).toInt()
        return when {
            total !in budget -> Action.EXCLUDE
            complete -> Action.KEEP_FOR_RANKING
            else -> Action.INSPECT
        }
    }
}
