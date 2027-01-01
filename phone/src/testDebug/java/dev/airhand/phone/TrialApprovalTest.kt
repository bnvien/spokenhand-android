package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class TrialApprovalTest {
    @Test fun scriptedTrialsCarryTheSameLiveApprovalAsThePhone() {
        val trial = TrialApproval(TrialRequests.SEND)
        val then = "Send it to Sam Park too."
        assertSame(trial.approval, trial.followUp(then))
    }
}
