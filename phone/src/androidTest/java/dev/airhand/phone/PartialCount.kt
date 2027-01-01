package dev.airhand.phone

import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Lab only, through the real accessibility service: how often Android leaves part of a window out. Reports counts
 * only, never text: nodes, children missing on the first read, children still missing after one more read, and
 * whether the view Airhand builds is partial, crowded or private. For a private page it also reports how many of the
 * page's own words reach the model's context, which must be none.
 */
internal class PartialCount(private val report: Bundle, private val shell: (String) -> String, private val open: String?) {
    fun run() {
        // The instrumented process is new, so bind the service to it again, as DriverProbe does.
        val name = "dev.airhand.phone.testbed/dev.airhand.phone.PhoneService"
        shell("settings put secure enabled_accessibility_services dev.airhand/.ControlService")
        SystemClock.sleep(300)
        shell("settings put secure enabled_accessibility_services $name")
        shell("settings put secure accessibility_enabled 1")
        val until = SystemClock.uptimeMillis() + 10_000
        var service = PhoneService.active
        while (service == null && SystemClock.uptimeMillis() < until) { SystemClock.sleep(100); service = PhoneService.active }
        checkNotNull(service) { "Airhand controls are off" }
        if (open != null) {
            shell(open)
            // Right after opening, as Airhand's first read after an app switch, then once settled.
            SystemClock.sleep(350)
            measure(service, "open_")
            SystemClock.sleep(3_000)
        }
        measure(service, "settled_")
    }

    private fun measure(service: PhoneService, at: String) {
        var nodes = 0
        var first = 0
        var still = 0
        val words = HashSet<String>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            nodes++
            listOfNotNull(n.text, n.contentDescription, n.hintText).map { it.toString().trim() }
                .filter { it.length >= 4 }.forEach { words += it }
            if (depth > 45 || nodes > 2500) return
            for (i in 0 until n.childCount) {
                var child = n.getChild(i)
                if (child == null) {
                    first++
                    child = n.getChild(i)
                    if (child == null) still++
                }
                child?.let { walk(it, depth + 1) }
            }
        }
        val windows = service.windows
        val own = service.packageName
        for (w in windows) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION && w.type != AccessibilityWindowInfo.TYPE_SYSTEM) continue
            val root = w.root ?: continue
            if (root.packageName?.toString() == own) continue
            walk(root, 0)
        }
        val bounds = service.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val (w, h) = bounds.width() to bounds.height()
        val read = LiveScreen(own).read(windows, w, h)
        val (summary, reason) = ScreenReader.summarize(read, w, h, { it }, 1)
        val unread = read.count { (it.kind == "app" || it.kind == "dialog") && it.root?.holdsUnread == true }
        val view = summary?.view ?: if (reason == Private.PASSWORD || reason == Private.UNPLACED)
            PrivateScreens.view(read.firstOrNull { it.root != null && it.kind == "app" }?.app.orEmpty(), "App", 1, reason == Private.UNPLACED) else null
        val context = view?.let { LineWire.opening("Read this page", "2026-12-16T20:00:00-08:00", it, emptyList(), emptyList()) }.orEmpty()
        val leaked = words.count { it !in PrivateScreens.NOTE && it !in PrivateScreens.UNPLACED_NOTE && it in context && (reason == Private.PASSWORD || reason == Private.UNPLACED) }
        report.putString(at + "nodes", nodes.toString())
        report.putString(at + "missing_first", first.toString())
        report.putString(at + "missing_after_retry", still.toString())
        report.putString(at + "unread_windows", unread.toString())
        report.putString(at + "partial", (summary?.view?.partial == true).toString())
        report.putString(at + "crowded", ((summary?.view?.items?.size ?: 0) >= 120).toString())
        report.putString(at + "items", (summary?.view?.items?.size ?: 0).toString())
        report.putString(at + "reason", reason?.name ?: "none")
        report.putString(at + "private_view", (view?.let(PrivateScreens::told) == true).toString())
        report.putString(at + "leaked_words", leaked.toString())
        words.clear()
    }
}
