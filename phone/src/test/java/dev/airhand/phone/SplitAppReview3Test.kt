package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Which app a window belongs to: owners by size, pop-up icons, cross-package owners, ordinary sends. */
class SplitAppReview3Test {
    private val lab = "dev.airhand.lab"
    private val messages = "com.google.android.apps.messaging"
    private val sdialer = "com.samsung.android.dialer"
    private val names = AppNames.names(listOf(
        AppNames.Entry("Lab Mail", lab, "$lab.MailActivity"), AppNames.Entry("Lab Chat", lab, "$lab.ChatActivity"),
        AppNames.Entry("Messages", messages, "$messages.ui.ConversationListActivity"),
        AppNames.Entry("Phone", sdialer, "com.android.dialer.DialtactsActivity"),
        AppNames.Entry("Contacts", sdialer, "com.android.contacts.activities.PeopleActivity"),
    )) { if (it == lab) "Task Lab" else it }
    private val whole = listOf(0, 0, 1000, 2000)
    private fun win(kind: String, app: String, title: String, box: List<Int>, focused: Boolean = false, id: Int = 9,
                    label: String = "x", button: String = "", field: Boolean = false) =
        RawWindow(kind, app, title, RawNode("FrameLayout", bounds = box, children = listOfNotNull(
            RawNode("TextView", text = label, heading = true, bounds = listOf(box[0] + 10, box[1] + 10, box[2] - 10, box[1] + 60)),
            if (field) RawNode("EditText", text = "Running late", hint = "Message", editable = true,
                bounds = listOf(box[0] + 10, box[3] - 140, box[2] - 200, box[3] - 70)) else null,
            button.takeIf { it.isNotEmpty() }?.let { RawNode("Button", text = it, clickable = true,
                bounds = listOf(box[2] - 180, box[3] - 140, box[2] - 10, box[3] - 70)) })), focused, box, id = id)
    private fun read(event: Pair<String, String>?, vararg windows: RawWindow): ScreenView =
        ScreenReader.summarizeWindow(windows.toList(), 1000, 2000, names, { app ->
            AppNames.shown(names, app, event?.takeIf { it.first == app }?.second) ?: names.entries.firstOrNull { it.value.packageName == app }?.key ?: app
        }).let { checkNotNull(it.first) { "No view: " + it.second } }.view
    private fun send(v: ScreenView, goal: String = "Text Sam Lee Running late"): String {
        val tap = Act.Tap(v.items.first { it.text == "Send" && !it.overlay }.ref)
        val c = AgentGate.classify(v, emptyList(), Decision(tap, "Send", Effect.COMMIT, kind = AgentGate.Kind.SEND))
        return (if (c is AgentGate.Check.Review) "Review " + c.action.kind + " app=" + c.action.app else c::class.simpleName.orEmpty()) +
            " foreign=" + v.foreign
    }

    // A full-size untitled dialog of a two-icon package after a stale event: nothing larger owns it, so the event names it.
    @Test fun fullSizeUntitledDialogInATwoIconPackage() {
        val wrong = mutableListOf<String>()
        for ((app, shown, stale, base) in listOf(listOf(lab, "Lab Chat", "$lab.MailActivity", "Lab Chat"),
                listOf(sdialer, "Contacts", "com.android.dialer.DialtactsActivity", "Contacts"))) {
            val v = read(app to stale, win("dialog", app, "", whole, id = 3, label = "Delete?", button = "Delete"),
                win("app", app, base, whole, focused = true, id = 1, label = "Ari Lane"))
            println("PROBE|full-size dialog|$app|" + v.appName + "|foreign=" + v.foreign + "|lab=" + PostDelete.lab(v))
            if (!v.foreign && v.appName != shown) wrong += "$app full-size dialog of $shown read as " + v.appName
        }
        assertEquals(emptyList<String>(), wrong)
    }

    // Formerly a recorded limit: a focused full-size untitled dialog after a stale event took the event's name. With the
    // event long before the dialog's window and a window behind that names another icon, the name is unknown.
    @Test fun focusedFullSizeUntitledDialogAfterAStaleEvent() {
        val windows = listOf(win("dialog", lab, "", whole, focused = true, id = 3, label = "Delete?", button = "Delete"),
            win("app", lab, "Lab Chat", whole, id = 1, label = "Ari Lane"))
        val v = ScreenReader.summarizeWindow(windows, 1000, 2000, names, { app -> AppNames.shown(names, app, "$lab.MailActivity") ?: app },
            event = lab to 1_000L, appeared = { if (it.id == 3) 5_000L else 900L }).first!!.view
        assertTrue(v.foreign)
        assertFalse(PostDelete.lab(v))
    }

    // Ordinary single-app sends with the app's own small pop-ups and dialogs: never foreign.
    @Test fun ordinarySingleAppSendsStayOrdinary() {
        val chat = { win("app", messages, "Messages", whole, focused = true, id = 1, label = "Sam Lee", button = "Send", field = true) }
        val cases = listOf(
            "untitled tip" to listOf(win("dialog", messages, "", listOf(500, 300, 950, 500), id = 2, label = "Tip: press and hold"), chat()),
            "titled same icon popup" to listOf(win("dialog", messages, "Messages", listOf(500, 300, 950, 500), id = 2, label = "Sending options"), chat()),
            "popup menu titled PopupWindow" to listOf(win("dialog", messages, "PopupWindow:4a2b", listOf(500, 300, 950, 700), id = 2, label = "Schedule send"), chat()),
            "no pop-up" to listOf(chat()))
        val wrong = cases.mapNotNull { (name, ws) -> send(read(messages to "$messages.ui.ConversationListActivity", *ws.toTypedArray()))
            .takeIf { it != "Review SEND app=Messages foreign=false" }?.let { "$name: $it" } }
        assertEquals(emptyList<String>(), wrong)
        // A two-icon package's own untitled menu over its named base, and over an unnamed subpage.
        for (title in listOf("Phone", "Call settings")) {
            val v = read(sdialer to "com.android.dialer.DialtactsActivity", win("dialog", sdialer, "", listOf(500, 300, 950, 700), id = 2, label = "Menu"),
                win("app", sdialer, title, whole, focused = true, id = 1, label = "Keypad"))
            assertFalse(title, v.foreign)
        }
    }

    // An app's own small dialog over its own page, in a one-icon package with an untitled base: the event names it.
    @Test fun smallDialogOverAnUntitledOneIconPage() {
        val v = read(messages to "$messages.ui.ConversationListActivity",
            win("dialog", messages, "", listOf(150, 700, 850, 1300), id = 2, label = "Delete conversation?", button = "Delete"),
            win("app", messages, "Conversation", whole, focused = true, id = 1, label = "Sam Lee"))
        assertEquals(messages to "Messages", v.app to v.appName)
        assertFalse(v.foreign)
    }

    // The cross-package owner rule: a dialog whose nearest overlapping window behind is another app's.
    @Test fun dialogOverAnotherPackagesWindowIsForeign() {
        val v = read(lab to "$lab.ChatActivity", win("dialog", lab, "", listOf(150, 700, 850, 1300), id = 3, label = "Delete?", button = "Delete"),
            win("dialog", messages, "Messages", listOf(0, 500, 1000, 1500), id = 2, label = "Bubble"),
            win("app", lab, "Lab Chat", whole, focused = true, id = 1, label = "Chat"))
        assertTrue(v.foreign)
        assertFalse(PostDelete.lab(v))
    }
}
