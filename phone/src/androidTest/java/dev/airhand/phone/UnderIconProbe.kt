package dev.airhand.phone

import android.app.Instrumentation
import android.app.UiAutomation
import android.graphics.Rect
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Lab only, free: SpokenHand's own fingers on controls that lie exactly under the floating icon and its words, and the owner's
 * finger on Stop while SpokenHand aims, waits, reads and presses. A call and a run are open with the app's own hands; the planner is a
 * stand-in that waits. The page ([dev.airhand.lab.UnderActivity]) logs every touch it gets with Android's own time, so a press that it
 * did not get landed on the icon's window.
 */
internal class UnderIconProbe(private val host: Instrumentation, private val ui: UiAutomation,
                              private val shell: (String) -> String, private val report: Bundle, private val times: Int) {
    private val pkg = host.targetContext.packageName
    private val phone = host.targetContext.applicationContext as PhoneApp
    private val lines = mutableListOf<String>()
    private fun say(line: String) { lines += line; android.util.Log.i("AirhandUnder", line) }
    private fun <T> onUi(step: () -> T): T { val out = AtomicReference<Result<T>>(); host.runOnMainSync { out.set(runCatching(step)) }; return out.get().getOrThrow() }
    private fun until(ms: Long, step: Long = 10, pass: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < end) { if (pass()) return true; Thread.sleep(step) }
        return pass()
    }
    private val service get() = checkNotNull(PhoneService.active)
    private fun area(id: String): Rect? = ui.windows.filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
        .mapNotNull { it.root }.filter { it.packageName == pkg }.flatMap { it.findAccessibilityNodeInfosByViewId("$pkg:id/$id") }
        .firstOrNull { it.isVisibleToUser }?.let { node -> Rect().also(node::getBoundsInScreen) }
    private fun inner(of: Any, name: String): Any? = of.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(of)

    // ---- The page and what it got

    /** A line of the page: when it was written, and what. */
    private class Got(val at: Long, val what: String) {
        val time get() = what.substringAfter("at=", "0").toLong()
        private val part = what.split(" ")
        val down get() = part[0] == "down"
        val x get() = part[1].toInt()
        val y get() = part[2].toInt()
    }
    private val got = CopyOnWriteArrayList<Got>()
    private var stream: ParcelFileDescriptor? = null
    private fun listen() {
        val pipe = ui.executeShellCommand("logcat -T 1 -v raw -s LabUnder").also { stream = it }
        thread(isDaemon = true) { runCatching { ParcelFileDescriptor.AutoCloseInputStream(pipe).bufferedReader().forEachLine { line ->
            line.trim().split(" ", limit = 2).let { p -> p[0].toLongOrNull()?.let { got += Got(it, p[1]) } } } } }
    }
    private fun count(what: String) = got.count { it.what.startsWith(what) }
    private fun page(vararg spots: Pair<String, Rect>, gone: Int = 0) {
        got.clear()
        val told = spots.joinToString(";") { (name, r) -> "$name:${r.left},${r.top},${r.right},${r.bottom}" }
        shell("am start -W -n dev.airhand.lab/.UnderActivity --ei gone $gone --es spots $told")
        check(until(8_000) { count("laid") > 0 }) { "no page" }
        Thread.sleep(350)
        got.clear()
    }

    // ---- The call, the run and its hands

    @Volatile private var ended = 0L
    private inner class Call(private val to: SessionHost) : RunningSession {
        private var over = false
        override fun start() { VoiceCaptions.modelOnly = true; to.show(LiveEvent.Voice(VoiceAgentState.WORKING)) }
        override fun stop() { if (over) return; over = true; ended = SystemClock.uptimeMillis(); VoiceCaptions.modelOnly = false; to.stopTask(); to.ended() }
        override fun mute(on: Boolean) = to.show(LiveEvent.Muted(on))
        override fun typed(words: String) = Unit
        override fun question(text: String) = Unit
        override fun result(result: AgentResult, recordingId: String?) = Unit
        override fun screenSwitched() = Unit
    }
    private object Waits : Brain {
        override val info = EngineInfo(Part.BRAIN, "scripted", "Scripted", runs = Runs.PHONE)
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            while (permit.active()) Thread.sleep(15)
            return Decision(Act.GiveUp("Stopped"), "Stopped")
        }
    }
    private lateinit var live: LiveOverlay
    private lateinit var hands: PhoneHands
    private lateinit var icon: Rect
    private lateinit var words: Rect
    private var opened = 0L
    private fun open() {
        // A run ends by itself after two minutes.
        if (service.inSession && onUi { service.busy } && SystemClock.uptimeMillis() - opened < 90_000) return
        opened = SystemClock.uptimeMillis()
        close()
        ended = 0
        // The last call may still be leaving.
        check((1..3).any { onUi { service.startSession() }; until(4_000) { service.inSession && area("live_stop") != null } }) { "no icon" }
        live = inner(service, "sessionLive") as LiveOverlay
        check(onUi { service.beginAgent("Lab step", Waits) }) { "no run" }
        check(until(5_000) { service.agentHands != null }) { "no hands" }
        hands = checkNotNull(service.agentHands)
        words("Opening the page.")
        icon = checkNotNull(area("live_stop"))
        words = checkNotNull(area("live_caption")) { "no words" }
    }
    private fun words(text: String) { live.on(LiveEvent.Said(text, model = true)); Thread.sleep(450) }
    private fun close() {
        runCatching { onUi { service.endSession() } }
        until(4_000) { area("live_stop") == null && !service.inSession && !onUi { service.busy } }
        Thread.sleep(400)
    }

    /** The page as the planner gets it, with its picture. Android gives no second one within a third of a second. */
    private fun look(): ScreenView {
        var view = checkNotNull(hands.observe()) { "no view" }
        repeat(6) { if (view.picture == null) { Thread.sleep(350); view = checkNotNull(hands.observe()) } }
        return view
    }
    private val screen get() = Rect(service.getSystemService(android.view.WindowManager::class.java).currentWindowMetrics.bounds)
    private fun spot(r: Rect) = DropSpot(r.centerX() * 1000 / screen.width() + 1, r.centerY() * 1000 / screen.height() + 1)
    private fun ScreenView.ref(name: String) = items.firstOrNull { it.text == name || it.hint == name }?.ref
    private fun told(done: Done?) = when (done) { null -> "threw"; is Done.Refused -> "refused (${done.reason.take(70)})"; else -> done::class.simpleName.orEmpty() }

    /** The owner's finger: a touch screen of its own, so it comes the same way as a person's. One that instrumentation injects gets lost
     * while SpokenHand's own finger is on the page, where a person's does not. */
    private var screenPipes: Array<ParcelFileDescriptor>? = null
    private var ownerHand: java.io.OutputStream? = null
    private fun plug() {
        val pipes = ui.executeShellCommandRw("uinput -").also { screenPipes = it }
        ownerHand = ParcelFileDescriptor.AutoCloseOutputStream(pipes[1])
        fun axis(name: String, most: Int) = """{"code":"$name","info":{"value":0,"minimum":0,"maximum":$most,"fuzz":0,"flat":0,"resolution":0}}"""
        send("""{"id":1,"command":"register","name":"Lab finger","vid":6353,"pid":19985,"bus":"usb","port":"lab/finger","configuration":[""" +
            """{"type":"UI_SET_EVBIT","data":["EV_KEY","EV_ABS"]},{"type":"UI_SET_KEYBIT","data":["BTN_TOUCH"]},""" +
            """{"type":"UI_SET_ABSBIT","data":["ABS_MT_SLOT","ABS_MT_TRACKING_ID","ABS_MT_POSITION_X","ABS_MT_POSITION_Y"]},{"type":"UI_SET_PROPBIT","data":["INPUT_PROP_DIRECT"]}],""" +
            """"abs_info":[${axis("ABS_MT_SLOT", 9)},${axis("ABS_MT_TRACKING_ID", 65535)},${axis("ABS_MT_POSITION_X", screen.width() - 1)},${axis("ABS_MT_POSITION_Y", screen.height() - 1)}]}""")
        Thread.sleep(2_000)
    }
    private fun send(line: String) { checkNotNull(ownerHand).run { write((line + "\n").toByteArray()); flush() } }
    private var touchId = 1
    private fun owner(x: Int, y: Int, held: Long = 60) {
        send("""{"id":1,"command":"inject","events":["EV_ABS","ABS_MT_SLOT",0,"EV_ABS","ABS_MT_TRACKING_ID",${touchId++},"EV_ABS","ABS_MT_POSITION_X",$x,"EV_ABS","ABS_MT_POSITION_Y",$y,"EV_KEY","BTN_TOUCH",1,"EV_SYN","SYN_REPORT",0]}""")
        Thread.sleep(held)
        send("""{"id":1,"command":"inject","events":["EV_ABS","ABS_MT_TRACKING_ID",-1,"EV_KEY","BTN_TOUCH",0,"EV_SYN","SYN_REPORT",0]}""")
    }

    private fun finger(x: Int, y: Int, up: Int = MotionEvent.ACTION_UP, held: Long = 50) {
        val down = SystemClock.uptimeMillis()
        fun event(action: Int) = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x.toFloat(), y.toFloat(), 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        ui.injectInputEvent(event(MotionEvent.ACTION_DOWN), false)
        if (held > 0) Thread.sleep(held)
        ui.injectInputEvent(event(up), false)
    }

    // ---- The scenes

    /** How long Android takes until the window lets a touch through, and until it takes touches again. The finger that asks is cancelled. */
    private fun latency() {
        val through = mutableListOf<Long>(); val spare = mutableListOf<Long>(); val back = mutableListOf<Long>()
        open(); page("Under:button" to icon)
        val spot = Box(icon.centerX(), icon.centerY(), icon.centerX() + 1, icon.centerY() + 1)
        // What Android itself says about who gets a touch there, against who got it.
        fun taker(): String { service.clearCache(); return service.windows.filter { w -> android.graphics.Region().also(w::getRegionInScreen).contains(icon.centerX(), icon.centerY()) }.joinToString("+") { "${it.type}:${it.title}" } }
        say("before: ${taker()}")
        run { val asked = SystemClock.uptimeMillis(); onUi { live.giveWay(spot) }; val seen = mutableListOf<String>()
            while (SystemClock.uptimeMillis() < asked + 200) { finger(icon.centerX(), icon.centerY(), MotionEvent.ACTION_CANCEL, 0); val now = taker(); if (seen.lastOrNull()?.substringAfter(" ") != now) seen += "+${SystemClock.uptimeMillis() - asked}ms $now" }
            say("after: $seen; the page got its first finger +${got.firstOrNull { it.down && it.time >= asked }?.let { it.time - asked }} ms"); onUi { live.released() }; Thread.sleep(200); say("released: ${taker()}") }
        for (growing in listOf(false, true)) {
            through.clear(); spare.clear(); back.clear(); var none = 0
            repeat(times) { n ->
                got.clear()
                val asked = SystemClock.uptimeMillis()
                // As the hands do it: when this returns, the finger goes out.
                val go = java.util.concurrent.atomic.AtomicLong()
                val way = thread { if (live.giveWay(spot)) go.set(SystemClock.uptimeMillis()) else none++ }
                if (growing) live.on(LiveEvent.Said("Word ".repeat(3 + n % 30).trim(), model = true))
                while (SystemClock.uptimeMillis() < asked + 400) { finger(icon.centerX(), icon.centerY(), MotionEvent.ACTION_CANCEL, 0); Thread.sleep(2) }
                way.join(); Thread.sleep(60)
                val freed = onUi { SystemClock.uptimeMillis().also { live.released() } }
                while (SystemClock.uptimeMillis() < freed + 250) { finger(icon.centerX(), icon.centerY(), MotionEvent.ACTION_CANCEL, 0); Thread.sleep(2) }
                Thread.sleep(150)
                got.filter { it.down }.let { all ->
                    all.firstOrNull { it.time >= asked }?.let { through += it.time - asked; if (go.get() > 0) spare += go.get() - it.time }
                    back += (all.lastOrNull { it.time >= freed }?.time ?: freed) - freed
                }
            }
            fun row(all: List<Long>) = all.sorted().let { "n=${it.size} median=${it[it.size / 2]} p90=${it[it.size * 9 / 10]} most=${it.last()} ms" }
            say("latency ${if (growing) "while words grow" else "at rest"}: lets through ${row(through)}; before SpokenHand's finger goes out by at least ${spare.min()} ms, median ${spare.sorted()[spare.size / 2]}; not let out $none; takes again ${row(back)}; call open ${ended == 0L}")
        }
    }

    /** One of SpokenHand's presses. It counts when the page got the finger where it was sent. */
    private inner class Tally(val name: String) {
        var made = 0; var reached = 0; val refused = mutableListOf<String>(); val lost = mutableListOf<String>()
        fun one(at: Rect, sign: String, fingers: Boolean = true, step: () -> Done?) {
            got.clear()
            made++
            val done = runCatching(step).getOrNull()
            until(900) { count(sign) > 0 }
            val here = !fingers || got.any { it.down && at.contains(it.x, it.y) }
            when {
                ended != 0L -> lost += "the call ended"
                here && count(sign) > 0 -> reached++
                done is Done.Refused && done.untouched -> refused += told(done)
                else -> lost += "${told(done)} page=${got.map { it.what.substringBefore(" at=") }}"
            }
            if (ended != 0L) { open() }
        }
        fun tell() = say("$name: made $made, reached the app $reached, lost ${lost.size}, not made ${refused.size}" +
            (lost + refused).groupingBy { it }.eachCount().entries.joinToString("") { "\n    ${it.value} x ${it.key}" })
    }

    private fun under(only: Set<String>?) {
        val far = Rect(200, 1300, 600, 1440)
        open()
        if (only == null || "beside" in only) Tally("swipe beside the icon").run {
            val bar = checkNotNull(live.barAt)
            val x = bar.right - bar.width / 8
            val at = Rect(x - 30, icon.top, x + 30, icon.bottom)
            page("Near:button" to at, "Far:button" to far)
            val s = spot(at)
            repeat(times) {
                check(live.barAt?.contains(Box(x, at.centerY(), x, at.centerY())) == true)
                one(at, "down") { hands.perform(Act.Swipe(s, DropSpot(s.x - 250, s.y)), look(), false) }
            }
            tell()
        }
        if (only == null || "beside" in only) Tally("whole page beside the icon before a row").run {
            val bar = checkNotNull(live.barAt)
            val strip = Rect(bar.left, icon.top, bar.right, icon.bottom)
            page("Delete:button" to Rect(strip.right - 1, strip.top, screen.width(), strip.bottom),
                "Rows:list" to Rect(0, strip.bottom, screen.width(), screen.height()))
            repeat(times) {
                one(strip, "down") { hands.perform(Act.Scroll(null, Direction.RIGHT), look(), false) }
            }
            tell()
        }
        for ((place, name) in listOf("icon" to "under the icon", "words" to "under its words")) {
            if (only != null && place !in only) continue
            open()
            val at = if (place == "icon") icon else words
            // The words go after a while, so they are said anew before each press, and have to be there.
            fun covered() { if (place == "words") { words("Opening the page."); check(area("live_caption")?.let(Rect(at)::intersect) == true) { "the words are not over it" } } }
            fun scene(what: String, kind: String, sign: String, act: (ScreenView) -> Act?) = Tally("$what $name").run {
                open(); page("Under:$kind" to at, "Far:button" to far)
                repeat(times) { open(); one(at, sign) { val view = look(); covered(); act(view)?.let { hands.perform(it, view, false) } ?: Done.Refused("not on the planner's list", untouched = true) } }
                tell()
            }
            val s = spot(at)
            scene("tap", "button", "tap Under") { Act.TapAt(s.x, s.y) }
            scene("double tap", "button", "double Under") { v -> v.ref("Under")?.let { Act.Tap(it, double = true) } }
            scene("hold", "button", "hold Under") { v -> v.ref("Under")?.let { Act.LongPress(it) } }
            scene("swipe", "button", "down") { Act.Swipe(s, DropSpot(s.x + 180, s.y + 60)) }
            // Not a final one: it is made without a warning.
            for ((from, to) in listOf(at to far, far to at)) Tally("drag ${if (from === at) "from" else "to a place"} $name").run {
                page("Lamp:item" to from, "Basket:place" to to)
                repeat(times) {
                    open(); val view = look(); covered()
                    one(from, "dropped") { AgentExecutor(hands, AccessWindow.agent(SystemClock::uptimeMillis) { true }).forRun("lab", null).execute("Move the lamp", view, emptyList(),
                        Decision(Act.DragDrop(checkNotNull(view.ref("Lamp")), view.ref("Basket")), "Moving the lamp"), listOf("Move the lamp")) }
                }
                tell()
            }
            Tally("type $name").run {
                page("Name:field" to Rect(at.left, at.top, maxOf(at.right, at.left + 400), at.bottom), "Far:button" to far)
                repeat(times) { n ->
                    made++
                    open(); val view = look(); covered()
                    val text = "Lab word $n"
                    val done = view.ref("Name")?.let { hands.perform(Act.Type(it, text), view, false) } ?: Done.Refused("not on the planner's list", untouched = true)
                    if (ended != 0L) { lost += "the call ended"; open() }
                    else if (hands.quickLook()?.items?.any { it.editable && it.text == text } == true) reached++ else if (done is Done.Refused && done.untouched) refused += told(done) else lost += told(done)
                }
                tell()
            }
        }
        val s = spot(icon)
        if (only == null || "moved" in only) Tally("tap under the icon just after its panel opened and closed").run {
            open(); page("Under:button" to icon)
            repeat(times) { n ->
                open(); val view = look()
                live.tools(true); Thread.sleep(300); live.tools(false); Thread.sleep(n % 8 * 25L)
                one(icon, "tap Under") { hands.perform(Act.TapAt(s.x, s.y), view, false) }
            }
            tell()
        }
        if (only == null || only.any { "grown" in it }) for ((when_, name) in listOf("before" to "tap under words that have just grown", "during" to "tap under words that grow in the last moment",
            "between" to "double tap under words that grow between its taps")) if (only?.contains("grown-between") != true || when_ == "between") Tally(name).run {
            open(); words("Yes.")
            val short = checkNotNull(area("live_caption"))
            val at = Rect(short.centerX() - 200, short.bottom + 12, short.centerX() + 200, short.bottom + 100)
            page("Under:button" to at)
            val t = spot(at)
            repeat(times) { n ->
                open(); words("Yes.")
                val view = look()
                val long = "The page is open now, and this sentence goes on over several lines while the next step is made, number $n."
                val grow = { live.on(LiveEvent.Said(long, model = true)) }
                // In the last moment: after the hands have asked for the way, before Android has the finger.
                if (when_ == "before") { grow(); Thread.sleep(n % 6 * 20L); one(at, "tap Under") { hands.perform(Act.TapAt(t.x, t.y), view, false) } }
                else {
                    // From 70 ms before the hands ask for the way to 40 ms after it, or to the end of a double-tap.
                    val by = if (when_ == "during") n * 110L / times - 70 else n * 160L / times
                    val was = lost.size
                    asking({ if (by <= 0) { grow(); Thread.sleep(-by) } else thread { Thread.sleep(by); grow() } }) {
                        if (when_ == "during") one(at, "tap Under") { hands.perform(Act.TapAt(t.x, t.y), view, false) }
                        else one(at, "double Under") { hands.perform(Act.Tap(checkNotNull(view.ref("Under")), double = true), view, false) }
                    }
                    if (area("live_caption")?.let(Rect(at)::intersect) != true) say("FAULT: the words did not grow over it")
                    if (lost.size > was) lostAt += by
                }
            }
            tell()
            if (lostAt.isNotEmpty()) say("    lost when the words grew this many ms after the hands asked for the way: ${lostAt.sorted()}")
            lostAt.clear()
        }
    }
    private val lostAt = mutableListOf<Long>()
    /** Does [first] at the very moment the hands ask the overlay for the way, during [step]. */
    private fun asking(first: () -> Unit, step: () -> Unit) {
        val field = PhoneHands::class.java.getDeclaredField("onGesture").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val real = field.get(hands) as (Box, List<Box>) -> Boolean
        val asked: (Box, List<Box>) -> Boolean = { reach, spots -> first(); real(reach, spots) }
        field.set(hands, asked)
        try { step() } finally { field.set(hands, real) }
    }

    private inner class Stops(val name: String) {
        var made = 0; var stopped = 0; var through = 0; var pressedAt = 0L; val took = mutableListOf<Long>(); val more = mutableListOf<String>()
        /** Presses Stop now, and waits for the end of the task. */
        fun press(off: Int = 0) {
            made++
            val at = SystemClock.uptimeMillis()
            pressedAt = at
            owner(icon.centerX() + off, icon.centerY() - off / 2)
            if (until(1_500, 5) { ended != 0L && !onUi { service.busy } }) { stopped++; took += ended - at }
            Thread.sleep(250)
            // SpokenHand's own finger comes down on the middle.
            if (got.any { it.down && it.time >= at && icon.contains(it.x, it.y) && (off == 0 || kotlin.math.abs(it.x - icon.centerX() - off) < 3) }) through++
        }
        fun tell() = say("Stop $name: pressed $made, ended the task $stopped, reached the app under it $through" +
            took.sorted().let { if (it.isEmpty()) "" else ", ${it[it.size / 2]} ms, most ${it.last()} ms" } + more.groupingBy { it }.eachCount().entries.joinToString("") { "; ${it.value} x ${it.key}" })
    }
    private fun stops(only: Set<String>?) {
        open()
        val far = Rect(200, 1300, 600, 1440)
        val t = spot(far)
        fun scene(key: String, name: String, step: Stops.(Int) -> Unit) {
            if (only != null && key !in only) return
            Stops(name).run {
                repeat(times) { n -> open(); step(n); close() }
                tell()
            }
        }
        fun ask(step: () -> Done?) = AtomicReference<Done?>().let { out -> out to thread { out.set(runCatching(step).getOrNull()) } }
        scene("aimed", "while a step is aimed elsewhere") { n ->
            page("Under:button" to icon, "Far:button" to far); val view = look()
            hands.prepare(Act.TapAt(t.x, t.y), view)
            Thread.sleep(n * 400L / times)
            val (_, step) = if (n % 2 == 0) null to null else ask { hands.perform(Act.TapAt(t.x, t.y), view, false) }
            press(); step?.join()
        }
        scene("refused", "during a step that is refused") { n ->
            page("Far:button" to far, "Under:button" to icon); val view = look()
            page("Under:button" to icon)
            val (done, step) = ask { hands.perform(Act.Tap(checkNotNull(view.ref("Far"))), view, false) }
            Thread.sleep(60 + n * 1_300L / times)
            press(); step.join(); more += told(done.get())
        }
        scene("read", "while a page is read") { n ->
            page("Rows:list" to Rect(100, 700, 1500, 1600), "Under:button" to icon); val view = look()
            val read = AtomicReference<String>()
            val reader = thread { read.set(runCatching { hands.readText(Act.ReadText(null, PageReader.Reach.ALL), view)?.status ?: "nothing told" }.getOrElse { "threw ${it.message}" }) }
            check(until(6_000, 2) { got.any { it.down } }) { "it did not read on" }
            Thread.sleep(n * 1_500L / times)
            press()
            val fingers = got.count { it.down }
            reader.join(8_000); Thread.sleep(400)
            more += (read.get() ?: "still reading").take(40) + if (got.count { it.down } > fingers) ", and a finger after it" else ""
        }
        scene("double", "between the two taps of a double-tap") { n ->
            page("Far:button" to far, "Under:button" to icon); val view = look()
            val (_, step) = ask { hands.perform(Act.Tap(checkNotNull(view.ref("Far")), double = true), view, false) }
            check(until(4_000, 1) { got.any { it.down } }) { "no first tap" }
            Thread.sleep(n * 100L / times)
            press(); step.join(); more += if (count("double") > 0) "second tap was out already" else "no second tap"
        }
        // The owner's finger is already down when SpokenHand's next one goes out: Android ends the owner's for it.
        for ((key, name) in listOf("meets" to "a moment before a tap goes out", "meets-second" to "a moment before the second tap goes out"))
            scene(key, name) { n ->
                page("Far:button" to far, "Under:button" to icon); val view = look()
                val act = if (key == "meets") Act.TapAt(t.x, t.y) else Act.Tap(checkNotNull(view.ref("Far")), double = true)
                val pressed = AtomicReference<Thread>()
                val (done, step) = ask { var out: Done? = null; asking({ pressed.set(thread { if (key != "meets") Thread.sleep(20 + n * 80L / times); press() }); if (key == "meets") Thread.sleep(n * 70L / times) }) {
                    out = hands.perform(act, view, false) }; out }
                step.join(); pressed.get()?.join() ?: run { more += "not pressed, no finger went out"; return@scene }
                more += "taps on the page ${count("tap")} double ${count("double")}, ${told(done.get())}"
            }
        // On the very pixel of SpokenHand's finger, and as a person aims, a millimetre or two beside it.
        for ((key, name, target) in listOf(Triple("after", "just after a tap elsewhere", far), Triple("after-under", "just after a tap under the icon", icon),
            Triple("after-pixel", "on the very pixel, just after a tap under the icon", icon)))
            scene(key, name) { n ->
                page("Far:button" to far, "Under:button" to icon); val view = look(); val s = spot(target)
                val (done, step) = ask { hands.perform(Act.TapAt(s.x, s.y), view, false) }
                if (!until(4_000, 1) { count("up") > 0 }) { more += "not pressed, no tap: ${told(done.get())} ${got.map { it.what }}"; return@scene }
                Thread.sleep(n * 200L / times)
                press(if (key == "after-under") listOf(8, -8, 16, -16, 24, -24)[n % 6] else 0); step.join()
            }
        // A person's finger may also come while SpokenHand's own is down or about to be.
        scene("while-under", "while a tap under the icon is under way") { n ->
            page("Under:button" to icon); val view = look(); val s = spot(icon)
            val pressed = AtomicReference<Thread>()
            asking({ pressed.set(thread { Thread.sleep(n * 160L / times); press(listOf(8, -8, 16, -16, 24, -24)[n % 6]) }) }) { hands.perform(Act.TapAt(s.x, s.y), view, false) }
            pressed.get()?.join() ?: run { more += "not pressed, no finger went out" }
        }
    }

    private fun finals(only: Set<String>?) {
        val far = Rect(900, 1200, 1300, 1340)
        fun execute(view: ScreenView, act: Act): Done = AgentExecutor(hands, AccessWindow.agent(SystemClock::uptimeMillis) { true }).forRun("lab", null)
            .execute("Order the lamp", view, emptyList(), Decision(act, "Ordering the lamp", Effect.COMMIT, kind = AgentGate.Kind.BUY), listOf("Order the lamp"))
        open()
        val s = spot(icon); val t = spot(words)
        // Over the spot during the whole warning, as the warning's own words are.
        fun cover() { live.on(LiveEvent.Said("Ordering the lamp for you now.", model = true)) }
        fun act(kind: String, view: ScreenView, at: DropSpot) = if (kind == "drag") Act.DragDrop(checkNotNull(view.ref("Pay")) { "nothing to drag" }, view.ref("Basket")) else Act.TapAt(at.x, at.y)
        // A final drag is never made, wherever it is ([Hands.NO_DRAG]). What it did before that, and Stop in it, is in the history of this file.
        for (kind in listOf("tap", "drag")) {
            val sign = if (kind == "tap") "tap Pay" else "dropped"
            val spots = { at: Rect -> arrayOf("Pay:${if (kind == "tap") "button" else "item"}" to at, "Basket:place" to far) }
            // Stop is there, so nothing may be announced or pressed.
            if (only == null || "$kind-icon" in only) for (end in if (kind == "drag") listOf("from", "to", "far from") else listOf("at")) {
                var told = 0; var warned = 0; var touched = 0
                repeat(times) {
                    open()
                    page(*if (end == "to") arrayOf("Pay:item" to far, "Basket:place" to icon) else spots(if (end == "at" || end == "from") icon else Rect(200, 700, 600, 840)))
                    val view = look()
                    val watch = thread { if (until(3_000, 5) { live.readback.active }) warned++ }
                    val done = execute(view, act(kind, view, s))
                    if (done is Done.Refused && done.untouched && done.reason == (if (kind == "drag") Hands.NO_DRAG else Hands.UNDER)) told++ else say("    ${told(done)}")
                    watch.join(); if (got.any { it.down } || ended != 0L) touched++
                }
                say("final $kind $end the icon: asked $times, refused with the reason $told, announced $warned, touched anything $touched")
            }
            if (kind == "drag") continue
            if (only == null || "$kind-words" in only) Tally("final $kind under the words").run {
                repeat(times) {
                    open(); page(*spots(words))
                    val view = look()
                    var warned = 0L
                    val watch = thread { if (until(12_000, 5) { live.readback.active }) { warned = SystemClock.uptimeMillis(); while (live.readback.active && count("down") == 0) { cover(); Thread.sleep(400) } } }
                    var over = false
                    one(words, sign) { execute(view, act(kind, view, t)).also { over = area("live_caption")?.let(Rect(words)::intersect) == true } }
                    watch.join()
                    if (!over) say("FAULT: the words were not over it")
                    val out = got.firstOrNull { it.down }?.time
                    if (warned == 0L || out != null && out < warned + 1_500) say("FAULT: final $kind went out without its warning")
                    if (count(sign) > 1) say("FAULT: final $kind went out ${count(sign)} times")
                }
                tell()
            }
            // The same with nothing of SpokenHand's near it.
            if (only == null || "$kind-free" in only) Tally("final $kind with nothing over it").run {
                val clear = Rect(200, 1000, 600, 1140)
                repeat(times) { open(); page(*spots(clear)); val view = look(); one(clear, sign) { execute(view, act(kind, view, spot(clear))) } }
                tell()
            }
            // The owner's finger anywhere else ends it as well, before the press and during a hold.
            if (only == null || "$kind-veto" in only) Stops("by a touch elsewhere on the page, in a final $kind").run {
                repeat(times) { n ->
                    open(); page(*spots(words), "Else:button" to Rect(200, 1500, 600, 1640)); val view = look()
                    val step = thread { runCatching { execute(view, act(kind, view, t)) } }
                    check(until(8_000, 5) { live.readback.active }) { "no warning" }
                    if (n % 2 == 0) Thread.sleep(200 + n * 1_600L / times) else until(8_000, 1) { got.any { it.down } }
                    made++; owner(400, 1570); step.join()
                    if (count(sign) == 0) stopped++ else more += if (n % 2 == 0) "touched in the warning, and it was done" else "touched after the press, it was done already"
                    close()
                }
                tell()
            }
            // Over the whole of it: the warning, the moment of the press and, for a drag, the hold and the way.
            for (part in listOf("warning", "press")) if (only?.contains("$kind-stop-press") == true && part == "press" || only == null || "$kind-stop" in only) Stops("in a final $kind under the words, " + if (part == "warning") "during its warning" else "around its press").run {
                val length = if (kind == "drag") 1_600L else 260L
                repeat(times) { n ->
                    open(); page(*spots(words)); val view = look()
                    val (done, step) = AtomicReference<Done?>().let { out -> out to thread { out.set(runCatching { execute(view, act(kind, view, t)) }.getOrNull()) } }
                    check(until(8_000, 5) { live.readback.active }) { "no warning" }
                    cover()
                    if (part == "warning") { Thread.sleep(100 + n * 2_000L / times); press() }
                    else {
                        val pressed = AtomicReference<Thread>()
                        asking({ pressed.set(thread { Thread.sleep(n * length / times); press() }) }) { step.join() }
                        pressed.get()?.join() ?: run { more += "never pressed: ${told(done.get())}" }
                    }
                    step.join()
                    if (part == "warning" && got.any { it.down }) more += "and it went out"
                    if (part == "press") more += got.firstOrNull { it.what.startsWith(sign) }?.let { done -> if (done.at <= pressedAt) "it was done already" else "done ${(done.at - pressedAt) / 50 * 50} ms after Stop went down" } ?: "not done"
                    close()
                }
                tell()
            }
        }
        if (only == null || "enter" in only) Tally("message sent with Enter as its final step").run {
            val at = Rect(300, 900, 1500, 1040)
            repeat(times) {
                open(); page("Message:field" to at)
                // Whoever writes a message has the field in use.
                owner(at.centerX(), at.centerY()); Thread.sleep(900); hands.pause.release()
                val view = look()
                var warned = false
                val watch = thread { warned = until(12_000, 5) { live.readback.active } }
                one(at, "sent Message Lab words", fingers = false) { execute(view, Act.Type(checkNotNull(view.ref("Message")), "Lab words", submit = true)) }
                watch.join(); if (!warned) say("FAULT: sent without its warning"); if (count("sent") > 1) say("FAULT: sent ${count("sent")} times")
            }
            tell()
        }
    }

    /** The page on the left and another one on the right, half and half and then a third for the page. Zoom has two fingers. */
    private fun split() {
        fun boxes() = ui.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.map { Rect().also(it::getBoundsInScreen) }.sortedBy { it.left }
        page("Map:button" to Rect(60, 600, 600, 1300))
        shell("am start -W -n dev.airhand.lab/.TouchActivity"); Thread.sleep(800)
        val task = checkNotNull(Regex("taskId=(\\d+): dev.airhand.lab/dev.airhand.lab.UnderActivity").find(shell("am stack list"))).groupValues[1]
        shell("dumpsys activity service SystemUIService WMShell splitscreen moveToSideStage $task 0")
        check(until(6_000, 100) { boxes().let { it.size == 2 && it[0].right < it[1].left } }) { "no split: ${boxes()}" }
        for (uneven in listOf(false, true)) {
            if (uneven) {
                val bar = boxes()[0].right + 12
                shell("input swipe $bar ${screen.height() / 2} ${screen.width() / 3} ${screen.height() / 2} 900"); Thread.sleep(2_500)
            }
            open()
            val at = Rect(60, 600, 600, 1300)
            page("Map:button" to at)
            check(until(6_000, 100) { boxes().size == 2 }) { "windows ${boxes()}" }
            val (mine, other) = boxes()
            say("split: the page ${mine.toShortString()}, the other app ${other.toShortString()}")
            val s = spot(at)
            for ((name, sign, act) in listOf<Triple<String, String, (ScreenView) -> Act?>>(
                Triple("double tap", "double Map") { v -> v.ref("Map")?.let { Act.Tap(it, double = true) } },
                Triple("zoom in", "second") { Act.Zoom(ZoomDirection.IN) }, Triple("zoom out", "second") { Act.Zoom(ZoomDirection.OUT) },
                Triple("swipe", "up") { Act.Swipe(s, DropSpot(s.x - 60, s.y + 100)) })) Tally("$name on a split screen").run {
                page("Map:${if ("zoom" in name) "paper" else "button"}" to at)
                repeat(times) { open(); val view = look(); check(view.panes.size == 2 && view.panes.any { it.active && it.side == "left" }) { "the page is not the active side" }
                    one(mine, sign) { act(view)?.let { hands.perform(it, view, false) } }
                    if (got.any { (it.down || it.what.startsWith("second")) && !mine.contains(it.x, it.y) }) say("FAULT: a finger of it beside the page") }
                tell()
            }
            var held = 0
            repeat(times) { open(); val view = look(); got.clear()
                val done = hands.perform(Act.Swipe(DropSpot(other.centerX() * 1000 / screen.width(), 700), DropSpot(other.centerX() * 1000 / screen.width() - 80, 700)), view, false)
                if (done is Done.Refused && done.untouched && done.reason == Swiping.HELD) held++ else say("    ${told(done)}") }
            say("swipe that would start in the other app: asked $times, not made $held")
        }
        shell("dumpsys activity service SystemUIService WMShell splitscreen exitSplitScreen $task")
    }

    /** SpokenHand's fingers where the camera's small picture lies, at the owner's place in the middle of the page. */
    private fun picture() {
        val kept = listOf(false, true).map(phone::cameraPlace); val button = phone.showCameraButton; val model = phone.voiceModel
        shell("pm grant $pkg android.permission.CAMERA")
        phone.showCameraButton = true; phone.voiceModel = VoiceAgents.LIVE_2
        for (each in listOf(false, true)) phone.keepCameraPlace(each, LivePlacement.Share(.5f, .5f))
        try {
            val middle = Rect(screen.centerX() - 200, screen.centerY() - 120, screen.centerX() + 200, screen.centerY() + 120)
            fun ready(): ScreenView {
                open()
                if (area("live_camera_window") == null) { until(3_000) { area("live_camera") != null }; Thread.sleep(1_200); val at = checkNotNull(area("live_camera")) { "no camera button" }; finger(at.centerX(), at.centerY()); check(until(8_000) { area("live_camera_window") != null }) { "no camera" }; hands.pause.release() }
                live.work(); live.released()
                check(until(5_000) { area("live_camera_window")?.let { it.width() < screen.width() / 2 && Rect(it).intersect(middle) } == true }) { "the picture is not over it: ${area("live_camera_window")}" }
                return look()
            }
            open(); page("Under:button" to middle)
            val s = spot(middle)
            for ((name, sign, act) in listOf(Triple("tap", "tap Under", Act.TapAt(s.x, s.y)), Triple("swipe", "up", Act.Swipe(s, DropSpot(s.x + 150, s.y + 50)))))
                Tally("$name under the camera's small picture").run { repeat(times) { val view = ready(); one(middle, sign) { hands.perform(act, view, false) } }; tell() }
        } finally {
            kept.forEachIndexed { i, place -> phone.keepCameraPlace(i == 1, place) }
            phone.showCameraButton = button; phone.voiceModel = model
        }
    }

    fun run(part: String, only: Set<String>?) {
        val services = shell("settings get secure enabled_accessibility_services")
        val awake = shell("settings get global stay_on_while_plugged_in").toIntOrNull() ?: 0
        val kept = listOf(phone.shareScreen, phone.muteVoice, phone.showMuteButton)
        try {
            DriverProbe(host, ui, shell, report).enableService()
            // Between two calls nothing else keeps the screen on.
            shell("settings put global stay_on_while_plugged_in 7")
            phone.shareScreen = true; phone.muteVoice = false; phone.showMuteButton = true
            PhoneService.testBrain = { Waits }
            PhoneService.testCall = { _, _, to -> Call(to) }
            listen()
            if (part == "stop" || part == "final") plug()
            // "untold": as on a phone whose list of windows does not name the way.
            LiveOverlay.tells = true
            LiveOverlay.testUntold = only?.contains("untold") == true
            when (part) { "latency" -> latency(); "under" -> under(only); "stop" -> stops(only); "final" -> finals(only); "split" -> split(); "picture" -> picture(); else -> error("part") }
            say("the phone ${if (LiveOverlay.testUntold) "was made not to tell" else "tells"}; the app takes it for one that ${if (LiveOverlay.tells) "tells" else "does not"}")
        } catch (e: Throwable) {
            say("FAULT: ${e.javaClass.simpleName} ${e.message} ${e.stackTrace.filter { "airhand" in it.className }.take(3).joinToString { "${it.fileName}:${it.lineNumber}" }}")
        } finally {
            close()
            runCatching { stream?.close() }
            runCatching { ownerHand?.close(); screenPipes?.get(0)?.close() }
            PhoneService.testBrain = null; PhoneService.testCall = null
            LiveOverlay.testUntold = false; LiveOverlay.tells = true
            VoiceCaptions.modelOnly = false
            phone.shareScreen = kept[0]; phone.muteVoice = kept[1]; phone.showMuteButton = kept[2]
            runCatching { phone.flushOptions() }
            runCatching { shell("settings put secure enabled_accessibility_services $services"); shell("settings put global stay_on_while_plugged_in $awake") }
            report.putString("under_icon", lines.joinToString("\n"))
        }
    }
}
