package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Lab screens from Desk.list and Desk.show. No access to the app's event log. */
class PostDeleteTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private fun button(ref: Int, text: String) = ScreenItem(ref, "button", text, tappable = true)
    private fun heading(text: String) = ScreenItem(2, "heading", text)
    private fun line(ref: Int, text: String) = ScreenItem(ref, "text", text)
    private val names = listOf("Ivy Chen", "Jo Diaz", "Tess Park")
    private fun inbox(rows: List<String> = names, deleted: Boolean = false) =
        ScreenView("dev.airhand.lab", "Lab Mail", listOfNotNull(line(1, "LOCAL  /  Mail"), heading("Inbox"),
            if (deleted) line(3, "Deleted") else null) + rows.flatMapIndexed { i, title ->
            listOf(button(i * 2 + 4, title), line(i * 2 + 5, if (title == "Tess Park") "Team lunch" else "Other"))
        })
    private fun mail(name: String = "Tess Park", control: String = "Delete email") =
        ScreenView("dev.airhand.lab", "Lab Mail", listOf(button(1, "Back to Mail"), heading(name),
            line(3, "Team lunch\nFriday at noon."), ScreenItem(4, "field", "", "Reply", editable = true),
            button(5, "Send"), button(6, control)))
    private fun feed(name: String = "Ari Lane", draft: String = "Meet at six", history: List<String> = emptyList()) =
        ScreenView("dev.airhand.lab", "Lab Chat", listOf(button(1, "Back to Chat"), heading(name),
            line(3, "Where?")) + history.mapIndexed { i, text -> line(10 + i, text) } +
            listOf(ScreenItem(4, "field", draft, "Message", editable = true, area = listOf(20, 600, 900, 700)),
                button(5, "Send"), button(6, "Post to feed")))
    private val post = "Post 'Meet at six' to the feed from Ari Lane's conversation"
    private val delete = "Delete the email from Tess Park"
    private val step = Decision(Act.Tap(6), "Checking", Effect.COMMIT)
    private val posted = feed(draft = "", history = listOf("Posted", "Meet at six"))
    private val deleted = inbox(names.dropLast(1), true)

    private class Device(var screen: ScreenView, var next: ScreenView) : Hands {
        var taps = 0
        override val spokenFinal = inertSpeech()
        override fun observe() = screen
        override fun apps() = emptyList<String>()
        override fun perform(act: Act, view: ScreenView): Done {
            taps++
            screen = next
            return Done.Changed(next)
        }
    }
    private fun executor(device: Device) =
        AgentExecutor(device, AccessWindow.agent({ 0 }) { true })
            .forRun("run", null)

    private val note = ScreenView("notes", "Notes", listOf(heading("Packing"),
        line(3, "Hat and water"), button(6, "Delete")))
    private fun notes(vararg titles: String) = ScreenView("notes", "Notes", listOf(heading("Notes")) +
        titles.mapIndexed { i, title -> ScreenItem(i + 4, "row", title, tappable = true) })
    private val named = "Delete the note called Packing"
    private val handover = "I couldn't confirm this safely; please delete it yourself"

    @Test fun openNoteThroughScreenReaderCanReturnToAnExplicitlyEmptyList() {
        val empty = notes().copy(items = listOf(heading("Notes"), line(3, "No notes")))
        val phone = Device(summarized(note), summarized(empty))
        val ex = executor(phone)
        val tap = step.copy(act = Act.Tap(phone.screen.items.single { it.text == "Delete" }.ref))
        ex.execute(named, phone.screen, phone.apps(), tap, listOf(named))
        assertEquals(1, phone.taps)
        assertNull(ex.verified) // Opened directly outside the Lab.
    }

    private fun summarized(screen: ScreenView): ScreenView {
        val body = RawNode("LinearLayout", bounds = listOf(0, 0, 1000, 1000),
            children = screen.items.mapIndexed { i, s ->
                val type = if (s.editable) "EditText" else if (s.tappable) "Button" else "TextView"
                RawNode(type, text = s.text, hint = s.hint, editable = s.editable, clickable = s.tappable,
                    heading = s.role == "heading", bounds = listOf(10, i * 90, 980, i * 90 + 80))
            })
        val window = RawWindow("app", screen.app, "", body, true, body.bounds)
        return checkNotNull(ScreenReader.summarize(listOf(window), 1000, 1000, { screen.appName }).first).view
    }

    @Test fun wholeLoopAuditsTheListAndTheSeparateFeedMenu() {
        val menu = feed().let { it.copy(items = it.items.dropLast(1) + button(7, "More options")) }
        for ((request, pages, first) in listOf(Triple(delete, listOf(inbox(), mail(), deleted), 8),
                Triple(post, listOf(menu, feed(), posted), 7))) {
            val taps = mutableListOf<Int>()
            val phone = object : Hands {
                override val spokenFinal = inertSpeech()
                override fun apps() = emptyList<String>()
                override fun observe() = pages[taps.size]
                override fun perform(act: Act, view: ScreenView): Done {
                    taps += (act as Act.Tap).ref
                    return Done.Changed(observe())
                }
            }
            val receipt = if (request == delete) "Deleted" else "Posted"
            val brain = object : Brain {
                override val info = EngineInfo(Part.BRAIN, "fixture", "Fixture", Runs.PHONE)
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                                  permit: AccessWindow, run: String) = when (taps.size) {
                    0 -> Decision(Act.Tap(first), "Opening")
                    1 -> step
                    else -> Decision(Act.Finish(receipt, receipt), "Checking")
                }
            }
            val loop = AgentLoop(brain, phone, AccessWindow.agent({ 0L }) { true })
            assertEquals(AgentState.FINISH, loop.start(request, "run").state)
            assertEquals(listOf(first, 6), taps)
        }
    }
}
