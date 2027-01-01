package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class RecipientTest {
    @Test fun normalizeSingleNumbers() {
        for (raw in listOf("(202) 555-0165", "+1 202 555 0165", "12025550165", "202.555.0165"))
            assertEquals("+12025550165", Recipient.number(raw))
        assertEquals("+442079460003", Recipient.number("+44 20 7946 0003"))
    }

    @Test fun rejectAmbiguousNumbersAndOtherActions() {
        for (raw in listOf("", "911", "555-0100", "2025550165,9", "2025550165;2025550166",
                "2025550165\n2025550166", "*672025550165", "2025550165#","tel:2025550165",
                "2025550165?body=hello", "2025550165 x23", "442079460003", "+02025550165", "2020550165"))
            assertNull(raw, Recipient.number(raw))
    }
}
