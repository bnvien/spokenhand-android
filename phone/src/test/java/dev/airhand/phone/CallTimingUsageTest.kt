package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class CallTimingUsageTest {
    @Test fun callTimingKeepsUsageCountsBesideItsMarks() {
        val timing = CallTiming { 0L }
        timing.mark(CallTiming.Mark.FIRST_BYTE)
        timing.count("input_tokens", 1600)
        timing.count("cached_tokens", 1280)
        timing.count("prompt_text", 5)
        timing.count("output_tokens", null)
        timing.count("reasoning_tokens", -1)
        assertEquals(mapOf("first_byte" to 0L, "input_tokens" to 1600L, "cached_tokens" to 1280L), timing.fields())
    }

    // Ultrafast fails with usage, fast fails with none, default answers without details: each attempt reports only its own.
    @Test fun eachTierAttemptReportsOnlyItsOwnCounts() {
        val timing = CallTiming { 0L }
        val traced = mutableListOf<Map<String, Long>>()
        timing.attempt()
        timing.usage(1600, 1280, 64, 48)
        traced += timing.fields()
        timing.attempt()
        traced += timing.fields()
        timing.attempt()
        timing.usage(1600, null, 32, null)
        traced += timing.fields()
        assertEquals(listOf(
            mapOf("input_tokens" to 1600L, "cached_tokens" to 1280L, "output_tokens" to 64L, "reasoning_tokens" to 48L),
            emptyMap(),
            mapOf("input_tokens" to 1600L, "output_tokens" to 32L)), traced)
    }

    // The marks stay: a timing is one decision's clock. Only the counts belong to one physical attempt.
    @Test fun anAttemptKeepsTheMarks() {
        val timing = CallTiming { 0L }
        timing.mark(CallTiming.Mark.BUILT)
        timing.usage(10, 5, 2, 1)
        timing.attempt()
        assertEquals(mapOf("built" to 0L), timing.fields())
    }
}
