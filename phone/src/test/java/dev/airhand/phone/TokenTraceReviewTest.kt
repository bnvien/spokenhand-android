package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class TokenTraceReviewTest {
    // OpenAI.agent passes one CallTiming through the tier loop. post records these four
    // values before settleTier handles a failed response. The two detail objects are optional.
    @Test fun aTierRetryWithoutDetailsShouldNotInheritTheFailedCallsCacheAndReasoning() {
        val timing = CallTiming { 0L }
        fun record(output: Long, cached: Long?, reasoning: Long?) {
            timing.count("input_tokens", 1600)
            timing.count("cached_tokens", cached)
            timing.count("output_tokens", output)
            timing.count("reasoning_tokens", reasoning)
        }
        record(64, 1280, 48)
        val failed = timing.fields()
        assertTrue(TierFallback.failed(mapOf("code" to "server_error"), used = false))
        record(32, null, null)
        assertEquals(48L, failed["reasoning_tokens"])
        assertEquals(mapOf("input_tokens" to 1600L, "output_tokens" to 32L), timing.fields())
    }

    @Test fun missingOrUnrecognisedCountsCannotLeakTextIntoMarks() {
        val timing = CallTiming { 0L }
        timing.count("cached_tokens", null)
        timing.count("input_tokens", -1)
        timing.count("fake_name", 99)
        timing.mark(CallTiming.Mark.READY)
        assertEquals(mapOf("ready" to 0L), timing.fields())
    }
}
