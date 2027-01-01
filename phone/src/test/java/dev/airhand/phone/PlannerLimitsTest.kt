package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** What the planner is told before it plans: notifications off or without access, and direct calls not allowed. */
class PlannerLimitsTest {
    private val home = ScreenView("example.home", "Home", emptyList())
    private val permit = AccessWindow.agent({ 0L }) { true }

    @Test fun nothingIsSaidWhenEverythingIsAvailable() {
        assertEquals("", PlannerLimits.line(Notices.Access.READY, callsAllowed = true))
        // A passing disconnection is waited out by the read itself, so it is not a standing limit.
        assertEquals("", PlannerLimits.line(Notices.Access.DISCONNECTED, callsAllowed = true))
    }

    @Test fun notificationsOffOrWithoutAccessNameTheRefusedOperations() {
        val off = PlannerLimits.line(Notices.Access.OFF, callsAllowed = true)
        assertTrue(off, off.startsWith("Notifications are off in Setup: ReadNotifications, ReplyNotification"))
        assertTrue(off, off.endsWith("use the screen."))
        val none = PlannerLimits.line(Notices.Access.NOT_GRANTED, callsAllowed = true)
        assertTrue(none, none.startsWith("Notifications have no access:"))
    }

    @Test fun callsWithoutTheGrantPointToTheDialPad() {
        val line = PlannerLimits.line(Notices.Access.OFF, callsAllowed = false)
        assertTrue(line, line.contains("Direct calls are not allowed in Setup: a Request with the CALL action is refused; open the dial pad instead."))
        assertEquals(2, line.split(". ").size)
    }

    @Test fun whatWorksNowIsSaidSoAnOldRefusalInTheConversationIsNotTakenForACurrentLimit() {
        // A refusal from an earlier task stays in the conversation. The current call grant still applies.
        val now = PlannerLimits.available(callsAllowed = true)
        assertTrue(now, now.startsWith("Direct calls work now: a Request with the CALL action places the call"))
        assertEquals("", PlannerLimits.available(callsAllowed = false))
        val told = asked("Call Sam", "now", home.copy(available = now), emptyList(), listOf("Phone"))
        assertTrue(told, told.contains("\"available\":\"Direct calls work now"))
        assertFalse(asked("Call Sam", "now", home, emptyList(), listOf("Phone")).contains("available"))
    }

    @Test fun theLineTravelsInTheVaryingContextOnlyWhenThereIsOne() {
        val plain = asked("What did Ari just send?", "now", home, emptyList(), listOf("Lab Chat"))
        assertFalse(plain, plain.contains("unavailable"))
        val told = asked("What did Ari just send?", "now", home.copy(unavailable = "Notifications are off in Setup: x."),
            emptyList(), listOf("Lab Chat"))
        assertTrue(told, told.contains("\"unavailable\":\"Notifications are off in Setup: x.\""))
    }

    @Test fun thePlannerSeesTheLineBeforeItsFirstStep() {
        val hands = object : Hands {
            override val unavailable = PlannerLimits.line(Notices.Access.OFF, callsAllowed = true)
            override fun apps() = listOf("Lab Chat")
            override fun observe() = home
            override fun perform(act: Act, view: ScreenView): Done = Done.Unchanged(view)
        }
        val seen = mutableListOf<String>()
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fixture", "Fixture", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                seen += view.unavailable
                return Decision(Act.Finish("Nothing new.", "Lab Chat"), "Done")
            }
        }
        AgentLoop(brain, hands, permit).start("What did Ari just send?", "test")
        assertTrue(seen.toString(), seen.first().startsWith("Notifications are off in Setup"))
    }

    @Test fun aReadWaitsOutAndroidsRebindAfterARestartButNeverLonger() {
        val window = NoticeReader.REBIND_WINDOW
        // Process started 1 s ago: wait the remaining 10 s of Android's rebind delay.
        assertEquals(100_000L - 1_000 + window, NoticeReader.rebindDeadline(100_000, 99_000, 0))
        // Long-running process, connection lost long ago: a short wait for the rebind request.
        assertEquals(100_000L + 2_000, NoticeReader.rebindDeadline(100_000, 10_000, 20_000))
        // Lost just now: the full window, and never more than the window from now.
        assertEquals(100_000L + window, NoticeReader.rebindDeadline(100_000, 10_000, 100_000))
        assertEquals(100_000L + window, NoticeReader.rebindDeadline(100_000, 200_000, 0))
    }
}
