package dev.airhand.phone

import dev.airhand.phone.ListingCriteria.Action.*
import org.junit.Assert.assertEquals
import org.junit.Test

class ListingCriteriaTest {
    private val criteria = ListingCriteria(60..100, listOf("ANC", "IPX4"), "hours")

    @Test fun inclusiveRangeUsesTheWholeMandatoryTotal() {
        assertEquals(KEEP_FOR_RANKING, criteria.assess("$49 | ANC | IPX4 | 8 hours | Mandatory fee $11"))
        assertEquals(KEEP_FOR_RANKING, criteria.assess("$95 | ANC | IPX4 | 8 hours | Mandatory fee $5"))
        assertEquals(EXCLUDE, criteria.assess("$95 | ANC | IPX4 | 8 hours | Mandatory fee $6"))
        assertEquals(EXCLUDE, criteria.assess("$59 | Mandatory fee $0"))
        assertEquals(EXCLUDE, criteria.assess("$96 | Mandatory fee $10"))
        assertEquals(INSPECT, criteria.assess("$96 | Mandatory fee $4"))
    }

    @Test fun uncertainOrUnrecognizedCardsNeedInspection() {
        listOf("", "$110", "$49 | ANC | IPX4 | 8 hours", "$79 with trade-in | Mandatory fee $5",
            "$90 | ANC unknown | IPX4 | 9 hours | Mandatory fee $0", "$80 | ANC | IPX4 | 8 | Mandatory fee $0",
            "$49 | Mandatory fee $5 | Mandatory fee $11", "$80 | Mandatory fee $0 | buy now",
            "$79 | Mandatory fee -$1", "$79 | Mandatory fee $1.99", "€110 | Mandatory fee $0",
            "$00049 | Mandatory fee $1", "$9999999999 | Mandatory fee $1",
            "$101 | Mandatory fee $5 after discount", "$75 | ANC | IPX4 | 4-9 hours | Mandatory fee $0"
        ).forEach { assertEquals(it, INSPECT, criteria.assess(it)) }
    }

    @Test fun featuresAndMetricComeFromTheTask() {
        val rooms = ListingCriteria(80..130, listOf("Breakfast"), "beds")
        assertEquals(KEEP_FOR_RANKING, rooms.assess("$85 | Breakfast | 2 beds | Mandatory fee $25"))
        assertEquals(INSPECT, rooms.assess("$85 | ANC | IPX4 | 2 hours | Mandatory fee $25"))
    }
}
