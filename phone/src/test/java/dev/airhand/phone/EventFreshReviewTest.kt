package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Which event names a window: is naming only ever stricter? Synthetic windows only. */
class EventFreshReviewTest {
    private val lab = "dev.airhand.lab"
    private val messages = "com.google.android.apps.messaging"
    private val sdialer = "com.samsung.android.dialer"
    private val mail = "$lab.MailActivity"
    private val chat = "$lab.ChatActivity"
    private val names = AppNames.names(listOf(
        AppNames.Entry("Lab Mail", lab, mail), AppNames.Entry("Lab Chat", lab, chat),
        AppNames.Entry("Messages", messages, "$messages.ui.ConversationListActivity"),
        AppNames.Entry("Phone", sdialer, "com.android.dialer.DialtactsActivity"),
        AppNames.Entry("Contacts", sdialer, "com.android.contacts.activities.PeopleActivity"),
    )) { if (it == lab) "Task Lab" else it }
    private val whole = listOf(0, 0, 1000, 2000)

    private fun win(kind: String, app: String, title: String, id: Int, focused: Boolean = false, box: List<Int> = whole, label: String = "x") =
        RawWindow(kind, app, title, RawNode("FrameLayout", bounds = box, children = listOf(
            RawNode("TextView", text = label, heading = true, bounds = listOf(box[0] + 10, box[1] + 10, box[2] - 10, box[1] + 60)),
            RawNode("EditText", text = "Running late", hint = "Message", editable = true, bounds = listOf(box[0] + 10, box[3] - 140, box[2] - 200, box[3] - 70)),
            RawNode("Button", text = "Send", clickable = true, bounds = listOf(box[2] - 180, box[3] - 140, box[2] - 10, box[3] - 70)))),
            focused, box, id = id)

    /** [activity] is the last activity event's class, at [eventAt]; [times] gives each window id's first appearance. */
    private fun read(activity: Pair<String, String>?, eventAt: Long?, times: Map<Int, Long>, vararg windows: RawWindow): ScreenView =
        ScreenReader.summarizeWindow(windows.toList(), 1000, 2000, names, { app ->
            AppNames.shown(names, app, activity?.takeIf { it.first == app }?.second)
                ?: names.entries.firstOrNull { it.value.packageName == app }?.key ?: app
        }, event = activity?.let { a -> eventAt?.let { a.first to it } }, appeared = { times[it.id] }).first!!.view

    private fun final(v: ScreenView): String {
        val tap = Act.Tap(v.items.first { it.text == "Send" }.ref)
        val c = AgentGate.classify(v, emptyList(), Decision(tap, "Send", Effect.COMMIT))
        return if (c is AgentGate.Check.Review) "Review " + c.action.kind + " app=" + c.action.app else c::class.simpleName.orEmpty()
    }

    // The new Lab Chat window, still untitled, in front of Lab Mail.
    private fun transition() = arrayOf(win("dialog", lab, "", 2, focused = true, label = "Chat: Ari Lane"), win("app", lab, "Lab Mail", 1, label = "Mail"))
    // A full-size untitled dialog in front of its own Lab Chat page.
    private fun dialogOverChat() = arrayOf(win("dialog", lab, "", 3, focused = true, label = "Delete?"), win("app", lab, "Lab Chat", 1, label = "Ari Lane"))


    private fun baseline(activity: Pair<String, String>?, vararg windows: RawWindow) = read(activity, null, emptyMap(), *windows)

    // A new Lab Chat activity in front of Lab Mail. Its own event is right, but the window-added event was handled more
    // than the margin later (the windows-changed event lagged). Today the window is Lab Chat; it must not become
    // Lab Mail with a known owner.
    @Test fun aLateWindowAddedEventDoesNotNameTheNewActivityAfterThePreviousOne() {
        val v = read(lab to chat, 5_000L - EventAge.MARGIN_MS - 100, mapOf(2 to 5_000L, 1 to 1_000L), *transition())
        assertEquals("Lab Chat" to false, baseline(lab to chat, *transition()).let { it.appName to it.foreign })
        assertFalse("named ${v.appName}, foreign=${v.foreign}, final=${final(v)}", v.appName == "Lab Mail" && !v.foreign)
    }

    // The same shape with a genuinely stale Mail event: the window behind is the previous activity, a different icon.
    // Unchanged from today (Lab Mail), recorded here as the limit of borrowing from a full-size window behind.
    @Test fun aNewActivityWithALostEventIsNamedAfterTheWindowBehind() {
        val v = read(lab to mail, 1_000L, mapOf(2 to 5_000L, 1 to 900L), *transition())
        val today = baseline(lab to mail, *transition())
        println("PROBE|lost event|today=${today.appName}/${today.foreign}|now=${v.appName}/${v.foreign}")
        assertEquals(today.appName to today.foreign, v.appName to v.foreign)
    }

    // Over many shapes, a known event time never turns a foreign reading into a known one, and the package is kept.
    @Test fun aKnownTimeNeverLoosensForeignOrChangesThePackage() {
        val shapes = mapOf(
            "transition" to transition(), "dialog over chat" to dialogOverChat(),
            "smaller dialog" to arrayOf(win("dialog", lab, "", 3, focused = true, box = listOf(100, 500, 900, 1500)), win("app", lab, "Lab Chat", 1)),
            "unfocused untitled" to arrayOf(win("dialog", lab, "", 3), win("app", lab, "Lab Chat", 1, focused = true)),
            "other package between" to arrayOf(win("dialog", lab, "", 3, focused = true), win("dialog", messages, "Messages", 2), win("app", lab, "Lab Chat", 1)),
            "alone" to arrayOf(win("app", lab, "", 3, focused = true)),
            "samsung" to arrayOf(win("dialog", sdialer, "", 3, focused = true), win("app", sdialer, "Contacts", 1)))
        val events = listOf(lab to mail, lab to chat, sdialer to "com.android.dialer.DialtactsActivity", messages to "$messages.ui.ConversationListActivity")
        val loosened = mutableListOf<String>()
        val renamed = mutableListOf<String>()
        for ((shape, windows) in shapes) for (event in events) for (at in listOf(1_000L, 4_800L, 5_000L, 6_000L)) {
            val times = windows.associate { it.id to (if (it.id == 1) 500L else 5_000L) }
            val today = baseline(event, *windows)
            val now = read(event, at, times, *windows)
            if (today.foreign && !now.foreign) loosened += "$shape ${event.second} @$at"
            if (now.app != today.app) loosened += "$shape package ${today.app} -> ${now.app}"
            if (!now.foreign && !today.foreign && now.appName != today.appName) renamed += "$shape ${event.second.substringAfterLast('.')} @$at: ${today.appName} -> ${now.appName}"
        }
        println("PROBE|renamed|" + renamed.distinct())
        assertEquals(emptyList<String>(), loosened)
    }

    // An id used again after its window was removed gets the new time; one never removed keeps the first time, which
    // only makes the window look older (today's behaviour).
    @Test fun windowAgesAndReusedIds() {
        val ages = WindowAges()
        ages.added(5, 1_000L); ages.removed(5); ages.added(5, 9_000L)
        assertEquals(9_000L, ages.at(5))
        ages.added(6, 1_000L); ages.added(6, 9_000L)
        assertEquals(1_000L, ages.at(6))
        repeat(10_000) { ages.added(1_000 + it, 20_000L + it) }
        assertEquals((1_000 + 10_000 - 256 until 1_000 + 10_000).count { ages.at(it) != null }, 256)
        assertNull(ages.at(1_000 + 10_000 - 257))
    }
}
