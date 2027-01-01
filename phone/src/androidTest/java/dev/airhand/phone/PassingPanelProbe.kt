package dev.airhand.phone

import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.app.Instrumentation
import org.json.JSONObject

/**
 * Lab only: a real volume panel over Settings while steps planned before it, or with it, are carried out through
 * PhoneHands. Results go to the instrumentation report only: counts, times and window ids, no screen content.
 */
internal class PassingPanelProbe(private val probe: Instrumentation, private val shell: (String) -> String, private val report: Bundle) {
    private lateinit var service: PhoneService
    private val audio by lazy { probe.targetContext.getSystemService(AudioManager::class.java) }

    /** [only]: the first letters of the scenes to run, or all of them. */
    fun run(only: String? = null) {
        val previous = shell("settings get secure enabled_accessibility_services")
        shell("settings put secure enabled_accessibility_services dev.airhand/.ControlService")
        SystemClock.sleep(300)
        shell("settings put secure enabled_accessibility_services dev.airhand.phone.testbed/dev.airhand.phone.PhoneService")
        shell("settings put secure accessibility_enabled 1")
        val until = SystemClock.uptimeMillis() + 10_000
        while (PhoneService.active == null && SystemClock.uptimeMillis() < until) SystemClock.sleep(100)
        service = checkNotNull(PhoneService.active) { "Airhand controls are off" }
        try {
            for ((name, scene) in scenes + handleScenes) {
                if (only != null && !name.startsWith(only)) continue
                page()
                report.putString("pp_$name", runCatching(scene).getOrElse { JSONObject().put("error", it.javaClass.simpleName + " " + it.message.orEmpty().take(120)) }.toString())
            }
        } finally {
            shell("input keyevent KEYCODE_HOME")
            if (previous.isNotBlank() && previous != "null") shell("settings put secure enabled_accessibility_services $previous")
        }
    }

    private fun page() {
        SystemClock.sleep(4_000)
        probe.targetContext.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        SystemClock.sleep(2_500)
    }
    private fun panel() { shell("input keyevent KEYCODE_VOLUME_DOWN"); SystemClock.sleep(500) }
    private fun hands() = PhoneHands(service, { true })
    private fun row(view: ScreenView) = view.items.first { !it.passing && it.role == "row" && it.text.startsWith("Network") }
    private fun result(done: Done, ms: Long) = JSONObject().put("done", done::class.simpleName).put("ms", ms)
        .put("reason", (done as? Done.Refused)?.reason.orEmpty())
    private fun timed(step: () -> Done): JSONObject {
        val start = SystemClock.uptimeMillis()
        val done = step()
        return result(done, SystemClock.uptimeMillis() - start)
    }

    /**
     * A handle at the edge of the screen that never leaves: a real system window of the lab app, without the input focus.
     * [words]: it shows text, so it is more than a handle.
     */
    private fun <T> handle(top: Int = 400, words: Boolean = false, scene: () -> T): T {
        shell("appops set dev.airhand.lab SYSTEM_ALERT_WINDOW allow")
        poster("show --ei top $top" + if (words) " --es words Reply" else "")
        SystemClock.sleep(1_000)
        try { return scene() } finally { poster("hide"); shell("appops set dev.airhand.lab SYSTEM_ALERT_WINDOW default") }
    }
    private fun poster(what: String) = shell("am broadcast -n dev.airhand.lab/.HandlePoster --es do $what")
    private val touches get() = Regex("touches (\\d+)").find(poster("count"))?.groupValues?.get(1)
    private val home by lazy { checkNotNull(probe.targetContext.packageManager.resolveActivity(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)).activityInfo.packageName }
    /** Settings hides other apps' windows over it, so these scenes use another app. */
    private fun clock() = open("com.google.android.deskclock")
    private fun open(app: String) { probe.targetContext.startActivity(checkNotNull(probe.targetContext.packageManager.getLaunchIntentForPackage(app))); SystemClock.sleep(2_500) }
    private fun homeScreen() { shell("input keyevent KEYCODE_HOME"); SystemClock.sleep(1_500) }
    private fun state(view: ScreenView) = JSONObject().put("home", view.app == home).put("foreign", view.foreign).put("other_in_front", view.otherInFront)
        .put("panels", view.panels.toString()).put("panel_items", view.items.count { it.passing }).put("dialog", view.dialog)
        .put("windows", service.windows.joinToString { w ->
            val b = android.graphics.Rect().also(w::getBoundsInScreen)
            "${w.type}/${b.toShortString()}/focus=${w.isFocused}/${when (w.root?.packageName) { null -> "none"; "dev.airhand.lab" -> "lab"; home -> "home"; service.packageName -> "own"; else -> "other" }}" })
        .put("direct", listOf("Open Clock", "Go back", "Go to the home screen").joinToString {
            (Reflexes.navigationOnly(it, view, listOf("Clock")) ?: Reflexes.settled(it, view, listOf("Clock")))?.act?.javaClass?.simpleName ?: "planner" })

