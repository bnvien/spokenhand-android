package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/**
 * 0.7.0 regression, "find <place> in Maps", recorded on Airhand_Lab (emulator-5582), December 17, 2026:
 * Type into the closed "Search here" bar got Retry (it is not a field until tapped); after the tap, Type with submit
 * into the open field ended in the generic "What exactly should I do with this item?" with no further step. The open
 * page has a "Delete from history" button on each recent search, so the Enter needed a review, and a cut info
 * button whose label starts with a zero-width space, which stopped that search.
 */
class MapsSearchTest {
    private fun recorded(name: String): ScreenView {
        val (windows, width, height) = ScreenJson.readWindows(File("src/test/resources/screens/$name.windows.json").readText())
        return checkNotNull(ScreenReader.summarize(windows, width, height, { "Maps" }).first).view
    }
    private val closed = recorded("maps-search-closed")
    private val open = recorded("maps-search-open")
    private val typed = recorded("maps-search-typed")
    private val goal = "Find Pike Place Market in Maps"
    private val permit = AccessWindow.agent({ System.nanoTime() / 1_000_000 }) { true }
    private fun type(ref: Int, submit: Boolean = true) = Decision(Act.Type(ref, "Pike Place Market", submit = submit), "Searching")
    private fun field(view: ScreenView) = view.items.single { it.editable }

    private class Phone(var screen: ScreenView, val next: (Act, ScreenView) -> ScreenView) : Hands {
        val acts = mutableListOf<Act>()
        override fun apps() = listOf("Maps")
        override fun observe() = screen
        override fun perform(act: Act, view: ScreenView): Done {
            acts += act
            screen = next(act, view)
            return Done.Changed(screen)
        }
    }
    private fun executor(hands: Hands) =
        AgentExecutor(hands, permit).forRun("maps", null)

    @Test fun recordedScreensAreTheOnesThatFailed() {
        assertTrue(closed.items.none { it.editable })
        assertEquals("Search here", field(open).hint)
        assertTrue(open.items.count { it.text == "Delete from history" } >= 1)
        assertTrue(open.items.any { it.ref in open.cut && it.text.startsWith("\u200b") })
        assertEquals("Pike Place Market", field(typed).text)
    }

    @Test fun phoneTapsTheClosedBarThenTypesIntoTheFieldItOpened() {
        val bar = closed.items.single { it.text == "Search here" }
        assertEquals(Act.Tap(bar.ref), SearchBox.bar(closed, type(bar.ref).act))
        val words = type(bar.ref).act as Act.Type
        assertEquals("Enter is a search", Act.Type(field(open).ref, words.text, submit = true), SearchBox.typing(closed, open, words.copy(submit = true)))
        val phone = Phone(closed) { act, _ -> if (act is Act.Tap) open else typed }
        val result = executor(phone)
        val done = result.execute(goal, closed, phone.apps(), type(bar.ref), listOf(goal))
        assertTrue(done.toString(), done is Done.Changed)
        assertEquals(listOf(Act.Tap(bar.ref), Act.Type(field(open).ref, "Pike Place Market", submit = true)), phone.acts)
    }

    @Test fun onlyOneEditorOrOneWithInputFocusInTheSameApp() {
        val input = Act.Type(1, "mực", submit = true)
        val one = ScreenItem(2, "field", hint = "Tìm ở đây", editable = true)
        val two = one.copy(ref = 3, focused = true)
        fun into(vararg fields: ScreenItem) = SearchBox.typing(closed, open.copy(items = fields.toList()), input)
        assertEquals(input.copy(ref = 2), into(one))
        assertEquals(input.copy(ref = 3), into(one, two))
        assertNull(into(one, two.copy(focused = false)))
        assertNull(into(one.copy(focused = true), two))
        assertNull(into(one, two.copy(secret = true)))
        assertNull(into(two.copy(enabled = false)))
        assertNull(into(two.copy(overlay = true)))
        assertNull(into(two.copy(id = "composeMessage")))
        assertNull(into(two.copy(editorClass = "ReplyEditText")))
        assertNull(SearchBox.typing(closed, open.copy(app = "another"), input))
        assertNull(SearchBox.typing(closed, open.copy(secret = true), input))
        val composer = open.copy(items = listOf(two.copy(id = "message_input")))
        assertEquals(input.copy(ref = 3, submit = false), SearchBox.typing(closed, composer, input.copy(submit = false)))
        val button = ScreenItem(4, "button", "Send", tappable = true)
        assertEquals(input.copy(ref = 2), into(one.copy(hint = "Message"), button))
    }

    @Test fun onlyFocusChangesWhenTheEditorIsAlreadyOnScreen() {
        val bar = ScreenItem(1, "button", "Tìm trà", tappable = true)
        val first = ScreenItem(2, "field", editable = true)
        val other = first.copy(ref = 3)
        val page = open.copy(items = listOf(bar, first, other))
        val acts = mutableListOf<Act>()
        val hands = object : Hands {
            override fun apps() = listOf("Maps")
            override fun observe() = page
            override fun perform(act: Act, view: ScreenView): Done {
                acts += act
                return if (act is Act.Tap) Done.Unchanged(page.copy(items = listOf(bar, first, other.copy(focused = true))))
                    else Done.Changed(typed)
            }
        }
        executor(hands).execute(goal, page, hands.apps(), type(1), listOf(goal))
        assertEquals(listOf(Act.Tap(1), type(3).act), acts)
    }

    @Test fun aFinalStepCannotOpenABar() {
        val phone = Phone(closed) { _, _ -> open }
        val step = type(closed.items.single { it.text == "Search here" }.ref).copy(effect = Effect.COMMIT)
        executor(phone).execute(goal, closed, phone.apps(), step, listOf(goal))
        assertTrue(phone.acts.none { it is Act.Tap })
    }

    @Test fun thePlannerCanOpenTheBarAndTypeIntoItsField() {
        val phone = Phone(closed) { act, _ -> if (act is Act.Tap) open else typed }
        val bar = closed.items.single { it.text == "Search here" }
        val tap = Decision(Act.Tap(bar.ref), "Open the box")
        val run = executor(phone)
        assertTrue(run.execute(goal, closed, phone.apps(), tap, listOf(goal)) is Done.Changed)
        val edit = type(field(open).ref)
        assertTrue(run.execute(goal, open, phone.apps(), edit, listOf(goal)) is Done.Changed)
        assertEquals(listOf(tap.act, edit.act), phone.acts)
    }
}
