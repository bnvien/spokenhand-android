package dev.airhand.phone

import android.animation.ValueAnimator
import android.content.ComponentCallbacks
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Insets
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowMetrics
import android.view.accessibility.AccessibilityManager
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import dev.airhand.Guides
import dev.airhand.screenAvailable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Everything the person sees during a live session: the pill, the pointer and what is pointed out.
 * Give it an accessibility service to show it over any app.
 *
 * [on] and [aim] are safe from any thread. Call [show] and [close] on the main thread.
 * Nothing here decides or performs an action on the screen.
 */
internal class LiveOverlay(
    context: Context, private val listener: Listener,
    private val windowType: Int = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
    private val wave: SessionWave? = null,
    /** Only a voice call that can use the camera has one. */
    private val camera: LiveCamera? = null
) {
    /** Always called on the main thread. */
    interface Listener {
        /** End the session. Call [close] when it has ended. */
        fun onEnd()
        /** Asks for a change. Confirm it with [LiveEvent.Muted]. */
        fun onMute(on: Boolean)
        fun onTyped(text: String)
        /** "Continue now" while paused. */
        fun onContinue() {}
        fun onMarksCleared() {}
        /** A warning begins, so what was drawn over the page went. */
        fun onUndrawn() {}
        /** A touch outside the overlay. Airhand's own injected gestures arrive here too, so check that first. */
        fun onTouchOutside() {}
        /** A finger landed on the pill: stop speaking. */
        fun onPillTouched() {}
        /** Any touch outside the pill, also while typing. Ends speech that plays outside a session. */
        fun onQuiet() {}
        /** The overlay was laid out again for a new screen and dropped its marks. */
        fun onRebuilt() {}
    }

    private val context = ContextThemeWrapper(context, android.R.style.Theme_Material_Light_NoActionBar)
    private val wm = context.getSystemService(WindowManager::class.java)
    private val access = context.getSystemService(AccessibilityManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    // Closing drops timers only. A waiting caller's request still runs and gets its answer.
    private val timers = Handler(Looper.getMainLooper())
    private val density get() = context.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density + .5f).toInt()

    private var view = LiveView()
    private val clock = ReadingClock(SystemClock::uptimeMillis)
    private var marks = emptyList<Mark>()
    private var drawn: LiveEvent.Drawn? = null
    private var stage: CameraStage? = null
    private var size = CameraSize()
    /** Airhand is about to touch the page: the picture takes no touches until that is over. */
    private var stageAway = false
    /** Where the camera's picture is on the screen, or null. Read from any thread. */
    @Volatile var cameraAt: Box? = null
        private set
    /** Where it was before that, and until when a touch can still land on it there. */
    @Volatile private var cameraWas: Pair<Box, Long>? = null
    /** The owner's finger is on the small picture. It moves only with that finger. */
    private var held: Held? = null
    private class Held(val from: Box, val free: Box, val row: Box) { var moved = false }
    /** The full picture has the focus, so the page behind it does not. Read from any thread. */
    @Volatile var cameraFocus = false
        private set
    private var keyboard: Box? = null
    private var ink: LiveInk? = null
    @Volatile private var pill: LivePill? = null
    // Read by aim() on a worker thread.
    @Volatile private var pillAt = Box(0, 0, 0, 0)
    /** All it covers while it moves or changes its size, and until when a touch can still land on it there. */
    @Volatile private var pillWas: Pair<Box, Long>? = null
    /** Where the pill takes touches now, or null. A swipe never starts there. Read from any thread. */
    val barAt: Box? get() = pillWas?.takeIf { SystemClock.uptimeMillis() < it.second }?.first ?: pillAt.takeUnless { it.empty }
    /** The icon and the small buttons beside it, on the screen. No final touch is made there. Read from any thread. */
    val buttonsAt: List<Box> get() = pill?.buttons.orEmpty()
    // Where the person left the pill, as a share of the free space, so it survives folding.
    private var homeX = .5f
    private var homeY = 0f
    private var open = false
    private var typing = false
    private var dragging = false
    private var aimed: Box? = null
    /** What Airhand is about to press or has just pressed. The camera's small picture leaves it in view. */
    private var target: Box? = null
    /** Where the small picture stands when its usual place under the icon would hide something. */
    private var aside: Box? = null
    private var slide: ValueAnimator? = null
    private var known = Configuration(context.resources.configuration)

    val showing get() = pill != null
    val readback = ReadbackWindow()
    private val preparedSpeech = AtomicReference<AndroidReadback.Connection?>()

    fun spokenFinal(voice: Boolean, warning: ModelVoiceWarning? = null, allowed: () -> Boolean): SpokenFinal {
        val app = context.applicationContext as PhoneApp
        // The voice model speaks the warning when this phone can check what actually played.
        // Without that capability the local speech path speaks it, as in 1.6.0, unless the
        // fallback is switched off (then the action is refused).
        fun modelVoice() = ModelWarning.modelVoice(warning)
        // Begin Android's asynchronous bind during planning. Only play() can
        // take the connection and synthesize, after Stop is visible. A model-voice warning
        // that cannot be verified falls back to this voice, so bind it then too.
        if (Languages.now.announces && (!modelVoice() || ModelWarning.LOCAL_WARNING_FALLBACK) && preparedSpeech.get() == null && !app.muteVoice) {
            runCatching { AndroidReadback.Connection(app) }.getOrNull()?.let {
                if (!preparedSpeech.compareAndSet(null, it)) it.close()
            }
        }
        return SpokenFinal(readback, SystemClock::elapsedRealtime, Thread::sleep, ::restoreStop,
            audible = { words, ticket, valid ->
                if (ticket.modelVoice && warning != null) warning.speak(words, ticket, valid)
                else AndroidReadback(app, voice, preparedSpeech).play(words, ticket, valid)
            },
            available = allowed,
            unavailableCause = { if ((context.applicationContext as PhoneApp).muteVoice) "mute" else "session_unavailable" },
            beforeTap = { pill?.let(::usableStop) == true }, feedback = true, modelVoice = ::modelVoice)
    }

    private fun usableStop(panel: LivePill): Boolean {
        if (pill !== panel || !panel.usableStop() || !context.screenAvailable()) return false
        // The window's visible rect alone cannot rule out an icon sliding under the keyboard.
        val ime = panel.rootWindowInsets?.getInsets(WindowInsets.Type.ime())?.bottom ?: 0
        return LivePlacement.stopClear(panel.iconDisc(), wm.currentWindowMetrics.bounds.box(), keyboard, ime)
    }

    /** Verify Stop on main after traversal, then on each frame through the cancellation window. */
    private fun restoreStop(ticket: ReadbackWindow.Ticket): Boolean {
        val ready = CountDownLatch(1)
        post {
            val panel = pill
            if (!readback.owns(ticket)) return@post ready.countDown()
            if (panel == null) {
                readback.stopFrame(ticket, false, SystemClock.elapsedRealtime())
                return@post ready.countDown()
            }
            // The first warning can come during entry. Stop must draw in the touchable
            // window before either the announcement or its interruption feedback can start.
            wave?.cancel()
            (context.applicationContext as PhoneApp).beQuiet()
            timers.removeCallbacks(passDone)
            panel.way(emptyList())
            stageAway = false
            if (drawn != null) { drawn = null; refresh(); listener.onUndrawn() }
            // The owner's place can be over the warning's words.
            if (camera != null) { timers.removeCallbacks(warned); timers.postDelayed(warned, WARNED_MS) }
            if (ownPlace() != null) refresh()
            stageFlags()
            val params = panel.layoutParams as WindowManager.LayoutParams
            params.flags = pillFlags()
            if (runCatching { wm.updateViewLayout(panel, params) }.isFailure) {
                ticket.interrupted = true
                return@post ready.countDown()
            }
            val frame = object : Runnable {
                override fun run() {
                    if (!readback.owns(ticket)) return
                    readback.stopFrame(ticket, usableStop(panel), SystemClock.elapsedRealtime())
                    if (readback.owns(ticket)) panel.postOnAnimation(this)
                    ready.countDown()
                }
            }
            panel.postOnAnimation { panel.postOnAnimation(frame) }
        }
        return ready.await(1, TimeUnit.SECONDS) && readback.stopReady(ticket, SystemClock.elapsedRealtime())
    }

    private fun post(step: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) step() else main.post(step)
    }

    // ---- What callers use

    fun show() {
        if (showing) return
        view = LiveView(muted = view.muted)
        marks = emptyList()
        drawn = null
        aimed = null
        target = null
        aside = null
        size = CameraSize()
        known = Configuration(context.resources.configuration)
        context.registerComponentCallbacks(folds)
        camera?.changed = { refresh() }
        camera?.failed = ::tell
        attach()
        // Standalone task panels and attach() after a rebuild are not session starts.
        wave?.enter(checkNotNull(ink), checkNotNull(pill))
    }

    fun close() {
        val disc = if (wave != null) pill?.iconDisc() else null
        val leaving = ink?.takeIf {
            disc != null && it.isShown && it.windowVisibility == View.VISIBLE && it.alpha > 0f && context.screenAvailable()
        }
        // Transfer only the existing pass-through layer. Remove controls before starting the exit.
        val mute = if (leaving != null && ValueAnimator.areAnimatorsEnabled())
            pill?.departingButtons() else null
        if (leaving != null) ink = null
        interrupt()
        camera?.changed = {}
        camera?.off()
        preparedSpeech.getAndSet(null)?.let { runCatching { it.close() } }
        timers.removeCallbacksAndMessages(null)
        runCatching { context.unregisterComponentCallbacks(folds) }
        detach()
        covered = false
        marks = emptyList()
        keyboard = null
        open = false
        if (leaving != null && wave != null && disc != null) {
            leaving.clearForDeparture()
            wave.leave(leaving, disc, mute) { runCatching { wm.removeViewImmediate(leaving) } }
        }
    }

    /**
     * The phone went dark or was locked while the call goes on. Android would draw these windows over the lock screen,
     * words and all, so they go. What they show and the mute state stay for [uncover].
     */
    fun cover() = post {
        if (!showing) return@post
        covered = true
        clock.hidden()
        draft = pill?.draft()
        camera?.lock()
        detach()
    }
    private var covered = false
    /** What the owner had typed when the phone went dark. */
    private var draft: String? = null
    fun uncover() = post {
        if (!covered) return@post
        covered = false
        clock.seen()
        known = Configuration(context.resources.configuration)
        runCatching { attach() }
        draft?.let { pill?.draft(it) }
        draft = null
    }

    /** The camera button was shown or hidden in Setup › Calls. A hidden button leaves no camera on. */
    fun cameraSetting() = post {
        if (!cameraShown()) camera?.off()
        refresh()
    }

    internal fun iconTop() = pill?.iconDisc()?.top

    /** A request started or ended. The camera's picture gives the page its focus back, and later fills the screen again. */
    fun running(on: Boolean) = post {
        if (camera == null || size.running == on) return@post
        size = if (on) size.begun() else size.ended()
        if (on) target = null
        timers.removeCallbacks(rest)
        if (!on) timers.postDelayed(rest, REST_MS)
        refresh()
    }

    /**
     * Airhand is about to act on the phone: the camera's picture becomes small. A full picture takes no touches until
     * [released], and off the main thread this returns once a touch can no longer land on it. The small one keeps the
     * owner's touches, for a drag, and makes way for each gesture that would land on it ([giveWay]).
     */
    fun work() {
        if (camera == null) return
        val done = CountDownLatch(1)
        val wait = java.util.concurrent.atomic.AtomicBoolean()
        post {
            val full = cameraFull()
            size = size.acted()
            timers.removeCallbacks(rest)
            if (!size.running && held == null) timers.postDelayed(rest, PASS_MS)
            if (cameraOn() && full) {
                stageAway = true
                timers.removeCallbacks(passDone)
                timers.postDelayed(passDone, PASS_MS)
                wait.set(true)
                refresh()
            }
            done.countDown()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) return
        done.await(300, TimeUnit.MILLISECONDS)
        if (wait.get()) SystemClock.sleep(AWAY_MS)
    }

    /**
     * Airhand's finger is about to move within [reach], and touches [spots]: where it goes down, and where it lets go of something. If
     * the camera's picture is in reach, or was a moment ago, it takes no touches until [released]. The pill always takes them, also
     * during the gesture, so that Stop works at every moment: only on those spots, a few pixels wide, it lets a touch through until then
     * ([LivePill.way]). Off the main thread this returns once Android says that the touch lands on the page, and where nothing of
     * Airhand's lies at once. A phone may not say so: then an ordinary finger goes out after a moment all the same. False: a final one,
     * which must not go out on a guess.
     */
    fun giveWay(reach: Box, spots: List<Box> = listOf(reach)): Boolean {
        val near = reach.grow(dp(8))
        val was = cameraWas?.takeIf { SystemClock.uptimeMillis() < it.second }?.first
        val onPicture = camera != null && listOfNotNull(cameraAt, was).any { it.overlap(near) > 0 }
        val onPill = barAt?.let { bar -> spots.any { bar.overlap(it.grow(dp(8))) > 0 } } == true
        val began = SystemClock.uptimeMillis()
        val touch = touches.incrementAndGet()
        val done = CountDownLatch(1)
        // Also where the pill is not: its words may grow over the spot before the finger comes.
        post {
            if (touch <= over) return@post done.countDown()
            pill?.way(spots.map { it.grow(WAY) })
            if (onPicture) { stageAway = true; stageFlags() }
            timers.removeCallbacks(passDone)
            timers.postDelayed(passDone, PASS_MS)
            // Two frames later all that was asked of Android is on its way to it, in this order.
            pill?.run { postOnAnimation { postOnAnimation { done.countDown() } } } ?: done.countDown()
        }
        if (!onPill && !onPicture || Looper.myLooper() == Looper.getMainLooper()) return true
        done.await(1, TimeUnit.SECONDS)
        // How long it takes depends on how busy the phone is: 12 ms, and seconds on a lab that stood still. So it is seen, not guessed.
        val service = (context as ContextThemeWrapper).baseContext as? android.accessibilityservice.AccessibilityService
            ?: return true.also { SystemClock.sleep(AWAY_MS) }
        val final = readback.active
        fun after(told: String) = TimingLog.i("AirhandTiming", "Way through own window ms=${SystemClock.uptimeMillis() - began} told=$told final=$final")
        if (!final && !tells) {
            SystemClock.sleep(UNTOLD_MS)
            after("never")
            return true
        }
        val until = SystemClock.uptimeMillis() + if (final) SEEN_MS else TOLD_MS
        var seen = 0
        // Twice, a frame apart: a window that grows is told in more than one step.
        while (seen < 2) {
            if (SystemClock.uptimeMillis() >= until) {
                after("no")
                if (final) return false
                tells = false
                TimingLog.i("AirhandTiming", "This phone does not tell the way through")
                return true
            }
            seen = if (letsThrough(service, spots)) seen + 1 else 0
            SystemClock.sleep(FRAME_MS)
        }
        after("yes")
        return true
    }

    /** Android knows the pill as it stands now, words that have just grown included, and gives no touch on [spots] to a window of Airhand's. */
    private fun letsThrough(service: android.accessibilityservice.AccessibilityService, spots: List<Box>): Boolean {
        if (testUntold) return false
        service.clearCache()
        fun Box.on(spot: Box) = spot.centerX in left until right && spot.centerY in top until bottom
        val own = service.windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && it.title?.startsWith(APP_NAME) == true }
        val known = pillAt.let { at -> own.any { window ->
            val there = Rect().also(window::getBoundsInScreen).box()
            spots.all { there.on(it) == at.on(it) }
        } }
        return known && own.none { window -> android.graphics.Region().also(window::getRegionInScreen).let { taken -> spots.any { taken.contains(it.centerX, it.centerY) } } }
    }

    private val rest = Runnable { size = size.rested(); refresh() }
    /** The warning is over: the picture goes back to the owner's place. */
    private val warned = object : Runnable {
        override fun run() { if (readback.active) timers.postDelayed(this, WARNED_MS) else refresh() }
    }
    private fun cameraOn() = cameraShown() && camera?.state != LiveCamera.State.OFF
    private fun cameraFull() = cameraOn() && held == null && size.full(marks.isNotEmpty() || drawn != null)

    /** The folded and the unfolded screen each keep the owner's place for the small picture. */
    private fun unfolded() = wm.currentWindowMetrics.bounds.let { minOf(it.width(), it.height()) } >= dp(600)
    private fun ownPlace() = if (camera == null) null else (context.applicationContext as? PhoneApp)?.cameraPlace(unfolded())

    private fun cameraShown() = CameraButton.shown(camera, (context.applicationContext as PhoneApp).showCameraButton)

    /** In the call's own words, for a few seconds. Android drops a toast from an app that may not notify. */
    fun tell(line: String) = post { if (showing) receive(LiveEvent.Said(line, localReply = true)) }

    fun on(event: LiveEvent) {
        // Lab only: every event the pill receives, in the order it receives them.
        PhoneService.testEvents?.invoke(event)
        // The session recorder keeps what the pill shows. It never changes or delays the event.
        if (event !is LiveEvent.Mapping) (context.applicationContext as? PhoneApp)?.recorder?.observe(event)
        post { receive(event) }
    }

    /**
     * Sends the pointer to the place Airhand is about to touch and moves the pill off it.
     * Returns how many milliseconds to wait before acting, so that the touch cannot land on the pill.
     */
    fun aim(aim: Aim): Long {
        // Four taps on a YouTube player landed on this window, whose touch area is larger than the
        // pill, and the last one hung up the call. A finger that goes down on it is let through ([giveWay]), and only there.
        val generation = readback.aimToken()
        val touch = touches.incrementAndGet()
        val applied = CountDownLatch(1)
        post {
            if (!readback.allowsAim(generation)) return@post applied.countDown()
            if (touch <= over) return@post applied.countDown()
            reaching = true
            timers.removeCallbacks(passDone)
            timers.postDelayed(passDone, PASS_MS)
            if (showing) {
                aimed = LivePlacement.touched(aim, free(), dp(28))
                // The camera's picture makes room before the pointer shows, and so before a warning. A swipe presses nothing.
                val press = aim.touch.dx == 0 && aim.touch.dy == 0
                target = if (press) LivePlacement.touched(aim.copy(area = aim.control ?: aim.area), free(), dp(28)).grow(dp(8)) else null
                if (size.running) size = size.acted()
                val from = pillAt
                val stood = cameraAt
                refresh()
                // Preparation may precede touch by an arbitrary interval.
                // Reserve the area now. Only accepted scrolls draw a trail.
                val layer = ink
                val goal = aimed
                val point = Runnable { if (ink === layer && aimed === goal) layer?.aim(aim, from) }
                when {
                    !press || cameraFull() -> layer?.hidePointer()
                    // The picture's window is drawn at its new place two frames later. Only then the pointer sets off.
                    layer != null && stood != cameraAt -> { layer.hidePointer(); layer.postOnAnimation { layer.postOnAnimation(point) } }
                    else -> point.run()
                }
                timers.removeCallbacks(aimDone)
                timers.postDelayed(aimDone, AIM_MS)
            }
            applied.countDown()
        }
        if (Looper.myLooper() != Looper.getMainLooper()) applied.await(150, TimeUnit.MILLISECONDS)
        // Act at once unless the pill is under the touch and has to move out of the way first.
        val clear = pillAt.empty || pillAt.overlap(aim.area.grow(dp(28))) == 0L
        return when {
            clear -> 0
            ValueAnimator.areAnimatorsEnabled() -> LiveInk.TRAVEL_MS + 60
            else -> 80
        }
    }

    fun scroll(motion: ScrollMotion) = post { if (!cameraFull()) ink?.scroll(motion) }

    /** Opens or closes typing, as a tap on the pill does. */
    fun tools(open: Boolean) = post { setTools(open); refresh() }

    /** What to tell the request that begins now about the card its first words closed. Told once. Main thread only. */
    fun closedCard(): String? {
        val told = view.closed?.told(clock.now())
        view = view.copy(closed = null)
        return told
    }

    /** Withdraws a warning that no longer applies, for example after a spoken correction. */
    fun withdraw() = post { interrupt() }

    // ---- Events

    private fun receive(event: LiveEvent) {
        val now = clock.now()
        // When a task ends, the touch pointer leaves the screen. Marks stay: when the owner asks
        // Airhand to show or mark something, the marks are the answer; they go with the next request.
        if (event is LiveEvent.Result || event == LiveEvent.Listening) {
            ink?.hidePointer()
            timers.removeCallbacks(aimDone)
            aimed = null
        }
        if (VoiceCaptions.hidden(event)) {
            if (view.replacesCard(event)) {
                view = view.replaceCard(now)
                refresh()
            }
            return
        }
        when (event) {
            is LiveEvent.Level -> { pill?.bars?.level = event.value; pill?.voiceLevel(event.value); return }
            is LiveEvent.Keyboard -> {
                if (keyboard == event.area) return
                keyboard = event.area?.takeUnless { it.empty }
            }
            is LiveEvent.Marks -> {
                timers.removeCallbacks(marksStale)
                marks = event.marks.filterNot { it.area.empty }.distinctBy { it.id }
                // The dot shows where Airhand touched. Next to a mark it would look like one more answer.
                if (marks.isNotEmpty()) {
                    ink?.hidePointer()
                    size = size.copy(enlarged = false)
                }
            }
            is LiveEvent.Drawn -> {
                drawn = event.takeIf { it.drawing != null }
                if (drawn != null) { ink?.hidePointer(); size = size.copy(enlarged = false) }
            }
            LiveEvent.ScreenChanged -> {
                if (marks.isNotEmpty() && !timers.hasCallbacks(marksStale)) timers.postDelayed(marksStale, STALE_MS)
                return
            }
            else -> {
                if (event is LiveEvent.Paused) interrupt()
                view = view.on(event, now, ::reading)
                if (event is LiveEvent.Result) displayedRecording = event.recordingId.takeIf { event.text.isNotBlank() }
                else if (event is LiveEvent.Heard || event is LiveEvent.Thinking || event is LiveEvent.Working)
                    displayedRecording = null
            }
        }
        refresh()
    }

    /** Android's "time to read" setting can ask for longer than the usual reading time. */
    private fun reading(text: String): Long = access.getRecommendedTimeoutMillis(
        LiveView.readingTime(text).toInt(), AccessibilityManager.FLAG_CONTENT_TEXT).toLong()

    private val expire = Runnable {
        view = view.tick(clock.now(), ::reading)
        refresh()
    }
    private val marksStale = Runnable { clearMarks() }
    private val aimDone = Runnable { aimed = null; refresh() }
    /** A touch is on its way, and the camera's picture keeps off its target. It changes nothing about who gets the owner's touches. */
    private var reaching = false
    private val passDone = Runnable {
        pill?.way(emptyList())
        if (reaching || stageAway) { reaching = false; stageAway = false; refresh() }
    }

    private val touches = java.util.concurrent.atomic.AtomicInteger()
    /** The last touch that is over. What was asked for it and has not run yet must not let touches through any more. */
    @Volatile private var over = 0

    /** Airhand's touch is over. The pill takes the owner's touches again, ahead of the other work waiting on main. */
    fun released() {
        over = touches.get()
        val now = Runnable { timers.removeCallbacks(passDone); passDone.run() }
        if (Looper.myLooper() == Looper.getMainLooper()) now.run() else main.postAtFrontOfQueue(now)
    }

    private fun clearMarks() {
        if (marks.isEmpty()) return
        marks = emptyList()
        refresh()
        listener.onMarksCleared()
    }

    private fun interrupt() = readback.interrupt()

    // ---- Windows

    private fun params(flags: Int) = WindowManager.LayoutParams(0, 0, windowType,
        flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.START
        fitInsetsTypes = 0
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        windowAnimations = 0
        // Android would carry a moved window across the screen, and the icon at the bottom with it.
        setCanPlayMoveAnimation(false)
        title = "$APP_NAME live"
    }

    private fun attach() {
        // First, so that everything else is in front of the picture.
        if (camera != null) {
            val under = CameraStage(context, camera, stageActions)
            wm.addView(under, params(0).apply {
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                width = 1
                height = 1
                title = "$APP_NAME camera"
            })
            stage = under
            stageFlags()
        }
        val layer = LiveInk(context)
        wm.addView(layer, params(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE).apply {
            width = WindowManager.LayoutParams.MATCH_PARENT
            height = WindowManager.LayoutParams.MATCH_PARENT
        })
        ink = layer
        layer.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (ink === layer && (r - l != or - ol || b - t != ob - ot)) timers.post { refresh() }
        }
        val panel = LivePill(context, actions, camera)
        var previousBars: Insets? = null
        var previousIme = 0
        panel.setOnApplyWindowInsetsListener { _, insets ->
            // Insets can change without resizing a full-screen ink layer.
            val bars = insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
            if (wave != null && pill === panel && (previousBars != null && bars != previousBars || ime != previousIme)) {
                timers.post { if (pill === panel) refresh() }
            }
            previousBars = bars
            previousIme = ime
            insets
        }
        try {
            wm.addView(panel, params(pillFlags()).apply {
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                width = 1
                height = 1
            })
        } catch (e: RuntimeException) {
            detach()
            throw e
        }
        pill = panel
        pillAt = Box(0, 0, 0, 0)
        refresh()
    }

    private fun detach() {
        readback.interrupt()
        if (ink != null) wave?.cancel()
        slide?.cancel()
        slide = null
        leaveTyping()
        pill?.let { runCatching { wm.removeViewImmediate(it) } }
        ink?.let { runCatching { wm.removeViewImmediate(it) } }
        backFor(false)
        stage?.let { runCatching { wm.removeViewImmediate(it) } }
        pill = null
        pillAt = Box(0, 0, 0, 0)
        pillWas = null
        ink = null
        stage = null
        reaching = false
        stageAway = false
        held = null
        cameraAt = null
        cameraWas = null
        cameraFocus = false
    }

    // Split touches: Stop works at once while another finger drags the camera's picture.
    private fun pillFlags() = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
        WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
        (if (typing) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or
        // The screen stays on for the whole call. There is no silence limit:
        // a quiet call stays open, screen on, until goodbye, Stop, a hang-up or the session length in Setup.
        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON

    // ---- The camera's picture

    private val stageActions = object : CameraStage.Actions {
        // The page was not touched, so its task goes on. Speech, a warning and its action stop, as at any touch.
        override fun touched() { interrupt(); listener.onQuiet(); listener.onPillTouched() }
        override fun turn() { camera?.turn() }
        override fun enlarge() { if (cameraOn()) { size = size.copy(enlarged = true); refresh() } }
        override fun back() { camera?.off() }
        override fun hold() {
            val panel = pill ?: return
            val from = cameraAt ?: return
            val row = panel.iconRow()
            held = Held(from, free(), Box(pillAt.left + row.left, pillAt.top + row.top, pillAt.left + row.right, pillAt.top + row.bottom))
            timers.removeCallbacks(rest)
        }
        override fun drag(dx: Int, dy: Int) {
            val held = held ?: return
            val under = stage ?: return
            if (cameraAt == null || !cameraOn()) return
            val at = held.from
            val spot = LivePlacement.dragged(Box(at.left + dx, at.top + dy, at.right + dx, at.bottom + dy), held.free, held.row, dp(8))
            val first = !held.moved
            held.moved = true
            // Only the window moves with the finger. The icon's panel is laid out once, without room for the picture.
            if (spot != cameraAt) {
                val params = under.layoutParams as WindowManager.LayoutParams
                params.x = spot.left
                params.y = spot.top
                stood(spot)
                if (under.isAttachedToWindow) runCatching { wm.updateViewLayout(under, params) }
            }
            if (first) refresh()
        }
        override fun drop() {
            val last = held ?: return
            held = null
            val at = cameraAt
            if (last.moved && at != null) {
                (context.applicationContext as? PhoneApp)?.keepCameraPlace(unfolded(), LivePlacement.share(at, area()))
                aside = null
            }
            timers.removeCallbacks(rest)
            if (!size.running) timers.postDelayed(rest, REST_MS)
            refresh()
        }
    }

    private fun stood(box: Box?) {
        val old = cameraAt
        if (old == box) return
        if (old != null) cameraWas = old to SystemClock.uptimeMillis() + AWAY_MS
        cameraAt = box
    }
    private val closeCamera = OnBackInvokedCallback { stageActions.back() }
    private var backOn = false

    private fun backFor(on: Boolean) {
        val under = stage ?: return
        if (backOn == on) return
        val to = under.findOnBackInvokedDispatcher() ?: return
        if (on) to.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, closeCamera)
        else to.unregisterOnBackInvokedCallback(closeCamera)
        backOn = on
    }

    /** Puts the picture at [box], or out of sight. Null while the camera is on only hides it, so the camera runs on. */
    private fun placeStage(box: Box?, full: Boolean, metrics: WindowMetrics) {
        val under = stage ?: return
        if (!cameraOn()) under.clear() else if (box != null) {
            val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val gap = dp(12)
            under.show(full, Gravity.BOTTOM or Gravity.RIGHT,
                Rect(bars.left + gap, bars.top + gap, bars.right + gap, bars.bottom + gap))
        }
        stood(box?.takeIf { cameraOn() })
        val focus = full && box != null && !typing && size.focus(marks.isNotEmpty())
        val params = under.layoutParams as WindowManager.LayoutParams
        val alpha = if (box == null) 0f else 1f
        if (box != null && (params.x != box.left || params.y != box.top || params.width != box.width || params.height != box.height) ||
            params.alpha != alpha) {
            if (box != null) { params.x = box.left; params.y = box.top; params.width = box.width; params.height = box.height }
            params.alpha = alpha
            // stageFlags() sends both in one update.
            params.flags = 0
        }
        cameraFocus = focus
        stageFlags()
        backFor(focus)
    }

    /** Whether the picture takes touches and the focus now. */
    private fun stageFlags() {
        val under = stage ?: return
        val params = under.layoutParams as WindowManager.LayoutParams
        val flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or
            // With the focus it leaves a keyboard under it as it was.
            (if (cameraFocus) WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or
            (if (!stageTakes()) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0)
        if (params.flags == flags) return
        params.flags = flags
        if (under.isAttachedToWindow || under.parent != null) runCatching { wm.updateViewLayout(under, params) }
    }

    /** The picture takes the owner's touches. Airhand's own never land on it: see [work] and [giveWay]. */
    private fun stageTakes() = cameraAt != null && !stageAway

    /** The screen without system bars, the camera cutout and a margin. */
    private fun area(metrics: WindowMetrics = wm.currentWindowMetrics): Box = metrics.room(dp(LivePlacement.EDGE_DP))

    /** That without the keyboard. */
    private fun free(metrics: WindowMetrics = wm.currentWindowMetrics): Box {
        val edge = dp(LivePlacement.EDGE_DP)
        val b = metrics.bounds
        val area = area(metrics)
        // Between tasks there is no accessibility keyboard event.
        val ime = if (wave != null && keyboard == null)
            pill?.rootWindowInsets?.getInsets(WindowInsets.Type.ime())?.bottom ?: 0 else 0
        val keys = if (ime > 0) Box(b.left, b.bottom - ime, b.right, b.bottom) else keyboard
        return LivePlacement.aboveKeys(area, keys, edge, dp(96))
    }

    /** Draws the current state and moves things out of the way. */
    private fun refresh() {
        val panel = pill ?: return
        timers.removeCallbacks(expire)
        if (view.until != 0L) timers.postDelayed(expire, (view.until - clock.now()).coerceAtLeast(0))
        val metrics = wm.currentWindowMetrics
        val free = free(metrics = metrics)
        // The icon and all that hangs on it begin higher, on the line of the chat's round buttons.
        val standing = free.copy(top = metrics.iconTop(dp(66), density))
        fun wide(area: Box) = minOf(dp(400), area.width)
        val avoid = listOfNotNull(aimed) + marks.map { LivePlacement.outline(it, density) }
        if (!cameraOn() && size.enlarged) size = size.copy(enlarged = false)
        val fullCamera = cameraFull()
        if (fullCamera || !cameraOn())
            placeStage(if (fullCamera) metrics.bounds.box() else null, fullCamera, metrics)

        val wasAnchored = anchored
        val smallCamera = cameraOn() && !fullCamera
        if (fullCamera || !cameraOn()) aside = null
        // The owner's place, once there is one. Then the words are right under the icon, wherever the picture is.
        val own = if (smallCamera) ownPlace() else null
        var beside = aside != null || own != null || held?.moved == true
        fun measure(folded: Boolean): Box {
            anchored = false
            panel.show(view, marks, open, folded, free.height, smallCamera && !beside)
            val wide = if (open || view.card && !folded) View.MeasureSpec.EXACTLY else View.MeasureSpec.AT_MOST
            val width = if (view.detail != null && !folded)
                AnswerLayout.width(free.width, density) else wide(free)
            panel.measure(View.MeasureSpec.makeMeasureSpec(width, wide), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            if (dragging) return Box(pillAt.left, pillAt.top, pillAt.left + panel.measuredWidth, pillAt.top + panel.measuredHeight)
            // One icon. The running icon sits exactly where the floating button was.
            // The icon stays at the top centre and never moves; its words grow downward.
            if (!open && (VoiceCaptions.modelOnly && view.detail == null || !(view.card && !folded))) {
                // A fixed width: growing words wrap onto new lines inside it, so the window never changes width
                // and the icon never shifts sideways.
                panel.alignCenter()
                anchored = true
                panel.measure(View.MeasureSpec.makeMeasureSpec(wide(free), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                val at = panel.iconOffset()
                return LivePlacement.iconPanel(standing, Guides.orbOnScreen(metrics.bounds)?.box(), metrics.bounds.centerY(),
                    panel.measuredWidth, panel.measuredHeight, at.x, at.y)
            }
            // While typing, stay at the top, which no keyboard covers.
            return LivePlacement.pill(panel.measuredWidth, panel.measuredHeight, homeX, if (typing) 0f else homeY, standing, avoid, dp(10))
        }
        var folded = false
        var place: Box? = null
        var spot = measure(folded = false)
        // An answer card that cannot get out of the way folds until the action is over.
        if (view.card && aimed != null && avoid.any { spot.overlap(it) > 0 }) {
            folded = true
            spot = measure(folded = true)
        }
        if (smallCamera && held == null) {
            val outlines = marks.map { LivePlacement.outline(it, density) }
            val targets = listOfNotNull(target) + outlines
            fun Box.shown() = Box(spot.left + left, spot.top + top, spot.left + right, spot.top + bottom)
            // The room of the icon and its words, so that growing words never reach the picture.
            fun words() = if (anchored) panel.wordsRoom().shown() else null
            fun taken() = words()?.let { Box(minOf(spot.left, it.left), minOf(spot.top, it.top), maxOf(spot.right, it.right), maxOf(spot.bottom, it.bottom)) } ?: spot
            val now = aside
            if (own != null) {
                val (width, height) = panel.cameraSize()
                val home = LivePlacement.own(own, width, height, area(metrics), free, panel.iconRow().shown(), dp(8))
                // It makes room for a press and its warning, then goes back. Ordinary words never move it; an open panel does.
                val warning = readback.active
                val pressed = target.takeIf { aimed != null || reaching || warning }
                aside = LivePlacement.aside(home, now, free, listOfNotNull(pressed) + outlines,
                    if (warning || !anchored) taken() else null, taken(), dp(8))
                place = aside ?: home
            }
            val stays = own != null || now != null && now.width to now.height == panel.cameraSize() && !LivePlacement.hides(now, null, targets + taken()) && now in free
            if (!stays) {
                if (beside) { beside = false; spot = measure(folded) }
                val usual = panel.cameraSpot()?.shown()
                aside = null
                if (usual != null && LivePlacement.hides(usual, words(), targets)) {
                    beside = true
                    spot = measure(folded)
                    aside = LivePlacement.picture(usual, now, free, targets, taken(), dp(8))
                }
            }
        }
        if (!move(panel, spot, still = wasAnchored && anchored)) return
        if (smallCamera && held == null) placeStage(place ?: aside ?: panel.cameraSpot()?.let {
            Box(spot.left + it.left, spot.top + it.top, spot.left + it.right, spot.top + it.bottom) }, full = false, metrics)
        panel.under(cameraAt.takeIf { smallCamera && beside })
        // What is pointed out is on the page, which the full picture hides.
        ink?.mark(if (fullCamera) emptyList() else marks, free)
        ink?.drawing = drawn?.takeUnless { fullCamera }?.let { painter(it, metrics) }
    }

    /** Over the app's own window alone: never over a bar or a panel of the system, or the keyboard. This panel, with Stop and all words, is a window in front of it. */
    private fun painter(what: LiveEvent.Drawn, metrics: WindowMetrics): (android.graphics.Canvas) -> Unit {
        val all = metrics.bounds
        val room = LivePlacement.aboveKeys(metrics.room(0), keyboard, 0, 0)
        return { canvas ->
            canvas.clipRect(room.left, room.top, room.right, room.bottom)
            if (what.front.size == 4) what.front.let { (l, t, r, b) -> canvas.clipRect(l, t, r, b) }
            for ((l, t, r, b) in what.holes.filter { it.size == 4 }) canvas.clipOutRect(l * all.width() / 1000, t * all.height() / 1000, r * all.width() / 1000, b * all.height() / 1000)
            what.drawing?.let { DrawingInk.draw(canvas, it, all.width(), all.height(), density) }
        }
    }

    /** The panel is placed by its icon, which never moves. */
    private var anchored = false

    /** False when Android refused the new place. [still]: the icon keeps its place while the panel grows or shrinks around
     * it, as the camera window opens above an icon at the bottom. A slide would carry the icon, and Stop, along. */
    private fun move(panel: LivePill, spot: Box, still: Boolean): Boolean {
        val params = panel.layoutParams as WindowManager.LayoutParams
        val first = params.width <= 1
        val sized = params.width != spot.width || params.height != spot.height
        val flags = pillFlags()
        slide?.cancel()
        slide = null
        barAt?.takeIf { it != spot }?.let { old ->
            pillWas = Box(minOf(old.left, spot.left), minOf(old.top, spot.top), maxOf(old.right, spot.right), maxOf(old.bottom, spot.bottom)) to
                SystemClock.uptimeMillis() + SLIDE_MS + AWAY_MS
        }
        pillAt = spot
        if (first || still || dragging || view.detail != null || !ValueAnimator.areAnimatorsEnabled() ||
            params.x == spot.left && params.y == spot.top) {
            if (sized || params.x != spot.left || params.y != spot.top || params.flags != flags) {
                params.width = spot.width
                params.height = spot.height
                params.x = spot.left
                params.y = spot.top
                params.flags = flags
                return runCatching { wm.updateViewLayout(panel, params) }.isSuccess
            }
            return true
        }
        val fromX = params.x
        val fromY = params.y
        params.width = spot.width
        params.height = spot.height
        params.flags = flags
        slide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SLIDE_MS
            addUpdateListener {
                val part = it.animatedFraction
                params.x = (fromX + (spot.left - fromX) * part).toInt()
                params.y = (fromY + (spot.top - fromY) * part).toInt()
                if (panel.isAttachedToWindow) runCatching { wm.updateViewLayout(panel, params) }
                panel.moved()
            }
            start()
        }
        return true
    }

    // ---- Touches on the overlay

    private var displayedRecording: String? = null
    private var flagged: String? = null
    private var noted: String? = null

    private val actions = object : LivePill.Actions {
        override fun stop() { readback.interrupt(); listener.onEnd() }
        override fun touched() { readback.interrupt(); listener.onPillTouched() }
        override fun mute(on: Boolean) = listener.onMute(on)
        override fun camera(on: Boolean) {
            val camera = camera ?: return
            when {
                !on -> camera.off()
                CameraAskActivity.allowed(context) -> camera.on()
                else -> CameraAskActivity.ask(context) { allowed ->
                    // The call can be over, or the button hidden, by the time the question is answered.
                    if (!showing || !cameraShown()) return@ask
                    if (allowed) camera.on() else tell(CameraButton.REFUSED)
                }
            }
        }
        override fun resume() = listener.onContinue()
        override fun clearMarks() = this@LiveOverlay.clearMarks()
        override fun dismissCard() { view = view.dismissCard(); refresh() }
        override fun pinCard() {
            if (view.detail == null) { view = view.pin(); timers.removeCallbacks(expire) }
        }
        override fun tools(open: Boolean) { setTools(open); refresh() }
        override fun typing() = startTyping()
        override fun typed(text: String) {
            readback.interrupt()
            setTools(false)
            refresh()
            listener.onTyped(text)
        }
        override fun otherEnd() { homeY = if (homeY < .5f) 1f else 0f; refresh() }
        override fun flagState(): Int {
            val recorder = (context.applicationContext as? PhoneApp)?.recorder ?: return 0
            val last = displayedRecording?.takeIf { it == recorder.last } ?: return 0
            return when {
                !recorder.enabled() -> 0
                flagged != last -> 1
                noted != last -> 2
                else -> 0
            }
        }
        // Flagging only marks the stored recording, on the recorder's own thread. The note is a separate screen
        // the owner opens with a second tap.
        override fun flag() {
            val recorder = (context.applicationContext as? PhoneApp)?.recorder ?: return
            val last = displayedRecording?.takeIf { it == recorder.last } ?: return
            if (flagged != last) {
                flagged = last
                recorder.flag(last)
            } else {
                noted = last
                // Shut down the live microphone and discard late callbacks
                // before handing the note to a different input surface.
                listener.onEnd()
                FlagNoteActivity.open(context, last)
                return
            }
            refresh()
        }
        override fun outside(x: Int, y: Int) {
            // Airhand's own picture takes this touch itself.
            if (stageTakes() && cameraAt?.contains(Box(x, y, x, y)) == true) return
            // Any touch ends a spoken answer at once, also while typing.
            listener.onQuiet()
            // Any touch elsewhere during a warning is the person's. Do not act over it.
            interrupt()
            if (!typing) listener.onTouchOutside()
        }

        override fun drag(dx: Int, dy: Int, done: Boolean) {
            // The icon is fixed at the top centre.
            if (true) return
            val free = free()
            val roomX = (free.width - pillAt.width).coerceAtLeast(0)
            val roomY = (free.height - pillAt.height).coerceAtLeast(0)
            val x = (pillAt.left + dx).coerceIn(free.left, free.left + roomX)
            val y = (pillAt.top + dy).coerceIn(free.top, free.top + roomY)
            pillAt = Box(x, y, x + pillAt.width, y + pillAt.height)
            if (roomX > 0) homeX = (x - free.left) / roomX.toFloat()
            if (roomY > 0) homeY = (y - free.top) / roomY.toFloat()
            dragging = !done
            refresh()
        }
    }

    private fun setTools(show: Boolean) {
        open = show
        if (!show) leaveTyping()
    }

    private val back = OnBackInvokedCallback { actions.tools(false) }

    private fun startTyping() {
        val panel = pill ?: return
        if (typing || !open) return
        typing = true
        refresh()
        panel.findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
        // The window can only ask for the keyboard once it has focus.
        fun ask(tries: Int) {
            if (!typing || pill !== panel) return
            if (panel.hasWindowFocus()) panel.focusField()
            else if (tries > 0) timers.postDelayed({ ask(tries - 1) }, 50)
        }
        ask(20)
    }

    private fun leaveTyping() {
        if (!typing) return
        typing = false
        pill?.leaveField()
        pill?.findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(back)
    }

    // ---- Folding, rotation, font size

    private val folds = object : ComponentCallbacks {
        override fun onConfigurationChanged(config: Configuration) {
            val change = known.diff(config)
            known = Configuration(config)
            if (change and REBUILD == 0) return
            // Old places mean nothing on a new screen. The words and the person's draft stay.
            interrupt()
            marks = emptyList()
            drawn = null
            keyboard = null
            aimed = null
            target = null
            aside = null
            dragging = false
            timers.post {
                val draft = pill?.draft() ?: return@post
                detach()
                runCatching { attach() }
                pill?.draft(draft)
                timers.postDelayed({ refresh() }, 300)
                android.util.Log.i("AirhandMarks", "Overlay rebuilt")
                listener.onRebuilt()
            }
        }
        @Deprecated("Required by ComponentCallbacks")
        override fun onLowMemory() = Unit
    }

    companion object {
        private const val SLIDE_MS = 160L
        private const val AIM_MS = 1_500L
        /** A touch prepared but never dispatched still gives the pill back. */
        private const val PASS_MS = 4_000L
        private const val STALE_MS = 500L
        /** After a request the page stays in view this long before the camera's picture covers it again. */
        private const val REST_MS = 1_200L
        /** Until Android sends a touch to the page instead of our window, where nobody can ask it. */
        private const val AWAY_MS = 80L
        /** The longest wait of a final finger for Android to say so, and of any other. */
        private const val SEEN_MS = 1_500L
        private const val TOLD_MS = 400L
        private const val FRAME_MS = 20L
        /** Whether this phone's list of windows tells the way through. Once it did not, for as long as the app runs, every finger but a final
         * one waits [UNTOLD_MS] instead. */
        @Volatile internal var tells = true
        private const val UNTOLD_MS = 150L
        /** Lab tests only: a phone that does not tell. */
        @Volatile internal var testUntold = false
        /** Pixels around the spot of Airhand's finger where the pill lets a touch through. An owner's finger that hits it is unlikely. */
        private const val WAY = 3
        private const val WARNED_MS = 200L
        private const val REBUILD = ActivityInfo.CONFIG_SCREEN_SIZE or ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE or
            ActivityInfo.CONFIG_ORIENTATION or ActivityInfo.CONFIG_DENSITY or ActivityInfo.CONFIG_FONT_SCALE or
            ActivityInfo.CONFIG_LOCALE or ActivityInfo.CONFIG_LAYOUT_DIRECTION
    }
}

internal fun Rect.box() = Box(left, top, right, bottom)
