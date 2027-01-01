package dev.airhand.phone

import android.app.Instrumentation
import android.app.UiAutomation
import android.os.Bundle
import android.os.SystemClock

/**
 * Why one tap may not open a visible Messages conversation. On the signed-out lab, with no provider.
 * The list is opened and each way to reach one conversation is tried as a single Tap, as a step would:
 * the row, its name label, its picture. With [contact] "absent" the list shows the number instead of a name.
 * Reports outcome classes only (not clickable, refused and by which rule, unchanged, moved, opened), never screen text.
 */
internal class OneTapProbe(private val host: Instrumentation, private val automation: UiAutomation,
                           private val shell: (String) -> String, private val report: Bundle,
                           private val contact: String) {
    private val lines = mutableListOf<String>()
    private fun note(text: String) { android.util.Log.i("AirhandOneTap", text); lines += text }

    private val goal = if (contact == "present") "Open my conversation with Sam Carter in Messages"
        else "Open my conversation with 555-0142 in Messages"

    private fun digits(s: String) = s.filter(Char::isDigit)
    private fun names(item: ScreenItem) = if (contact == "present") item.text.contains("Sam Carter", true) ||
        item.rowInfo?.text?.contains("Sam Carter", true) == true
        else digits(item.text).endsWith("5550142") || digits(item.text).contains("5550142") ||
            item.rowInfo?.text?.let { digits(it).contains("5550142") } == true

    /** Fixed rule wording only. A reason that quotes the screen is reported by its class. */
    private fun rule(reason: String) = if (reason.contains("Sam", true) || digits(reason).length >= 3) "a rule quoting the screen"
        else reason.take(80)

    fun run() {
        try {
            DriverProbe(host, automation, shell, report).enableService()
            val service = checkNotNull(PhoneService.active) { "Airhand controls are off" }
            for (kind in listOf("row", "label", "picture")) attempt(service, kind)
            // Times only: what one quick look costs, the look an answer's check no longer takes first.
            val hands = PhoneHands(service, { true })
            list(hands)
            val times = (1..12).map { val t = SystemClock.uptimeMillis(); hands.quickLook(); SystemClock.uptimeMillis() - t }.sorted()
            note("quick look ms median ${times[6]} p90 ${times[10]}")
        } catch (e: Throwable) {
            note("FAULT: ${e.javaClass.simpleName} ${e.stackTrace.take(2).joinToString { "${it.fileName}:${it.lineNumber}" }}")
        } finally {
            shell("input keyevent KEYCODE_HOME")
            report.putString("onetap", lines.joinToString("\n"))
        }
    }

    private fun list(hands: PhoneHands): ScreenView? {
        // Each attempt starts from the list: Back from a conversation opened by the last attempt can leave Messages.
        shell("am force-stop ${UiFrame.MESSAGES}")
        shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p ${UiFrame.MESSAGES}")
        repeat(4) {
            SystemClock.sleep(1_200)
            val view = hands.observe() ?: return null
            if (view.app != UiFrame.MESSAGES) return view
            if (view.items.none { it.editable && it.role != "search" } ) return view
            shell("input keyevent KEYCODE_BACK")
        }
        return hands.observe()
    }

    private fun attempt(service: PhoneService, kind: String) {
        val hands = PhoneHands(service, { true })
        val view = list(hands) ?: return note("$kind: FAULT no screen")
        if (view.app != UiFrame.MESSAGES) return note("$kind: FAULT Messages not in front")
        val named = view.items.filter(::names)
        // Messages shows a contact's name only once it has linked the number; without it this checks the setup, not a tap.
        if (contact == "present" && named.isEmpty()) return note("$kind: FAULT contact name not shown")
        val row = named.firstOrNull { it.tappable && it.role == "row" } ?: named.firstOrNull { it.tappable }
        note("$kind: contact $contact, items naming it ${named.size}, tappable ${named.count { it.tappable }}, " +
            "roles ${named.map { it.role + if (it.tappable) "+tap" else "" }}")
        val inside = row?.area?.let { box -> view.items.filter { it !== row && it.area.size == 4 && box.size == 4 &&
            it.area[0] >= box[0] && it.area[2] <= box[2] && it.area[1] >= box[1] && it.area[3] <= box[3] } }.orEmpty()
        val target = when (kind) {
            "row" -> row
            "label" -> named.firstOrNull { it !== row } ?: inside.firstOrNull(::names)
            // The picture sits at the start of the row, left of the name.
            else -> inside.filter { !names(it) }.minByOrNull { it.area[0] }
                ?: view.items.filter { it.area.size == 4 && row != null && it.area[2] <= row.area[0] + 5 &&
                    it.area[1] < row.area[3] && it.area[3] > row.area[1] }.minByOrNull { it.area[0] }
        }
        if (target == null) return note("$kind: none on screen (the reader keeps it inside the row)")
        note("$kind: target role ${target.role} tappable ${target.tappable} inside row ${target in inside}")
        val decision = Decision(Act.Tap(target.ref), "Open the conversation")
        val apps = hands.apps()
        val permit = AccessWindow.agent(SystemClock::uptimeMillis) { true }
        val started = SystemClock.uptimeMillis()
        val done = AgentExecutor(hands, permit).execute(goal, view, apps, decision, listOf(goal))
        val ms = SystemClock.uptimeMillis() - started
        val outcome = when (done) {
            is Done.Changed -> "changed"
            is Done.Unchanged -> "unchanged"
            is Done.Refused -> "refused: ${rule(done.reason)}"
        }
        SystemClock.sleep(1_200)
        val after = hands.observe()
        val opened = after != null && after.app == UiFrame.MESSAGES && after.items.any { it.editable && it.role != "search" }
        note("$kind: $outcome in $ms ms, conversation open $opened")
    }
}