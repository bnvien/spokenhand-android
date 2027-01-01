package dev.airhand.phone

/** The intelligent parts that can be swapped. Everything else stays the same for every choice. */
internal enum class Part { EARS, VOICE, CONVERSATION, BRAIN }

/** What an engine needs from the phone or sends away. Setup explains it and the gate relies on it. */
internal enum class Sends { AUDIO, TRANSCRIPT, SCREEN }

/** Where an engine runs. A new place, such as the owner's own computer, would be added here. */
internal enum class Runs { PHONE, CLOUD }

internal data class EngineInfo(
    val part: Part, val id: String, val name: String, val runs: Runs,
    /** Who receives the data, such as "OpenAI" or "Anthropic". Empty on the phone. */
    val provider: String = "", val sends: Set<Sends> = emptySet(), val needsKey: Boolean = false,
    /** Works only from a picture of the screen, so it cannot be chosen while pictures are off. */
    val needsPicture: Boolean = false
) {
    val onPhone get() = runs == Runs.PHONE
    init {
        require(id.matches(Regex("[a-z0-9-]{2,40}")))
        require(!onPhone || sends.isEmpty() && !needsKey && provider.isEmpty()) { "An engine on the phone sends nothing" }
        require(onPhone || provider.isNotBlank()) { "Say who receives the data" }
    }
}

/** Implemented by every Ears, Voice, Conversation and Brain. */
internal interface Engine {
    val info: EngineInfo
    /**
     * Prepares the connection this engine's next call will use (DNS and TLS), off the main thread. Sends no
     * key, screen or words. Engines with nothing to prepare keep the default.
     */
    fun warm() {}
}

/**
 * A named choice for every part. With the "combined" conversation our own controller joins separate
 * ears, brain and voice. An all-in-one conversation engine needs neither ears nor voice.
 */
internal data class EngineChoice(
    val id: String, val conversation: String, val ears: String?, val voice: String?,
    val brain: String
) {
    init { require((conversation == COMBINED) == (ears != null && voice != null)) }
    companion object { const val COMBINED = "combined" }
}
