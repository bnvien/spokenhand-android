package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Deleting the item that is open. */
class DeleteOpenReviewProbeTest {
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
    private fun Device.commit(ex: AgentExecutor, words: String) =
        ex.execute(words, screen, apps(), step, listOf(words))


    private val page = ScreenView("mail", "Mail", listOf(heading("Team lunch"),
        line(3, "Tess Park").copy(id = "sender"), line(4, "Friday at noon."), button(6, "Delete email")))

    // Two emails from the same sender in an ordinary app: the open one is deleted, and the other one left in the
    // Inbox keeps the receipt from passing, so the owner hears it was not confirmed rather than a false "Deleted".
    @Test fun probeSameSenderTwoEmailsReportsUnconfirmed() {
        val after = ScreenView("mail", "Mail", listOf(heading("Inbox"), button(7, "Tess Park"), button(8, "Dinner")))
        val phone = Device(page, after)
        val ex = executor(phone)
        phone.commit(ex, delete)
        assertEquals(1, phone.taps)
        assertNull(ex.verified)
    }

    // Lab Mail with no tap result that deletes: the same page, the Inbox without the notice, or with the sender still
    // listed, never gives a receipt.
    @Test fun probeLabDirectNeedsARealDeletion() {
        for (after in listOf(mail(), inbox(), inbox(names, deleted = true), inbox(listOf("Ivy Chen", "Tess Park"), true))) {
            val phone = Device(mail(), after)
            val ex = executor(phone)
            phone.commit(ex, delete)
            assertNull(after.items.toString(), ex.verified)
        }
    }
}
