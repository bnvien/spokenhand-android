package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class NoticeWordsTest {
    @Test fun aSendButtonNameIsNotQuotedAsADetail() {
        val facts = ActionFacts("Messages", AgentGate.Kind.SEND, "Send SMS", listOf("Sam Carter"), listOf("Test from Airhand"), emptyList())
        assertEquals("About to send in Messages — “Sam Carter” · “Test from Airhand”.", facts.warning())
        // Other named controls still show what will be pressed.
        val buy = ActionFacts("Lab Shop", AgentGate.Kind.BUY, "Place order", listOf("Blue mug"), emptyList(), listOf("$12"))
        assertEquals("About to purchase in Lab Shop — “Place order” · “Blue mug” · “$12”.", buy.warning())
    }
}
