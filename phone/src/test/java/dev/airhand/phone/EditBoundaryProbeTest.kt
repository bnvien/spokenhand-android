package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class EditBoundaryProbeTest {
    private val pkg = "com.sec.android.app.clockpackage"
    private val whole = listOf(0, 0, 1000, 1000)
    private val box = listOf(80, 310, 910, 404)
    private val fields = FieldContents()
    private val page = Decision(Act.OpenSettings(SettingsPage.ALARMS), "Show alarms")
    private val apps = listOf("Clock (Samsung)", "Clock (Google)")
    private val dialog = RawWindow("dialog", pkg, "Choose sound", RawNode("TextView", text = "Choose sound", bounds = box),
        bounds = listOf(50, 100, 950, 850), id = 2)
    private fun field(text: String) = RawNode("EditText", id = "alarm_name", text = text, hint = "Alarm name",
        bounds = box, editable = true, key = "stable-label")
    private fun window(n: RawNode, app: String = pkg, focused: Boolean = true) = RawWindow("app", app, "Clock",
        RawNode("FrameLayout", bounds = whole, children = listOf(n)), focused, whole, id = 1)
    private fun read(windows: List<RawWindow>) = checkNotNull(
        ScreenReader.summarize(windows, 1000, 1000, { "Clock (Samsung)" }, fields = fields).first).view

    @Test fun editsAreOnlyLocalPackageNames() {
        val second = "example.otherapp"
        val windows = listOf(dialog, window(field("SampleAlarmName")), window(field("OtherAlarmName"), second, false))
        val view = read(windows)
        assertEquals(setOf(pkg, second), view.edits)
        val json = ScreenJson.view(view)
        assertEquals(ScreenJson.view(view.copy(edits = emptySet())), json)
        assertTrue(ScreenJson.readView(json).edits.isEmpty())
        val context = asked("Show alarms", "Monday", view, emptyList(), apps)
        for (sentinel in listOf(second, "SampleAlarmName", "OtherAlarmName"))
            assertTrue(sentinel, sentinel !in json && sentinel !in context)
    }

    @Test fun fullyOwnedAndThenModified() {
        val initial = field("")
        fields.typed(window(initial), initial, "Gym")
        assertEquals(emptySet<String>(), read(listOf(dialog, window(field("Gym")))).edits)
        assertEquals(setOf(pkg), read(listOf(dialog, window(field("Gym class")))).edits)
    }

    private fun preview(complete: Boolean) {
        val home = ScreenView("com.example.home", "Home", emptyList())
        var calls = 0
        val hands = object : Hands {
            override fun apps() = listOf("Clock")
            override fun observe() = home
            override fun perform(act: Act, view: ScreenView): Done =
                Done.Refused(AgentGate.OPEN_OVER_EDIT, untouched = true)
        }
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fixture", "Fixture", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String) = Decision(Act.GiveUp("Unexpected second call"), "Done")
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String, progress: BrainProgress): Decision {
                if (++calls > 1) return next(goal,view,history,apps,permit,run)
                progress.first(page)
                if (!complete) throw java.io.IOException("Response interrupted")
                return page
            }
        }
        val result = AgentLoop(brain, hands, AccessWindow.agent({ 0L }, { true })).start("Show my alarms", "test")
        assertEquals(result.summary, AgentState.COMMIT, result.state)
        assertEquals(1, calls)
        assertEquals(AgentGate.OPEN_OVER_EDIT, result.summary)
    }

    @Test fun normalStreamingHandover() = preview(true)
    @Test fun interruptedStreamingHandover() = preview(false)
}