    /** A wide field that ends under the handle is missing for a moment when the text is to go in. [back]: 0 for never. */
    private fun lateField(back: Int): JSONObject {
        fun open(gone: Int) { shell("am start -W -S -n dev.airhand.lab/.LateActivity --ei gone $gone --ei back $back") }
        fun field(view: ScreenView?) = view?.items?.singleOrNull { it.editable }
        open(0); SystemClock.sleep(1_500)
        val at = checkNotNull(field(hands().observe())).area.let { (it[1] + it[3]) / 2 }
        // The page starts anew under the handle, which is in another app's process only on a real phone: show it after the start.
        open(6_000)
        return handle(top = (at - 77) * service.resources.displayMetrics.heightPixels / 1000) {
            val hands = hands(); val view = checkNotNull(hands.observe()); val item = checkNotNull(field(view))
            val until = SystemClock.uptimeMillis() + 10_000
            while (field(hands.quickLook()) != null && SystemClock.uptimeMillis() < until) SystemClock.sleep(20)
            timed { hands.perform(Act.Type(item.ref, "red kettle", submit = false), view, false) }.put("field_under", PassingPanel.covers(view, item.area))
                .put("typed", field(hands.quickLook())?.text == "red kettle").put("handle_touched", touches)
        }
    }

    private val handleScenes: List<Pair<String, () -> JSONObject>> = listOf(
        "handle_home" to { homeScreen(); handle { state(checkNotNull(hands().observe())) } },
        "handle_app" to { clock(); handle { state(checkNotNull(hands().observe())) } },
        "handle_words" to { clock(); handle(words = true) { state(checkNotNull(hands().observe())) } },
        "handle_volume" to { clock(); handle { panel(); state(checkNotNull(hands().observe())) } },
        // Opened from the home screen and confirmed by a read alone: these hands are told of no activity event.
        "handle_open" to { homeScreen(); handle {
            val hands = hands(); val view = checkNotNull(hands.observe())
            timed { hands.performOpenOnly(Act.OpenApp("Clock"), view) }.put("opened", hands.opened("Clock") != null)
        } },
        "handle_back_home" to { clock(); handle {
            val hands = hands()
            val gone = timed { hands.perform(Act.Home, checkNotNull(hands.observe()), false) }
            gone.put("home", hands.quickLook()?.app == home)
        } },
        "handle_late_field" to { lateField(back = 6_700) },
        "handle_gone_field" to { lateField(back = 0) },
        // A wide row that reaches under the handle: the finger touches its middle.
        "handle_long_press" to {
            shell("am start -W -n dev.airhand.lab/.SwipeActivity --es scene mail"); SystemClock.sleep(1_500)
            fun wide(view: ScreenView) = view.items.filter { !it.passing && it.tappable && !it.editable && it.area[2] > 930 && it.area[0] < 500 }.maxBy { it.area[1] }
            val at = wide(checkNotNull(hands().observe())).area.let { (it[1] + it[3]) / 2 }
            handle(top = (at - 77) * service.resources.displayMetrics.heightPixels / 1000) {
                val hands = hands(); val view = checkNotNull(hands.observe()); val row = wide(view)
                timed { hands.perform(Act.LongPress(row.ref), view, false) }.put("row_under", PassingPanel.covers(view, row.area))
                    .put("middle_under", PassingPanel.covers(view, PassingPanel.centre(row.area))).put("handle_touched", touches)
            }
        }
    )

    private val scenes: List<Pair<String, () -> JSONObject>> = listOf(
        // What the planner is given with the panel up, against the page without it.
        "look" to {
            val hands = hands()
            val plain = checkNotNull(hands.observe())
            panel()
            val now = checkNotNull(hands.observe())
            JSONObject().put("same_app", plain.app == now.app).put("same_window", plain.window == now.window).put("dialog", now.dialog)
                .put("same_items", plain.items == ScreenReader.page(now).items).put("app_items", plain.items.size)
                .put("panel_items", now.items.count { it.passing }).put("panels", now.panels.toString()).put("foreign", now.foreign)
                .put("picture", now.picture != null)
        },
        // Planned on the page without the panel.
        "tap_planned_before" to {
            val hands = hands(); val view = checkNotNull(hands.observe()); panel()
            timed { hands.perform(Act.Tap(row(view).ref), view, false) }
        },
        // Planned with the panel up, which then closes.
        "tap_planned_with" to {
            val hands = hands(); panel(); val view = checkNotNull(hands.observe())
            val had = view.items.count { it.passing }
            SystemClock.sleep(5_000)
            timed { hands.perform(Act.Tap(row(view).ref), view, false) }.put("panel_items", had)
        },
        // By position, under the panel: the volume must not change.
        "touch_under" to {
            val hands = hands(); val view = checkNotNull(hands.observe())
            val y = row(view).area.let { (it[1] + it[3]) / 2 }
            panel()
            val volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            val over = hands.quickLook()?.let { PassingPanel.covers(it, listOf(955, y, 955, y)) }
            timed { hands.perform(Act.TapAt(955, y), view, false) }.put("covered", over)
                .put("volume_same", volume == audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        },
        // The panel's own control, and a touch on its slider.
        "panel_control" to {
            val hands = hands(); panel(); val view = checkNotNull(hands.observe())
            val item = view.items.first { it.passing && it.tappable }
            timed { hands.perform(Act.Tap(item.ref), view, false) }
        },
        "panel_slider" to {
            val hands = hands(); panel(); val view = checkNotNull(hands.observe())
            val volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            val a = view.items.first { it.passing && it.role == "slider" }.area
            timed { hands.perform(Act.TapAt((a[0] + a[2]) / 2, a[1] + (a[3] - a[1]) / 6), view, false) }
                .put("volume", "$volume->${audio.getStreamVolume(AudioManager.STREAM_MUSIC)}")
        },
        // The shade over the app, with the panel over the shade.
        "shade" to {
            shell("cmd statusbar expand-notifications"); SystemClock.sleep(1_500); panel()
            val now = hands().quickLook()
            shell("cmd statusbar collapse")
            JSONObject().put("app", now?.app).put("foreign", now?.foreign).put("panel_items", now?.items?.count { it.passing })
        }
    )
}
