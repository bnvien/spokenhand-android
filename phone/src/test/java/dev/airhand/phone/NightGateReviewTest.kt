package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class NightGateReviewTest {
    private val pkg = "com.sec.android.app.clockpackage"
    private val apps = listOf("Clock (Samsung)", "Clock (Google)", "Settings")
    private val label = ScreenItem(1, "field", "Dentist", "Alarm name", editable = true)
    private val clock = ScreenView(pkg, apps.first(), listOf(label))
    private val page = Decision(Act.OpenSettings(SettingsPage.ALARMS), "Show alarms")
    private val request = "Show alarms"

    private fun expectOpen(view: ScreenView, step: Decision = page) {
        assertEquals(AgentGate.Check.Allow, AgentGate.classify(view, apps, step))
        assertTrue(AgentGate.early(view, apps, step))
    }

    @Test fun twoClocksWithRememberedChoiceDuringPreview() {
        val sent = mutableListOf<Act>()
        val home = ScreenView("com.example.home", "Home", emptyList())
        val hands = object : Hands {
            override fun apps() = apps
            override fun observe() = home
            override fun perform(act: Act, view: ScreenView): Done {
                sent += act
                return Done.Changed(clock)
            }
        }
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fixture", "Fixture", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String) = Decision(Act.GiveUp("Stopped test"), "Done")
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String, progress: BrainProgress): Decision {
                if (history.isNotEmpty()) return next(goal, view, history, apps, permit, run)
                progress.first(page)
                return page
            }
        }
        val actions = SessionActions().apply { keepApp("clock", "Clock (Samsung)") }
        AgentLoop(brain, hands, AccessWindow.agent({ 0L }, { true }), actions = actions).start(request, "test")
        assertEquals(listOf(Act.OpenSettings(SettingsPage.ALARMS, "Clock (Samsung)")), sent)
    }

    private val whole = listOf(0, 0, 1000, 1000)
    private val box = listOf(80, 300, 900, 385)

    @Test fun unrelatedPackageWithSimilarName() {
        expectOpen(clock.copy(app = "example.deskclocknotes", appName = "DeskClock Notes"))
    }
}
