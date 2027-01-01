package dev.airhand.phone

import android.app.UiAutomation
import android.os.Bundle
import android.os.SystemClock.elapsedRealtime
import android.util.Base64
import android.view.accessibility.AccessibilityNodeInfo as Node
import android.view.accessibility.AccessibilityWindowInfo as Window
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray

/** The debug entry feeds the typed request to the ordinary loop, without an extra route-planner charge. */
private class AgentBinding(private val phone: PhoneApp, config: String) {
    val choice = TrialEngines.choice(config)
    val model = TrialEngines.model(choice.brain)
    val maximum = AgentLoop.MAX_DECISIONS
    /** What the Mac reckons with for one call. */
    val hold = TrialEngines.holdCents(choice.brain) * 10_000L
    /** A Claude planner: the trial also installs the Anthropic key, and a task may hold up to USD 1. */
    val anthropic = choice.id != "scripted" && TrialEngines.anthropic(choice.brain)
    val taskCap = if (anthropic) 1_000_000L else 500_000L
    val trace = TrialTrace(::elapsedRealtime)
    /** What a live session keeps between turns, so a typed follow-up gets the same earlier context and record. */
    val memory = SessionMemory()
    private var brain: Brain? = null
    private lateinit var approval: TrialApproval
    private var loop: AgentLoop? = null
    @Volatile var diagnostic = ""
    @Volatile var proposals = 0
    val decisions = AtomicInteger()
    val timeouts = AtomicInteger()
    val overloads = AtomicInteger()

    private fun <T> measured(call: () -> T): T = try {
        call()
    } catch (e: Blocked) {
        if (e.kind == FeedbackKind.NETWORK && e.explanation in setOf("OpenAI timed out.", "Anthropic timed out.")) timeouts.incrementAndGet()
        if (e.explanation == ResponseStream.OVERLOAD) overloads.incrementAndGet()
        throw e
    }

    init {
        check(choice.conversation == EngineChoice.COMBINED || choice.id == "scripted")
    }
    fun reset() { phone.lastAgent = null }

    // Refuse risky controls in real apps
    // independently of the model's effect classification and of the production gate.
    private val danger = Regex("""(?i)\b(send|post|call|dial now|install|buy|order now|pay|purchase|delete|remove|allow|grant|sign in|stay signed out|continue|agree|accept|share|publish|subscribe|uninstall)\b""")
    private fun safe(d: Decision, screen: ScreenView) {
        if (screen.app == "dev.airhand.lab") return
        check(d.effect != Effect.COMMIT) { "Trial blocked a real final action" }
        when (val act = d.act) {
            is Act.Tap -> {
                val target = screen.items.singleOrNull { it.ref == act.ref } ?: error("Trial cannot identify target")
                val text = target.text + " " + target.hint
                check(text.isNotBlank() && !danger.containsMatchIn(text)) { "Trial blocked an unlabelled or risky tap" }
            }
            is Act.Type -> check(!act.submit || screen.app in setOf(
                "com.google.android.apps.maps", "com.google.android.youtube", "com.android.vending")) { "Trial blocked submission" }
            is Act.TapAt, is Act.LongPress -> error("Unverifiable lab target")
            else -> Unit
        }
    }

