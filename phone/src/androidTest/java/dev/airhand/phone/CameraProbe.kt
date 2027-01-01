package dev.airhand.phone

import android.app.Instrumentation
import android.app.UiAutomation
import android.graphics.Rect
import android.hardware.camera2.CameraManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.airhand.DisplayGuard
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Lab only, free: the camera button and picture of a real session's overlay, over the Settings home page. The session
 * itself is empty: no microphone, model or network. The lab's cameras are drawn pictures. Scripted requests only open
 * a Settings page and go back.
 */
internal class CameraProbe(private val host: Instrumentation, private val ui: UiAutomation,
                           private val shell: (String) -> String, private val report: Bundle, private val times: Int = 1) {
    private val pkg = host.targetContext.packageName
    private val phone = host.targetContext.applicationContext as PhoneApp
    private val density = host.targetContext.resources.displayMetrics.density
    private val lines = mutableListOf<String>()
    private val busy: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun check(ok: Boolean, what: String) { lines += (if (ok) "ok " else "FAULT: ") + what }
    private fun node(id: String): AccessibilityNodeInfo? = ui.windows
        .filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
        .mapNotNull { it.root }.filter { it.packageName == pkg }
        .flatMap { it.findAccessibilityNodeInfosByViewId("$pkg:id/$id") }.firstOrNull { it.isVisibleToUser }
    private fun area(id: String): Rect? = node(id)?.let { n -> Rect().also(n::getBoundsInScreen) }
    private fun tap(x: Int, y: Int) { shell("input tap $x $y") }
    private fun tap(id: String) { until(2_000) { area(id) != null }; val at = checkNotNull(area(id)) { "no $id" }; tap(at.centerX(), at.centerY()) }
    private fun until(ms: Long, pass: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (pass()) return true; Thread.sleep(40) }
        return false
    }
    private fun front() = shell("dumpsys window").lineSequence().firstOrNull { "mCurrentFocus" in it }.orEmpty()
    private fun <T> onUi(action: () -> T): T {
        val out = AtomicReference<Result<T>>()
        host.runOnMainSync { out.set(runCatching(action)) }
        return out.get().getOrThrow()
    }

    /** Ends as the real voice session does: on Stop and when the screen goes off. */
    private inner class Empty(private val to: SessionHost) : RunningSession {
        private var guard: DisplayGuard? = null
        private var over = false
        override fun start() { VoiceCaptions.modelOnly = true; guard = DisplayGuard(phone, ::stop) }
        override fun stop() {
            if (over) return
            over = true
            guard?.close()
            VoiceCaptions.modelOnly = false
            to.ended()
        }
        override fun mute(on: Boolean) = to.show(LiveEvent.Muted(on))
        override fun typed(words: String) = Unit
        override fun question(text: String) = Unit
        override fun result(result: AgentResult, recordingId: String?) = Unit
        override fun screenSwitched() = Unit
    }

    private val service get() = checkNotNull(PhoneService.active)
    private fun open(): Boolean {
        onUi { service.startSession() }
        // The entry fades the buttons in. Only then they take a tap.
        return until(5_000) { node("live_mute")?.isClickable == true }.also { Thread.sleep(300) }
    }
    private fun end() { onUi { service.endSession() }; until(3_000) { area("live_stop") == null } }

    /** [dragOnly]: the drag of the small picture alone, for a quick look. */
    fun run(dragOnly: Boolean = false) {
        val services = shell("settings get secure enabled_accessibility_services")
        val saved = listOf(phone.showMuteButton, phone.showCameraButton, phone.muteVoice)
        val model = phone.voiceModel
        val choice = phone.engineChoice
        val places = listOf(false, true).map(phone::cameraPlace)
        val cameras = host.targetContext.getSystemService(CameraManager::class.java)
        val watch = object : CameraManager.AvailabilityCallback() {
            override fun onCameraAvailable(id: String) { busy -= id }
            override fun onCameraUnavailable(id: String) { busy += id }
        }
        try {
            DriverProbe(host, ui, shell, report).enableService()
            shell("pm grant $pkg android.permission.CAMERA")
            cameras.registerAvailabilityCallback(watch, Handler(Looper.getMainLooper()))
            PhoneService.testCall = { _, _, to -> Empty(to) }
            PhoneService.testBrain = { error("No task runs here") }
            phone.engineChoice = "combined-sol"
            phone.voiceModel = VoiceAgents.LIVE_2
            phone.showMuteButton = true
            phone.showCameraButton = true
            phone.muteVoice = false
            // The checks below touch rows of this page, whatever was in front before.
            home()
            for (screen in listOf(false, true)) phone.keepCameraPlace(screen, null)
            if (!dragOnly) {
                place(bottom = false)
                script()
                requests()
                keyboard()
            }
            drag()
        } catch (e: Throwable) {
            lines += "FAULT: ${e.javaClass.simpleName} ${e.message} ${e.stackTrace.take(3).joinToString { "${it.fileName}:${it.lineNumber}" }}"
        } finally {
            runCatching { end() }
            cameras.unregisterAvailabilityCallback(watch)
            PhoneService.testBrain = null
            VoiceCaptions.modelOnly = false
            phone.showMuteButton = saved[0]
            phone.showCameraButton = saved[1]
            phone.muteVoice = saved[2]
            phone.voiceModel = model
            phone.engineChoice = choice
            places.forEachIndexed { i, place -> phone.keepCameraPlace(i == 1, place) }
            runCatching { phone.flushOptions() }
            runCatching { shell("settings put secure enabled_accessibility_services $services") }
            report.putString("camera", lines.joinToString("\n"))
        }
    }

    private fun on(): Boolean = tap("live_camera").let { until(6_000) { busy.isNotEmpty() && area("live_camera_window") != null } }
    private fun released() = until(4_000) { busy.isEmpty() && area("live_camera_window") == null }

    /** A lab has one camera, unless it was started with tools/emulator -camera-front emulated. Then there is none to switch to. */
    private fun switched(before: Set<String>, button: String) {
        val all = host.targetContext.getSystemService(CameraManager::class.java)
        val sides = all.cameraIdList.mapNotNull { all.getCameraCharacteristics(it).get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) }.toSet()
        if (sides.size > 1) return check(until(6_000) { busy.isNotEmpty() && busy.toSet() != before }, "$button switches cameras")
        Thread.sleep(2_000)
        check(busy.toSet() == before, "$button leaves the only camera of this lab on")
    }

    private fun script() {
        val home = front()
        check(open(), "a call opens")
        val mic = checkNotNull(area("live_mute"))
        val icon = checkNotNull(area("live_stop"))
        val lens = checkNotNull(area("live_camera"))
        check(mic.right <= icon.left && lens.left >= icon.right, "microphone left of the icon, camera right")
        check(mic.width() == lens.width() && mic.height() == lens.height() && lens.width() >= (47.5f * density).toInt(), "same size, at least 48 dp")
        check(kotlin.math.abs((icon.left - mic.right) - (lens.left - icon.right)) <= 2, "the icon stays in the middle")
        check(busy.isEmpty() && area("live_camera_window") == null, "the camera is off when the call starts")
        check(on(), "one tap turns the camera on")
        check(node("live_camera")?.contentDescription == "Turn camera off", "the button says it turns the camera off")
        check(area("live_stop") == icon, "the icon has not moved")
        check(full(), "the picture fills the whole screen")
        check(area("live_mute") == mic && area("live_camera") == lens, "the buttons stay in place")
        val first = busy.toSet()
        tap("live_camera_turn")
        switched(first, "the corner button")
        tap(screen.width() / 4, screen.height() / 2)
        Thread.sleep(800)
        check(busy.isNotEmpty() && full(), "a tap on the full picture reaches no page")
        shell("input keyevent KEYCODE_BACK")
        check(released(), "Back closes the picture and releases the camera")
        check(until(2_000) { front() == home }, "the page underneath is as it was")
        check(on(), "on after Back")
        tap("live_camera")
        check(released() && until(2_000) { front() == home }, "a second tap on the button closes it too")
        check(on(), "it turns on again")
        onUi { phone.showCameraButton = false }
        check(released() && area("live_camera") == null, "hiding the button turns the camera off")
        check(area("live_stop") == icon && area("live_mute") == mic, "the icon and the microphone stay in place without it")
        onUi { phone.showCameraButton = true }
        check(until(2_000) { area("live_camera") != null } && busy.isEmpty(), "shown again, the camera is still off")
        onUi { phone.showMuteButton = false; service.cameraSetting() }
        check(until(2_000) { area("live_mute") == null } && area("live_stop") == icon, "the icon stays without the microphone button")
        onUi { phone.showMuteButton = true; service.cameraSetting() }
        check(until(2_000) { area("live_mute") != null } && on(), "on once more")
        end()
        check(released(), "the end of the call releases the camera")
        check(open() && busy.isEmpty() && area("live_camera_window") == null, "the next call starts with the camera off")
        check(on(), "on before the lock")
        shell("input keyevent KEYCODE_SLEEP")
        check(until(5_000) { busy.isEmpty() }, "locking the phone releases the camera")
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        Thread.sleep(1_500)
        end()
        announced()
    }

    private val screen get() = Rect(service.getSystemService(android.view.WindowManager::class.java).currentWindowMetrics.bounds)
    private fun full(ms: Long = 2_000) = until(ms) { area("live_camera_window") == screen }
    private fun small(ms: Long = 2_000) = until(ms) { area("live_camera_window")?.let { it.width() < screen.width() / 2 } == true }

    /** A planner of fixed steps, on what it is shown. */
    private fun ask(vararg steps: (ScreenView) -> Decision): Boolean {
        var at = 0
        var waits = 0
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "scripted", "Scripted", runs = Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) =
                if (view.items.isEmpty() && waits++ < 4) { Thread.sleep(600); Decision(Act.Wait, "Waiting for the page") } else try {
                    history.lastOrNull()?.result?.takeIf { "Refused" in it }?.let { lines += "step $at after: ${it.take(120)}" }
                    steps[minOf(at++, steps.lastIndex)](view)
                } catch (e: Throwable) {
                    lines += "FAULT: step ${at - 1}: ${e.message}"
                    Decision(Act.GiveUp("Lab step failed"), "Stopping")
                }
        }
        check(onUi { phone.lastAgent = null; service.beginAgent("Lab step", brain) }, "a request starts")
        return until(120_000) { onUi { phone.lastAgent != null && !service.busy } }.also {
            lines += "request ended ${onUi { phone.lastAgent?.state }} after $at steps"
        }
    }

    /**
     * The page's picture for the planner. Android refuses a second picture of a window within a third of a second. On the
     * lab that often hits right after a step, with or without a camera, and the step comes without one. Then a new look.
     */
    private fun pictured(view: ScreenView): ScreenView {
        var now = view
        for (n in 1..8) {
            if (now.picture != null) return now
            Thread.sleep(500)
            now = service.agentHands?.observe() ?: now
        }
        return now
    }
    private fun keep(name: String, view: ScreenView) {
        val shot = ui.takeScreenshot().copy(android.graphics.Bitmap.Config.ARGB_8888, false)
        java.io.File(phone.cacheDir, "proof-$name-screen.jpg").outputStream().use { shot.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }
        view.picture?.let { java.io.File(phone.cacheDir, "proof-$name-planner.jpg").writeBytes(it) }
    }

    private fun small(view: ScreenView) = view.picture?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }?.let { whole ->
        // The top edge has the clock.
        val body = android.graphics.Bitmap.createBitmap(whole, 0, whole.height / 12, whole.width, whole.height * 10 / 12)
        IntArray(32 * 32).also { android.graphics.Bitmap.createScaledBitmap(body, 32, 32, true).getPixels(it, 0, 32, 0, 0, 32, 32) }
    }
    /** The mean difference of two pictures, 0 to 255. */
    private fun apart(a: IntArray?, b: IntArray?): Int = if (a == null || b == null) 999 else
        a.indices.sumOf { i -> listOf(16, 8, 0).sumOf { s -> kotlin.math.abs((a[i] shr s and 255) - (b[i] shr s and 255)) } } / (a.size * 3)

    private fun home() {
        shell("am start -a android.settings.SETTINGS --activity-clear-task")
        Thread.sleep(2_000)
    }

    /** What Airhand reads and touches with its camera's picture on the screen. */
    private fun requests() {
        home()
        val row = "Network & internet"
        fun ScreenView.row() = checkNotNull(items.firstOrNull { row in it.text }) { "no row among ${items.size} items" }
        fun ScreenView.home() = items.any { row in it.text } && items.any { "Connected devices" in it.text }
        fun done(view: ScreenView) = Decision(Act.Finish("Done.", view.items.first { it.text.isNotBlank() }.text), "Done")
        // In the middle of the screen, where the small picture lies over the row.
        fun touch(view: ScreenView) = view.row().let { Decision(Act.TapAt(500, (it.area[1] + it.area[3]) / 2), "Opening it") }
        val back = Decision(Act.Back, "Going back")
        check(open(), "a call opens for requests")
        var plain: IntArray? = null
        var read = emptyList<String>()
        ask({ v -> plain = small(pictured(v)); read = v.items.map { it.text }; done(v) })
        check(plain != null && read.isNotEmpty(), "the page and its picture without the camera")
        check(on() && full(), "the camera is on for requests")
        // One camera through every size change: it is opened once.
        fun inner(of: Any, name: String) = of.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(of)
        val eye = inner(service, "sessionLive")?.let { inner(it, "camera") } as? CallCamera
        val opened = eye?.opened
        val focus = front()
        ask({ v ->
            check(v.items.map { it.text } == read, "behind the full picture the same page is read")
            val seen = pictured(v)
            val far = apart(plain, small(seen))
            keep("full", seen)
            if (far == 999) lines += "not compared: no picture of the page behind the full picture"
            else check(far <= 2, "and the page's picture shows no camera (difference $far)")
            check(full(300), "a request that only looks leaves the picture full")
            done(v)
        })
        check(full(300) && until(3_000) { front() == focus }, "it stays full, and Back works on it again")
        // At the top of the page nothing moves, so it can be compared with the page without the camera.
        val still = { _: ScreenView -> Decision(Act.Scroll(null, Direction.UP), "Scrolling up") }
        home()
        ask(still, { v ->
            check(small(), "the picture is small while Airhand works")
            check(busy.isNotEmpty(), "and the camera stays on")
            val seen = pictured(v)
            val far = apart(plain, small(seen))
            keep("small", seen)
            check(small(300), "it is still small after that look")
            if (far == 999) lines += "not compared: no picture of the page with the small picture up"
            else check(far <= 2, "with the small picture up, the page's picture shows no camera (difference $far)")
            area("live_camera_window")?.let { lines += "small ${(it.width() / density).toInt()}x${(it.height() / density).toInt()} dp" }
            touch(v)
        }, { v ->
            check(!v.home(), "a touch where the picture lies reaches the page")
            back
        }, { v -> check(v.home(), "Airhand's own Back goes to the page, not to the camera"); done(v) })
        check(small(300), "the page stays in view for a moment after the work")
        check(full(4_000) && until(3_000) { front() == focus }, "then the picture fills the screen by itself")
        home()
        var paused = false
        ask(still, { v ->
            check(small(), "small in the next request")
            val at = checkNotNull(area("live_camera_window"))
            tap(at.left + at.width() / 4, at.centerY())
            check(full(), "a tap on the small picture makes it full")
            paused = service.agentHands?.pause?.paused == true
            touch(v)
        }, { v ->
            check(!v.home(), "a touch reaches the page through the enlarged picture")
            check(full(300), "which stays full")
            done(v)
        })
        check(!paused, "enlarging does not pause the request")
        check(full(4_000), "full after it")
        home()
        // The owner drags the picture while Airhand works: onto the row it will touch.
        ask(still, { v ->
            val at = checkNotNull(area("live_camera_window"))
            val row = v.row().area
            val x = at.left + at.width() / 4; val y = at.top + at.height() / 4
            val toY = (row[1] + row[3]) / 2 * screen.height() / 1000
            shell("input swipe $x $y ${screen.width() / 2} $toY 400")
            Thread.sleep(300)
            val put = checkNotNull(area("live_camera_window"))
            check(put != at, "a drag in a request moves the picture ($at to $put)")
            check(service.agentHands?.pause?.paused == false, "and does not pause the request")
            check(small(300), "or make the picture full")
            touch(v)
        }, { v ->
            check(!v.home(), "Airhand's touch reaches the page where the owner put the picture")
            done(v)
        })
        for (each in listOf(false, true)) phone.keepCameraPlace(each, null)
        check(full(4_000), "full after the drags")
        home()
        ask({ v -> Decision(Act.Point(v.row().ref, "Here"), "It is here", following = listOf(done(v))) })
        check(small(3_000), "small while something is pointed out on the page")
        if (eye == null) lines += "openings not counted: the stand-in camera"
        else check(eye.opened == opened, "the camera was opened once for all of these sizes (${eye.opened - checkNotNull(opened)} more)")
        tap("live_camera")
        check(released(), "the camera goes off")
        end()
    }

    /** The full picture takes the focus for Back. A keyboard underneath must be there afterwards. */
    private fun keyboard() {
        fun shown() = "mInputShown=true" in shell("dumpsys input_method")
        shell("am start -a android.settings.APP_SEARCH_SETTINGS")
        if (!until(5_000) { shown() }) { lines += "keyboard not tested: none opened"; shell("input keyevent KEYCODE_HOME"); return }
        val before = front()
        check(open() && on() && full(), "the picture covers a page with a keyboard")
        tap("live_camera")
        check(released() && until(2_000) { front() == before } && shown(), "the page and its keyboard are as they were")
        end()
        home()
    }

    /** The spoken warning: the camera button is no Stop, and Stop works with the camera on, in both sizes. */
    private fun announced() {
        var ends = 0
        lateinit var live: LiveOverlay
        live = LiveOverlay(service, object : LiveOverlay.Listener {
            override fun onEnd() { ends++ }
            override fun onMute(on: Boolean) = Unit
            override fun onTyped(text: String) = Unit
        }, camera = onUi { LiveConnection.camera(service) })
        VoiceCaptions.modelOnly = true
        try {
            host.runOnMainSync { live.show(); live.on(LiveEvent.Voice(VoiceAgentState.WORKING)) }
            check(until(5_000) { area("live_camera") != null }, "the buttons show for the warning")
            fun announce(during: () -> Unit): Int {
                var went = 0
                val worker = thread {
                    live.spokenFinal(false) { true }.run("Calling Lab Pharmacy now", { true }) { valid ->
                        if (valid()) { went++; Done.Changed(ScreenView("lab", "Lab", emptyList())) } else Done.Refused("late", untouched = true)
                    }
                }
                check(until(6_000) { live.readback.active }, "the announcement starts")
                Thread.sleep(700)
                during()
                worker.join(20_000)
                return went
            }
            check(announce { tap("live_camera") } == 1, "turning the camera on during the warning: the action goes on")
            check(until(4_000) { busy.isNotEmpty() }, "and the camera is on")
            check(full(), "full during the next warnings")
            check(announce { } == 1, "full: the action goes on after its warning")
            check(announce { tap("live_camera_turn") } == 1, "full: switching the camera is no Stop")
            check(announce { tap("live_stop") } == 0 && until(2_000) { ends == 1 }, "full: the icon stops the action")
            check(announce { tap(screen.width() / 4, screen.height() / 2) } == 0, "full: a touch anywhere else stops it too")
            host.runOnMainSync { live.running(true); live.work(); live.released() }
            check(small(), "small during the next warnings")
            check(announce { } == 1, "small: the action goes on after its warning")
            check(announce { tap("live_stop") } == 0 && until(2_000) { ends == 2 }, "small: the icon stops the action")
            val at = checkNotNull(area("live_camera_window"))
            check(announce { tap(at.left + at.width() / 4, at.centerY()) } == 0, "small: a touch on the picture stops it too")
            check(full(), "and makes it full, as always")
            host.runOnMainSync { live.running(false); live.running(true); live.work(); live.released() }
            check(small(), "small again")
            val before = front()
            // On the row "Network & internet", which the lower part of the picture lies over.
            tap(at.left - (30 * density).toInt(), at.bottom - (24 * density).toInt())
            check(until(5_000) { front() != before }, "a tap beside the small picture reaches the page")
            home()
            check(busy.isNotEmpty(), "that tap left the camera on")
        } finally {
            host.runOnMainSync { live.close() }
            VoiceCaptions.modelOnly = false
        }
        check(until(4_000) { busy.isEmpty() }, "closing releases the camera")
    }

    /**
     * The pretend checkout of the lab's market: the small picture leaves the button Airhand is about to press and the
     * warning's words in view. The warning is real, its action is not: nothing is pressed.
     */
    private fun place(bottom: Boolean) {
        val name = if (bottom) "bottom" else "top"
        fun find(text: String) = ui.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.mapNotNull { it.root }
            .flatMap { it.findAccessibilityNodeInfosByText(text) }.firstOrNull { it.isVisibleToUser && it.text?.startsWith(text) == true }
        fun button(text: String): Rect { until(4_000) { find(text) != null }; return Rect().also { checkNotNull(find(text)) { "no $text" }.getBoundsInScreen(it) } }
        fun press(text: String, next: String) {
            repeat(3) {
                if (find(next) != null) return@repeat
                button(text).let { tap(it.centerX(), it.centerY()) }
                until(3_000) { find(next) != null }
            }
            Thread.sleep(700)
        }
        val lab = "dev.airhand.lab"
        shell("pm clear $lab")
        shell("am start -n $lab/.MarketActivity")
        press("Garden chair", next = "Add to basket"); press("Add to basket", next = "Go to checkout")
        var ends = 0
        lateinit var live: LiveOverlay
        live = LiveOverlay(service, object : LiveOverlay.Listener {
            override fun onEnd() { ends++ }
            override fun onMute(on: Boolean) = Unit
            override fun onTyped(text: String) = Unit
        }, camera = onUi { LiveConnection.camera(service) })
        VoiceCaptions.modelOnly = true
        val seen = java.util.Collections.synchronizedList(mutableListOf<Box>())
        var watching = true
        val watcher = thread { while (watching) { live.cameraAt?.let { if (seen.lastOrNull() != it) seen += it }; Thread.sleep(2) } }
        fun aim(text: String, control: Boolean = true): Rect {
            val at = button(text)
            // By position, as a planner that reads the picture taps.
            live.aim(if (control) Aim(at.box()) else Aim(Box(at.centerX() - 10, at.centerY() - 10, at.centerX() + 10, at.centerY() + 10), control = at.box()))
            live.released()
            Thread.sleep(250)
            return at
        }
        fun clear(what: String, target: Rect) {
            val picture = checkNotNull(area("live_camera_window")) { "no picture" }
            val words = area("live_caption")
            check(!Rect.intersects(picture, target), "$name: the picture leaves $what in view ($picture, $target)")
            check(words == null || !Rect.intersects(picture, words), "$name: and the words")
            check(!Rect.intersects(picture, checkNotNull(area("live_stop"))) && screen.contains(picture), "$name: and the icon")
        }
        try {
            host.runOnMainSync { live.show(); live.on(LiveEvent.Voice(VoiceAgentState.WORKING)) }
            check(until(5_000) { node("live_camera")?.isClickable == true }, "$name: the buttons show for the checkout")
            Thread.sleep(300)
            check(on() && full(), "$name: the camera is on for the checkout")
            host.runOnMainSync { live.running(true) }
            live.work(); live.released()
            check(small(), "$name: small on the basket page")
            seen.clear()
            clear("Go to checkout", aim("Go to checkout", control = false))
            check(seen.size <= 2, "$name: one move at most for it ($seen)")
            press("Go to checkout", next = "Pay 57 credits")
            seen.clear()
            val pay = aim("Pay 57 credits")
            clear("Pay", pay)
            aim("Pay 57 credits")
            check(seen.size <= 2, "$name: one move at most for Pay ($seen)")
            val place = area("live_camera_window")
            // With the icon at the bottom, words that first appear during a warning end it, with or without a camera: the
            // panel grows upward and the icon's place is wrong for a frame. So there they show before it starts.
            val said = LiveEvent.Said("Order Garden chair, 57 credits. Seller not shown.", model = true)
            if (bottom) { live.on(said); Thread.sleep(300) }
            var went = 0
            val worker = thread {
                live.spokenFinal(false) { true }.run(said.text, { true }) { _ ->
                    went++; Done.Refused("Lab: nothing is pressed", untouched = true) }
            }
            check(until(6_000) { live.readback.active }, "$name: the warning starts")
            if (!bottom) live.on(said)
            Thread.sleep(900)
            clear("Pay during the warning", pay)
            check(area("live_caption") != null, "$name: the warning's words show")
            java.io.File(phone.cacheDir, "place-$name-${if (screen.width() > screen.height() * 3 / 4) "open" else "cover"}.png").outputStream().use {
                ui.takeScreenshot().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            worker.join(20_000)
            check(went == 1 && ends == 0, "$name: the warning ran to its end")
            check(area("live_camera_window") == place, "$name: the picture stood still through the warning")
            // Back and forth between two buttons: it does not hop.
            aim("Back"); clear("Back", button("Back"))
            seen.clear()
            repeat(3) { aim("Pay 57 credits"); aim("Back") }
            clear("Back again", button("Back"))
            check(seen.size <= 2, "$name: no hopping between two buttons ($seen)")
            val here = checkNotNull(area("live_camera_window"))
            live.aim(Aim(here.box())); live.released()
            Thread.sleep(250)
            clear("a button where it stood", here)
            check(busy.isNotEmpty(), "$name: the camera ran on")
        } finally {
            watching = false
            watcher.join()
            host.runOnMainSync { live.close() }
            VoiceCaptions.modelOnly = false
        }
        check(until(4_000) { busy.isEmpty() }, "$name: closing releases the camera")
        home()
    }

    /** Fingers as the touch screen reports them: one place for each finger that is down. */
    private var began = 0L
    private fun touch(action: Int, vararg at: Pair<Float, Float>) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) began = now
        val ids = Array(at.size) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val spots = Array(at.size) { i -> MotionEvent.PointerCoords().apply { x = at[i].first; y = at[i].second; pressure = 1f; size = 1f } }
        val event = MotionEvent.obtain(began, now, action, at.size, ids, spots, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
        ui.injectInputEvent(event, true)
        event.recycle()
    }

    /**
     * The owner drags the small picture: it follows the finger, stays where it is put, makes room for a press and a
     * warning and goes back. The page, the task and Stop notice nothing of it.
     */
    private fun drag() {
        home()
        for (each in listOf(false, true)) phone.keepCameraPlace(each, null)
        val open = minOf(screen.width(), screen.height()) / density >= 600
        var ends = 0
        var outside = 0
        var quiet = 0
        lateinit var live: LiveOverlay
        fun at() = checkNotNull(live.cameraAt) { "no picture" }
        fun drawn(): Box? = area("live_camera_window")?.box()
        /** The app opens the call. Beside its own, an overlay of the test's had the idle icon on top of it. What the call hears is counted. */
        fun start() {
            check(open(), "drag: a call opens")
            live = PhoneService::class.java.getDeclaredField("sessionLive").apply { isAccessible = true }.get(service) as LiveOverlay
            LiveOverlay::class.java.getDeclaredField("listener").apply { isAccessible = true }.let { field ->
                val real = field.get(live) as LiveOverlay.Listener
                field.set(live, object : LiveOverlay.Listener by real {
                    override fun onEnd() { ends++; real.onEnd() }
                    override fun onTouchOutside() { outside++; real.onTouchOutside() }
                    override fun onQuiet() { quiet++; real.onQuiet() }
                })
            }
            onUi { live.on(LiveEvent.Voice(VoiceAgentState.WORKING)) }
            check(on(), "drag: the camera is on")
            onUi { live.running(true) }
            live.work(); live.released()
            check(small(10_000), "drag: the picture is small")
            // Drawn there and still, before a finger goes for it.
            check(until(5_000) { val drawn = drawn(); Thread.sleep(150); drawn != null && drawn == at() && drawn() == drawn }, "drag: and stands still")
        }
        /** The lab's two cameras differ in shape, so the picture's width can change with its corner in place. */
        fun near(a: Box?, b: Box) = a != null && kotlin.math.abs(a.left - b.left) <= 12 * density && kotlin.math.abs(a.top - b.top) <= 12 * density
        /** From the picture's upper part, clear of its button. Returns where the finger let go. */
        fun carry(dx: Int, dy: Int, up: Boolean = true, during: () -> Unit = {}): Pair<Float, Float> {
            val from = at()
            val x = from.left + from.width / 3f; val y = from.top + from.height / 3f
            touch(MotionEvent.ACTION_DOWN, x to y)
            for (n in 1..40) { touch(MotionEvent.ACTION_MOVE, x + dx * n / 40f to y + dy * n / 40f); Thread.sleep(12) }
            during()
            if (up) { touch(MotionEvent.ACTION_UP, x + dx to y + dy); Thread.sleep(250) }
            return x + dx to y + dy
        }
        fun row() = ui.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.mapNotNull { it.root }
            .flatMap { it.findAccessibilityNodeInfosByText("Network & internet") }.firstOrNull { it.isVisibleToUser }
            ?.let { n -> Rect().also(n::getBoundsInScreen) }
        VoiceCaptions.modelOnly = true
        try {
            start()
            val eye = live.javaClass.getDeclaredField("camera").apply { isAccessible = true }.get(live) as? CallCamera
            val opened = eye?.opened
            val icon = checkNotNull(area("live_stop"))
            val front = front()
            val page = checkNotNull(row()) { "no row" }
            val first = at()
            val tops = java.util.TreeSet<Int>()
            carry(-(first.left - (20 * density).toInt()), (260 * density).toInt()) {
                repeat(10) { onUi { live.iconTop() }?.let(tops::add); Thread.sleep(8) }
            }
            val put = at()
            check(kotlin.math.abs(put.left - (20 * density).toInt()) <= 2 && kotlin.math.abs(put.top - first.top - (260 * density).toInt()) <= 2,
                "drag: it is where the finger put it ($first to $put)")
            check(drawn() == put, "drag: and drawn there (${drawn()})")
            check(front() == front && row() == page, "drag: the page did not move or open anything")
            check(outside == 0 && quiet == 0 && ends == 0, "drag: it is no touch of the page, no hush and no Stop ($outside, $quiet, $ends)")
            check(area("live_stop") == icon && tops.size == 1, "drag: the icon did not move ($tops)")
            live.on(LiveEvent.Said("These words grow over several lines while the picture stays where the owner put it, whatever is said.", model = true))
            Thread.sleep(500)
            check(at() == put, "drag: growing words do not push it")
            carry(-2_000, 3_000)
            val low = at()
            check(low.left >= 0 && low.bottom <= screen.bottom && low.width == put.width && low.height == put.height, "drag: whole at the lower left edge ($low)")
            carry(3_000, 0)
            check(at().right <= screen.right && at().right > screen.right - 40 * density, "drag: whole at the right edge (${at()})")
            carry(icon.centerX() - at().centerX, icon.centerY() - at().centerY)
            check(at().overlap(icon.box()) == 0L && listOf("live_mute", "live_camera").mapNotNull { area(it) }.none { at().overlap(it.box()) > 0 },
                "drag: it keeps off the icon and its buttons (${at()})")
            // Over a row of the page, for the presses below.
            carry(page.left + page.width() / 2 - at().centerX, page.centerY() - at().centerY)
            var home = at()
            check(home.overlap(page.box()) > 0, "drag: put over a row ($home over $page)")
            val lens = busy.toSet()
            checkNotNull(area("live_camera_turn")).let { tap(it.centerX(), it.centerY()) }
            switched(lens, "drag: its button")
            Thread.sleep(500)
            check(near(at(), home) && small(300), "drag: that leaves it small and in place (${at()})")
            home = at()
            tap(home.left + home.width / 4, home.top + home.height / 4)
            check(full(), "drag: a tap makes it full")
            host.runOnMainSync { live.running(false); live.running(true) }
            live.work(); live.released()
            check(small() && until(1_000) { at() == home }, "drag: small again at the same place")

            // A press under it.
            live.aim(Aim(page.box()))
            Thread.sleep(150)
            val stepped = at()
            check(stepped.overlap(page.box()) == 0L, "drag: it steps aside for a press ($stepped)")
            live.released()
            check(until(3_000) { at() == home }, "drag: and goes back after it")
            // A few frames, until it is drawn there.
            Thread.sleep(200)
            // The finger on it: it does not move by itself. Let go, it makes room.
            carry(0, (30 * density).toInt(), up = false) {
                val there = at()
                live.aim(Aim(page.box()))
                Thread.sleep(200)
                check(at() == there, "drag: under the finger it stays, also for a press")
                live.giveWay(page.box())
            }.let { (x, y) ->
                touch(MotionEvent.ACTION_MOVE, x to y + 10 * density)
                check(at().top > home.top + 35 * density, "drag: the finger keeps it while Airhand's touch passes through (${at()})")
                touch(MotionEvent.ACTION_UP, x to y + 10 * density)
            }
            Thread.sleep(200)
            check(at().overlap(page.box()) == 0L, "drag: let go, it makes room")
            live.released()
            Thread.sleep(2_000)
            // A gesture that names no target passes through the picture too.
            carry(page.left + page.width() / 2 - at().centerX, page.centerY() - at().centerY)
            check(at().overlap(page.box()) > 0, "drag: over the row again")
            check(outside == 0 && quiet == 1 && ends == 0, "drag: of all that only the tap was a touch ($outside, $quiet, $ends)")
            live.giveWay(Box(page.centerX(), page.centerY(), page.centerX() + 1, page.centerY() + 1))
            tap(page.centerX(), page.centerY())
            check(until(4_000) { front() != front }, "drag: Airhand's touch reaches the page through it")
            live.released()
            home()
            // Had it landed on the picture, that would be full now. The warnings below need it small.
            if (full(300)) { onUi { live.running(false); live.running(true) }; live.work(); live.released(); small(5_000); quiet = 0; ends = 0 }

            if (eye != null) check(eye.opened == checkNotNull(opened) + 1, "drag: the camera was opened once more, for the switch (${eye.opened - opened} more)")

            // The warning. Its words come right under the icon.
            carry(icon.centerX() - at().centerX, icon.bottom + (10 * density).toInt() - at().top)
            val under = at()
            var went = 0
            var late: Long? = null
            fun warn(during: () -> Unit): Int {
                went = 0
                val said = LiveEvent.Said("Order Garden chair, 57 credits. Seller not shown.", model = true)
                val worker = thread { live.spokenFinal(false) { true }.run(said.text, { true }) { _ -> went++; Done.Refused("Lab: nothing is pressed", untouched = true) } }
                check(until(6_000) { live.readback.active }, "drag: the warning starts")
                val ticket = live.readback.currentTicket
                live.on(said)
                Thread.sleep(600)
                during()
                worker.join(20_000)
                late = ticket?.stopLate
                return went
            }
            quiet = 0
            repeat(times) { n ->
                if (n > 0) { carry(under.left - at().left, under.top - at().top); Thread.sleep(300) }
                fun dragged() = warn {
                    val words = checkNotNull(area("live_caption")) { "no words" }.box()
                    check(until(2_000) { at().overlap(words) == 0L }, "drag: the warning's words are in view (${at()}, $words)")
                    carry(0, (40 * density).toInt())
                    check(at().overlap(words) == 0L, "drag: also after a drag during it")
                }
                var done = dragged()
                // A lab that draws in software can stand still for half a second. Then the app rightly refuses, which says nothing about the drag.
                for (again in 1..2) if (done == 0 && late != null) {
                    lines += "again: Stop was not drawn for $late ms"
                    done = dragged()
                }
                check(done == 1, "drag: a drag during the warning stops nothing")
            }
            check(quiet == 0 && ends == 0, "drag: and hushes nothing")
            carry(under.left - at().left, under.top - at().top)
            Thread.sleep(300)
            check(until(2_000) { at().overlap(under) > 0 }, "drag: after the warning it can be under the icon again")
            // A second finger on Stop while the first one drags.
            var took = -1L
            check(warn {
                val (x, y) = carry(0, (120 * density).toInt(), up = false)
                val stop = icon.centerX().toFloat() to icon.centerY().toFloat()
                val since = SystemClock.elapsedRealtime()
                touch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), x to y, stop)
                if (until(1_000) { !live.readback.active || live.readback.currentTicket?.interrupted == true }) took = SystemClock.elapsedRealtime() - since
                touch(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), x to y, stop)
                touch(MotionEvent.ACTION_UP, x to y)
            } == 0 && until(2_000) { ends == 1 }, "drag: Stop works at once under a second finger ($took ms)")
            check(until(3_000) { !service.inSession && busy.isEmpty() }, "drag: and ends the call")

            // The next calls, and the other screen.
            start()
            carry(-3_000, (100 * density).toInt())
            val last = at()
            check(phone.cameraPlace(open) != null && phone.cameraPlace(!open) == null, "drag: the place is kept for this screen only")
            end()
            until(4_000) { busy.isEmpty() }
            start()
            check(near(at(), last), "drag: in the next call it is where it was ($last, ${at()})")
            shell("wm user-rotation lock 1")
            Thread.sleep(2_500)
            check(until(3_000) { live.cameraAt?.let { it.left >= 0 && it.top >= 0 && it.right <= screen.right && it.bottom <= screen.bottom && it.width < screen.width() / 2 } == true },
                "drag: in view after turning the phone (${live.cameraAt} in $screen)")
            shell("wm user-rotation lock 0")
            Thread.sleep(2_500)
            check(until(3_000) { near(live.cameraAt, last) }, "drag: and back at its place (${live.cameraAt})")
            // The other screen in the middle of a call: its own place, which is the usual one so far.
            shell("cmd device_state state ${if (open) 0 else 2}")
            Thread.sleep(3_000)
            check(until(3_000) { live.cameraAt?.let { it.right <= screen.right && it.bottom <= screen.bottom && it.width < screen.width() / 2 &&
                kotlin.math.abs(it.centerX - screen.centerX()) <= 4 } == true }, "drag: on the other screen it starts under the icon (${live.cameraAt} in $screen)")
            shell("cmd device_state state ${if (open) 2 else 0}")
            Thread.sleep(3_000)
            check(until(3_000) { near(live.cameraAt, last) }, "drag: and on this one it is where it was (${live.cameraAt})")
        } finally {
            shell("wm user-rotation free")
            end()
        }
        check(until(4_000) { busy.isEmpty() }, "drag: closing releases the camera")
        home()
    }
}
