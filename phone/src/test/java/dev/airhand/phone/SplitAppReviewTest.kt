package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Ordinary single-app use with system windows, and names from the window stack. */
class SplitAppReviewTest {
    private val lab = "dev.airhand.lab"
    private val messages = "com.google.android.apps.messaging"
    private val youtube = "com.google.android.youtube"
    private val sdialer = "com.samsung.android.dialer"
    private val names = AppNames.names(listOf(
        AppNames.Entry("Lab Mail", lab, "$lab.MailActivity"), AppNames.Entry("Lab Chat", lab, "$lab.ChatActivity"),
        AppNames.Entry("Messages", messages, "$messages.ui.ConversationListActivity"),
        AppNames.Entry("YouTube", youtube, "$youtube.HomeActivity"),
        AppNames.Entry("Phone", sdialer, "com.android.dialer.DialtactsActivity"),
        AppNames.Entry("Contacts", sdialer, "com.android.contacts.activities.PeopleActivity"),
    )) { if (it == lab) "Task Lab" else it }
    private val whole = listOf(0, 0, 1000, 2000)

    private fun chat(focused: Boolean = true, box: List<Int> = whole) = RawWindow("app", messages, "Messages", RawNode("FrameLayout", bounds = box,
        children = listOf(RawNode("TextView", text = "Sam Lee", heading = true, bounds = listOf(60, 60, 900, 120)),
            RawNode("EditText", text = "Running late", hint = "Message", editable = true, bounds = listOf(60, 1800, 800, 1880)),
            RawNode("Button", text = "Send", clickable = true, bounds = listOf(820, 1800, 980, 1880)))), focused, box, id = 1)
    private fun win(kind: String, app: String, title: String, box: List<Int>, focused: Boolean = false, root: Boolean = true, id: Int = 9,
                    label: String = "x", button: String = "") =
        RawWindow(kind, app, title, if (!root) null else RawNode("FrameLayout", bounds = box, children = listOfNotNull(
            RawNode("TextView", text = label, bounds = listOf(box[0] + 10, box[1] + 10, box[2] - 10, box[1] + 50)),
            button.takeIf { it.isNotEmpty() }?.let { RawNode("Button", text = it, clickable = true,
                bounds = listOf(box[0] + 10, box[3] - 60, box[2] - 10, box[3] - 10)) })), focused, box, id = id)
    private fun read(event: Pair<String, String>?, vararg windows: RawWindow): ScreenView =
        ScreenReader.summarizeWindow(windows.toList(), 1000, 2000, names, { app ->
            AppNames.shown(names, app, event?.takeIf { it.first == app }?.second) ?: names.entries.firstOrNull { it.value.packageName == app }?.key ?: app
        }).let { checkNotNull(it.first) { "No view: " + it.second } }.view
    private fun send(v: ScreenView): String {
        val tap = Act.Tap(v.items.single { it.text == "Send" && !it.overlay }.ref)
        val c = AgentGate.classify(v, emptyList(), Decision(tap, "Send", Effect.COMMIT, kind = AgentGate.Kind.SEND))
        return (if (c is AgentGate.Check.Review) "Review " + c.action.kind + " app=" + c.action.app else c::class.simpleName.orEmpty()) +
            " foreign=" + v.foreign
    }
    private val ordinary = "Review SEND app=Messages foreign=false"

    @Test fun systemWindowsLeaveAnOrdinarySendAlone() {
        val cases = listOf(
            "keyboard" to listOf(win("keyboard", "com.google.android.inputmethod.latin", "", listOf(0, 1300, 1000, 2000), root = false), chat()),
            "Airhand overlay" to listOf(win("overlay", "dev.airhand.phone", "", listOf(800, 900, 1000, 1100)), chat()),
            "status and nav bars" to listOf(win("system", "com.android.systemui", "", listOf(0, 0, 1000, 60), root = false),
                win("system", "com.android.systemui", "", listOf(0, 1940, 1000, 2000), root = false), chat()),
            "toast" to listOf(win("system", "com.android.systemui", "", listOf(200, 1600, 800, 1700), label = "Message saved"), chat()),
            "edge panel" to listOf(win("system", "com.samsung.android.app.cocktailbarservice", "Edge panel", listOf(900, 500, 1000, 900)), chat()),
            "notification shade" to listOf(win("system", "com.android.systemui", "Notification shade", whole, focused = true), chat(focused = false)),
            "fold cover, compat scaled" to listOf(chat(box = listOf(100, 200, 900, 1800))))
        val wrong = cases.mapNotNull { (name, windows) -> send(read(messages to "$messages.ui.ConversationListActivity", *windows.toTypedArray()))
            .takeIf { it != ordinary }?.let { "$name: $it" } }
        assertEquals(emptyList<String>(), wrong)
    }