    /** [plans] false: the scorecard's planning-off arm. The planner gets the same request, but the phone keeps only the
     * first step of a plan, so every later screen costs its own planner call, as before plans. */
    fun start(service: PhoneService, request: String, steps: Int, opening: Boolean, script: Boolean, report: Bundle,
              plans: Boolean = true, earlier: Pair<String, String>? = null) {
        val provider = if (!script) TrialEngines.brain(choice.brain, phone) else {
            check(!phone.vault.configured)
            scorecardScript(request)
        }
        val delegate = object : Brain {
            override val info = provider.info
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision =
                next(goal, view, history, apps, permit, run, BrainProgress.Silent)

            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String, progress: BrainProgress): Decision {
                fun validate(step: Decision) {
                    val act = step.act
                    if (opening) check(act is Act.OpenApp || act is Act.Wait || act is Act.Home ||
                        act is Act.Finish || act is Act.Ask || act is Act.GiveUp ||
                        (view.app.endsWith("launcher") && (act is Act.Tap || act is Act.Scroll))) {
                        "Trial blocked a non-opening operation"
                    }
                    safe(step, view)
                }
                service.agentHands?.let {
                    // Timing only, in every scorecard run. Settling decides exactly as without marks.
                    it.measureSettling = true
                    it.onMeasured = trace::performed
                }
                trace.closeBatch(history)
                val start = elapsedRealtime()
                var call = emptyMap<String, Long>()
                CallTiming.observer = { call = it }
                val result = try {
                    if (decisions.incrementAndGet() > steps) throw Blocked("Trial decision limit exceeded", FeedbackKind.LIMIT)
                    val stream = trace.progress(view, progress, { elapsedRealtime() - start }, ::validate)
                    measured { provider.next(goal, view, history, apps, permit, run, stream) }.also { diagnostic = "" }
                } catch (e: Exception) {
                    diagnostic = if (e is Blocked) e.explanation else "Decision failed (${e.javaClass.simpleName}" +
                        (e.message?.take(120)?.let { ": $it" } ?: "") + ")"
                    trace.failed(elapsedRealtime() - start, diagnostic, call)
                    throw e
                } finally { CallTiming.observer = null }
                val plan = listOf(result) + result.following
                trace.proposal(view, plan, elapsedRealtime() - start, call)
                proposals += plan.size
                try {
                    plan.forEach(::validate)
                } catch (e: IllegalStateException) {
                    diagnostic = e.message ?: "Trial rejected the plan"
                    trace.closeBatch(emptyList(), diagnostic)
                    throw e
                }
                return result
            }
        }
        // Actual instances, independent of the panel preference or catalog defaults.
        report.putString("brainid", delegate.info.id)
        check(delegate.info.id == choice.brain && delegate.info.part == Part.BRAIN)
        brain = delegate
        approval = TrialApproval(request)
        // A conversation that already holds one earlier request and what the owner was told (an old refusal).
        val thread = earlier?.let { (owner, told) -> SessionThread().apply { begin(listOf(owner)); finished(told, emptyList(), null) } }
        check(service.beginAgent(request, delegate, approval = approval.approval, actions = memory.actions, thread = thread))
        loop = currentLoop(service)
    }

    private fun currentLoop(service: PhoneService): AgentLoop? {
        val run = service.javaClass.getDeclaredField("agentRun").apply { isAccessible = true }.get(service) ?: return null
        return run.javaClass.getDeclaredField("loop").apply { isAccessible = true }.get(run) as AgentLoop
    }

    /**
     * The next typed request after a run ended, in the same conversation, as in a call.
     */
    fun follow(service: PhoneService, words: String) {
        checkNotNull(phone.lastAgent)
        phone.lastAgent = null
        check(service.beginAgent(words, checkNotNull(brain), approval = approval.followUp(words), actions = memory.actions))
        loop = currentLoop(service)
    }
    fun question(service: PhoneService) = service.agentQuestion
    fun answer(service: PhoneService, answer: String): Boolean {
        approval.duringRequest(answer)
        return service.answerAgent(answer)
    }
    fun correct(service: PhoneService, text: String): Boolean {
        val run = service.javaClass.getDeclaredField("agentRun").apply { isAccessible = true }.get(service) ?: return false
        val loop = run.javaClass.getDeclaredField("loop").apply { isAccessible = true }.get(run) as AgentLoop
        approval.duringRequest(text)
        return loop.update(text, replace = false)
    }
    fun result() = phone.lastAgent?.let { Triple(it.state.name.lowercase(), it.summary, it.steps) }
}

