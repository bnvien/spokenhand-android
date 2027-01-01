package dev.airhand.phone

import android.app.Instrumentation
import android.app.UiAutomation
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.atomic.AtomicReference

/**
 * Lab only, free: presses the Stop icon a set time after Airhand's own tap, touch, swipe or typing has gone out, over the
 * synthetic Lab Touch page. The task must stop and the page under the icon must get no touch. Without a press ("none")
 * it reports how long the step took to settle.
 */
internal class StopTouchProbe(private val host: Instrumentation, private val automation: UiAutomation,
                              private val shell: (String) -> String, private val report: Bundle) {
    private val ctx = host.targetContext
    private val service get() = PhoneService.active
    private fun <T> onUi(action: () -> T): T {
        val result = AtomicReference<Result<T>>()
        host.runOnMainSync { result.set(runCatching(action)) }
        return result.get().getOrThrow()
    }
    private fun until(ms: Long, step: Long = 50, pass: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (pass()) return true; Thread.sleep(step) }
        return false
    }
    private fun icon(): android.graphics.Rect? = automation.windows
        .filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
        .mapNotNull { it.root }.filter { it.packageName == ctx.packageName }
        .flatMap { it.findAccessibilityNodeInfosByViewId(ctx.packageName + ":id/live_stop") }
        .firstOrNull { it.isVisibleToUser }?.let { n -> android.graphics.Rect().also(n::getBoundsInScreen) }

    private fun press(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        fun event(action: Int, time: Long) = android.view.MotionEvent.obtain(down, time, action, x, y, 0)
            .apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }
        automation.injectInputEvent(event(android.view.MotionEvent.ACTION_DOWN, down), false)
        Thread.sleep(60)
        automation.injectInputEvent(event(android.view.MotionEvent.ACTION_UP, down + 60), false)
    }

    /** One step of [kind], then nothing: the scripted planner waits, so no later step's touch is in the way. */
    private fun brain(kind: String) = object : Brain {
        override val info = EngineInfo(Part.BRAIN, "scripted", "Scripted", runs = Runs.PHONE)
        /** The next step is being chosen: the screen after the action has settled. */
        @Volatile var after = false
        /** Opened by the probe once it has found the icon and is watching for the action. */
        val ready = java.util.concurrent.CountDownLatch(1)
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String): Decision {
            if (history.isNotEmpty()) {
                after = true
                while (permit.active()) Thread.sleep(20)
                return Decision(Act.GiveUp("Stopped"), "Stopped")
            }
            // The step goes out only when the probe is watching for it.
            ready.await(8, java.util.concurrent.TimeUnit.SECONDS)
            fun item(text: String) = view.items.first { it.text.equals(text, true) || it.hint == text }
            val next = item("Next").area
            return Decision(when (kind) {
                "tap" -> Act.Tap(item("Next").ref)
                "touch" -> Act.TapAt((next[0] + next[2]) / 2, (next[1] + next[3]) / 2)
                "scroll" -> Act.Scroll(null, Direction.DOWN)
                "type" -> Act.Type(item("Lab field").ref, "Lab words")
                else -> error("kind")
            }, "Step")
        }
    }

    fun run(kinds: List<String>, delays: List<Long?>, times: Int) {
        val oldServices = shell("settings get secure enabled_accessibility_services")
        val rows = mutableListOf<String>()
        val phone = ctx.applicationContext as PhoneApp
        val oldShare = phone.shareScreen
        try {
            DriverProbe(host, automation, shell, report).enableService()
            phone.shareScreen = true
            for (kind in kinds) for (delay in delays) {
                var stopped = 0; var under = 0; var bad = 0
                val settles = mutableListOf<Long>()
                repeat(times) {
                    shell("am start -S -W -n dev.airhand.lab/.TouchActivity")
                    Thread.sleep(900)
                    // The last trial's pill leaves first. Under a pill that lets touches through, it would take the press.
                    until(8_000) { icon() == null }
                    shell("logcat -c")
                    val planner = brain(kind)
                    PhoneService.testBrain = { planner }
                    check(onUi { checkNotNull(service).beginAgent("Lab step", planner) })
                    var at: android.graphics.Rect? = null
                    until(3_000) { icon() != null }
                    // Where it rests, not where it slides in.
                    Thread.sleep(500)
                    at = icon()
                    val hands = service?.agentHands
                    val before = hands?.lastActMs
                    planner.ready.countDown()
                    if (hands == null || at == null || !until(6_000, 2) { hands.lastActMs != before }) {
                        android.util.Log.i("AirhandStopProbe", "bad $kind hands=${hands != null} icon=$at busy=${onUi { service?.busy }}")
                        bad++; onUi { service?.cancel() }; return@repeat }
                    val done = SystemClock.elapsedRealtime()
                    if (delay == null) {
                        until(6_000, 5) { planner.after }
                        settles += SystemClock.elapsedRealtime() - done
                    } else {
                        Thread.sleep((delay - (SystemClock.elapsedRealtime() - done)).coerceAtLeast(0))
                        press(at!!.exactCenterX(), at!!.exactCenterY())
                        if (until(1_500) { onUi { service?.busy == false } }) stopped++
                        else {
                            val now = icon()
                            // Late, or not at all?
                            val late = until(4_000) { onUi { service?.busy == false } }
                            android.util.Log.i("AirhandStopProbe", "missed $kind +$delay icon=$at now=$now after=${planner.after} " +
                                "late=$late waited=${SystemClock.elapsedRealtime() - done} act_ms=${hands.lastActMs} settle_ms=${hands.lastSettleMs}")
                        }
                        Thread.sleep(150)
                        // Airhand's own touch by position or swipe reaches the page once. Any other one came through the icon.
                        val own = if (kind == "touch" || kind == "scroll") 1 else 0
                        if (Regex("down \\d+").findAll(shell("logcat -d -v brief -s LabTouch")).count() > own) under++
                    }
                    onUi { if (service?.busy == true) service?.cancel() }
                    until(3_000) { onUi { service?.busy == false } }
                    Thread.sleep(300)
                }
                rows += if (delay == null) "$kind settle_ms=" + settles.sorted().joinToString(",") + " bad=$bad"
                    else "$kind +$delay ms: stopped=$stopped/$times under=$under bad=$bad"
                android.util.Log.i("AirhandStopProbe", rows.last())
            }
        } finally {
            runCatching { onUi { if (service?.busy == true) service?.cancel() } }
            PhoneService.testBrain = null
            phone.shareScreen = oldShare
            runCatching { phone.flushOptions() }
            runCatching { shell("settings put secure enabled_accessibility_services $oldServices") }
            report.putString("stop_touch", rows.joinToString("\n"))
        }
    }
}
