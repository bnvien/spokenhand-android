package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The field To comes first. */
class ToFieldReviewProbeTest {
    private val approval = LiveApproval()
    private val permit = AccessWindow.agent({ 0L }) { true }

    private fun label(ref: Int, text: String, y: Int, x: Int = 70, right: Int = 800) =
        ScreenItem(ref, "text", text, area = listOf(x, y, right, y + 45))
    private fun composer(to: String, extra: List<ScreenItem> = emptyList()) = ScreenView("dev.airhand.lab", "Lab Chat", listOf(
        label(1, "Send", 910).copy(role = "button", tappable = true),
        label(3, "", 800).copy(role = "field", editable = true, hint = "Message"),
        label(4, to, 120, x = 160).copy(role = "field", editable = true, hint = "To"),
        label(5, "To", 120, right = 150)) + extra)

    private inner class Phone(val to: String, val extra: List<ScreenItem> = emptyList()) : Hands {
        val typed = mutableListOf<String>()
        override fun apps() = listOf("Lab Chat")
        override fun observe() = composer(to, extra)
        override fun perform(act: Act, view: ScreenView): Done {
            typed += (act as Act.Type).text
            return Done.Changed(observe())
        }
    }
    private val send = "Send Robin Cole 'Running late' in Lab Chat."
    private fun type(phone: Phone, owner: String = send): Done {
        approval.input(owner, false, false)
        return AgentExecutor(phone, permit).forRun("run", approval)
            .execute(owner, phone.observe(), phone.apps(), Decision(Act.Type(3, "Running late"), "Enter"), listOf(owner))
    }

    @Test fun aPrefilledToTypesAsToday() {
        val phone = Phone("Robin Cole")
        assertTrue(type(phone) is Done.Changed)
    }
}
