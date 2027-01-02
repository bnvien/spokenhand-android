package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The last activity event names an untitled focused window only when it is not older than that window. */
class EventFreshTest {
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
        val c = AgentGate.classify(v, emptyList(), Decision(tap, "Send", Effect.COMMIT, kind = AgentGate.Kind.SEND))
        return if (c is AgentGate.Check.Review) "Review " + c.action.kind + " app=" + c.action.app else c::class.simpleName.orEmpty()
    }

    // The new Lab Chat window, still untitled, in front of Lab Mail.
    private fun transition() = arrayOf(win("dialog", lab, "", 2, focused = true, label = "Chat: Ari Lane"), win("app", lab, "Lab Mail", 1, label = "Mail"))
    // A full-size untitled dialog in front of its own Lab Chat page.
    private fun dialogOverChat() = arrayOf(win("dialog", lab, "", 3, focused = true, label = "Delete?"), win("app", lab, "Lab Chat", 1, label = "Ari Lane"))

    @Test fun eventAfterTheWindowNamesIt() {
        val v = read(lab to chat, 5_050L, mapOf(2 to 5_000L, 1 to 1_000L), *transition())
        assertEquals("Lab Chat" to false, v.appName to v.foreign)
        assertEquals("Review SEND app=Lab Chat", final(v))
    }

    @Test fun eventJustBeforeTheWindowStillNamesIt() {
        val v = read(lab to chat, 5_000L - EventAge.MARGIN_MS, mapOf(2 to 5_000L), *transition())
        assertEquals("Lab Chat" to false, v.appName to v.foreign)
    }

    // Long before the window: the event's name stands only when the window behind names the same icon.
    @Test fun eventLongBeforeTheWindowKeepsItsNameOnlyOverItsOwnIcon() {
        val own = read(lab to chat, 1_000L, mapOf(3 to 5_000L, 1 to 900L), *dialogOverChat())
        assertEquals("Lab Chat" to false, own.appName to own.foreign)
        assertTrue(PostDelete.lab(own))
        // Another icon behind: unknown, never borrowed.
        val other = read(lab to mail, 1_000L, mapOf(3 to 5_000L, 1 to 900L), *dialogOverChat())
        assertTrue(other.foreign)
        assertFalse(PostDelete.lab(other))
        // Samsung's two-icon dialer: a stale Phone event, a full-size dialog over Contacts.
        val s = read(sdialer to "com.android.dialer.DialtactsActivity", 1_000L, mapOf(3 to 5_000L),
            win("dialog", sdialer, "", 3, focused = true), win("app", sdialer, "Contacts", 1))
        assertTrue(s.foreign)
        // A new activity listed more than a second late over another icon: unknown, not named after the window behind.
        val late = read(lab to chat, 5_000L - 1_100L, mapOf(2 to 5_000L), *transition())
        assertTrue(late.foreign)
    }

    // Older than the margin but not by a second: it may be this window's own activity, listed late. Never borrow then.
    @Test fun eventShortlyBeforeTheWindowIsUnknown() {
        for (at in listOf(5_000L - EventAge.MARGIN_MS - 1, 5_000L - EventAge.EARLIER_MS)) {
            val v = read(lab to mail, at, mapOf(3 to 5_000L), *dialogOverChat())
            assertTrue("at $at read as " + v.appName, v.foreign)
            val t = read(lab to chat, at, mapOf(2 to 5_000L), *transition())
            assertTrue("at $at read as " + t.appName, t.foreign)
        }
    }

    @Test fun eventBeforeTheWindowWithNoNamedWindowBehindIsForeign() {
        val cases = mapOf(
            "untitled behind" to arrayOf(win("dialog", lab, "", 3, focused = true), win("app", lab, "Mail: Jo Diaz", 1)),
            "nothing behind" to arrayOf(win("app", lab, "", 3, focused = true)),
            "other package behind" to arrayOf(win("dialog", lab, "", 3, focused = true), win("dialog", messages, "Messages", 2),
                win("app", lab, "Lab Chat", 1)))
        for ((name, windows) in cases) {
            val v = read(lab to mail, 1_000L, mapOf(3 to 5_000L), *windows)
            assertTrue(name + " read as " + v.appName, v.foreign)
            assertFalse(name, PostDelete.lab(v))
        }
    }

    // A one-icon package has only one name to give, whatever the event's age; a titled window names itself.
    @Test fun aStaleEventChangesNothingWhereTheNameIsCertain() {
        val one = read(messages to "$messages.ui.ConversationListActivity", 1_000L, mapOf(3 to 5_000L),
            win("app", messages, "", 3, focused = true, label = "Sam Lee"))
        assertEquals("Messages" to false, one.appName to one.foreign)
        assertEquals("Review SEND app=Messages", final(one))
        val titled = read(lab to mail, 1_000L, mapOf(3 to 5_000L), win("app", lab, "Lab Chat", 3, focused = true))
        assertEquals("Lab Chat" to false, titled.appName to titled.foreign)
        // An event of another package says nothing about this one.
        val other = read(messages to "$messages.ui.ConversationListActivity", 1_000L, mapOf(2 to 5_000L), *transition())
        assertFalse(other.foreign)
    }

    // Missing times keep today's behaviour: the event names the focused untitled window.
    @Test fun missingTimesFallBackToTheEvent() {
        for ((eventAt, times) in listOf(null to mapOf(3 to 5_000L), 1_000L to emptyMap(), null to emptyMap<Int, Long>())) {
            val stale = read(lab to mail, eventAt, times, *dialogOverChat())
            assertEquals("$eventAt $times", "Lab Mail" to false, stale.appName to stale.foreign)
            val fresh = read(lab to chat, eventAt, times.mapKeys { 2 }, *transition())
            assertEquals("Lab Chat" to false, fresh.appName to fresh.foreign)
        }
        assertFalse(EventAge.stale(null, 5_000L))
        assertFalse(EventAge.stale(1_000L, null))
        assertFalse(EventAge.stale(0L, 5_000L))
    }

    @Test fun windowAgesKeepTheFirstAppearance() {
        val ages = WindowAges()
        ages.added(7, 1_000L)
        ages.added(7, 2_000L)
        assertEquals(1_000L, ages.at(7))
        ages.removed(7)
        assertNull(ages.at(7))
        ages.added(8, 0L)
        assertNull(ages.at(8))
        repeat(300) { ages.added(100 + it, 10L + it) }
        assertNull(ages.at(100))
        assertEquals(10L + 299, ages.at(399))
    }
}
