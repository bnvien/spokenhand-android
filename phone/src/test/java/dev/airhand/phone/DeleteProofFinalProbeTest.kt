package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/**
 * What proves a deletion. The actual gate, executor and action record with scripted screens. Outside the Lab an item
 * opened directly is never reported as Deleted, so the Keep, Gmail and heading cases expect unconfirmed (null).
 */
class DeleteProofFinalProbeTest {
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
            before.appName in listOf("Notes", "Keep Notes") -> "Delete the note titled Packing"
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

    @Test fun topSubjectIsNotAStatus() {
        check(mail, mail.copy(items = listOf(title("Inbox"), text(8, "Deleted", "message_subject"), button(7, "Dinner"))))
    }
    @Test fun topSnippetCannotOverruleFailureBar() {
        check(mail, mail.copy(items = listOf(title("Inbox"), text(8, "Deleted", "message_snippet"),
            button(7, "Dinner"), text(9, "Couldn't delete", "snackbar_text"))))
    }
    @Test fun topLabelCannotOverruleArchiveBar() {
        check(mail, mail.copy(items = listOf(title("Inbox"), text(8, "Deleted"),
            button(7, "Dinner"), text(9, "Conversation archived", "snackbar_text"))))
    }
    @Test fun topLabelWithArchiveUndo() {
        check(mail, mail.copy(items = listOf(title("Inbox"), text(8, "Deleted"),
            button(7, "Dinner"), text(9, "Conversation archived", "snackbar_text"), undo)))
    }
    @Test fun questionIsNotAReceipt() {
        check(mail, inbox(text(9, "Moved to Trash?", "snackbar_text")))
    }
    @Test fun keepGenericDeleteWithFreshNoteConfirmation() {
        val keep = note.copy(app = "com.google.android.keep", appName = "Keep Notes")
        check(keep, notes(text(9, "Note moved to trash", "snackbar_text"), undo)
            .copy(app = keep.app, appName = keep.appName))
    }
    @Test fun keepSpecificDeleteWithFreshNoteConfirmation() {
        val keep = note.copy(app = "com.google.android.keep", appName = "Keep Notes", items = note.items.dropLast(1) + button(6, "Delete note"))
        check(keep, notes(text(9, "Note moved to trash", "snackbar_text"), undo)
            .copy(app = keep.app, appName = keep.appName))
    }
    private val gmail = mail.copy(app = "com.google.android.gm", appName = "Gmail", items = mail.items.dropLast(1) + button(6, "Delete"))
    private fun gmailInbox() = inbox(text(9, "1 conversation deleted", "snackbar_text"), undo)
        .copy(app = gmail.app, appName = gmail.appName)
    @Test fun gmailWithSenderField() = check(gmail, gmailInbox())
    @Test fun gmailGenericDeleteBySubjectWithSenderName() {
        check(gmail.copy(items = gmail.items.map { if (it.id == "sender") it.copy(id = "sender_name") else it }),
            gmailInbox())
    }
    @Test fun gmailPrimary() {
        check(gmail, gmailInbox().let { it.copy(items = listOf(title("Primary")) + it.items.drop(1)) })
    }
    @Test fun freshLabStyleHeadingControl() {
        check(mail, mail.copy(items = listOf(title("Inbox"), text(8, "Deleted"), button(7, "Dinner"))))
    }
    @Test fun staleWithPunctuation() {
        check(mail, inbox(text(8, "1 conversation deleted", "snackbar_text"), undo),
            prior = inbox(text(8, "1 conversation deleted.", "snackbar_text"), undo))
    }

    @Test fun screenReaderWithFailureBar() {
        val bounds = listOf(0, 0, 1000, 1000)
        val root = RawNode("LinearLayout", bounds = bounds, children = listOf(
            RawNode("TextView", text = "Inbox", heading = true, bounds = listOf(20, 20, 850, 80)),
            RawNode("TextView", text = "Deleted", id = "message_snippet", bounds = listOf(20, 110, 950, 170)),
            RawNode("Button", text = "Dinner", clickable = true, bounds = listOf(20, 210, 950, 270)),
            RawNode("TextView", text = "Couldn't delete", id = "snackbar_text", bounds = listOf(20, 910, 950, 970))))
        val win = RawWindow("app", mail.app, "", root, true, bounds)
        val after = checkNotNull(ScreenReader.summarize(listOf(win), 1000, 1000, { mail.appName }).first).view
        assertEquals("message_snippet", after.items[1].id)
        assertEquals("snackbar_text", after.items.last().id)
        check(mail, after)
    }
}
