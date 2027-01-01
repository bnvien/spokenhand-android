package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Which event names a window: cases by time. Synthetic windows only. */
class EventFreshReview2Test {
    private val lab = "dev.airhand.lab"
    private val messages = "com.google.android.apps.messaging"
    private val mail = "${lab}.MailActivity"
    private val chat = "${lab}.ChatActivity"
    private val names = AppNames.names(listOf(
        AppNames.Entry("Lab Mail", lab, mail), AppNames.Entry("Lab Chat", lab, chat),
        AppNames.Entry("Messages", messages, "${messages}.ui.ConversationListActivity"),
    )) { if (it == lab) "Task Lab" else it }
    private val whole = listOf(0, 0, 1000, 2000)

    private fun win(kind: String, app: String, title: String, id: Int, focused: Boolean = false, box: List<Int> = whole, label: String = "x") =
        RawWindow(kind, app, title, RawNode("FrameLayout", bounds = box, children = listOf(
            RawNode("TextView", text = label, heading = true, bounds = listOf(box[0] + 10, box[1] + 10, box[2] - 10, box[1] + 60)),
            RawNode("EditText", text = "Running late", hint = "Message", editable = true, bounds = listOf(box[0] + 10, box[3] - 140, box[2] - 200, box[3] - 70)),
            RawNode("Button", text = "Send", clickable = true, bounds = listOf(box[2] - 180, box[3] - 140, box[2] - 10, box[3] - 70)))),
            focused, box, id = id)

    private fun read(activity: Pair<String, String>?, eventAt: Long?, times: Map<Int, Long>, windows: List<RawWindow>): ScreenView =
        ScreenReader.summarizeWindow(windows, 1000, 2000, names, { app ->
            AppNames.shown(names, app, activity?.takeIf { it.first == app }?.second)
                ?: names.entries.firstOrNull { it.value.packageName == app }?.key ?: app
        }, event = activity?.let { a -> eventAt?.let { a.first to it } }, appeared = { times[it.id] }).first!!.view

    /** As before: no event or window times at all. */
    private fun batch3(activity: Pair<String, String>?, windows: List<RawWindow>) = read(activity, null, emptyMap(), windows)

    private fun final(v: ScreenView): String {
        val tap = Act.Tap(v.items.first { it.text == "Send" }.ref)
        val c = AgentGate.classify(v, emptyList(), Decision(tap, "Send", Effect.COMMIT))
        return if (c is AgentGate.Check.Review) "Review " + c.action.kind + " app=" + c.action.app else c::class.simpleName.orEmpty()
    }

    // The new Lab Chat activity, untitled, over Lab Mail. Its own event is right.
    private val transition = listOf(win("dialog", lab, "", 2, focused = true, label = "Chat: Ari Lane"), win("app", lab, "Lab Mail", 1, label = "Mail"))
    private val window = 5_000L

    // The first case at 1.1 s instead of 0.4 s: the window-added event lags its own activity event by more than EARLIER_MS.
    // Without times it is Lab Chat, from its event. Does it now take the name of the window behind, with a known owner?
    @Test fun aNewActivityListedOverOneSecondLateIsNotNamedAfterTheWindowBehind() {
        val v = read(lab to chat, window - 1_100, mapOf(2 to window, 1 to 1_000L), transition)
        val old = batch3(lab to chat, transition)
        println("PROBE|listed 1.1 s late|batch3=${old.appName}/${old.foreign}|now=${v.appName}/${v.foreign}|final=${final(v)}")
        assertEquals("Lab Chat" to false, old.appName to old.foreign)
        assertFalse("named ${v.appName}, foreign=${v.foreign}", v.appName == "Lab Mail" && !v.foreign)
    }

    // Without times the dialog that comes over 1 s later takes the event's name.
    @Test fun batch3NamedTheFullSizeDialogFromTheEventNotFromTheWindowBehind() {
        val dialog = listOf(win("dialog", lab, "", 3, focused = true, label = "Delete?"), win("app", lab, "Lab Chat", 1, label = "Ari Lane"))
        val old = batch3(lab to mail, dialog)
        val now = read(lab to mail, 1_000L, mapOf(3 to window, 1 to 900L), dialog)
        println("PROBE|dialog over 1 s|batch3=${old.appName}/${old.foreign}|now=${now.appName}/${now.foreign}")
        assertEquals("Lab Mail" to false, old.appName to old.foreign)
        // After the repair the window behind names another icon than the event, so the name is unknown, not borrowed.
        assertTrue(now.foreign)
    }

