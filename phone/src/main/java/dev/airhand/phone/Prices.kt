package dev.airhand.phone

import java.time.LocalDate

/**
 * Every price the app shows, all in US dollars. Only text to choose by in Setup and on the page that maps apps: the app counts no costs.
 * Checked against the pages of OpenAI and Anthropic on December 27, 2026. Bring it up to date before each version, and docs/costs.md with it.
 */
internal object Prices {
    /** [input], [output]: a million tokens at the regular speed. Input read from the cache costs a twentieth. [task]: a short task in the lab, on average.
     * [searches], [thinking]: the two parts of a deep question, for a model that can be the researcher. Searches cost the same at every speed. */
    class Model(val input: Double, val output: Double, val task: Double, val searches: Double = 0.0, val thinking: Double? = null)

    private val models = mapOf(
        Sol.MODEL to Model(2.0, 10.0, task = 0.045, searches = 0.05, thinking = 0.32 / 3),
        AgentBudget.ASTRA to Model(8.0, 40.0, task = 0.14),
        ClaudeProfile.OPUS.model to Model(4.0, 20.0, task = 0.07, searches = 0.03, thinking = 0.39),
        ClaudeProfile.SONNET.model to Model(2.0, 10.0, task = 0.035))
    fun of(model: String) = models[model]

    /** How many times the regular price a speed costs. Ultrafast is on offer until [OFFER_ENDS]. */
    fun times(speed: ServiceTier, day: LocalDate) = when (speed) {
        ServiceTier.DEFAULT -> 1
        ServiceTier.FAST -> 2
        ServiceTier.ULTRAFAST -> if (day > OFFER_ENDS) 6 else 3
    }
    val OFFER_ENDS: LocalDate = LocalDate.of(2027, 2, 28)

    /** Mapping one app, as measured. */
    const val MAP = 0.30
}
