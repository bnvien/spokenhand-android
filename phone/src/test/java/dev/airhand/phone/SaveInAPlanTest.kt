package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** "Save", "Done" and "Apply" on a page the planner planned for without seeing it. */
class SaveInAPlanTest {
    private fun item(ref: Int, text: String, role: String = "button", hint: String = "", editable: Boolean = false) =
        ScreenItem(ref, role, text, hint, tappable = true, editable = editable, area = listOf(0, ref * 80, 1000, ref * 80 + 60))
    private fun page(vararg items: ScreenItem, dialog: Boolean = false) = ScreenView("fixture.notes", "Lab Notes", items.toList(), dialog = dialog, window = "w1")
    @Test fun nothingChangesWithoutAPlannerBehindIt() {
        for (name in listOf("Save", "Done", "Apply")) for (known in listOf(false, true))
            assertFalse(name, AgentGate.sure(page(item(1, name), item(2, "Notes", "tab")), Act.Tap(1), known = known, dialog = true))
        assertTrue(AgentGate.looksFinal(page(item(1, "Save")), Act.Tap(1)))
    }

    /** A new note and its Save in one answer. The sheet with Save opens on the way. */
    @Test fun aPlannedSaveRunsWithoutANewQuestion() {
        for (sheet in listOf(emptyList(), listOf(item(5, "Delete all notes", "text")))) {
            var open = false
            val acts = mutableListOf<Act>()
            val hands = object : Hands {
                override fun apps() = listOf("Lab Notes")
                override fun observe() = if (open) page(*(listOf(item(1, "Name", "field", "Name", editable = true), item(2, "Save")) + sheet).toTypedArray(), dialog = true)
                    else page(item(3, "Filter"))
                override fun perform(act: Act, view: ScreenView): Done { acts += act; open = act == Act.Tap(3); return Done.Changed(if (open) observe() else page(item(4, "Kept", "row"))) }
            }
            var asked = 0
            val brain = object : Brain {
                override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision =
                    if (asked++ == 0) checkNotNull(LineWire.decode("""{"steps":[{"note":"Opening","effect":"NONE","act":{"op":"Tap","target":{"ref":3}}},{"note":"Saving","effect":"CHANGE","act":{"op":"Tap","target":{"label":"Save","role":"button","x":-1,"y":-1}}}],"notes":""}""", view))
                    else Decision(Act.GiveUp("Enough"), "Done")
            }
            AgentLoop(brain, hands, AccessWindow.agent({ 0L }) { true }).start("Keep this filter", "one")
            assertEquals(listOf<Act>(Act.Tap(3), Act.Tap(2)), acts)
        }
    }
}
