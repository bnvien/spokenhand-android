package dev.airhand.phone

internal enum class OpenAiProfile(
    override val id: String, override val model: String, override val title: String, override val effort: String,
    /** Sent on every call. Null sends none, so the project's own default applies. */
    val tier: ServiceTier? = null
) : LineProfile {
    SOL_LOW("openai-sol-low", Sol.MODEL, "GPT-6.2 Sol", "low"),
    /** Falls back to fast and then default within one decision. */
    SOL_LOW_ULTRAFAST("openai-sol-low-ultrafast", Sol.MODEL, "GPT-6.2 Sol, ultrafast", "low", ServiceTier.ULTRAFAST),
    SOL_LOW_FAST("openai-sol-low-fast", Sol.MODEL, "GPT-6.2 Sol, fast", "low", ServiceTier.FAST),
    SOL_MEDIUM("openai-sol-medium", Sol.MODEL, "GPT-6.2 Sol", "medium"),
    ASTRA_LOW("openai-astra-low", AgentBudget.ASTRA, "GPT-6.3 Astra", "low"),
    /** The provider refuses ultrafast for Astra (checked December 22, 2026). */
    ASTRA_LOW_FAST("openai-astra-low-fast", AgentBudget.ASTRA, "GPT-6.3 Astra, fast", "low", ServiceTier.FAST),
    ASTRA_MEDIUM("openai-astra-medium", AgentBudget.ASTRA, "GPT-6.3 Astra", "medium");

    override val speed get() = tier ?: ServiceTier.DEFAULT
    override val provider: LineProvider get() = OpenAiLine
    /** An attached web search makes each of OpenAI's answers slower, with a key by about 0.4 s and on a subscription by more than a second. So there are two connections. */
    override val searches get() = false
    override fun searching(): LineProfile = SearchingProfile(this)

    override fun describe(part: Part) = EngineInfo(part, id, title, runs = Runs.CLOUD, provider = "OpenAI",
        sends = setOf(Sends.TRANSCRIPT, Sends.SCREEN), needsKey = true)

    companion object {
        fun find(id: String?) = entries.singleOrNull { it.id == id }
        fun info(id: String): EngineInfo = entries.single { it.id == id }.describe(Part.BRAIN)
    }
}

/** [own] on the connection that has the web search. */
internal data class SearchingProfile(private val own: LineProfile) : LineProfile by own {
    override val searches get() = true
    override fun searching() = null
}

/** Only this transport needs the Responses wrapper around the shared instructions and schema. One short question of the helper. */
internal fun stepEnvelope(template: String, name: String, helper: Helper, input: String): Map<String, Any?> {
    val spec = checkNotNull(EngineJson.read(template))
    return linkedMapOf("store" to false, "max_output_tokens" to Sol.MAX_OUTPUT, "instructions" to spec["instructions"],
        "text" to mapOf("format" to mapOf("type" to "json_schema", "name" to name, "strict" to true, "schema" to spec["schema"])),
        "model" to Sol.MODEL, "reasoning" to mapOf("effort" to Helper.EFFORT),
        "input" to listOf(mapOf("role" to "user", "content" to listOf(mapOf("type" to "input_text", "text" to input)))))
}
