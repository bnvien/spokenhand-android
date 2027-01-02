package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Offline review. Synthetic contacts and a reversible test sealer only.
 * A tap means a simulated dispatch after the real gate, executor, live guard and notice. */
class PersonalMemoryReviewTest {
    @get:Rule val folder = TemporaryFolder()
    private val lan = SavedContact("lookup-lan", "Lan Nguyen", "+12025550132")
    private val mai = SavedContact("lookup-mai", "Mai Tran", "+12025550133")
    private var contacts = listOf(lan, mai)
    private var permitted = true
    private var enabled = true
    private val file get() = File(folder.root, "facts")
    private val sealer = object : Sealer {
        override fun seal(plain: ByteArray) = plain.reversedArray()
        override fun open(sealed: ByteArray) = sealed.reversedArray()
    }

    private fun open() = PersonalMemory(file, sealer, { enabled }) { name ->
        if (!permitted) null else contacts.filter {
            it.name.equals(name, true) || ' ' !in name && it.name.startsWith("$name ", true)
        }
    }
    private val book by lazy { open() }
    private val memory by lazy { MemoryConversation(book) }
    private fun remember() {
        val reply = memory.turn("Remember that my wife is Lan Nguyen") as MemoryTurn.Reply
        assertTrue(reply.text, lan.name in reply.text)
    }
    private fun use() = memory.turn("Text my wife that hello") as MemoryTurn.Use

    private fun chat(vararg extra: RawNode, title: String = lan.name, draft: String = "hello"): ScreenView {
        val box = listOf(0, 0, 1000, 1000)
        val root = RawNode("FrameLayout", bounds = box, children = listOf(
            RawNode("TextView", text = title, heading = true, bounds = listOf(70, 45, 800, 90)),
            *extra,
            RawNode("EditText", text = draft, hint = "Message", editable = true, bounds = listOf(70, 900, 800, 950)),
            RawNode("Button", text = "Send", clickable = true, bounds = listOf(820, 910, 980, 955))))
        val window = RawWindow("app", "com.google.android.apps.messaging", "Messages", root,
            focused = true, bounds = box, id = 21)
        return checkNotNull(ScreenReader.summarize(listOf(window), 1000, 1000, { "Messages" }).first).view
    }

    private inner class Trial(var view: ScreenView, val use: MemoryTurn.Use = use()) : Hands {
        override val spokenFinal = inertSpeech()
        val log = mutableListOf<String>()
        val approval = LiveApproval().apply { input(use.words, false, false); personal = use; voiceExchange = ReviewExchange() }
        var atNotice: () -> Unit = {}
        var atPointer: () -> Unit = {}
        var pointerReached = false
        var atField: () -> Unit = {}
        var question = ""
        val executor = AgentExecutor(this, AccessWindow.agent({ 0L }) { true }).forRun("private", approval)

        var launch: PersonalChat? = null
        /** The chat the phone's own launch shows, when the run starts elsewhere. */
        var opensTo: ScreenView? = null
        override fun openPersonalChat(contact: SavedContact, current: () -> Boolean): PersonalChat? {
            assertEquals(lan, contact)
            assertTrue(current())
            log += "intent"
            opensTo?.let { view = it }
            return PersonalChat.opened(contact, view.app, setOf("launcher#1"), view, view).also { launch = it }
        }
        // The planner cites the saved person; the phone opens that chat by number.
        fun open() = executor.openSavedChat(lan) { true }

        override fun observe() = view
        override fun apps() = listOf("Messages")
        override fun performPersonalType(act: Act.Type, view: ScreenView, current: (ScreenView) -> Boolean): Done {
            atField()
            return super<Hands>.performPersonalType(act, view, current)
        }
        override fun performFinal(act: Act, view: ScreenView, announcement: AnnouncedAction?, current: () -> Boolean): Done {
            pointerReached = true
            atPointer()
            return super<Hands>.performFinal(act, view, announcement, current)
        }
        override fun perform(act: Act, view: ScreenView): Done {
            log += if (act is Act.Type) "type" else "tap"
            if (act is Act.Type && launch != null)
                this.view = view.copy(items = view.items.map { if (it.editable) it.copy(text = act.text) else it })
            return Done.Changed(this.view)
        }

        fun asked(words: String) { question = words; log += "question" }
        fun send() = executor.withAYes(view,
            Decision(Act.Tap(view.items.single { it.text == "Send" }.ref), "Send", Effect.COMMIT, kind = AgentGate.Kind.SEND, cite = Cite("f1", true)), listOf(use.words), apps(), between = { asked(it.question) })
        fun type() = executor.execute(use.words, view, apps(),
            Decision(Act.Type(view.items.single { it.editable }.ref, "hello"), "Write", cite = Cite("f1", true)), listOf(use.words))
        fun blocked() {
            send()
            assertFalse("Unexpected dispatch: $log", "tap" in log)
        }
    }

