package dev.airhand.lab

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import android.view.accessibility.AccessibilityWindowInfo
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** An independent observer. Only fixed outcomes and counts can leave the device. */
internal object TaskLens {
    const val APP = "com.google.android.apps.tasks"
    private const val TITLE = "Airhand test"
    private const val LIST = "Airhand Lab"

    fun status(view: UiAutomation): String {
        view.clearCache()
        val root = view.rootInActiveWindow ?: return "no-window"
        if (root.packageName != APP) return "outside"
        fun find(id: String) = root.findAccessibilityNodeInfosByViewId("$APP:id/$id")
            .filter { it.isVisibleToUser && it.packageName == APP && !it.isPassword }
        if (find("add_task_title").singleOrNull()?.isShowingHintText == true &&
            find("add_task_done").singleOrNull()?.isEnabled == false) return "blank-form"
        if (find("dtp_calendar").isNotEmpty()) return "calendar"
        if (find("task_list_title").singleOrNull()?.text?.toString() != LIST ||
            find("tabs").singleOrNull()?.findAccessibilityNodeInfosByText(LIST)
                ?.count { it.isSelected && it.text?.toString() == LIST && it.isVisibleToUser } != 1)
            return "other-screen"
        if (find("tasks_list").singleOrNull()?.isScrollable != false || find("completed_header").isNotEmpty())
            return "incomplete"
        val rows = find("task_item_layout")
        val names = find("task_name")
        val dates = find("task_due_date_text")
        if (rows.isEmpty() && names.isEmpty() && dates.isEmpty() &&
            find("tasks_empty_state_header").singleOrNull()?.text?.toString() == "No tasks yet") return "empty"
        if (rows.size != 1 || names.singleOrNull()?.text?.toString() != TITLE) return "unexpected-rows"
        val row = rows.single()
        if (row.findAccessibilityNodeInfosByViewId("$APP:id/task_name").singleOrNull() != names.single())
            return "unlinked-title"
        if (dates.isEmpty()) return "undated"
        val date = dates.singleOrNull() ?: return "unexpected-dates"
        if (row.findAccessibilityNodeInfosByViewId("$APP:id/task_due_date_text").singleOrNull() != date)
            return "unlinked-date"
        val tomorrow = LocalDate.now().plusDays(1)
        val allowed = listOf("EEE, MMM d", "d MMMM yyyy", "MMM d, yyyy", "EEE, MMM d, yyyy", "MMM d")
            .map { tomorrow.format(DateTimeFormatter.ofPattern(it, Locale.US)) } + "Tomorrow"
        return if (date.text?.toString() in allowed || date.contentDescription?.toString() in allowed)
            "dated-$tomorrow" else "unverified-date"
    }

    fun inspect(observer: UiAutomation, action: String): String {

        if (action == "close-blank") {
            // Leave the untouched test form only after Airhand has stopped.
            check(inspect(observer, "inspect") == "blank-form")
            val root = checkNotNull(observer.rootInActiveWindow)
            check(root.packageName == APP)
            val outside = root.findAccessibilityNodeInfosByViewId("$APP:id/touch_outside").single()
            check(outside.refresh() && outside.isClickable && outside.isVisibleToUser && outside.packageName == APP)
            check(outside.performAction(Node.ACTION_CLICK))
            return inspect(observer, "inspect")
        }

        require(action == "inspect")
        observer.waitForIdle(300, 4000)
        val first = status(observer)
        SystemClock.sleep(230)
        return if (status(observer) == first) first else "changed"
    }

    /** Trigger the assistant's floating control only. Never send a gesture to a personal app. */
    fun overlay(observer: UiAutomation, stop: Boolean = false) {
        val info = observer.serviceInfo
        info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        observer.serviceInfo = info
        val deadline = SystemClock.uptimeMillis() + 4500
        do {
            observer.clearCache()
            val candidates = mutableListOf<Node>()
            fun visit(n: Node) {
                if (n.packageName != "dev.airhand" || !n.isVisibleToUser) return
                if (n.isEnabled && n.isClickable && (if (stop) n.text?.toString()?.removePrefix("■")?.trim() == "Stop"
                        else n.contentDescription?.toString() == "Start Airhand voice input")) candidates += n
                for (i in 0 until n.childCount) n.getChild(i)?.let(::visit)
            }
            observer.windows.filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
                .forEach { it.root?.let(::visit) }
            if (candidates.size == 1) {
                check(observer.rootInActiveWindow?.packageName == APP)
                val button = candidates.single()
                check(button.refresh() && button.performAction(Node.ACTION_CLICK))
                return
            }
            SystemClock.sleep(130)
        } while (SystemClock.uptimeMillis() < deadline)
        error("No verified overlay")
    }
}
