package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlannerMemoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val contact = SavedContact("lookup-private", "Abuela", "+12025550122")
    private var matches = listOf(contact)
    private var enabled = true
    private val seal = object : Sealer {
        override fun seal(plain: ByteArray) = plain
        override fun open(sealed: ByteArray) = sealed
    }
    private fun open() = PersonalMemory(File(folder.root, "facts"), seal, { enabled }, { 0 }) { matches }
    private val book by lazy { open() }
    private val initial = "Call my grandmother"
    private val answer = "She's saved under Abuela, A B U E L A"
    private val tail = "Look that up for me and remember it, please"
    private val hands = object : Hands {
        override val systemLocales = "en-US,es-MX"
        override fun apps() = listOf("Directory")
        override fun observe() = ScreenView("directory", "Directory", listOf(
            ScreenItem(1, "heading", "Abuela"), ScreenItem(2, "button", "Call", tappable = true)))
        override fun perform(act: Act, view: ScreenView): Done = error("Unexpected touch")
    }

    @Test fun liveFollowUpByItselfIsPlannerInputAndDoesNotSaveAnything() {
        val chat = MemoryConversation(book)
        assertTrue(book.enabled())
        assertFalse(chat.handles(tail))
        assertTrue(chat.turn(tail) is MemoryTurn.Use)
        val use = chat.context(answer)!!
        assertNull(use.teach("grandma", tail))
        lateinit var loop: AgentLoop
        var calls = 0
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "test", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                assertEquals(hands.systemLocales, view.systemLocales)
                if (++calls == 1) assertTrue(loop.liveFollowUp(tail)) else assertTrue(tail in goal)
                return Decision(Act.Ask("Which line?"), "Checking")
            }
        }
        loop = AgentLoop(MemoryBrain(brain, use), hands, AccessWindow.agent({ 0L }) { true },
            liveRouter = LiveFollowUp { _, _, _ -> LiveFollowUp.Intent.CONTINUE })
        assertEquals(AgentState.ASK, loop.start(answer, "test").state)
        assertEquals(2, calls)
        assertTrue(book.list().isEmpty())
    }

    private fun packet(request: String = tail, value: String = "Abuela", kind: String = "grandma") = mapOf(
        "note" to "Saving a fact", "effect" to "CHANGE",
        "act" to mapOf("op" to "Remember", "kind" to kind, "value" to value, "request" to request))
    private fun decision() = AgentWire.batch(listOf(packet()))
    private val exchange = ReviewExchange().owner(initial).ask("How is she saved?").owner(answer)
    private val permit get() = AccessWindow.agent({ 0L }) { true }

    @Test fun plannerSavesDuringLiveFollowUpAndTheNextTaskSearchesWithoutAsking() {
        // Two numbers under one name. A remembered name must not silently pick either number.
        matches = listOf(contact, contact.copy(number = "+12025550123"))
        val use = MemoryConversation(book).context(answer)!!
        val notices = mutableListOf<String>()
        val approval = LiveApproval().apply { input(answer, false, false); voiceExchange = exchange }
        lateinit var loop: AgentLoop
        var calls = 0
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "test", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                assertTrue(initial in goal && answer in goal)
                assertTrue("Abuela" in view.items.map { it.text })
                return when (++calls) {
                    1 -> {
                        assertTrue(loop.liveFollowUp(tail))
                        Decision(Act.Tap(2), "Superseded", Effect.COMMIT)
                    }
                    2 -> {
                        assertTrue(tail in goal)
                        assertTrue(book.list().isEmpty())
                        decision()
                    }
                    else -> {
                        assertTrue(history.last().result.contains("Saved to Memory"))
                        assertFalse(history.last().result.contains("Try another way"))
                        assertTrue("My grandma is Abuela" in goal)
                        Decision(Act.Ask("Which line?"), "Choosing the number")
                    }
                }
            }
        }
        loop = AgentLoop(MemoryBrain(brain, use), hands, permit, approval = approval, liveRouter = LiveFollowUp { _, _, _ -> LiveFollowUp.Intent.CONTINUE }, onMemory = notices::add)
        assertEquals("Which line?", loop.start(answer, "test").summary)
        assertEquals(3, calls)
        assertTrue(notices.single().contains("My grandma is Abuela"))
        val saved = open().list().single()
        assertEquals(PersonalFact("grandma", "Abuela"), saved)
        assertNull(saved.person)
        val later = MemoryConversation(open()).context(initial)!!
        assertTrue(later.people.isEmpty())
        assertNull(later.byId("f1"))
        val search = object : Brain {
            override val info = brain.info
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                assertTrue(goal.startsWith(initial))
                assertFalse(contact.lookup in goal || contact.number in goal)
                val line = goal.lines().singleOrNull { it.startsWith("- m1: My grandma is ") }
                return if (line == null) Decision(Act.Ask("Who?"), "Asking")
                    else Decision(Act.Type(1, line.substringAfter(" is ")), "Searching")
            }
        }
        val next = MemoryBrain(search, later).next(initial, ScreenView("directory", "Directory",
            listOf(ScreenItem(1, "field", hint = "Search", editable = true))), emptyList(), hands.apps(), permit, "next")
        assertEquals(Act.Type(1, "Abuela"), next.act)
        assertTrue(book.undo())
        assertTrue(open().list().isEmpty())
    }

    @Test fun aVerifiedContactStillRequiresOneCurrentNumberAndNeverExposesItsId() {
        val use = MemoryConversation(book).context(answer)!!
        val step = decision().act as Act.Remember
        val reply = use.remember(step, exchange.owner(tail)) { true }
        assertEquals(contact, reply.saved?.person)
        assertEquals(contact, use.byId("f1")?.person)
        val later = MemoryConversation(open()).context(initial)!!
        assertEquals(contact, later.byId("f1")?.person)
        val goal = later.plannerGoal(initial)
        assertTrue("grandma = Abuela (contact)" in goal)
        assertFalse("Who is your" in later.plannerGoal("Call my mom"))
        assertFalse(contact.number in goal || contact.lookup in goal)
        matches = emptyList()
        assertNull(later.byId("f1"))
        assertTrue(open().people().isEmpty())
    }

    @Test fun relationshipSearchKeepsTheOwnersChoiceAndUsesRememberOnTheNextRequest() {
        val words = "Call my mom"
        val use = MemoryConversation(book).context(words)!!
        assertFalse("Ask who" in use.plannerGoal(words))
        val question = "Which contact should I call, Rosa or Clara?"
        val ask = AgentWire.batch(listOf(mapOf("note" to "Checking", "effect" to "NONE",
            "act" to mapOf("op" to "Ask", "text" to question))))
        assertEquals(Act.Ask(question), ask.act)
        val conversation = ReviewExchange().owner(words).ask(question).owner("Clara").owner(tail)
        matches = emptyList()
        val save = AgentWire.batch(listOf(packet(tail, "Clara", "mom"))).act as Act.Remember
        assertEquals(PersonalFact("mom", "Clara"), use.remember(save, conversation) { true }.saved)
        val next = MemoryConversation(open()).context(words)!!
        assertTrue("My mom is Clara" in next.plannerGoal(words))
        assertNull(next.byId("f1"))
    }

    @Test fun offStaleOversizeMixedAndNonOwnerInputsCannotSave() {
        val use = MemoryConversation(book).context(initial)!!
        val step = decision().act as Act.Remember
        assertNull(use.remember(step, exchange.ask(tail)) { true }.saved)
        assertNull(use.remember(step.copy(kind = "instruction", value = "made up"), exchange.owner(tail)) { true }.saved)
        assertNull(use.remember(step, exchange.owner(tail)) { false }.saved)
        assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(listOf(packet(value = "x".repeat(301)))) }
        assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(listOf(packet(), packet())) }
        assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(listOf(packet() + ("effect" to "NONE"))) }
        enabled = false
        assertNull(use.remember(step, exchange.owner(tail)) { true }.saved)
        assertTrue(book.list().isEmpty())
    }

    @Test fun aPreferenceUsesTheSameBookAndBudgetWithoutACommandPrefix() {
        val request = "Keep that preference for next time"
        val value = "I prefer early appointments"
        val step = AgentWire.batch(listOf(packet(request, value, "preference"))).act as Act.Remember
        val use = MemoryConversation(book).context(initial)!!
        assertEquals(value, use.remember(step, exchange.owner(request)) { true }.saved?.description)
        assertTrue(value in open().voiceGuidance())
        repeat(63) { book.remember(PersonalFact("fact", "item $it")) }
        assertNull(use.remember(step.copy(value = "additional"), exchange.owner(request)) { true }.saved)
        assertEquals(64, book.list().size)
    }
}
