package dev.airhand.phone

import android.app.Instrumentation
import android.app.UiAutomation
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Lab only, free: the call's own floating icon and mute button over whatever is in front. Muted, the icon still shows work,
 * an announced action still goes on, and the icon still stops it. Nothing is dispatched: the action is a counter.
 * The call is opened by the app itself, with the idle icon switched on: it stands at the same place and must give way.
 * An overlay drawn beside the app's call once had the idle icon on top of it, which took the tap meant for Stop.
 */
internal class MuteOverlayProbe(private val host: Instrumentation, private val ui: UiAutomation,
                                private val shell: (String) -> String, private val report: Bundle, private val times: Int = 1) {
    private val pkg = host.targetContext.packageName
    private val lines = mutableListOf<String>()
    private fun check(ok: Boolean, what: String) { lines += (if (ok) "ok " else "FAULT: ") + what }
    private fun area(id: String): Rect? = ui.windows.filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
        .mapNotNull { it.root }.filter { it.packageName == pkg }
        .flatMap { it.findAccessibilityNodeInfosByViewId("$pkg:id/$id") }
        .firstOrNull { it.isVisibleToUser }?.let { node -> Rect().also(node::getBoundsInScreen) }
    private fun tap(id: String) { val at = checkNotNull(area(id)) { "no $id" }; shell("input tap ${at.centerX()} ${at.centerY()}") }
    private fun until(ms: Long, pass: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (pass()) return true; Thread.sleep(40) }
        return false
    }
    /** SpokenHand's windows at the middle of the icon. */
    private fun over(): Int {
        val at = checkNotNull(area("live_stop"))
        return ui.windows.count { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && it.root?.packageName == pkg &&
            Rect().also(it::getBoundsInScreen).contains(at.centerX(), at.centerY()) }
    }
    private fun <T> onUi(step: () -> T): T { var out: Result<T>? = null; host.runOnMainSync { out = runCatching(step) }; return checkNotNull(out).getOrThrow() }

    private var muted = false
    private var stopped = 0L
    /** Stands in for the voice. The icon, its touches and the end of the call are the app's. */
    private inner class Call(private val to: SessionHost) : RunningSession {
        private var over = false
        override fun start() { VoiceCaptions.modelOnly = true; to.show(LiveEvent.Voice(VoiceAgentState.WORKING)) }
        override fun stop() {
            if (over) return
            over = true
            stopped = SystemClock.elapsedRealtime()
            VoiceCaptions.modelOnly = false
            to.ended()
        }
        override fun mute(on: Boolean) { muted = on; to.show(LiveEvent.Muted(on)) }
        override fun typed(words: String) = Unit
        override fun question(text: String) = Unit
        override fun result(result: AgentResult, recordingId: String?) = Unit
        override fun screenSwitched() = Unit
    }

    /** How many different pictures of the icon a second and a half shows. */
    private fun looks(): Int {
        val at = checkNotNull(area("live_stop"))
        return (1..6).map {
            Thread.sleep(170)
            val picture = checkNotNull(ui.takeScreenshot())
            val dots = IntArray(at.width() * at.height())
            picture.copy(android.graphics.Bitmap.Config.ARGB_8888, false).getPixels(dots, 0, at.width(), at.left, at.top, at.width(), at.height())
            dots.contentHashCode()
        }.toSet().size
    }

    fun run() {
        val services = shell("settings get secure enabled_accessibility_services")
        DriverProbe(host, ui, shell, report).enableService()
        val service = checkNotNull(PhoneService.active)
        val phone = host.targetContext.applicationContext as PhoneApp
        val shown = phone.showMuteButton
        val silent = phone.muteVoice
        phone.showMuteButton = true
        phone.muteVoice = false
        val hidden = phone.hideOrbAfterCall
        val idle = service.floating.enabled
        lateinit var live: LiveOverlay
        fun open(): Boolean {
            muted = false
            onUi { service.startSession() }
            live = PhoneService::class.java.getDeclaredField("sessionLive").apply { isAccessible = true }.get(service) as LiveOverlay
            return until(5_000) { area("live_mute") != null && area("live_stop") != null }
        }
        try {
            phone.hideOrbAfterCall = false
            PhoneService.testCall = { _, _, to -> Call(to) }
            onUi { service.floating.start() }
            check(until(3_000) { ui.windows.any { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && it.root?.packageName == pkg } }, "the idle icon is on")
            check(open(), "both buttons show")
            Thread.sleep(800)
            check(over() == 1, "the idle icon has given way (${over()} windows)")
            check(looks() > 1, "the icon moves while a task runs")
            tap("live_mute")
            check(until(2_000) { muted }, "the button mutes")
            Thread.sleep(400)
            check(looks() > 1, "the icon still moves while muted")
            /** One announced action; [during] runs once its announcement has started. */
            fun announce(during: () -> Unit = {}): Pair<Int, Done> {
                var went = 0
                val done = AtomicReference<Done>()
                val worker = thread {
                    done.set(live.spokenFinal(false) { true }.run("Calling Lab Pharmacy now", { true }) { valid ->
                        if (valid()) { went++; Done.Changed(ScreenView("lab", "Lab", emptyList())) } else Done.Refused("late", untouched = true)
                    })
                }
                check(until(6_000) { live.readback.active }, "the announcement starts")
                Thread.sleep(700)
                during()
                worker.join(20_000)
                return went to done.get()
            }
            announce().let { (went, done) -> check(went == 1, "muted before: the action goes on (${done.javaClass.simpleName})") }
            tap("live_mute"); until(2_000) { !muted }
            announce { tap("live_mute") }.let { (went, done) -> check(went == 1 && muted, "muted during the announcement: it goes on (${done.javaClass.simpleName})") }
            repeat(times) { n ->
                if (n > 0) { check(open(), "the next call opens"); Thread.sleep(800); tap("live_mute"); until(2_000) { muted } }
                var tapped = 0L
                stopped = 0
                val windows = over()
                announce { tap("live_stop"); tapped = SystemClock.elapsedRealtime() }.let { (went, _) ->
                    val ended = until(2_000) { stopped > 0 && !service.inSession }
                    // The time is counted from the end of the shell's tap, so it can be a little below zero.
                    check(went == 0 && ended && windows == 1, "muted: the icon stops it (went $went, call over $ended, $windows window, after ${stopped - tapped} ms)")
                }
                Thread.sleep(700)
            }
        } finally {
            onUi { service.endSession(); if (!idle) service.floating.stop() }
            PhoneService.testCall = null
            VoiceCaptions.modelOnly = false
            phone.hideOrbAfterCall = hidden
            phone.showMuteButton = shown
            phone.muteVoice = silent
            runCatching { phone.flushOptions() }
            runCatching { shell("settings put secure enabled_accessibility_services $services") }
            report.putString("mute_overlay", lines.joinToString("\n"))
        }
    }
}
