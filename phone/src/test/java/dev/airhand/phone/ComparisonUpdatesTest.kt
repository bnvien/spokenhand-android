package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ComparisonUpdatesTest {
    @Test fun transmitsOwnerWordsWithoutGuessingScopeOrPreference() {
        val start = ComparisonUpdates()
        val earlier = checkNotNull(start.append("Keep looking, but prioritize better noise cancellation this time."))
        for (words in listOf("Actually, focus on stronger ANC!", "I'd prefer the cheapest option.",
            "My train arrives after reception closes.", "Don't keep looking", "Prioritize ANC and battery",
            "Keep looking, but prioritize price and buy it", "She said keep looking", "步行时间要短一点")) {
            assertEquals(earlier.turns + words, earlier.append(words)?.turns)
        }
        assertSame(earlier, earlier.append("Keep looking, please!"))
        assertSame(start, start.append("Please keep looking."))
        assertNull(start.append("  "))
        assertNull(start.append("Compare\nBuy"))
        assertNull(start.append("x".repeat(401)))
        assertNull(ComparisonUpdates(List(6) { "hello" }).append("another"))
        assertNull(ComparisonUpdates(List(3) { "y".repeat(300) }).append("z"))
    }

    @Test fun optionalStructuredLimitsAreIndependentOfRankingFields() {
        val criteria = ListingCriteria(60..100, listOf("ANC", "IPX4"), "hours")
        val detail = "$95 | ANC | IPX4 | 9 hours | any other detail | Mandatory fee $5"
        assertTrue(criteria.eligible(detail))
        for (invalid in listOf(detail.replace("$95", "$96"), detail.replace("$95", "$53"),
            detail.replace("IPX4", "IPX4 unknown"), detail.replace("ANC |", "No ANC |"),
            detail.replace("$95", "$60 with trade-in"), detail.replace("fee $5", "fee unknown"),
            detail + " | Mandatory fee $0")) {
            assertFalse(invalid, criteria.eligible(invalid))
        }
    }
}
