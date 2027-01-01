package dev.airhand.phone

import android.app.Instrumentation
import android.app.UiAutomation
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Lab only, free: the reason a call could not start or ended, with notifications off. The missing key and the
 * missing network are the app's own voice call; the lost connection and the fold are the app's own session with a voice
 * that only connects. Pictures go to the app's files as message-<posture>-<icon>-<reason>.png.
 */
internal class MessageProbe(private val host: Instrumentation, private val ui: UiAutomation,
                            private val shell: (String) -> String, private val report: Bundle) {
    private val phone = host.targetContext.applicationContext as PhoneApp
    private val pkg = host.targetContext.packageName
    private val lines = mutableListOf<String>()
    private fun check(ok: Boolean, what: String) { lines += (if (ok) "ok " else "FAULT: ") + what }
    private fun <T> onUi(step: () -> T): T { var out: Result<T>? = null; host.runOnMainSync { out = runCatching(step) }; return checkNotNull(out).getOrThrow() }
    private fun until(ms: Long, pass: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (pass()) return true; Thread.sleep(40) }
        return false
    }
    private val service get() = checkNotNull(PhoneService.active)
    private fun nodes() = ui.windows.mapNotNull { it.root }.filter { it.packageName == pkg }
    /** The words, when they are a window of their own. */
    private fun words(): AccessibilityNodeInfo? = nodes().firstOrNull { it.childCount == 0 && !it.text.isNullOrBlank() }
    private fun box(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)
    private fun picture(name: String) = java.io.File(phone.filesDir, "message-$name.png").outputStream().use {
        checkNotNull(ui.takeScreenshot()).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }

    private inner class Line : VoiceAgent {
        override val id = VoiceAgents.LIVE_2
        lateinit var to: VoiceAgentHost
        override fun start(host: VoiceAgentHost) { to = host; host.state(VoiceAgentState.LISTENING) }
        override fun close() = Unit
    }
    private var line: Line? = null
    private fun fake(on: Boolean) {
        PhoneService.testCall = if (!on) null else { app, choice, to ->
            VoiceSession(Line().also { line = it }, to, app.recorder, choice.brain, { true }, { true }, app::tell, {}) }
    }
    private fun call() = onUi { service.floating.start(); service.startSession() }

    private fun posture(open: Boolean) {
        shell("cmd device_state state ${if (open) 2 else 0}")
        Thread.sleep(2_500)
        shell("wm dismiss-keyguard")
        Thread.sleep(1_000)
    }

    /** The words show alone, at the right place, for their time. */
    private fun reason(name: String, hide: Boolean, expected: String, begin: () -> Unit) {
        onUi { phone.hideOrbAfterCall = hide }
        begin()
        if (!until(30_000) { words() != null }) return check(false, "$name: nothing shown")
        val at = SystemClock.elapsedRealtime()
        val node = checkNotNull(words())
        Thread.sleep(1_300)
        picture(name)
        check(node.text.toString() == expected, "$name: “${node.text}” at ${box(node)}")
        check(!service.inSession && nodes().size == if (hide) 1 else 2, "$name: no call; windows ${nodes().size}")
        check(until(12_000) { words() == null }, "$name: gone after about ${SystemClock.elapsedRealtime() - at} ms, planned ${IconMessage.time(expected)}")
    }

    fun run() {
        val services = shell("settings get secure enabled_accessibility_services")
        val hidden = phone.hideOrbAfterCall
        // Its calls switch the idle icon on, and the app remembers that.
        val idle = phone.getSharedPreferences("floating", 0).getBoolean("on", false)
        DriverProbe(host, ui, shell, report).enableService()
        check(!phone.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled(), "notifications are off")
        check(!phone.vault.configured, "the lab has no key")
        val noKey = "Add your OpenAI key in Setup."
        val noNet = "Couldn’t connect to GPT Live. Check your connection, key and model access."
        val lost = "GPT Live lost its connection. Check the phone before retrying."
        var planted = false
        try {
            for (open in listOf(true, false)) {
                posture(open)
                shell("am start -a android.settings.SETTINGS")
                Thread.sleep(2_000)
                for (hide in listOf(true, false)) {
                    val name = (if (open) "open" else "fold") + (if (hide) "-hidden" else "-icon")
                    fake(false)
                    reason("$name-nokey", hide, noKey) { call() }
                    shell("cmd connectivity airplane-mode enable")
                    val manager = phone.getSystemService(android.net.ConnectivityManager::class.java)
                    if (!until(10_000) { manager.activeNetwork == null }) error("The network is still on")
                    // An invented key, only while there is no network.
                    onUi { phone.vault.save(("sk-proj-" + "lab0".repeat(12)).toByteArray()) }
                    planted = true
                    reason("$name-nonet", hide, noNet) { call() }
                    onUi { phone.vault.forget() }
                    planted = false
                    shell("cmd connectivity airplane-mode disable")
                    fake(true)
                    reason("$name-lost", hide, lost) { call(); Thread.sleep(2_000); onUi { checkNotNull(line).to.failed(lost) } }
                }
                // Touches: only the words themselves, and the tap does not reach the page.
                fun again() { call(); Thread.sleep(1_500); onUi { checkNotNull(line).to.failed(lost) }; check(until(3_000) { words() != null }, "shown again") }
                again()
                val at = box(checkNotNull(words()))
                shell("input tap ${at.left - 20} ${at.centerY()}")
                Thread.sleep(500)
                check(words() != null, "a tap beside the words leaves them")
                shell("am start -a android.settings.SETTINGS")
                shell("input tap ${at.centerX()} ${at.top + at.height() / 4}")
                check(until(800) { words() == null }, "a tap on the words removes them")
                // The same words as a call's own caption, for the place, the size and the outline.
                call(); Thread.sleep(1_500)
                onUi { service.tell(lost) }
                Thread.sleep(700)
                val caption = nodes().flatMap { it.findAccessibilityNodeInfosByViewId("$pkg:id/live_caption") }.firstOrNull()?.let(::box)
                picture((if (open) "open" else "fold") + "-caption")
                check(caption != null && caption.top == at.top, "same height as a caption: $caption, message $at")
                onUi { service.endSession() }
                Thread.sleep(1_000)
                // A new call.
                again()
                call()
                check(words() == null && service.inSession, "a new call removes them")
                Thread.sleep(1_000)
                onUi { service.endSession() }
                Thread.sleep(1_500)
                check(words() == null, "an ordinary end says nothing")
                // The other display during a call.
                call()
                Thread.sleep(1_500)
                shell("cmd device_state state ${if (open) 0 else 2}")
                val seen = until(4_000) { words()?.text?.toString() == ScreenChange.NOTE }
                Thread.sleep(700)
                val locked = phone.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
                lines += "ok switched: shown=$seen locked=$locked still=${words() != null} at ${words()?.let(::box)}"
                check(!locked || words() == null, "nothing on the lock screen")
                picture((if (open) "open" else "fold") + "-switched")
                posture(open)
                // Locking.
                again()
                shell("input keyevent KEYCODE_SLEEP")
                Thread.sleep(1_000)
                check(onUi { words() == null }, "gone with the screen")
                shell("input keyevent KEYCODE_WAKEUP")
                Thread.sleep(700)
                check(words() == null, "not back on the lock screen")
                shell("wm dismiss-keyguard")
                Thread.sleep(1_000)
            }
        } finally {
            if (planted) onUi { phone.vault.forget() }
            shell("cmd connectivity airplane-mode disable")
            PhoneService.testCall = null
            onUi { service.endSession(); phone.hideOrbAfterCall = hidden; if (!idle) service.floating.stop() }
            runCatching { phone.flushOptions() }
            shell("cmd device_state state reset")
            runCatching { shell("settings put secure enabled_accessibility_services $services") }
            report.putString("message", lines.joinToString("\n"))
        }
    }
}
