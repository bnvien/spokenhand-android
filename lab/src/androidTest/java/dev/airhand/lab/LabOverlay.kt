package dev.airhand.lab

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.Context
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import android.view.accessibility.AccessibilityWindowInfo

/** Interact only with Airhand above its synthetic app on the disposable lab emulator. */
internal class LabOverlay(
    private val observer: UiAutomation, private val context: Context, private val touch: (Float, Float) -> Unit
) {
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
        observer.executeShellCommand(command)).bufferedReader().use { it.readText().trim() }

    init {
        check(android.os.Build.HARDWARE == "ranchu" && shell("getprop ro.boot.qemu.avd_name") == "Airhand_Lab")
        observer.serviceInfo = observer.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
    }

    private fun nodes(): List<Node> {
        observer.clearCache()
        if (observer.rootInActiveWindow?.packageName != "dev.airhand.lab") return emptyList()
        val items = mutableListOf<Node>()
        fun visit(n: Node) {
            if (n.packageName != "dev.airhand" || !n.isVisibleToUser) return
            if (n.isEnabled && (n.text != null || n.contentDescription != null)) items += n
            for (i in 0 until n.childCount) n.getChild(i)?.let(::visit)
        }
        observer.windows.filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .forEach { it.root?.let(::visit) }
        return items
    }

    private fun Node.copyLabel() = (text ?: contentDescription).toString()
    private fun waitFor(what: String, ready: (List<Node>) -> Boolean): List<Node> {
        val deadline = SystemClock.uptimeMillis() + 4500
        var prior = emptyList<Rect>()
        do {
            val items = nodes()
            val current = if (ready(items)) items.map { node -> Rect().apply { node.getBoundsInScreen(this) } }
                else emptyList()
            val metrics = context.resources.displayMetrics
            val screen = Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
            if (current.isNotEmpty() && prior == current && current.all { !it.isEmpty && screen.contains(it) })
                return items
            prior = current
            SystemClock.sleep(90)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Missing overlay state: $what, bounds $prior")
    }

    private fun bounds(n: Node): Rect {
        val area = Rect().apply { n.getBoundsInScreen(this) }
        val metrics = context.resources.displayMetrics
        check(!area.isEmpty && Rect(0, 0, metrics.widthPixels, metrics.heightPixels).contains(area))
        return area
    }

    fun press(label: String) {
        fun target(n: Node) = n.isClickable && n.copyLabel().startsWith(label)
        val node = waitFor(label) { it.count(::target) == 1 }.single(::target)
        check(node.refresh() && target(node) && observer.rootInActiveWindow?.packageName == "dev.airhand.lab")
        val area = bounds(node)
        touch(area.exactCenterX(), area.exactCenterY())
    }

    fun idle() {
        fun orb() = waitFor("only the voice orb") { items ->
            items.size == 1 && items.single().isClickable && items.single().copyLabel() == "Start Airhand voice input"
        }.single()
        val start = bounds(orb())
        val dx = start.width() * 2
        val dy = start.height() * 3
        check(start.left > dx && start.top > dy)
        shell("input swipe ${start.centerX()} ${start.centerY()} ${start.centerX() - dx} ${start.centerY() - dy} 360")
        val end = bounds(orb())
        check(end.right < start.left && end.bottom < start.top)
    }

    private fun inspect(title: String, expanded: Boolean) {
        val rows = waitFor(if (expanded) "expanded" else "compact") { items ->
            val labels = items.map { it.copyLabel() }
            val details = listOf("TASK LAB · PAUSED", "Create a task", "“Create a task called $title”",
                "✓   Tapped New task\n✓   Entered title", "Checking the next step")
            "■ Stop · 2" in labels && labels.any { it.startsWith("Resume · ") } &&
                if (expanded) "Hide task details" in labels && details.all { it in labels }
                else "Show task details" in labels && details.none { it in labels }
        }
        rows.forEach(::bounds)
        check(context.getSharedPreferences(title, 0).all.isEmpty())
    }

    private fun change(command: String, large: Boolean) {
        shell(command)
        val expected = if (large) 2208 else 1080
        val end = SystemClock.uptimeMillis() + 5000
        while (context.resources.displayMetrics.widthPixels != expected && SystemClock.uptimeMillis() < end)
            SystemClock.sleep(80)
        check(context.resources.displayMetrics.widthPixels == expected)
        observer.waitForIdle(300, 3000)
    }

    fun throughFold(title: String, startWide: Boolean) {
        inspect(title, startWide)
        if (startWide) {
            // This AVD always locks on close. Resize the unlocked window separately.
            check("Override size" !in shell("wm size"))
            try {
                change("wm size 1080x2092", false)
                inspect(title, false)
                press("Show task details")
                inspect(title, true)
            } finally {
                change("wm size reset", true)
            }
        } else {
            change("cmd device_state state 2", true)
        }
        inspect(title, true)
        press("Hide task details")
        inspect(title, false)
        press(if (startWide) "■ Stop" else "Resume · ")
    }

    fun lockOnFold(title: String) {
        inspect(title, true)
        val guard = context.getSystemService(android.app.KeyguardManager::class.java)
        check(!guard.isDeviceSecure && !guard.isKeyguardLocked)
        change("cmd device_state state 0", false)
        val end = SystemClock.uptimeMillis() + 4000
        while (!guard.isKeyguardLocked && SystemClock.uptimeMillis() < end) SystemClock.sleep(80)
        check(guard.isKeyguardLocked)
        SystemClock.sleep(800)
        observer.clearCache()
        check(observer.windows.none { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
            it.root?.packageName == "dev.airhand" })
        check(context.getSharedPreferences(title, 0).all.isEmpty())
    }
}
