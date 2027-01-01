package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** "Save", "Done" and "Apply" on a page the planner planned for without seeing it. */
class SaveInAPlanTest {
    private fun item(ref: Int, text: String, role: String = "button", hint: String = "", editable: Boolean = false) =
        ScreenItem(ref, role, text, hint, tappable = true, editable = editable, area = listOf(0, ref * 80, 1000, ref * 80 + 60))
    private fun page(vararg items: ScreenItem, dialog: Boolean = false) = ScreenView("fixture.notes", "Lab Notes", items.toList(), dialog = dialog, window = "w1")
    private fun final(view: ScreenView, ref: Int = 1) = AgentGate.finalInPlan(view, Act.Tap(ref))

    @Test fun theyAreOrdinaryButtonsInASheetToo() {
        for (name in listOf("Save", "Done", "Apply", "Save changes", "Apply filters", "Save event")) for (dialog in listOf(false, true))
            assertFalse("$name $dialog", final(page(item(1, name), item(2, "Cancel"), item(3, "Colour", "row"), dialog = dialog)))
        assertFalse("By its hint", final(page(item(1, "", hint = "Save"), dialog = true)))
        // A price elsewhere on the page says nothing of them.
        assertFalse(final(page(item(1, "Apply"), item(2, "Red kettle · $41", "row"))))
    }

    @Test fun aDialogAboutBuyingSendingOrDeletingKeepsItsButtons() {
        for (asks in listOf("Delete this note?", "Send it to everyone now?", "Buy the larger plan", "Post it to your page", "Discard the changes?", "Sign out"))
            for (name in listOf("Save", "Done", "Apply")) assertTrue("$asks $name", final(page(item(1, name), item(2, asks, "text"), dialog = true)))
        assertTrue("Part of it was cut off", final(page(item(1, "Done"), item(2, "A long text", "text"), dialog = true).copy(cut = setOf(2))))
    }

    @Test fun aNameThatSaysMoreStaysFinal() {
        for (name in listOf("Save and send", "Apply and pay", "Done, delete", "Save & share", "Save and continue", "Apply $5 now"))
            assertTrue(name, final(page(item(1, name))))
        assertTrue(final(page(item(1, "Done").copy(id = "send_button"))))
    }

    @Test fun theOtherNamesAndEveryButtonOfADialogStay() {
        for (name in listOf("OK", "Yes", "Continue", "Confirm", "Allow", "Share", "Post", "Remove", "Call", "Send", "Delete", "Buy now", "Pay"))
            assertTrue(name, final(page(item(1, name))))
        assertTrue(final(page(item(1, "Blue"), item(2, "Cancel"), dialog = true)))
    }

    @Test fun nothingChangesWithoutAPlannerBehindIt() {
        for (name in listOf("Save", "Done", "Apply")) for (known in listOf(false, true))
            assertFalse(name, AgentGate.sure(page(item(1, name), item(2, "Notes", "tab")), Act.Tap(1), known = known, dialog = true))
        assertTrue(AgentGate.looksFinal(page(item(1, "Save")), Act.Tap(1)))
    }

    /** A new note and its Save in one answer. The sheet with Save opens on the way. */
    @Test fun aPlannedSaveRunsWithoutANewQuestion() {
        for ((sheet, saved) in listOf(emptyList<ScreenItem>() to true, listOf(item(5, "Delete all notes", "text")) to false)) {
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
            assertEquals(if (saved) listOf<Act>(Act.Tap(3), Act.Tap(2)) else listOf<Act>(Act.Tap(3)), acts)
        }
    }
}