    // Picture-in-picture video over Messages. Records the reading.
    @Test fun pictureInPictureOverMessages() {
        val pip = win("dialog", youtube, "YouTube", listOf(560, 1300, 980, 1540), label = "Video", button = "Pause")
        println("PROBE|pip|" + send(read(null, pip, chat())))
        println("PROBE|pip without tree|" + send(read(null, win("dialog", youtube, "", listOf(560, 1300, 980, 1540), root = false), chat())))
    }

    // A window that has not drawn its tree yet (a launch in progress) in front of the focused app. PhoneHands reads
    // again once when treelessInFront says so; a window still without a tree then makes the stack unidentified.
    @Test fun transientUntreedWindow() {
        val untreed = listOf(win("dialog", messages, "", whole, root = false), win("dialog", "", "", whole, root = false),
            win("dialog", youtube, "", listOf(560, 1300, 980, 1540), root = false))
        for (w in untreed) {
            assertTrue(ScreenReader.treelessInFront(listOf(w, chat())))
            assertTrue(read(null, w, chat()).foreign)
            // Once drawn, a same-app window is ordinary again.
        }
        assertEquals(ordinary, send(read(null, chat())))
        // Behind the focused app, or not an application window: no re-read.
        for (windows in listOf(listOf(chat(), win("dialog", messages, "", whole, root = false)),
                listOf(win("keyboard", "com.google.android.inputmethod.latin", "", listOf(0, 1300, 1000, 2000), root = false), chat()),
                listOf(win("system", "com.android.systemui", "", listOf(0, 0, 1000, 60), root = false), chat()), listOf(chat())))
            assertFalse(windows.map { it.kind }.toString(), ScreenReader.treelessInFront(windows))
    }

    // A dialog over an untitled window of a package with one icon keeps the event's name and stays one app.
    @Test fun singleIconOwnerWithoutATitleUsesTheEvent() {
        val dialog = win("dialog", messages, "", listOf(250, 700, 850, 1300), id = 3, label = "Delete conversation?", button = "Delete")
        val owner = win("app", messages, "Conversation", whole, focused = true, id = 1, label = "Sam Lee")
        val v = read(messages to "$messages.ui.ConversationListActivity", dialog, owner)
        assertEquals(messages to "Messages", v.app to v.appName)
        assertFalse(v.foreign)
    }

    // Only the nearest overlapping window can own the dialog: a titled window further back is never borrowed.
    @Test fun aTitledWindowFurtherBackIsNotTheOwner() {
        val dialog = win("dialog", lab, "", listOf(250, 700, 850, 1300), id = 3, label = "Delete?", button = "Delete")
        val v = read(lab to "$lab.MailActivity", dialog, win("dialog", lab, "Lab Chat", listOf(150, 400, 950, 1500), id = 2),
            win("app", lab, "Lab Mail", whole, focused = true, id = 1))
        assertEquals("Lab Chat", v.appName)
        assertFalse(v.foreign)
    }

    // A same-package bubble titled with the same icon stays one app.
    @Test fun sameIconBubbleIsOrdinary() {
        val bubble = win("dialog", messages, "Messages", listOf(600, 300, 980, 700), label = "Bubble: Bo")
        assertEquals(ordinary, send(read(null, bubble, chat())))
    }

    // A pop-up view of a second icon whose window title is not a launcher name, with its own untitled dialog,
    // over the other icon's focused full screen: the nearest titled window behind is the wrong icon.
    @Test fun untitledPopupViewDialogBorrowsTheFullScreenIcon() {
        val results = mutableListOf<String>()
        for ((app, owner, base) in listOf(Triple(lab, "Task Lab", "Lab Mail"), Triple(sdialer, "Contact details", "Phone"))) {
            val dialog = win("dialog", app, "", listOf(250, 700, 850, 1300), id = 3, label = "Delete contact?", button = "Delete")
            val popupView = win("dialog", app, owner, listOf(150, 400, 950, 1500), id = 2, label = "Ari Lane")
            val full = win("app", app, base, whole, focused = true, id = 1, label = "Main")
            val v = read(null, dialog, popupView, full)
            println("PROBE|popup view dialog|" + app + "|" + v.appName + "|foreign=" + v.foreign + "|lab=" + PostDelete.lab(v))
            if (!v.foreign && v.appName == base) results += "$app dialog of the pop-up view read as $base"
        }
        assertEquals(emptyList<String>(), results)
    }
}
