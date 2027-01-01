package dev.airhand.phone

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.accessibility.AccessibilityEvent

/**
 * Lab only: the gap between an activity's state event and the time its window was added to the window list, as the
 * product records them (WindowAges, last activity event), and what the naming makes of the focused window with and
 * without those times. Package names, titles' emptiness and times only.
 */
internal class EventTimingProbe(private val instrumentation: Instrumentation, private val ui: UiAutomation,
                                private val report: Bundle, private val shell: (String) -> String, private val only: String?) {
    private val ages = WindowAges()
    @Volatile private var front: Triple<String, String, Long>? = null
    private val ctx = instrumentation.targetContext

    fun run() {
        val pm = ctx.packageManager
        ui.serviceInfo = ui.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED
        }
        ui.setOnAccessibilityEventListener { e ->
            val at = e.eventTime
            when (e.eventType) {
                AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                    if (e.windowChanges and AccessibilityEvent.WINDOWS_CHANGE_ADDED != 0) ages.added(e.windowId, at)
                    if (e.windowChanges and AccessibilityEvent.WINDOWS_CHANGE_REMOVED != 0) ages.removed(e.windowId)
                }
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                    val app = e.packageName?.toString()
                    val cls = e.className?.toString()
                    if (app != null && cls != null && app != ctx.packageName) {
                        val activity = runCatching { pm.getActivityInfo(ComponentName(app, cls), 0) }.getOrNull()
                        if (activity != null) front = Triple(app, activity.name, at)
                    }
                }
            }
        }
        try {
            val lab = "dev.airhand.lab"
            val apps = linkedMapOf(
                "Task Lab" to "$lab/.ListActivity", "Lab Chat" to "$lab/.ChatActivity", "Lab Mail" to "$lab/.MailActivity",
                "Lab Shop" to "$lab/.ShopActivity", "Lab Notes" to "$lab/.NotesActivity", "Lab Calendar" to "$lab/.CalendarActivity",
                "Messages" to launcher("com.google.android.apps.messaging"), "Contacts" to launcher("com.google.android.contacts"),
                "Clock" to launcher("com.google.android.deskclock"), "Settings" to launcher("com.android.settings"))
            val rows = mutableListOf<String>()
            for ((app, component) in apps) {
                if (only != null && app !in only.split(",")) continue
                val other = if (app == "Clock") apps.getValue("Settings") else apps.getValue("Clock")
                for (start in listOf("home", "other")) for (i in 0 until 10) {
                    val pkg = component.substringBefore('/')
                    if (i < 5) shell("am force-stop $pkg")
                    shell("input keyevent KEYCODE_HOME")
                    SystemClock.sleep(700)
                    if (start == "other") { shell("am start -n $other"); SystemClock.sleep(1_200) }
                    shell("am start -n $component")
                    SystemClock.sleep(2_000)
                    rows += row(app, start, i, if (i < 5) "cold" else "warm")
                }
            }
            if (only == null || "Clock-dialog" in only.split(",")) for (i in 0 until 5) rows += clockDialog(apps.getValue("Clock"), i)
            report.putString("rows", rows.joinToString(";"))
        } finally {
            ui.setOnAccessibilityEventListener(null)
            shell("input keyevent KEYCODE_HOME")
        }
    }

    /** Clock's Add alarm picker, a dialog window over Clock, then Back. Nothing is saved. */
    private fun clockDialog(component: String, i: Int): String {
        shell("am force-stop " + component.substringBefore('/'))
        shell("input keyevent KEYCODE_HOME")
        SystemClock.sleep(700)
        shell("am start -n $component")
        SystemClock.sleep(1_500)
        fun nodes(): List<android.view.accessibility.AccessibilityNodeInfo> {
            val out = mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
            fun walk(n: android.view.accessibility.AccessibilityNodeInfo?, depth: Int) {
                if (n == null || depth > 40) return
                out += n
                for (k in 0 until n.childCount) walk(n.getChild(k), depth + 1)
            }
            ui.windows.forEach { w -> runCatching { walk(w.root, 0) } }
            return out
        }
        fun click(match: Regex): Boolean = runCatching {
            val n = nodes().firstOrNull { match.matches(it.text?.toString().orEmpty()) || match.matches(it.contentDescription?.toString().orEmpty()) }
                ?: return false
            var target: android.view.accessibility.AccessibilityNodeInfo? = n
            while (target != null && !target.isClickable) target = target.parent
            target?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true
        }.getOrDefault(false)
        // A picker left open from earlier goes first, unsaved.
        repeat(3) {
            if (nodes().any { it.contentDescription?.toString() == "Switch to text input" || it.text?.toString() == "Switch to text input" }) {
                shell("input keyevent KEYCODE_BACK"); SystemClock.sleep(700)
            }
        }
        click(Regex("Alarms?", RegexOption.IGNORE_CASE))
        SystemClock.sleep(800)
        if (!click(Regex("Add alarm", RegexOption.IGNORE_CASE))) return "Clock-dialog|app|$i|warm|absent|" +
            LiveScreen(ctx.packageName).read(ui.windows, 1, 1).joinToString(",") { it.kind + ":" + it.app + ":" + it.title.take(20) + ":" + it.focused } +
            "|" + nodes().filter { it.isClickable }.joinToString(",") { (it.contentDescription ?: it.text ?: "").toString().take(20) }.take(120)
        SystemClock.sleep(2_000)
        val row = row("Clock-dialog", "app", i, "warm")
        shell("input keyevent KEYCODE_BACK")
        SystemClock.sleep(600)
        return row
    }

    private fun launcher(pkg: String) = shell("cmd package resolve-activity --brief -c android.intent.category.LAUNCHER $pkg").lines().last().trim()

    private fun launchers(): Map<String, AppNames.Entry> {
        val pm = ctx.packageManager
        val entries = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.packageName != ctx.packageName && !BlockedScreens.app(it.activityInfo.packageName) }
            .map { AppNames.Entry(it.loadLabel(pm).toString(), it.activityInfo.packageName, it.activityInfo.name) }
        return AppNames.names(entries, ::label)
    }

    private fun label(app: String) = runCatching {
        ctx.packageManager.let { it.getApplicationLabel(it.getApplicationInfo(app, 0)).toString() }
    }.getOrDefault(app)

    @Suppress("DEPRECATION")
    private fun row(app: String, start: String, i: Int, temp: String): String {
        val display = ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val m = DisplayMetrics().also { display.getRealMetrics(it) }
        val (w, h) = m.widthPixels to m.heightPixels
        val windows = LiveScreen(ctx.packageName).read(ui.windows, w, h)
        val focused = windows.firstOrNull { (it.kind == "app" || it.kind == "dialog") && it.focused && it.root != null }
        val event = front
        val names = launchers()
        fun shown(pkg: String): String {
            val activity = event?.takeIf { it.first == pkg }?.second
            AppNames.shown(names, pkg, activity)?.let { return it }
            names.entries.singleOrNull { it.value.packageName == pkg }?.takeIf { it.key != it.value.label.trim() }?.let { return it.key }
            return label(pkg)
        }
        val appeared = focused?.let { ages.at(it.id) }
        val gap = if (event != null && appeared != null && focused.app == event.first) event.third - appeared else null
        val old = ScreenReader.summarizeWindow(windows, w, h, names, ::shown).first?.view
        val new = ScreenReader.summarizeWindow(windows, w, h, names, ::shown,
            event = event?.let { it.first to it.third }, appeared = { ages.at(it.id) }).first?.view
        val icons = names.values.count { it.packageName == focused?.app }
        return listOf(app, start, i, temp, gap ?: "none", focused?.kind ?: "none", if (focused?.title.isNullOrBlank()) "untitled" else "titled",
            icons, event?.first == focused?.app, old?.appName, old?.foreign, new?.appName, new?.foreign).joinToString("|")
    }
}