internal class AgentTrial(private val host: PhoneProbe, private val ui: UiAutomation, private val shell: (String) -> String,
                          private val report: Bundle, private val options: Bundle) {
    private val ctx = host.targetContext
    private val driver = DriverProbe(host, ui, shell, report)
    private val phone = ctx.applicationContext as PhoneApp
    private val api = AgentBinding(phone, checkNotNull(options.getString("config")))
    val limit get() = options.getString("maxcalls")!!.toInt()
    /** The only model a task of the scorecard may ask. */
    val model get() = api.model
    val cap get() = options.getString("ceiling")!!.toLong()
    val anthropic get() = api.anthropic
    private fun put(key: String, value: Any) = report.putString(key, value.toString())
    private fun encode(text: String) = Base64.encodeToString(text.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE)
    private fun read(key: String) = options.getString(key)?.let {
        Base64.decode(it, Base64.URL_SAFE).decodeToString().also { s -> check(s.length in 1..600 && s.none(Char::isISOControl)) }
    }

    fun profile() {
        // Instantiate the selected roles without invoking either provider. The
        // host verifies these IDs against the actual turn before reconciliation.
        if (api.choice.id != "scripted") {
            put("profilebrain", Engines.brain(api.choice.brain, phone).info.id)
        }
        put("model", api.model)
        put("config", api.choice.id)
        put("commit", TrialEngines.commit)
        put("pictures", if (Pictures.allowed) "on" else "off")
        put("hold", api.hold)
        put("maximum", api.maximum)
        put("ready", "yes")
    }

    fun usage(calls: List<TrialMeter.Call>) {
        // Cancellation while waiting for the first screen may precede any
        // provider call. Distinguish an observed empty meter from a lost report.
        if (calls.isEmpty()) check(report.getString("deadline") == "yes" && report.getString("state") == "stopped" &&
            report.getString("steps") == "0" && api.decisions.get() == 0 && api.timeouts.get() == 0)
        put("calls", calls.joinToString("|") { "either:" + if (it.held) "held,${it.hold}" else "${it.input},${it.output},${it.ms},${it.cost}" }.ifEmpty { "none" })
        put("timeouts", api.timeouts.get())
        put("overloads", api.overloads.get())
    }

    private fun nodes(root: Node?): List<Node> = buildList {
        fun walk(n: Node) {
            if (size >= 180 || n.isPassword) return
            if (n.isVisibleToUser) add(n)
            repeat(n.childCount) { n.getChild(it)?.let(::walk) }
        }
        root?.let(::walk)
    }
    private fun labels(visible: List<Node>) = visible.flatMap { listOfNotNull(it.text, it.contentDescription) }
        .map { it.toString() }
    private fun screen() = ui.rootInActiveWindow?.takeIf { it.packageName != ctx.packageName }?.let {
        it.packageName.toString() to labels(nodes(it))
    }

    // One process and service for the ordered demo. No host UI automation between turns.
    // Every request has a fresh envelope and the host must settle before funding the next.
    fun run(nonce: String) {
        val sequence = options.getString("sequence")?.let {
            JSONArray(Base64.decode(it, Base64.URL_SAFE).decodeToString())
        }
        val previous = phone.shareScreen
        val floated = ctx.getSharedPreferences("floating", 0).getBoolean("on", false)
        check(!previous && !floated && !phone.vault.configured)
        driver.enableService()
        ui.serviceInfo = ui.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        val service = driver.onUi { checkNotNull(PhoneService.active).also { check(it.floating.start()) } }
        try {
            if (sequence == null) return turn(nonce, service)
            check(sequence.length() in 2..16)
            repeat(sequence.length()) { i ->
                val task = sequence.getJSONObject(i)
                val output = Bundle()
                val input = Bundle().apply { task.keys().forEach { putString(it, task.getString(it)) } }
                val next = AgentTrial(host, ui, shell, output, input)
                next.profile()
                next.turn(task.getString("nonce"), service)
                val root = checkNotNull(ui.rootInActiveWindow)
                check(root.packageName != ctx.packageName)
                val observed = JSONArray()
                nodes(root).forEach {
                    observed.put(JSONArray(listOf(it.text?.toString().orEmpty().take(200),
                        it.contentDescription?.toString().orEmpty().take(200), it.isSelected)))
                }
                output.putString("screen", encode(observed.toString()))
                output.putString("app", root.packageName.toString())
                host.sendStatus(1, output)
                driver.onUi { service.floating.refresh() }
            }
        } finally {
            phone.shareScreen = previous
            driver.onUi {
                if (service.busy) service.cancel()
                service.floating.stop()
            }
            // Instrumentation finishes the process immediately. Flush the asynchronous app edits.
            check(ctx.getSharedPreferences("options", 0).edit().putBoolean("share_screen", previous).commit())
            check(ctx.getSharedPreferences("floating", 0).edit().putBoolean("on", false).commit())
        }
    }

    private fun turn(nonce: String, service: PhoneService) {
        val trial = TrialAccess(ctx, nonce)
        trial.checkMicrophone()
        val request = checkNotNull(read("request"))
        val steps = options.getString("steps")!!.toInt()
        val seconds = options.getString("seconds")!!.toInt()
        check(steps in 1..30 && seconds in 1..300 && limit in 1..api.maximum && cap in api.hold..minOf(api.hold * limit, api.taskCap))
        check(options.getString("model") == api.model && options.getString("hold") == api.hold.toString())
        put("nonce", nonce)
        driver.onUi { check(!service.busy); api.reset() }
        run {
            val initial = driver.poll(5000) { screen() }
            val script = api.choice.id == "scripted"
            check(script == (options.getString("script") == "yes"))
            fun execute() {
                phone.shareScreen = true
                val begin = elapsedRealtime()
                val before = driver.poll(5000) { screen()?.takeIf { it.first == initial.first } }
                val earlier = read("earlier")?.let { owner -> owner to checkNotNull(read("earliertold")) }
                driver.onUi { api.start(service, request, steps, options.getString("opening") == "yes", script, report,
                    plans = options.getString("plans") != "off", earlier = earlier) }
                observe(service, begin, before, seconds)
                trial.checkMicrophone()
            }
            if (script) {
                check(!phone.vault.configured)
                execute()
                check(!phone.vault.configured)
            } else trial.run(report, true, agent = this, voice = ::execute)
        }
    }

    // Independently sample the actual overlay pixels above AND below the named Settings row.
    private fun outlined(): Boolean {
        val target = nodes(ui.rootInActiveWindow).firstOrNull {
            it.text?.toString()?.startsWith("NFC") == true
        } ?: return false
        val area = android.graphics.Rect().also(target::getBoundsInScreen)
        val image = ui.takeScreenshot() ?: return false
        try {
            val span = area.height() * 3
            fun stroke(y: Int) = y in 0 until image.height && (1..7).all {
                val x = area.left + it * area.width() / 8
                x in 0 until image.width && image.getPixel(x, y) == LiveLook.ACCENT
            }
            return area.width() > 20 && (area.top - span..area.top + 2).any(::stroke) &&
                (area.bottom - 2..area.bottom + span).any(::stroke)
        } finally { image.recycle() }
    }

    private fun observe(service: PhoneService, begin: Long, before: Pair<String, List<String>>, seconds: Int) {
        var answer = read("answer")
        var correction = read("correction")
        var followup = read("followup")
        var touch = options.getString("touch") == "yes"
        val paused = setOf(ctx.getString(R.string.live_paused), ctx.getString(R.string.live_continue))
        var asked: String? = null
        while (elapsedRealtime() - begin < seconds * 1000L) {
            val visible = screen()
            val panels = ui.windows.filter { it.type == Window.TYPE_ACCESSIBILITY_OVERLAY && it.root?.packageName == ctx.packageName }
                .map { nodes(it.root) }
            val overlay = panels.flatMap(::labels)
            val now = elapsedRealtime()
            if (visible != null && visible != before && !report.containsKey("first")) put("first", now - begin)
            if (!report.containsKey("first") && overlay.any { it.isNotBlank() &&
                    (it == api.result()?.second || it == api.question(service)) }) put("first", now - begin)
            if (options.getString("point") == "yes" && !report.containsKey("outline") &&
                visible?.first == "com.android.settings" && visible.second.any { it.startsWith("NFC") }) {
                if (outlined()) put("outline", "yes")
            }
            if (touch && visible?.first == "dev.airhand.lab" && "Sam Park" in visible.second) {
                nodes(ui.rootInActiveWindow).singleOrNull { it.isEditable && it.packageName == "dev.airhand.lab" }?.let {
                    val remaining = (service.agentHands?.pause?.actingUntil ?: 0L) - android.os.SystemClock.uptimeMillis()
                    // A touch inside the injection guard belongs to the app itself.
                    // Re-read the live field next poll instead of tapping a stale node.
                    if (remaining >= -60) return@let
                    put("touchguard", remaining.coerceAtLeast(0))
                    driver.touch(it)
                    touch = false
                }
            }
            if (!touch && overlay.any { it in paused }) put("paused", "yes")
            correction?.let { text ->
                if (visible != null && visible != before && driver.onUi { api.correct(service, text) }) {
                    put("corrected", "yes")
                    correction = null
                }
            }
            val question = api.question(service)
            if (question != null) {
                val reply = answer
                if (reply == null) { asked = question; break }
                check(driver.onUi { api.answer(service, reply) })
                put("answered", "yes")
                answer = null
            }
            if (api.result() != null) {
                // The second typed request starts only after the first one has ended.
                val next = followup ?: break
                followup = null
                driver.poll(5000) { driver.onUi { !service.busy }.takeIf { it } }
                put("followed", "yes")
                driver.onUi { api.follow(service, next) }
            }
            Thread.sleep(85)
        }
        put("elapsed", elapsedRealtime() - begin)
        // About can be a fragment in a generic Settings activity. Capture only
        // the visible release row, never the identifiers elsewhere on this page.
        screen()?.takeIf { it.first == "com.android.settings" }?.second?.let { labels ->
            labels.zipWithNext().firstOrNull { (label, value) ->
                label == "Android version" && value.matches(Regex("""[0-9]+(?:\.[0-9]+)*"""))
            }?.let { put("androidrelease", it.second) }
        }

        val expired = asked == null && api.result() == null
        if (api.result() == null) driver.onUi { service.cancel() }
        val (state, text, ranSteps) = driver.poll(8000) { api.result() }
        val count = if (read("followup") == null) ranSteps else api.decisions.get()
        if (expired) put("deadline", "yes")
        put("state", if (asked != null) "ask" else state)
        put("summary", encode(asked ?: text))
        val reason = when {
            asked != null -> "Question for owner"
            expired -> "Trial time limit"
            api.diagnostic.isNotBlank() -> api.diagnostic
            else -> phone.lastAgent?.feedback?.name ?: state
        }
        put("reason", encode(reason))
        put("trace", encode(JSONArray(api.trace.finish(asked ?: text, completed = asked == null && state == "finish", begin = begin)).toString()))
        put("steps", if (asked == null) count else api.decisions.get())
        put("pictures", if (Pictures.allowed) "on" else "off")
        put("proposals", api.proposals)
        // Planner calls this turn made, and what plans did: accepted, moves carried out without a call, mismatches
        // that asked again, and pending moves a touch, gate or correction dropped.
        put("plannercalls", api.decisions.get())
        put("planning", if (options.getString("plans") == "off") "off" else "on")
        phone.lastAgent?.plan?.let {
            put("plans", it.plans); put("planmoves", it.moves); put("planmismatches", it.mismatches); put("plancancelled", it.cancelled)
        }
    }
}
