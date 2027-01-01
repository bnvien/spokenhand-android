package dev.airhand.phone

internal object Sol {
    const val MODEL = "gpt-6.2-sol"
    const val MAX_OUTPUT = 768
}

/**
 * How large one request to a model may get, in input tokens, whatever of it the provider has in its cache.
 * Above 272,000 OpenAI charges the whole request at about twice the price.
 */
internal object RequestLimit {
    /** Before a question to the planner would pass this, its line begins anew with what still counts ([PlannerLine]). */
    const val TIDY = 150_000
    /** Nothing larger is ever sent, by anyone. */
    const val NEVER = 250_000
    const val EXPLANATION = "This task has grown larger than I can handle at once, so I stopped. Ask me for a smaller part of it."

    /** For requests made of text: a byte is at most one token. */
    fun check(bytes: Int) { if (bytes > NEVER) throw Blocked(EXPLANATION, FeedbackKind.LIMIT) }
}

/** What a request may carry of pictures and words. One picture that the model can read on every step. */
internal object AgentBudget {
    const val ASTRA = "gpt-6.3-astra"
    /** "low" shrinks the screen to 512 px, too small to read most labels. The evaluator measures low, auto and high. */
    const val IMAGE_DETAIL = "high"
    const val IMAGE_BYTES = 512 * 1024
    const val IMAGE_EDGE = 1024
    const val CAPTURE_EDGE = 1000
    const val IMAGE_FORMAT = "JPEG"
    const val IMAGE_QUALITY = 70

    // Original preserves native pixels. Reject or shrink before exceeding the provider's patch limit.
    const val CLOSER_DETAIL = "original"
    const val CLOSER_EDGE = 65_535
    const val CLOSER_PATCHES = 30_000
    const val CLOSER_FORMAT = "JPEG"
    const val CLOSER_QUALITY = 95
    const val CLOSER_BYTES = 8 * 1024 * 1024
    const val CLOSER_LIMIT = 2
    const val IMAGE_TOKENS = 2_800
    /** Room for a live session's thread on top of the screen's own, so a long conversation never crowds the screen. */
    const val THREAD_BYTES = 24_000
    /** Room for the conversation transcript block: its verbatim ceiling, the summary and JSON escaping. */
    const val CONVERSATION_BYTES = 44_000
}

/** Token counts as the provider reported them, for the size of a conversation and the timing log. [input] includes cached tokens. */
internal data class Tokens(val input: Int, val output: Int, val read: Int = 0)

/** OpenAI's service tiers for Sol, the fastest first. */
internal enum class ServiceTier(val wire: String) {
    ULTRAFAST("ultrafast"), FAST("fast"), DEFAULT("default");

    /** The next slower tier, tried when this one is refused, rate limited or overloaded. */
    val next get() = entries.getOrNull(ordinal + 1)

    companion object {
        fun find(wire: String?) = entries.singleOrNull { it.wire == wire }
    }
}

/** When a tiered call should go on at the next tier instead of ending the decision. */
internal object TierFallback {
    /** An HTTP error status with its error body, if one could be read. */
    fun status(status: Int, error: Map<*, *>?): Boolean {
        val code = error?.get("code") as? String
        if (code == "insufficient_quota") return false
        val aboutTier = listOf(error?.get("param"), code, error?.get("message")).any { (it as? String)?.contains("service_tier") == true }
        return status == 429 || status in 500..599 || status in setOf(400, 403, 404) && aboutTier
    }

    /** A response that ended with status failed. Only overload and server errors, before any words were used. */
    fun failed(error: Map<*, *>?, used: Boolean) = !used &&
        (error?.get("code") as? String)?.let { it == "server_is_overloaded" || it == "server_error" } == true

    const val PAUSE_MS = 300L
}

internal class Blocked(val explanation: String, val kind: FeedbackKind = FeedbackKind.FAILED,
                       val retryable: Boolean = kind == FeedbackKind.NETWORK, val timedOut: Boolean = false,
                       /** The connection broke or never came about. The provider refused nothing. */
                       val lost: Boolean = false,
                       /** The ChatGPT subscription does nothing more before the owner has changed something in Setup. Whatever is going on stops and says so. */
                       val over: Boolean = false) : Exception()