    private fun inbox(row: String = lan.name + " · Lunch?") = chat().copy(items = listOf(
        ScreenItem(1, "heading", "Messages", area = listOf(30, 40, 400, 88)),
        ScreenItem(2, "row", row, id = "swipeableContainer", tappable = true, area = listOf(10, 200, 850, 280))))

    @Test fun loopOpensRememberedNumberWhenThePlannerCitesTheSavedPersonAndPausesBeforeTapping() {
        remember()
        val t = Trial(inbox())
        t.opensTo = chat(draft = "")
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "script", "Fake", runs = Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                assertFalse(lan.number in goal)
                // The planner reads the owner's words unchanged with the saved fact, and cites the person by their row.
                if ("tap" !in t.log) assertTrue(goal.startsWith(t.use.words + "\n\n" + MemoryTurn.Use.PLANNER_HEADER + "\n- f1: wife = Lan Nguyen (contact)\n"))
                if (view.items.any { it.role == "row" }) return Decision(Act.Tap(2), "Open Lan Nguyen", cite = Cite("f1", true))
                if ("tap" in t.log) return Decision(Act.Finish("Sent", "Message"), "Done")
                assertEquals("intent", t.log.first())
                val field = view.items.single { it.editable }
                return if (field.text.isEmpty()) Decision(Act.Type(field.ref, "hello"), "Write", cite = Cite("f1", true))
                else Decision(Act.Tap(view.items.single { it.text == "Send" }.ref), "Send", Effect.COMMIT, kind = AgentGate.Kind.SEND, cite = Cite("f1", true))
            }
        }
        val loop = AgentLoop(MemoryBrain(brain, t.use), t, AccessWindow.agent({ 0L }) { true }, t.approval, readAnswer = YES_TO_ALL).useExecutor(t.executor)
        val result = loop.withYeses(t.use.words, "private", asked = t::asked)
        assertNotEquals(AgentState.ASK, result.state)
        assertEquals(listOf("intent", "type", "question", "tap"), t.log)
        assertEquals("Shall I send this to Lan Nguyen: “hello”?", t.question)
    }

    @Test fun bareStatementsAndQuestionsNeverWrite() {
        remember()
        for (text in listOf("My wife is Mai Tran", "My home is Oak Park", "I prefer tea",
            "Remember that my wife is Mai Tran?", "Forget everything?", "Mi esposa es Mai Tran")) {
            memory.turn(text)
            assertEquals(lan, book.list().single().person)
        }
    }

    @Test fun contactsDeniedDoesNotPreventLocalNonContactCommandsOrErasure() {
        permitted = false
        assertTrue((memory.turn("Remember that my wife is Lan Nguyen") as MemoryTurn.Reply).text.contains("Allow Contacts"))
        assertTrue(book.list().isEmpty())
        memory.turn("Remember that I prefer quiet hotels")
        memory.turn("Remember that My home is 123 Elm Road")
        assertEquals("Directions to home", (memory.turn("Directions to home") as MemoryTurn.Use).words)
        assertTrue((memory.turn("Tell Sam my wife says hi") as MemoryTurn.Use).facts.isEmpty())
        File(file.path + ".new").writeText("interrupted test write")
        memory.turn("Forget everything")
        assertFalse(file.exists())
        assertFalse(File(file.path + ".new").exists())
        assertFalse(book.undo())
        assertTrue(open().list().isEmpty())
    }

    @Test fun requestedMessageBodyMustNotTeachANewRelationship() {
        remember()
        assertTrue(memory.turn("Text my wife") is MemoryTurn.Use)
        memory.turn("My sister is Mai Tran")
        assertEquals(listOf("wife"), open().list().map { it.key })
    }

    @Test fun aQuestionMustNotSilentlyReplaceTheSavedContact() {
        remember()
        memory.turn("My wife is Mai Tran?")
        assertEquals(lan, open().list().single().person)
    }

    @Test fun speakerCanCorrectAndForgetWithoutRevealingOtherFacts() {
        remember()
        memory.turn("Remember that My home is 123 Elm Road")
        memory.turn("Remember that I prefer quiet hotels")
        memory.turn("Remember that My wife is Mai Tran, not Lan")
        val turn = use()
        assertEquals("Text my wife that hello", turn.words)
        assertEquals(mai, turn.fact.person)
        for (secret in listOf(mai.lookup, mai.number, "Elm Road", "quiet hotels"))
            assertFalse(secret in turn.words || secret in turn.toString() || secret in turn.fact.toString())
        memory.turn("Forget that my wife is Mai Tran")
        assertFalse(turn.current())
        assertFalse(book.undo())
        assertEquals(setOf("home", "stated preference"), open().list().map { it.key }.toSet())
    }
}
