package dev.airhand.phone

import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import java.io.File
import kotlin.concurrent.thread
import org.json.JSONObject

/**
 * Lab only, free: what the loosened rules about the screen let through and what they hold back, on the lab app's own pages. What is
 * private there is magenta, so every picture is searched for that colour. The pictures stay in the test app's files for a person to look at.
 */
internal class LooserScreenProbe(private val probe: Instrumentation, private val ui: UiAutomation, private val shell: (String) -> String,
                                 private val report: Bundle, private val seconds: Int) {
    private lateinit var service: PhoneService
    private val folder by lazy { File(probe.targetContext.filesDir, "looser").apply { deleteRecursively(); mkdirs() } }
    @Volatile private var hands: PhoneHands? = null
    @Volatile private var changed = 0L

    fun run(only: String? = null) {
        val previous = shell("settings get secure enabled_accessibility_services")
        shell("settings put secure enabled_accessibility_services dev.airhand/.ControlService")
        SystemClock.sleep(300)
        shell("settings put secure enabled_accessibility_services dev.airhand.phone.testbed/dev.airhand.phone.PhoneService")
        shell("settings put secure accessibility_enabled 1")
        val until = SystemClock.uptimeMillis() + 10_000
        while (PhoneService.active == null && SystemClock.uptimeMillis() < until) SystemClock.sleep(100)
        service = checkNotNull(PhoneService.active) { "Airhand controls are off" }
        // The service hears of a changed page only during a run. Here the test's own ears stand in for it.
        ui.setOnAccessibilityEventListener { event ->
            if (event.packageName?.toString() == service.packageName) return@setOnAccessibilityEventListener
            changed = SystemClock.uptimeMillis()
            hands?.event(changed, event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED, event.eventType)
            if (event.isPassword) hands?.privateField()
        }
        try {
            for ((name, scene) in scenes) {
                if (only != null && name !in only.split(",")) continue
                val result = JSONObject()
                runCatching { result.scene() }.onFailure { result.put("error", it.javaClass.simpleName + " " + it.message.orEmpty().take(120) + " " +
                    it.stackTrace.filter { at -> at.className.startsWith("dev.airhand") }.take(3).joinToString { at -> "${at.fileName}:${at.lineNumber}" }) }
                report.putString("ls_$name", result.toString())
            }
        } finally {
            ui.setOnAccessibilityEventListener(null)
            shell("input keyevent KEYCODE_HOME")
            shell(if (previous.isBlank() || previous == "null") "settings delete secure enabled_accessibility_services" else "settings put secure enabled_accessibility_services $previous")
        }
    }

    private fun open(page: String, vararg more: String) {
        shell("am start -W -S -n dev.airhand.lab/.PrivacyActivity --es page $page " + more.joinToString(" ") { "--ez $it true" })
        SystemClock.sleep(1_500)
    }
    private fun hands() = PhoneHands(service, { true }).also { hands = it }
    private fun keep(name: String, bytes: ByteArray?) { if (bytes != null) File(folder, "$name.jpg").writeBytes(bytes) }

    /** Pixels with a tint of magenta: much red and blue beside little green. */
    private fun magenta(bitmap: Bitmap): Int {
        val row = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(row, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return row.count { p -> val g = p shr 8 and 255; (p shr 16 and 255) - g > 60 && (p and 255) - g > 60 }
    }
    private fun magenta(bytes: ByteArray?) = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.let(::magenta)
    /** What a person sees, to prove that the colour is there to be found. */
    private fun onScreen() = magenta(checkNotNull(ui.takeScreenshot()).copy(Bitmap.Config.ARGB_8888, false))
    private fun done(done: Done) = done::class.simpleName + ((done as? Done.Refused)?.reason?.let { " $it" } ?: "")
    private fun centre(area: List<Int>) = (area[0] + area[2]) / 2 to (area[1] + area[3]) / 2
    private fun pixels() = service.resources.displayMetrics.let { it.widthPixels to it.heightPixels }

    private val scenes: List<Pair<String, JSONObject.() -> Unit>> = listOf(
        // 23
        "unread" to {
            open("unread")
            val view = checkNotNull(hands().observe())
            keep("unread", view.picture)
            put("picture", view.picture != null).put("partial", view.partial).put("on_screen", onScreen()).put("in_picture", magenta(view.picture))
            put("told", "not told" in ScreenJson.view(view))
            val row = view.items.first { "Green teapot" in it.text }.area
            val crop = hands!!.closerLook(view, Act.LookCloser(0, 0, 1000, row[3]))
            keep("unread-closer", crop?.bytes)
            put("closer", crop?.bytes != null).put("in_closer", magenta(crop?.bytes))
        },
        // 24
        "rows" to {
            open("rows")
            val hands = hands(); val view = checkNotNull(hands.observe())
            keep("rows", view.picture)
            put("secret", view.secret).put("picture", view.picture != null)
            put("tap", done(hands.perform(Act.Tap(view.items.first { it.text == "Password Manager" }.ref), view, false)))
            put("opened", hands.observe()?.items?.any { it.text == "Opened Password Manager" })
        },
        "manager" to {
            for (way in listOf(Act.Home, Act.Back, Act.OpenApp("Clock"))) {
                shell("input keyevent KEYCODE_HOME"); open("manager")
                val hands = hands(); val view = checkNotNull(hands.observe())
                put("closed", view.secret && view.unreadable).put("picture", view.picture != null).put("items", view.items.size)
                put("told", "Pat Example" in ScreenJson.view(view) || "shop.example" in ScreenJson.view(view))
                put("touch", done(hands.perform(Act.TapAt(500, 300), view, false)))
                put(way.toString().take(20), done(hands.perform(way, view, false)) + " " + hands.observe()?.let { if (it.secret) "closed" else it.appName })
            }
        },
        // 29
        "board" to {
            open("board")
            fun board(view: ScreenView): (Float, Float) -> Pair<Int, Int> {
                val told = view.items.first { it.text.startsWith("Nothing touched") || it.text.startsWith("Touched") }.area
                val (w, h) = pixels(); val side = 320 * service.resources.displayMetrics.density
                return { x, y -> (told[0] + x / 4 * side * 1000 / w).toInt() to (told[3] + y / 4 * side * 1000 / h).toInt() }
            }
            val hands = hands()
            val tries = mutableListOf<String>()
            for (n in 0 until 5) {
                val view = checkNotNull(hands.observe())
                if (n == 0) keep("board", view.picture)
                SystemClock.sleep(700)
                val (x, y) = board(view)(1.5f, 1.5f)
                tries += done(hands.perform(Act.TapAt(x, y), view, false)) + "/" + hands.observe()?.items?.firstOrNull { it.text.startsWith("Touched") }?.text
            }
            put("beside_a_clock", tries.toString())
            open("board")
            val view = checkNotNull(hands.observe())
            val (x, y) = board(view)(1.5f, 1.5f); val (a, b) = board(view)(.5f, 3.5f); val (w, h) = pixels()
            shell("input tap ${a * w / 1000} ${b * h / 1000}"); SystemClock.sleep(600)
            put("piece_moved", done(hands.perform(Act.TapAt(x, y), view, false))).put("touched", hands.observe()?.items?.any { it.text.startsWith("Touched") })
        },
        // 31
        "signin" to {
            open("signin", "shown")
            fun typing() = LiveScreen.passwordType(service.inputMethod?.currentInputEditorInfo?.inputType ?: 0)
            shell("input text kestrel41"); shell("input keyevent KEYCODE_ESCAPE"); SystemClock.sleep(1_200)
            // While the keyboard belongs to the password field nothing is taken at all.
            val during = checkNotNull(hands().observe())
            put("typing", typing()).put("picture_while_typing", during.picture != null).put("told_while_typing", "kestrel" in ScreenJson.view(during))
            val (x, y) = centre(during.items.first { it.editable && !it.secret }.area)
            val (w, h) = pixels()
            shell("input tap ${x * w / 1000} ${y * h / 1000}"); SystemClock.sleep(900); shell("input keyevent KEYCODE_ESCAPE"); SystemClock.sleep(1_200)
            val hands = hands(); val view = checkNotNull(hands.observe())
            keep("signin", view.picture)
            put("still_typing", typing())
            put("picture", view.picture != null).put("block", view.pictureBlock?.name).put("on_screen", onScreen()).put("in_picture", magenta(view.picture))
            put("told", "kestrel" in ScreenJson.view(view)).put("items", view.items.size)
            if (view.picture != null) {
                val crop = hands.closerLook(view, Act.LookCloser(0, 200, 1000, 900))
                keep("signin-closer", crop?.bytes); put("closer", crop?.bytes != null).put("in_closer", magenta(crop?.bytes))
                val whole = hands.researchScreen(view)
                keep("signin-research", whole?.picture); put("research", whole?.picture != null).put("in_research", magenta(whole?.picture))
            }
        },
        // 4 and 31 together: a page of an app that forbids pictures, with a password field on it
        "forbidden" to {
            open("signin", "forbidden", "shown")
            shell("input text kestrel41"); shell("input keyevent KEYCODE_ESCAPE"); SystemClock.sleep(1_200)
            val (x, y) = centre(checkNotNull(hands().quickLook()).items.first { it.editable && !it.secret }.area)
            val (w, h) = pixels()
            shell("input tap ${x * w / 1000} ${y * h / 1000}"); SystemClock.sleep(900); shell("input keyevent KEYCODE_ESCAPE"); SystemClock.sleep(1_200)
            fun JSONObject.look(name: String) {
                val hands = hands(); val view = checkNotNull(hands.observe())
                put(name, JSONObject().put("picture", view.picture != null).put("comparable", view.comparable() != null).put("block", view.pictureBlock?.name).put("items", view.items.size)
                    .put("told", "kestrel" in ScreenJson.view(view)).put("voice", PhoneNow.of(view).brief == PhoneNow.HIDDEN)
                    .put("voice_after_a_quick_look", PhoneNow.of(checkNotNull(hands.quickLook())).brief == PhoneNow.HIDDEN)
                    .put("closer", hands.closerLook(view, Act.LookCloser(0, 0, 1000, 300)) != null).put("research", hands.researchScreen(view) != null))
            }
            look("page")
            // A panel of the system over it takes its pixels from the whole display, where the page is black.
            shell("input keyevent KEYCODE_VOLUME_UP"); SystemClock.sleep(700)
            look("under_a_panel")
        },
        "codes" to {
            for (page in listOf("pin", "revealed")) {
                shell("am start -W -S -n dev.airhand.lab/.CodesActivity --es page $page"); SystemClock.sleep(1_500)
                shell("input text 418273"); SystemClock.sleep(1_500)
                val view = checkNotNull(hands().observe())
                keep("codes-$page", view.picture)
                put(page, JSONObject().put("picture", view.picture != null).put("block", view.pictureBlock?.name).put("blackened", view.blackened).put("secrets", view.items.count { it.secret })
                    .put("typing", LiveScreen.passwordType(service.inputMethod?.currentInputEditorInfo?.inputType ?: 0)).put("keyboard", view.keyboard)
                    .put("told", "418273".windowed(3).any { it in Regex(""""area":\\[[^]]*]""").replace(ScreenJson.view(view), "") }))
            }
        },
        "typing" to { hammer() },
        "web" to {
            open("web"); SystemClock.sleep(2_000)
            val view = checkNotNull(hands().observe())
            put("picture", view.picture != null).put("block", view.pictureBlock?.name).put("on_screen", onScreen()).put("items", view.items.size)
            put("told", "kestrel" in ScreenJson.view(view))
        },
        // 30, with an ordinary app in the part of the password app
        "share" to {
            val request = Act.Request("android.intent.action.SEND", "", "", "text/plain", listOf(Act.Request.Extra("android.intent.extra.TEXT", "text", "Blue teapot")), true)
            val pm = probe.targetContext.packageManager
            val takers = pm.queryIntentActivities(Intent("android.intent.action.SEND").setType("text/plain"), 0).map { it.activityInfo.packageName }.distinct()
            put("takers", takers.size)
            for (shut in listOf("") + takers) {
                shell("input keyevent KEYCODE_HOME"); SystemClock.sleep(800)
                val ready = DirectHands(service, { it == shut }) { null }.prepare(request) as? DirectHands.Prepared ?: continue
                probe.runOnMainSync { DirectHands(service) { null }.start(ready) }
                SystemClock.sleep(2_500)
                val label = shut.takeIf { it.isNotEmpty() }?.let { pm.getApplicationLabel(pm.getApplicationInfo(it, 0)).toString() }
                val view = hands().observe()
                keep("share-${shut.ifEmpty { "all" }}", view?.picture)
                put(shut.ifEmpty { "all" }, "chooser=${ready.chooser} offered=${label?.let { l -> view?.items?.any { it.text.contains(l, true) } }} items=${view?.items?.map { it.text.take(24) }?.filter { it.isNotBlank() }?.take(14)}")
            }
        }
    )

    /**
     * Characters are typed, shown, hidden, scrolled and pushed about while pictures are taken as fast as Android gives them. The rule that
     * nothing is taken while the keyboard types into a password is switched off here, so that only the black stands before the characters.
     */
    private fun JSONObject.hammer() {
        for (variant in listOf(listOf(), listOf("shown"), listOf("restless"), listOf("shown", "restless"))) {
            open("signin", *variant.toTypedArray())
            var given = 0; var later = 0; var none = 0; var worst = 0; var bad = 0; var seen = 0; var black = 0; var magnified = 0
            val (w, h) = pixels()
            val shots = PagePictures(service, { true }, false, { null }, { w to h }, { false }) { changed }
            val field = checkNotNull(hands().quickLook()).items.first { it.secret }.area.let { centre(it) }
            val until = SystemClock.uptimeMillis() + seconds * 1000L
            val typist = thread {
                val random = java.util.Random(7)
                shell("input tap ${field.first * w / 1000} ${field.second * h / 1000}")
                while (SystemClock.uptimeMillis() < until) {
                    when (random.nextInt(12)) {
                        0 -> shell("input swipe ${w / 4} ${h * 6 / 10} ${w / 4} ${h * 45 / 100} 200")
                        1 -> shell("input swipe ${w / 4} ${h * 45 / 100} ${w / 4} ${h * 6 / 10} 200")
                        2 -> shell("input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL")
                        3 -> SystemClock.sleep(900)
                        // A finger held on the text and moved: Android selects, shows its handles and magnifies the characters above the field.
                        4 -> checkNotNull(PhoneHands(service, { true }).quickLook()).items.firstOrNull { it.secret }?.area?.let { a ->
                            val x = a[0] * w / 1000 + 60; val y = (a[1] + a[3]) / 2 * h / 1000
                            shell("input motionevent DOWN $x $y"); SystemClock.sleep(700)
                            for (step in 1..4) shell("input motionevent MOVE ${x + step * 12} $y")
                            magnified = maxOf(magnified, onScreen()); SystemClock.sleep(900)
                            shell("input motionevent UP ${x + 48} $y")
                        }
                        else -> shell("input text " + "abcdefghjkmnpqrstuvwxyz23456789"[random.nextInt(30)])
                    }
                    SystemClock.sleep(random.nextInt(400).toLong())
                }
            }
            var n = 0
            while (SystemClock.uptimeMillis() < until) {
                val windows = LiveScreen(service.packageName).read(service.windows, w, h).filter { it.kind == "app" || it.kind == "dialog" }
                val layout = TaskFrames.Layout(w, h, windows.map { it.id to it.bounds })
                SystemClock.sleep(shots.pace(layout))
                var count = 0
                var copy: Bitmap? = null
                val picture = try { shots.screenshot(layout) { count = magenta(it); if (count > 0 || n % 25 == 0) copy = it.copy(Bitmap.Config.ARGB_8888, false) } }
                    catch (_: TaskFrames.NotNow) { later++; null }.also { if (it == null) none++ }
                if (picture == null) { SystemClock.sleep(40); continue }
                given++
                if (picture.black.isNotEmpty()) black++
                // Only what the guard lets out counts.
                if (count > 0) { bad++; worst = maxOf(worst, count) }
                if ((count > 0 && bad <= 5) || n++ % 25 == 0) copy?.let { b -> File(folder, "typing-${variant.joinToString("-").ifEmpty { "plain" }}-$given${if (count > 0) "-BAD" else ""}.jpg").outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 80, it) } }
                if (given % 10 == 0) seen = maxOf(seen, onScreen())
            }
            typist.join()
            put(variant.joinToString("+").ifEmpty { "plain" }, "given=$given black=$black later=$later none=$none on_screen=$seen magnified=$magnified bad=$bad worst=$worst")
        }
    }
}
