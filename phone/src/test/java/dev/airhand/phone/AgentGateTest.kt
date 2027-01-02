package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class AgentGateTest {
    private val tap = Decision(Act.Tap(1), "Next")
    private fun button(label: String, role: String = "button") = ScreenItem(1, role, label, tappable = true)
    private fun screen(vararg items: ScreenItem) = ScreenView("app", "Example", items.toList())
    // Keep testing each detected kind, including the kinds now handed over before review.
    private fun check(view: ScreenView, decision: Decision = tap): AgentGate.Check {
        val apps = listOf("Clock", "Calendar")
        return AgentGate.classify(view, apps, decision)
    }

    @Test fun ordinaryRecordedActionsStayAvailable() {
        val controls = mapOf(
            "app-drawer" to listOf(2, 4, 5, 6, 8, 9, 10, 11, 12, 13, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30),
            "calendar-start" to listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 86),
            "clock-alarms" to listOf(2, 4, 5, 6, 7, 8, 9, 10, 11, 13, 14, 15, 16),
            "clock-new-alarm" to listOf(2, 4, 5, 6, 7, 9, 12, 14, 15, 16, 17, 18, 20),
            "settings-display" to listOf(3, 6, 8, 9, 11, 12, 13, 14),
            "maps-home" to listOf(3, 4, 5, 7, 10, 12, 13, 15, 17, 18, 22),
            "messages-inbox" to listOf(2, 7, 9, 11, 13, 15)
        )
        assertTrue(controls.values.sumOf { it.size } >= 40)
        for ((name, refs) in controls) {
            val view = ScreenJson.readView(checkNotNull(javaClass.getResourceAsStream("/screens/$name.view.json"))
                .bufferedReader().use { it.readText() })
            for (ref in refs) assertEquals("$name $ref", AgentGate.Check.Allow, check(view, tap.copy(act = Act.Tap(ref))))
        }
    }

    @Test fun ordinaryEditsAndIconsDoNotNeedMatchingRequestWords() {
        val field = ScreenItem(1, "field", hint = "Reply", editable = true)
        val examples = listOf(
            screen(field) to Act.Type(1, "Thanks for the update! See you at the gate."),
            screen(field) to Act.Type(1, "Flight AB123\nDeparture 8:30 AM\nSeat 4D"),
            screen(field) to Act.Type(1, "Long note\n".repeat(100)),
            screen(field.copy(hint = "City"), button("Permission and Payment").copy(ref = 2)) to Act.Type(1, "Portland"),
            screen(button("")) to Act.Tap(1),
            screen(button("Calls", "tab")) to Act.Tap(1),
            screen(button("Search")) to Act.Tap(1),
            screen(button("AM", "radio")) to Act.Tap(1),
            screen(button("PM", "radio")) to Act.Tap(1)
        )
        for ((view, act) in examples) assertEquals("$act", AgentGate.Check.Allow, check(view, Decision(act, "Step", Effect.CHANGE)))
    }













    @Test fun onlyARequestWithoutWordsIsRefused() {
        for (words in listOf("", "  ")) assertTrue(AgentGate.check(words) is AgentGate.Check.HandOver)
        assertEquals(AgentGate.Check.Allow, AgentGate.check("Help me"))
    }
}
