package dev.airhand.phone

/**
 * When each part of one model call was finished, in milliseconds from the start of thinking. Names and
 * times only, never request or answer text. A new TLS connection shows as a long wait before CONNECTED.
 */
internal class CallTiming(private val now: () -> Long = android.os.SystemClock::elapsedRealtime) {
    enum class Mark(val key: String) {
        /** The request fits its limit and is ready to send. */
        BUILT("built"),
        /** The provider key was unlocked and attached. */
        KEY("key"),
        CONNECTED("connected"), SENT("sent"),
        /** The provider's status and headers arrived. */
        FIRST_BYTE("first_byte"),
        /** Streaming only. The first words of the answer arrived, after any thinking. */
        TEXT("text"),
        /** Streaming only. The first step could be read in full. */
        STEP("step"),
        /** Streaming only. Provider terminal event received, before HTTP cleanup. */
        TERMINAL("terminal"),
        /** The whole answer was read. */
        COMPLETE("complete"),
        /** The answer was checked. */
        READY("ready")
    }

    private val start = now()
    private val times = LinkedHashMap<Mark, Long>()

    /** Only the first time counts. */
    fun mark(mark: Mark) { times.getOrPut(mark) { now() - start } }

    private val counts = LinkedHashMap<String, Long>()

    /**
     * Token counts the provider reported for this call, such as cached input. Counts only, never text. Counts arrive
     * per response with input first: input starts the next response's set, so a detail a later response leaves out
     * is unknown rather than carried over from an earlier one.
     */
    fun count(name: String, value: Long?) {
        if (name == COUNTS.first()) counts.clear()
        if (value != null && value >= 0 && name in COUNTS) counts[name] = value
    }

    /** One response's usage, replacing all four counts together. A missing detail stays unknown. */
    fun usage(input: Long?, cached: Long?, output: Long?, reasoning: Long?) {
        counts.clear()
        count("input_tokens", input)
        count("cached_tokens", cached)
        count("output_tokens", output)
        count("reasoning_tokens", reasoning)
    }

    /** A new physical attempt, such as a tier fallback or a retry: no count carries over from the one before. */
    fun attempt() { counts.clear() }

    fun fields(): Map<String, Long> = times.entries.associate { it.key.key to it.value } + counts

    override fun toString() = fields().entries.joinToString(" ") { "${it.key}=${it.value}" }

    companion object {
        /** The usage counts a trace may hold. */
        val COUNTS = listOf("input_tokens", "cached_tokens", "output_tokens", "reasoning_tokens",
            // Cache writes from OpenAI or Claude, followed by Claude-only picture and request byte counts.
            "cache_write_tokens", "picture_bytes", "request_bytes")

        /** The scorecard only. Called on the thread that made the call, also when the call failed. */
        @Volatile var observer: ((Map<String, Long>) -> Unit)? = null
            get() = if (BuildConfig.DEBUG) field else null
    }
}
