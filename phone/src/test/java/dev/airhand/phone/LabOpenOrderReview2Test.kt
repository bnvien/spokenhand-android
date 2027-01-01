package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The order in which apps open. Synthetic windows, the same reader and naming as PhoneHands. */
class LabOpenOrderReview2Test {
    private val lab = "dev.airhand.lab"
    private val mail = "$lab.MailActivity"
    private val chat = "$lab.ChatActivity"
    private val messages = "com.google.android.apps.messaging"
    private val chrome = "com.android.chrome"
    private val sdialer = "com.samsung.android.dialer"
    private val names = AppNames.names(listOf(
        AppNames.Entry("Lab Mail", lab, mail), AppNames.Entry("Lab Chat", lab, chat),
        AppNames.Entry("Messages", messages, "$messages.ui.ConversationListActivity"),
        AppNames.Entry("Chrome", chrome, "com.google.android.apps.chrome.Main"),
        AppNames.Entry("Phone", sdialer, "com.android.dialer.DialtactsActivity"),
        AppNames.Entry("Contacts", sdialer, "com.android.contacts.activities.PeopleActivity"),
    )) { if (it == lab) "Task Lab" else it }

    private fun page(app: String, label: String, title: String, focused: Boolean, box: List<Int>, kind: String = "app",
                     id: Int = 1, button: String = "Send") =
        RawWindow(kind, app, title, RawNode("FrameLayout", bounds = box, children = listOf(
            RawNode("TextView", text = label, heading = true, bounds = listOf(box[0] + 20, box[1] + 20, box[2] - 20, box[1] + 80)),
            RawNode("Button", text = button, clickable = true, bounds = listOf(box[0] + 20, box[3] - 90, box[2] - 20, box[3] - 20)))),
            focused, box, id = id)
    private val whole = listOf(0, 0, 1000, 2000)
    private val middle = listOf(100, 600, 900, 1400)
    private fun read(event: Pair<String, String>?, vararg windows: RawWindow): ScreenView =
        ScreenReader.summarizeWindow(windows.toList(), 1000, 2000, names, { app ->
            AppNames.shown(names, app, event?.takeIf { it.first == app }?.second)
                ?: names.entries.firstOrNull { it.value.packageName == app }?.key ?: app
        }).let { checkNotNull(it.first) { "No view: " + it.second } }.view
    private fun heading(v: ScreenView) = v.items.first { it.role == "heading" }.text

    // The public 'order' pattern behind a dialog: Lab Chat is open, the activity event still says Lab Mail, and the
    // chat's own dialog (focused, titled with its question) is in front. The dialog's controls get Lab Mail's name.
    @Test fun focusedDialogOfTheOpenAppAfterAStaleEvent() {
        val v = read(lab to mail, page(lab, "Delete this chat?", "Delete this chat?", true, middle, "dialog", 2, "Delete"),
            page(lab, "Chat: Ari Lane", "Lab Chat", false, whole))
        assertEquals("Delete this chat?", heading(v))
        assertEquals(lab to "Lab Chat", v.app to v.appName)
        val facts = (AgentGate.classify(v, emptyList(),
            Decision(Act.Tap(v.items.single { it.text == "Delete" }.ref), "Delete", Effect.COMMIT)) as? AgentGate.Check.Review)?.action
        assertEquals("Lab Chat", facts?.app)
    }

    @Test fun unfocusedLargeDialogOfTheOpenAppAfterAStaleEvent() {
        val v = read(lab to mail, page(lab, "Discard draft?", "", false, listOf(0, 400, 1000, 1700), "dialog", 2, "Discard"),
            page(lab, "Chat: Ari Lane", "Lab Chat", true, whole))
        assertEquals("Discard draft?", heading(v))
        assertEquals(lab to "Lab Chat", v.app to v.appName)
    }

    // A small same-package pop-up view (foldable) over the focused half: both windows' controls are shown under one name,
    // so distinct launcher icons must block both sends.
    @Test fun smallSamePackagePopupWithTwoIconsStopsFinalActions() {
        val v = read(lab to chat, page(lab, "Chat: Ari Lane", "Lab Chat", false, listOf(600, 1300, 980, 1800), "dialog", 2),
            page(lab, "Mail: Jo Diaz", "Lab Mail", true, whole))
        assertEquals("Lab Mail", v.appName)
        assertTrue(v.items.any { it.overlay && it.text == "Chat: Ari Lane" })
        assertTrue(v.foreign)
        assertFalse(PostDelete.lab(v))
        val buttons = v.items.filter { it.text == "Send" }
        assertEquals(2, buttons.size)
    }

    @Test fun untitledSplitHalfCannotBorrowTheOtherIconsTitle() {
        val v = read(lab to chat, page(lab, "Chat", "", false, listOf(0, 0, 1000, 990), "dialog", 2),
            page(lab, "Mail", "Lab Mail", true, listOf(0, 1010, 1000, 2000)))
        assertEquals("Lab Chat", v.appName)
        assertTrue(v.foreign)
    }

    @Test fun aDialogOverASplitHalfUsesTheNearestOverlappingIcon() {
        val v = read(lab to mail,
            page(lab, "Delete this chat?", "", true, listOf(100, 150, 900, 700), "dialog", 3, "Delete"),
            page(lab, "Chat", "Lab Chat", false, listOf(0, 0, 1000, 990), "dialog", 2),
            page(lab, "Mail", "Lab Mail", false, listOf(0, 1010, 1000, 2000)))
        assertEquals("Lab Chat", v.appName)
    }

    // Three windows on a foldable: a Lab Chat pop-up view, a Messages half, the focused Lab Mail half.
    @Test fun threeWindowsKeepTheForeignHandover() {
        val v = read(lab to mail, page(lab, "Chat: Ari Lane", "Lab Chat", false, listOf(500, 100, 980, 900), "dialog", 3),
            page(messages, "Messages: Sam", "Messages", false, listOf(0, 0, 1000, 990), "dialog", 2),
            page(lab, "Mail: Jo Diaz", "Lab Mail", true, listOf(0, 1010, 1000, 2000)))
        assertTrue(v.foreign)
        assertFalse(PostDelete.lab(v))
    }

    // One package, two icons (Samsung Phone and Contacts): the title picks the icon; the package gates do not change.
    @Test fun twoIconsInOneDialerPackage() {
        val contacts = read(sdialer to "com.android.dialer.DialtactsActivity", page(sdialer, "Ari Lane", "Contacts", true, whole, button = "Call"))
        assertEquals(sdialer to "Contacts", contacts.app to contacts.appName)
        val call = Act.Tap(contacts.items.single { it.text == "Call" }.ref)
        assertTrue(AgentGate.classify(contacts, emptyList(), Decision(call, "Call", Effect.NONE)) == AgentGate.Check.Allow)
    }

    // A Custom Tab is Chrome's window in the calling app's task. Its title cannot borrow the caller's icon.
    @Test fun customTabKeepsChrome() {
        val v = read(lab to chat, page(chrome, "Checkout", "Lab Chat", true, whole), page(lab, "Chat: Ari Lane", "Lab Chat", false, whole))
        assertEquals(chrome to "Chrome", v.app to v.appName)
        assertFalse(PostDelete.lab(v))
    }

    // Slow launch with the new window already focused but its title not yet a launcher name: the event decides.
    @Test fun slowLaunchWithAnUntitledNewWindow() {
        assertEquals("Lab Chat", read(lab to chat, page(lab, "Chat: Ari Lane", "", true, whole)).appName)
    }
}
