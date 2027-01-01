package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The carried-over text: what could make it unsafe. */
class CarrySafeTest {
    private fun node(role: String, text: String = "", desc: String = "", top: Int = 0, children: List<RawNode> = emptyList(),
                     clickable: Boolean = false, enabled: Boolean = true, secret: Boolean = false, hint: String = "", left: Int = 0,
                     right: Int = 1000, height: Int = 40) =
        RawNode(role, text = text, desc = desc, hint = hint, bounds = listOf(left, top, right, top + height), clickable = clickable,
            enabled = enabled, editable = role == "EditText", secret = secret, children = children)
    private fun summary(vararg children: RawNode) = checkNotNull(ScreenReader.summarize(listOf(RawWindow("app", "a", "", RawNode("FrameLayout",
        bounds = listOf(0, 0, 1000, 1000), children = children.toList()), true, listOf(0, 0, 1000, 1000))), 1000, 1000, { "App" }).first)

    // 1. Secret fields

    // 2. Airhand's own drafts

    private fun chat(name: String, draft: String = "", vararg rows: String) = ScreenView("chat", "Chat", listOf(
        ScreenItem(1, "heading", name, area = listOf(60, 30, 500, 80)),
        ScreenItem(2, "field", draft, "Message", editable = true, area = listOf(60, 700, 900, 760)),
        ScreenItem(3, "button", "Send", tappable = true, area = listOf(910, 700, 990, 760))) +
        rows.mapIndexed { i, row -> ScreenItem(4 + i, "text", row, area = listOf(60, 100 + i * 50, 600, 140 + i * 50)) })
    private fun page(app: String, vararg rows: String) = ScreenView(app, app, rows.mapIndexed { i, row ->
        ScreenItem(i + 1, "text", row, area = listOf(60, 200 + i * 50, 600, 240 + i * 50)) })
    private val draft = "4826 and call me"

    // 5. Only settled looks, and no model notes from a replaced request

    /** Replaces or continues the request while the second decision is being made. */
    private fun changed(replace: Boolean): Triple<List<ScreenView>, List<String>, List<Turn>> {
        val given = mutableListOf<ScreenView>()
        val notes = mutableListOf<String>()
        var last = emptyList<Turn>()
        lateinit var loop: AgentLoop
        val hands = object : Hands {
            var now = chat("Robin Cole", "", "The code is 4826")
            override fun apps() = listOf("Mail")
            override fun observe() = now
            override fun perform(act: Act, view: ScreenView): Done {
                now = page("Mail", "Inbox")
                return Done.Changed(now)
            }
        }
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
                given += view
                notes += history.lastOrNull()?.decision?.notes.orEmpty()
                last = history
                if (given.size == 2) assertTrue(loop.update("Show my mail", replace))
                return if (given.size < 3) Decision(Act.OpenApp("Mail"), "Opening", notes = "code 4826") else Decision(Act.GiveUp("Done"), "Done")
            }
        }
        loop = AgentLoop(brain, hands, AccessWindow.agent({ 1L }) { true })
        loop.start("Copy the code from Robin", "run")
        return Triple(given, notes, last)
    }

    @Test fun aReplacedRequestCarriesNoModelNote() {
        val (_, notes, last) = changed(replace = true)
        assertEquals("code 4826" to "", notes[1] to notes[2])
        assertFalse(last.any { it.decision.notes.isNotEmpty() })
        // An addition is a correction too.
        val (_, keptNotes, _) = changed(replace = false)
        assertEquals("", keptNotes[2])
    }

    @Test fun aLabelCutToFitIsNeverACompleteSource() {
        val words = "The parcel with number 7241 waits at the front desk until Friday, "
        val text = words + "and the desk is open all day. ".repeat(11) + "Later it goes back to us at https://shop.example/returns/abcd"
        assertTrue(text.length > 450)
        for (clickable in listOf(true, false)) {
            val page = summary(node(if (clickable) "LinearLayout" else "TextView", text, top = 100, clickable = clickable))
            val shown = page.view.items.single()
            assertEquals(450, shown.text.length)
            assertFalse("Only the copy for evidence changes", shown.truncated)
            assertTrue("The planner is told that it was cut", shown.ref in page.view.cut)
        }
    }

}
