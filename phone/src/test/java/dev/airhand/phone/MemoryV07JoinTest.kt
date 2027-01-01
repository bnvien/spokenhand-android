package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The saved facts reach the planner in the request it is sent. */
class MemoryV07JoinTest {
    @get:Rule val folder = TemporaryFolder()
    private val lan = SavedContact("lookup-lan", "Lan Nguyen", "+12025550311")
    private val sealer = object : Sealer {
        override fun seal(plain: ByteArray) = plain.reversedArray()
        override fun open(sealed: ByteArray) = sealed.reversedArray()
    }
    private fun use(words: String): MemoryTurn.Use {
        val book = PersonalMemory(File(folder.newFolder(), "facts"), sealer, { true }) { name ->
            listOf(lan).filter { it.name.equals(name, true) || ' ' !in name && it.name.startsWith("$name ", true) }
        }
        val chat = MemoryConversation(book)
        check(chat.turn("Remember that my wife is Lan Nguyen") is MemoryTurn.Reply)
        return checkNotNull(chat.context(words))
    }
    private val view = ScreenView("Messages", "Messages", listOf(ScreenItem(1, "Text", "Inbox"), ScreenItem(2, "button", "Lan Nguyen", tappable = true)))

    @Test fun thePlannersQuestionCarriesTheFactsBlock() {
        val sent = mutableListOf<String>()
        val planner = object : Brain {
            override val info = Engines.planners().last()
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                sent += LineWire.opening(goal, "now", view, history, apps)
                return Decision(Act.GiveUp("End of fixture"), "End")
            }
        }
        val words = "Text my wife I'm late"
        MemoryBrain(planner, use(words)).next(words, view, emptyList(), listOf("Messages"), AccessWindow.agent({ 0L }) { true }, "run")
        val body = sent.single()
        assertTrue("the owner's words", body.contains("Text my wife I'm late"))
        assertTrue("the facts block", body.contains(MemoryTurn.Use.PLANNER_HEADER))
        assertTrue("the saved wife with her id", body.contains("f1: wife = Lan Nguyen (contact)"))
    }
}
