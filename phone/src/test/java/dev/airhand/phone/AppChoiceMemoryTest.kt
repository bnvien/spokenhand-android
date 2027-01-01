package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class AppChoiceMemoryTest {
    private val names = listOf("Clock (Samsung)", "Clock (Google)", "Messages (Samsung)", "Messages (Google)", "Settings")
    private val home = ScreenView("launcher", "Home", emptyList())
    private fun permit() = AccessWindow.agent({ 10L }) { true }
    private class Device(val installed: List<String>) : Hands {
        var page = ScreenView("launcher", "Home", emptyList())
        val operations = mutableListOf<Act>()
        override fun apps() = installed
        override fun observe() = page
        override fun perform(act: Act, view: ScreenView): Done {
            operations += act
            page = ScreenView("app", (act as? Act.OpenApp)?.name ?: (act as? Act.OpenSettings)?.app ?: "Clock", listOf(ScreenItem(1, "tab", "Alarm", selected = true)))
            return Done.Changed(page)
        }
    }
    private class Script(vararg acts: Act) : Brain {
        val queue = ArrayDeque(acts.toList())
        override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) =
            Decision(queue.removeFirstOrNull() ?: Act.GiveUp("Done"), "Checking")
    }

    @Test fun theChoiceEndsWithTheSession() {
        val memory = SessionMemory()
        memory.actions.keepApp("clock", "Clock (Samsung)")
        assertEquals("Clock (Samsung)", AppNames.choice("Clock", names, listOf("Open Clock"), memory.actions)?.selected)
        memory.end()
        assertNull(AppNames.choice("Clock", names, listOf("Open Clock"), memory.actions)?.selected)
    }

    @Test fun aCorrectionNeverFallsBackToTheKeptChoice() {
        val session = SessionActions()
        val loop = AgentLoop(Script(Act.OpenApp("Clock")), Device(names), permit(), actions = session)
        loop.start("Open Clock", "one"); loop.resume("Samsung")
        assertNull(AppNames.choice("Clock", names, listOf("Open Clock", "No, the other one"), session)?.selected)
    }

    // A second probe of the same rule.
    @Test fun explicitAlternative(){
        val session=SessionActions()
        val apps=listOf("Clock (Google)","Clock (Samsung)")
        AppNames.choice("Clock",apps,listOf("Open Clock","Samsung"),session)
        val act=AppNames.chosen(Act.OpenSettings(SettingsPage.ALARMS),apps,listOf("Show me my alarms in Google Clock"),session)
        assertNotEquals(Act.OpenSettings(SettingsPage.ALARMS,"Clock (Samsung)"),act)
    }

    @Test fun thePlannerHandlesAmbiguousClockChoices() {
        val session = SessionActions()
        session.keepApp("clock", "Clock (Samsung)")
        assertNull(AppNames.choice("Clock", names, listOf("Show me my alarms in Google Clock"), session)?.selected)
        assertEquals("Clock (Samsung)", AppNames.choice("Clock", names, listOf("Show me my alarms in Samsung Clock"), session)?.selected)
        assertEquals("Clock (Samsung)", AppNames.choice("Clock", names, listOf("Show me my alarms"), session)?.selected)
    }
}
