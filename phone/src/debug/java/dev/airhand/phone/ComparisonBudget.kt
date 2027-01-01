package dev.airhand.phone

/** One read-only comparison. Progress restores a short runway, never a new request.
 * The access window, retry counters and planner call allowance are never reset. */
internal class ComparisonBudget(private val extend: Boolean) {
    private val seen = mutableSetOf<String>()
    private val finalists = mutableSetOf<String>()
    private val details = mutableSetOf<String>()
    val ceiling = if (extend) 45 else START
    private var calls = 0
    var limit = START
        private set

    // Allow one viewport of four detail visits and returns plus navigation.
    private fun milestone(used: Int) {
        if (extend) limit = maxOf(limit, minOf(ceiling, used + 10))
    }

    fun page(variants: Set<String>, used: Int) {
        if (seen.addAll(variants)) milestone(used)
    }

    fun inspected(variant: String, used: Int) {
        if (variant in seen && details.add(variant)) milestone(used)
    }

    fun verifying(variant: String, used: Int) {
        if (variant in seen && finalists.add(variant)) milestone(used)
    }

    fun allowPlannerCall() = ++calls <= START

    // The comparison prototype is not part of the app. It keeps the runway its study was measured with.
    private companion object { const val START = 30 }
}
