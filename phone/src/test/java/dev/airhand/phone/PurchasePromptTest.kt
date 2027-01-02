package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A requested purchase is a COMMIT like a send, never a hand-back. */
class PurchasePromptTest {
    @Test fun thePlannerPromptTreatsARequestedPurchaseAsAFinalAction() {
        val prompt = LineWire.instructions
        assertTrue("The owner's request authorizes it." in prompt)
        assertTrue("A COMMIT_BUY note names item, amount and seller as shown, or says which is not." in prompt)
        assertFalse("Never tap it." in prompt)
        assertFalse("owner's to confirm" in prompt)
    }
}
