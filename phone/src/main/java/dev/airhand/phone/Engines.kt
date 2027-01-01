package dev.airhand.phone

/** One fresh instance per session. The controller owns the mic, the turn number and Stop.
 * Samples are mono PCM16. Consume synchronously or copy before returning. */
internal interface Ears : Engine, AutoCloseable {
    fun start(rateHz: Int, emit: (Hearing) -> Unit)
    fun audio(samples: ShortArray)
    fun finishTurn()
}

internal sealed interface Hearing {
    /** Android's recognizer closes between utterances. No callback means no spoken Stop during this gap. */
    data object Restarting : Hearing
    data object Ready : Hearing
    data object SpeechStarted : Hearing
    data object Continuing : Hearing
    /** The recognizer has a finished sentence whose final words are still being checked. No partial may act now. */
    data object Finishing : Hearing
    /** The recognizer lost a sentence and will restart without handing off its partial text. */
    data object Lost : Hearing
    /** The audio could not be decoded. Do not act on any other part of this sentence. */
    data object Rejected : Hearing
    /** More words may come, even if the text has stopped changing. */
    data class Partial(val words: String) : Hearing
    /** [doubt]: a second reading of the sentence disagreed on a name, number or message, or never came.
     * Final actions then wait for a typed yes. No adapter reads twice today; the rule stays for one that does. */
    data class Final(val words: String, val doubt: Boolean = false) : Hearing
    /** Shown on screen. Listening goes on. */
    data class Notice(val text: String) : Hearing
    data class Failed(val explanation: String) : Hearing
}

/** Validate the complete selection before constructing any engine or opening the mic.
 * IDs are scoped by part. A model can fill more than one role. */
internal class EngineCatalog(
    choices: List<EngineChoice>,
    private val describe: (Part, String) -> EngineInfo
) {
    private val byId = choices.associateBy { it.id }.also { require(it.size == choices.size) }

    fun info(part: Part, id: String): EngineInfo = describe(part, id).also { engine ->
        require(engine.part == part && engine.id == id && engine.name.isNotBlank())
    }

    fun choice(id: String): EngineChoice = requireNotNull(byId[id]) { "Unknown configuration" }.also {
        val combined = it.conversation == EngineChoice.COMBINED
        require((it.ears != null) == combined && (it.voice != null) == combined)
        info(Part.CONVERSATION, it.conversation)
        it.ears?.let { name -> info(Part.EARS, name) }
        it.voice?.let { name -> info(Part.VOICE, name) }
        info(Part.BRAIN, it.brain)
    }

    fun choices(): List<EngineChoice> = byId.keys.map(::choice)
}

/** Factories are registered together with their public description. Only complete
 * configurations are offered. No fallback to a network engine on lookup failure. */
internal object Engines {
    private const val SOL = "openai-sol-low"
    private const val SOL_ULTRA = "openai-sol-low-ultrafast"
    private const val SOL_FAST = "openai-sol-low-fast"
    private const val ASTRA = "openai-astra-low"
    private const val ASTRA_FAST = "openai-astra-low-fast"
    private const val OPUS = "claude-opus-low"
    private const val SONNET = "claude-sonnet-low"

    private fun combined(id: String, brain: String) =
        EngineChoice(id, EngineChoice.COMBINED, "android-ears", "android-voice", brain)

    /** What a new installation, or an update without a saved choice, starts with. */
    const val FIRST_TRY = "combined-sol"

    private val candidates = listOf(
        // Ultrafast answered in about 0.5 s against 3 s on the standard tier, on December 16, 2026.
        combined(FIRST_TRY, SOL_ULTRA),
        // Fixed configurations for the scorecard. In Setup the planner is chosen on its own, see [planners].
        combined("combined-sol-default", SOL),
        combined("combined-astra", ASTRA),
        // Stored by older versions of Setup. They named a Claude planner, so they keep today's.
        combined("combined-opus", OPUS),
        combined("combined-sonnet", SONNET)
    )

    /** A choice an older version stored, as one this version has. A name nobody knows any more starts with [FIRST_TRY]. */
    fun stored(id: String): String = when {
        candidates.any { it.id == id } -> id
        id == "live-sonnet" || id == "live-haiku" -> "combined-sonnet"
        // GPT Realtime is gone. Its planner ran at the regular speed, and never becomes dearer by itself.
        id == "live-realtime" -> "combined-sol-default"
        else -> FIRST_TRY
    }

    /** The planner an older version stored, as one Setup offers today. Null when none was picked or its name is unknown. */
    fun storedPlanner(id: String?): String? = when (id) {
        "anthropic-opus-low", "anthropic-opus-medium" -> OPUS
        // Haiku is not offered any more. Sonnet is the nearest Claude planner.
        "anthropic-sonnet-low", "anthropic-haiku", "anthropic-haiku-thinking" -> SONNET
        "openai-sol-medium" -> SOL
        "openai-astra-medium" -> ASTRA
        else -> id?.takeIf { it in suitable }
    }

