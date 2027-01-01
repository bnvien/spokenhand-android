package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class NightFixesTest {
    // A fresh window for each run: a finished run closes its own.
    private val permit get() = AccessWindow.agent({ 10L }) { true }
    private val home = ScreenView("launcher", "Home", emptyList())

    private class Device(var page: ScreenView, val installed: List<String>) : Hands {
        val operations = mutableListOf<Act>()
        override fun apps() = installed
        override fun observe() = page
        override fun perform(act: Act, view: ScreenView): Done {
            operations += act
            if (act is Act.Type) page = view.copy(items = view.items.map { if (it.ref == act.ref) it.copy(text = act.text) else it })
            else page = ScreenView("clock", "Clock", listOf(ScreenItem(1, "tab", "Alarms", selected = true)))
            return Done.Changed(page)
        }
    }

    private class Script(vararg steps: Act) : Brain {
        val queue = ArrayDeque(steps.toList())
        val histories = mutableListOf<List<Turn>>()
        override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String): Decision {
            histories += history.toList()
            return Decision(queue.removeFirstOrNull() ?: Act.GiveUp("Done testing"), "Checking")
        }
    }

    @Test fun aClockPageOpensDirectlyWithOneClockAndSettingsPagesNeverAsk() {
        for ((installed, page) in listOf(listOf("Clock", "Settings") to SettingsPage.TIMERS,
                listOf("Clock (Google)", "Clock (Samsung)", "Settings") to SettingsPage.DISPLAY)) {
            val phone = Device(home, installed)
            val result = AgentLoop(Script(Act.OpenSettings(page)), phone, permit).start("Show me the page", "test")
            assertNotEquals(AgentState.ASK, result.state)
            assertEquals(listOf<Act>(Act.OpenSettings(page)), phone.operations.take(1))
        }
    }

    private val sam = ScreenItem(1, "heading", "Sam", area = listOf(80, 30, 500, 100))
    private val field = ScreenItem(2, "field", "", "Message", editable = true, area = listOf(30, 740, 800, 820))
    private val send = ScreenItem(3, "button", "Send", tappable = true, area = listOf(820, 740, 940, 820))
    private val chat = ScreenView("chat", "Chat", listOf(sam, field, send), window = "chat#9")
}
