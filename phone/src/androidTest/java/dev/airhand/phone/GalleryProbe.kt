package dev.airhand.phone

import android.app.Instrumentation
import android.app.UiAutomation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** Lab only, free: five steps each way through sideways pages with a scripted planner. For every step: where the
 *  page stood in the picture the planner got ("shown") and where it came to rest. */
internal class GalleryProbe(private val host: Instrumentation, private val automation: UiAutomation,
                            private val shell: (String) -> String, private val report: Bundle) {
    private val service get() = PhoneService.active
    private fun <T> onUi(action: () -> T): T {
        val result = AtomicReference<Result<T>>()
        host.runOnMainSync { result.set(runCatching(action)) }
        return result.get().getOrThrow()
    }

    /** Lines of [tag] with their wall clock in ms. */
    private fun lines(tag: String) = shell("logcat -d -v epoch -s $tag").lines().mapNotNull { l ->
        val at = l.trim().substringBefore(' ').toDoubleOrNull() ?: return@mapNotNull null
        (at * 1000).toLong() to l.substringAfter("$tag").substringAfter(": ").trim()
    }

    private inner class Script(private val name: String, private val moves: List<Direction>, private val named: Boolean, private val shots: File) : Brain {
        override val info = EngineInfo(Part.BRAIN, "scripted", "Scripted", runs = Runs.PHONE)
        val rows = mutableListOf<String>()
        private var began = 0L
        // Not the history's size: the loop keeps only the last steps of it.
        private var steps = 0
        private var gave = 0L
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            val n = steps++
            // From the planner's answer to its next look: the move, the wait and the picture.
            val took = SystemClock.uptimeMillis() - gave
            val pictured = view.frame?.let { System.currentTimeMillis() - (SystemClock.uptimeMillis() - it.at) }
            Thread.sleep(900)
            val at = lines("LabGallery")
            val prefix = when (name.removeSuffix("+unnamed")) { "tabs" -> "pager "; "clips" -> "carousel "; else -> "pos " }
            fun pos(until: Long) = at.lastOrNull { it.first <= until && it.second.startsWith(prefix) }?.second?.removePrefix(prefix) ?: "0.00"
            view.picture?.let { File(shots, "$name-$n.jpg").writeBytes(it) }
            if (n > 0) {
                val hands = lines("AirhandHands").filter { it.first >= began && ("Scroll" in it.second || "Swipe" in it.second || "Sideways" in it.second) }.joinToString(" / ") { it.second }
                val touched = at.filter { it.first >= began && !it.second.startsWith(prefix) }.map { it.second }.distinct()
                rows += "$name|$n|${moves[n - 1]}|shown=${pictured?.let(::pos) ?: "none"}|rest=${pos(Long.MAX_VALUE)}|$hands|$touched|${history.last().result.take(70)}|step_ms=$took"
            }
            began = System.currentTimeMillis()
            gave = SystemClock.uptimeMillis()
            val move = moves.getOrNull(n) ?: return Decision(Act.Finish("Done", ""), "Done")
            fun size(i: ScreenItem) = (i.area[2] - i.area[0]) * (i.area[3] - i.area[1])
            val lists = view.items.filter { it.scrollable && it.axis == "horizontal" }
            val ref = if (!named) null else (if (name == "clips") lists.minByOrNull(::size) else lists.maxByOrNull(::size))?.ref
            return Decision(Act.Scroll(ref, move), "Swipe")
        }
    }

    fun run(only: List<String>?, times: Int) {
        val old = shell("settings get secure enabled_accessibility_services")
        val phone = host.targetContext.applicationContext as PhoneApp
        val share = phone.shareScreen
        val shots = File(host.targetContext.cacheDir, "gallery").apply { deleteRecursively(); mkdirs() }
        val rows = mutableListOf<String>()
        try {
            DriverProbe(host, automation, shell, report).enableService()
            phone.shareScreen = true
            for (full in only ?: listOf("web", "web-narrow", "web-cards", "web-low", "web-rtl", "pager", "slider", "fling", "calendar", "split")) {
                val scene = full.removeSuffix("+unnamed")
                shell(if (scene == "tabs" || scene == "clips") "am start -S -W -n dev.airhand.lab/.FeedActivity" else "am start -S -W -n dev.airhand.lab/.GalleryActivity --es scene $scene")
                Thread.sleep(2_500)
                shell("logcat -c")
                // Right to left, the next page is on the left.
                val ways = if (scene.endsWith("-rtl")) listOf(Direction.LEFT, Direction.RIGHT) else listOf(Direction.RIGHT, Direction.LEFT)
                val script = Script(full, ways.flatMap { way -> List(times) { way } }, full == scene, shots)
                PhoneService.testBrain = { script }
                check(onUi { checkNotNull(service).beginAgent("Lab step", script) })
                val end = SystemClock.elapsedRealtime() + 60_000
                Thread.sleep(500)
                while (SystemClock.elapsedRealtime() < end && onUi { service?.busy != false }) Thread.sleep(100)
                onUi { if (service?.busy == true) service?.cancel() }
                rows += script.rows.ifEmpty { listOf("$full|no steps") }
                Thread.sleep(400)
            }
        } finally {
            PhoneService.testBrain = null
            phone.shareScreen = share
            runCatching { phone.flushOptions() }
            runCatching { shell("settings put secure enabled_accessibility_services $old") }
            File(shots, "rows.txt").writeText(rows.joinToString("\n"))
            report.putString("gallery", rows.joinToString("\n"))
        }
    }
}
