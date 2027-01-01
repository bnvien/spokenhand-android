package dev.airhand.phone

import android.media.AudioAttributes
import android.media.AudioManager

import org.junit.Assert.*
import org.junit.Test

/** Follow-up requests: faults that were found and repaired. */
class FollowReviewTest {
    private fun facts(to: String, body: String) = ActionFacts("Lab Chat", AgentGate.Kind.SEND, "Send", listOf(to), listOf(body), emptyList())
    private fun record(m: SessionMemory, message: ActionFacts, receipt: String?, id: String = "one") {
        val owner = listOf("In Lab Chat text Ari Lane 7241")
        val actions = m.actions
        assertNull(actions.begin(message, id, owner))
        actions.outcome(message, id, owner, receipt)
    }
    private fun lab(): SessionMemory {
        val m=SessionMemory()
        val f=facts("Ari Lane","7241")
        record(m, f, "Sent")
        return m
    }
    @Test fun aFailedSecondDispatchCannotBeRememberedAsConfirmed() {
        val m=lab()
        record(m,facts("Pat","bye"),null)
        assertNull(m.actions.confirmed("one"))
    }
}

