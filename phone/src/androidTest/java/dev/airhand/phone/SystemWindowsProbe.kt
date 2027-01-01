package dev.airhand.phone

import android.accessibilityservice.AccessibilityService
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityWindowInfo
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Lab only: brings up each kind of system surface on the lab emulator and records, for each window, its type,
 * layer, owner and size, what Airhand's look keeps of it, what the planner is given (items and picture) and which
 * screenshot calls Android allows. With acts, it also taps or moves a control in the surface through PhoneHands.
 * Results go to the instrumentation report only, never to logcat.
 */
internal class SystemWindowsProbe(
    private val probe: Instrumentation,
    private val shell: (String) -> String,
    private val report: Bundle,
    private val only: Set<String>?,
    private val acts: Map<String, String>
) {
    private lateinit var service: PhoneService

    fun run() {
        val previous = shell("settings get secure enabled_accessibility_services")
        val name = "dev.airhand.phone.testbed/dev.airhand.phone.PhoneService"
        shell("settings put secure enabled_accessibility_services dev.airhand/.ControlService")
        SystemClock.sleep(300)
        shell("settings put secure enabled_accessibility_services $name")
        shell("settings put secure accessibility_enabled 1")
        val until = SystemClock.uptimeMillis() + 10_000
        var found = PhoneService.active
        while (found == null && SystemClock.uptimeMillis() < until) { SystemClock.sleep(100); found = PhoneService.active }
        service = checkNotNull(found) { "Airhand controls are off" }
        try {
            for ((scenario, open) in scenarios) {
                if (only != null && scenario !in only) continue
                reset()
                val note = runCatching { open() }.exceptionOrNull()?.javaClass?.simpleName
                SystemClock.sleep(1_800)
                val result = runCatching { snapshot() }.getOrElse { JSONObject().put("error", it.javaClass.simpleName) }
                if (note != null) result.put("open_error", note)
                // A panel such as the volume panel closes by itself after a few seconds: open it again just before acting.
                acts[scenario]?.let { spec -> result.put("act", runCatching { reset(); open(); SystemClock.sleep(900); act(spec) }.getOrElse { JSONObject().put("error", it.javaClass.simpleName + " " + it.stackTrace.filter { s -> s.className.startsWith("dev.airhand") }.take(3).joinToString(" ") { s -> "${s.fileName}:${s.lineNumber}" }) }) }
                report.putString("sw_$scenario", result.toString())
            }
        } finally {
            reset()
            if (previous.isNotBlank() && previous != "null") shell("settings put secure enabled_accessibility_services $previous")
        }
    }

    private fun reset() {
        shell("cmd statusbar collapse")
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        SystemClock.sleep(250)
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        SystemClock.sleep(700)
    }

    private fun start(intent: Intent) = probe.targetContext.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private val scenarios: List<Pair<String, () -> Unit>> = listOf(
        "home" to {},
        "shade" to { shell("cmd statusbar expand-notifications") },
        "qs_full" to { shell("cmd statusbar expand-settings") },
        "qs_global" to { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS) },
        "volume" to { probe.targetContext.getSystemService(android.media.AudioManager::class.java)
            .setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 3, android.media.AudioManager.FLAG_SHOW_UI) },
        "power" to { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG) },
        "recents" to { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS) },
        "share" to { start(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "Probe text"), null)) },
        "uninstall" to { shell("am start -a android.intent.action.DELETE -d package:dev.airhand.lab") },
        "bluetooth" to { shell("am start -a android.bluetooth.adapter.action.REQUEST_ENABLE") },
        "permission" to {
            val activity = probe.startActivitySync(Intent(probe.targetContext, MemoryActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            probe.runOnMainSync { activity.requestPermissions(arrayOf(android.Manifest.permission.READ_CONTACTS), 7) }
        },
        "qs_bt_dialog" to { shell("cmd statusbar expand-settings"); SystemClock.sleep(1_200); tapLabel("Bluetooth") },
        "qs_wifi_dialog" to { shell("cmd statusbar expand-settings"); SystemClock.sleep(1_200); tapLabel("Wi-Fi") },
        "launch_photos" to { shell("am force-stop com.google.android.apps.photos") },
        "launch_gmail" to { shell("am force-stop com.google.android.gm") },
        "launch_youtube" to { shell("am force-stop com.google.android.youtube") },
        "launch_maps" to { shell("am force-stop com.google.android.apps.maps") },
        "screenshot_ui" to { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT) },
    )

    /** Taps, through PhoneHands, the first tappable item whose label starts with [label]. */
    private fun tapLabel(label: String) {
        val hands = PhoneHands(service, { true })
        val view = checkNotNull(hands.observe())
        val item = view.items.first { it.tappable && it.text.startsWith(label) }
        hands.perform(Act.Tap(item.ref), view, false)
    }

    private fun typeName(type: Int) = when (type) {
        AccessibilityWindowInfo.TYPE_APPLICATION -> "APPLICATION"
        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "INPUT_METHOD"
        AccessibilityWindowInfo.TYPE_SYSTEM -> "SYSTEM"
        AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "A11Y_OVERLAY"
        AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> "DIVIDER"
        AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY -> "MAGNIFICATION"
        else -> "TYPE_$type"
    }

    private fun size(): Pair<Int, Int> {
        val m = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        (service.getSystemService(android.view.WindowManager::class.java)).defaultDisplay.getRealMetrics(m)
        return m.widthPixels to m.heightPixels
    }

    private fun snapshot(): JSONObject {
        val (w, h) = size()
        val live = service.windows
        val raw = LiveScreen(service.packageName).read(live, w, h)
        val windows = JSONArray()
        live.forEachIndexed { i, win ->
            val box = Rect().also(win::getBoundsInScreen)
            windows.put(JSONObject()
                .put("type", typeName(win.type)).put("layer", win.layer)
                .put("pkg", win.root?.packageName?.toString() ?: "-")
                .put("title", win.title?.toString().orEmpty().take(32))
                .put("bounds", "${box.left},${box.top},${box.right},${box.bottom}")
                .put("focused", win.isFocused).put("active", win.isActive)
                .put("kind", raw.getOrNull(i)?.kind ?: "?")
                .put("kept", raw.getOrNull(i)?.root != null && raw[i].kind.let { it == "app" || it == "dialog" })
                .put("shot", windowShot(win.id)))
        }
        val (summary, reason) = ScreenReader.summarize(raw, w, h, { it })
        val view = runCatching { PhoneHands(service, { true }).observe() }.getOrNull()
        val items = JSONArray()
        view?.items?.take(40)?.forEach { items.put("${it.role}:${it.text.take(24)}${if (it.tappable) "*" else ""}") }
        return JSONObject().put("size", "${w}x${h}").put("windows", windows)
            .put("reason", reason?.name ?: "")
            .put("summary_app", summary?.view?.app ?: "")
            .put("look_app", view?.app ?: "").put("look_dialog", view?.dialog ?: false)
            .put("look_items", view?.items?.size ?: -1).put("items", items)
            .put("picture", view?.picture?.size ?: 0).put("picture_block", view?.pictureBlock?.name ?: "")
            .put("display_shot", displayShot())
    }

    private fun windowShot(id: Int): String {
        val out = CompletableFuture<String>()
        service.takeScreenshotOfWindow(id, service.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                val b = result.hardwareBuffer; out.complete("ok ${b.width}x${b.height}"); b.close()
            }
            override fun onFailure(error: Int) { out.complete("error $error") }
        })
        SystemClock.sleep(350)
        return runCatching { out.get(3, TimeUnit.SECONDS) }.getOrDefault("timeout")
    }

    private fun displayShot(): String {
        val out = CompletableFuture<String>()
        service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                val b = result.hardwareBuffer; out.complete("ok ${b.width}x${b.height}"); b.close()
            }
            override fun onFailure(error: Int) { out.complete("error $error") }
        })
        SystemClock.sleep(350)
        return runCatching { out.get(3, TimeUnit.SECONDS) }.getOrDefault("timeout")
    }

    /** "tap:<label>" taps the one item with that label; "scroll:<role>:<direction>" moves the first item of that role. */
    private fun act(spec: String): JSONObject {
        val hands = PhoneHands(service, { true })
        val view = checkNotNull(hands.observe()) { "no view" }
        val parts = spec.split(":")
        if (parts[0] == "open") {
            // The first looks after an app opens. Count only, never content.
            val done = hands.perform(Act.OpenApp(parts[1]), view, false)
            val first = (done as? Done.Changed)?.view ?: (done as? Done.Unchanged)?.view
            val (w, h) = size()
            val trace = JSONArray()
            repeat(8) {
                val raw = LiveScreen(service.packageName).read(service.windows, w, h)
                trace.put(raw.joinToString(" ") { win -> win.kind + ":" + win.app.substringAfterLast('.') +
                    (if (win.root == null) ":noroot" else "") + (if (win.root?.holdsUnread == true) ":unread" else "") +
                    (if (win.root?.holdsSecret == true) ":secret" else "") + (if (win.inputUnread) ":input" else "") +
                    ":" + win.bounds.joinToString(",") + (if (win.focused) ":f" else "") })
                SystemClock.sleep(150)
            }
            val next = PhoneHands(service, { true }).observe()
            return JSONObject().put("done", done::class.simpleName).put("trace", trace)
                .put("refused", (done as? Done.Refused)?.let { it.reason.take(80) + " untouched=" + it.untouched } ?: "")
                .put("first_app", first?.app ?: "").put("first_items", first?.items?.size ?: -1)
                .put("first_picture", first?.picture?.size ?: 0).put("first_block", first?.pictureBlock?.name ?: "")
                .put("next_items", next?.items?.size ?: -1).put("next_picture", next?.picture?.size ?: 0)
                .put("next_block", next?.pictureBlock?.name ?: "")
        }
        val (item, act) = when (parts[0]) {
            "tap" -> view.items.single { it.text.equals(parts[1].replace('_', ' '), ignoreCase = true) && it.tappable }.let { it to Act.Tap(it.ref) }
            "scroll" -> view.items.first { it.role == parts[1] }.let { it to Act.Scroll(it.ref, Direction.valueOf(parts[2])) }
            // A touch by position near the top of a vertical slider, as a person raises a volume.
            "tapat" -> view.items.first { it.role == parts[1] }.let { it to Act.TapAt((it.area[0] + it.area[2]) / 2, it.area[1] + (it.area[3] - it.area[1]) / 6) }
            else -> error("act")
        }
        val before = item.checked
        val audio = probe.targetContext.getSystemService(android.media.AudioManager::class.java)
        val volume = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        val windowId = view.window.substringAfterLast('#').toIntOrNull()
        val actStart = SystemClock.uptimeMillis()
        val done = hands.perform(act, view, false)
        val doneMs = SystemClock.uptimeMillis() - actStart
        // How long the window the step acted in stays listed after the action, in 50 ms steps, up to 3 s.
        var goneMs = -1L
        while (SystemClock.uptimeMillis() - actStart < 3_000) {
            if (service.windows.none { it.id == windowId }) { goneMs = SystemClock.uptimeMillis() - actStart; break }
            SystemClock.sleep(50)
        }
        SystemClock.sleep(500)
        val after = runCatching { PhoneHands(service, { true }).observe() }.getOrNull()
        return JSONObject().put("act", act.toString()).put("done", done::class.simpleName)
            .put("before_app", view.app).put("before_window", view.window).put("after_app", after?.app ?: "")
            .put("after_window", after?.window ?: "").put("after_items", after?.items?.size ?: -1)
            .put("after_same", after?.items?.firstOrNull { it.role == item.role && it.text == item.text }?.let { "${it.text.take(24)}" } ?: "")
            .put("checked_before", before?.toString() ?: "").put("perform_ms", doneMs).put("window_gone_ms", goneMs)
            .put("media_volume", "$volume->${audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)}")
            .put("done_app", (done as? Done.Changed)?.view?.app ?: (done as? Done.Unchanged)?.view?.app ?: "")
    }
}