    // Parts of older ways to listen, so that a saved choice stays readable.
    val PHONE_VOICE = EngineInfo(Part.VOICE, "android-voice", "Android speech", Runs.PHONE)
    val COMBINED = EngineInfo(Part.CONVERSATION, "combined", "Live conversation", Runs.PHONE)

    private data class Entry(val info: EngineInfo, val create: ((PhoneApp) -> Engine)? = null)
    private val entries = listOf(
        Entry(AndroidEars.description) { AndroidEars(it) },
        Entry(PHONE_VOICE),
        Entry(COMBINED),
        Entry(planner(SOL)) { FasterPlanner.brain(it, SOL) },
        Entry(planner(ASTRA)) { FasterPlanner.brain(it, ASTRA) },
        Entry(planner(SOL_ULTRA)) { FasterPlanner.brain(it, SOL_ULTRA) },
        Entry(planner(SOL_FAST)) { FasterPlanner.brain(it, SOL_FAST) },
        Entry(planner(ASTRA_FAST)) { FasterPlanner.brain(it, ASTRA_FAST) },
        Entry(planner(OPUS)) { FasterPlanner.brain(it, OPUS) },
        Entry(planner(SONNET)) { FasterPlanner.brain(it, SONNET) }
    ).associateBy { it.info.part to it.info.id }

    private fun planner(id: String) = checkNotNull(LineProfile.find(id)).describe(Part.BRAIN)
    private fun entry(part: Part, id: String) = requireNotNull(entries[part to id]) { "Missing engine" }
    private val catalog = EngineCatalog(candidates) { part, id -> entry(part, id).info }

    fun choices(): List<EngineChoice> = candidates.filter { c ->
        listOfNotNull(Part.CONVERSATION to c.conversation, c.ears?.let { Part.EARS to it },
            c.voice?.let { Part.VOICE to it }, Part.BRAIN to c.brain)
            .all { it in entries }
    }.map { choice(it.id) }
    fun choice(id: String): EngineChoice = catalog.choice(id)

    /**
     * The planners Setup offers: a model at a speed. To offer another, register its Brain and add its id here.
     */
    // Claude Opus 5.6 and Claude Sonnet 5.6 are offered again, on the one planner.
    private val suitable = listOf(SOL_ULTRA, SOL_FAST, SOL, ASTRA_FAST, ASTRA, OPUS, SONNET)
    fun planners(): List<EngineInfo> = suitable.mapNotNull { entries[Part.BRAIN to it]?.info }

    // Setup has one list for the model and one for its speed.
    private val offered = suitable.mapNotNull { LineProfile.find(it) }
    /** One planner for each model, at its regular speed. */
    fun plannerModels(): List<LineProfile> = offered.filter { it.speed == ServiceTier.DEFAULT }
    /** The speeds a model has, the cheapest first. */
    fun speeds(model: String): List<LineProfile> = offered.filter { it.model == model }.sortedByDescending { it.speed }
    /** Another model at the speed in use, or at its next slower one. Never a dearer speed than the owner chose. */
    fun atSpeed(model: String, speed: ServiceTier): LineProfile = speeds(model).last { it.speed >= speed }
    fun sameModel(one: String, other: String) = LineProfile.find(one)?.let { it.model == LineProfile.find(other)?.model } == true

    /** A saved choice with the planner picked in Setup, or its own planner when none is picked or it is unknown. */
    fun choice(id: String, planner: String?): EngineChoice {
        val base = choice(id)
        if (planner == null || base.brain == planner || planners().none { it.id == planner } ||
            info(Part.BRAIN, base.brain).onPhone) return base
        return base.copy(brain = planner)
    }
    /** A choice with a part that works only from pictures stays listed but cannot be chosen while pictures are off. */
    fun needsPicture(choice: EngineChoice) = listOfNotNull(Part.CONVERSATION to choice.conversation,
        choice.ears?.let { Part.EARS to it }, choice.voice?.let { Part.VOICE to it }, Part.BRAIN to choice.brain)
        .any { (part, id) -> info(part, id).needsPicture }
    fun usable(choice: EngineChoice) = Pictures.allowed || !needsPicture(choice)
    const val NEEDS_PICTURES = "Needs pictures of the screen, which are off in this version."
    fun info(part: Part, id: String): EngineInfo = catalog.info(part, id)

    private fun create(part: Part, id: String, phone: PhoneApp): Engine {
        val expected = info(part, id)
        val make = requireNotNull(entry(part, id).create) { "Missing engine" }
        return make(phone).also { check(it.info == expected) }
    }
    fun brain(id: String, phone: PhoneApp) = create(Part.BRAIN, id, phone) as Brain
    fun ears(id: String, phone: PhoneApp) = create(Part.EARS, id, phone) as Ears
}
