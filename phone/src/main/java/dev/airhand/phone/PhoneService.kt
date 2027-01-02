package dev.airhand.phone

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import dev.airhand.DisplayGuard
import dev.airhand.screenAvailable
import java.lang.ref.WeakReference

class PhoneService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var display: DisplayGuard
    private val phone get() = application as PhoneApp
    internal val floating by lazy { FloatingVoice(this) }
    internal val busy get() = agentRun != null || mapWork != null
    /** A general request paused on its question. */
    internal val waitingForAnswer get() = agentRun?.question != null

    /** One general request carried out by the agent loop on this service's hands. */
    private class AgentRun(val loop: AgentLoop, val hands: PhoneHands, val live: LiveOverlay, val permit: AccessWindow,
                           val transcript: String, val context: AgentContext, private val capture: Recording?,
                           /** The conversation it belongs to. After a reset its late results are dropped. */
                           val conversation: Long) {
        val recording get() = capture?.takeUnless { context.privateRequest }
        @Volatile var question: String? = null
        /** It deleted something from Memory, so this conversation is replaced once the owner has the answer. */
        @Volatile var forgot = false
    }
    @Volatile private var agentRun: AgentRun? = null
        set(value) { field = value; sessionLive?.running(value != null) }
    /** An open live session: its overlay lasts between tasks. */
    @Volatile private var session: RunningSession? = null
        set(value) { field = value; phone.callChanged() }
    private var sessionChoice: EngineChoice? = null
    @Volatile private var sessionLive: LiveOverlay? = null
    private val sessionWave = SessionWave { floating.drawIdleIcon(it) }
    private var sessionHands: PhoneHands? = null
    private var sessionPermit: AccessWindow? = null
    private var sessionExecutor: AgentExecutor? = null
    private var sessionApps: List<String> = emptyList()
    /** The view an all-in-one model last saw through look(), so execute() checks its step against it. */
    @Volatile private var sessionView: ScreenView? = null
    internal val inSession get() = session != null
    /** A request given while the previous task was still stopping. */
    @Volatile private var latestTurn = Long.MIN_VALUE
    @Volatile private var liveRun: String? = null
    private var toolsTurn = Long.MIN_VALUE
    /** Someone is speaking in the session. A final action waits for it. */
    @Volatile private var speakingNow = false
    @Volatile private var speechStarts = 0L
    /** The live session's record of final actions and its waiting request. Replaced, never cleared, on a reset. */
    private var currentMemory: SessionMemory? = null
    private val memory: SessionMemory get() = currentMemory ?: SessionMemory(phone.thread).also { currentMemory = it }
    /** Counts resets. A run, a reflex or a callback of an earlier conversation writes nothing into this one. */
    @Volatile private var conversation = 0L
    /** The notice for the fresh session a reset opens once the stopped request has ended. */
    private var reopenWith: String? = null
    /** The owner had muted the call that the fresh one replaces. */
    private var reopenMuted = false
    internal val held: () -> Boolean = { speakingNow }
    /** Puts what requests saw into the maps, while nothing runs and nobody speaks. */
    internal val learner by lazy { UseLearner(phone) { !busy && !speakingNow && !acting && (session as? VoiceSession)?.resting != false } }
    private val liveApproval = LiveApproval()
    private val agentThread by lazy { java.util.concurrent.Executors.newSingleThreadExecutor() }
    /** The question a running agent asked, for measuring. */
    internal val agentQuestion get() = agentRun?.question

    /** The hands of the running agent, for measuring. */
    internal val agentHands get() = agentRun?.hands

    override fun onCreate() {
        super.onCreate()
        display = DisplayGuard(this) {
            // A call goes on without the screen. Anything else ends here.
            callScreen?.let { return@DisplayGuard it.dark() }
            sessionWave.cancel()
            floating.lock()
            CameraSight.forget()
            message.clear()
            stopAgent()
            stopMap()
            floating.refresh()
        }
        screenSize = displaySize()
        getSystemService(android.hardware.display.DisplayManager::class.java).registerDisplayListener(displays, handler)
    }

    /** Whether the open call can use the screen. Null without a call. */
    private var callScreen: CallScreen? = null
    private var sessionBegan = 0L
    private var sessionBegun = false
    private val lights = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) { callScreen?.check() }
    }

    /** For everything a call does on the phone. Also false right after a sleep that this service has not yet dealt with. */
    private fun callUsable(): Boolean {
        val now = screenAvailable()
        // The screen's own broadcast can come most of a second later.
        if (!now && callScreen?.on == true) handler.post { callScreen?.check() }
        return now && callScreen?.on != false
    }

    private fun watchScreen() {
        val power = getSystemService(android.os.PowerManager::class.java)
        callScreen = CallScreen({ screenAvailable() }, { power.isInteractive }, { ms, step -> handler.postDelayed(step, ms) }, ::callScreenChanged)
        registerReceiver(lights, android.content.IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_USER_PRESENT) },
            RECEIVER_NOT_EXPORTED)
    }

    private fun unwatchScreen() {
        callScreen?.close() ?: return
        callScreen = null
        runCatching { unregisterReceiver(lights) }
    }

    /** The call goes on whatever the screen does. Off: nothing of it stays on the glass, the camera is off, and what was
     * using the screen stops. On again: the same call, and a fresh look before anything is done. */
    private fun callScreenChanged(on: Boolean) {
        val talking = session as? VoiceSession ?: return
        android.util.Log.i("AirhandService", "Call screen usable=$on")
        if (on) {
            agentRun?.hands?.anotherScreen()
            sessionLive?.uncover()
            talking.screenUsable(true)
            host.ready()
        } else {
            val announced = sessionLive?.readback?.unsent == true
            sessionWave.cancel()
            floating.lock()
            keeper?.clear(MarkKeeper.Ended.NO_LOOK)
            drawn?.clear("lock")
            sessionLive?.cover()
            CameraSight.forget()
            message.clear()
            leaveScreen(talking, if (announced) CallScreen.HELD else CallScreen.STOPPED)
            talking.screenUsable(false)
        }
        floating.refresh()
    }

    /** Whatever the call was doing on the screen is over, and nothing decided for it is used again. [why]: said when a task
     * was using it. A task that needs no screen just now, such as a web search, goes on. */
    private fun leaveScreen(talking: VoiceSession, why: String) {
        sessionPermit?.close()
        sessionPermit = null
        sessionHands?.forget()
        sessionView = null
        memory.actions.moves.starting()
        val run = agentRun
        run?.hands?.stopFrames()
        run?.hands?.leavePersonalChat()
        val stops = run != null && !run.loop.screenGone()
        if (stops) stopAgent()
        talking.screenGone(why.takeIf { stops })
    }

    /** The display's size when last seen, to tell a fold or unfold from a turn of the same screen ([ScreenChange]). */
    private var screenSize: Pair<Int, Int>? = null
    private val displays = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) = Unit
        override fun onDisplayRemoved(id: Int) = Unit
        override fun onDisplayChanged(id: Int) { if (id == android.view.Display.DEFAULT_DISPLAY) checkScreen() }
    }

    /**
     * Folded or unfolded during a task: stop it as with Stop, with no final action after the change, and say why. An open
     * call goes on. The hands also refuse every action once the screen has changed ([PhoneHands]).
     */
    private fun checkScreen() {
        val now = runCatching { displaySize() }.getOrNull() ?: return
        val before = screenSize
        screenSize = now
        if (!ScreenChange.switched(before, now)) return
        val talking = session
        if (talking == null && agentRun == null) return
        android.util.Log.i("AirhandService", "Screen changed during a task: stopping")
        if (talking is VoiceSession) {
            leaveScreen(talking, ScreenChange.NOTE)
            agentRun?.hands?.anotherScreen()
            callScreen?.check()
            return
        }
        if (talking != null) return talking.screenSwitched()
        // The stopped request's own words would cover the reason.
        val live = agentRun?.live
        stopAgent()
        live?.close()
        tell(ScreenChange.NOTE)
    }

    private val message by lazy {
        IconMessage(IconMessageWindow(this), { screenAvailable() }, SystemClock::uptimeMillis,
            later = { ms, step -> handler.postDelayed(step, ms) }, cancel = handler::removeCallbacks)
    }

    /**
     * The one way to say something on the screen while Airhand's own pages are not in front: under the icon, or as an
     * open call's own caption. Never over a spoken warning: it waits until that is over.
     */
    internal fun tell(words: String): Unit = onMain {
        val open = sessionLive?.takeIf { it.showing } ?: agentRun?.live?.takeIf { it.showing }
        when {
            open == null -> message.say(words)
            open.readback.active -> handler.postDelayed({ tell(words) }, 500)
            else -> open.tell(words)
        }
    }

    override fun onServiceConnected() {
        connection = WeakReference(this)
        // The chat's Setup button counts what is missing.
        phone.callChanged()
        // Start over, a forget in Memory or Delete all recordings: the live session ends and a fresh one starts.
        phone.conversationReset = { notice -> handler.post { restartConversation(notice) } }
        if (InstantConnect.ON && phone.instant == null) phone.instant = InstantPhone(phone)
    }

    override fun onConfigurationChanged(config: android.content.res.Configuration) {
        super.onConfigurationChanged(config)
        checkScreen()
        callScreen?.check()
        sessionWave.cancel()
        floating.refresh()
        message.check()
    }

    /** The activity in front, from window-state events, which also arrive while idle. Never from text in the window. */
    @Volatile private var frontEvent: Triple<String, String, Long>? = null
    private val frontActivity: Pair<String, String>? get() = frontEvent?.let { it.first to it.second }
    private val frontAt: Pair<String, Long>? get() = frontEvent?.let { it.first to it.third }
    /** The title of the app in front, or nothing. */
    internal fun frontTitle() = frontActivity?.let { packageManager.getApplicationLabel(packageManager.getApplicationInfo(it.first, 0)).toString() }.orEmpty()
    /** When each window first appeared, so a name from an older activity event is not given to a newer window. */
    private val windowAges = WindowAges()

    private fun noteWindows(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return
        val changes = event.windowChanges
        if (changes and AccessibilityEvent.WINDOWS_CHANGE_ADDED != 0) windowAges.added(event.windowId, event.eventTime)
        if (changes and AccessibilityEvent.WINDOWS_CHANGE_REMOVED != 0) windowAges.removed(event.windowId)
    }

    private fun noteFront(event: AccessibilityEvent) {
        noteWindows(event)
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val app = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: return
        // Dialogs and views also send this event. Only a real activity of that package changes the name.
        val activity = runCatching { packageManager.getActivityInfo(android.content.ComponentName(app, cls), 0) }.getOrNull()
        if (activity != null) {
            agentRun?.hands?.leavePersonalChat()
            frontEvent = Triple(app, activity.name, event.eventTime)
        }
    }

    // A change after the last authorized window read cancels any pending mirror write.
    @Volatile private var pictureRevision = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event != null && !ours(event)) {
            pictureRevision++
            if (event.isPassword) {
                agentRun?.hands?.privateField()
                sessionHands?.privateField()
            }
        }
        event?.let(::noteFront)
        event?.let(::followMarks)
        // A lock or an unlock can come without any other sign ([CallScreen]).
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) callScreen?.check()
        // Between tasks in a session, the session's own looks wait on the same events.
        // The person's own click in another app pauses the session's single steps too, and stops a final one.
        if (agentRun == null && event != null) sessionHands?.pause?.let { pause ->
            val now = SystemClock.uptimeMillis()
            val click = event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
                event.eventType == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED
            if (pause.ownersTouch(event.packageName?.toString(), if (fromChat(event)) "" else packageName, now, click)) pause.touched(now)
        }
        // Also during a run, so a reading kept while the person spoke learns that the run changed the screen.
        if (event != null && !ours(event) && !ownWindow(event)) sessionHands?.event(
            SystemClock.uptimeMillis(), window = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED)
        agentRun?.let { run ->
            if (event == null) return
            val now = SystemClock.uptimeMillis()
            val app = event.packageName?.toString()
            val ours = ours(event)
            val click = event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
                event.eventType == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED
            if (run.hands.pause.ownersTouch(app, if (ours) packageName else "", now, click)) ownerTouched(run)
            else if (!ours && !ownWindow(event)) run.hands.event(now, window = event.eventType ==
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED,
                type = event.eventType)
            when (event.eventType) {
                AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                    run.hands.checkPersonalWindow()
                    floating.refresh()
                    run.live.on(LiveEvent.Keyboard(keyboardArea()))
                }
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                    run.hands.personalPaneChanged(event.windowId)
                    if (!ours) run.live.on(LiveEvent.ScreenChanged)
                }
            }
            return
        }
        // Idle: never read a tree. A window change can be the only sign that a keyguard was dismissed,
        // such as the fold keyguard on the cover display, so let the floating button check again.
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) floating.refresh()
    }

    /** What an answer points at now. Nothing here acts on the screen. */
    private var keeper: MarkKeeper? = null
    internal val pointing get() = keeper?.active == true

    private fun followMarks(event: AccessibilityEvent) {
        if (ours(event) || ownWindow(event)) return
        // Also when all labels stay where they are, as on a map.
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) { pageMoved(event.eventTime); drawn?.clear("scroll") }
        drawn?.let { if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED && !acting) it.clear("click")
            else it.changed(window = event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED || event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) }
        val scrolled = event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED
        val kept = keeper
        when {
            kept == null -> if (agentRun == null && (scrolled || event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED))
                sessionLive?.on(LiveEvent.ScreenChanged)
            event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
                event.eventType == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED ->
                // Airhand's own last tap can be reported after the marks are up. Only the person's click ends them.
                if (!ownGesture()) kept.clear(MarkKeeper.Ended.CLICK)
            else -> kept.moved(scrolled)
        }
    }

    /** The hands of the run that pointed. Their own gestures are not the person's touch. */
    @Volatile private var markHands: PhoneHands? = null
    private fun ownGesture() = SystemClock.uptimeMillis() <= (markHands?.pause?.actingUntil ?: 0L)

    /** A touch on the screen that is the person's, not one of Airhand's own gestures. */
    private fun marksTouched() {
        if (!ownGesture()) keeper?.touched()
        if (!acting) { pageMoved(); drawn?.clear("touch") }
    }

    /** Marks the checked controls until the person touches the screen, speaks or leaves the page. [gone] runs once. */
    private fun pointOut(live: LiveOverlay, hands: PhoneHands, points: List<Pointed>, seen: ScreenView, gone: () -> Unit) {
        keeper?.clear()
        markHands = hands
        lateinit var kept: MarkKeeper
        kept = MarkKeeper(points, seen, read = { answer ->
            agentThread.execute {
                // Read for the new places only. Nothing of it leaves the phone or is kept.
                val size = displaySize()
                val view = if (!screenAvailable()) null else runCatching {
                    ScreenReader.summarize(LiveScreen(packageName).read(windows, size.first, size.second),
                        size.first, size.second, { it }).first?.view
                }.getOrNull()
                handler.post { answer(view, size) }
            }
        }, later = { ms, step -> handler.postDelayed(step, ms) }, show = { live.on(it) }) {
            if (keeper === kept) {
                keeper = null
                markHands = null
            }
            android.util.Log.i("AirhandMarks", "Marks ended: ${kept.why}")
            if (agentRun == null && session == null) listen(false)
            gone()
        }
        keeper = kept
        listen(true)
        handler.postDelayed({ kept.clear(MarkKeeper.Ended.TIME) }, MARKS_MS)
    }

    /** What the owner asked to have drawn over the page. It stays after its request, so that they can look at it and go on talking about it, and goes at a touch, when
     * the page changes or SpokenHand works on it, at Stop, a lock, a warning and the end of the call. */
    @Volatile private var drawn: DrawingKeeper? = null
    internal val drawing get() = drawn?.drawing
    /** It looks again while a request runs on the other thread. */
    private val drawingEyes by lazy { java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "airhand-drawing").apply { isDaemon = true } } }
    private fun undraw(why: String) = onMain { drawn?.clear(why) }
    /** When the owner last touched the page, something of it scrolled, or SpokenHand began to work on it. Android's uptime, as a picture has it. */
    @Volatile private var pageAt = 0L
    @Synchronized private fun pageMoved(at: Long = SystemClock.uptimeMillis()) { pageAt = maxOf(pageAt, at) }
    /** Does [step] on the main thread, where every touch and scroll is told, so that none comes in between. False also when it was not its turn in time. */
    private fun atOnce(step: () -> Boolean): Boolean {
        val task = java.util.concurrent.FutureTask(step)
        handler.post(task)
        return runCatching { task.get(2, java.util.concurrent.TimeUnit.SECONDS) }.getOrElse { task.cancel(false); false }
    }

    /** On the thread of the request. Whether it was done, and what the planner is told. */
    private fun draw(live: LiveOverlay, hands: PhoneHands, act: Act.Draw, view: ScreenView, current: () -> Boolean): Pair<Boolean, String> {
        val began = SystemClock.elapsedRealtime()
        val (w, h) = displaySize()
        val base = drawn?.drawing
        val plan = try { Drawing.read(act.text, base, w, h) } catch (no: Drawing.Refused) { return false to "Nothing was drawn or changed. ${no.message}" }
        val drawing = plan.drawing ?: return (true to "Nothing of yours stands on the page any more.").also { undraw("asked") }
        Drawing.refusal(view)?.let { return false to it }
        fun moved() = false to Drawing.MOVED + if (drawn == null) " Nothing you drew before stands there any more, so give every shape." else ""
        val now = hands.quickLook() ?: return moved()
        Drawing.refusal(now)?.let { return false to it }
        if (!Drawing.stands(view, now) || !atOnce { (current() && live.showing && Drawing.holds(plan, base, drawn?.drawing, view.frame?.at, pageAt)).also { if (it) stand(live, drawing, now) } }) return moved()
        if (!plan.save) return true to "Drawn over the page. The phone cannot tell whether the places are right."
        val whole = hands.wholeScreen(view) ?: return false to "It is drawn, but no picture of this page can be taken now, so nothing is in the chat. Say so."
        val front = now.front.takeIf { it.size == 4 }?.let { (l, t, r, b) -> Box(l, t, r, b) }
        val page = runCatching { DrawingInk.on(whole, drawing, front, resources.displayMetrics.density) }.getOrNull()
        if (!atOnce { current() && drawn?.drawing === drawing }) return false to "The page moved or the owner stopped meanwhile, so nothing is in the chat."
        val failed = if (page == null) AgentLoop.NOT_IN_CHAT else runCatching { phone.putDrawing(page) }.getOrDefault(AgentLoop.NOT_IN_CHAT)
        if (page != null) TimingLog.i("AirhandTiming", "Drawing saved=${failed == null} bytes=${page.size} ms=${SystemClock.elapsedRealtime() - began}")
        return if (failed == null) true to "The page with the drawing is in the chat and stored. Never save it again." else false to "It is drawn, but not in the chat: $failed Say so."
    }

    /** A window of the system's over a good part of the page. */
    private fun shade(size: Pair<Int, Int>) = windows.any { w -> w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM &&
        android.graphics.Rect().also(w::getBoundsInScreen).let { it.width().toLong() * it.height() * 6 > size.first.toLong() * size.second } }

    private fun stand(live: LiveOverlay, drawing: Drawing, page: ScreenView) {
        val before = drawn
        lateinit var kept: DrawingKeeper
        kept = DrawingKeeper(drawing, page, read = { answer ->
            drawingEyes.execute {
                val size = displaySize()
                val view = if (!screenAvailable()) null else runCatching {
                    ScreenReader.summarize(LiveScreen(packageName).read(windows, size.first, size.second), size.first, size.second, { it }).first?.view
                        // The shade counts from the moment it comes, not once it has the focus.
                        ?.let { it.copy(foreign = it.foreign || shade(size), onlyPanels = it.onlyPanels && !shade(size)) }
                }.getOrNull()
                handler.post { answer(view) }
            }
        }, later = { ms, step -> handler.postDelayed(step, ms) }, show = { if (it.drawing != null || drawn === kept) live.on(it) }) { why ->
            if (drawn !== kept) return@DrawingKeeper
            drawn = null
            android.util.Log.i("AirhandMarks", "Drawing ended: $why")
            if (session == null && agentRun == null) {
                listen(false)
                handler.postDelayed({ if (agentRun == null && drawn == null && keeper == null) live.close() }, 600)
            }
        }
        drawn = kept
        // Only the new one counts from here on: the old one takes nothing off the glass.
        before?.clear("replaced")
        listen(true)
    }

    @Suppress("DEPRECATION")
    private fun displaySize(): Pair<Int, Int> = android.util.DisplayMetrics().also {
        getSystemService(android.hardware.display.DisplayManager::class.java)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY).getRealMetrics(it)
    }.let { it.widthPixels to it.heightPixels }

    internal fun cancel() { if (agentRun != null) stopAgent(); stopMap() }

    // ---- Mapping an app

    /** Lab only: how many questions a run may ask. */
    internal var testMapQuestions: Int? = null
    internal var testMapBrief = false
        get() = BuildConfig.DEBUG && field
    internal var testMapSlow: Int? = null
        get() = if (BuildConfig.DEBUG) field else null
    internal var testMapTrace: ((String) -> Unit)? = null
        get() = if (BuildConfig.DEBUG) field else null
    internal var testMapPressed: ((String) -> Unit)? = null
        get() = if (BuildConfig.DEBUG) field else null

    /** The apps of a run, the icon over them, and the app that is mapped now. */
    private class MapWork(val round: MapRound, val profile: LineProfile, val live: LiveOverlay) { @Volatile var run: MapRun? = null }
    @Volatile private var mapWork: MapWork? = null

    /** Goes through these apps in the owner's sight, one after the other, each with the map it renews. */
    internal fun beginMap(apps: List<Pair<MapPages.Choice, AppMap?>>): Boolean {
        val profile = LineProfile.find(phone.liveChoice()?.brain)?.let(ChatGpt::running) ?: return false
        if (apps.isEmpty() || busy || session != null || apps.any { !it.first.readable } || !phone.shareScreen || !screenAvailable() || calling()) return false
        lateinit var work: MapWork
        val live = LiveOverlay(this, object : LiveOverlay.Listener {
            override fun onEnd() = stopMap(show = true)
            override fun onMute(on: Boolean) = Unit
            override fun onTyped(text: String) = Unit
            override fun onContinue() { work.run?.goOn() }
            override fun onTouchOutside() { work.run?.touched() }
        })
        work = MapWork(MapRound(apps), profile, live)
        mapWork = work
        message.clear()
        live.show()
        listen(true)
        mapNext(work)
        floating.refresh()
        return true
    }

    /** The next app, with hands, eyes, questions, limits and a record of its own. */
    private fun mapNext(work: MapWork) {
        val (choice, before) = checkNotNull(work.round.now)
        // As it is now: a round can take long.
        val old = before?.let(AppMaps::current)
        lateinit var run: MapRun
        val on = { mapWork === work && work.run === run }
        val record = phone.recorder.beginMap(work.profile.id)
        // Only for the picture of the second look. The run's own hands do not know it.
        val eyes = PhoneHands(this, { on() && screenAvailable() }, front = { frontActivity }, frontAt = { frontAt }, appeared = windowAges::at, patient = true)
        run = MapRun(this, choice, old, questions = { needs ->
            MapQuestions(work.profile, choice.label, needs.allowed, needs.known, needs.hosts, choice.entry.packageName) { FasterPlanner.link(phone, work.profile) }.also { if (BuildConfig.DEBUG) { testMapQuestions?.let { n -> it.most = n }; it.brief = testMapBrief } }
        }, allowed = { on() && phone.shareScreen && screenAvailable() && session == null && !calling() },
            photo = eyes::still, size = ::displaySize, show = { event -> if (on()) work.live.on(event) }, record = record, line = work.round.line())
        work.run = run
        kotlin.concurrent.thread(isDaemon = true, name = "airhand-map") {
            val new = try { run.run() } finally { record?.let { phone.recorder.close(it, "ENDED", run.end) } }
            handler.post { mapEnded(work, run, new) }
        }
    }

    /** A call of any app. Android tells it without a permission. */
    private fun calling() = SessionAudio.inCall(getSystemService(android.media.AudioManager::class.java).mode)

    /** At once, also when a call opens or the phone is locked. The app that is mapped now gets no new map; those before it have theirs. [show]: the page with
     * the maps comes to the screen now. */
    internal fun stopMap(show: Boolean = false): Unit = onMain {
        val work = mapWork ?: return@onMain
        mapWork = null
        val run = work.run
        run?.stop()
        work.live.close()
        listen(session != null)
        floating.refresh()
        // Nothing of this app stays but what it changed or left in its basket, and that is kept already.
        val left = run?.left == true && !run.over
        if (!screenAvailable()) return@onMain
        if (show && (left || work.round.ended > 0)) startActivity(MapAppActivity.after(this, work.round.mapped))
        else if (left && run?.basket == true) message.say(MapPages.BASKET)
    }

    /** The map counts from now on, and what there is to tell waits for the owner's OK. */
    private fun keep(choice: MapPages.Choice, new: NewMap) =
        runCatching { phone.maps.ran(choice.app, new.map, new.note) }.onFailure { message.say("Couldn’t save the map of ${MapPages.short(choice.label)}. Try again.") }.isSuccess

    /** One app is done, with a map or without. An app without one does not stop the rest. [new] null: the run may not go on. */
    private fun mapEnded(work: MapWork, run: MapRun, new: NewMap?) {
        if (mapWork !== work || work.run !== run) return
        if (new == null) return stopMap()
        run.over = true
        work.round.end(keep(run.choice, new) && new.map != null)
        if (work.round.now == null || run.refused) return stopMap(show = true)
        // As before the first one: the home screen lies below the next app, and not the app before it.
        performGlobalAction(GLOBAL_ACTION_HOME)
        mapNext(work)
    }

    /** The page is not read, and why: say so where it stays readable, and aloud when results are spoken. */
    private fun privatePage(live: LiveOverlay, notice: FeedbackKind?) {
        live.on(LiveEvent.Warning(notice?.words.orEmpty()))
        if (notice != null) undraw("private")
        if (notice != null) handler.post { if (session == null) phone.say(notice) }
    }

    /**
     * Starts a general request on the visible, unlocked screen. Returns false while another request runs.
     * [words] are the person's own spoken or typed turns, never model or screen text.
     */
    internal fun beginAgent(goal: String, brain: Brain, words: List<String> = listOf(goal), transcript: String = goal,
                            /** A live session's per-request approval state; a panel request makes its own when needed. */
                            approval: LiveApproval? = null, revision: Int = 0,
                            personal: MemoryTurn.Use? = approval?.personal,
                            /** Debug builds only: a record of final actions shared by a lab trial's two typed turns. */
                            actions: SessionActions? = null,
                            /** A live session's thread: sent with every decision, and this request joins it. */
                            thread: SessionThread? = null,
                            retry: SpokenResume.Retry? = null,
                            /** What this request is told about a card that its first words closed ([ClosedCard]). */
                            card: String = "",
                            /** What was done for it while the owner spoke, asked on the thread of the run, where that was done too. */
                            early: () -> HeadStart.Opened? = { null },
                            /** A session's reading made while the person spoke, checked again when the run first looks. */
                            primed: () -> PhoneHands.Ready? = { null }): Boolean {
        val opened = session
        // A request made in a call also runs dark or locked: it can talk and search, and its hands refuse the rest ([CallHands]).
        val talking = opened is VoiceSession && phone.call.open
        val dark = talking && !callUsable()
        if (busy || !screenAvailable() && !talking) return false
        val context = AgentContext(goal, brain, approval, phone.personalMemory, personal, thread, testBrain != null && testSearch == null, dark)
        if (!context.bind(retry)) return false
        // Outside a session nothing has prepared the connection: do it while the first look runs. Sends nothing.
        if (session == null) warm(brain)
        keeper?.clear(MarkKeeper.Ended.NEW_REQUEST)
        // Outside a call every request has a glass of its own.
        if (session == null) drawn?.clear("new_request")
        floating.refresh()
        val permit = AccessWindow.agent(SystemClock::elapsedRealtime) { screenAvailable() || talking && session === opened && phone.call.open }
        // In a session, every request and quick step shares drafts and final actions.
        val record = actions?.takeIf { BuildConfig.DEBUG } ?: if (session != null) memory.actions else SessionActions()
        // Reserve a distinct action id before a possible citation. The voice turn must match even on interruption.
        val id = if (context.contacts != null) java.util.UUID.randomUUID().toString()
            else liveRun ?: java.util.UUID.randomUUID().toString()
        // Before all the rest, because nothing waits for it. A spoken retry of a final action asks nobody, and a request that rests on
        // something private stays with the planner.
        val quick = (if (testBrain != null) testQuick else if (retry != null || context.privateRequest || !phone.providerReady(phone.quickModel.slot)) null
            else QuickChoice.create(phone.model, phone.quickModel, FasterPlanner.holds ?: Skills.now(), dark, moves = session != null, web = FasterPlanner.splits(brain.info.id), apps = { PhoneHands.apps(this) }))
        fun askQuick(goal: String, words: List<String>) = quick?.begin(goal, words, { if (dark) "" else frontTitle() }, record.moves, permit.child())
        val quickAsked = askQuick(goal, words)?.also { quickAt = phone.quickModel to SystemClock.uptimeMillis() }
        lateinit var run: AgentRun
        val panelMemory = MemoryConversation(phone.personalMemory)
        val live = sessionLive ?: LiveOverlay(this, object : LiveOverlay.Listener {
            override fun onPillTouched() = phone.beQuiet()
            override fun onQuiet() = phone.beQuiet()
            override fun onEnd() {
                phone.beQuiet()
                if (agentRun === run) return stopAgent()
                // Only an answer with marks is still open. Stop closes it.
                keeper?.clear()
                drawn?.clear("stop")
                run.live.close()
            }
            override fun onMute(on: Boolean) = run.live.on(LiveEvent.Muted(on))
            override fun onTyped(text: String) {
                if (agentRun === run) return typedToAgent(run, text)
                // The answer is still shown. What is typed now is the next request.
                val words = text.trim().takeIf { it.isNotEmpty() && agentRun == null } ?: return
                when (val turn = if (panelMemory.handles(words)) panelMemory.turn(words) else null) {
                    is MemoryTurn.Reply -> run.live.on(LiveEvent.Result(turn.text))
                    is MemoryTurn.Use -> {
                        if (turn.confirmation.isNotEmpty()) tell(turn.confirmation)
                        if (!turn.current()) run.live.on(LiveEvent.Result("Check Contacts and try again.", false))
                        else {
                            run.live.close()
                            beginAgent(turn.words, brain, transcript = words, approval = approval, personal = turn)
                        }
                    }
                    null -> {
                        run.live.close()
                        beginAgent(words, brain, approval = approval,
                            personal = if (approval == null) panelMemory.context(words) else approval.personal)
                    }
                }
            }
            override fun onContinue() { run.hands.pause.release() }
            override fun onMarksCleared() { keeper?.clear() }
            override fun onUndrawn() { drawn?.clear("warning") }
            override fun onRebuilt() { keeper?.moved(); drawn?.clear("rebuilt") }
            override fun onTouchOutside() {
                marksTouched()
                // Airhand's own injected gestures arrive here too.
                if (agentRun === run && SystemClock.uptimeMillis() > run.hands.pause.actingUntil) ownerTouched(run)
            }
        })
        val hands = PhoneHands(this, { permit.active() && if (talking) callUsable() else screenAvailable() }, speaking = held, fields = record.newFields(),
            spokenFinal = live.spokenFinal(opened is VoiceSession,
                warning = (opened as? VoiceSession)?.takeIf { it.speaksWarnings }?.warning) {
                session === opened && (opened == null || phone.shareScreen) && !phone.muteVoice && screenAvailable() &&
                    agentRun === run && !run.hands.pause.paused
            },
            onTarget = { aim -> if (aim == null) { live.released(); null } else if (agentRun !== run) null else live.aim(aim) },
            onScroll = { motion -> if (agentRun === run) live.scroll(motion) },
            onWork = { if (agentRun === run) { pageMoved(); undraw("work"); live.work() } }, ownPicture = { live.cameraAt }, onGesture = live::giveWay, bar = { live.barAt }, buttons = { live.buttonsAt },
            onResumed = { live.on(LiveEvent.Working("Looking again")) },
            onPrompt = { _ -> live.on(LiveEvent.Working(getString(R.string.answer_prompt))) },
            front = { frontActivity }, frontAt = { frontAt }, appeared = windowAges::at,
            primed = primed, continuousFrames = true, notes = learner.notes)
        val recording = phone.recorder.begin(mapOf("brain" to brain.info.id + " " + brain.info.name,
            "speech" to (sessionChoice?.toString() ?: "panel")),
            request = if (session != null) transcript else "", privateRequest = context.privateRequest)
        val asked = context.planner(record, phone.recorder, recording)
        // The pointer sets off as soon as a step is chosen, while the step is checked and prepared.
        val pointing = object : Brain by asked {
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision =
                next(goal, view, history, apps, permit, run, BrainProgress.Silent)

            // The streaming form: notes show as they arrive, and the pointer sets off at the first safe step.
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String, progress: BrainProgress): Decision {
                live.on(LiveEvent.Thinking)
                var aimed: Act? = null
                val early = object : BrainProgress by progress {
                    override fun note(note: String) { live.on(LiveEvent.Working(note)); progress.note(note) }
                    override fun first(step: Decision) { aimed = step.act; if (!view.dark) hands.prepare(step.act, view); progress.first(step) }
                }
                return asked.next(goal, view, history, apps, permit, run, early).also {
                    if (it.act != aimed && !view.dark) hands.prepare(it.act, view)
                }
            }
        }
        // Panel requests do not have the live session's per-request approval object.
        val guarded = if (approval == null && context.contacts != null)
            LiveApproval().apply {
                input(words.singleOrNull().orEmpty(), false, false)
                this.personal = context.contacts
            }
        else approval
        val planner: Brain = recording?.let { RecordingBrain(pointing, it) } ?: pointing
        fun taskProgress(note: String) {
            handler.post { if (agentRun === run && permit.active()) session?.progress(note) }
        }
        // The voice silently knows what the planner sees, does and finds.
        val now = if (opened is VoiceSession && thread != null) PhoneNow(thread, { context.privateRequest }) { facts ->
            handler.post { if (agentRun === run && permit.active()) session?.known(facts) }
        } else null
        val loop = AgentLoop(planner, if (talking) CallHands(hands, ::callUsable) else hands, permit, guarded, held = held, actions = record,
            defaultBrowser = { DefaultBrowser.name(this) },
            beforeClose = {
                hands.stopFrames()
                val revision = pictureRevision
                recording?.prepareMirror { revision == pictureRevision && screenAvailable() }
            },
            speechStarts = { speechStarts }, onActionFinish = { outcome ->
                TimingLog.i("AirhandRun", outcome)
                recording?.event("action_finish", outcome)
            }, onPlanMove = { outcome ->
                // A dropped plan can include the current app name and planner labels.
                if (!outcome.startsWith("named step found")) TimingLog.i("AirhandRun", "plan move used=false")
                // How a named step was found or why not: closed words and a time.
                val how = outcome.substringAfter("named step ", "")
                if (how.isNotEmpty()) TimingLog.i("AirhandRun", "named step $how")
                recording?.event("plan_move", outcome)
            },
            recallMemory = { act -> phone.conversations.recall(act.words, act.from, act.to, phone.thread.transcript) },
            putInChat = { phone.putInChat(it, context.privateRequest) }, putPictures = phone::putPictures,
            draw = { act, view, wanted -> draw(live, hands, act, view) { agentRun === run && permit.active() && wanted() } }, drawing = { drawn?.drawing?.told().orEmpty() },
            readFile = phone.fileDesk::read, copyFile = phone.fileDesk::copy, chatFiles = phone.fileDesk::listed, inCall = opened != null,
            onMemory = { message ->
                handler.post {
                    if (agentRun === run && run.conversation == conversation) {
                        if (opened is VoiceSession) opened.remembered(message)
                        else tell(message)
                    }
                }
            },
            onForgot = { run.forgot = true },
            quick = quickAsked, askQuick = { askQuick(it.first(), it) },
            onSourceChange = { note ->
                handler.post { if (agentRun === run && permit.active()) session?.sourceChange(note) }
            },
            onEvent = { counts ->
                TimingLog.i("AirhandTiming", "Planner $counts")
                recording?.event("planner", counts)
            },
            onDropped = { ms -> recording?.questionDropped(ms) },
            liveRouter = if (testBrain != null) testRouter else LiveFollowUp.create(phone.model),
            readAnswer = if (testBrain != null) testAnswer else if (Languages.now.announces || context.privateRequest || !phone.providerReady(phone.quickModel.slot)) null else phone.quickModel.let { model ->
                { held, answer, window -> FinalAnswer.read(phone.model.choose(FinalAnswer.body(held, answer, model), window), model) } },
            web = context.web(phone::findPictures),
            thread = context::text, onAct = { thread?.step(it) }, work = now ?: thread,
            onPrivate = { notice -> privatePage(live, notice) },
            onSay = { step ->
                // A request that rests on a saved personal fact never has its steps read out.
                val spoken = if (step is TaskStep.Doing && step !== TaskStep.WEB && context.privateRequest) TaskStep.Doing(null) else step
                if (spoken is TaskStep.Doing) now?.doing(spoken.words)
                handler.post { if (agentRun === run && permit.active()) session?.step(spoken) }
            }) { note ->
            live.on(LiveEvent.Working(note))
            taskProgress(note)
        }
        TimingLog.i("AirhandTiming", "begin")
        run = AgentRun(loop, hands, live, permit, transcript, context, recording, conversation)
        // Read before the run starts: from then on the page gets its focus back.
        val covered = live.cameraFocus
        agentRun = run
        thread?.begin(words)
        listen(true)
        onMain {
            if (session == null) {
                message.clear()
                live.show()
                words.lastOrNull()?.let { live.on(LiveEvent.Heard(it)) }
            }
            live.on(LiveEvent.Working(if (dark) "Working" else "Looking at the screen"))
            floating.refresh()
        }
        if (context.contacts != null) (opened as? VoiceSession)?.privateRun(liveRun, id)
        // Extra shortcut wording is for whole requests: from the typed panel and from a call.
        val initial = AgentLoop.Request(goal, words.toList(), revision, settled = session == null || session is VoiceSession || testSettled, card = card)
        agentThread.execute {
            if (covered) awaitPage()
            val result = runCatching { loop.start(early()?.let { initial.copy(early = it) } ?: initial, id, retry) }.getOrElse {
                AgentResult(AgentState.FAILED, "I couldn’t continue.", 0, id, FeedbackKind.AGENT_UNVERIFIED, permit.elapsedMs)
            }
            handler.post { agentEnded(run, result) }
        }
        return true
    }

    /** Continues the same run with the person's answer to its question. */
    internal fun answerAgent(answer: String, clear: Boolean = false): Boolean {
        val run = agentRun ?: return false
        if (run.question == null) return false
        if (MemoryConversation.command(answer)) {
            stopAgent()
            return false
        }
        if (!run.permit.active()) return false
        run.question = null
        run.live.tools(false)
        run.live.on(LiveEvent.Heard(answer))
        run.live.on(LiveEvent.Working("Continuing"))
        // A voice session never learns a fact from an answer by itself: only the planner's Remember saves there.
        val sure = session !is VoiceSession
        agentThread.execute {
            val result = runCatching { run.loop.resume(answer, sure, clear) }.getOrElse {
                AgentResult(AgentState.FAILED, "I couldn’t continue.", 0, "", FeedbackKind.AGENT_UNVERIFIED, run.permit.elapsedMs)
            }
            handler.post { agentEnded(run, result) }
        }
        return true
    }

    private fun stopAgent() {
        val run = agentRun ?: return
        run.recording?.event("stop", "Stop")
        run.loop.stop()
        // A run waiting for an answer has no thread to report back, so end it here.
        if (run.question != null) agentEnded(run, AgentResult(AgentState.STOPPED, "Stopped.", 0, "",
            FeedbackKind.STOPPED, run.permit.elapsedMs))
    }

    /** The full camera picture had the focus. The first look needs the page to have it again. */
    private fun awaitPage() {
        val end = SystemClock.uptimeMillis() + 800
        while (SystemClock.uptimeMillis() < end && runCatching { windows }.getOrDefault(emptyList()).none {
                it.isFocused && it.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }) SystemClock.sleep(20)
    }

    private fun onMain(step: () -> Unit) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) step() else handler.post(step)
    }

    /** The person's touch pauses the run until they leave the screen alone for a moment. */
    private fun ownerTouched(run: AgentRun) {
        run.live.readback.interrupt()
        // The owner's time with the screen does not count. While a question is open nothing counts anyway.
        if (run.question == null) run.permit.renewAgent()
        run.hands.leavePersonalChat()
        run.hands.pause.touched(SystemClock.uptimeMillis())
        run.live.on(LiveEvent.Paused())
    }

    /** Typed words answer a waiting question, or else correct the running request. */
    private fun typedToAgent(run: AgentRun, text: String) {
        val words = text.trim().takeIf { it.isNotEmpty() } ?: return
        if (run.live.readback.typedStop(words)) return stopAgent()
        if (MemoryConversation.command(words)) {
            stopAgent()
            run.live.on(LiveEvent.Result("Repeat the memory request when the task has stopped.", false))
            return
        }
        if (run.question != null) { answerAgent(words); return }
        run.live.on(LiveEvent.Heard(words))
        if (!run.loop.update(words)) run.loop.stopForRepeat()
    }

    /** The keyboard's area while it is up, so the overlay can stay clear of it. */
    private fun keyboardArea(): Box? = windows.firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        ?.let { w -> android.graphics.Rect().also(w::getBoundsInScreen).box() }

    /**
     * Start over, forgetting anything in Memory, or Delete all recordings. The running request stops through Stop, so
     * no new final action follows; the live session ends (closing its connection) and its memory is discarded;
     * a fresh session opens on a fresh memory. Main thread.
     */
    private fun restartConversation(notice: String) {
        val old = memory
        val fresh = old.next(phone.thread)
        conversation++
        // A second reset while the stopped request is still ending still opens the one fresh session it was waiting for.
        val waiting = reopenWith != null
        reopenWith = null
        val open = session
        if (open != null) reopenMuted = (open as? VoiceSession)?.muted == true
        if (open != null) open.stop() else { old.stop(); stopAgent() }
        currentMemory = fresh
        if (open == null && !waiting) return
        reopenWith = notice
        reopen()
    }

    /** Opens the fresh session of a reset once nothing of the old one is running. */
    private fun reopen() {
        val notice = reopenWith ?: return
        if (agentRun != null) return
        reopenWith = null
        if (!screenAvailable()) return
        startSession()
        // The microphone has only just been opened, and nothing of it has gone anywhere.
        if (reopenMuted) session?.mute(true)
        if (session is VoiceSession && notice == MemoryConversation.RESTARTED)
            sessionLive?.on(LiveEvent.Said("Forgotten. Started a new conversation.", model = true))
        else if (session is VoiceSession && notice.startsWith(MemoryConversation.CLEARED_SHORT))
            sessionLive?.on(LiveEvent.Said("$notice Started a new conversation.", model = true))
        else if (session != null) sessionLive?.on(LiveEvent.Result(notice, true))
    }

    /** After a spoken "forget": the conversation still holds what was deleted, so a new one takes its place, as after every other
     * way of forgetting. The voice says the result first, and a request that began meanwhile is finished. */
    private fun startAfresh() {
        val held = conversation
        val afresh = Afresh(SystemClock::uptimeMillis, { ms, step -> handler.postDelayed(step, ms) }, current = { held == conversation },
            inCall = { session != null }, busy = { agentRun != null || (session as? VoiceSession)?.let { it.busy || it.ownersTurn } == true }, usable = ::callUsable) {
            phone.resetConversation(MemoryConversation.RESTARTED, keep = false)
        }
        handler.post(afresh::look)
    }

    /** A request of a conversation that was reset ends here. Nothing of it reaches the new conversation. */
    private fun dropped(run: AgentRun, completed: AgentResult) {
        agentRun = null
        FasterPlanner.finished()
        run.recording?.let { phone.recorder.close(it, completed.state.name, completed.summary) }
        if (run.live !== sessionLive) run.live.close()
        listen(session != null)
        floating.refresh()
        reopen()
    }

    private fun agentEnded(run: AgentRun, completed: AgentResult) {
        if (agentRun !== run) return
        run.hands.rested()
        run.hands.stopFrames()
        if (run.conversation != conversation) return dropped(run, completed)
        val open = session
        val result = run.loop.forDelivery(completed)
        // It can fail because the screen went off, before Android says so. Then that is the reason to give.
        if (open is VoiceSession && result.state in setOf(AgentState.FAILED, AgentState.UNVERIFIED, AgentState.STOPPED)) callScreen?.check()
        if (result.state == AgentState.ASK && run.permit.active()) {
            run.question = result.summary
            if (open != null) {
                memory.thread.asked(result.summary)
                if (open is VoiceSession) return open.question(result.summary, run.loop.exchange, result.asked)
                return open.question(result.summary)
            }
            phone.say(result.feedback)
            // The question stays in the pill. The person types the answer there.
            run.live.on(LiveEvent.Said(result.summary, question = true))
            run.live.on(LiveEvent.Listening)
            run.live.tools(true)
            return
        }
        agentRun = null
        if (run.forgot) startAfresh()
        FasterPlanner.finished()
        run.recording?.let { phone.recorder.close(it, result.state.name, result.summary) }
        listen(open != null || drawn != null)
        // The seen screen and the marked controls stay with this answer only.
        phone.lastAgent = result.copy(points = emptyList(), seen = null, detail = null)
        val seen = result.seen.takeIf { result.state == AgentState.FINISH && result.points.isNotEmpty() && screenAvailable() }
        floating.refresh()
        // In a session the overlay stays for the next request, and the session speaks the result.
        if (open != null) {
            // A follow-up may say "it" or "the same": the conversation keeps this request and what came of it.
            run.context.finish(memory, result, run.hands.lastView,
                run.loop.releasedAnswer.takeIf { result.state == AgentState.FINISH && (screenAvailable() || open is VoiceSession) })
            val next = memory.take()
            if (next != null) {
                run.loop.dispatchReport?.let { run.live.on(LiveEvent.Result(it, false)) }
                if (host.begin(next)) return
                return open.result(result.copy(state = AgentState.STOPPED, summary = AgentLoop.REPEAT,
                    spoken = null, detail = null))
            }
            if (seen != null) pointOut(run.live, run.hands, result.points, seen) {}
            if (open is VoiceSession) open.interrupted(result, run.loop.interrupted)
            return open.result(result, run.recording?.id)
        }
        if (!screenAvailable()) return run.live.close()
        if (result.interruptedFinal == null) phone.say(result)
        run.live.on(LiveEvent.Result(result.summary, verified = result.state == AgentState.FINISH, recordingId = run.recording?.id, detail = result.detail))
        // The marks stay as long as they are useful, and the answer stays with them.
        if (seen != null) {
            run.live.on(LiveEvent.Showing)
            // "Here it is" makes no sense without the mark, so both go together.
            return pointOut(run.live, run.hands, result.points, seen) {
                handler.postDelayed({ if (agentRun == null && keeper == null) run.live.close() }, 600)
            }
        }
        // A drawing keeps its answer beside it, and closes the glass when it goes.
        if (drawn != null) return run.live.on(LiveEvent.Showing)
        handler.postDelayed({ if (agentRun == null) run.live.close() }, LiveView.readingTime(result.detail?.text ?: result.summary))
    }

    // ---- Live session: one tap on the button opens it when a live configuration is chosen.

    /**
     * Starts a live session. A missing choice, or one that cannot start, says so and stops: never fall back to
     * another provider.
     */
    internal fun startSession() {
        val id = phone.engineChoice ?: return sessionFailed(null)
        // A call ends the mapping of an app.
        stopMap()
        if (busy || session != null || !screenAvailable()) return
        message.clear()
        // A choice that works only from pictures cannot start while pictures are off.
        val choice = runCatching { Engines.choice(id, phone.plannerChoice) }.getOrNull()?.takeIf(Engines::usable) ?: return sessionFailed(null)
        val camera = if (CameraButton.offered(phone.voiceModel)) LiveConnection.camera(this) else null
        val live = LiveOverlay(this, sessionListener, wave = sessionWave, camera = camera)
        sessionLive = live
        sessionChoice = choice
        // Signed-out instrumentation opens its own stand-in, never a real microphone or paid model.
        val opened = testCall?.invoke(phone, choice, host)
            ?: voiceSession(phone, choice, host, phone.voiceModel, live.readback, camera as? CallCamera)
        // One conversation across sessions started soon after each other.
        memory.thread.resume(SystemClock.elapsedRealtime(), id)
        session = opened
        sessionBegan = SystemClock.elapsedRealtime()
        if (opened is VoiceSession) watchScreen()
        floating.refresh()
        live.show()
        listen(true)
        floating.refresh()
        sessionBegun = false
        try { opened.start() } catch (_: RuntimeException) { opened.stop(); return sessionFailed(choice) }
        // Over before it began, such as during a phone call. It has said why, and nothing is prepared for it.
        if (session !== opened) return
        sessionBegun = true
        keepWarm(live, choice)
        wakeQuick()
        // A first look in the background lets short commands act at once. Only with screen sharing on.
        if (phone.shareScreen) host.look(::inFront)
        FasterPlanner.opened(phone, choice.brain)
    }

    /** Before a request the voice knows which page is open, so that it can tell what the owner means by "this". */
    private fun inFront(view: ScreenView?) { if (agentRun == null) view?.let { session?.known(PhoneNow.of(it)) } }

    /**
     * The first call of a session no longer pays for a new TLS connection: the brain prepares its own
     * when the session opens and again while it stays open. No key, screen or words are sent.
     */
    private fun keepWarm(live: LiveOverlay, choice: EngineChoice) {
        // Scripted lab sessions never open a provider connection.
        if (sessionLive !== live || BuildConfig.DEBUG && testBrain != null) return
        keepWarm(choice)
        handler.postDelayed({ keepWarm(live, choice) }, KEEP_WARM_MS)
    }

    private fun keepWarm(choice: EngineChoice) {
        warmedAt = SystemClock.uptimeMillis()
        // The planner's own line is opened once, with the session. Follow-up checks and picture searches still use this connection.
        warmer.execute { runCatching { if (FasterPlanner.serves(choice.brain)) phone.model.prepareVoice() else Engines.brain(choice.brain, phone).warm() } }
    }

    /** Which decision model was last asked anything, and when. After a pause GPT-6 Luna's first answer comes late, and Google has closed the line,
     * so an empty question goes ahead of the owner's. */
    @Volatile private var quickAt: Pair<QuickModel, Long>? = null
    private fun wakeQuick() {
        val now = SystemClock.uptimeMillis()
        val model = phone.quickModel
        if (!QuickChoice.ON || quickAt?.let { (last, at) -> last == model && now - at < QUICK_RESTS_MS } == true || BuildConfig.DEBUG && (testBrain != null || QuickChoice.testOff) ||
            !phone.providerReady(model.slot)) return
        quickAt = model to now
        phone.model.prepareChoices(model, Skills.now(), FasterPlanner.splits(sessionChoice?.brain))
    }

    /** Prepares the brain's connection off the main thread. Sends no key, screen or words. */
    private fun warm(brain: Brain?) {
        if (BuildConfig.DEBUG && testBrain != null) return
        warmedAt = SystemClock.uptimeMillis()
        warmer.execute { runCatching { brain?.warm() } }
    }

    @Volatile private var warmedAt = 0L
    private val warmer = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** An event of this app's own that says nothing about the page in front. The chat is read like any app, so its events count. */
    private fun ours(event: AccessibilityEvent) = event.packageName?.toString() == packageName && !fromChat(event)
    private fun fromChat(event: AccessibilityEvent) = phone.chatInFront && event.packageName?.toString() == packageName &&
        windows.firstOrNull { it.id == event.windowId }?.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION

    /** The planner's hands are pressing something at this moment. */
    internal val acting: Boolean get() = SystemClock.uptimeMillis().let { now -> listOfNotNull(agentRun?.hands, sessionHands).any { now <= it.pause.actingUntil } }

    /** A window change that is Airhand's own pill or pointer moving, which says nothing about the app. */
    private fun ownWindow(event: AccessibilityEvent): Boolean {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return false
        val window = windows.firstOrNull { it.id == event.windowId } ?: return false
        return window.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
    }

    /** Stop Airhand, removing a key and the service going away all end the session and its microphone. */
    internal fun endSession() { session?.stop() }
    /** Setup › Calls showed or hid the camera button. */
    internal fun cameraSetting() { sessionLive?.cameraSetting() }

    private fun sessionFailed(choice: EngineChoice?) {
        val who = choice?.let { c -> runCatching { Engines.info(Part.CONVERSATION, c.conversation).provider }.getOrNull() }
            ?.takeIf { it.isNotBlank() }
        val note = if (who == null) "The chosen live setup couldn’t start. Nothing was sent. Check Setup."
            else "$who couldn’t start. Nothing was sent. Check Setup."
        tell(note)
    }

    private val sessionListener = object : LiveOverlay.Listener {
        override fun onEnd() { session?.stop() }
        override fun onMute(on: Boolean) { session?.mute(on) }
        override fun onTyped(text: String) { session?.typed(text) }
        override fun onContinue() { agentRun?.hands?.pause?.release(); sessionHands?.pause?.release() }
        override fun onMarksCleared() { keeper?.clear() }
        override fun onUndrawn() { drawn?.clear("warning") }
        override fun onRebuilt() { keeper?.moved(); drawn?.clear("rebuilt") }
        override fun onTouchOutside() {
            marksTouched()
            // Quick steps between tasks use the session's hands; a touch outside Airhand's own action pauses them.
            sessionHands?.pause?.let { pause -> SystemClock.uptimeMillis().let { now -> if (now > pause.actingUntil) pause.touched(now) } }
            val run = agentRun ?: return
            if (SystemClock.uptimeMillis() > run.hands.pause.actingUntil) ownerTouched(run)
        }
    }

    /** The session's own hands and permit for looks, quick commands and single steps between tasks. */
    private fun sessionTools(): Pair<PhoneHands, AccessWindow>? {
        val live = sessionLive ?: return null
        val current = sessionPermit
        val turn = latestTurn
        if (current != null && toolsTurn == turn && current.active()) return sessionHands!! to current
        current?.close()
        toolsTurn = turn
        val permit = AccessWindow.agent(SystemClock::elapsedRealtime) {
            screenAvailable() && sessionLive === live && latestTurn == turn
        }
        val hands = PhoneHands(this, { permit.active() && screenAvailable() }, speaking = held, fields = memory.actions.newFields(),
            spokenFinal = live.spokenFinal(session is VoiceSession) {
                sessionLive === live && phone.shareScreen && !phone.muteVoice && sessionHands?.pause?.paused == false
            },
            onTarget = { aim -> if (aim == null) { live.released(); null } else if (sessionLive !== live) null else live.aim(aim) },
            onScroll = { motion -> if (sessionLive === live) live.scroll(motion) },
            onWork = { if (sessionLive === live) { pageMoved(); undraw("work"); live.work() } }, ownPicture = { live.cameraAt }, onGesture = live::giveWay, bar = { live.barAt }, buttons = { live.buttonsAt },
            onPrompt = { _ -> live.on(LiveEvent.Working(getString(R.string.answer_prompt))) },
            front = { frontActivity }, frontAt = { frontAt }, appeared = windowAges::at, notes = learner.notes)
        sessionPermit = permit
        sessionHands = hands
        sessionExecutor = AgentExecutor(hands, permit, held = held, actions = memory.actions)
            { note -> live.on(LiveEvent.Working(note)) }
            .also { executor -> if (sessionChoice != null)
                executor.forRun(liveRun ?: java.util.UUID.randomUUID().toString(), liveApproval) }
        return hands to permit
    }

    /** The app that was opened last while the owner spoke, and whether the request that begins now is the one it was opened for. */
    @Volatile private var earlyOpened: HeadStart.Opened? = null
    @Volatile private var earlyMine = false
    private fun takeEarly() = earlyOpened.takeIf { earlyMine }.also { earlyOpened = null; earlyMine = false }

    private val earlyStage: HeadStart.Stage = object : HeadStart.Stage {
        override fun free(): Boolean {
            val live = sessionLive ?: return false
            return session != null && !busy && callUsable() && phone.shareScreen && !calling() && !live.readback.active && !live.cameraFocus &&
                sessionHands?.pause?.recent(SystemClock.uptimeMillis()) != true && (testEarly != null || phone.providerReady(phone.quickModel.slot))
        }

        override fun ask(words: String, answered: (String?) -> Unit): AutoCloseable {
            val opened = session
            val model = phone.quickModel
            val permit = AccessWindow.agent(SystemClock::elapsedRealtime) { session === opened && screenAvailable() }
            val ask = testEarly ?: phone.model::choose
            kotlin.concurrent.thread(isDaemon = true, name = "airhand-early") {
                val app = runCatching {
                    val apps = EarlyApp.offered(PhoneHands.apps(this@PhoneService), words)
                    EarlyApp.read(ask(EarlyApp.body(words, frontTitle(), apps, model), permit), apps, model).certain(model)
                }.getOrNull()
                quickAt = model to SystemClock.uptimeMillis()
                handler.post { if (permit.active()) answered(app) }
            }
            return AutoCloseable { permit.close() }
        }

        /** With the hands, checks and limits of every step in a call ([LocalMoves.choose], [AgentExecutor]). */
        override fun open(app: String, words: String, current: () -> Boolean, done: (Boolean) -> Unit) {
            val opened = session
            earlyOpened = null
            agentThread.execute {
                fun on() = session === opened && current() && free()
                var front = ""
                var coming = false
                val hands = if (on()) sessionTools()?.first else null
                val executor = sessionExecutor
                val went = runCatching {
                    // With its picture, as before any step that no planner has seen ([Reflexes.clearPage]).
                    val view = hands?.observe()?.takeIf { it.appName != app }
                    front = view?.appName.orEmpty()
                    val apps = hands?.apps().orEmpty()
                    val step = view?.let { LocalMoves.choose(QuickChoice.OPEN, app, words, it, apps, memory.actions.moves, false).step }
                    val result = if (step == null || executor == null) null else executor.execute(words, view, apps, step, listOf(words), openOnly = true, current = ::on)
                    // A request that begins meanwhile ends these hands. What had gone out by then counts.
                    coming = LaunchCheck.cutShort(result, on())
                    result is Done.Changed || coming || result != null && frontTitle() == app
                }.getOrDefault(false)
                if (went) earlyOpened = HeadStart.Opened(app, front, coming)
                handler.post {
                    if (session !== opened) return@post
                    if (agentRun == null) sessionLive?.on(LiveEvent.Listening)
                    done(went)
                    // The planner can look at the new page before the request comes.
                    if (went) host.spoken()
                }
            }
        }

        override fun handedOver(mine: Boolean) { earlyMine = mine; if (!mine) earlyOpened = null }
    }

    private val host = object : SessionHost {
        override val early: HeadStart.Stage get() = earlyStage

        override fun show(event: LiveEvent) {
            // The person said something new, so the old answer is over.
            // Both kinds of marks end: the checked ones the keeper follows and a live reply's single mark.
            if (event is LiveEvent.Heard && event.text.isNotBlank()) {
                keeper?.clear(MarkKeeper.Ended.SPOKE)
                sessionLive?.on(LiveEvent.Marks(emptyList()))
            }
            sessionLive?.on(event)
        }

        override fun begin(words: String): Boolean {
            // Right after "wait" the old task may still be ending. Keep the new request and start it then.
            if (agentRun?.context?.privateRequest == true) {
                show(LiveEvent.Result("Wait for the previous task to end, then ask again.", false))
                return false
            }
            if (agentRun != null) { memory.hold(words); return true }
            return begin(AgentLoop.Request(words))
        }

        // Never queue a continuation behind a finishing task.
        override fun beginSpoken(retry: SpokenResume.Retry) =
            session is VoiceSession && agentRun == null && retry.current() &&
                begin(AgentLoop.Request(retry.owner), retry)

        fun begin(request: AgentLoop.Request, retry: SpokenResume.Retry? = null): Boolean {
            // A speed picked in Setup during the session starts with this request. Another model waits for the next session.
            val choice = sessionChoice?.let { now ->
                phone.liveChoice()?.takeIf { it == now.copy(brain = it.brain) && Engines.sameModel(it.brain, now.brain) } ?: now
            }?.also { sessionChoice = it } ?: return false
            val words = request.goal
            if (!phone.shareScreen) {
                val who = runCatching { Engines.info(Part.BRAIN, choice.brain).provider }.getOrNull().orEmpty()
                show(LiveEvent.Result(getString(R.string.share_screen_needed, who.ifBlank { "the chosen service" }), false))
                return false
            }
            val brain = testBrain?.invoke(words) ?: runCatching {
                Engines.brain(choice.brain, phone)
            }.getOrNull() ?: run {
                show(LiveEvent.Result("This configuration can’t work on the screen yet.", false))
                return false
            }
            // The reading made while the person spoke, if the screen has not changed since. The run's own
            // events after this moment are checked by its hands.
            // A reading made while the camera's picture had the focus does not show which window has it.
            val covered = sessionLive?.cameraFocus == true
            return beginAgent(words, brain, request.owner, words, liveApproval, request.version, personal = liveApproval.personal,
                thread = memory.thread, retry = retry,
                card = sessionLive?.closedCard().orEmpty(), early = ::takeEarly) {
                sessionHands?.takeIf { phone.shareScreen && session != null && !covered }?.ready()
            }
        }

        override fun liveFollowUp(words: String): Boolean {
            val run = agentRun ?: return false
            if (run.question != null) return false
            // Block dispatch while changing both the request and its approval context.
            speechStarts++
            speakingNow = true
            try {
                if (!run.loop.liveFollowUp(words)) return false
                sessionLive?.withdraw()
                liveApproval.input(words, typed = false, followUp = true)
                if (!run.context.privateRequest) memory.thread.owner(words)
                return true
            } finally {
                speakingNow = false
            }
        }

        override val pendingAnswer get() = agentRun?.let { it.question != null && it.permit.active() } == true
        override fun canAnswer(words: String) = agentRun?.let { it.question != null && it.loop.canAnswer(words) } == true

        override val waitingForOwner get() = speakingNow || agentRun?.hands?.pause?.paused == true

        override fun answer(words: String): Boolean {
            val private = agentRun?.context?.privateRequest == true
            return answerAgent(words, (session as? VoiceSession)?.understood() == true).also {
                if (!it) return@also
                memory.thread.answer(words, private)
                if (private) phone.recorder.privateReply()
            }
        }

        override fun spoken() {
            if (!FasterPlanner.on || !callUsable() || !phone.shareScreen || agentRun != null || sessionLive?.cameraFocus == true) return
            look { view -> if (view != null && agentRun == null) { inFront(view); FasterPlanner.show(phone, view) } }
        }

        override fun ready() {
            val opened = session ?: return
            if (!callUsable() || !phone.shareScreen || agentRun != null) return
            // The connection too, in case it was dropped since the last warm-up. Sends no key, screen or words.
            sessionChoice?.let { choice -> if (SystemClock.uptimeMillis() - warmedAt > REWARM_MS) keepWarm(choice) }
            wakeQuick()
            agentThread.execute {
                if (session !== opened || agentRun != null) return@execute
                val (hands, _) = sessionTools() ?: return@execute
                if (sessionApps.isEmpty()) sessionApps = hands.apps()
                if (sessionLive?.cameraFocus != true) hands.prime()
            }
        }
        override val approval get() = liveApproval
        override fun stopTask() {
            undraw("stop")
            // Invalidate queued single steps too, even if Stop did not start a new turn.
            latestTurn = Long.MIN_VALUE
            sessionPermit?.close()
            memory.stop()
            sessionHands?.forget()
            stopAgent()
        }

        override fun advance(turn: Long, run: String) {
            liveRun = run
            latestTurn = turn
            sessionView = null
        }

        override fun execute(turn: Long, decision: Decision, ownerWords: List<String>, callback: (Done) -> Unit) {
            val opened = session ?: return
            val speech = speechStarts
            fun current() = turn == latestTurn && session === opened && phone.shareScreen && screenAvailable() &&
                (decision.effect != Effect.COMMIT || speechStarts == speech)
            if (!current()) return callback(Done.Refused("That step was from an earlier turn."))
            agentThread.execute {
                val tools = if (current()) sessionTools() else null
                val seen = sessionView
                val executor = sessionExecutor
                val done = when {
                    tools == null || seen == null || executor == null -> Done.Refused("Look at the screen first.")
                    else -> executor.execute(ownerWords.joinToString(" "), seen, sessionApps,
                        decision, ownerWords, current = ::current)
                }
                // A final action that was dispatched always reports its outcome, even when a newer turn began.
                // The executor's flags describe this step only when it ran; a skipped step dispatched nothing.
                val ran = tools != null && seen != null && executor != null
                val late = if (ran) SessionMemory.lateOutcome(executor!!.attempted, executor.verified, done, decision.note) else null
                handler.post {
                    if (session === opened && turn != latestTurn) late?.let(::show)
                    if (session !== opened || turn != latestTurn) return@post
                    sessionView = when (done) {
                        is Done.Changed -> done.view
                        is Done.Unchanged -> done.view
                        is Done.Refused -> null
                    }
                    callback(done)
                }
            }
        }

        override fun hiddenPlayback(turn: Long, pause: Boolean, callback: (String?) -> Unit) {
            val opened = session ?: return
            val view = sessionView ?: return callback(null)
            fun current() = session === opened && turn == latestTurn && phone.shareScreen && screenAvailable()
            agentThread.execute {
                val hands = if (current()) sessionTools()?.first else null
                val result = hands?.hiddenPlayback(view, pause, ::current)
                handler.post { if (session === opened && latestTurn == turn) callback(result) }
            }
        }

        override fun look(callback: (ScreenView?) -> Unit) {
            val opened = session ?: return
            val turn = latestTurn
            agentThread.execute {
                if (session !== opened || latestTurn != turn) return@execute
                val (hands, _) = sessionTools() ?: run { handler.post { callback(null) }; return@execute }
                if (sessionApps.isEmpty()) sessionApps = hands.apps()
                val view = if (phone.shareScreen) hands.observe() else null
                handler.post {
                    if (session !== opened || latestTurn != turn) return@post
                    sessionView = view.takeIf { phone.shareScreen }
                    callback(sessionView)
                }
            }
        }

        override fun ended() {
            unwatchScreen()
            keeper?.clear(MarkKeeper.Ended.SESSION_END)
            drawn?.clear("session_end")
            FasterPlanner.ended()
            CameraSight.forget()
            session = null
            speakingNow = false
            liveApproval.clear()
            memory.end()
            agentRun?.context?.hungUp()
            memory.thread.pause(SystemClock.elapsedRealtime())
            phone.callEnded(memory.thread.transcript, (SystemClock.elapsedRealtime() - sessionBegan) / 1000)
            latestTurn = Long.MIN_VALUE
            liveRun = null
            sessionChoice = null
            sessionPermit?.close()
            sessionPermit = null
            sessionHands = null
            learner.ended()
            sessionExecutor = null
            sessionView = null
            sessionLive?.close()
            sessionLive = null
            if (agentRun == null) listen(false)
            phone.instant?.lines?.look()
            if (phone.hideOrbAfterCall && sessionBegun) floating.hideAfterCall()
            floating.refresh()
        }
    }

    /** While idle, only window changes arrive, which say which activity is in front. Content and touch events need a run. */
    private fun listen(on: Boolean) {
        val info = serviceInfo ?: return
        val base = android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
            AccessibilityEvent.TYPE_WINDOWS_CHANGED
        info.eventTypes = if (on) base or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
            AccessibilityEvent.TYPE_VIEW_CLICKED or AccessibilityEvent.TYPE_VIEW_LONG_CLICKED or
            AccessibilityEvent.TYPE_VIEW_SCROLLED else base
        serviceInfo = info
    }

    override fun onInterrupt() = Unit
    override fun onDestroy() {
        unwatchScreen()
        // Ends the session, its microphone and its task before anything else goes.
        session?.stop()
        sessionWave.cancel()
        if (active === this) { connection = null; Controls.left(); phone.callChanged() }
        phone.conversationReset = {}
        phone.instant?.close()
        phone.instant = null
        message.clear()
        stopAgent()
        floating.stop()
        display.close()
        runCatching { getSystemService(android.hardware.display.DisplayManager::class.java).unregisterDisplayListener(displays) }
        keeper?.clear()
        drawn?.clear("service")
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        private const val KEEP_WARM_MS = 45_000L
        /** After this long without a question the next one to the decision model may be answered late. */
        private const val QUICK_RESTS_MS = 180_000L
        /** Speech warms the connection again when the last warm-up is older than this. */
        private const val REWARM_MS = 10_000L
        /** Nobody is looking any more. */
        private const val MARKS_MS = 60_000L
        private var connection: WeakReference<PhoneService>? = null
        internal val active get() = connection?.get()
        /** Lab tests only: a fixed brain for live-session requests, so no provider is called. Null in normal use. */
        /** Lab tests: the session speaks whole requests, as the voice agents do. */
        @Volatile internal var testSettled = false
            get() = BuildConfig.DEBUG && field
        @Volatile internal var testBrain: ((String) -> Brain)? = null
            get() = if (BuildConfig.DEBUG) field else null
        /** Lab tests only: what stands in for the check of new words next to [testBrain]. */
        @Volatile internal var testRouter: LiveFollowUp? = null
            get() = if (BuildConfig.DEBUG) field else null
        /** Lab tests only: what stands in for the decision model's view of an answer next to [testBrain]. */
        @Volatile internal var testAnswer: ((HeldStep, String, AccessWindow) -> FinalAnswer.Said?)? = null
            get() = if (BuildConfig.DEBUG) field else null
        /** Lab tests only: what stands in for the quick choices next to [testBrain]. */
        @Volatile internal var testQuick: QuickChoice? = null
            get() = if (BuildConfig.DEBUG) field else null
        /** Lab tests only: what stands in for the question while the owner speaks. */
        @Volatile internal var testEarly: ((Map<String, Any?>, AccessWindow) -> Map<String, Any?>)? = null
            get() = if (BuildConfig.DEBUG) field else null
        /** Lab tests only: what stands in for the web when found pictures are loaded. */
        @Volatile internal var testDial: WebFetch.Dial? = null
            get() = if (BuildConfig.DEBUG) field else null
        /** Lab tests only: prepared findings next to [testBrain], so nothing is looked up for money. */
        @Volatile internal var testSearch: ((Act.FindPictures, AccessWindow) -> PictureRequest.Matches?)? = null
            get() = if (BuildConfig.DEBUG) field else null
        /** Lab tests only: the helper that sums up an ended call. */
        @Volatile internal var testSummary: ((SessionTranscript.Fold) -> SessionTranscript.FoldReply)? = null
            get() = if (BuildConfig.DEBUG) field else null
        /** Lab tests only: what stands in for a call. Null in normal use. */
        @Volatile internal var testCall: ((PhoneApp, EngineChoice, SessionHost) -> RunningSession?)? = null
            get() = if (BuildConfig.DEBUG) field else null
        /** Lab tests only: sees each live-session event the overlay shows. */
        @Volatile internal var testEvents: ((LiveEvent) -> Unit)? = null
            get() = if (BuildConfig.DEBUG) field else null
    }
}
