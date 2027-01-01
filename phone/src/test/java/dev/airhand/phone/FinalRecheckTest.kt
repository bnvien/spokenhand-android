package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class FinalRecheckTest {
    private val sam = ScreenItem(1, "heading", "Sam", area = listOf(80, 30, 500, 100))
    private val field = ScreenItem(2, "field", "Going home", "Message", editable = true, area = listOf(30, 740, 800, 820))
    private val send = ScreenItem(3, "button", "Send", tappable = true, area = listOf(820, 740, 940, 820))
    private val chat = ScreenView("chat", "Chat", listOf(sam, field, send), window = "chat#9")
    private val goal = "Text Sam Going home"
    private val tap = Decision(Act.Tap(3), "Send", Effect.COMMIT)
    private var notices = 0

    @Test fun actualFieldWhitespaceAndLineBreaksArePartOfApproval() {
        fun snapshot(text: String): ScreenView {
            val editor = RawNode("EditText", text = text, hint = "Message", editable = true, bounds = listOf(5,5,900,100))
            val window = RawWindow("app", "chat", "Chat", editor, true, listOf(0,0,1000,1000))
            val fields = FieldContents()
            fields.typed(window, editor, text)
            return checkNotNull(ScreenReader.summarize(listOf(window), 1000, 1000, { "Chat" }, fields = fields).first).view
        }
        val original = snapshot("Going home")
        for (different in listOf(" Going home", "Going  home", "Going\nhome"))
            assertFalse(Hands.sameApproval(original, snapshot(different)))
    }

    @Test fun readDurationAndGapAreSeparateNumericMeasurements() {
        val times = SettleTimes(2)
        times.finalClick(1_000_000, 21_000_000, 21_100_000)
        assertEquals(mapOf("final_read_us" to listOf(20_000L), "final_gap_us" to listOf(100L)), times.snapshot())
    }
}
