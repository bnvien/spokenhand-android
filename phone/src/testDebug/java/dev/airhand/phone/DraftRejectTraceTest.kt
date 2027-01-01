package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class DraftRejectTraceTest {
    private val text = "Private draft"
    private val field = ScreenItem(2, "field", text, "Message", editable = true, tappable = true,
        id = "message", airhandText = true, area = listOf(0, 500, 950, 600))
    private fun chat(editor: ScreenItem = field) =
        ScreenView("chat", "Chat", listOf(ScreenItem(1, "heading", "Sam"), editor))
    private val type = Decision(Act.Type(2, text), "Draft")
    private val finish = Decision(Act.Finish("Entered draft", text), "Check")

    @Test fun terminalStopAfterTypingDoesNotExposeEvidence() {
        val trace = TrialTrace()
        trace.proposal(chat(), listOf(type, finish), 42)
        trace.performed(type.act, Done.Changed(chat()), 10, 20)
        val tail = trace.finish("Stopped", completed = false).last()
        assertEquals("draft:TERMINAL", tail["result"])
        assertFalse(tail.toString().contains(text))
    }

    @Test fun onlyThePendingDraftTailGetsACode() {
        val trace = TrialTrace()
        trace.proposal(chat(), listOf(type, finish), 42)
        trace.closeBatch(emptyList())
        trace.proposal(chat(), listOf(finish), 35)
        assertEquals(listOf("Not dispatched", "draft:UNKNOWN", "Done"),
            trace.finish("Done").map { it["result"] })
    }
}
