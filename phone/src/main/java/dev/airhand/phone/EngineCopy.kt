package dev.airhand.phone

import java.math.BigDecimal

/** Setup uses the same descriptors as task selection. */
internal object EngineCopy {
    fun speedName(speed: ServiceTier) = when (speed) {
        ServiceTier.DEFAULT -> "Regular"
        ServiceTier.FAST -> "Fast"
        ServiceTier.ULTRAFAST -> "Ultrafast"
    }

    /** A speed in Setup's list: its name, its prices per million tokens and what a short task cost in the lab. */
    fun speed(profile: LineProfile, day: java.time.LocalDate = java.time.LocalDate.now()): String {
        val times = Prices.times(profile.speed, day)
        val task = Prices.of(profile.model)?.let { "\nAbout ${usd(it.task * times)} for a short task" }.orEmpty()
        return "${speedName(profile.speed)}\n${prices(profile.model, times)}$task"
    }

    fun helperSpeed(speed: ServiceTier, day: java.time.LocalDate = java.time.LocalDate.now()) =
        "${speedName(speed)}\n${prices(Sol.MODEL, Prices.times(speed, day))}"

    private fun usd(value: Double) = "$" + BigDecimal.valueOf(value).setScale(2, java.math.RoundingMode.HALF_UP).toPlainString().removeSuffix(".00")
    private fun prices(model: String, times: Int) = Prices.of(model)?.let { "${usd(it.input * times)} in · ${usd(it.input / 20 * times)} cached · ${usd(it.output * times)} out" }.orEmpty()

    const val SUBSCRIPTION = "Uses your ChatGPT subscription. Steps can take longer than with an API key."
    /** The parts by the company whose model they use now, for the choice between key and subscription. */
    fun users(planner: KeySlot?, helper: KeySlot): Map<KeySlot, String> =
        listOf("Planner" to planner, "Helper" to helper).mapNotNull { (name, slot) -> slot?.let { it to name } }
            .groupBy({ it.first }, { it.second }).mapValues { it.value.joinToString(", ") }

    /** What the owner should know before picking a speed of [model]. */
    fun speedNote(model: String, day: java.time.LocalDate = java.time.LocalDate.now()) = speedNote(Engines.speeds(model).map { it.speed }, day)
    fun speedNote(speeds: List<ServiceTier>, day: java.time.LocalDate = java.time.LocalDate.now()): String {
        val rises = ServiceTier.ULTRAFAST in speeds && day <= Prices.OFFER_ENDS
        if (speeds.size < 2) return "Prices per million tokens. This model has one speed."
        return "Prices per million tokens. If a speed is busy, $APP_NAME uses the next slower, cheaper one." +
            if (rises) " Ultrafast costs twice as much after ${Prices.OFFER_ENDS.format(java.time.format.DateTimeFormatter.ofPattern("MMMM d, yyyy", java.util.Locale.US))}." else ""
    }

    private fun parts(choice: EngineChoice) = listOfNotNull(
        Engines.info(Part.CONVERSATION, choice.conversation),
        choice.ears?.let { Engines.info(Part.EARS, it) },
        choice.voice?.let { Engines.info(Part.VOICE, it) },
        Engines.info(Part.BRAIN, choice.brain)
    )

    fun slots(choice: EngineChoice?): List<KeySlot> {
        if (choice == null) return listOf(KeySlot.OPENAI)
        // The voice and the helper use OpenAI whichever model plans.
        return (listOf(KeySlot.OPENAI) + parts(choice).filter { it.needsKey }.map { part ->
            KeySlot.keys.single { it.provider == part.provider }
        }).distinct().filter { it in KeySlot.keys }
    }

    fun recipient(choice: EngineChoice?): String {
        if (choice == null) return KeySlot.OPENAI.provider
        return parts(choice).filter { Sends.SCREEN in it.sends }
            .map { it.provider }.distinct().joinToString(" and ").ifEmpty { "this phone" }
    }
}
