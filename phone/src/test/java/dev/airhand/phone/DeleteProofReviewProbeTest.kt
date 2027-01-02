package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** What proves a deletion. The actual gate, executor and action record with scripted screens. */
class DeleteProofReviewProbeTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private fun text(ref: Int, value: String, id: String = "") = ScreenItem(ref, "text", value, id = id)
    private fun button(ref: Int, value: String) = ScreenItem(ref, "button", value, tappable = true)
    private fun title(value: String) = ScreenItem(2, "heading", value)
    private val undo = button(20, "Undo")
    private val mail = ScreenView("mail", "Mail", listOf(title("Team lunch"),
        text(3, "Tess Park", "sender"), text(4, "Friday at noon"), button(6, "Delete email")))
    private val note = ScreenView("notes", "Notes", listOf(title("Packing"), text(3, "Hat and water"), button(6, "Delete")))
    private fun inbox(vararg tail: ScreenItem) = mail.copy(items = listOf(title("Inbox"), button(7, "Dinner")) + tail)
    private fun notes(vararg tail: ScreenItem) = note.copy(items = listOf(title("Notes"), button(7, "Dinner")) + tail)

    private fun check(before: ScreenView, after: ScreenView, expected: String? = null, prior: ScreenView? = null) {
        val words = when {
            before.appName == "Notes" -> "Delete the note titled Packing"
            before.items.last().text == "Delete" -> "Delete the email titled Team lunch"
            else -> "Delete the email from Tess Park"
        }
        var clicks = 0
        val device = object : Hands {
            override val spokenFinal = inertSpeech()
            override fun apps() = emptyList<String>()
            override fun observe() = before
            override fun perform(act: Act, view: ScreenView): Done {
                clicks++
                return Done.Changed(after)
            }
        }
        val session = SessionActions()
        prior?.let(session::observeNotices)
        val ex = AgentExecutor(device, AccessWindow.agent({ 0L }) { true }, actions = session).forRun("trial", null)
        ex.execute(words, before, emptyList(), Decision(Act.Tap(6), "Delete", Effect.COMMIT), listOf(words))
        assertEquals("Probe must reach dispatch", 1, clicks)
        assertEquals("Receipt in the session", expected, session.confirmed("trial")?.receipt)
        assertEquals("Executor verification", expected, ex.verified)
    }

    @Test fun differentKindOfItemDoesNotProveMailDeletion() =
        check(mail, inbox(text(8, "Jo Diaz"), text(9, "1 contact deleted", "snackbar_text"), undo))

    @Test fun emailNoticeDoesNotProveNoteDeletion() =
        check(note, notes(text(9, "Email moved to trash", "snackbar_text"), undo))

    @Test fun pluralNoticeDoesNotProveSingleMailDeletion() =
        check(mail, inbox(text(9, "Conversations deleted", "snackbar_text"), undo))

    @Test fun lastMessagePreviewIsNotASnackbar() {
        val root = RawNode("LinearLayout", bounds = listOf(0, 0, 1000, 1000), children = listOf(
            RawNode("TextView", text = "Inbox", heading = true, bounds = listOf(20, 20, 850, 80)),
            RawNode("Button", text = "Jo Diaz", clickable = true, bounds = listOf(20, 110, 950, 170)),
            RawNode("TextView", id = "message_snippet", text = "Moved to trash", bounds = listOf(20, 175, 950, 220))))
        val win = RawWindow("app", mail.app, "", root, true, root.bounds)
        val after = checkNotNull(ScreenReader.summarize(listOf(win), 1000, 1000, { mail.appName }).first).view
        assertEquals("message_snippet", after.items.last().id)
        check(mail, after)
    }

    @Test fun archiveUndoAndOldNoticeAreUnconfirmed() {
        check(mail, inbox(text(8, "Jo Diaz"), text(9, "Conversation archived"), undo))
        check(mail, inbox(text(8, "Jo Diaz"), text(9, "Moved to Spam"), undo))
        check(mail, inbox(text(8, "Jo Diaz"), undo))
        val prior = inbox(text(8, "Jo Diaz"), text(9, "1 conversation deleted"), undo)
        check(mail, inbox(text(9, "1 conversation deleted."), undo), prior = prior)
    }

    @Test fun staleHeadingCannotBeRefreshedByAnUnrelatedPreview() {
        val after = mail.copy(items = listOf(title("Inbox"), text(9, "Deleted"), button(7, "Dinner"),
            text(8, "Moved to Trash", "message_snippet")))
        check(mail, after, prior = inbox(text(9, "Deleted")))
    }

    @Test fun targetStillShownInCombinedSubjectAndPreview() =
        check(mail, inbox(text(8, "Team lunch · Friday at noon", "subject"), text(9, "Moved to Trash"), undo))

    private val lab = ScreenView(PostDelete.LAB, "Lab Mail", listOf(button(1, "Back to Mail"), title("Tess Park"),
        text(3, "Team lunch Friday at noon"), ScreenItem(4, "field", "", "Reply", editable = true),
        button(5, "Send"), button(6, "Delete email")))
    private fun labInbox(preview: String) = lab.copy(items = listOf(text(1, "LOCAL / Mail"), title("Inbox"),
        text(3, "Deleted"), button(4, "Jo Diaz"), text(5, preview)))

    @Test fun staleLabNoticeCannotBorrowFreshTextFromARow() =
        check(lab, labInbox("1 conversation deleted"), prior = labInbox("Order update"))

    @Test fun aGenericDeleteStillRequiresTheMailboxAndSenderCheck() {
        val generic = mail.copy(items = mail.items.dropLast(1) + button(6, "Delete"))
        val after = mail.copy(items = listOf(title("Inbox"), button(7, "Tess Park"),
            text(9, "1 conversation deleted", "snackbar_text"), undo))
        check(generic, after)
    }

    @Test fun genericDeleteForAnEmailCannotUseANoteListReceipt() {
        val generic = mail.copy(items = mail.items.dropLast(1) + button(6, "Delete"))
        val after = mail.copy(items = listOf(title("Notes"), button(7, "Dinner"),
            text(9, "Note deleted", "snackbar_text"), undo))
        check(generic, after)
    }
}
