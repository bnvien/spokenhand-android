package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Asking before typing: further cases. */
class AskTypingReReviewTest {
    private val approval = LiveApproval()
    private val permit = AccessWindow.agent({ 0L }) { true }

    private fun chat(header: String?, text: String = "", to: String? = null): ScreenView {
        fun label(ref: Int, text: String, y: Int) = ScreenItem(ref, "text", text, area = listOf(70, y, 800, y + 45))
        return ScreenView("dev.airhand.lab", "Lab Chat", listOfNotNull(
            label(1, "Send", 910).copy(role = "button", tappable = true),
            header?.let { label(2, it, 45).copy(role = "heading") },
            label(3, text, 800).copy(role = "field", editable = true, hint = "Message"),
            to?.let { label(4, it, 120).copy(role = "field", editable = true, hint = "To") }))
    }

    private inner class Composer(val header: String?, val to: String? = null) : Hands {
        val typed = mutableListOf<String>()
        override fun apps() = listOf("Lab Chat")
        override fun observe() = chat(header, typed.lastOrNull().orEmpty(), to)
        override fun perform(act: Act, view: ScreenView): Done {
            typed += (act as Act.Type).text
            return Done.Changed(observe())
        }
    }

    private val type = Decision(Act.Type(3, "Running late"), "Enter the message")
    private fun run(phone: Composer, owner: List<String>) =
        AgentExecutor(phone, permit).forRun("run", approval)
            .execute(owner.last(), phone.observe(), phone.apps(), type, owner)
    private fun say(vararg owner: String) = owner.forEachIndexed { i, w -> approval.input(w, false, i > 0) }

    @Test fun draftOnlyWithoutAHeaderStillTypes() {
        val owner = listOf("In Lab Chat, write 'Running late' to Robin, but don't send it.")
        say(*owner.toTypedArray())
        val phone = Composer(null)
        assertTrue("" + run(phone, owner), phone.typed == listOf("Running late"))
    }

    // Known limit, left as is: a new-message composer with an empty To field types the body before the recipient.

    @Test fun aVisibleRecipientAllowsDraftTyping() {
        val owner = listOf("Send Robin 'Running late' in Lab Chat.")
        say(*owner.toTypedArray())
        val phone = Composer(null, to = "Robin")
        assertTrue("" + run(phone, owner), phone.typed == listOf("Running late"))
    }
}
