package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/**
 * In a new-message composer with an empty To field and no header the recipient comes first, when a send was asked for:
 * the body is typed only once they are chosen. Else a question about the full name at Send would leave a draft.
 */
class ToFieldFirstTest {
    private val approval = LiveApproval()
    private val permit = AccessWindow.agent({ 0L }) { true }

    private fun label(ref: Int, text: String, y: Int, x: Int = 70, right: Int = 800) =
        ScreenItem(ref, "text", text, area = listOf(x, y, right, y + 45))
    private fun composer(to: String, vararg chips: String) = ScreenView("dev.airhand.lab", "Lab Chat", listOf(
        label(1, "Send", 910).copy(role = "button", tappable = true),
        label(3, "", 800).copy(role = "field", editable = true, hint = "Message"),
        label(4, to, 120, x = 160).copy(role = "field", editable = true, hint = "To"),
        label(5, "To", 120, right = 150)) +
        chips.mapIndexed { i, c -> label(6 + i, c, 120, x = 160 + i * 200, right = 340 + i * 200).copy(role = "button", tappable = true) })

    private inner class Phone(val to: String, vararg val chips: String) : Hands {
        val typed = mutableListOf<String>()
        override fun apps() = listOf("Lab Chat")
        override fun observe() = composer(to, *chips)
        override fun perform(act: Act, view: ScreenView): Done {
            typed += (act as Act.Type).text
            return Done.Changed(observe())
        }
    }

    private val body = Decision(Act.Type(3, "Running late"), "Enter the message")
    private fun type(phone: Phone, owner: String): Done {
        approval.input(owner, false, false)
        return AgentExecutor(phone, permit).forRun("run", null)
            .execute(owner, phone.observe(), phone.apps(), body, listOf(owner))
    }

    @Test fun onceTheRecipientIsChosenTheBodyIsTyped() {
        val inField = Phone("Robin")
        assertTrue(type(inField, "Send Robin 'Running late' in Lab Chat.") is Done.Changed)
        assertEquals(listOf("Running late"), inField.typed)
        // A chosen contact can show as a chip beside an empty To field.
        val chip = Phone("", "Robin Cole")
        assertTrue(type(chip, "Send Robin Cole 'Running late' in Lab Chat.") is Done.Changed)
        assertEquals(listOf("Running late"), chip.typed)
    }

    @Test fun aDraftOnlyRequestOrARunWithoutTheLiveCheckTypesAsToday() {
        val draft = Phone("")
        assertTrue(type(draft, "In Lab Chat, write 'Running late' to Robin, but don't send it.") is Done.Changed)
        assertEquals(listOf("Running late"), draft.typed)
        val panel = Phone("")
        assertTrue(type(panel, "Send Robin 'Running late' in Lab Chat.") is Done.Changed)
        assertEquals(listOf("Running late"), panel.typed)
    }
}
