package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class RepeatTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private val goal = "Text Sam that I'm running late"
    private val send = Decision(Act.Tap(1), "Sending", Effect.COMMIT, kind = AgentGate.Kind.SEND)
    private fun permit() = AccessWindow.agent({ 0L }) { true }
    private fun chat(name: String, body: String) = ScreenView("chat", "Chat", listOf(
        ScreenItem(1, "button", "Send", tappable = true),
        ScreenItem(2, "heading", name, area = listOf(0, 20, 900, 90)),
        ScreenItem(3, "field", body, "Message", editable = true, area = listOf(0, 750, 950, 880))))

    private inner class Device : Hands {
        val spoken = mutableListOf<String>()
        override val spokenFinal = inertSpeech { line, _ -> spoken += line }
        var screen = chat("Sam", "Running late")
        var sent = 0
        override fun apps() = listOf("Chat")
        override fun observe() = screen
        override fun perform(act: Act, view: ScreenView): Done {
            when (act) {
                is Act.Type -> screen = chat("Sam", act.text)
                is Act.Tap -> {
                    sent++
                    val target = view.items[1].text
                    val empty = chat(target, "")
                    screen = empty.copy(items = empty.items +
                        ScreenItem(4, "text", view.items[2].text, area = listOf(40, 450, 900, 510)) +
                        ScreenItem(5, "text", "Sent", area = listOf(40, 515, 900, 580)))
                }
                else -> error("Unexpected step")
            }
            return Done.Changed(screen)
        }
    }

    @Test fun twoRequestedMessagesAreEachAnnouncedAndSent() {
        val phone = Device()
        val words = listOf("Text Sam 'Running late' and Pat 'Start without me'")
        val executor = AgentExecutor(phone, permit()).forRun("one", null)
        for (page in listOf(phone.screen, chat("Pat", "Start without me"))) {
            phone.screen = page
            assertTrue(executor.execute(words.single(), page, phone.apps(), send, words) is Done.Changed)
        }
        assertEquals(2, phone.sent)
        assertEquals(listOf("Sending a message to Sam. Running late", "Sending a message to Pat. Start without me"), phone.spoken)
    }
}
