package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A requested purchase is a COMMIT like a send, never a hand-back. */
class PurchasePromptTest {
    @Test fun thePlannerPromptTreatsARequestedPurchaseAsAFinalAction() {
        val prompt = LineWire.instructions
        assertTrue("An owner request to send, post, call, delete, share, buy, pay, order, subscribe, book or donate authorizes it." in prompt)
        assertTrue("the COMMIT note names item, amount and seller as shown on screen, or says which is not shown." in prompt)
        assertFalse("Never tap it." in prompt)
        assertFalse("owner's to confirm" in prompt)
    }
}
