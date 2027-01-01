package dev.airhand.phone

import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Lab only, free: what the accessibility tree does when a text field is focused the way Airhand focuses it (ACTION_CLICK
 * on the node). Works on the screen already in front; [label] picks the editable field by its text or hint. Reports, every
 * 40 ms for two seconds, the window stack, what the screen summary would say, the old node's state and where the input
 * focus is. Shapes and flags only, never screen text. Optionally sets [text] into the field that has input focus at the end.
 */
internal class SwapFieldProbe(private val report: Bundle, private val shell: (String) -> String) {
    fun run(label: String, text: String?) {
        val previous = shell("settings get secure enabled_accessibility_services")
        val name = "dev.airhand.phone.testbed/dev.airhand.phone.PhoneService"
        try {
            if (PhoneService.active == null) {
                shell("settings put secure enabled_accessibility_services $name")
                shell("settings put secure accessibility_enabled 1")
            }
            val until = SystemClock.uptimeMillis() + 10_000
            var service = PhoneService.active
            while (service == null && SystemClock.uptimeMillis() < until) { SystemClock.sleep(100); service = PhoneService.active }
            checkNotNull(service) { "Airhand controls are off" }
            SystemClock.sleep(1_500)
            fun walk(n: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> = sequence {
                if (n == null) return@sequence
                yield(n)
                for (i in 0 until n.childCount) yieldAll(walk(n.getChild(i)))
            }
            fun labelled(n: AccessibilityNodeInfo) = n.isVisibleToUser && (n.text?.toString().orEmpty() + " " +
                n.hintText?.toString().orEmpty() + " " + n.contentDescription?.toString().orEmpty()).contains(label, true)
            val all = service.windows.flatMap { walk(it.root).filter(::labelled).toList() }
            // An editable field first; otherwise the control a person would touch (the nearest clickable one).
            val target = all.firstOrNull { it.isEditable } ?: all.firstNotNullOfOrNull { n ->
                generateSequence(n) { it.parent }.firstOrNull { it.isClickable } } ?: error("No control with that label")
            report.putString("target", "editable=" + target.isEditable + " clickable=" + target.isClickable)
            val (w, h) = service.resources.displayMetrics.let { it.widthPixels to it.heightPixels }
            fun kind(t: Int) = when (t) {
                AccessibilityWindowInfo.TYPE_APPLICATION -> "app"; AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "ime"
                AccessibilityWindowInfo.TYPE_SYSTEM -> "sys"; AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "a11y"
                else -> "t$t"
            }
            val targetWindow = target.windowId
            val targetPackage = target.packageName?.toString()
            fun state(): String {
                val windows = service.windows
                val stack = windows.joinToString(",") { win ->
                    val root = win.root
                    val own = root?.packageName?.toString() == targetPackage
                    kind(win.type) + "#" + win.id + (if (win.isFocused) "F" else "") + (if (win.isActive) "A" else "") +
                        (if (root == null) "-noroot" else if (own) "" else "-other")
                }
                val reason = runCatching {
                    val raw = LiveScreen(service.packageName).read(windows, w, h)
                    val (summary, why) = ScreenReader.summarize(raw, w, h, { it })
                    if (summary == null) "summary=" + why else "summary=items" + summary.view.items.size + "/editable" + summary.view.items.count { it.editable }
                }.getOrElse { "summary=error" }
                val refreshed = target.refresh()
                val old = "old=" + (if (!refreshed) "gone" else "e" + (if (target.isEditable) 1 else 0) + "f" + (if (target.isFocused) 1 else 0) + "v" + (if (target.isVisibleToUser) 1 else 0))
                val focus = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                val input = if (focus == null) "input=none" else "input=" + (if (focus == target) "old" else "new") + "@w" + focus.windowId +
                    (if (focus.windowId == targetWindow) "same" else "other") + "/e" + (if (focus.isEditable) 1 else 0) +
                    "/s" + (if (LiveScreen.secret(focus)) 1 else 0) + "/hint" + (if (focus.isShowingHintText) 1 else 0) +
                    "/len" + (focus.text?.length ?: 0)
                val ime = service.inputMethod?.currentInputEditorInfo?.let { "ime=" + (if (it.packageName == targetPackage) "same" else "other") } ?: "ime=none"
                return "$stack | $reason | $old | $input | $ime"
            }
            val trace = mutableListOf("t=0 " + state())
            val clicked = java.util.concurrent.FutureTask { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
            val start = SystemClock.uptimeMillis()
            service.mainExecutor.execute(clicked)
            trace += "click=" + clicked.get()
            var last = ""
            while (SystemClock.uptimeMillis() - start < 2_000) {
                val now = state()
                if (now != last) { trace += "t=" + (SystemClock.uptimeMillis() - start) + " " + now; last = now }
                SystemClock.sleep(40)
            }
            if (text != null) {
                val intoOld = text.startsWith("old:")
                val focus = if (intoOld) target.takeIf { it.refresh() } else service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                val set = focus != null && focus.isEditable && !LiveScreen.secret(focus) && java.util.concurrent.FutureTask {
                    focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text.removePrefix("old:")) })
                }.also(service.mainExecutor::execute).get()
                SystemClock.sleep(300)
                val typed = text.removePrefix("old:")
                val now = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                val landed = now != null && now.refresh() && now.text?.toString() == typed
                val inOld = target.refresh() && target.text?.toString() == typed
                trace += "set=" + set + " landed_in_focus=" + landed + " landed_in_old=" + inOld + " then " + state()
            }
            report.putString("trace", trace.joinToString("\n"))
        } finally {
            shell("settings put secure enabled_accessibility_services $previous")
        }
    }
}
