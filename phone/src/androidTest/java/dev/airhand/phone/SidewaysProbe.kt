package dev.airhand.phone

import android.app.Instrumentation
import android.app.UiAutomation
import android.os.Bundle
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicReference

/** Lab only, free: sideways steps of a scripted planner over the synthetic swipe pages. Reports what the page got. */
internal class SidewaysProbe(private val host: Instrumentation, private val automation: UiAutomation,
                             private val shell: (String) -> String, private val report: Bundle) {
    private val service get() = PhoneService.active
    private fun <T> onUi(action: () -> T): T {
        val result = AtomicReference<Result<T>>()
        host.runOnMainSync { result.set(runCatching(action)) }
        return result.get().getOrThrow()
    }
    private fun until(ms: Long, pass: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (pass()) return true; Thread.sleep(50) }
        return false
    }

    private class Script(private val steps: List<(ScreenView) -> Decision>) : Brain {
        override val info = EngineInfo(Part.BRAIN, "scripted", "Scripted", runs = Runs.PHONE)
        @Volatile var notes = emptyList<String>()
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            notes = history.map { it.result }
            return steps.getOrNull(history.size)?.invoke(view) ?: Decision(Act.Finish("Done", ""), "Done")
        }
    }

    fun run() {
        val old = shell("settings get secure enabled_accessibility_services")
        val phone = host.targetContext.applicationContext as PhoneApp
        val share = phone.shareScreen
        val rows = mutableListOf<String>()
        fun swipe(direction: Direction, on: String? = null, effect: Effect = Effect.NONE): (ScreenView) -> Decision = { view ->
            Decision(Act.Scroll(on?.let { name -> view.items.first { it.text.startsWith(name) }.ref }, direction), "Swipe", effect) }
        fun scene(name: String, scene: String, component: String = ".SwipeActivity", vararg steps: (ScreenView) -> Decision) {
            shell("am start -S -W -n dev.airhand.lab/$component --es scene $scene")
            Thread.sleep(1_200)
            shell("logcat -c")
            val script = Script(steps.toList())
            PhoneService.testBrain = { script }
            check(onUi { checkNotNull(service).beginAgent("Lab step", script) })
            until(25_000) { onUi { service?.busy == false } }
            onUi { if (service?.busy == true) service?.cancel() }
            val page = shell("logcat -d -v brief -s LabSwipe").lines().filter { "LabSwipe" in it }.map { it.substringAfter("): ").trim() }
            val warning = shell("logcat -d -v brief -s AirhandTiming").lines().filter { "spoken_final" in it && ("outcome=" in it || "played" in it || "window" in it) }
                .map { it.substringAfter("spoken_final ").take(110) }
            rows += "$name | page=$page | warning=$warning | notes=${script.notes}"
            Thread.sleep(500)
        }
        try {
            DriverProbe(host, automation, shell, report).enableService()
            phone.shareScreen = true
            val right = swipe(Direction.RIGHT); val left = swipe(Direction.LEFT)
            repeat(3) { scene("photos next next back ${it + 1}", "photos", steps = arrayOf(right, right, left)) }
            repeat(3) { scene("mail unnamed ${it + 1}", "mail", steps = arrayOf(right, left)) }
            scene("dismissible mail", "mail-dismiss", steps = arrayOf(right, right))
            scene("dismissible final", "mail-dismiss", steps = arrayOf(swipe(Direction.RIGHT, "Sam Park", Effect.COMMIT)))
            scene("post offers Like", "feed", steps = arrayOf(right, right))
            scene("mail without row actions", "mail-quiet", steps = arrayOf(right))
            scene("page turn", "page-right", steps = arrayOf(right))
            scene("mail row not final", "mail", steps = arrayOf(swipe(Direction.RIGHT, "Sam Park")))
            scene("mail row final", "mail", steps = arrayOf(swipe(Direction.RIGHT, "Sam Park", Effect.COMMIT)))
            scene("feed pages", "none", ".FeedActivity", right, left)
        } finally {
            PhoneService.testBrain = null
            phone.shareScreen = share
            runCatching { phone.flushOptions() }
            runCatching { shell("settings put secure enabled_accessibility_services $old") }
            report.putString("sideways", rows.joinToString("\n"))
        }
    }
}