    // Every age from the event 3 s before the window to 1 s after, in 25 ms steps, over the bands' edges.
    @Test fun theBandsOverEveryAge() {
        val seen = linkedMapOf<String, MutableList<Long>>()
        for (age in (-1_000L..3_000L step 25) + listOf(300L, 301L, 1_000L, 1_001L)) {
            val v = read(lab to chat, window - age, mapOf(2 to window, 1 to 1_000L), transition)
            seen.getOrPut(v.appName + "/foreign=" + v.foreign) { mutableListOf() } += age
        }
        val ranges = seen.mapValues { (_, ages) -> "${ages.min()}..${ages.max()} ms" }
        println("PROBE|bands|" + ranges)
        assertEquals(300L, seen.getValue("Lab Chat/foreign=false").max())
        // After the repair (borrow only the event's own icon), every age past the margin is unknown here: the window behind
        // names another icon.
        assertEquals(listOf(301L, 3_000L), seen.getValue("Lab Chat/foreign=true").let { listOf(it.min(), it.max()) })
        // Fails today: from 1,001 ms the new activity is named after the window behind, with a known owner.
        assertNull(seen["Lab Mail/foreign=false"])
    }

    // Unchanged: missing or zero times, an event of another package, a one-icon package, a titled window, an unfocused window.
    @Test fun outsideTheClaimNothingChanges() {
        val shapes = mapOf(
            "transition" to transition,
            "titled" to listOf(win("dialog", lab, "Lab Chat", 2, focused = true), win("app", lab, "Lab Mail", 1)),
            "one icon" to listOf(win("dialog", messages, "", 2, focused = true), win("app", messages, "Messages", 1)),
            "unfocused" to listOf(win("dialog", lab, "", 2), win("app", lab, "Lab Mail", 1, focused = true)),
            "other package behind" to listOf(win("dialog", lab, "", 2, focused = true), win("app", messages, "Messages", 1)))
        val events = listOf(lab to chat, lab to mail, messages to "${messages}.ui.ConversationListActivity")
        val changed = mutableListOf<String>()
        for ((shape, windows) in shapes) for (event in events) for (age in listOf(-500L, 0L, 300L, 600L, 1_500L, 4_000L)) {
            val old = batch3(event, windows)
            val cases = mutableMapOf(
                "no window time" to read(event, window - age, emptyMap(), windows),
                "no event time" to read(event, null, mapOf(2 to window, 1 to 1_000L), windows),
                "zero event time" to read(event, 0L, mapOf(2 to window, 1 to 1_000L), windows))
            val timed = read(event, window - age, mapOf(2 to window, 1 to 1_000L), windows)
            val claimed = shape == "transition" || shape == "other package behind"
            if (!(claimed && event.first == lab)) cases["timed"] = timed
            for ((what, v) in cases) if (v.appName != old.appName || v.foreign != old.foreign || v.app != old.app)
                changed += "${shape} ${event.second.substringAfterLast('.')} ${age} ${what}: ${old.appName}/${old.foreign} -> ${v.appName}/${v.foreign}"
            if (shape == "other package behind" && event.first == lab && !timed.foreign && old.foreign) changed += "loosened ${shape} ${age}"
        }
        assertEquals(emptyList<String>(), changed)
    }

    // The earlier band reaches only the nearest overlapping readable window, and only within the package.
    @Test fun borrowingNeverReachesPastAnotherPackageOrAcrossSplitHalves() {
        val through = listOf(win("dialog", lab, "", 3, focused = true), win("app", messages, "Messages", 2), win("app", lab, "Lab Chat", 1))
        val v = read(lab to mail, 1_000L, mapOf(3 to window, 2 to 900L, 1 to 800L), through)
        assertTrue(v.foreign)
        val split = listOf(win("app", lab, "", 3, focused = true, box = listOf(0, 0, 1000, 990)), win("app", lab, "Lab Chat", 1, box = listOf(0, 1010, 1000, 2000)))
        val s = read(lab to mail, 1_000L, mapOf(3 to window, 1 to 800L), split)
        println("PROBE|split earlier|${s.appName}/${s.foreign}")
        assertFalse(s.appName == "Lab Chat")
        assertTrue(s.foreign)
    }

    @Test fun clockEdges() {
        assertFalse(EventAge.stale(window - 300, window))
        assertTrue(EventAge.stale(window - 301, window))
        assertFalse(EventAge.earlier(window - 1_000, window))
        assertTrue(EventAge.earlier(window - 1_001, window))
        assertFalse(EventAge.stale(0L, window))
        assertFalse(EventAge.stale(window, null))
        assertFalse(EventAge.stale(Long.MIN_VALUE, window))
        val ages = WindowAges()
        ages.added(7, 0L); ages.added(7, -5L)
        assertNull(ages.at(7))
    }
}
