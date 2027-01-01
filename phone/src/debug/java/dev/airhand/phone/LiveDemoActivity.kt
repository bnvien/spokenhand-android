package dev.airhand.phone

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.sin

/**
 * Plays every state of the live overlay over a made-up settings page. No microphone, model or network.
 *
 *   adb shell am start -S -n dev.airhand.phone.testbed/dev.airhand.phone.LiveDemoActivity
 *       [--es scene NAME]  hold one scene for a screenshot. Without it, all scenes play in a loop.
 *       [--ez dark true]   a dark app underneath.
 *       [--ez over true]   use the running accessibility service, so it also stays over other apps.
 *       [--ez call true]   the look of a GPT Live 1.2 call: its words only, with the microphone and camera buttons.
 *       [--ez work true]   with call: a request is working on the phone, so the camera's picture is small.
 */
class LiveDemoActivity : Activity(), LiveOverlay.Listener {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var overlay: LiveOverlay
    private lateinit var page: LinearLayout
    private val rows = mutableMapOf<String, View>()
    private var dark = false
    private var held: String? = null
    private var next = 0
    private var started = false
    private var acting = false

    private class Scene(val name: String, val millis: Long, val play: LiveDemoActivity.() -> Unit)

    private val scenes = listOf(
        Scene("listening", 2_500) { say(LiveEvent.Listening); speak(2_300) },
        Scene("heard", 3_000) {
            speak(1_800)
            words("Turn on dark mode and make the text a bit bigger")
        },
        Scene("thinking", 1_500) { say(LiveEvent.Heard("Turn on dark mode")); say(LiveEvent.Thinking) },
        Scene("working", 3_500) {
            say(LiveEvent.Heard("Turn on dark mode"))
            say(LiveEvent.Working("Opening Display"))
            aim("Display")
            later(1_600) { say(LiveEvent.Working("Turning on Dark mode")); aim("Dark mode") }
        },
        Scene("scroll", 2_500) {
            say(LiveEvent.Working("Looking further down"))
            overlay.aim(Aim(area(page), Aim.Touch.SWIPE_UP))
        },
        Scene("result", 4_500) { say(LiveEvent.Listening); say(LiveEvent.Result("Dark mode is on.")) },
        Scene("problem", 4_500) {
            say(LiveEvent.Listening)
            say(LiveEvent.Result("I couldn’t find Text size on this page.", verified = false))
        },
        Scene("answer", 4_500) { say(LiveEvent.Heard("What version is this?")); say(LiveEvent.Said("Android 17, One UI 9.")) },
        Scene("card", 7_000) {
            say(LiveEvent.Heard("Which dish do you recommend?"))
            say(LiveEvent.Said(LONG))
        },
        Scene("outline", 4_000) {
            say(LiveEvent.Listening)
            say(LiveEvent.Marks(listOf(Mark(area("Dark mode"), "Dark mode is here"))))
        },
        Scene("circle", 5_000) {
            say(LiveEvent.Said("NFC is under Connections."))
            say(LiveEvent.Marks(listOf(Mark(area("NFC and contactless payments"), "Tap here to turn on NFC", circle = true))))
        },
        Scene("two", 4_000) {
            say(LiveEvent.Marks(listOf(Mark(area("Display"), "First open Display"), Mark(area("Dark mode"), "Then Dark mode"))))
        },
        Scene("paused", 4_000) { say(LiveEvent.Paused()) },
        Scene("muted", 2_500) { say(LiveEvent.Listening); say(LiveEvent.Muted(true)) },
        Scene("call", 6_000) {
            say(LiveEvent.Voice(VoiceAgentState.LISTENING))
            if (intent.getBooleanExtra("work", false)) {
                say(LiveEvent.Voice(VoiceAgentState.WORKING))
                overlay.running(true)
                overlay.work()
                say(LiveEvent.Said("I’m opening your display settings.", model = true))
                // Small and full in turn, to look at the change between them.
                if (intent.getBooleanExtra("turns", false)) for (n in 1..60) later(1_700L * n) {
                    if (n % 2 == 1) overlay.running(false) else { overlay.running(true); overlay.work(); overlay.released() }
                }
            } else say(LiveEvent.Said("I can see your desk. What would you like to know about it?", model = true))
        },
        Scene("tools", 4_000) { overlay.tools(true) },
        Scene("keyboard", 3_500) {
            say(LiveEvent.Said("The pill moves above the keyboard."))
            val full = windowManager.currentWindowMetrics.bounds
            keys.layoutParams.height = full.height() * 2 / 5
            keys.visibility = View.VISIBLE
            say(LiveEvent.Keyboard(Box(0, full.height() * 3 / 5, full.width(), full.height())))
            overlay.aim(Aim(Box(full.width() / 5, 0, full.width() * 4 / 5, full.height() / 4), Aim.Touch.TYPE))
        }
    )

