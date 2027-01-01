package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Which words ask for a draft only, for the note the model reads after a draft. */
class DraftWordsTest {
    @Test fun aDraftTheOwnerSaysNoToIsNotDraftOnly() {
        for (words in listOf(
            "Send Robin 'Running late' in Lab Chat, don't save it as a draft.",
            "Send Robin 'Running late' in Lab Chat, I don't want a draft.",
            "Don't leave it as a draft, send Robin 'Running late' in Lab Chat.",
            "Send Robin 'Running late' in Lab Chat and do not keep it as a draft.",
            "Send it to Robin, never as a draft.",
            "Send Robin 'Running late' in Lab Chat, not as a draft.",
            "Send Robin 'Running late' in Lab Chat without a draft.",
            "Send Robin 'Running late' in Lab Chat, no draft."))
            assertFalse(words, AgentGate.draftOnly(listOf(words)))
    }

    @Test fun plainDraftRequestsStayDraftOnly() {
        for (words in listOf(
            "In Lab Chat, write 'Running late' to Robin, but don't send it.",
            "Save it as a draft.",
            "Write 'Running late' to Robin in Lab Chat as a draft.",
            "No, just save it as a draft.",
            "Never mind, save it as a draft.",
            "Don't send it, save it as a draft.",
            "Do not send it yet."))
            assertTrue(words, AgentGate.draftOnly(listOf(words)))
    }
}
