package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Names and packages from the window stack, and no new hand-over for
 * ordinary one-app sends. Synthetic windows through the same reader and naming as PhoneHands. */
class SplitAppReview2Test {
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

    private val gmail = "com.google.android.gm"
    private val settings = "com.android.settings"
    private val more = AppNames.names(names.values.toList() + listOf(AppNames.Entry("Gmail", gmail, "$gmail.ConversationListActivityGmail"),
        AppNames.Entry("Settings", settings, "$settings.Settings"))) { if (it == lab) "Task Lab" else it }
    private fun readMore(event: Pair<String, String>?, vararg windows: RawWindow): ScreenView =
        ScreenReader.summarizeWindow(windows.toList(), 1000, 2000, more, { app ->
            AppNames.shown(more, app, event?.takeIf { it.first == app }?.second)
                ?: more.entries.firstOrNull { it.value.packageName == app }?.key ?: app
        }).let { checkNotNull(it.first) { "No view: " + it.second } }.view
    private fun final(v: ScreenView, button: String = "Send") = AgentGate.classify(v, emptyList(),
        Decision(Act.Tap(v.items.first { it.text == button && !it.overlay }.ref), button, Effect.COMMIT, kind = AgentGate.Kind.SEND)).let {
        if (it is AgentGate.Check.Review) "Review " + it.action.kind + " app=" + it.action.app else it::class.simpleName.orEmpty() }

    // Ordinary one-app screens with a same-package dialog or popup whose owner title is not a launcher name.
    @Test fun ordinaryOneAppScreensStayOrdinary() {
        val cases = mapOf(
            "Messages conversation titled by contact" to readMore(null, page(messages, "Sam Lee", "Sam Lee", true, whole)),
            "Messages SIM dialog over conversation" to readMore(null,
                page(messages, "Send with SIM 1?", "", true, middle, "dialog", 2), page(messages, "Sam Lee", "Sam Lee", false, whole)),
            "Gmail compose with attachment sheet" to readMore(null,
                page(gmail, "Attach file", "", false, listOf(0, 1400, 1000, 2000), "dialog", 2, "Drive"), page(gmail, "Compose", "Compose", true, whole)),
            "Settings dialog over a subpage" to readMore(null,
                page(settings, "Rename this phone?", "", true, middle, "dialog", 2, "Rename"), page(settings, "Device name", "Device name", false, whole)),
            "Settings subpage titled by its page" to readMore(null, page(settings, "Device name", "Device name", true, whole, button = "OK")))
        val foreign = cases.filterValues { it.foreign }.keys
        assertEquals(emptySet<String>(), foreign)
        assertEquals(messages to "Messages", cases.getValue("Messages SIM dialog over conversation").let { it.app to it.appName })
        assertEquals(gmail to "Gmail", cases.getValue("Gmail compose with attachment sheet").let { it.app to it.appName })
        assertEquals(settings to "Settings", cases.getValue("Settings dialog over a subpage").let { it.app to it.appName })
    }

    // A small same-package popup titled with the only launcher name,
    // merged over a page whose window title is not a launcher name, makes a one-icon app foreign, so its send hands over.
    @Test fun sameIconTipOverAPageTitledByItsContent() {
        val chat = RawWindow("app", messages, "Sam Lee", RawNode("FrameLayout", bounds = whole, children = listOf(
            RawNode("TextView", text = "Sam Lee", heading = true, bounds = listOf(60, 60, 900, 120)),
            RawNode("EditText", text = "Running late", hint = "Message", editable = true, bounds = listOf(60, 1800, 800, 1880)),
            RawNode("Button", text = "Send", clickable = true, bounds = listOf(820, 1800, 980, 1880)))), true, whole, id = 1)
        fun send(v: ScreenView) = AgentGate.classify(v, emptyList(),
            Decision(Act.Tap(v.items.single { it.text == "Send" && !it.overlay }.ref), "Send", Effect.COMMIT, kind = AgentGate.Kind.SEND)).let {
            if (it is AgentGate.Check.Review) "Review " + it.action.kind + " app=" + it.action.app else it::class.simpleName.orEmpty() }
        assertEquals("Review SEND app=Messages", send(readMore(null, chat)))
        val v = readMore(null, page(messages, "Tip", "Messages", false, listOf(600, 1500, 980, 1700), "dialog", 2, "Got it"), chat)
        assertEquals(messages to "Messages", v.app to v.appName)
        assertFalse(v.foreign)
        assertEquals("Review SEND app=Messages", send(v))
    }

    // With several icons in the package, a pop-up titled with one icon over a page without a launcher title stays foreign.
    @Test fun twoIconTipOverAPageTitledByItsContentStaysForeign() {
        val v = read(lab to mail, page(lab, "Chat: Ari Lane", "Lab Chat", false, listOf(600, 1500, 980, 1700), "dialog", 2),
            page(lab, "Mail: Jo Diaz", "Jo Diaz", true, whole))
        assertTrue(v.foreign)
    }

    // A focused untitled dialog of a two-icon package, with another package's window listed between it and its owner.
    @Test fun anInterveningWindowLeavesTheOwnerUnknown() {
        val v = read(lab to mail, page(lab, "Delete this chat?", "", true, listOf(100, 150, 900, 700), "dialog", 3, "Delete"),
            page(messages, "Messages: Sam", "Messages", false, listOf(0, 0, 1000, 990), "dialog", 2),
            page(lab, "Chat", "Lab Chat", false, listOf(0, 0, 1000, 990)))
        assertEquals(lab, v.app)
        assertTrue("named " + v.appName, v.foreign)
    }

    // During a transition the new, still untitled full-screen window is in front of the old one.
    @Test fun anUntitledNewWindowDoesNotBorrowTheOldIconOverAFreshEvent() {
        val v = read(lab to chat, page(lab, "Chat: Ari Lane", "", true, whole, "dialog", 2), page(lab, "Mail: Jo Diaz", "Lab Mail", false, whole))
        assertEquals(lab, v.app)
        assertEquals("Lab Chat", v.appName)
        assertFalse(v.foreign)
        assertEquals("Review SEND app=Lab Chat", final(v))
    }
}