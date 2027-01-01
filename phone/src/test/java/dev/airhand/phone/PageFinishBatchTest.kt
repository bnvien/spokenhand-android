package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** "Open accessibility settings": OpenSettings and its Finish in one planner call, kept only when a fresh look shows
 * the page's own title. */
class PageFinishBatchTest {
    private class Device(var view: ScreenView, val opened: ScreenView) : Hands {
        override fun apps() = listOf("Settings", "Clock")
        override fun observe() = view
        override fun perform(act: Act, view: ScreenView): Done {
            this.view = opened
            return Done.Changed(opened)
        }
    }

    private class Script(private val decide: (Int, ScreenView) -> Decision) : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
        var calls = 0
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String): Decision = decide(++calls, view)
    }

    private val home = ScreenView("launcher", "Home", listOf(ScreenItem(1, "text", "Home")))
    private fun settings(title: String) = ScreenView("com.android.settings", "Settings",
        listOf(ScreenItem(1, "heading", title), ScreenItem(2, "row", "TalkBack", tappable = true)),
        window = "com.android.settings#31")
    private val open = Decision(Act.OpenSettings(SettingsPage.ACCESSIBILITY), "Open Accessibility")

    private fun run(summary: String, evidence: String, shown: ScreenView): Pair<AgentResult, Int> {
        val brain = Script { call, _ ->
            if (call == 1) open.copy(following = listOf(Decision(Act.Finish(summary, evidence), "Page open")))
            else Decision(Act.Finish("Accessibility settings are open.", "Accessibility"), "Checking")
        }
        val result = AgentLoop(brain, Device(home, shown), AccessWindow.agent({ 1L }) { true })
            .start("Open accessibility settings", "page")
        return result to brain.calls
    }

    @Test fun aPageOpenAnswerTakesOneCall() {
        val (result, counts) = run("Accessibility settings are open.", "Accessibility", settings("Accessibility"))
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(1, counts)
    }

    private fun checkRequest(goal: String, page: SettingsPage, title: String) {
        val arrival = "$title settings are open."
        val shown = settings(title).copy(items = listOf(ScreenItem(1, "heading", title), ScreenItem(2, "text", "Options")))
        val brain = Script { call, _ ->
            check(call == 1) { "$goal asked again" }
            Decision(Act.OpenSettings(page), "Open", following = listOf(Decision(Act.Finish(arrival, title), "Page open")))
        }
        val result = AgentLoop(brain, Device(home, shown), AccessWindow.agent({ 1L }) { true }).start(goal, "page")
        assertEquals(goal, AgentState.FINISH, result.state)
        assertEquals(goal, arrival, result.summary)
        assertEquals(goal, 1, brain.calls)
    }

    @Test fun explicitNavigationStillTakesOneCallIncludingSharedTitles() {
        for (goal in listOf("Open battery", "Go to the battery", "Take me to battery settings",
                "Show the battery settings", "Show the battery page", "Show me the battery settings page please"))
            checkRequest(goal, SettingsPage.BATTERY, "Battery")
        checkRequest("Open airplane mode", SettingsPage.AIRPLANE, "Network & internet")
        checkRequest("Open Wi-Fi", SettingsPage.WIFI, "Internet")
        checkRequest("Open NFC", SettingsPage.NFC, "Connection preferences")
    }

    @Test fun navigationMayFinishAcrossScreens() {
        fun step(op: String, extra: Map<String, Any?> = emptyMap()) =
            mapOf("note" to "Step", "effect" to "NONE", "act" to mapOf("op" to op) + extra)
        val finish = step("Finish", mapOf("text" to "Accessibility settings are open.", "evidence" to "Accessibility"))
        assertEquals(1, AgentWire.batch(listOf(step("OpenSettings", mapOf("page" to "accessibility")), finish)).following.size)
        for (first in listOf(step("OpenApp", mapOf("text" to "Clock")), step("Back")))
            assertEquals(1, AgentWire.batch(listOf(first, finish)).following.size)
        assertThrows(IllegalArgumentException::class.java) {
            AgentWire.batch(listOf(step("OpenSettings", mapOf("page" to "accessibility")).plus("effect" to "CHANGE"), finish))
        }
    }
}
