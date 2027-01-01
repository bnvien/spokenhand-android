package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class DisplayTextTest {
    private fun fields(op: String, vararg args: Pair<String, Any>, note: String = "Looking") = mapOf(
        "act" to (mapOf<String, Any>("op" to op) + args), "note" to note, "effect" to "NONE")
    private val alarms = "Your alarms:\n• 7:00\u202fAM, Weekdays\r\n• 9:30\u00a0AM\u2028• 11:00 AM"

    @Test fun aListOfAlarmsIsOneAnswerInsteadOfThreeFailedDecisions() {
        val screen = ScreenView("clock", "Clock", listOf(ScreenItem(1, "tab", "Alarms", selected = true),
            ScreenItem(2, "text", "7:00 AM"), ScreenItem(3, "text", "9:30 AM")))
        val hands = object : Hands {
            override fun apps() = listOf("Clock")
            override fun observe() = screen
            override fun perform(act: Act, view: ScreenView) = error("No action needed")
        }
        var calls = 0
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                calls++
                return AgentWire.batch(listOf(fields("Finish", "text" to alarms, "evidence" to "7:00\u202fAM\n9:30\u202fAM",
                    note = "Reading\nalarms")))
            }
        }
        val result = AgentLoop(brain, hands, AccessWindow.agent({ 1L }) { true })
            .start("Show me the alarms I've got.", "run")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals("Your alarms: • 7:00 AM, Weekdays • 9:30 AM • 11:00 AM", result.summary)
        assertEquals(1, calls)
    }

    @Test fun everyDisplayFieldIsOneLineButTypedTextIsExact() {
        assertEquals(Act.Ask("Which one? Work or home"), AgentWire.parse(fields("Ask", "text" to " Which one?\n\nWork\u3000or\thome ")).act)
        assertEquals(Act.GiveUp("No signal here"), AgentWire.parse(fields("GiveUp", "text" to "No signal\u0085here\ufeff")).act)
        assertEquals("Opening Clock", AgentWire.parse(fields("Wait", note = "Opening\nClock\u200b")).note)
        val typed = " 7:00\u202fAM\n\tTwo  spaces\u00a0"
        assertEquals(Act.Type(1, typed, false), AgentWire.parse(fields("Type", "ref" to 1, "text" to typed, "submit" to false)).act)
        // An app name is matched, not displayed, so it is not repaired.
        assertThrows(IllegalArgumentException::class.java) { AgentWire.parse(fields("OpenApp", "text" to "Cl\nock")) }
    }

    @Test fun directionControlsAndEmptyOrLongTextAreStillRefused() {
        for (bad in listOf("a\u202eb", "a\u2066b", "a\u200fb", "a\u0007b", "\n \u200b", "x".repeat(401)))
            for (step in listOf(fields("Ask", "text" to bad), fields("GiveUp", "text" to bad),
                fields("Finish", "text" to bad, "evidence" to "ok"), fields("Finish", "text" to "ok", "evidence" to bad)))
                assertThrows(IllegalArgumentException::class.java) { AgentWire.parse(step) }
        for (bad in listOf("a\u202eb", "\n", "x".repeat(121)))
            assertThrows(IllegalArgumentException::class.java) { AgentWire.parse(fields("Wait", note = bad)) }
    }
}
