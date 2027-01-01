package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Asking before typing. */
class AskReviewProbeTest {
    private val approval = LiveApproval()
    private val permit = AccessWindow.agent({ 0L }) { true }
    private var notices = 0

    private fun chat(header: String?, text: String = "", sent: Boolean = false): ScreenView {
        fun label(ref: Int, text: String, y: Int) = ScreenItem(ref, "text", text, area = listOf(70, y, 800, y + 45))
        return ScreenView("dev.airhand.lab", "Lab Chat", listOfNotNull(
            label(1, "Send", 910).copy(role = "button", tappable = true),
            header?.let { label(2, it, 45).copy(role = "heading") },
            label(3, text, 800).copy(role = "field", editable = true, hint = "Message")) +
            if (sent) listOf(label(4, "Sent", 610), label(5, "Running late", 690)) else emptyList())
    }

    private inner class Composer(val header: String?) : Hands {
        val typed = mutableListOf<String>()
        var clicks = 0
        override fun apps() = listOf("Lab Chat")
        override fun observe() = chat(header, if (clicks > 0) "" else typed.lastOrNull().orEmpty(), clicks > 0)
        override fun perform(act: Act, view: ScreenView): Done {
            typed += (act as Act.Type).text
            return Done.Changed(observe())
        }
        override fun performFinal(act: Act, view: ScreenView, announcement: AnnouncedAction?, current: () -> Boolean): Done {
            if (!current()) return Done.Refused(Hands.CHANGED, untouched = true)
            clicks++
            return Done.Changed(observe())
        }
    }

    private val type = Decision(Act.Type(3, "Running late"), "Enter the message")
    private fun run(phone: Composer, owner: List<String>, step: Decision = type) =
        AgentExecutor(phone, permit).forRun("run", approval)
            .execute(owner.last(), phone.observe(), phone.apps(), step, owner)

    @Test fun aGroupChatTypesAsBefore() {
        approval.input("Send 'Running late' to the team in Lab Chat.", false, false)
        val phone = Composer("Robin, Sam, Ari")
        val d = run(phone, listOf("Send 'Running late' to the team in Lab Chat."))
        assertTrue("$d typed=${phone.typed}", d is Done.Changed)
    }
}
