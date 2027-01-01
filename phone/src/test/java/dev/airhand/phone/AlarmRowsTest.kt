package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class AlarmRowsTest {
    private val clock = "com.sec.android.app.clockpackage"
    private val names = listOf("Clock (Google)", "Clock (Samsung)")
    private val permit = AccessWindow.agent({ 10L }) { true }
    private class Device(var page: ScreenView, val installed: List<String>) : Hands {
        override fun apps() = installed
        override fun observe() = page
        override fun perform(act: Act, view: ScreenView): Done = error("Read only")
    }
    private class Script(val decide: () -> Act) : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String) = Decision(decide(), "Checking")
    }
    private fun alarms(ambiguous: Boolean = false, more: Boolean = false): ScreenView {
        fun label(value: String, y: Int) = RawNode("TextView", text = value, bounds = listOf(10,y,550,y+40))
        fun row(y: Int, time: String, on: Boolean, name: String) = RawNode("LinearLayout", id = "alarm_row",
            bounds = listOf(0,y,1000,y+170), clickable = true, children = listOf(
                label(time,y+5), label(if (ambiguous) "9:40 PM" else "Weekdays",y+65),
                RawNode("Switch", id = "alarm_switch", desc = name, checkable = true, checked = on,
                    clickable = true, bounds = listOf(800,y+5,950,y+95))))
        val list = RawNode("RecyclerView", scrollable = true, bounds = listOf(0,100,1000,950),
            children = listOf(row(160, "6:05 AM", false, "Alarm"), row(480, "7:30 PM", true, "")) +
                // A third alarm runs past the bottom of the list: there is more to scroll to.
                if (more) listOf(row(860, "9:00 PM", false, "")) else emptyList())
        val root = RawNode("View", bounds = listOf(0,0,1000,1000), children = listOf(label("Alarm",20), list))
        val window = RawWindow("app", clock, "Clock", root, true, root.bounds)
        return checkNotNull(ScreenReader.summarize(listOf(window),1000,1000,{ "Clock" }).first).view
    }

    @Test fun eachSwitchCarriesItsOwnTimeInTheSummaryAndCompletionCheck() {
        val view = alarms()
        val switches = view.items.filter { it.role == "switch" }
        assertEquals(2, switches.size)
        assertTrue("6:05 AM" in switches.first { it.checked == false }.text)
        assertTrue("7:30 PM" in switches.first { it.checked == true }.text)
        assertFalse(alarms(true).items.any { it.role == "switch" && ":" in it.text })
    }

    @Test fun sideBySideRowsKeepTheRightPeriodAndNeverBorrowFromAnAdjacentRow() {
        fun node(text: String) = RawNode("TextView", text = text, bounds = listOf(100, 100, 200, 200))
        fun toggle() = RawNode("Switch", id = "onoff", checkable = true, clickable = true, bounds = listOf(200, 100, 300, 200))
        val morning = toggle()
        val evening = toggle()
        val clipped = toggle()
        val list = RawNode("RecyclerView", id = "alarm_list", children = listOf(
            RawNode("LinearLayout", children = listOf(node("6:05"), node("AM"), morning)),
            RawNode("LinearLayout", children = listOf(node("19:30"), evening)),
            RawNode("LinearLayout", children = listOf(node("8:45"))),
            RawNode("LinearLayout", children = listOf(clipped))))
        val window = RawWindow("app", clock, "Clock", list)
        val times = AlarmRows.times(window) { true }
        assertEquals(mapOf(morning to "6:05 AM", evening to "19:30"), times)
        assertNull(AlarmRows.times(window) { it.text != "19:30" }[evening])
        assertTrue(AlarmRows.times(RawWindow("app", "other", "Clock", list)) { true }.isEmpty())
    }

    @Test fun anOrdinaryListReadReturnsThePlannerAnswerWithoutReview() {
        checkVisibleAlarms("What alarms do I have?")
    }

    @Test fun aWakeUpQuestionNeedsNoAlarmKeywordInTheQuestionOrAnswer() {
        checkVisibleAlarms("When do I wake up tomorrow?")
    }

    private fun checkVisibleAlarms(question: String) {
        val phone = Device(alarms(more = true), names)
        val answer = "6:05 AM is off. 7:30 PM is on."
        val result = AgentLoop(Script { Act.Finish(answer, "Alarm") }, phone, permit).start(question, "run")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(answer, result.summary)
    }
}