    private lateinit var keys: View

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        dark = intent.getBooleanExtra("dark", false)
        held = intent.getStringExtra("scene")
        setContentView(sample())
        val service = PhoneService.active.takeIf { intent.getBooleanExtra("over", false) }
        val call = intent.getBooleanExtra("call", false)
        VoiceCaptions.modelOnly = call
        overlay = if (service != null) LiveOverlay(service, this, camera = if (call) PhoneCamera(service) else null)
            else LiveOverlay(this, this, WindowManager.LayoutParams.TYPE_APPLICATION, camera = if (call) PhoneCamera(this) else null)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Wait for the first layout, so the places of the controls are known.
        main.postDelayed({
            if (isFinishing || started) return@postDelayed
            started = true
            overlay.show()
            play()
        }, 500)
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        overlay.close()
        VoiceCaptions.modelOnly = false
        super.onDestroy()
    }

    private fun play() {
        acting = false
        overlay.tools(false)
        keys.visibility = View.GONE
        say(LiveEvent.Keyboard(null))
        say(LiveEvent.Marks(emptyList()))
        say(LiveEvent.Muted(false))
        val scene = scenes.firstOrNull { it.name == held } ?: scenes[next++ % scenes.size]
        scene.play(this)
        // A held scene simply stays.
        if (held == null) main.postDelayed(::play, scene.millis)
    }

    private fun say(event: LiveEvent) = overlay.on(event)
    private fun later(ms: Long, step: () -> Unit) = main.postDelayed(step, ms)

    private fun speak(ms: Long) {
        for (t in 0..ms step 50) later(t) {
            say(LiveEvent.Level(if (t + 50 > ms) 0f else (abs(sin(t / 130f)) * abs(sin(t / 410f))).coerceIn(.05f, 1f)))
        }
    }

    private fun words(sentence: String) {
        val parts = sentence.split(' ')
        for (i in parts.indices) later(150L * i) {
            say(LiveEvent.Heard(parts.take(i + 1).joinToString(" "), final = i == parts.lastIndex))
        }
    }

    private fun aim(name: String) {
        acting = true
        val wait = overlay.aim(Aim(area(name)))
        later(wait) { (rows[name] as? Switch)?.let { it.isChecked = !it.isChecked } }
        later(wait + 300) { acting = false }
    }

    private fun area(name: String) = area(checkNotNull(rows[name]))
    private fun area(view: View): Box {
        val at = IntArray(2).also(view::getLocationOnScreen)
        return Rect(at[0], at[1], at[0] + view.width, at[1] + view.height).box()
    }

    // ---- What the person does

    override fun onEnd() = finish()
    override fun onMute(on: Boolean) = say(LiveEvent.Muted(on))
    override fun onTyped(text: String) {
        say(LiveEvent.Heard(text))
        say(LiveEvent.Thinking)
        later(1_200) { say(LiveEvent.Listening); say(LiveEvent.Said("You typed: $text")) }
    }
    override fun onContinue() = say(LiveEvent.Listening)
    override fun onTouchOutside() {
        if (acting) return
        say(LiveEvent.Paused())
        main.removeCallbacks(resume)
        main.postDelayed(resume, 2_500)
    }
    private val resume = Runnable { say(LiveEvent.Listening) }

    // ---- The page underneath

    private fun sample(): View {
        val back = if (dark) Color.rgb(16, 18, 20) else Color.rgb(250, 250, 252)
        val ink = if (dark) Color.rgb(232, 234, 237) else Color.rgb(32, 33, 36)
        val d = resources.displayMetrics.density
        fun dp(n: Int) = (n * d).toInt()
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
            addView(TextView(context).apply { text = "Sample settings"; textSize = 26f; setTextColor(ink); setPadding(0, dp(12), 0, dp(12)) })
        }
        for (name in listOf("Connections", "NFC and contactless payments", "Bluetooth", "Display", "Dark mode", "Text size",
            "Notifications", "Sounds and vibration", "Battery", "Apps", "Accessibility", "About phone")) {
            val row = if (name in setOf("NFC and contactless payments", "Bluetooth", "Dark mode")) Switch(this) else TextView(this)
            row.apply {
                text = name
                textSize = 17f
                setTextColor(ink)
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(60)
                isClickable = true
            }
            rows[name] = row
            page.addView(row, -1, -2)
        }
        page.addView(EditText(this).apply { hint = "Search"; setTextColor(ink); setHintTextColor(ink) }, -1, -2)
        page.addView(Button(this).apply { text = "Sample button" }, -2, -2)
        keys = TextView(this).apply {
            text = "Sample keyboard"
            gravity = Gravity.CENTER
            setTextColor(ink)
            setBackgroundColor(if (dark) Color.rgb(48, 50, 54) else Color.rgb(214, 217, 222))
            visibility = View.GONE
        }
        return android.widget.FrameLayout(this).apply {
            setBackgroundColor(back)
            addView(ScrollView(context).apply {
                addView(page)
                setOnApplyWindowInsetsListener { view, insets ->
                    val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                    insets
                }
                setOnScrollChangeListener { _, _, _, _, _ -> if (started) say(LiveEvent.ScreenChanged) }
            }, -1, -1)
            addView(keys, android.widget.FrameLayout.LayoutParams(-1, dp(300), Gravity.BOTTOM))
        }
    }

    private companion object {
        const val LONG = "I’d try the grilled chicken with roasted vegetables and quinoa. The chicken stays moist while " +
            "the vegetables add colour and flavour, and quinoa makes it filling without being heavy.\n\nIf you want " +
            "something lighter, the lentil soup is a good choice. It comes with warm flatbread and a small salad. " +
            "The menu marks both as mild, and neither lists nuts. Ask the staff to confirm if you have an allergy.\n\n" +
            "For dessert, the cardamom rice pudding is the one most reviews mention."
    }
}
