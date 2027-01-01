package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class CallTimingTest {
    @Test fun marksAreOrderedFromTheStartAndOnlyTheFirstCounts() {
        var clock = 1_000L
        val timing = CallTiming { clock }
        clock = 1_040; timing.mark(CallTiming.Mark.BUILT)
        clock = 1_300; timing.mark(CallTiming.Mark.FIRST_BYTE)
        clock = 1_900; timing.mark(CallTiming.Mark.FIRST_BYTE)
        assertEquals(mapOf("built" to 40L, "first_byte" to 300L), timing.fields())
        assertEquals("built=40 first_byte=300", timing.toString())
    }
}
