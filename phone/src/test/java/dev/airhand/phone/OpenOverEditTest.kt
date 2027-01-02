package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The check just before Android starts a cleared task for a Settings or Clock page: every window of the resolved
 * package, read locally, dialogs included. Only package names come out of it; no field text goes anywhere. */
class OpenOverEditTest {
    private val pkg = "com.sec.android.app.clockpackage"
    private val whole = listOf(0, 0, 1000, 1000)
    private val box = listOf(80, 300, 900, 385)
    private fun window(field: RawNode, id: Int = 1, kind: String = "app") = RawWindow(kind, pkg, "Clock",
        RawNode("FrameLayout", bounds = whole, children = listOf(field)), focused = kind == "app", bounds = whole, id = id)
    private fun edit(text: String, hint: String = "Alarm name", desc: String = "", id: String = "alarm_name") =
        RawNode("EditText", id = id, text = text, hint = hint, desc = desc, bounds = box, editable = true)

    @Test fun anEditInAnyWindowOfThePackageCounts() {
        val fields = FieldContents()
        val dialog = RawWindow("dialog", pkg, "Choose sound", RawNode("TextView", text = "Choose sound", bounds = box),
            bounds = listOf(50, 100, 950, 850), id = 2)
        assertEquals(setOf(pkg), ScreenReader.pendingEdits(listOf(dialog, window(edit("Dentist"))), fields))
        // A value its description repeats is still a value, not a hint.
        assertEquals(setOf(pkg), ScreenReader.pendingEdits(listOf(window(edit("Dentist", hint = "", desc = "Dentist"))), fields))
        // A secret field counts whatever it holds, since its value is never read.
        val secret = RawNode("EditText", id = "pin", bounds = box, editable = true, password = true)
        assertEquals(setOf(pkg), ScreenReader.pendingEdits(listOf(window(secret)), fields))
    }

    @Test fun onlyAnIdentifiedSearchCanBeLeftBehind() {
        val fields = FieldContents()
        fun pending(n: RawNode) = ScreenReader.pendingEdits(listOf(window(n)), fields)
        assertEquals(setOf(pkg), pending(edit("draft", hint = "Search notes", id = "")))
        assertTrue(pending(edit("mưa", hint = "Delete", id = "search_input")).isEmpty())
        for (web in listOf("", "searchBox")) {
            val type = if (web.isEmpty()) "SearchAutoComplete" else "EditText"
            val node = RawNode(type, web = web, text = "mưa", hint = "Tìm", editable = true, bounds = box)
            assertTrue(pending(node).isEmpty())
            assertEquals("search", ScreenReader.summarize(listOf(window(node)), 1000, 1000, { it }).first!!.view.items.single().role)
        }
    }

    @Test fun emptyFieldsSearchesAndAirhandsOwnTextDoNotCount() {
        val fields = FieldContents()
        assertEquals(emptySet<String>(), ScreenReader.pendingEdits(listOf(window(edit(""))), fields))
        assertEquals(emptySet<String>(), ScreenReader.pendingEdits(listOf(window(
            RawNode("EditText", text = "Alarm name", hint = "Alarm name", bounds = box, editable = true, showingHint = true))), fields))
        assertEquals(emptySet<String>(), ScreenReader.pendingEdits(listOf(window(edit("wifi", hint = "Search settings", id = "search_src_text"))), fields))
        val mine = edit("Gym")
        val shown = window(mine)
        fields.typed(shown, RawNode("EditText", id = "alarm_name", hint = "Alarm name", bounds = box, editable = true), "Gym")
        assertEquals(emptySet<String>(), ScreenReader.pendingEdits(listOf(shown), fields))
    }


    @Test fun aRefusalOverAnEditHandsOverToTheOwner() {
        val home = ScreenView("com.example.home", "Home", emptyList())
        val page = Decision(Act.OpenSettings(SettingsPage.ALARMS), "Show alarms")
        val hands = object : Hands {
            override fun apps() = listOf("Clock")
            override fun observe() = home
            override fun perform(act: Act, view: ScreenView): Done = Done.Refused(AgentGate.OPEN_OVER_EDIT, untouched = true)
        }
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fixture", "Fixture", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String) = if (history.isEmpty()) page else Decision(Act.GiveUp("No"), "Done")
        }
        val result = AgentLoop(brain, hands, AccessWindow.agent({ 0L }, { true })).start("Show alarms", "test")
        assertEquals(AgentState.COMMIT, result.state)
        assertEquals(AgentGate.OPEN_OVER_EDIT, result.summary)
    }
}
