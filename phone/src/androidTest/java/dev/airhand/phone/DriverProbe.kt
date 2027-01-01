package dev.airhand.phone

import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.atomic.AtomicReference

/** Only reached through PhoneProbe's package, emulator, account and screen guards. */
internal class DriverProbe(private val host: Instrumentation, private val automation: UiAutomation,
    private val shell: (String) -> String, private val report: Bundle) {
    private val ctx = host.targetContext
    private val phone get() = ctx.applicationContext as PhoneApp
    private val service = "dev.airhand.phone.testbed/dev.airhand.phone.PhoneService"
    private val key = "enabled_accessibility_services"
    internal fun <T> onUi(action: () -> T): T {
        val result = AtomicReference<Result<T>>()
        host.runOnMainSync { result.set(runCatching(action)) }
        return result.get().getOrThrow()
    }

    private fun until(ms: Long, pass: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) {
            if (pass()) return
            Thread.sleep(120)
        }
        error("Condition timed out")
    }

    private fun noOutgoing() {
        for (box in listOf("sent", "outbox")) check(shell(
            "content query --uri content://sms/$box --projection _id") == "No result found.")
    }

    internal fun <T : Any> poll(ms: Long, find: () -> T?): T {
        var found: T? = null
        until(ms) { find()?.also { found = it } != null }
        return checkNotNull(found)
    }

    /** A finger tap at a point read from a live window. */
    internal fun touch(node: AccessibilityNodeInfo) {
        val area = android.graphics.Rect().also(node::getBoundsInScreen)
        check(!area.isEmpty)
        val down = SystemClock.uptimeMillis()
        fun event(action: Int, time: Long) = android.view.MotionEvent.obtain(down, time, action,
            area.exactCenterX(), area.exactCenterY(), 0).apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }
        check(automation.injectInputEvent(event(android.view.MotionEvent.ACTION_DOWN, down), true))
        check(automation.injectInputEvent(event(android.view.MotionEvent.ACTION_UP, down + 70), true))
    }

    internal fun enableService() {
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        shell("settings put secure $key $service")
        shell("settings put secure accessibility_enabled 1")
        until(8_000) { onUi { PhoneService.active != null } }
    }

    /** One real task carried out by the agent loop on Airhand's hands, with a scripted Brain and no network. */
    private fun agentTask(task: String) {
        val goal = checkNotNull(ScriptedBrain.goals[task])
        shell("settings put secure $key $service")
        shell("settings put secure accessibility_enabled 1")
        until(8_000) { onUi { PhoneService.active != null } }
        // "frontname" keeps the app that was in front when the service connected.
        if (task != "frontname" && task != "fields" && (host as? PhoneProbe)?.keepFront != true) check(automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
        (host as? PhoneProbe)?.reopen?.let { shell("am start -a $it"); Thread.sleep(2_500) }
        Thread.sleep(1_200)
        val brain = ScriptedBrain.forTask(task)
        // Saved at once: the test process can end before a deferred save.
        ctx.getSharedPreferences("options", android.content.Context.MODE_PRIVATE).edit().commit()
        onUi { phone.lastAgent = null }
        val started = SystemClock.elapsedRealtime()
        val touchTest = task == "labchat-touch"
        if (touchTest) PhoneHands.testBeforeFinal = {
            // The person touches the message field after the notice has closed, just before the send.
            val roots = listOfNotNull(automation.rootInActiveWindow) + automation.windows.mapNotNull { it.root }
            val field = roots.firstNotNullOfOrNull { root -> root.findAccessibilityNodeInfosByText("Running late").firstOrNull { it.isEditable } }
            val r = android.graphics.Rect().also { field?.getBoundsInScreen(it) }
            android.util.Log.i("AirhandProbe", "touch before final at ${r.centerX()},${r.centerY()} found=${field != null} roots=${roots.size}")
            shell("input tap ${r.centerX()} ${r.centerY()}")
            Thread.sleep(400)
        }
        check(onUi { checkNotNull(PhoneService.active).beginAgent(goal, brain) })
        try { until(120_000) { onUi { phone.lastAgent != null } } } finally {
            PhoneHands.testBeforeFinal = null
        }
        val result = onUi { checkNotNull(phone.lastAgent) }
        report.putString("result", "state=" + result.state + " steps=" + result.steps + " seconds=" +
            "%.1f".format((SystemClock.elapsedRealtime() - started) / 1000.0) +
            " summary=" + result.summary)
        report.putString("timings", brain.timings.joinToString("; "))
        if (touchTest) check(result.state == AgentState.COMMIT && result.summary == Hands.NOT_SENT)
        else check(result.state == AgentState.FINISH)
        if (task.startsWith("point-")) pointed(result)
    }

    /** Takes a picture of the marks at each step the host asks for: mark, scroll, far, tap, fold. */
    private fun pointed(result: AgentResult) {
        val probe = host as PhoneProbe
        val night = shell("cmd uimode night").trim()
        val facts = mutableListOf<String>()
        fun marked() = onUi { PhoneService.active?.pointing == true }
        fun size() = android.util.DisplayMetrics().also { @Suppress("DEPRECATION")
            ctx.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY).getRealMetrics(it) }
            .let { it.widthPixels to it.heightPixels }
        fun page(): ScreenView? { val (w, h) = size(); return ScreenReader.summarize(LiveScreen(ctx.packageName).read(automation.windows, w, h), w, h, { it }).first?.view }
        fun picture(name: String) {
            Thread.sleep(1_000)
            val dir = java.io.File(checkNotNull(ctx.getExternalFilesDir("screens")), "").also { it.mkdirs() }
            java.io.FileOutputStream(java.io.File(dir, "point-${probe.shots}-$name.png")).use {
                checkNotNull(automation.takeScreenshot()).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            facts += "$name: marks=${marked()} toggle=${page()?.items?.firstOrNull { it.checked != null && "Dark theme" in it.text }?.let { "${it.checked} at ${it.area}" }}"
        }
        fun swipe(from: Int, to: Int, ms: Int) { val (w, h) = size(); shell("input swipe ${w * 3 / 4} ${h * from / 100} ${w * 3 / 4} ${h * to / 100} $ms") }
        check(result.points.single().label == "Dark theme is here" && marked())
        for (step in probe.steps.split(',')) when (step) {
            "mark" -> picture(step)
            "scroll" -> { swipe(62, 50, 600); picture(step) }
            "far" -> { swipe(80, 20, 200); swipe(80, 20, 200); picture(step) }
            "tap" -> {
                // On the label itself, which stands below the switch. The tap has to reach the row under it.
                val seen = checkNotNull(page())
                val toggle = seen.items.first { it.checked != null && "Dark theme" in it.text }
                val (w, h) = size()
                val unit = ctx.resources.displayMetrics.density
                val x = (toggle.area[0] + toggle.area[2]) / 2 * w / 1000
                val tall = (toggle.area[3] - toggle.area[1]) * h / 1000
                val y = toggle.area[3] * h / 1000 + tall * .16f + (8 + 44 + 18) * unit
                val under = seen.items.filter { it.tappable && it.role == "row" && x * 1000 / w in it.area[0]..it.area[2] && (y * 1000 / h).toInt() in it.area[1]..it.area[3] }
                shell("input tap $x ${y.toInt()}")
                facts += "tapped the label at $x,${y.toInt()} over ${under.map { it.text.take(24) }}"
                if (runCatching { until(5_000) { !marked() } }.isFailure) facts += "FAULT: the marks stayed"
                picture(step)
                check(page()?.items?.any { it.ref > 0 && "Dark theme" in it.text } != true) { "The tap did not open the row" }
            }
            "fold" -> {
                shell("cmd device_state state 0"); Thread.sleep(2_500)
                shell("input keyevent KEYCODE_WAKEUP"); shell("wm dismiss-keyguard"); Thread.sleep(2_000)
                picture(step)
                facts += "size after fold ${size()}"
            }
            else -> error("Unknown step")
        }
        check(shell("cmd uimode night").trim() == night)
        report.putString("pointed", facts.joinToString("; "))
    }

    /**
     * Saves the current screen as a test fixture: the recorded windows, the summary a Brain would read
     * and a reduced screenshot. Synthetic lab content only. Airhand's own service is not involved.
     */
    private fun recordScreen(name: String) {
        check(Regex("[a-z0-9-]{2,40}").matches(name))
        @Suppress("DEPRECATION") val metrics = android.util.DisplayMetrics().also {
            ctx.getSystemService(android.hardware.display.DisplayManager::class.java)
                .getDisplay(android.view.Display.DEFAULT_DISPLAY).getRealMetrics(it)
        }
        val (w, h) = metrics.widthPixels to metrics.heightPixels
        Thread.sleep(600)
        val windows = LiveScreen(ctx.packageName).read(automation.windows, w, h)
        val label = { app: String -> runCatching { ctx.packageManager.let { it.getApplicationLabel(it.getApplicationInfo(app, 0)).toString() } }.getOrDefault(app) }
        val (summary, reason) = ScreenReader.summarize(windows, w, h, label)
        val dir = java.io.File(checkNotNull(ctx.getExternalFilesDir("screens")), "").also { it.mkdirs() }
        java.io.File(dir, "$name.windows.json").writeText(ScreenJson.windows(windows, w, h))
        if (summary != null) {
            val json = ScreenJson.view(summary.view)
            java.io.File(dir, "$name.view.json").writeText(json)
            report.putString("summary", "items=" + summary.view.items.size + " chars=" + json.length + " app=" + summary.view.app)
        } else report.putString("summary", "private=$reason")
        val shot = checkNotNull(automation.takeScreenshot())
        val scale = 1000f / maxOf(shot.width, shot.height)
        val small = android.graphics.Bitmap.createScaledBitmap(shot, (shot.width * scale).toInt(), (shot.height * scale).toInt(), true)
        java.io.FileOutputStream(java.io.File(dir, "$name.jpg")).use { small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, it) }
    }

    fun run(mode: String) {
        val original = shell("settings get secure $key")
        val master = shell("settings get secure accessibility_enabled")
        check(original in listOf("dev.airhand/.ControlService", "dev.airhand/dev.airhand.ControlService", "null"))
        noOutgoing()
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            if (mode == "record-screen") return recordScreen((host as PhoneProbe).place)
            if (mode == "agent-task") return agentTask((host as PhoneProbe).place)
            error("Unknown test")
        } finally {
            onUi { PhoneService.active?.cancel() }
            phone.flushOptions()
            shell("settings put secure $key $original")
            shell("settings put secure accessibility_enabled $master")
            check(shell("settings get secure $key") == original)
        }
    }
}
