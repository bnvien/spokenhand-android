package dev.airhand.phone

import android.app.Activity
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.text.method.PasswordTransformationMethod
import android.view.WindowManager
import android.widget.EditText
import android.os.Bundle
import android.os.ParcelFileDescriptor
import dev.airhand.screenAvailable
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Runs only in the debug app's separate test installation on the signed-out AVD. */
class PhoneProbe : Instrumentation() {
    private lateinit var options: Bundle
    private lateinit var mode: String
    private var nonce: String? = null
    /** The name of the agent task to run or the screen to record. */
    internal var place = ""
    /** Start an agent task on the screen already in front instead of Home. */
    internal var keepFront = false
    /** An activity action to open after the service connects, so the service sees it arrive. */
    internal var reopen: String? = null
    /** Pictures of marks: a name for the set and the steps to take. */
    internal var shots = ""
    internal var steps = "mark"
    internal var arguments2: String? = null
    private var display: String? = null

    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        options = arguments
        display = arguments.getString("display")
        mode = requireNotNull(arguments.getString("case"))
        arguments2 = arguments.getString("variant")
        nonce = arguments.getString("nonce")
        place = arguments.getString("place").orEmpty()
        shots = arguments.getString("shots").orEmpty()
        steps = arguments.getString("steps") ?: "mark"
        keepFront = arguments.getString("keepfront") == "yes"
        reopen = arguments.getString("reopen")
        ScriptedBrain.thinkMs = arguments.getString("delay")?.toLongOrNull() ?: 0L
        PhoneHands.testExactMatch = arguments.getString("match") == "exact"
        PhoneHands.testQuietSettle = arguments.getString("settle") == "quiet"
        start()
    }

    override fun onStart() {
        val report = Bundle()
        val status = try {
            val ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
                ui.executeShellCommand(command)).bufferedReader().use { it.readText().trim() }
            check(android.os.Build.HARDWARE == "ranchu" && targetContext.packageName == "dev.airhand.phone.testbed")
            check(shell("getprop ro.boot.qemu.avd_name") in setOf("Airhand_Lab", "Airhand_Lab2", "Airhand_Lab3", "Airhand_Lab4") &&
                shell("am get-current-user") == "0")
            check(Regex("""(?m)^\s*Accounts: (\d+)$""").findAll(shell("dumpsys account"))
                .map { it.groupValues[1] }.toList() == listOf("0"))
            // Cleanup checks the nonce and only erases. It must still run after a lock.
            if (mode != "cleanup") check(targetContext.screenAvailable())
            when (mode) {
                "continuous", "spoken", "discovery", "milestones" -> MilestoneProbe(ui, ::shell, report, this, checkNotNull(nonce))
                    .run(checkNotNull(options.getString("scenario")), mode != "milestones", mode == "spoken" || mode == "continuous",
                        mode == "continuous", options.getString("noise") == "yes", options.getString("early"))
                "phone-research" -> ComparisonProbe(ui, ::shell, report).phoneResearch()
                "comparison-large" -> ComparisonProbe(ui, ::shell, report).run(large = true)
                "comparison-large-host" -> ComparisonProbe(ui, ::shell, report, this, checkNotNull(nonce))
                    .run(large = true, followUps = options.getString("followUps") == "true",
                        trials = checkNotNull(options.getString("trials")).split(",").map { it.toInt() })
                "comparison" -> ComparisonProbe(ui, ::shell, report).run()
                "comparison-host", "comparison-milestone" ->
                    ComparisonProbe(ui, ::shell, report, this, checkNotNull(nonce)).run(mode == "comparison-milestone")
                "mute-overlay" -> MuteOverlayProbe(this, ui, ::shell, report, options.getString("times")?.toInt() ?: 1).run()
                "message" -> MessageProbe(this, ui, ::shell, report).run()
                "camera-overlay" -> CameraProbe(this, ui, ::shell, report).run()
                "camera-drag" -> CameraProbe(this, ui, ::shell, report, options.getString("times")?.toInt() ?: 1).run(dragOnly = true)
                "wave-insets" -> checkWaveInsets()
                "assistant-button" -> AssistantProbe(this, ui, ::shell, report).run()
                "control-bytes" -> ControlBytes(targetContext.applicationContext as PhoneApp, report, checkNotNull(nonce)).run()
                "faster-checks" -> FasterPlannerProbe(this, ui, ::shell, report, checkNotNull(nonce), options).checks()
                "faster-next" -> FasterPlannerProbe(this, ui, ::shell, report, checkNotNull(nonce), options)
                    .next(options.getString("times")?.toInt() ?: 5, options.getString("plan") == "yes")
                "faster-open" -> FasterPlannerProbe(this, ui, ::shell, report, checkNotNull(nonce), options)
                    .open(checkNotNull(options.getString("apps")).split(","), options.getString("times")?.toInt() ?: 2)
                "faster-script" -> FasterPlannerProbe(this, ui, ::shell, report, checkNotNull(nonce), options).script()
                "faster-paid" -> {
                    check(options.getString("paid") == "yes")
                    val id = checkNotNull(nonce)
                    val trial = FasterPlannerProbe(this, ui, ::shell, report, id, options)
                    TrialAccess(targetContext, id).run(report, true, spoken = trial) { trial.run() }
                }
                "talk-paid" -> {
                    check(options.getString("paid") == "yes")
                    val id = checkNotNull(nonce)
                    val trial = FasterPlannerProbe(this, ui, ::shell, report, id, options)
                    TrialAccess(targetContext, id).run(report, true, spoken = trial) { trial.talk() }
                }
                "map-doors" -> MapProbe(this, ui, report).doors(checkNotNull(options.getString("apps")).split(","))
                "timing-log" -> TimingLogProbe(this, report).run()
                "clock-tabs" -> ClockTabsProbe(this, ui, ::shell, report).run()
                "memory-fts" -> MemoryStoreProbe(this, report).fts()
                "notices" -> NoticeProbe(this, report).run()
                "memory-checks" -> MemoryStoreProbe(this, report).checks()
                "memory-split" -> MemoryStoreProbe(this, report).split()
                // The host sets the lock code [pin] first and removes it after.
                "memory-page" -> LabMemory.page(this, ::shell, checkNotNull(options.getString("name")).also { require(Regex("[a-z-]{1,20}").matches(it)) })
                "memory-lock", "memory-lock-page", "memory-photo-lock" -> {
                    val pin = checkNotNull(options.getString("pin")?.toIntOrNull()).toString()
                    val key = if (options.getString("button") == "power") "KEYCODE_POWER" else "KEYCODE_SLEEP"
                    val sleep = { shell("input keyevent $key"); Unit }
                    val wake = {
                        shell("input keyevent KEYCODE_WAKEUP")
                        android.os.SystemClock.sleep(700)
                        shell("wm dismiss-keyguard")
                        android.os.SystemClock.sleep(700)
                        shell("input text $pin")
                        shell("input keyevent KEYCODE_ENTER")
                        Unit
                    }
                    if (mode == "memory-photo-lock") LabMemory.lock(targetContext.applicationContext as PhoneApp, report, ::shell, sleep, wake)
                    else MemoryStoreProbe(this, report).run { if (mode == "memory-lock") lock(sleep, wake) else lockPage(sleep, wake) }
                }
                "memory-seed" -> MemoryStoreProbe(this, report).seed()
                "memory-bench" -> MemoryStoreProbe(this, report).bench(
                    options.getString("sessions")?.toInt() ?: 2000, options.getString("per")?.toInt() ?: 100)
                "spoken-answer" -> SpokenAnswerProbe(this, ::shell, report).run()
                "one-tap" -> OneTapProbe(this, ui, ::shell, report, options.getString("contact") ?: "present").run()
                "call-route" -> CallRouteProbe(this, report).run()
                "call-volume" -> CallRouteProbe(this, report).volume(::shell)
                "call-earbuds" -> CallRouteProbe(this, report).earbuds(::shell)
                "call-paid" -> {
                    check(options.getString("paid") == "yes")
                    val id = checkNotNull(nonce)
                    val trial = CallTrial(this, report, id)
                    TrialAccess(targetContext, id).run(report, true, voice = trial::run)
                }
                "quick-paid" -> {
                    check(options.getString("paid") == "yes")
                    val trial = QuickTrial(targetContext.applicationContext as PhoneApp, report, options.getString("rest")?.toLong() ?: 0)
                    TrialAccess(targetContext, checkNotNull(nonce)).run(report, true, google = true, voice = trial::run)
                }
                "call-camera" -> CallCameraProbe(this, report).run()
                "call-network" -> CallProbe(this, report).network()
                "call-loop" -> CallProbe(this, report).run(options.getString("seconds")?.toInt() ?: 20)
                "head-start" -> HeadStartProbe(this, report, options).follow()
                "head-start-call" -> HeadStartProbe(this, report, options).call()
                "word-timing" -> WordTimingProbe(this, report).run()
                "model-warning" -> ModelWarningProbe(this, report).run()
                "model-warning-earbuds" -> ModelWarningProbe(this, report).earbuds()
                "warning-match" -> WarningMatchProbe(this, report, options.getString("only")).run()
                "model-warning-recorded" -> ModelWarningProbe(this, report, options.getString("early") != "0",
                    options.getString("replay")?.toDouble() ?: AndroidStopListener.REPLAY_SPEED,
                    options.getString("stopwords") ?: "Stop, stop.", options.getString("micnoise")?.toInt() ?: 0).recorded(checkNotNull(options.getString("picks")).split(","))
                "stop-bench" -> StopBench(this, report, options.getString("both") == "1").run(options.getString("from")?.toInt() ?: 0, options.getString("to")?.toInt() ?: Int.MAX_VALUE)
                "stop-cost" -> StopBench(this, report, true).cost()
                "partial-count" -> PartialCount(report, ::shell, options.getString("open")).run()
                "event-timing" -> EventTimingProbe(this, ui, report, ::shell, options.getString("only")).run()
                "system-windows" -> SystemWindowsProbe(this, ::shell, report, options.getString("only")?.split(",")?.toSet(),
                    options.getString("acts")?.split("+")?.filter { it.contains("=") }?.associate { it.substringBefore("=") to it.substringAfter("=") }.orEmpty()).run()
                "research-network" -> ResearchNetworkProbe(this, ::shell, report, checkNotNull(options.getString("port")).toInt(),
                    checkNotNull(options.getString("cert"))).run()
                "researchers" -> ResearcherProbe(targetContext.applicationContext as PhoneApp, report).run()
                "looser-screen" -> LooserScreenProbe(this, ui, ::shell, report, options.getString("times")?.toInt() ?: 40).run(options.getString("only"))
                "passing-panel" -> PassingPanelProbe(this, ::shell, report).run(options.getString("only"))
                "swap-field" -> SwapFieldProbe(report, ::shell).run(checkNotNull(options.getString("field")), options.getString("text"))
                "stop-touch" -> StopTouchProbe(this, ui, ::shell, report).run(
                    (options.getString("only") ?: "tap,touch,scroll,type").split(","),
                    (options.getString("delays") ?: "100,300,600,none").split(",").map { it.toLongOrNull() },
                    options.getString("times")?.toInt() ?: 10)
                "under-icon" -> UnderIconProbe(this, ui, ::shell, report, options.getString("times")?.toInt() ?: 10)
                    .run(checkNotNull(options.getString("part")), options.getString("only")?.split(",")?.toSet())
                "sideways" -> SidewaysProbe(this, ui, ::shell, report).run()
                "gallery" -> GalleryProbe(this, ui, ::shell, report).run(options.getString("only")?.split(","), options.getString("times")?.toInt() ?: 5)
                "spoken-words" -> SpokenWordsProbe(this, report).run(checkNotNull(options.getString("only")))
                "direct-resolve" -> DirectResolveProbe(targetContext, report).run()
                "agent-config" -> report.putString("configs", android.util.Base64.encodeToString(
                    configurations().toByteArray(), android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE))
                "agent-profile", "agent-task" -> if (mode == "agent-task" && !options.containsKey("config")) {
                    DriverProbe(this, ui, ::shell, report).run(mode)
                } else {
                    val probe = AgentTrial(this, ui, ::shell, report, options)
                    probe.profile()
                    if (mode == "agent-task") probe.run(checkNotNull(nonce))
                }
                "setup" -> checkSetup()
                "access" -> {
                    exerciseVault()
                    checkDecision()
                }
                "record-screen" -> DriverProbe(this, ui, ::shell, report).run(mode)
                "envelope", "direct" -> TrialAccess(targetContext, checkNotNull(nonce))
                    .run(report, mode == "direct")
                "cleanup" -> TrialAccess(targetContext, checkNotNull(nonce)).cleanup()
                else -> error("Unknown check")
            }
            if (report.getString("recognition") == "mismatch") {
                Activity.RESULT_CANCELED
            } else {
                report.putString("passed", mode)
                Activity.RESULT_OK
            }
        } catch (e: Throwable) {
            // No raw errors or parameters in instrumentation output.
            report.putString("failure", e.javaClass.simpleName + " " +
                e.stackTrace.filter { it.className.startsWith("dev.airhand") }.take(4)
                    .joinToString(" ") { "${it.fileName} ${it.lineNumber}" })
            Activity.RESULT_CANCELED
        }
        finish(status, report)
    }

    /** A fixed icon must paint the same pixels when the control area ends inside the glow. */
    private fun checkWaveInsets() {
        val icon = Box(153, 73, 207, 127)
        for (night in listOf(false, true)) {
            val drawing = WaveDrawing(night, 1f)
            fun frame(room: Box) = Bitmap.createBitmap(360, 200, Bitmap.Config.ARGB_8888).also {
                drawing.draw(Canvas(it), room, icon, .4f)
            }
            val full = frame(Box(8, 8, 352, 192))
            // Top and bottom placements leave 41 and 49 dp from the centre to the system bars.
            check(Color.alpha(full.getPixel(180, 58)) > 0 && Color.alpha(full.getPixel(180, 150)) > 0)
            check(full.sameAs(frame(Box(8, 67, 352, 192))))
            check(full.sameAs(frame(Box(8, 8, 352, 141))))
        }
    }

    /** Never use a credential here. An ordinary single-line style once removed password masking. */
    private fun checkSetup() {
        val app = targetContext.applicationContext as PhoneApp
        check(!app.vault.configured)
        val setup = startActivitySync(Intent(targetContext, SettingsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as SettingsActivity
        var verified = false
        runOnMainSync {
            val field = setup.findViewById<EditText>(R.id.provider_key)
            val example = "sample-placeholder"
            field.setText(example)
            val node = field.createAccessibilityNodeInfo()
            verified = field.transformationMethod is PasswordTransformationMethod &&
                field.isAccessibilityDataSensitive && node.isPassword &&
                !node.text.toString().contains(example) && !field.isSaveEnabled &&
                setup.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
            field.text.clear()
            setup.finish()
        }
        waitForIdleSync()
        check(verified && !app.vault.configured)
    }

    private fun exerciseVault() {
        val vault = DeviceKey(targetContext)
        check(!vault.configured)
        val secret = ("sk-" + UUID.randomUUID().toString()).toByteArray()
        val copy = secret.copyOf()
        var clock = 0L
        val access = AccessWindow({ clock }, targetContext::screenAvailable)
        try {
            vault.save(copy)
            check(copy.all { it == 0.toByte() } && vault.configured)
            val storage = File(targetContext.noBackupFilesDir, "provider.bin")
            val sealed = storage.readBytes()
            check(!String(sealed).contains(String(secret)))
            var used: ByteArray? = null
            DeviceKey(targetContext).authorize(access) {
                check(it.contentEquals(secret))
                used = it
            }
            check(checkNotNull(used).all { it == 0.toByte() })
            vault.save(secret.copyOf())
            check(!sealed.contentEquals(storage.readBytes()))
            clock = AccessWindow.LIFETIME
            var called = false
            check(runCatching { vault.authorize(access) { called = true } }.isFailure && !called)
            sealed[sealed.lastIndex] = (sealed.last().toInt() xor 1).toByte()
            storage.writeBytes(sealed)
            val fresh = AccessWindow({ clock }, targetContext::screenAvailable)
            check(runCatching { vault.authorize(fresh) { called = true } }.isFailure && !called)
        } finally {
            secret.fill(0)
            vault.forget()
        }
        check(!vault.configured)
    }

    private fun checkDecision() {
        val query = Route.request("Find the Space Needle in Seattle and draft its address for Pat", "Pat")
        val body = Decisions.request(query)
        check(body.getString("model") == Sol.MODEL && !body.getBoolean("store"))
        check("Pat" !in body.toString() && body.toString().toByteArray().size <= 8_000)
        val address = JSONObject().put("intent", "address_draft").put("name", "Space Needle")
            .put("area", "Seattle").put("recipient", "selected")
        val out = JSONObject().put("type", "output_text").put("text", address.toString())
        val message = JSONObject().put("type", "message").put("content", JSONArray().put(out))
        val response = JSONObject().put("status", "completed").put("output", JSONArray().put(message))
        check(Decisions.plan(query, OpenAI.answer(response)).query == "Space Needle Seattle")
        check(runCatching { OpenAI.answer(response.put("status", "incomplete")) }.isFailure)
        response.put("status", "completed")
        out.put("type", "refusal")
        check(runCatching { OpenAI.answer(response) }.isFailure)
    }
}
